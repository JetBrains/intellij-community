// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

@file:JvmName("PyResolveImportUtil")

package com.jetbrains.python.psi.resolve

import com.google.common.base.Preconditions
import com.intellij.python.pyproject.model.api.RootVisitor
import com.intellij.python.pyproject.model.api.RootVisitorHost
import com.intellij.python.sdk.backend.skeletonsDirectory
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.FileIndexFacade
import com.intellij.openapi.util.RecursionGuard
import com.intellij.openapi.util.RecursionManager
import com.intellij.openapi.util.Ref
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.PsiManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.QualifiedName
import com.intellij.python.community.PyPackageRootUtil
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.jetbrains.python.codeInsight.typing.PyTypeShed
import com.jetbrains.python.codeInsight.typing.hasNamespaceSubPackage
import com.jetbrains.python.codeInsight.typing.isInInlinePackage
import com.jetbrains.python.codeInsight.typing.isInPartialStubPackage
import com.jetbrains.python.codeInsight.typing.isInStubPackage
import com.jetbrains.python.facet.PythonPathContributingFacet
import com.jetbrains.python.module.PyModuleService
import com.jetbrains.python.project.pyProject
import com.jetbrains.python.project.containsFile
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyUtil
import com.jetbrains.python.psi.impl.PyBuiltinCache
import com.jetbrains.python.psi.impl.PyImportResolver
import com.jetbrains.python.psi.impl.PythonLanguageLevels
import com.jetbrains.python.pyi.PyiFile
import com.jetbrains.python.pyi.PyiUtil
import org.jetbrains.annotations.ApiStatus
import java.util.SortedMap

/**
 * Python resolve utilities for qualified names.
 *
 * TODO: Merge with ResolveImportUtil, maybe make these functions the methods of PyQualifiedNameResolveContext.
 *
 */


/**
 * Resolves a qualified [name] to the list of packages and modules according to the [context].
 *
 * @see resolveTopLevelMember
 */
@RequiresReadLock(generateAssertion = false /* IJPL-115548 */)
@RequiresBackgroundThread(generateAssertion = false)
fun resolveQualifiedName(name: QualifiedName, context: PyQualifiedNameResolveContext): List<PsiElement> {
  checkAccess()
  if (!context.isValid) {
    return emptyList()
  }

  val stamp = RecursionManager.markStack()
  val relativeDirectory = context.containingDirectory
  val relativeResults = resolveWithRelativeLevel(name, context)
  val foundRelativeImport = relativeDirectory != null &&
                            relativeResults.any { isSameDirectoryOrRelativeImportResult(name, relativeDirectory, it, context) }

  val cache = if (foundRelativeImport) null else findCache(context)
  val key = cachePrefix(context).append(name)

  val foreignResults = cache.getOrPut(QualifiedName.fromComponents(FOREIGN_RESULTS_KEY).append(key), stamp) { foreignResults(name, context) }
  val pythonResults = listOf(relativeResults,
                             cache.getOrPut(key, stamp) { resolveModuleFromRoots(name, context) },
                             relativeResultsFromSkeletons(name, context)).flatten().distinct()
  val (sameDirectoryPython3Results, notSameDirectoryPython3Results) = pythonResults.partition {
    if (relativeDirectory == null || LanguageLevel.forElement(relativeDirectory).isPython2) {
      false
    }
    else {
      isSameDirectoryResult(it, context, name)
    }
  }

  val allResults = if (relativeDirectory != null && PyPackageRootUtil.isExplicitPackage(relativeDirectory)) {
    filterTopPriorityResultsWithFallback(notSameDirectoryPython3Results, sameDirectoryPython3Results, foreignResults, name, context)
  }
  else {
    filterTopPriorityResultsWithFallback(sameDirectoryPython3Results, notSameDirectoryPython3Results, foreignResults, name, context)
  }

  return allResults
    .filterNot { it is PsiFileSystemItem && isInSkeletons(it) }
    .ifEmpty { allResults }
}

/**
 * The cache key prefix of the [foreignResults]. The hyphen keeps it apart from a Python name.
 */
private const val FOREIGN_RESULTS_KEY = "foreign-results"

/**
 * Returns the cached results for [key], or computes them with [compute] and caches them.
 * The cache keeps only the results that do not depend on the foothold.
 * It keeps no result that a recursion guard cut short after [stamp].
 */
private fun PythonPathCache?.getOrPut(key: QualifiedName, stamp: RecursionGuard.StackStamp, compute: () -> List<PsiElement>): List<PsiElement> {
  if (this == null) return compute()
  return get(key) ?: compute().also { if (stamp.mayCacheNow()) put(key, it) }
}

/**
 * Resolves a qualified [name] to the list of packages and modules with Python semantics according to the [context].
 */
private fun resolveModuleFromRoots(name: QualifiedName, context: PyQualifiedNameResolveContext): List<PsiElement> {
  val head = name.removeTail(name.componentCount - 1)
  val nameNoHead = name.removeHead(1)
  return nameNoHead.components.fold(resultsFromRoots(head, context, name).distinct()) { results, component ->
    filterTopPriorityResults(results, context.module, component)
      .asSequence()
      .filterIsInstance<PsiFileSystemItem>()
      .flatMap { resolveModuleAt(QualifiedName.fromComponents(component), it, context).asSequence() }
      .toList()
  }
}


/**
 * Resolves a [name] to the first module member defined at the top-level.
 */
fun resolveTopLevelMember(name: QualifiedName, context: PyQualifiedNameResolveContext): PsiElement? {
  checkAccess()
  val memberName = name.lastComponent ?: return null
  return resolveQualifiedName(name.removeLastComponent(), context)
    .asSequence()
    .map { PyUtil.turnDirIntoInit(it) }
    .filterIsInstance(PyFile::class.java)
    .flatMap { it.multiResolveName(memberName).asSequence() }
    .map { it.element }
    .firstOrNull()
}

/**
 * Resolves a [name] relative to the specified [item].
 */
fun resolveModuleAt(name: QualifiedName, item: PsiFileSystemItem?, context: PyQualifiedNameResolveContext): List<PsiElement> {
  checkAccess()
  val empty = emptyList<PsiElement>()
  if (item == null || !item.isValid) {
    return empty
  }
  return name.components.fold(listOf<PsiElement>(item)) { seekers, component ->
    if (component == null) empty
    else seekers.flatMap {
      val children = ResolveImportUtil.resolveChildren(it, component, context.footholdFile,
                                                       !context.withMembers,
                                                       !context.withPlainDirectories, context.withoutStubs,
                                                       context.withoutForeign)
      PyUtil.filterTopPriorityElements(children)
    }
  }
}

/**
 * Creates a [PyQualifiedNameResolveContext] from a [foothold] element.
 */
fun fromFoothold(foothold: PsiElement): PyQualifiedNameResolveContext {
  val module = findModuleForPsiElementCached(foothold.containingFile ?: foothold)
  return PyQualifiedNameResolveContextImpl(foothold.manager, module, foothold)
}

/**
 * Creates a [PyQualifiedNameResolveContext] from a [module].
 */
@ApiStatus.Internal
fun fromModule(module: Module): PyQualifiedNameResolveContext =
  PyQualifiedNameResolveContextImpl(PsiManager.getInstance(module.project), module, null)

/**
 * Creates a [PyQualifiedNameResolveContext] that resolves in the roots of [interpreter].
 */
fun fromInterpreter(project: Project, interpreter: PythonInterpreter): PyQualifiedNameResolveContext =
  PyQualifiedNameResolveContextImpl(PsiManager.getInstance(project), module = null, foothold = null, interpreter = interpreter)

private fun cachePrefix(context: PyQualifiedNameResolveContext): QualifiedName {
  val results = mutableListOf<String>()
  if (context.withoutStubs) {
    results.add("without-stubs")
  }
  if (context.withoutForeign) {
    results.add("without-foreign")
  }
  if (context.withoutRoots) {
    results.add("without-roots")
  }
  if (context.withMembers) {
    results.add("with-members")
  }
  return QualifiedName.fromComponents(results)
}

private fun foreignResults(name: QualifiedName, context: PyQualifiedNameResolveContext) =
  if (context.withoutForeign)
    emptyList()
  else
    PyImportResolver.EP_NAME.extensionList
      .asSequence()
      .map {
        DumbService.getInstance(context.project).withAlternativeResolveEnabled {
          it.resolveImportReference(name, context, !context.withoutRoots)
        }
      }
      .filterNotNull()
      .toList()

private fun relativeResultsFromSkeletons(name: QualifiedName, context: PyQualifiedNameResolveContext): List<PsiElement> {
  val footholdFile = context.footholdFile
  if (context.withoutRoots && footholdFile != null) {
    val virtualFile = footholdFile.virtualFile
    if (virtualFile == null || FileIndexFacade.getInstance(context.project).isInContent(virtualFile)) {
      return emptyList()
    }
    val containingDirectory = context.containingDirectory
    if (containingDirectory != null) {
      val containingName = QualifiedNameFinder.findCanonicalImportPath(containingDirectory, null)
      if (containingName != null && containingName.componentCount > 0) {
        val absoluteName = containingName.append(name)
        val interpreter = findModuleForPsiElementCached(footholdFile)?.pythonInterpreterIfReady() ?: return emptyList()
        val skeletonsVirtualFile = interpreter.skeletonsDirectory() ?: return emptyList()
        val skeletonsDir = context.psiManager.findDirectory(skeletonsVirtualFile)
        return resolveModuleAt(absoluteName, skeletonsDir, context.copyWithoutForeign())
      }
    }
  }
  return emptyList()
}

@ApiStatus.Internal
fun relativeResultsForStubsFromRoots(name: QualifiedName, context: PyQualifiedNameResolveContext): List<PsiElement> {
  if (context.footholdFile !is PyiFile || context.relativeLevel <= 0) {
    return emptyList()
  }
  val containingDirectory = context.containingDirectory ?: return emptyList()
  val containingName = QualifiedNameFinder.findCanonicalImportPath(containingDirectory, null) ?: return emptyList()
  if (containingName.componentCount <= 0) {
    return emptyList()
  }
  val absoluteName = containingName.append(name)
  return resultsFromRoots(absoluteName, context.copyWithRelative(-1).copyWithRoots())
}

private fun resolveWithRelativeLevel(name: QualifiedName, context: PyQualifiedNameResolveContext): List<PsiElement> {
  val footholdFile = context.footholdFile
  if (context.relativeLevel >= 0 && footholdFile != null) {
    return resolveModuleAt(name, context.containingDirectory, context) + relativeResultsForStubsFromRoots(name, context)
  }
  return emptyList()
}

/**
 * Collects the resolve results from all available roots.
 *
 * The result contains all elements that [name] references. It does not take the root order into account.
 *
 * @param completeName the complete qualified name when [name] is a prefix of a longer qualified name.
 */
private fun resultsFromRoots(name: QualifiedName, context: PyQualifiedNameResolveContext, completeName: QualifiedName = name): List<PsiElement> {
  require(completeName.matchesPrefix(name)) { "$name must be a prefix of $completeName" }

  if (context.withoutRoots) {
    return emptyList()
  }

  val moduleResults = mutableListOf<PsiElement>()
  val sdkResults = mutableListOf<PsiElement>()

  val module = context.module
  val footholdFile = context.footholdFile
  val withoutStubs = context.withoutStubs
  val storedInterpreter = context.storedInterpreter
  val consoleInterpreter = context.foothold?.takeIf { context.visitAllModules }?.let { consoleInterpreterOf(it) }
  // The interpreter whose language level picks the typeshed stubs of the standard library: the console interpreter
  // for a context that visits all modules, otherwise the interpreter of the context or of its module.
  val languageInterpreter =
    if (context.visitAllModules) consoleInterpreter else storedInterpreter ?: module?.pythonInterpreterIfReady()
  val languageLevel = languageInterpreter?.let { PythonLanguageLevels.levelOf(context.project, it) }

  val visitor = RootVisitor { root, _, isModuleSource ->
    val results = if (isModuleSource) moduleResults else sdkResults
    if (!root.isValid ||
        languageLevel != null && PyTypeShed.isInside(root) && !PyTypeShed.maySearchForStubInRoot(completeName, root, languageLevel)
    ) {
      return@RootVisitor true
    }
    if (withoutStubs && (PyTypeShed.isInside(root) ||
                         PsiManager.getInstance(context.project).findDirectory(root)?.let { isInStubPackage(it) } == true)
    ) {
      return@RootVisitor true
    }
    results.addAll(resolveInRoot(name, root, context))
    if (isAcceptRootAsTopLevelPackage(context) && name.matchesPrefix(
        QualifiedName.fromDottedString(root.name))
    ) {
      //TODO[akniazev]: resolving from parent root. Is it still a thing for Django?
      results.addAll(resolveInRoot(name, root.parent, context))
    }
    return@RootVisitor true
  }

  when {
    context.visitAllModules -> {
      RootVisitorHost.visitRootsInAllModules(context.project, visitor)
      when {
        consoleInterpreter != null ->
          RootVisitorHost.visitInterpreterRoots(context.project, consoleInterpreter, visitor)
        footholdFile != null ->
          RootVisitorHost.visitSdkRoots(footholdFile, visitor)
      }
    }
    module != null -> {
      RootVisitorHost.visitRoots(module, false, visitor)
    }
    footholdFile != null -> {
      RootVisitorHost.visitRoots(footholdFile, visitor)
    }
    storedInterpreter != null -> {
      RootVisitorHost.visitInterpreterRoots(context.project, storedInterpreter, visitor)
    }
    else -> throw IllegalStateException()
  }
  return moduleResults + sdkResults
}

private fun isAcceptRootAsTopLevelPackage(context: PyQualifiedNameResolveContext): Boolean {
  context.module?.let { it ->
    val ref = Ref.create(false)
    PyModuleService.getInstance(it.project).forAllFacets(it) {
      if (it is PythonPathContributingFacet && it.acceptRootAsTopLevelPackage()) {
        ref.set(true)
      }
    }
    return ref.get()
  }
  return false
}

@ApiStatus.Internal
fun resolveInRoot(name: QualifiedName, root: VirtualFile, context: PyQualifiedNameResolveContext): List<PsiElement> {
  return if (root.isDirectory) {
    resolveModuleAt(name, context.psiManager.findDirectory(root), context)
  }
  else {
    emptyList()
  }
}

@ApiStatus.Internal
fun findCache(context: PyQualifiedNameResolveContext): PythonPathCache? {
  val module = context.module
  return when {
    context.visitAllModules -> null
    module != null -> PythonPathCache.getInstance(module)
    context.footholdFile != null -> {
      val interpreter = PyBuiltinCache.findInterpreterForNonModuleFile(context.footholdFile!!)
      if (interpreter != null) PythonSdkPathCache.getInstance(context.project, interpreter).pathCache else null
    }
    else -> null
  }
}

private fun isSameDirectoryResult(element: PsiElement, context: PyQualifiedNameResolveContext, name: QualifiedName): Boolean {
  if (context.relativeLevel != 0) return false
  val sameDirectoryImportsEnabled = !ResolveImportUtil.isAbsoluteImportEnabledFor(context.foothold)
  if (!sameDirectoryImportsEnabled || element !is PsiFileSystemItem) return false
  val shortestImportableQName = QualifiedNameFinder.findShortestImportableQName(element)
  if (shortestImportableQName != null) {
    return name != shortestImportableQName
  }
  else {
    val footholdDir = context.containingDirectory ?: return false
    return PsiTreeUtil.isAncestor(footholdDir, element, true)
  }
}

private fun isSameDirectoryOrRelativeImportResult(
  name: QualifiedName, directory: PsiDirectory, result: PsiElement,
  context: PyQualifiedNameResolveContext,
): Boolean {
  if (context.relativeLevel > 0) {
    return true
  }
  else {
    return PyUtil.isPackage(directory, false, null) && isSameDirectoryResult(result, context, name)
  }
}

private fun checkAccess() {
  Preconditions.checkState(ApplicationManager.getApplication().isReadAccessAllowed, "This method requires read access")
}

private fun filterTopPriorityResultsWithFallback(
  primaryResults: List<PsiElement>, fallbackResults: List<PsiElement>,
  foreignResults: List<PsiElement>, name: QualifiedName,
  context: PyQualifiedNameResolveContext,
): List<PsiElement> {
  val allResults = primaryResults + fallbackResults + foreignResults
  if (name.componentCount <= 0) return allResults
  val filteredPrimaryResults = filterTopPriorityResults(primaryResults, context.module)
  if (filteredPrimaryResults.isNotEmpty()) return filteredPrimaryResults + foreignResults
  return filterTopPriorityResults(fallbackResults, context.module) + foreignResults
}

/**
 * Filters resolved elements according to their import priority in sys.path and
 * [PEP 561](https://www.python.org/dev/peps/pep-0561/#type-checker-module-resolution-order) rules.
 */
private fun filterTopPriorityResults(resolved: List<PsiElement>, module: Module?, nextComponent: String? = null): List<PsiElement> {
  if (resolved.isEmpty()) return emptyList()

  val groupedResults = resolved.groupByTo(sortedMapOf<Priority, MutableList<PsiElement>>()) { resolvedElementPriority(it, module) }
  val skeletons = groupedResults.remove(Priority.SKELETON) ?: emptyList()

  if (groupedResults.topResultIs(Priority.NAMESPACE_PACKAGE)) return groupedResults[Priority.NAMESPACE_PACKAGE]!! + skeletons
  groupedResults.remove(Priority.NAMESPACE_PACKAGE)

  val topPriority = groupedResults.keys.firstOrNull()
  val topResult = topPriority?.let { groupedResults[it]?.firstOrNull() }
  val priorityResults = when {
    groupedResults.isEmpty() -> emptyList()
    topPriority != null && topResult != null && shouldFallbackToNextPriority(topPriority, topResult, module, nextComponent) ->
      firstResultWithFallback(groupedResults, topPriority)
    else -> listOf(groupedResults.values.first().first())
  }
  return priorityResults + skeletons
}

private fun SortedMap<Priority, MutableList<PsiElement>>.topResultIs(priority: Priority): Boolean {
  return containsKey(priority) && headMap(priority).isEmpty()
}

private fun firstResultWithFallback(results: SortedMap<Priority, MutableList<PsiElement>>, priority: Priority): List<PsiElement> {
  val first = results[priority]!!.first()
  val nextByPriority = results.tailMap(priority).values.asSequence().drop(1).take(1).flatten().firstOrNull()

  return listOfNotNull(first, nextByPriority)
}

private fun shouldFallbackToNextPriority(priority: Priority, element: PsiElement, module: Module?, nextComponent: String?): Boolean {
  return when (priority) {
    Priority.USER_STUB -> isUserFile(element, module) && isInPartialStub(element, nextComponent)
    Priority.STUB_PACKAGE -> isInPartialStub(element, nextComponent)
    // A module of a partial stub covers the whole module. Only a package can lack a submodule.
    Priority.TYPESHED -> element is PsiDirectory && PyTypeShed.isInPartialThirdPartyStubPackage(element)
    Priority.THIRD_PARTY_SDK -> true
    else -> false
  }
}

/**
 * A stub package result must keep the runtime package as a fallback when the stub does not authoritatively cover the
 * path being resolved: either the enclosing stub package is marked partial, or the next component to resolve is a
 * namespace package inside the stub (namespace packages are inherently incomplete, see PEP 561).
 */
private fun isInPartialStub(element: PsiElement, nextComponent: String?): Boolean {
  return isInPartialStubPackage(element) || (nextComponent != null && hasNamespaceSubPackage(element, nextComponent))
}

/**
 * See [https://www.python.org/dev/peps/pep-0561/#type-checker-module-resolution-order].
 */
private fun resolvedElementPriority(element: PsiElement, module: Module?): Priority {
  return when {
    isNamespacePackage(element) -> Priority.NAMESPACE_PACKAGE
    isUserFile(element, module) -> if (PyiUtil.isPyiFileOfPackage(element)) Priority.USER_STUB else Priority.USER_CODE
    isInStubPackage(element) -> Priority.STUB_PACKAGE
    isInTypeShed(element) -> Priority.TYPESHED
    isInSkeletons(element) -> Priority.SKELETON
    PyiUtil.isPyiFileOfPackage(element) -> Priority.PROVIDED_STUB
    isInInlinePackage(element, module) -> Priority.INLINE_PACKAGE
    isInProvidedSdk(element) -> Priority.THIRD_PARTY_SDK
    else -> Priority.OTHER
  }
}

@ApiStatus.Internal
fun isInSkeletons(element: PsiElement): Boolean {
  val interpreter = findModuleForPsiElementCached(element)?.pythonInterpreterIfReady() ?: return false
  val vFile = (if (element is PsiDirectory) element.virtualFile else element.containingFile?.virtualFile) ?: return false
  val skeletons = interpreter.skeletonsDirectory() ?: return false
  return VfsUtilCore.isAncestor(skeletons, vFile, false)
}

private fun isInProvidedSdk(element: PsiElement): Boolean =
  PyThirdPartySdkDetector.EP_NAME.findFirstSafe { it.isInThirdPartySdk(element) } != null

private fun isUserFile(element: PsiElement, module: Module?): Boolean {
  if (module == null || element !is PsiFileSystemItem) return false
  val virtualFile = element.virtualFile ?: return false
  return module.pyProject?.containsFile(virtualFile) == true
}

private fun isInTypeShed(element: PsiElement): Boolean {
  if (!PyiUtil.isPyiFileOfPackage(element)) return false
  val virtualFile = (element as? PsiFileSystemItem)?.virtualFile ?: return false
  return PyTypeShed.isInside(virtualFile)
}

/**
 * See [https://www.python.org/dev/peps/pep-0561/#type-checker-module-resolution-order].
 * Order is important, see [filterTopPriorityResults].
 */
private enum class Priority {
  USER_STUB, // pyi file located in user's project
  USER_CODE, // py file located in user's project
  STUB_PACKAGE, // pyi file located in some stub package
  PROVIDED_STUB, // pyi file provided with installed lib and located inside it
  INLINE_PACKAGE, // py file located in some inline package
  TYPESHED, // pyi file located in typeshed
  THIRD_PARTY_SDK, // project-specific sdk, e.g Google App Engine one
  OTHER, // other cases, e.g. py file located inside installed lib
  NAMESPACE_PACKAGE, // namespace package but may contain several entries in resolve result
  SKELETON // generated skeletons have lowest priority but are always included in the resolve result as a fallback
}
