// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections.unresolvedReference

import com.intellij.psi.PsiReference
import com.jetbrains.python.PyCustomType
import com.jetbrains.python.PyNames
import com.jetbrains.python.codeInsight.typing.PyTypingTypeProvider
import com.jetbrains.python.inspections.PyInspectionExtension
import com.jetbrains.python.psi.AccessDirection
import com.jetbrains.python.psi.PyCallExpression
import com.jetbrains.python.psi.PyCallable
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyExpression
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyKnownDecoratorUtil
import com.jetbrains.python.psi.PySubscriptionExpression
import com.jetbrains.python.psi.PyUtil
import com.jetbrains.python.psi.impl.PyCallExpressionHelper.getModuleFiles
import com.jetbrains.python.psi.impl.PyCallExpressionHelper.isModuleGetAttrSupported
import com.jetbrains.python.psi.impl.references.PyOperatorReference
import com.jetbrains.python.psi.resolve.PyResolveContext
import com.jetbrains.python.psi.types.PyCallableType
import com.jetbrains.python.psi.types.PyClassLikeType
import com.jetbrains.python.psi.types.PyClassMembersProvider
import com.jetbrains.python.psi.types.PyClassType
import com.jetbrains.python.psi.types.PyCompositeType
import com.jetbrains.python.psi.types.PyFunctionTypeImpl
import com.jetbrains.python.psi.types.PyImportedModuleType
import com.jetbrains.python.psi.types.PyModuleType
import com.jetbrains.python.psi.types.PyOverloadType
import com.jetbrains.python.psi.types.PyStructuralType
import com.jetbrains.python.psi.types.PyType
import com.jetbrains.python.psi.types.PyTypeChecker.definesGetAttr
import com.jetbrains.python.psi.types.PyTypeChecker.containsAny
import com.jetbrains.python.psi.types.PyTypeChecker.overridesGetAttr
import com.jetbrains.python.psi.types.PyTypeVarType
import com.jetbrains.python.psi.types.PyUnionType
import com.jetbrains.python.psi.types.TypeEvalContext
import com.jetbrains.python.psi.types.isAnyOrUnknown
import org.jetbrains.annotations.ApiStatus

/** The types whose unresolved attributes the inspection does not report: unknown or dynamic ones. */
@ApiStatus.Internal
class PyIgnoredUnresolvedMembers(private val context: TypeEvalContext) {
  private val resolveContext: PyResolveContext
    get() = PyResolveContext.defaultContext(context)

  fun isIgnored(type: PyType?, reference: PsiReference, name: String): Boolean {
    return when {
      type is PyTypeVarType -> isUnboundedTypeVar(type)
      type is PyUnionType -> isUnionMemberIgnored(type, reference, name)
      type is PyCompositeType -> type.members.any { isIgnored(it, reference, name) }

      type.containsAny(context = context) -> true

      type is PyStructuralType && type.isInferredFromUsages -> true
      type is PyImportedModuleType && type.importedModule.resolve() == null -> true
      type is PyCustomType && hasUnclearClassParent(type) -> true
      type is PyClassType && isDynamicClass(type, reference, name) -> true
      type is PyFunctionTypeImpl && hasUnknownAttrsDecorator(type.callable) -> true
      type is PyOverloadType && hasUnknownAttrsDecorator(type) -> true

      type is PyModuleType && isModuleGetAttrSupported(type.module) ->
        definesGetAttr(type.module, context)

      type is PyImportedModuleType && importedModuleDefinesGetAttr(type) -> true

      else -> isIgnoredByExtension(type, name)
    }
  }

  private fun importedModuleDefinesGetAttr(type: PyImportedModuleType): Boolean =
    getModuleFiles(type).any { isModuleGetAttrSupported(it) && definesGetAttr(it, context) }

  private fun isUnboundedTypeVar(type: PyTypeVarType): Boolean =
    type.bound.isAnyOrUnknown && type.defaultType == null && type.constraints.isEmpty()

  /** A strict union is ignored when no member misses the attribute, a permissive one when any member is ignored. */
  private fun isUnionMemberIgnored(type: PyUnionType, reference: PsiReference, name: String): Boolean {
    if (PyUnionType.isStrictSemanticsEnabled()) {
      return findStrictUnionMemberMissingAttribute(type, reference, name) == null
    }
    return type.members.any { isIgnored(it, reference, name) }
  }

  /** Custom type that mimics a class whose ancestors did not all resolve — too uncertain to flag. */
  private fun hasUnclearClassParent(type: PyCustomType): Boolean =
    type.typesToMimic
      .filterIsInstance<PyClassType>()
      .any { PyUtil.hasUnresolvedAncestors(it.pyClass, context) }

  /** Class participates in some dynamic-attribute mechanism (`__getattr__`, property, `@DynamicAttrs`, etc.). */
  private fun isDynamicClass(type: PyClassType, reference: PsiReference, name: String): Boolean {
    val cls = type.pyClass
    return overridesGetAttr(type, context, name) ||
           cls.findProperty(name, true, context) != null ||
           PyUtil.hasUnresolvedAncestors(cls, context) ||
           isDecoratedAsDynamic(cls) ||
           hasUnresolvedDynamicMember(type, reference, name) ||
           isAwaitOnGeneratorBasedCoroutine(name, reference, cls)
  }

  private fun hasUnknownAttrsDecorator(callable: PyCallable?): Boolean =
    callable is PyFunction && PyKnownDecoratorUtil.hasUnknownOrUpdatingAttributesDecorator(callable, context)

  /** Checks the runtime object of an overload: its implementation, or the overloads of a stub. */
  private fun hasUnknownAttrsDecorator(type: PyOverloadType): Boolean {
    val runtimeCandidates = type.impl?.get()?.let(::listOf) ?: type.items
    return runtimeCandidates.any { it is PyCallableType && hasUnknownAttrsDecorator(it.callable) }
  }

  private fun isIgnoredByExtension(type: PyType, name: String): Boolean =
    PyInspectionExtension.EP_NAME.findFirstSafe { it.ignoreUnresolvedMember(type, name, context) } != null

  fun findStrictUnionMemberMissingAttribute(type: PyType, ref: PsiReference, name: String): PyType? {
    if (type !is PyUnionType || !PyUnionType.isStrictSemanticsEnabled()) {
      return null
    }
    // The location lets a `PyModuleType` member see the submodules that the file imports (PyUnusedImportTest#testModuleAndSubmodule)
    val location = ref.element as? PyExpression
    val subscription = if (name == PyNames.GETITEM) location as? PySubscriptionExpression else null
    return type.members.firstOrNull { t ->
      t != null && !isIgnored(t, ref, name) &&
      t.resolveMember(name, location, AccessDirection.READ, resolveContext).isNullOrEmpty() &&
      !(subscription != null && t is PyClassLikeType && t.isDefinition && classObjectTakesSubscription(t, type, subscription))
    }
  }

  /** Whether [classType] takes [subscription] at runtime: `X | Y` is a `types.UnionType`, a generic class has `__class_getitem__`. */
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
    return cls.getAncestorClasses(context)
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
        return PyKnownDecoratorUtil.isResolvedToGeneratorBasedCoroutine(receiver, resolveContext, context)
      }
    }

    return false
  }

  private fun hasUnresolvedDynamicMember(type: PyClassType, reference: PsiReference, name: String): Boolean {
    val types: List<PyClassType> = listOf(type) + type.getAncestorTypes(context).filterIsInstance<PyClassType>()

    return types.any { typeToCheck ->
      PyClassMembersProvider.EP_NAME.findFirstSafe { provider ->
        provider.getMembers(typeToCheck, reference.element, context).any { it.name == name }
      } != null
    }
  }
}

private const val UNION_TYPE = "types.UnionType"
