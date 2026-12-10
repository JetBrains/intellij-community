// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.testing.pyMock

import com.intellij.openapi.roots.ProjectRootModificationTracker
import com.intellij.openapi.util.TextRange
import com.intellij.psi.ElementManipulators
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementResolveResult
import com.intellij.psi.PsiPolyVariantReferenceBase
import com.intellij.psi.PsiReference
import com.intellij.psi.ResolveResult
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.psi.util.QualifiedName
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyStringLiteralExpression
import com.jetbrains.python.psi.PyUtil
import com.jetbrains.python.psi.resolve.PyQualifiedNameResolveContext
import com.jetbrains.python.psi.resolve.fromFoothold
import com.jetbrains.python.psi.resolve.resolveQualifiedName
import com.jetbrains.python.psi.resolve.resolveTopLevelMember
import com.jetbrains.python.psi.types.PyModuleType
import com.jetbrains.python.psi.types.TypeEvalContext
import com.intellij.util.ProcessingContext
import org.jetbrains.annotations.ApiStatus

/**
 * Splits the dotted target string of a `@patch("module.Class.attr")` decorator into
 * individual segment references, enabling navigation and completion for each part.
 */
@ApiStatus.Internal
class PyMockPatchTargetReferenceSet(
  private val element: PyStringLiteralExpression,
  private val createAllowed: Boolean,
) {
  fun createReferences(): Array<PsiReference> {
    val valueRange = ElementManipulators.getValueTextRange(element)
    val content = element.stringValue

    // Empty string: provide a single reference for top-level module completion
    if (content.isEmpty()) {
      return arrayOf(PyMockSegmentReference(element, valueRange, listOf(""), 0, createAllowed))
    }

    val segments = content.split(".")
    var currentOffset = valueRange.startOffset

    return buildList {
      for ((index, segment) in segments.withIndex()) {
        val range = TextRange(currentOffset, currentOffset + segment.length)
        // `create=True` and `raising=False` cover only the last attribute: the path to its owner must exist
        add(PyMockSegmentReference(element, range, segments, index, createAllowed && index == segments.lastIndex))
        currentOffset += segment.length + 1  // +1 for the '.' separator
      }
    }.toTypedArray()
  }
}

private class PyMockSegmentReference(
  element: PyStringLiteralExpression,
  rangeInElement: TextRange,
  private val segments: List<String>,
  private val segmentIndex: Int,
  private val createAllowed: Boolean,
) : PsiPolyVariantReferenceBase<PyStringLiteralExpression>(element, rangeInElement) {

  override fun multiResolve(incompleteCode: Boolean): Array<ResolveResult> {
    val resolved = codeAnalysisPrefixes(element).getOrNull(segmentIndex)
                   ?: resolveFromSource()
                   ?: return emptyArray()
    // For packages, navigate to __init__.py instead of the directory
    val navigable = if (resolved is PsiDirectory) {
      PyUtil.turnDirIntoInitPy(resolved) ?: PyUtil.turnDirIntoInit(resolved) ?: resolved
    } else resolved
    return arrayOf(PsiElementResolveResult(navigable))
  }

  /** Soft when the parent segment is unresolved or its attributes cannot be checked. */
  override fun isSoft(): Boolean = createAllowed || !canCheckMembersOfParent()

  private fun canCheckMembersOfParent(): Boolean {
    if (segmentIndex == 0) return true
    val typeContext = codeAnalysisContext()
    val parent = codeAnalysisPrefixes(element).getOrNull(segmentIndex - 1) ?: return false
    // A namespace package has no `__init__.py`, and all its attributes are its submodules
    if (parent is PsiDirectory && PyUtil.turnDirIntoInit(parent) == null) return true
    val parentType = typeOfOwner(parent, typeContext)
    if (isNoneFallbackOfUnresolvedImport(parent, parentType)) return false
    return canCheckMembersOf(parentType, segments[segmentIndex], this, typeContext)
  }

  /** Reads the source of other files only when the code analysis context cannot check the parent. */
  private fun resolveFromSource(): PsiElement? {
    if (canCheckMembersOfParent()) return null
    val userInitiated = TypeEvalContext.userInitiated(element.project, element.containingFile)
    return resolveSegmentAt(segments, segmentIndex, fromFoothold(element).copyWithMembers(), userInitiated)
  }

  override fun getVariants(): Array<Any> {
    if (segmentIndex == 0) {
      return getTopLevelModuleVariants()
    }
    val parent = codeAnalysisPrefixes(element).getOrNull(segmentIndex - 1) ?: return emptyArray()
    return getMemberVariants(parent, element).toTypedArray()
  }

  private fun codeAnalysisContext(): TypeEvalContext = TypeEvalContext.codeAnalysis(element.project, element.containingFile)

  /**
   * Provides completion for the first segment — lists top-level packages/modules
   * importable from the current file (source roots, content roots, SDK, and the
   * containing directory when applicable). Mirrors the resolution used for
   * `import X` statements.
   */
  private fun getTopLevelModuleVariants(): Array<Any> {
    val context = fromFoothold(element)
    val roots = resolveQualifiedName(QualifiedName.fromComponents(), context)
      .filterIsInstance<PsiDirectory>()
    return buildList {
      for (dir in roots) {
        addAll(PyModuleType.getSubModuleVariants(dir, element, null))
      }
    }.toTypedArray()
  }
}

/** The code analysis resolve of each prefix of the target in [element], shared by the `isSoft` and the resolve of its segments. */
private fun codeAnalysisPrefixes(element: PyStringLiteralExpression): List<PsiElement?> =
  CachedValuesManager.getCachedValue(element) {
    val segments = element.stringValue.split(".")
    val context = fromFoothold(element).copyWithMembers()
    val typeContext = TypeEvalContext.codeAnalysis(element.project, element.containingFile)
    val prefixes = ArrayList<PsiElement?>(segments.size)
    for (index in segments.indices) {
      prefixes += resolvePrefix(segments, index, context, typeContext) { prefixes[index - 1] }
    }
    val rootsTracker = ProjectRootModificationTracker.getInstance(element.project)
    CachedValueProvider.Result.create(prefixes, PsiModificationTracker.MODIFICATION_COUNT, rootsTracker)
  }

/** Resolves segments[0..upToIndex] to a PSI element, handling both module paths and class/attribute chains. */
internal fun resolveSegmentAt(
  segments: List<String>,
  upToIndex: Int,
  context: PyQualifiedNameResolveContext,
  typeContext: TypeEvalContext,
): PsiElement? = resolvePrefix(segments, upToIndex, context, typeContext) {
  resolveSegmentAt(segments, upToIndex - 1, context, typeContext)
}

/** Resolves segments[0..index] as a module, a top-level member of a module, or a member of its [parent], which is resolved last. */
private fun resolvePrefix(
  segments: List<String>,
  index: Int,
  context: PyQualifiedNameResolveContext,
  typeContext: TypeEvalContext,
  parent: () -> PsiElement?,
): PsiElement? {
  val fullName = QualifiedName.fromComponents(segments.take(index + 1))
  val module = resolveQualifiedName(fullName, context).firstOrNull()
  if (module != null) return module
  val topLevelMember = resolveTopLevelMember(fullName, context)
  if (topLevelMember != null) return topLevelMember
  if (index == 0) return null
  val owner = parent() ?: return null
  return resolvePatchedMember(owner, segments[index], typeContext)
}

/**
 * Returns completion variants for members of [element].
 * Handles PyFile (module members), PyClass (methods/attributes), and PsiDirectory (sub-modules).
 */
private fun getMemberVariants(element: PsiElement, location: PsiElement): List<Any> {
  // For packages (directories), list sub-modules and __init__.py members
  if (element is PsiDirectory) {
    val result = mutableListOf<Any>()
    result.addAll(PyModuleType.getSubModuleVariants(element, location, null))
    val initFile = PyUtil.turnDirIntoInit(element) as? PyFile
    if (initFile != null) {
      val moduleType = PyModuleType(initFile)
      val context = TypeEvalContext.codeCompletion(initFile.project, initFile)
      result.addAll(moduleType.getCompletionVariantsAsLookupElements(location, ProcessingContext(), true, true, context))
    }
    return result
  }

  val target = PyUtil.turnDirIntoInit(element) ?: element
  return when (target) {
    is PyFile -> {
      val moduleType = PyModuleType(target)
      val context = TypeEvalContext.codeCompletion(target.project, target)
      moduleType.getCompletionVariantsAsLookupElements(location, ProcessingContext(), true, true, context)
    }
    is PyClass -> collectMemberVariants(target)
    else -> emptyList()
  }
}
