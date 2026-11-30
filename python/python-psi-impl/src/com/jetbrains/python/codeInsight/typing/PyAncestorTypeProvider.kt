// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.codeInsight.typing

import com.intellij.openapi.util.Ref
import com.jetbrains.python.PyNames
import com.jetbrains.python.psi.PyCallable
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyNamedParameter
import com.jetbrains.python.psi.search.PySuperMethodsSearch
import com.jetbrains.python.psi.types.PyFunctionType
import com.jetbrains.python.psi.types.PyType
import com.jetbrains.python.psi.types.PyTypeProviderBase
import com.jetbrains.python.psi.types.TypeEvalContext
import com.jetbrains.python.pyi.PyiUtil
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
class PyAncestorTypeProvider : PyTypeProviderBase() {

  override fun getParameterType(param: PyNamedParameter, func: PyFunction, context: TypeEvalContext): Ref<PyType>? {
    val superFunctionType = getOverriddenFunctionType(func, context)

    if (superFunctionType != null) {
      val superFunctionTypeRemovedSelf = superFunctionType.dropSelf(context)
      val parameters = superFunctionTypeRemovedSelf.getParameters(context)
      parameters?.forEach {
        val parameterName = it.name
        val sameKind = it.isPositionalContainer == param.isPositionalContainer && it.isKeywordContainer == param.isKeywordContainer
        if (parameterName != null && parameterName == param.name && sameKind) {
          it.getType(context)?.let { return Ref(it) }
        }
      }
    }
    return null
  }

  override fun getReturnType(callable: PyCallable, context: TypeEvalContext): Ref<PyType>? {
    if (callable is PyFunction) {
      val typeFromSupertype = getReturnTypeFromSupertype(callable, context)
      if (typeFromSupertype != null) {
        return typeFromSupertype
      }
    }
    return null
  }
}


private fun getOverriddenFunctionType(function: PyFunction, context: TypeEvalContext): PyFunctionType? {
  val overriddenFunction = getOverriddenFunction(function, context)
  if (overriddenFunction != null) {
    val type = context.getType(overriddenFunction)
    if (type is PyFunctionType) {
      return type
    }
  }
  return null
}


private fun getOverriddenFunction(function: PyFunction, context: TypeEvalContext): PyFunction? {
  val superMethodSearchQuery = PySuperMethodsSearch.search(function, context)
  val firstSuperMethod = superMethodSearchQuery.findFirst() as? PyFunction ?: return null

  val decoratorList = firstSuperMethod.decoratorList
  if (decoratorList != null) {
    if (decoratorList.decorators
        .mapNotNull { it.name }
        .any { it == PyNames.OVERLOAD }) {
      return null
    }
  }

  if (propertyAccessorKind(firstSuperMethod) != propertyAccessorKind(function)) return null

  val superClass = firstSuperMethod.containingClass
  return if (superClass != null && PyNames.OBJECT != superClass.name) {
    firstSuperMethod
  }
  else null
}

/**
 * [PyNames.SETTER] or [PyNames.DELETER] for an accessor that a decorator like `@name.setter` defines, `null` for other methods.
 * A getter and its setter have the same name, so the search for an overridden method can find either of them.
 */
private fun propertyAccessorKind(function: PyFunction): String? =
  function.decoratorList?.decorators?.firstNotNullOfOrNull { decorator ->
    decorator.qualifiedName
      ?.takeIf { it.componentCount > 1 }
      ?.lastComponent
      ?.takeIf { it == PyNames.SETTER || it == PyNames.DELETER }
  }

/**
 * Get function return type from supertype.
 *
 * The only source of type information in current implementation is annotation. This is to avoid false positives,
 * that may arise from non direct type estimations (not from annotation, nor form type comments).
 *
 * TODO: switch to return type direct usage when type information source will be available.
 */
internal fun getReturnTypeFromSupertype(function: PyFunction, context: TypeEvalContext): Ref<PyType>? {
  val overriddenFunction = getOverriddenFunction(function, context)

  // The overloads of an implementation give its return type.
  if (overriddenFunction != null && PyiUtil.getOverloads(function, context).isEmpty()) {
    val superFunctionAnnotation = PyTypingTypeProvider.getReturnTypeAnnotation(overriddenFunction, context)
    if (superFunctionAnnotation != null) {
      val typeRef = PyTypingTypeProvider.getType(superFunctionAnnotation, context)
      if (typeRef != null && function.isAsync == overriddenFunction.isAsync) {
        return Ref.create(PyTypingTypeProvider.toAsyncIfNeeded(function, typeRef.get()))
      }
    }
  }
  return null
}
