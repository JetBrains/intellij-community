// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections.unresolvedReference

import com.google.common.collect.ImmutableSet
import com.intellij.codeInspection.LocalQuickFix
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.psi.PsiReference
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.QualifiedName
import com.intellij.util.containers.ContainerUtil
import com.intellij.util.containers.addIfNotNull
import com.jetbrains.python.PyCustomType
import com.jetbrains.python.PyNames
import com.jetbrains.python.PyNames.END_WILDCARD
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.codeInsight.PyDunderMatchArgsReference
import com.jetbrains.python.codeInsight.PySubstitutionChunkReference
import com.jetbrains.python.codeInsight.controlflow.Reachability
import com.jetbrains.python.codeInsight.controlflow.getReachabilityForInspection
import com.jetbrains.python.codeInsight.dataflow.scope.ScopeUtil
import com.jetbrains.python.codeInsight.typing.PyTypingTypeProvider
import com.jetbrains.python.documentation.docstrings.DocStringTypeReference
import com.jetbrains.python.inspections.PyInspectionExtension
import com.jetbrains.python.inspections.PyInspectionMessages
import com.jetbrains.python.inspections.PyInspectionMessages.CodifiedParam
import com.jetbrains.python.inspections.PyInspectionVisitor
import com.jetbrains.python.inspections.quickfix.PyAddFutureAnnotationsImportQuickFix
import com.jetbrains.python.inspections.quickfix.PyRenameUnresolvedRefQuickFix
import com.jetbrains.python.psi.AccessDirection
import com.jetbrains.python.psi.FutureFeature
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.psi.PsiReferenceEx
import com.jetbrains.python.psi.PyAnnotation
import com.jetbrains.python.psi.PyAugAssignmentStatement
import com.jetbrains.python.psi.PyBinaryExpression
import com.jetbrains.python.psi.PyCallExpression
import com.jetbrains.python.psi.PyCallable
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyElement
import com.jetbrains.python.psi.PyExceptPart
import com.jetbrains.python.psi.PyExpression
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyFromImportStatement
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyIfStatement
import com.jetbrains.python.psi.PyImportElement
import com.jetbrains.python.psi.PyImportStatementBase
import com.jetbrains.python.psi.PyKeywordPattern
import com.jetbrains.python.psi.PyKnownDecoratorUtil
import com.jetbrains.python.psi.PyPrefixExpression
import com.jetbrains.python.psi.PyQualifiedElement
import com.jetbrains.python.psi.PyQualifiedExpression
import com.jetbrains.python.psi.PyReferenceExpression
import com.jetbrains.python.psi.PyReferenceOwner
import com.jetbrains.python.psi.PySubscriptionExpression
import com.jetbrains.python.psi.PyTargetExpression
import com.jetbrains.python.psi.PyTryExceptStatement
import com.jetbrains.python.psi.PyTryPart
import com.jetbrains.python.psi.PyUtil
import com.jetbrains.python.psi.impl.PyBuiltinCache
import com.jetbrains.python.psi.impl.PyCallExpressionHelper.getModuleFiles
import com.jetbrains.python.psi.impl.PyCallExpressionHelper.isModuleGetAttrSupported
import com.jetbrains.python.psi.impl.PyImportStatementNavigator
import com.jetbrains.python.psi.impl.references.PyFromImportNameReference
import com.jetbrains.python.psi.impl.references.PyImportReference
import com.jetbrains.python.psi.impl.references.PyOperatorReference
import com.jetbrains.python.psi.impl.references.hasattr.PyHasAttrHelper
import com.jetbrains.python.psi.resolve.PyForwardReferenceResolveProvider
import com.jetbrains.python.psi.resolve.PyResolveContext
import com.jetbrains.python.psi.resolve.PyResolveUtil
import com.jetbrains.python.psi.types.PyCallableType
import com.jetbrains.python.psi.types.PyClassLikeType
import com.jetbrains.python.psi.types.PyClassMembersProvider
import com.jetbrains.python.psi.types.PyClassType
import com.jetbrains.python.psi.types.PyCompositeType
import com.jetbrains.python.psi.types.PyFunctionTypeImpl
import com.jetbrains.python.psi.types.PyImportedModuleType
import com.jetbrains.python.psi.types.PyModuleType
import com.jetbrains.python.psi.types.PyOverloadType
import com.jetbrains.python.psi.types.PySelfType
import com.jetbrains.python.psi.types.PyStructuralType
import com.jetbrains.python.psi.types.PyType
import com.jetbrains.python.psi.types.PyTypeChecker.definesGetAttr
import com.jetbrains.python.psi.types.PyTypeChecker.isUnknown
import com.jetbrains.python.psi.types.PyTypeChecker.overridesGetAttr
import com.jetbrains.python.psi.types.PyTypeUtil.toStream
import com.jetbrains.python.psi.types.PyTypeVarType
import com.jetbrains.python.psi.types.PyUnionType
import com.jetbrains.python.psi.types.TypeEvalContext
import com.jetbrains.python.psi.types.isAnyOrUnknown
import com.jetbrains.python.psi.types.isUnknown
import one.util.streamex.StreamEx
import org.jetbrains.annotations.ApiStatus
import java.util.Collections

@ApiStatus.Internal
class PyUnresolvedReferencesVisitor(
  holder: ProblemsHolder?,
  ignoredIdentifiers: List<String>,
  context: TypeEvalContext,
  @Suppress("UNUSED_PARAMETER") languageLevel: LanguageLevel,  // kept for binary compat with Java subclasses
  private val myStrictClassAttributes: Boolean,
  private val myStrictInstanceAttributes: Boolean,
  private val quickFixes: PyUnresolvedReferenceQuickFixes,
) : PyInspectionVisitor(holder, context) {
  private val myIgnoredIdentifiers: ImmutableSet<String> = ImmutableSet.copyOf(ignoredIdentifiers)

  @Volatile
  private var myIsEnabled: Boolean? = null
  private val myUnresolvedRefs: MutableList<PyPackageInstallAllProblemInfo> = Collections.synchronizedList(ArrayList())

  override fun visitPyTargetExpression(node: PyTargetExpression) {
    // Augmented assignments (e.g., `x += 1`) do have a target expression,
    // but for historical reasons it is not represented in the PSI, so delegate to the base visitor for general reference checks
    if (node.parent is PyAugAssignmentStatement) {
      super.visitPyTargetExpression(node)
    }

    checkAttributeAssignment(node)
  }

  private fun checkAttributeAssignment(node: PyQualifiedExpression) {
    val qualifier = node.qualifier ?: return
    val attrName = node.referencedName ?: return
    val type = replaceSelfWithItsScopeClass(myTypeEvalContext.getType(qualifier)) ?: return
    val anchor = node.nameElement?.psi ?: node

    if (type is PyClassLikeType && !type.isAttributeWritable(attrName, myTypeEvalContext)) {
      registerProblem(anchor,
                      PyPsiBundle.problemMessage("INSP.unresolved.refs.class.object.has.no.attribute", type.name, attrName))
      return
    }

    if (type !is PyClassType) return
    if (PyUtil.isObjectClass(type.pyClass)) return

    val isDefinition = type.isDefinition
    val strictCheckEnabled = if (isDefinition) myStrictClassAttributes else myStrictInstanceAttributes
    if (!strictCheckEnabled) return

    if (!ContainerUtil.isEmpty(type.resolveMember(attrName, node as? PyExpression,
                                                  AccessDirection.READ, resolveContext))) return
    if (isDeclaredInSlots(type, attrName)) return
    // Instance-side: user-defined `__setattr__` accepts any name.
    if (!isDefinition && overridesSetAttr(type.pyClass)) return
    val reference = node.reference
    if (reference != null && ignoreUnresolvedMemberForType(type, reference, attrName)) return

    registerProblem(anchor,
                    PyPsiBundle.problemMessage("INSP.unresolved.refs.unresolved.attribute.for.class", attrName, type.name),
                    ProblemHighlightType.WARNING)
  }

  private fun overridesSetAttr(cls: PyClass): Boolean {
    val setAttr = cls.findMethodByName("__setattr__", true, myTypeEvalContext)
    return setAttr != null && !PyBuiltinCache.getInstance(cls).isBuiltin(setAttr)
  }

  override fun visitPyElement(node: PyElement) {
    super.visitPyElement(node)
    if (node is PyReferenceOwner) {
      val resolveContext = PyResolveContext.defaultContext(myTypeEvalContext)
      processReference(node, node.getReference(resolveContext))
    }
    else {
      for (reference in node.references) {
        processReference(node, reference)
      }
    }
  }

  private fun processReference(node: PyElement, reference: PsiReference?) {
    if (!isEnabled(node) || reference == null || reference.isSoft) {
      return
    }
    val guard: PyExceptPart? = getImportErrorGuard(node)
    if (guard != null) {
      return
    }
    if (node is PyQualifiedExpression) {
      val qualifier = node.qualifier
      val name = node.name
      if (qualifier != null && name != null && PyHasAttrHelper.getNamesFromHasAttrs(node, qualifier).contains(name)) {
        return
      }
    }
    var target: PsiElement? = null
    val unresolved: Boolean
    if (reference is PsiPolyVariantReference) {
      val resolveResults = reference.multiResolve(false)
      unresolved = (resolveResults.size == 0)
      for (resolveResult in resolveResults) {
        if (target == null && resolveResult.isValidResult) {
          target = resolveResult.element
        }
      }
    }
    else {
      target = reference.resolve()
      unresolved = (target == null)
    }
    if (unresolved) {
      val ignoreUnresolved = ignoreUnresolved(node, reference) ||
                             node.getReachabilityForInspection(myTypeEvalContext) != Reachability.REACHABLE
      if (!ignoreUnresolved) {
        var severity = if (reference is PsiReferenceEx)
          reference.getUnresolvedHighlightSeverity(myTypeEvalContext)
        else
          HighlightSeverity.ERROR
        if (severity == null) {
          if (isAwaitCallToImportedNonAsyncFunction(reference)) {
            // special case: type of prefixExpression.getQualifier() is null but we want to check whether the called function is async
            severity = HighlightSeverity.WEAK_WARNING
          }
        }
        if (severity == null) return
        registerUnresolvedReferenceProblem(node, reference, severity)
      }
    }
    else if (reference is PyImportReference &&
             target is PsiFile && target === reference.element.containingFile &&
             !isReExportInPackageInit(node, target)) {
      registerProblem(node, PyPsiBundle.message("INSP.unresolved.refs.import.resolves.to.its.containing.file"))
    }
    // If an attribute was resolved on some members of a union, we still need to report those where it doesn't exist
    else if (PyUnionType.isStrictSemanticsEnabled() && node is PyQualifiedExpression) {
      val referencedName = node.referencedName ?: return
      // operators on binary/augmented expressions are handled by PyTypeCheckerInspection.
      if (node !is PyAugAssignmentStatement && node !is PyBinaryExpression) {
        checkStrictUnionQualifierAttributeReference(node, reference, referencedName, target)
      }
    }
  }

  private data class StrictUnionMissingMember(
    val unionMemberType: PyType,
    val attributeName: String,
  )

  private fun checkStrictUnionQualifierAttributeReference(
    node: PyQualifiedExpression,
    reference: PsiReference,
    referencedName: String,
    target: PsiElement?,
  ) {
    val qualifier = if (reference is PyOperatorReference && target is PyCallable) reference.getReceiver(target) else node.qualifier
    val qualifierType = qualifier?.let { myTypeEvalContext.getType(it) }
    if (qualifierType !is PyUnionType) return
    val missing = findStrictUnionMemberMissingAttribute(qualifierType, reference, referencedName) ?: return
    reportStrictUnionMissingMembers(node, reference, qualifierType,
                                    listOf(StrictUnionMissingMember(missing, referencedName)))
  }

  private fun reportStrictUnionMissingMembers(
    node: PyQualifiedExpression,
    reference: PsiReference,
    containingUnion: PyUnionType,
    missingMembers: List<StrictUnionMissingMember>,
  ) {
    val unionRender = CodifiedParam.ofType(containingUnion, node, myTypeEvalContext)

    for ((unionMemberType, attributeName) in missingMembers.distinct()) {
      val memberRender = CodifiedParam.ofType(unionMemberType, node, myTypeEvalContext)
      val message = PyPsiBundle.problemMessage(
        "INSP.unresolved.refs.unresolved.attribute.in.union.type",
        memberRender,
        unionRender,
        attributeName,
      )

      registerProblem(
        node,
        message,
        ProblemHighlightType.WEAK_WARNING,
        null,
        rangeInElement = reference.rangeInElement,
      )
    }
  }

  private fun isAwaitCallToImportedNonAsyncFunction(reference: PsiReference): Boolean {
    val prefixExpression = reference.element as? PyPrefixExpression ?: return false
    if (PyNames.DUNDER_AWAIT != prefixExpression.operator.specialMethodName) return false
    val callExpression = getReferenceQualifierOrImportSource(reference) as? PyCallExpression ?: return false
    val callees = callExpression.multiResolveCalleeFunction(PyResolveContext.defaultContext(myTypeEvalContext))
    return callees.isNotEmpty() && callees.none { it is PyFunction && it.isAsync } // no signature is declared async -> warning
  }

  private fun registerUnresolvedReferenceProblem(node: PyElement, reference: PsiReference, severity: HighlightSeverity) {
    val spec = buildProblemSpec(node, reference, severity) ?: return
    val fixes: MutableList<LocalQuickFix> = ArrayList()
    val reference = spec.reference
    val element = spec.element
    if (reference is PsiReferenceEx) {
      fixes.addAll(reference.getQuickFixes(myTypeEvalContext))
    }
    if (element is PyReferenceExpression && !element.isQualified) {
      fixes.addIfNotNull(getTrueFalseQuickFix(spec.refText))
      fixes.addAll(getAddSelfFixes(myTypeEvalContext, spec.node, element))
      fixes.addIfNotNull(getCreateFunctionQuickFix(element))
      fixes.addIfNotNull(getAddParameterQuickFix(spec.refName, element))
      fixes.addIfNotNull(getAddFutureAnnotationsImportQuickFix(element))
      fixes.add(PyRenameUnresolvedRefQuickFix())
    }
    if (spec.qualifierType != null) {
      fixes.addAll(getCreateMemberFromUsageFixes(myTypeEvalContext, spec.qualifierType, reference, spec.refText))
    }
    if (spec.fallbackToUnqualifiedFix) {
      fixes.addAll(quickFixes.getAutoImportFixes(spec.node, reference, element))
      fixes.addIfNotNull(getCreateClassFix(myTypeEvalContext, spec.refText, element))
    }
    val hlType = computeHighlightType(spec.severity)
    fixes.addAll(quickFixes.getImportStatementQuickFixes(spec.element))
    fixes.addAll(quickFixes.getAddIgnoredIdentifierQuickFixes(spec.qualifiedNames))
    val installPackageQuickFixes = quickFixes.getInstallPackageQuickFixes(spec.node, spec.reference, spec.refName)
    val installAll = installPackageQuickFixes.isNotEmpty()
    if (installAll) {
      fixes.addAll(installPackageQuickFixes)
      myUnresolvedRefs.add(PyPackageInstallAllProblemInfo(spec.node, spec.message, hlType, spec.refName, fixes))
    }
    fixes.addIfNotNull(quickFixes.getAddSourceRootQuickFix(spec.node))
    // PySubstitutionChunkReference: install-all only, no direct registerProblem.
    if (spec.reference is PySubstitutionChunkReference) return
    quickFixes.getPluginQuickFixes(fixes, spec.reference)
    if (!installAll) {
      registerProblem(spec.node, spec.message, hlType, *fixes.toTypedArray<LocalQuickFix>(), rangeInElement = spec.rangeInElement)
    }
  }

  /**
   * Offers `from __future__ import annotations` for a name in an annotation that the import makes resolvable,
   * for example a method that returns its own class. With the import, [PyForwardReferenceResolveProvider] resolves the name.
   */
  private fun getAddFutureAnnotationsImportQuickFix(reference: PyReferenceExpression): LocalQuickFix? {
    val languageLevel = LanguageLevel.forElement(reference)
    if (languageLevel.isOlderThan(LanguageLevel.PYTHON37) || languageLevel.isAtLeast(LanguageLevel.PYTHON314)) return null
    val file = reference.containingFile as? PyFile ?: return null
    if (file.hasImportFromFuture(FutureFeature.ANNOTATIONS)) return null
    if (PsiTreeUtil.getParentOfType(reference, PyAnnotation::class.java) == null) return null
    val name = reference.referencedName ?: return null
    val owner = ScopeUtil.getScopeOwner(reference) ?: return null
    return if (PyResolveUtil.resolveLocally(owner, name).isNotEmpty()) PyAddFutureAnnotationsImportQuickFix() else null
  }

  private fun buildProblemSpec(initialNode: PyElement, reference: PsiReference, initialSeverity: HighlightSeverity): ProblemSpec? {
    if (reference is DocStringTypeReference) return null

    val element = reference.element
    val rangeInElement = reference.rangeInElement
    val text = element.text
    val refText = if (rangeInElement.startOffset >= 0 && rangeInElement.endOffset > 0) rangeInElement.substring(text) else text
    // Operator refs (e.g. `not x`) have null `referencedName`; do not fall back to refText, the empty-check below must fire.
    val refName: String? = if (element is PyQualifiedElement) element.referencedName else refText
    if (refName.isNullOrEmpty()) return null

    val qualifiedNames = getCanonicalNames(reference, myTypeEvalContext)
    if (isIgnoredIdentifier(qualifiedNames, refName)) return null

    if (element is PyKeywordPattern) {
      val classPattern = element.containingClassPattern
      if (classPattern != null) {
        val classType = myTypeEvalContext.getType(classPattern) as? PyClassType
        if (classType != null && classType.getMemberNames(true, myTypeEvalContext).contains(refName)) return null
      }
    }

    var node: PyElement = initialNode
    var severity = initialSeverity
    var message: PyInspectionMessages.ProblemMessage? = null
    var resolvedRange = rangeInElement

    if (element is PyReferenceExpression) {
      when {
        PyNames.COMPARISON_OPERATORS.contains(refName) -> return null
        !element.isQualified && element.getReachabilityForInspection(myTypeEvalContext) != Reachability.REACHABLE -> return null
        PyModuleType.getPossibleInstanceMembers().contains(refName) -> return null

        PsiTreeUtil.getParentOfType(PsiTreeUtil.getParentOfType(node, PyImportElement::class.java),
                                    PyTryExceptStatement::class.java, PyIfStatement::class.java) != null -> {
          severity = HighlightSeverity.WEAK_WARNING
          message = PyPsiBundle.problemMessage("INSP.unresolved.refs.module.not.found", refText)
          // TODO: mark the node so that future references pointing to it won't result in a error, but in a warning
        }
      }
    }

    if (reference is PsiReferenceEx && message == null) {
      reference.unresolvedDescription?.let { message = PyInspectionMessages.ProblemMessage(it, it) }
    }

    var qualifierType: PyType? = null
    var fallbackToUnqualifiedFix = false

    if (message == null) {
      if (element is PyQualifiedExpression) {
        // TODO: Add __qualname__ for Python 3.3 to the skeleton of <class 'object'>, introduce a pseudo-class skeleton for
        // <class 'function'>
        if ("__qualname__" == refText && !LanguageLevel.forElement(element).isPython2) return null
        if (PyNames.COMPARISON_OPERATORS.contains(refName)) return null
      }

      var markedQualified = false
      val qualifier = getReferenceQualifierOrImportSource(reference)
      if (qualifier != null) {
        val type = replaceSelfWithItsScopeClass(myTypeEvalContext.getType(qualifier))
        if (!type.isUnknown) {
          if (ignoreUnresolvedMemberForType(type, reference, refName) || isDeclaredInSlots(type, refName)) return null
          qualifierType = type
          if (type is PyClassLikeType) {
            if (reference is PyOperatorReference) {
              var className = type.name
              if (type.isDefinition) {
                className = type.getMetaClassType(myTypeEvalContext, true)?.name ?: className
              }
              message = PyPsiBundle.problemMessage("INSP.unresolved.refs.class.does.not.define.operator",
                                                   className, refName, reference.readableOperatorName)
            }
            else {
              // TODO use proper type rendering here
              message = PyPsiBundle.problemMessage("INSP.unresolved.refs.unresolved.attribute.for.class", refText, type.name)
            }
          }
          else {
            val unionMemberWithoutAttr = findStrictUnionMemberMissingAttribute(type, reference, refName)
            if (unionMemberWithoutAttr != null) {
              val unionTypeRender = CodifiedParam.ofType(type, element, myTypeEvalContext)
              val unionMemberRender = CodifiedParam.ofType(unionMemberWithoutAttr, element, myTypeEvalContext)
              message = PyPsiBundle.problemMessage("INSP.unresolved.refs.unresolved.attribute.in.union.type",
                                                   unionMemberRender, unionTypeRender, refName)
              severity = HighlightSeverity.WEAK_WARNING
            }
            else {
              message = PyPsiBundle.problemMessage("INSP.unresolved.refs.cannot.find.reference.in.type", refText,
                                                   typeNameInMessage(type, qualifier))
            }
          }
          markedQualified = true
        }
        else {
          if (isAwaitCallToImportedNonAsyncFunction(reference)) {
            message = PyPsiBundle.problemMessage("INSP.await.call.on.imported.untyped.function", qualifier.text)
            node = qualifier // show warning on the function call
            resolvedRange = TextRange.create(0, qualifier.textRange.length)
            markedQualified = true
          }
          else if (reference is PyDunderMatchArgsReference) {
            markedQualified = true
          }
        }
      }

      if (!markedQualified) {
        message = PyPsiBundle.problemMessage("INSP.unresolved.refs.unresolved.reference", refText)
        fallbackToUnqualifiedFix = true
      }
    }

    val finalMessage = message ?: return null
    return ProblemSpec(node, element, reference, resolvedRange, refName, refText,
                       finalMessage, severity, qualifiedNames, qualifierType, fallbackToUnqualifiedFix)
  }

  private fun isIgnoredIdentifier(qualifiedNames: List<QualifiedName>, refName: String): Boolean {
    for (name in qualifiedNames) {
      val canonicalName = name.toString()
      myIgnoredIdentifiers.forEach { ignored ->
        if (ignored.endsWith(END_WILDCARD)) {
          val prefix = ignored.substring(0, ignored.length - END_WILDCARD.length)
          if (canonicalName.startsWith(prefix)) return true
        }
        else if (canonicalName == ignored) return true
      }
    }
    // Legacy non-qualified ignore patterns.
    return myIgnoredIdentifiers.contains(refName)
  }

  private fun computeHighlightType(severity: HighlightSeverity): ProblemHighlightType {
    return when (severity) {
      HighlightSeverity.WARNING -> ProblemHighlightType.GENERIC_ERROR_OR_WARNING
      HighlightSeverity.WEAK_WARNING -> ProblemHighlightType.WEAK_WARNING
      HighlightSeverity.ERROR -> ProblemHighlightType.GENERIC_ERROR
      else -> ProblemHighlightType.LIKE_UNKNOWN_SYMBOL
    }
  }

  private fun isDeclaredInSlots(type: PyType, attrName: String): Boolean {
    return type.toStream()
      .select(PyClassType::class.java)
      .map { it.pyClass }
      .flatMap { cls -> StreamEx.of(cls).append(cls.getAncestorClasses(myTypeEvalContext)) }
      .nonNull()
      .filter { it.isNewStyleClass(myTypeEvalContext) }
      .flatCollection { it.ownSlots }
      .anyMatch { it == attrName }
  }

  private fun ignoreUnresolvedMemberForType(type: PyType?, reference: PsiReference, name: String): Boolean {
    return when {
      type is PyTypeVarType -> isUnboundedTypeVar(type)
      type is PyUnionType -> isUnionMemberIgnored(type, reference, name)
      type is PyCompositeType -> type.members.any { ignoreUnresolvedMemberForType(it, reference, name) }

      // Unknown / Any-ish types: do not emit anything, we have no information to be confident.
      isUnknown(type, myTypeEvalContext) -> true

      type is PyStructuralType && type.isInferredFromUsages -> true
      type is PyImportedModuleType && type.importedModule.resolve() == null -> true
      type is PyCustomType && hasUnclearClassParent(type) -> true
      type is PyClassType && isDynamicClass(type, reference, name) -> true
      type is PyFunctionTypeImpl && hasUnknownAttrsDecorator(type.callable) -> true
      type is PyOverloadType && hasUnknownAttrsDecorator(type) -> true

      type is PyModuleType && isModuleGetAttrSupported(type.module) ->
        definesGetAttr(type.module, myTypeEvalContext)

      type is PyImportedModuleType && importedModuleDefinesGetAttr(type) -> true

      else -> isIgnoredByExtension(type, name)
    }
  }

  private fun importedModuleDefinesGetAttr(type: PyImportedModuleType): Boolean =
    getModuleFiles(type).any { isModuleGetAttrSupported(it) && definesGetAttr(it, myTypeEvalContext) }

  private fun isUnboundedTypeVar(type: PyTypeVarType): Boolean =
    type.bound.isAnyOrUnknown && type.defaultType == null && type.constraints.isEmpty()

  /**
   * Under strict-union semantics a union is ignored only when every member resolves the attribute
   * — otherwise (e.g. `x: int | Any`) the missing-on-one-arm case is still reported. Under permissive
   * semantics, ignoring any one member is enough.
   */
  private fun isUnionMemberIgnored(type: PyUnionType, reference: PsiReference, name: String): Boolean {
    if (PyUnionType.isStrictSemanticsEnabled()) {
      // There is no union member for which the unresolved attribute shouldn't be ignored (e.g. `Any` in `int | Any`)
      return findStrictUnionMemberMissingAttribute(type, reference, name) == null
    }
    return type.members.any { ignoreUnresolvedMemberForType(it, reference, name) }
  }

  /** Custom type that mimics a class whose ancestors did not all resolve — too uncertain to flag. */
  private fun hasUnclearClassParent(type: PyCustomType): Boolean =
    type.typesToMimic
      .filterIsInstance<PyClassType>()
      .any { PyUtil.hasUnresolvedAncestors(it.pyClass, myTypeEvalContext) }

  /** Class participates in some dynamic-attribute mechanism (`__getattr__`, property, `@DynamicAttrs`, etc.). */
  private fun isDynamicClass(type: PyClassType, reference: PsiReference, name: String): Boolean {
    val cls = type.pyClass
    return overridesGetAttr(type, myTypeEvalContext, name) ||
           cls.findProperty(name, true, myTypeEvalContext) != null ||
           PyUtil.hasUnresolvedAncestors(cls, myTypeEvalContext) ||
           isDecoratedAsDynamic(cls) ||
           hasUnresolvedDynamicMember(type, reference, name, myTypeEvalContext) ||
           isAwaitOnGeneratorBasedCoroutine(name, reference, cls)
  }

  private fun hasUnknownAttrsDecorator(callable: PyCallable?): Boolean =
    callable is PyFunction && PyKnownDecoratorUtil.hasUnknownOrUpdatingAttributesDecorator(callable, myTypeEvalContext)

  /**
   * Checks the object that the overloaded name binds to at runtime: the implementation, or the overloads of a stub.
   * A substituted overload of a method holds plain callable types, so the function comes from [PyCallableType.getCallable].
   */
  private fun hasUnknownAttrsDecorator(type: PyOverloadType): Boolean {
    val runtimeCandidates = type.impl?.get()?.let(::listOf) ?: type.items
    return runtimeCandidates.any { it is PyCallableType && hasUnknownAttrsDecorator(it.callable) }
  }

  /**
   * The name of [type] in "Cannot find reference". An overloaded function searches its members in the runtime class
   * of its implementation, such as `FunctionType`, so the message names that class. Without that class it names the
   * implementation, as for a function that is not overloaded.
   */
  private fun typeNameInMessage(type: PyType, qualifier: PyExpression?): String? {
    if (type !is PyOverloadType) return type.name
    val runtimeType = type.runtimeType as? PyCallableType ?: return type.name
    return PyUtil.selectCallableTypeRuntimeClass(runtimeType, qualifier, myTypeEvalContext)?.name ?: runtimeType.name
  }

  private fun isIgnoredByExtension(type: PyType, name: String): Boolean =
    PyInspectionExtension.EP_NAME.findFirstSafe { it.ignoreUnresolvedMember(type, name, myTypeEvalContext) } != null

  private fun findStrictUnionMemberMissingAttribute(type: PyType, ref: PsiReference, name: String): PyType? {
    if (type !is PyUnionType || !PyUnionType.isStrictSemanticsEnabled()) {
      return null
    }
    // In cases like the following (see PyUnusedImportTest#testModuleAndSubmodule):
    //
    // import pkg.mod
    // import pkg
    // pkg.mod
    //     ^
    //
    // The type of `pkg` is a union of PyModuleType('pkg/__init__.py') and PyImportedModuleType('import pkg').
    // Only the last one owns the attribute `mod` directly, and the first needs a location to inspect imports
    // of this module in the file the original reference belongs to.
    val location = ref.element as? PyExpression
    val subscription = if (name == PyNames.GETITEM) location as? PySubscriptionExpression else null
    return type.members.firstOrNull { t ->
      t != null && !ignoreUnresolvedMemberForType(t, ref, name) &&
      t.resolveMember(name, location, AccessDirection.READ, resolveContext).isNullOrEmpty() &&
      !(subscription != null && t is PyClassLikeType && t.isDefinition && classObjectTakesSubscription(t, type, subscription))
    }
  }

  /**
   * Checks that the class object [classType], a member of [union], takes the subscription [subscription] at run time.
   * The value of `X | Y` is a `types.UnionType`, and it takes the subscription of the union, as in `Alias[T]`.
   * Then the class objects in the union only show the members of `X | Y`.
   * A generic class takes the subscription with `__class_getitem__`.
   */
  private fun classObjectTakesSubscription(
    classType: PyClassLikeType,
    union: PyUnionType,
    subscription: PySubscriptionExpression,
  ): Boolean {
    if (union.members.any { it is PyClassType && !it.isDefinition && it.classQName == UNION_TYPE }) return true
    return !classType.resolveMember(PyNames.CLASS_GETITEM, subscription, AccessDirection.READ, resolveContext).isNullOrEmpty()
  }

  private fun isDecoratedAsDynamic(cls: PyClass): Boolean {
    if (hasDynamicAttrsDocstring(cls)) return true
    return cls.getAncestorClasses(myTypeEvalContext)
      .any { it != null && hasDynamicAttrsDocstring(it) }
  }

  private fun hasDynamicAttrsDocstring(cls: PyClass): Boolean =
    cls.docStringValue?.contains("@DynamicAttrs") == true

  private fun isAwaitOnGeneratorBasedCoroutine(name: String, reference: PsiReference, cls: PyClass): Boolean {
    if (PyNames.DUNDER_AWAIT == name &&
        reference is PyOperatorReference &&
        PyTypingTypeProvider.GENERATOR == cls.qualifiedName
    ) {
      val receiver = reference.getReceiver(null)

      if (receiver is PyCallExpression) {
        return PyKnownDecoratorUtil.isResolvedToGeneratorBasedCoroutine(receiver, resolveContext, myTypeEvalContext)
      }
    }

    return false
  }

  private fun isEnabled(anchor: PsiElement): Boolean {
    var enabled = myIsEnabled
    if (enabled == null) {
      enabled = overriddenUnresolvedReferenceInspection(anchor.containingFile) ?: true
      myIsEnabled = enabled
    }
    return enabled
  }

  fun addInstallAllImports() {
    val refNamesCount = myUnresolvedRefs.distinctBy { it.refName }.size
    val installAllPackageQuickFixes = quickFixes.getInstallAllPackagesQuickFix(myUnresolvedRefs)
    for ((psiElement, message, highlightType, _, fixes) in myUnresolvedRefs) {
      val quickFixes = fixes.toMutableList()
      if (refNamesCount > 1) {
        quickFixes.addIfNotNull(installAllPackageQuickFixes)
      }
      registerProblem(psiElement, message, highlightType, *quickFixes.toTypedArray())
    }
  }

  private fun ignoreUnresolved(node: PyElement, reference: PsiReference): Boolean =
    PyInspectionExtension.EP_NAME.findFirstSafe { it.ignoreUnresolvedReference(node, reference, myTypeEvalContext) } != null

  private data class ProblemSpec(
    val node: PyElement,
    val element: PsiElement,
    val reference: PsiReference,
    val rangeInElement: TextRange,
    val refName: String,
    val refText: String,
    val message: PyInspectionMessages.ProblemMessage,
    val severity: HighlightSeverity,
    val qualifiedNames: List<QualifiedName>,
    val qualifierType: PyType?,
    val fallbackToUnqualifiedFix: Boolean,
  )

  companion object {
    private fun replaceSelfWithItsScopeClass(type: PyType?): PyType? {
      return if (type is PySelfType) type.scopeClassType else type
    }

    private fun overriddenUnresolvedReferenceInspection(file: PsiFile): Boolean? {
      return PyInspectionExtension.EP_NAME.computeSafeIfAny { it.overrideUnresolvedReferenceInspection(file) }
    }

    private fun getImportErrorGuard(node: PyElement?): PyExceptPart? {
      val importStatement = PsiTreeUtil.getParentOfType(node, PyImportStatementBase::class.java)
      if (importStatement != null) {
        val tryPart = PsiTreeUtil.getParentOfType(node, PyTryPart::class.java)
        if (tryPart != null) {
          val tryExceptStatement = PsiTreeUtil.getParentOfType(tryPart, PyTryExceptStatement::class.java)
          if (tryExceptStatement != null) {
            for (exceptPart in tryExceptStatement.exceptParts) {
              val expr = exceptPart.exceptClass
              if (expr != null && "ImportError" == expr.name) {
                return exceptPart
              }
            }
          }
        }
      }
      return null
    }

    /** Self-imports inside `__init__.py` are a deliberate re-export pattern — not a "resolves to itself" warning. */
    private fun isReExportInPackageInit(node: PyElement?, target: PsiFile): Boolean =
      PyImportStatementNavigator.getImportStatementByElement(node) == null && target.name == PyNames.INIT_DOT_PY

    private fun getReferenceQualifierOrImportSource(reference: PsiReference): PyExpression? {
      val element = reference.element
      if (element is PyQualifiedElement) {
        element.qualifier?.let { return it }
      }
      if (reference is PyFromImportNameReference) {
        return PsiTreeUtil.getParentOfType(element, PyFromImportStatement::class.java)?.importSource
      }
      return null
    }

    private fun hasUnresolvedDynamicMember(
      type: PyClassType,
      reference: PsiReference,
      name: String, typeEvalContext: TypeEvalContext,
    ): Boolean {
      val types: List<PyClassType> = listOf(type) + type.getAncestorTypes(typeEvalContext).filterIsInstance<PyClassType>()

      return types.any { typeToCheck ->
        PyClassMembersProvider.EP_NAME.findFirstSafe { provider ->
          provider.getMembers(typeToCheck, reference.element, typeEvalContext).any { it.name == name }
        } != null
      }
    }
  }
}

private const val UNION_TYPE = "types.UnionType"
