// Copyright 2000-2017 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.codeInsight.typing

import com.dynatrace.hash4j.hashing.HashValue128
import com.dynatrace.hash4j.hashing.Hashing
import com.google.common.collect.ImmutableMap
import com.google.common.collect.ImmutableSet
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.RecursionManager
import com.intellij.openapi.util.Ref
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.io.toNioPathOrNull
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.impl.source.resolve.FileContextUtil
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.QualifiedName
import com.intellij.util.containers.Stack
import com.jetbrains.python.PyCustomType
import com.jetbrains.python.PyNames
import com.jetbrains.python.PyTokenTypes
import com.jetbrains.python.ast.PyAstFunction
import com.jetbrains.python.ast.PyAstTypeParameter
import com.jetbrains.python.ast.impl.PyUtilCore
import com.jetbrains.python.codeInsight.PyCodeInsightCounters
import com.jetbrains.python.codeInsight.controlflow.ScopeOwner
import com.jetbrains.python.codeInsight.dataflow.scope.ScopeUtil
import com.jetbrains.python.codeInsight.functionTypeComments.psi.PyFunctionTypeAnnotation
import com.jetbrains.python.codeInsight.functionTypeComments.psi.PyFunctionTypeAnnotationFile
import com.jetbrains.python.codeInsight.stdlib.PyStdlibTypeProvider
import com.jetbrains.python.codeInsight.stdlib.getNamedTupleTypeForClass
import com.jetbrains.python.codeInsight.stdlib.parameterizeNamedTupleType
import com.jetbrains.python.codeInsight.typeHints.PyTypeHintFile
import com.jetbrains.python.codeInsight.typeRepresentation.PyModuleTypeName
import com.jetbrains.python.codeInsight.typeRepresentation.psi.PyFunctionTypeRepresentation
import com.jetbrains.python.codeInsight.typeRepresentation.resolveByTypeEngineModuleName
import com.jetbrains.python.codeInsight.typeRepresentation.resolveTypeRepresentationName
import com.jetbrains.python.codeInsight.typing.PyTypeHintProvider.Companion.parseTypeHint
import com.jetbrains.python.codeInsight.typing.PyTypingTypeProvider.Context
import com.jetbrains.python.psi.AccessDirection
import com.jetbrains.python.psi.FutureFeature
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.psi.PyAnnotation
import com.jetbrains.python.psi.PyAnnotationOwner
import com.jetbrains.python.psi.PyAssignmentStatement
import com.jetbrains.python.psi.PyBinaryExpression
import com.jetbrains.python.psi.PyCallExpression
import com.jetbrains.python.psi.PyCallSiteExpression
import com.jetbrains.python.psi.PyCallSiteOwner
import com.jetbrains.python.psi.PyCallable
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyDecoratable
import com.jetbrains.python.psi.PyDoubleStarExpression
import com.jetbrains.python.psi.PyEllipsisLiteralExpression
import com.jetbrains.python.psi.PyExpression
import com.jetbrains.python.psi.PyExpressionCodeFragment
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyForPart
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyImportElement
import com.jetbrains.python.psi.PyKeywordArgument
import com.jetbrains.python.psi.PyKnownDecorator
import com.jetbrains.python.psi.PyKnownDecoratorUtil
import com.jetbrains.python.psi.PyListLiteralExpression
import com.jetbrains.python.psi.PyNamedParameter
import com.jetbrains.python.psi.PyNoneLiteralExpression
import com.jetbrains.python.psi.PyParameter
import com.jetbrains.python.psi.PyParenthesizedExpression
import com.jetbrains.python.psi.PyPsiFacade
import com.jetbrains.python.psi.PyQualifiedExpression
import com.jetbrains.python.psi.PyQualifiedNameOwner
import com.jetbrains.python.psi.PyReferenceExpression
import com.jetbrains.python.psi.PySequenceExpression
import com.jetbrains.python.psi.PyStarExpression
import com.jetbrains.python.psi.PyStatement
import com.jetbrains.python.psi.PyStringLiteralExpression
import com.jetbrains.python.psi.PySubscriptionExpression
import com.jetbrains.python.psi.PyTargetExpression
import com.jetbrains.python.psi.PyTupleExpression
import com.jetbrains.python.psi.PyTypeAliasStatement
import com.jetbrains.python.psi.PyTypeCommentOwner
import com.jetbrains.python.psi.PyTypeParameter
import com.jetbrains.python.psi.PyTypeParameterList
import com.jetbrains.python.psi.PyTypedElement
import com.jetbrains.python.psi.PyUtil
import com.jetbrains.python.psi.PyWithAncestors
import com.jetbrains.python.psi.PyWithItem
import com.jetbrains.python.psi.impl.PyBuiltinCache
import com.jetbrains.python.psi.impl.PyCallExpressionNavigator
import com.jetbrains.python.psi.impl.PyEvaluator
import com.jetbrains.python.psi.impl.PyPsiFacadeImpl
import com.jetbrains.python.psi.impl.PyPsiUtils
import com.jetbrains.python.psi.impl.stubs.PyTypingAliasStubType
import com.jetbrains.python.psi.resolve.PyResolveContext
import com.jetbrains.python.psi.resolve.PyResolveUtil
import com.jetbrains.python.psi.stubs.PyModuleNameIndex
import com.jetbrains.python.psi.stubs.PyTypingAliasStub
import com.jetbrains.python.psi.types.PyAnyType
import com.jetbrains.python.psi.types.PyCallableParameterImpl
import com.jetbrains.python.psi.types.PyCallableParameterListType
import com.jetbrains.python.psi.types.PyCallableParameterListTypeImpl
import com.jetbrains.python.psi.types.PyCallableParameterVariadicType
import com.jetbrains.python.psi.types.PyCallableType
import com.jetbrains.python.psi.types.PyCallableTypeImpl
import com.jetbrains.python.psi.types.PyClassLikeType
import com.jetbrains.python.psi.types.PyClassType
import com.jetbrains.python.psi.types.PyClassTypeImpl
import com.jetbrains.python.psi.types.PyCollectionTypeImpl
import com.jetbrains.python.psi.types.PyConcatenateType
import com.jetbrains.python.psi.types.PyInstantiableType
import com.jetbrains.python.psi.types.PyIntersectionType.Companion.intersectionOrTop
import com.jetbrains.python.psi.types.PyLiteralStringType.Companion.create
import com.jetbrains.python.psi.types.PyLiteralType
import com.jetbrains.python.psi.types.PyModuleType
import com.jetbrains.python.psi.types.PyNamedTupleType
import com.jetbrains.python.psi.types.PyNarrowedType
import com.jetbrains.python.psi.types.PyNarrowedType.Companion.create
import com.jetbrains.python.psi.types.PyNeverType
import com.jetbrains.python.psi.types.PyNumericTowerUtil
import com.jetbrains.python.psi.types.PyOverloadType
import com.jetbrains.python.psi.types.PyParamSpecType
import com.jetbrains.python.psi.types.PyPositionalVariadicType
import com.jetbrains.python.psi.types.PySelfType
import com.jetbrains.python.psi.types.PySentinelType
import com.jetbrains.python.psi.types.PyTupleType
import com.jetbrains.python.psi.types.PyType
import com.jetbrains.python.psi.types.PyTypeChecker
import com.jetbrains.python.psi.types.PyTypeChecker.collectGenerics
import com.jetbrains.python.psi.types.PyTypeFormType
import com.jetbrains.python.psi.types.PyTypeParameterMapping
import com.jetbrains.python.psi.types.PyTypeParameterType
import com.jetbrains.python.psi.types.PyLegacyDocstringTypeParser
import com.jetbrains.python.psi.types.PyTypeUtil
import com.jetbrains.python.psi.types.PyTypeUtil.asUnionSequence
import com.jetbrains.python.psi.types.PyTypeUtil.convertToType
import com.jetbrains.python.psi.types.PyTypeUtil.derefOrUnknown
import com.jetbrains.python.psi.types.PyTypeUtil.toKeywordContainerType
import com.jetbrains.python.psi.types.PyTypeUtil.toPositionalContainerType
import com.jetbrains.python.psi.types.PyTypeVarTupleType
import com.jetbrains.python.psi.types.PyTypeVarTupleTypeImpl
import com.jetbrains.python.psi.types.PyTypeVarType
import com.jetbrains.python.psi.types.PyTypeVarTypeImpl
import com.jetbrains.python.psi.types.PyTypedDictType
import com.jetbrains.python.psi.types.PyUnionType
import com.jetbrains.python.psi.types.PyUnpackedTupleTypeImpl
import com.jetbrains.python.psi.types.PyVariadicType
import com.jetbrains.python.psi.types.PyVariance
import com.jetbrains.python.psi.types.TypeEvalContext
import com.jetbrains.python.psi.types.isAnyOrUnknown
import com.jetbrains.python.psi.types.isObject
import com.jetbrains.python.psi.types.isUnknown
import com.jetbrains.python.sdk.legacy.PythonSdkUtil
import one.util.streamex.StreamEx
import org.jetbrains.annotations.ApiStatus
import java.util.Collections
import java.util.Objects
import java.util.Optional
import java.util.regex.Pattern

class PyTypingTypeProvider : PyTypeProviderWithCustomContext<Context?>() {
  public override fun getReferenceExpressionType(referenceExpression: PyReferenceExpression, context: Context): PyType? {
    // Check for the exact name in advance for performance reasons
    if ("Generic" == referenceExpression.name) {
      if (referenceExpression.resolvesToQualifiedNames(context.typeContext, GENERIC)) {
        return createTypingGenericType(referenceExpression)
      }
    }
    // Check for the exact name in advance for performance reasons
    if ("Protocol" == referenceExpression.name) {
      if (referenceExpression.resolvesToQualifiedNames(context.typeContext, PROTOCOL, PROTOCOL_EXT)) {
        return createTypingProtocolType(referenceExpression)
      }
    }
    // Check for the exact name in advance for performance reasons
    if ("Callable" == referenceExpression.name) {
      if (referenceExpression.resolvesToQualifiedNames(context.typeContext, CALLABLE, CALLABLE_EXT)) {
        return createTypingCallableType(referenceExpression)
      }
    }

    return null
  }

  override fun getParameterType(param: PyNamedParameter, func: PyFunction, context: Context): Ref<PyType?>? {
    var typeHint: PyExpression? = getAnnotationValue(param, context.typeContext)
    if (typeHint == null) {
      val paramTypeCommentHint = param.typeCommentAnnotation
      if (paramTypeCommentHint != null) {
        typeHint = PyUtil.createExpressionFromFragment(paramTypeCommentHint, param)
      }
    }
    if (typeHint == null) {
      val annotation: PyFunctionTypeAnnotation? = getFunctionTypeAnnotation(func)
      if (annotation != null) {
        val funcTypeCommentParamHint: PyExpression? = findParamTypeHintInFunctionTypeComment(annotation, param, func)
        if (funcTypeCommentParamHint == null) {
          return Ref(PyAnyType.unknown)
        }
        typeHint = funcTypeCommentParamHint
      }
    }
    if (typeHint == null) {
      return null
    }
    if (param.isKeywordContainer) {
      val type: Ref<PyType?>? = getTypeFromUnpackOperator(typeHint, context.typeContext)
      if (type != null) {
        return if (type.get() is PyTypedDictType) type else null
      }
    }
    if (typeHint is PyReferenceExpression && typeHint.isQualified && (param.isPositionalContainer && "args" == typeHint.referencedName ||
                                                                      param.isKeywordContainer && "kwargs" == typeHint.referencedName
                                                                     )
    ) {
      typeHint = typeHint.qualifier!!
    }
    val type = getType(typeHint, context).derefOrUnknown()
    if (param.isPositionalContainer && type !is PyParamSpecType) {
      return Ref(param.toPositionalContainerType(type) ?: PyAnyType.unknown)
    }
    if (param.isKeywordContainer && type !is PyParamSpecType) {
      return Ref(param.toKeywordContainerType(type) ?: PyAnyType.unknown)
    }
    if (PyNames.NONE == param.defaultValueText) {
      val noneType = PyBuiltinCache.getInstance(param).noneType
      if (!type.acceptsNoneDefault(noneType, context.typeContext)) {
        return Ref(PyUnionType.unionOrUnknown(type, noneType ?: PyAnyType.unknown))
      }
    }
    if (context.typeContext.maySwitchToAST(param)) {
      val defaultValue = param.defaultValue
      if (defaultValue != null) {
        val defaultType = context.typeContext.getType(defaultValue)
        if (defaultType is PySentinelType) {
          return Ref(PyUnionType.unionOrUnknown(type, defaultType))
        }
      }
    }
    return Ref(type)
  }

  override fun getReturnType(callable: PyCallable, context: Context): Ref<PyType?>? {
    if (callable is PyFunction) {
      val returnTypeAnnotation: PyExpression? = getReturnTypeAnnotation(callable, context.typeContext)
      if (returnTypeAnnotation != null) {
        val typeRef: Ref<PyType?>? = getType(returnTypeAnnotation, context)
        if (typeRef != null) {
          // Do not use toAsyncIfNeeded, as it also converts Generators. Here we do not need it.
          if (callable.isAsync && callable.isAsyncAllowed && !callable.isGenerator) {
            return Ref(typeRef.get().wrapInCoroutineType(callable))
          }
          return typeRef
        }
        // Don't rely on other type providers if a type hint is present but cannot be resolved.
        return Ref(PyAnyType.unknown)
      }
    }
    return null
  }

  override fun getCallType(function: PyFunction, callSite: PyCallSiteOwner, context: Context): Ref<PyType?>? {
    val functionQName = function.qualifiedName

    if (CAST == functionQName || CAST_EXT == functionQName) {
      return Optional
        .ofNullable(callSite as PyCallExpression)
        .map { it.arguments }
        .filter { it.isNotEmpty() }
        .map { getType(it[0]!!, context) }
        .orElse(null)
    }

    if (functionReturningCallSiteAsAType(function)) {
      return if (callSite is PyCallSiteExpression) callSite.getAsClassObjectType(context) else null
    }

    return null
  }

  // PEP 747: the explicit `TypeForm(...)` constructor. `_SpecialForm` has no `__call__`, so intercept the call here and
  // return a callable whose result is the `TypeForm` value denoting the argument's type expression.
  override fun prepareCalleeTypeForCall(type: PyType?, callee: PyExpression, context: Context): Ref<PyType?>? {
    if (type is PyClassType && (SPECIAL_FORM == type.classQName || SPECIAL_FORM_EXT == type.classQName)) {
      val call = PyCallExpressionNavigator.getPyCallExpressionByCallee(callee)
      if (call != null && isTypeForm(resolveToQualifiedNames(callee, context.typeContext), callee)) {
        // TODO: `prepareCalleeTypeForCall` is used to provide all possible callables for a call site
        //  and hence must not rely on arguments list
        val typeForm = createTypeFormType(callee, call.arguments.firstOrNull(), context) ?: return null
        // A single parameter, so that the regular argument-list checks report a wrong number of arguments.
        val parameter = PyCallableParameterImpl.nonPsi(PyAnyType.any)
        return Ref(PyCallableTypeImpl(listOf(parameter), typeForm))
      }
    }
    return null
  }

  override fun getReferenceType(referenceTarget: PsiElement, context: Context, anchor: PsiElement?): Ref<PyType?>? {
    var referenceTarget = referenceTarget
    if (referenceTarget is PyTargetExpression) {
      val targetQName = referenceTarget.qualifiedName

      // Depends on typing.Generic defined as a target expression
      if (GENERIC == targetQName) {
        return Ref(createTypingGenericType(referenceTarget))
      }
      // Depends on typing.Protocol defined as a target expression
      if (PROTOCOL == targetQName || PROTOCOL_EXT == targetQName) {
        return Ref(createTypingProtocolType(referenceTarget))
      }
      // Depends on typing.Callable defined as a target expression
      if (CALLABLE == targetQName || CALLABLE_EXT == targetQName) {
        return Ref(createTypingCallableType(referenceTarget))
      }

      val collection: PyType? = getCollection(referenceTarget, context.typeContext)
      if (collection is PyInstantiableType<*>) {
        return Ref(collection.toClass())
      }

      val typedDictType: PyType? = getTypedDictTypeForTarget(referenceTarget, context.typeContext)
      if (typedDictType != null) {
        return Ref(typedDictType)
      }

      val assignedValue = PyTypingAliasStubType.getAssignedValueStubLike(referenceTarget)
      if (assignedValue is PyCallExpression && assignedValue.isCalleeText("TypeVar", "TypeVarTuple", "ParamSpec")) {
        for (element in tryResolving(assignedValue.callee!!, context.typeContext)) {
          if (element is PyClass && element.qualifiedName in TYPE_PARAMETER_FACTORIES) {
            val classType = context.typeContext.getType(element)
            if (classType is PyClassType) {
              return Ref(classType.toInstance())
            }
          }
        }
      }

      if (isExplicitTypeAlias(referenceTarget, context.typeContext)) {
        if (assignedValue != null) {
          val type = getType(assignedValue, context)?.get()
          if (type is PyInstantiableType<*>) {
            return Ref(type.toClass())
          }
        }
        return Ref(PyAnyType.unknown)
      }

      // Without the AST, only the stub has the value of an implicit type alias such as `Alias = Base[T, int]`
      if (assignedValue != null &&
          referenceTarget.stub?.getCustomStub(PyTypingAliasStub::class.java) != null &&
          !context.typeContext.maySwitchToAST(referenceTarget)) {
        val type = getType(assignedValue, context)?.get()
        if (type is PyInstantiableType<*>) {
          return Ref(type.toClass())
        }
      }

      // Return a type from an immediate type hint, e.g., from a syntactic annotation for
      //
      // x: int = ...
      //
      // or find the "root" declaration and get a type from a type hint there, e.g.
      //
      // x: int
      // x = ...
      //
      // or
      //
      // class C:
      //     attr: int
      //     def __init__(self, x):
      //         self.attr = x
      //
      // self.attr = ...

      // assignments "inst.attr = ..." are not preserved in stubs anyway. See PyTargetExpressionElementType.shouldCreateStub.
      if (referenceTarget.isQualified && context.typeContext.maySwitchToAST(referenceTarget)) {
        val resolved = referenceTarget.getReference(PyResolveContext.defaultContext(context.typeContext)).resolve()
        if (resolved is PyTargetExpression && PyUtil.isAttribute(resolved)) {
          referenceTarget = resolved
        }
      }

      val annotatedType = getTypeFromTypeHint(referenceTarget, context)
      if (annotatedType != null) {
        return annotatedType
      }

      val name = referenceTarget.referencedName
      val scopeOwner = ScopeUtil.getScopeOwner(referenceTarget)
      if (name == null || scopeOwner == null) {
        return null
      }

      val qName = referenceTarget.qualifiedName

      if (qName != null && name == name.uppercase() && context.typeContext.maySwitchToAST(referenceTarget)) {
        val assignedValue = referenceTarget.findAssignedValue()
        if (assignedValue != null) {
          val type = context.typeContext.getType(assignedValue)
          if (type.isObject) {
            return Ref(PySentinelType(name, qName, type.pyClass))
          }
        }
      }

      val pyClass = referenceTarget.containingClass

      if (referenceTarget.isQualified) {
        if (pyClass != null && scopeOwner is PyFunction) {
          val resolveContext = PyResolveContext.defaultContext(context.typeContext)

          val isInstanceAttribute: Boolean
          if (context.typeContext.maySwitchToAST(referenceTarget)) {
            isInstanceAttribute =
              StreamEx.of(PyUtil.multiResolveTopPriority(referenceTarget.qualifier!!, resolveContext))
                .select(PyParameter::class.java)
                .filter { it.isSelf }
                .anyMatch {
                  PsiTreeUtil.getParentOfType(
                    it,
                    PyFunction::class.java
                  ) === scopeOwner
                }
          }
          else {
            isInstanceAttribute = PyUtil.isInstanceAttribute(referenceTarget)
          }
          if (!isInstanceAttribute) {
            return null
          }
          // Set isDefinition=true to start searching right from the class level.
          val memberType: Ref<PyType?>? =
            getMemberTypeForClassType(context, referenceTarget, name, resolveContext, false, PyClassTypeImpl(pyClass, true))
          if (memberType != null) {
            return memberType
          }

          for (ancestor in pyClass.getAncestorClasses(resolveContext.typeEvalContext)) {
            val ancestorMemberType = getMemberTypeForClassType(
                context,
                referenceTarget,
                name,
                resolveContext,
                true,
                PyClassTypeImpl(ancestor, false)
              )
            if (ancestorMemberType != null) {
              return ancestorMemberType
            }
          }

          return null
        }
      }
      else {
        if (context.typeContext.maySwitchToAST(referenceTarget)) {
          val resolveContext = PyResolveContext.defaultContext(context.typeContext)
          val visited: MutableSet<PyTargetExpression?> = HashSet()
          var current: PsiElement? = referenceTarget
          while (current is PyTargetExpression && visited.add(current)) {
            val resolveResults = current
              .getReference(resolveContext)
              .multiResolve(false)
              .filter { it.element !== current }

            current = PyUtil.filterTopPriorityElements(resolveResults).firstOrNull()

            if (current is PyTargetExpression) {
              val type = getTypeFromTypeHint(current, context)
              if (type != null) {
                return type
              }
            }
            // TODO Temporarily fixes PY-86904
            //else if (current is PyNamedParameter) {
            //  val type = getTypeFromTypeHint(current, context)
            //  if (type != null) {
            //    if (current.isPositionalContainer) {
            //      return Ref(current.toPositionalContainerType(type.get()))
            //    }
            //    else if (current.isKeywordContainer) {
            //      return Ref(current.toKeywordContainerType(type.get()))
            //    }
            //    val defaultValue = current.defaultValue
            //    if (defaultValue != null) {
            //      val defaultType = context.typeContext.getType(defaultValue)
            //      if (defaultType is PySentinelType) {
            //        return Ref(PyUnionType.unionOrUnknown(type.get(), defaultType))
            //      }
            //    }
            //    return type
            //  }
            //}
          }
        }
        else {
          val candidates = when (scopeOwner) {
            is PyFile -> scopeOwner.topLevelAttributes
            is PyClass -> scopeOwner.classAttributes
            else -> null
          }
          if (candidates != null) {
            return candidates
              .filter { name == it.name }
              .firstNotNullOfOrNull { getTypeFromTypeHint(it, context) }
          }
        }
      }
    }
    if (anchor is PyExpression && referenceTarget is PyClass && isGeneric(referenceTarget, context.typeContext)) {
      val parameterizedType = parameterizeClassThroughDefinition(referenceTarget, listOf(), context)
      if (parameterizedType != null) {
        return Ref(parameterizedType.toClass())
      }
    }
    return null
  }

  override fun getGenericType(cls: PyClass, context: Context): PyType? {
    val typeParameters = collectTypeParameters(cls, context)
    return if (typeParameters.isEmpty()) null else PyCollectionTypeImpl(cls, false, typeParameters)
  }

  override fun getGenericSubstitutions(cls: PyClass, context: Context): Map<PyType?, PyType?> {
    return PyUtil.getParameterizedCachedValue(cls, context.typeContext to context.isComputeLegacyTypeParameterBoundsEnabled) {
      calculateGenericSubstitutions(cls, context)
    }
  }

  private fun calculateGenericSubstitutions(cls: PyClass, context: Context): Map<PyType?, PyType?> {
    if (!isGeneric(cls, context.typeContext)) {
      return emptyMap()
    }
    val results = HashMap<PyType?, PyType?>()
    for (superClassType in evaluateSuperClassesAsTypeHints(cls, context.typeContext)) {
      val superSubstitutions = RecursionManager.doPreventingRecursion(
        superClassType.pyClass,
        false) {
        getGenericSubstitutions(superClassType.pyClass, context)
      }
      if (superSubstitutions != null) {
        results.putAll(superSubstitutions)
      }
      // TODO Share this logic with PyTypeChecker.collectTypeSubstitutions
      // A TypedDict declares its own parameters; collectTypeParameters would describe those of `dict` here.
      // Only a specialized base is read that way: an unspecialized one leaves its parameters open rather than binding them to Any.
      val specializedTypedDictBase = (superClassType as? PyTypedDictType)?.takeIf { it.isParameterized }
      val superTypeParameters = specializedTypedDictBase?.declaredTypeParameters
                                ?: collectTypeParameters(superClassType.pyClass, context)
      val superTypeArguments = superClassType.typeArguments
      val mapping =
        PyTypeParameterMapping.mapByShape(
          superTypeParameters, superTypeArguments, PyTypeParameterMapping.Option.MAP_UNMATCHED_EXPECTED_TYPES_TO_ANY,
          PyTypeParameterMapping.Option.USE_DEFAULTS
        )
      if (mapping != null) {
        for (pair in mapping.mappedTypes) {
          val expectedType = pair.getFirst()
          val actualType = pair.getSecond()
          if (expectedType != actualType) {
            results[expectedType] = actualType
          }
        }
      }
    }
    return results
  }

  @JvmRecord
  data class GeneratorTypeDescriptor(
    @JvmField val yieldType: PyType?,
    @JvmField val sendType: PyType?,
    @JvmField val returnType: PyType?,
    @JvmField val isAsync: Boolean,
  ) {
    companion object {
      /**
       * Extracts type parameters from typing.Generator and typing.AsyncGenerator
       */
      fun fromGenerator(type: PyType?): GeneratorTypeDescriptor? {
        if (type !is PyClassType) return null

        val qName = type.classQName
        if (qName == null) return null

        val isAsync = ASYNC_GENERATOR == qName
        if (!isAsync && GENERATOR != qName) return null

        val noneType: PyType? = PyBuiltinCache.getInstance(type.pyClass).noneType ?: PyAnyType.unknown

        var yieldType: PyType? = PyAnyType.unknown
        var sendType = noneType
        var returnType = if (isAsync) PyAnyType.unknown else noneType
        if (type.isParameterized) {
          yieldType = type.typeArguments.getOrElse(0) { PyAnyType.unknown }
          sendType = type.typeArguments.getOrElse(1) { sendType }
          returnType = type.typeArguments.getOrElse(2) { returnType }
        }
        return GeneratorTypeDescriptor(yieldType, sendType, returnType, isAsync)
      }

      /**
       * Unlike [.fromGenerator], this method can also extract a yield type from Protocol types like typing.Iterable
       */
      @JvmStatic
      fun fromGeneratorOrProtocol(type: PyType?, context: TypeEvalContext): GeneratorTypeDescriptor? {
        if (type !is PyClassType) return null

        val desc = fromGenerator(type)
        if (desc != null) {
          return desc
        }

        if (type.isProtocol(context)) {
          var yieldType: PyType?

          val syncUpcast = type.convertToType(ITERABLE, type.pyClass, context)
          if (syncUpcast is PyClassType && syncUpcast.isParameterized) {
            yieldType = syncUpcast.iteratedItemType
            return GeneratorTypeDescriptor(yieldType, PyAnyType.unknown, PyAnyType.unknown, false)
          }
          val asyncUpcast = type.convertToType(ASYNC_ITERABLE, type.pyClass, context)
          if (asyncUpcast is PyClassType && asyncUpcast.isParameterized) {
            yieldType = asyncUpcast.iteratedItemType
            return GeneratorTypeDescriptor(yieldType, PyAnyType.unknown, PyAnyType.unknown, true)
          }

          // Here we try to understand a yield type by return type of __next__ method of protocol specified in annotation.
          // We cannot use convertToType with typing.Iterator here, as it inherits from typing.Iterable
          // and requires both __iter__ and __next__, while it should be possible to decide the yield type only by __next__.
          // TODO: unify logic with PyTargetExpressionImpl.getIterationType (PY-82453)
          val next = type.pyClass.findMethodByName(PyNames.DUNDER_NEXT, true, context)
          if (next != null) {
            yieldType = context.getReturnType(next)
            yieldType = PyTypeChecker.substitute(yieldType, PyTypeChecker.unifyReceiver(type, context), context)
            return GeneratorTypeDescriptor(yieldType, PyAnyType.unknown, PyAnyType.unknown, false)
          }

          val anext = type.pyClass.findMethodByName(PyNames.ANEXT, true, context)
          if (anext != null) {
            yieldType = Ref.deref(unwrapCoroutineReturnType(context.getReturnType(anext)))
            yieldType = PyTypeChecker.substitute(yieldType, PyTypeChecker.unifyReceiver(type, context), context)
            return GeneratorTypeDescriptor(yieldType, PyAnyType.unknown, PyAnyType.unknown, true)
          }
        }
        return null
      }
    }
  }

  override fun <T> withCustomContext(context: TypeEvalContext, delegate: java.util.function.Function<Context, T?>): T? {
    return staticWithCustomContext(context, delegate::apply)
  }

  @ApiStatus.Internal
  class Context(val typeContext: TypeEvalContext, val typeRepresentationMode: Boolean = false) {
    val typeAliasStack: Stack<PyQualifiedNameOwner> = Stack()
    var isComputeTypeParameterScopeEnabled: Boolean = true
      private set
    var isComputeLegacyTypeParameterBoundsEnabled: Boolean = true
      private set

    init {
      recomputeStrongHashValue()
    }

    // Explicit API for manipulating type alias stack
    fun containsTypeAlias(alias: PyQualifiedNameOwner): Boolean {
      return alias in typeAliasStack
    }

    fun addTypeAlias(alias: PyQualifiedNameOwner) {
      typeAliasStack.add(alias)
      recomputeStrongHashValue()
    }

    fun removeTypeAlias(alias: PyQualifiedNameOwner) {
      typeAliasStack.remove(alias)
      recomputeStrongHashValue()
    }

    val isTypeAliasStackEmpty: Boolean
      get() = typeAliasStack.isEmpty()

    fun peekTypeAlias(): PyQualifiedNameOwner? {
      return if (typeAliasStack.isEmpty()) null else typeAliasStack.peek()
    }

    /** Runs [action] with an empty type alias stack and then restores the stack. */
    fun <T> withEmptyTypeAliasStack(action: () -> T): T {
      val saved = typeAliasStack.toList()
      typeAliasStack.clear()
      recomputeStrongHashValue()
      try {
        return action()
      }
      finally {
        typeAliasStack.clear()
        typeAliasStack.addAll(saved)
        recomputeStrongHashValue()
      }
    }

    fun setComputeTypeParameterScopeEnabled(value: Boolean): Boolean {
      val prev = isComputeTypeParameterScopeEnabled
      isComputeTypeParameterScopeEnabled = value
      recomputeStrongHashValue()
      return prev
    }

    internal fun <T> withoutLegacyTypeParameterBounds(action: () -> T): T {
      if (!isComputeLegacyTypeParameterBoundsEnabled) return action()
      isComputeLegacyTypeParameterBoundsEnabled = false
      recomputeStrongHashValue()
      try {
        return action()
      }
      finally {
        isComputeLegacyTypeParameterBoundsEnabled = true
        recomputeStrongHashValue()
      }
    }

    fun getKnownType(expression: PyExpression): PyType? {
      if (typeContext.isExternal()) {
        return typeContext.getContextTypeCache()[expression.text to contextStrongHashValue]
      }
      return typeContext.getContextTypeCache()[expression to contextStrongHashValue]
    }

    fun assumeType(expression: PyExpression, type: PyType) {
      if (typeContext.isExternal()) {
        typeContext.getContextTypeCache()[expression.text to contextStrongHashValue] = type
      }
      else {
        typeContext.getContextTypeCache()[expression to contextStrongHashValue] = type
      }
    }

    private var myContextStrongHashValue: HashValue128? = null

    private fun recomputeStrongHashValue() {
      // Runs on each push and pop of the type alias stack, so hash one buffer without intermediate strings
      val chars = StringBuilder()
      chars.append(if (isComputeTypeParameterScopeEnabled) '1' else '0').append('#')
      if (!isComputeLegacyTypeParameterBoundsEnabled) chars.append('#')
      typeAliasStack.joinTo(chars, prefix = "[", postfix = "]") { it.qualifiedName.toString() }
      myContextStrongHashValue = Hashing.xxh3_128().hashCharsTo128Bits(chars)
    }

    private val contextStrongHashValue: HashValue128
      get() = myContextStrongHashValue!!

    override fun equals(other: Any?): Boolean {
      if (this === other) return true
      if (other == null || javaClass != other.javaClass) return false
      val context = other as Context
      return typeContext == context.typeContext
    }

    override fun hashCode(): Int {
      return Objects.hash(typeContext)
    }
  }

  companion object {
    @NlsSafe
    const val TYPING: @NlsSafe String = "typing"

    const val GENERATOR: String = "typing.Generator"
    const val ASYNC_GENERATOR: String = "typing.AsyncGenerator"
    const val COROUTINE: String = "typing.Coroutine"
    const val AWAITABLE: String = "typing.Awaitable"
    const val NAMEDTUPLE: String = "typing.NamedTuple"
    const val TYPED_DICT: String = "typing.TypedDict"
    const val TYPED_DICT_EXT: String = "typing_extensions.TypedDict"
    const val TYPE_GUARD: String = "typing.TypeGuard"
    const val TYPE_GUARD_EXT: String = "typing_extensions.TypeGuard"
    const val TYPE_IS: String = "typing.TypeIs"
    const val TYPE_IS_EXT: String = "typing_extensions.TypeIs"
    const val TYPE_FORM: String = "typing.TypeForm"
    const val TYPE_FORM_EXT: String = "typing_extensions.TypeForm"
    const val GENERIC: String = "typing.Generic"
    const val PROTOCOL: String = "typing.Protocol"
    const val PROTOCOL_EXT: String = "typing_extensions.Protocol"
    internal const val PROTOCOL_META: String = "typing._ProtocolMeta"
    const val TYPE: String = "typing.Type"
    const val ANY: String = "typing.Any"
    const val NEW_TYPE: String = "typing.NewType"
    const val NEW_TYPE_EXT: String = "typing_extensions.NewType"
    const val CALLABLE: String = "typing.Callable"
    const val CALLABLE_EXT: String = "typing_extensions.Callable"
    const val MAPPING: String = "typing.Mapping"
    const val MAPPING_GET: String = "typing.Mapping.get"
    private const val LIST = "typing.List"
    private const val DICT = "typing.Dict"
    private const val DEFAULT_DICT = "typing.DefaultDict"
    private const val ORDERED_DICT = "typing.OrderedDict"
    private const val SET = "typing.Set"
    private const val FROZEN_SET = "typing.FrozenSet"
    private const val COUNTER = "typing.Counter"
    private const val DEQUE = "typing.Deque"
    private const val TUPLE = "typing.Tuple"
    const val CLASS_VAR: String = "typing.ClassVar"
    const val TYPE_VAR: String = "typing.TypeVar"
    const val TYPE_VAR_EXT: String = "typing_extensions.TypeVar"
    const val TYPE_VAR_TUPLE: String = "typing.TypeVarTuple"
    const val TYPE_VAR_TUPLE_EXT: String = "typing_extensions.TypeVarTuple"
    const val PARAM_SPEC: String = "typing.ParamSpec"
    const val PARAM_SPEC_EXT: String = "typing_extensions.ParamSpec"
    private const val CHAIN_MAP = "typing.ChainMap"
    const val UNION: String = "typing.Union"
    const val INTERSECTION_TY_EXT: String = "ty_extensions.Intersection"
    const val CONCATENATE: String = "typing.Concatenate"
    const val CONCATENATE_EXT: String = "typing_extensions.Concatenate"
    const val OPTIONAL: String = "typing.Optional"
    const val NO_RETURN: String = "typing.NoReturn"
    const val NEVER: String = "typing.Never"
    const val NO_RETURN_EXT: String = "typing_extensions.NoReturn"
    const val NEVER_EXT: String = "typing_extensions.Never"
    const val FINAL: String = "typing.Final"
    const val FINAL_EXT: String = "typing_extensions.Final"
    const val LITERAL: String = "typing.Literal"
    const val LITERAL_EXT: String = "typing_extensions.Literal"
    const val LITERALSTRING: String = "typing.LiteralString"
    const val LITERALSTRING_EXT: String = "typing_extensions.LiteralString"
    const val ANNOTATED: String = "typing.Annotated"
    const val ANNOTATED_EXT: String = "typing_extensions.Annotated"
    const val TYPE_ALIAS: String = "typing.TypeAlias"
    const val TYPE_ALIAS_EXT: String = "typing_extensions.TypeAlias"
    const val TYPE_ALIAS_TYPE: String = "typing.TypeAliasType"
    const val TYPE_ALIAS_TYPE_EXT: String = "typing_extensions.TypeAliasType"
    const val SPECIAL_FORM: String = "typing._SpecialForm"
    const val SPECIAL_FORM_EXT: String = "typing_extensions._SpecialForm"
    const val REQUIRED: String = "typing.Required"
    const val REQUIRED_EXT: String = "typing_extensions.Required"
    const val NOT_REQUIRED: String = "typing.NotRequired"
    const val NOT_REQUIRED_EXT: String = "typing_extensions.NotRequired"
    const val READONLY: String = "typing.ReadOnly"
    const val READONLY_EXT: String = "typing_extensions.ReadOnly"
    const val ITERABLE: String = "typing.Iterable"
    const val ITERATOR: String = "typing.Iterator"
    const val ASYNC_ITERABLE: String = "typing.AsyncIterable"
    const val ASYNC_ITERATOR: String = "typing.AsyncIterator"

    val TYPE_PARAMETER_FACTORIES: Set<String> = setOf(
      TYPE_VAR, TYPE_VAR_EXT,
      PARAM_SPEC, PARAM_SPEC_EXT,
      TYPE_VAR_TUPLE, TYPE_VAR_TUPLE_EXT
    )

    val TYPE_DICT_QUALIFIERS: Set<String?> =
      setOf(REQUIRED, REQUIRED_EXT, NOT_REQUIRED, NOT_REQUIRED_EXT, READONLY, READONLY_EXT)

    const val UNPACK: String = "typing.Unpack"
    const val UNPACK_EXT: String = "typing_extensions.Unpack"

    const val SELF: String = "typing.Self"
    const val SELF_EXT: String = "typing_extensions.Self"

    val TYPE_IGNORE_PATTERN: Pattern = Pattern.compile("#\\s*type:\\s*ignore\\s*(\\[[^]#]*])?($|(\\s.*))", Pattern.CASE_INSENSITIVE)

    /** A `# type: ignore` comment whose code list is still open, as in `# type: ignore[attr-defined, un`. */
    val TYPE_IGNORE_UNCLOSED_PATTERN: Pattern = Pattern.compile("#\\s*type:\\s*ignore\\s*\\[[^]#]*", Pattern.CASE_INSENSITIVE)

    const val ASSERT_TYPE: String = "typing.assert_type"
    const val REVEAL_TYPE: String = "typing.reveal_type"
    const val REVEAL_TYPE_EXT: String = "typing_extensions.reveal_type"
    const val CAST: String = "typing.cast"
    const val CAST_EXT: String = "typing_extensions.cast"

    val BUILTIN_COLLECTION_CLASSES: ImmutableMap<String, String> = ImmutableMap.builder<String, String>()
      .put(LIST, "list")
      .put(DICT, "dict")
      .put(SET, PyNames.SET)
      .put(FROZEN_SET, "frozenset")
      .put(TUPLE, PyNames.TUPLE)
      .build()

    private val COLLECTIONS_CLASSES = ImmutableMap.builder<String, String>()
      .put(DEFAULT_DICT, "collections.defaultdict")
      .put(ORDERED_DICT, "collections.OrderedDict")
      .put(COUNTER, "collections.Counter")
      .put(DEQUE, "collections.deque")
      .put(CHAIN_MAP, "collections.ChainMap")
      .build()

    @JvmField
    val TYPING_COLLECTION_CLASSES: ImmutableMap<String, String> = ImmutableMap.builder<String, String>()
      .put("list", "List")
      .put("dict", "Dict")
      .put("set", "Set")
      .put("frozenset", "FrozenSet")
      .build()

    val TYPING_BUILTINS_GENERIC_ALIASES: ImmutableMap<String, String> = ImmutableMap.builder<String, String>()
      .putAll(TYPING_COLLECTION_CLASSES.entries)
      .put("type", "Type")
      .put("tuple", "Tuple")
      .build()

    @JvmField
    val GENERIC_CLASSES: ImmutableSet<String> = ImmutableSet.builder<String>() // special forms
      .add(
        TUPLE,
        GENERIC,
        PROTOCOL,
        CALLABLE,
        CALLABLE_EXT,
        TYPE,
        CLASS_VAR,
        FINAL,
        LITERAL,
        ANNOTATED,
        REQUIRED,
        NOT_REQUIRED,
        READONLY
      ) // type aliases
      .add(UNION, OPTIONAL, LIST, DICT, DEFAULT_DICT, ORDERED_DICT, SET, FROZEN_SET, COUNTER, DEQUE, CHAIN_MAP)
      .add(PROTOCOL_EXT, FINAL_EXT, LITERAL_EXT, ANNOTATED_EXT, REQUIRED_EXT, NOT_REQUIRED_EXT, READONLY_EXT)
      .build()

    /**
     * For the following names we shouldn't go further to the RHS of assignments,
     * since they are not type aliases already and in typing.pyi are assigned to
     * some synthetic values.
     */
    val OPAQUE_NAMES: ImmutableSet<String> = ImmutableSet.builder<String>()
      .add(PyKnownDecorator.TYPING_OVERLOAD.qualifiedName.toString())
      .add(ANY)
      .add(TYPE_VAR)
      .add(TYPE_VAR_EXT)
      .add(TYPE_VAR_TUPLE)
      .add(TYPE_VAR_TUPLE_EXT)
      .add(GENERIC)
      .add(PARAM_SPEC)
      .add(PARAM_SPEC_EXT)
      .add(CONCATENATE)
      .add(CONCATENATE_EXT)
      .add(INTERSECTION_TY_EXT)
      .add(TUPLE)
      .add(CALLABLE)
      .add(CALLABLE_EXT)
      .add(TYPE)
      .add(PyKnownDecorator.TYPING_NO_TYPE_CHECK.qualifiedName.toString())
      .add(PyKnownDecorator.TYPING_NO_TYPE_CHECK_EXT.qualifiedName.toString())
      .add(UNION)
      .add(OPTIONAL)
      .add(LIST)
      .add(DICT)
      .add(DEFAULT_DICT)
      .add(ORDERED_DICT)
      .add(SET)
      .add(FROZEN_SET)
      .add(PROTOCOL, PROTOCOL_EXT)
      .add(CLASS_VAR)
      .add(COUNTER)
      .add(DEQUE)
      .add(CHAIN_MAP)
      .add(NO_RETURN, NO_RETURN_EXT)
      .add(NEVER, NEVER_EXT)
      .add(FINAL, FINAL_EXT)
      .add(LITERAL, LITERAL_EXT)
      .add(TYPED_DICT, TYPED_DICT_EXT)
      .add(ANNOTATED, ANNOTATED_EXT)
      .add(TYPE_ALIAS, TYPE_ALIAS_EXT)
      .add(REQUIRED, REQUIRED_EXT)
      .add(NOT_REQUIRED, NOT_REQUIRED_EXT)
      .add(READONLY, READONLY_EXT)
      .add(SELF, SELF_EXT)
      .add(LITERALSTRING, LITERALSTRING_EXT)
      .build()

    private val TYPE_HINT_EVAL_CONTEXT = Key.create<Context?>("TYPE_HINT_EVAL_CONTEXT")

    private fun findParamTypeHintInFunctionTypeComment(
      annotation: PyFunctionTypeAnnotation,
      param: PyNamedParameter,
      func: PyFunction,
    ): PyExpression? {
      val paramTypes = annotation.parameterTypeList.parameterTypes
      if (paramTypes.size == 1 && paramTypes[0] is PyEllipsisLiteralExpression) {
        return null
      }
      val startOffset = if (omitFirstParamInTypeComment(func, annotation)) 1 else 0
      val funcParams = listOf(*func.parameterList.parameters)
      val i = funcParams.indexOf(param) - startOffset
      if (i >= 0 && i < paramTypes.size) {
        val paramTypeHint = paramTypes[i]
        when (paramTypeHint) {
          is PyStarExpression -> {
            return paramTypeHint.expression
          }
          is PyDoubleStarExpression -> {
            return paramTypeHint.expression
          }
          else -> {
            return paramTypeHint
          }
        }
      }
      return null
    }

    @JvmStatic
    fun isGenerator(type: PyType): Boolean {
      return type is PyClassType && type.isParameterized && GENERATOR == type.classQName
    }

    private fun createTypingGenericType(anchor: PsiElement): PyType {
      return PyCustomType(GENERIC, null, false, true, PyBuiltinCache.getInstance(anchor).objectType)
    }

    private fun createTypingProtocolType(anchor: PsiElement): PyType {
      return PyCustomType(PROTOCOL, null, false, true, PyBuiltinCache.getInstance(anchor).objectType)
    }

    fun createTypingCallableType(anchor: PsiElement): PyType {
      return PyCustomType(CALLABLE, null, false, true, PyBuiltinCache.getInstance(anchor).objectType)
    }

    private fun omitFirstParamInTypeComment(func: PyFunction, annotation: PyFunctionTypeAnnotation): Boolean {
      return func.containingClass != null && func.modifier != PyAstFunction.Modifier.STATICMETHOD && annotation.parameterTypeList
        .parameterTypes.size < func.parameterList.parameters.size
    }

    @ApiStatus.Internal
    @JvmStatic
    fun getReturnTypeAnnotation(function: PyFunction, context: TypeEvalContext): PyExpression? {
      val returnAnnotation: PyExpression? = getAnnotationValue(function, context)
      if (returnAnnotation != null) {
        return returnAnnotation
      }
      val functionAnnotation: PyFunctionTypeAnnotation? = getFunctionTypeAnnotation(function)
      if (functionAnnotation != null) {
        return functionAnnotation.returnType
      }
      return null
    }

    fun getFunctionTypeAnnotation(function: PyFunction): PyFunctionTypeAnnotation? {
      val comment = function.typeCommentAnnotation
      if (comment == null) {
        return null
      }
      val file = CachedValuesManager.getCachedValue(
        function,
        CachedValueProvider {
          CachedValueProvider.Result.create(
            PyFunctionTypeAnnotationFile(
              function.typeCommentAnnotation!!,
              function
            ), function
          )
        })
      return file.annotation
    }

    private fun functionReturningCallSiteAsAType(function: PyFunction): Boolean {
      val name = function.name

      if (PyNames.CLASS_GETITEM == name) return true
      if (PyNames.GETITEM == name) {
        val cls = function.containingClass
        if (cls != null) {
          val qualifiedName = cls.qualifiedName
          return SPECIAL_FORM == qualifiedName || SPECIAL_FORM_EXT == qualifiedName
        }
      }

      return false
    }

    private fun getTypedDictTypeForTarget(referenceTarget: PyTargetExpression, context: TypeEvalContext): PyType? {
      if (PyTypedDictTypeProvider.Helper.isTypedDict(referenceTarget, context)) {
        return PyCustomType(
          TYPED_DICT, null, false, true,
          PyBuiltinCache.getInstance(referenceTarget).dictType
        )
      }

      return null
    }

    private fun getMemberTypeForClassType(
      context: Context,
      target: PyTargetExpression?,
      name: String,
      resolveContext: PyResolveContext,
      isInherited: Boolean,
      classType: PyClassTypeImpl,
    ): Ref<PyType?>? {
      val classAttrs =
        classType.resolveMember(name, target, AccessDirection.READ, resolveContext, isInherited)
      if (classAttrs == null) {
        return null
      }
      return StreamEx.of(classAttrs)
        .map { it.element }
        .select(PyTargetExpression::class.java)
        .filter {
          val owner = ScopeUtil.getScopeOwner(it)
          owner is PyClass || owner is PyFunction
        }
        .map { getTypeFromTypeHint(it, context) }
        .collect(PyTypeUtil.toUnionFromRef())
    }

    private fun <T> getTypeFromTypeHint(element: T, context: Context): Ref<PyType?>? where T : PyAnnotationOwner, T : PyTypeCommentOwner {
      val annotation: PyExpression? = getAnnotationValue(element, context.typeContext)
      if (annotation != null) {
        return getType(annotation, context)
      }
      val comment = element.typeCommentAnnotation
      if (comment != null) {
        return getVariableTypeCommentType(comment, element, context)
      }
      return null
    }

    /**
     * Checks that text of a comment starts with `# type:` prefix and returns a trimmed type hint after it.
     * The trailing part is supposed to contain type annotation in PEP 484 compatible format and an optional
     * plain text comment separated from it with another "#".
     *
     *
     * For instance, for `# type: List[int]# comment` it returns `List[int]`.
     *
     *
     * This method cannot return an empty string.
     *
     * @see .getTypeCommentValueRange
     */
    @JvmStatic
    fun getTypeCommentValue(text: String): String? {
      return PyUtilCore.getTypeCommentValue(text)
    }

    /**
     * Returns the corresponding text range for a type hint as returned by [.getTypeCommentValue].
     *
     * @see .getTypeCommentValue
     */
    fun getTypeCommentValueRange(text: String): TextRange? {
      return PyUtilCore.getTypeCommentValueRange(text)
    }

    private fun evaluateSuperClassesAsTypeHints(pyClass: PyClass, context: TypeEvalContext): MutableList<PyClassType> {
      val results: MutableList<PyClassType> = ArrayList()
      for (superClassExpression in getSuperClassExpressions(pyClass)) {
        val type = getType(superClassExpression, context).derefOrUnknown()
        if (type is PyClassType) {
          results.add(type)
        }
      }
      return results
    }

    private fun collectTypeParameters(cls: PyClass, context: Context): List<PyTypeParameterType> {
      PyCodeInsightCounters.inc(PyCodeInsightCounters.Counter.TYPE_PARAMETER_QUERIES)
      // This context state affects the result but is absent from the cache key.
      if (!context.isTypeAliasStackEmpty || !context.isComputeTypeParameterScopeEnabled) {
        PyCodeInsightCounters.inc(PyCodeInsightCounters.Counter.TYPE_PARAMETER_BYPASSES)
        return computeTypeParameters(cls, context)
      }
      val cacheKey = context.typeContext to context.isComputeLegacyTypeParameterBoundsEnabled
      return PyUtil.getParameterizedCachedValueOutsideRecursion(cls, cacheKey) {
        Collections.unmodifiableList(computeTypeParameters(cls, context))
      }
    }

    private fun computeTypeParameters(cls: PyClass, context: Context): List<PyTypeParameterType> {
      PyCodeInsightCounters.inc(PyCodeInsightCounters.Counter.TYPE_PARAMETER_EVALUATIONS)
      if (!isGeneric(cls, context.typeContext)) {
        return emptyList()
      }
      val typeParameterList = cls.typeParameterList
      if (typeParameterList != null) {
        val typeParameters = typeParameterList.typeParameters
        return typeParameters.mapNotNull {
            getTypeParameterTypeFromTypeParameter(it, context)
          }
      }
      // See https://mypy.readthedocs.io/en/stable/generics.html#defining-sub-classes-of-generic-classes
      val parameterizedSuperClassExpressions = getSuperClassExpressions(cls).filterIsInstance<PySubscriptionExpression>()
      val genericOrProtocolBase = parameterizedSuperClassExpressions.find {
        it.operand.resolvesToQualifiedNames(context.typeContext,
                                            GENERIC, PROTOCOL, PROTOCOL_EXT)
      }
      return StreamEx.of(
        if (genericOrProtocolBase != null) listOf(genericOrProtocolBase)
        else parameterizedSuperClassExpressions
      )
        .map { it.indexExpression }
        .flatMap {
          val tupleExpr = it as? PyTupleExpression
          if (tupleExpr != null) StreamEx.of(*tupleExpr.elements) else StreamEx.of(it)
        }
        .nonNull()
        .map { getType(it!!, context) }
        .map { Ref.deref(it) }
        .flatMap {
          val typeParams = it.collectGenerics(context.typeContext)
          StreamEx.of<PyType>(typeParams.typeVars).append(typeParams.typeVarTuples)
            .append(StreamEx.of(typeParams.paramSpecs))
        }
        .select(PyTypeParameterType::class.java)
        // A base such as `Base[type[T]]` gives the class object form of `T`. The class has the instance form as its type parameter.
        .map { if (it is PyTypeVarType && it.isDefinition) it.toInstance() else it }
        // The name identifies a type parameter of the class. A base such as `Base["Cls[T]"]` can give `T` another scope owner.
        .distinct { it.name }
        .toList()
    }

    /**
     * If the class' stub is present, return expressions in the base classes list, converting
     * their saved text chunks into [com.jetbrains.python.psi.PyExpressionCodeFragment] and extracting top-level expressions
     * from them. Otherwise, get superclass expressions directly from AST.
     */
    fun getSuperClassExpressions(pyClass: PyClass): List<PyExpression> {
      val classStub = pyClass.stub
      if (classStub == null) {
        return pyClass.superClassExpressions.toList()
      }
      return CachedValuesManager.getCachedValue(pyClass, CachedValueProvider {
        CachedValueProvider.Result.create(
          classStub.superClassesText.mapNotNull { PyUtil.createExpressionFromFragment(it, pyClass) },
          PsiModificationTracker.MODIFICATION_COUNT,
        )
      }
      )
    }

    @JvmStatic
    fun isGeneric(descendant: PyWithAncestors, context: TypeEvalContext): Boolean {
      if (descendant is PyClass && descendant.typeParameterList != null ||
          descendant is PyClassType && descendant.pyClass.typeParameterList != null
      ) {
        return true
      }
      for (ancestor in descendant.getAncestorTypes(context)) {
        if (ancestor != null) {
          if (ancestor.classQName in GENERIC_CLASSES) {
            return true
          }
          else if (ancestor is PyClassType &&
                   ancestor.pyClass.typeParameterList != null
          ) {
            return true
          }
        }
      }
      return false
    }

    @JvmStatic
    @JvmOverloads
    fun getType(expression: PyExpression, context: TypeEvalContext, typeRepresentation: Boolean = false): Ref<PyType?>? =
      staticWithCustomContext(context, typeRepresentationMode = typeRepresentation) {
        getType(expression, it)
      }

    private fun getType(expression: PyExpression, context: Context, parameterizeTopLevel: Boolean = true): Ref<PyType?>? {
      val knownType = context.getKnownType(expression)
      if (knownType != null) {
        return Ref(knownType)
      }
      for ((alias, resolved) in tryResolvingWithAliases(expression, context.typeContext, context.typeRepresentationMode)) {
        val typeRef = getTypeForResolvedElement(expression, alias, resolved, context, parameterizeTopLevel)
        if (typeRef != null) {
          val type = typeRef.get()
          PyAnyType.validate(type, expression)
          if (type != null)
            context.assumeType(expression, type)
          return typeRef
        }
      }
      return null
    }

    private fun typeHasOverloadedBitwiseOr(
      type: PyType, expression: PyExpression, operator: String = "__or__",
      context: Context,
    ): Boolean {
      if (type !is PyClassType) {
        return false
      }
      val typeContext = context.typeContext
      val metaClassType = type.getMetaClassType(typeContext, true)
      if (metaClassType == null) {
        return false
      }
      val resolved = metaClassType
        .resolveMember(operator, expression, AccessDirection.READ, PyResolveContext.defaultContext(typeContext))
      if (resolved.isNullOrEmpty()) return false

      return StreamEx.of(resolved)
        .map { it.element }
        .nonNull()
        .noneMatch { PyBuiltinCache.getInstance(it).isBuiltin(it) }
    }

    /**
     * `true` when [operand] makes the enclosing `|` an operator call rather than a PEP 604 union:
     * [operand]'s metaclass overloads [operator], or [operand] is itself a binary `|` whose inner
     * level already declined a union.
     */
    private fun isOperatorCallOperand(
      operand: PyExpression, operator: String, context: Context,
    ): Boolean {
      val type = getType(operand, context)?.get()
      if (type != null) {
        return typeHasOverloadedBitwiseOr(type, operand, operator, context)
      }
      return operand is PyBinaryExpression && operand.operator === PyTokenTypes.OR
    }

    @JvmStatic
    fun isBitwiseOrUnionAvailable(context: TypeEvalContext): Boolean {
      val originFile = context.origin
      return originFile == null || isBitwiseOrUnionAvailable(originFile)
    }

    @JvmStatic
    fun isBitwiseOrUnionAvailable(element: PsiElement): Boolean {
      if (LanguageLevel.forElement(element).isAtLeast(LanguageLevel.PYTHON310)) return true

      val file = element.containingFile
      return file is PyFile && file.hasImportFromFuture(FutureFeature.ANNOTATIONS) && (file === element || PsiTreeUtil.getParentOfType(
        element,
        PyAnnotation::class.java,
        false,
        PyStatement::class.java
      ) != null)
    }

    private fun getTypeForResolvedElement(
      typeHint: PyExpression,
      alias: PyQualifiedNameOwner?,
      resolved: PsiElement,
      context: Context,
      parameterizeTopLevel: Boolean = true,
    ): Ref<PyType?>? {
      if (alias != null) {
        if (context.containsTypeAlias(alias)) {
          // Recursive types are not yet supported
          return null
        }
        context.addTypeAlias(alias)
      }
      try {
        val typeHintFromProvider = parseTypeHint(
          typeHint,
          alias,
          resolved,
          context.typeContext
        )
        if (typeHintFromProvider != null) {
          return typeHintFromProvider
        }
        val typeFromParenthesizedExpression: Ref<PyType?>? = getTypeFromParenthesizedExpression(resolved, context)
        if (typeFromParenthesizedExpression != null) {
          return typeFromParenthesizedExpression
        }
        // We perform chained resolve only for actual aliases as tryResolvingWithAliases() returns the passed-in
        // expression both when it's not a reference expression and when it's failed to resolve it. Hence, we might
        // hit SOE for mere unresolved references in the latter case.
        if (alias != null) {
          val typeFromTypeAlias: Ref<PyType?>? = getTypeFromTypeAlias(alias, typeHint, resolved, context)
          if (typeFromTypeAlias != null) {
            return typeFromTypeAlias
          }
        }
        val neverType: PyType? = getNeverType(resolved)
        if (neverType != null) {
          return Ref(neverType)
        }
        val unionType = getUnionType(resolved, context)
        if (unionType != null) {
          return unionType
        }
        val intersectionType = getIntersectionType(resolved, context)
        if (intersectionType != null) {
          return intersectionType
        }
        val concatenateType: PyType? = getConcatenateType(resolved, context)
        if (concatenateType != null) {
          return Ref(concatenateType)
        }
        val optionalType: Ref<PyType?>? = getOptionalType(resolved, context)
        if (optionalType != null) {
          return optionalType
        }
        val callableType: PyType? = getCallableType(resolved, context)
        if (callableType != null) {
          return Ref(callableType)
        }
        val classVarType: Ref<PyType?>? = unwrapTypeModifier(resolved, context, CLASS_VAR)
        if (classVarType != null) {
          return classVarType
        }
        val classObjType: Ref<PyType?>? = getClassObjectType(resolved, context)
        if (classObjType != null) {
          return classObjType
        }
        val typeFormType: Ref<PyType?>? = getTypeFormType(resolved, context)
        if (typeFormType != null) {
          return typeFormType
        }
        val finalType: Ref<PyType?>? = unwrapTypeModifier(resolved, context, FINAL, FINAL_EXT)
        if (finalType != null) {
          return finalType
        }
        val annotatedType: Ref<PyType?>? = getAnnotatedType(resolved, context)
        if (annotatedType != null) {
          return annotatedType
        }
        val requiredOrNotRequiredType: Ref<PyType?>? = getTypedDictSpecialItemType(resolved, context)
        if (requiredOrNotRequiredType != null) {
          return requiredOrNotRequiredType
        }
        val literalStringType: Ref<PyType?>? = getLiteralStringType(resolved, context)
        if (literalStringType != null) {
          return literalStringType
        }
        val literalType: Ref<PyType?>? = getLiteralType(resolved, context)
        if (literalType != null) {
          return literalType
        }
        val narrowedType: Ref<PyType?>? = getNarrowedType(resolved, context)
        if (narrowedType != null) {
          return narrowedType
        }
        val parameterizedType: PyType? = getParameterizedType(resolved, context)
        if (parameterizedType != null) {
          return Ref(parameterizedType)
        }
        val collection: PyType? = getCollection(resolved, context.typeContext)
        if (collection != null) {
          return Ref(collection)
        }
        val typeParameter: PyType? = getTypeParameterTypeFromDeclaration(resolved, context)
        if (typeParameter != null) {
          return Ref(anchorTypeParameter(typeHint, typeParameter, context))
        }
        val unpackedType: PyType? = getUnpackedType(resolved, context.typeContext)
        if (unpackedType != null) {
          return Ref(unpackedType)
        }
        val typeParameterType: PyType? = (resolved as? PyTypeParameter)?.let { typeParameter ->
          if (isSelfOrForwardTypeParameterReference(typeHint, typeParameter)) {
            getTypeParameterTypeFromTypeParameter(typeParameter, context, withDefaultAndBound = false)
          }
          else {
            RecursionManager.doPreventingRecursion(typeParameter, false) {
              getTypeParameterTypeFromTypeParameter(typeParameter, context)
            }
          }
        }
        if (typeParameterType != null) {
          return Ref(typeParameterType)
        }
        val callableParameterListType: PyType? = getCallableParameterListType(resolved, context)
        if (callableParameterListType != null) {
          return Ref(callableParameterListType)
        }
        val stringBasedType: PyType? = getStringLiteralType(resolved, context)
        if (stringBasedType != null) {
          return Ref(stringBasedType)
        }
        val anyType: Ref<PyType?>? = getAnyType(resolved, context)
        if (anyType != null) {
          return anyType
        }
        val typedDictType: PyType? = PyTypedDictTypeProvider.Helper.getTypedDictTypeForResolvedElement(
          resolved,
          context.typeContext
        )
        if (typedDictType != null) {
          return Ref(typedDictType)
        }
        val selfType: Ref<PyType?>? = getSelfType(resolved, typeHint, context)
        if (selfType != null) {
          return selfType
        }
        val noneType: Ref<PyType?>? = getNoneType(typeHint, resolved)
        if (noneType != null) {
          return noneType
        }
        val newType = PyTypingNewTypeTypeProvider.Helper.getNewTypeForResolvedElement(resolved, context.typeContext)
        if (newType != null) {
          return Ref(newType.toInstance())
        }
        val namedTupleType = getNamedTupleType(resolved, context)
        if (namedTupleType != null) {
          return Ref(namedTupleType)
        }
        val classType: Ref<PyType?>? = getClassType(typeHint, resolved, parameterizeTopLevel, context)
        if (classType != null) {
          return classType
        }
        val typeEngineType = getTypeEngineType(typeHint, context)
        if (typeEngineType != null) {
          return typeEngineType
        }
        return null
      }
      finally {
        if (alias != null) {
          context.removeTypeAlias(alias)
        }
      }
    }

    private fun getNamedTupleType(element: PsiElement, context: Context): PyNamedTupleType? {
      if (element is PyClass) {
        return getNamedTupleTypeForClass(element, context.typeContext)?.toInstance()
      }
      return null
    }

    private fun getTypeEngineType(typeHint: PyExpression, context: Context): Ref<PyType?>? {
      if (!context.typeRepresentationMode) return null
      if (typeHint.text == "Unknown") {
        return Ref(PyAnyType.unknown)
      }
      if (typeHint is PyFunctionTypeRepresentation) {
        val result = context.typeContext.getType(typeHint)
        if (result != null) {
          return Ref(result)
        }
      }
      if (typeHint is PySubscriptionExpression) {
        val moduleType = getModuleType(typeHint)
        if (moduleType != null) {
          return moduleType
        }
        val overloadType = getOverloadType(typeHint, context)
        if (overloadType != null) {
          return overloadType
        }
      }
      if (typeHint is PyBinaryExpression && typeHint.operator === PyTokenTypes.AT) {
        val name: String = typeHint.leftExpression.text
        val scopeExpression = typeHint.rightExpression!!
        if (name == SELF) {
          val type = getType(scopeExpression, context) ?: return null

          val scopeType = type.get()
          if (scopeType is PyClassType) {
            return Ref(PySelfType(scopeType))
          }
        }
        val scopeOwner = if (scopeExpression is PyReferenceExpression && scopeExpression.asQualifiedName() != null) {
          val qualifiedName = scopeExpression.asQualifiedName()!!
          resolveTypeRepresentationName<PyQualifiedNameOwner>(qualifiedName, scopeExpression, context.typeContext)
        }
        else null
        val result = PyTypeVarTypeImpl(name, PyAnyType.unknown).withScopeOwner(scopeOwner)
        return Ref(result)
      }
      return null
    }

    private fun getModuleType(moduleDefinition: PySubscriptionExpression): Ref<PyType?>? {
      val name = moduleDefinition.rootOperand.name
      if (name == null || name != PyModuleTypeName) {
        return null
      }
      val moduleReferenceExpression = moduleDefinition.indexExpression as? PyReferenceExpression ?: return null
      val moduleName = moduleReferenceExpression.name ?: return null
      val project = moduleDefinition.project
      val moduleInitFiles = PyModuleNameIndex.findByQualifiedName(QualifiedName.fromDottedString(moduleName),
                                                                  project,
                                                                  GlobalSearchScope.everythingScope(project))
      val skeletons = PythonSdkUtil.getSkeletonsRootPath(PathManager.getSystemDir().toString())
      val firstModuleInitFile =
        moduleInitFiles.find { it != null && !it.virtualFile.path.toNioPathOrNull()!!.startsWith(skeletons) }
        ?: moduleInitFiles.find { it != null }
        ?: return null

      return Ref(PyModuleType(firstModuleInitFile))
    }

    private fun getOverloadType(overloadDefinition: PySubscriptionExpression, context: Context): Ref<PyType?>? {
      if (overloadDefinition.operand.text != PyNames.OVERLOAD_TYPE) return null
      val items = PyPsiUtils.flattenParens(overloadDefinition.indexExpression)
      if (items !is PyTupleExpression) return null
      val signatures = items.mapNotNull {
        getType(it, context)?.get() as? PyCallableType
      }
      return Ref(PyOverloadType(signatures, null))
    }

    private fun getIntersectionType(resolved: PsiElement, context: Context): Ref<PyType?>? {
      if (resolved is PySubscriptionExpression) {
        if (!resolved.operand.resolvesToQualifiedNames(context.typeContext, INTERSECTION_TY_EXT)) return null
        val memberTypes = getIndexTypes(resolved, context)
        // An empty intersection (`Intersection[()]`) is the greatest lower bound of no types, i.e. the top type `object`.
        if (memberTypes.isEmpty()) return Ref(PyBuiltinCache.getInstance(resolved).objectType)
        return intersectionOrTop(memberTypes)?.let { Ref(it) }
      }
      if (resolved !is PyBinaryExpression || resolved.operator !== PyTokenTypes.AND) return null
      val left = resolved.leftExpression ?: return null
      val right = resolved.rightExpression ?: return null

      val leftTypeRef = getType(left, context)
      val rightTypeRef = getType(right, context)
      if (leftTypeRef == null && rightTypeRef == null) return null

      val intersection = intersectionOrTop(leftTypeRef?.get(), rightTypeRef?.get())
      return intersection?.let { Ref(it) }
    }

    private fun getNoneType(typeHint: PyExpression, resolved: PsiElement): Ref<PyType?>? {
      if (typeHint is PyNoneLiteralExpression ||
          typeHint is PyReferenceExpression && PyNames.NONE == typeHint.text
      ) {
        return Ref(PyBuiltinCache.getInstance(resolved).noneType ?: PyAnyType.unknown)
      }
      return null
    }

    private fun getCallableParameterListType(resolved: PsiElement, context: Context): PyType? {
      if (resolved is PyListLiteralExpression) {
        val argumentTypes =
          resolved.elements.map {
            getType(it, context).derefOrUnknown()
          }
        return PyCallableParameterListTypeImpl(
          argumentTypes.map { PyCallableParameterImpl.nonPsi(it) }
        )
      }
      return null
    }

    private fun getNarrowedType(resolved: PsiElement, context: Context): Ref<PyType?>? {
      if (resolved is PySubscriptionExpression) {
        val names = resolveToQualifiedNames(
          resolved.operand,
          context.typeContext
        )
        val isTypeIs = TYPE_IS in names || TYPE_IS_EXT in names
        val isTypeGuard = TYPE_GUARD in names || TYPE_GUARD_EXT in names
        if (isTypeIs || isTypeGuard) {
          val indexTypes = getIndexTypes(resolved, context)
          if (indexTypes.size == 1) {
            val narrowedType = create(resolved, isTypeIs, indexTypes[0])
            if (narrowedType != null) {
              return Ref(narrowedType)
            }
          }
        }
      }
      return null
    }

    private fun getTypeFormType(resolved: PsiElement, context: Context): Ref<PyType?>? {
      if (resolved is PySubscriptionExpression) {
        if (isTypeForm(resolveToQualifiedNames(resolved.operand, context.typeContext), resolved)) {
          return createTypeFormType(resolved, resolved.indexExpression, context)?.let { Ref(it) }
        }
      }
      else if (isTypeForm(listOfNotNull(resolved.getQualifiedName()), resolved)) {
        // Bare `TypeForm` is equivalent to `TypeForm[Any]`
        return createTypeFormType(resolved, null, context)?.let { Ref(it) }
      }
      return null
    }

    /**
     * Creates a [PyTypeFormType] whose represented type is the type denoted by [typeExpr] (a type expression, possibly a
     * string forward reference). A missing or `Any` [typeExpr] gives a form of `Any`.
     * A [typeExpr] that is not a valid type expression gives a form of Unknown.
     */
    private fun createTypeFormType(anchor: PsiElement, typeExpr: PyExpression?, context: Context): PyType? {
      val representedType =
        if (typeExpr != null && !typeExpr.resolvesToQualifiedNames(context.typeContext, ANY))
          Ref.deref(getType(typeExpr, context))
        else
          PyAnyType.any
      return PyTypeFormType.create(anchor, representedType)
    }

    // `typing.TypeForm` (PEP 747) only exists since Python 3.15; `typing_extensions.TypeForm` is a backport.
    private fun isTypeForm(names: Collection<String>, anchor: PsiElement): Boolean {
      if (TYPE_FORM_EXT in names) return true
      return TYPE_FORM in names && LanguageLevel.forElement(anchor).isAtLeast(LanguageLevel.PYTHON315)
    }

    private fun getSelfType(resolved: PsiElement, typeHint: PyExpression, context: Context): Ref<PyType?>? {
      if (resolved is PyQualifiedNameOwner &&
          (SELF == resolved.qualifiedName ||
           SELF_EXT == resolved.qualifiedName)
      ) {
        val typeHintContext: PsiElement = getStubRetainedTypeHintContext(typeHint)

        val containingClass = typeHintContext as? PyClass ?: PsiTreeUtil.getStubOrPsiParentOfType(typeHintContext, PyClass::class.java)
        if (containingClass == null) return null

        val scopeClassType = containingClass.getType(context.typeContext) as? PyClassType ?: return null

        return Ref(PySelfType(scopeClassType).toInstance())
      }
      return null
    }

    private fun getTypeFromParenthesizedExpression(resolved: PsiElement, context: Context): Ref<PyType?>? {
      if (resolved is PyParenthesizedExpression) {
        val containedExpression = PyPsiUtils.flattenParens(resolved as PyExpression)
        return if (containedExpression != null) getType(containedExpression, context) else null
      }
      return null
    }

    private fun anchorTypeParameter(typeHint: PyExpression, type: PyType?, context: Context): PyType? {
      val typeParamDefinitionFromStack = if (context.isTypeAliasStackEmpty) null else context.peekTypeAlias()
      assert(typeParamDefinitionFromStack == null || typeParamDefinitionFromStack is PyTargetExpression)
      val targetExpr = typeParamDefinitionFromStack as PyTargetExpression?
      if (type is PyTypeVarTypeImpl) {
        return type.withScopeOwner(getTypeParameterScope(type.name, typeHint, context)).withDeclarationElement(targetExpr)
      }
      if (type is PyParamSpecType) {
        return type.withScopeOwner(getTypeParameterScope(type.name, typeHint, context)).withDeclarationElement(targetExpr)
      }
      if (type is PyTypeVarTupleTypeImpl) {
        return type.withScopeOwner(getTypeParameterScope(type.name, typeHint, context)).withDeclarationElement(targetExpr)
      }
      return type
    }

    private fun getClassObjectType(resolved: PsiElement, context: Context): Ref<PyType?>? {
      if (resolved is PySubscriptionExpression) {
        val operand = resolved.operand
        if (operand.resolvesToQualifiedNames(context, TYPE, PyNames.FQN.TYPE)
            || (operand is PyReferenceExpression
                && operand.asQualifiedName() == QualifiedName.fromDottedString("builtins.type"))
        ) {
          val indexExpr = resolved.indexExpression
          if (indexExpr != null) {
            if (indexExpr.resolvesToQualifiedNames(context.typeContext, ANY)) {
              return Ref(PyBuiltinCache.getInstance(resolved).typeType ?: PyAnyType.unknown)
            }
            return indexExpr.getAsClassObjectType(context)
          }
          // Map Type[Something] with unsupported type parameter to Any, instead of a generic type for the class "type"
          return Ref(PyAnyType.unknown)
        }
      }
      else if (TYPE == resolved.getQualifiedName()) {
        return Ref(PyBuiltinCache.getInstance(resolved).typeType ?: PyAnyType.unknown)
      }
      return null
    }

    private fun PyExpression.getAsClassObjectType(context: Context): Ref<PyType?> {
      if (context.typeRepresentationMode && this is PyReferenceExpression) {
        // handle "builtins.type[Generic]" until pyrefly is updated to return fully qualified version
        val type = PyTypingTypeProvider().getReferenceExpressionType(this, context)
        if (type != null) {
          return Ref(type)
        }

        // pyrefly currently sends special forms as "builtins.type[Literal]"
        when (this.name) {
          "Callable" -> createTypingCallableType(this)
          "Literal" -> PyPsiFacade.getInstance(project).createClassByQName(SPECIAL_FORM, this)?.let { PyClassTypeImpl(it, false) }
          "TypedDict" -> PyCustomType(TYPED_DICT, null, false, true, PyBuiltinCache.getInstance(this).dictType)
          "Protocol" -> createTypingProtocolType(this)
          "Generic" -> createTypingGenericType(this)
          else -> null
        }?.let { return Ref(it) }
      }
      val type = getType(this, context)?.get()
      val classType = type as? PyClassType
      if (classType != null && !classType.isDefinition) {
        return Ref(classType.toClass())
      }
      val typeVar = type as? PyTypeVarType
      if (typeVar != null && !typeVar.isDefinition) {
        return Ref(typeVar.toClass())
      }
      val selfType = type as? PySelfType
      if (selfType != null) {
        return Ref(selfType.toClass())
      }
      // Represent Type[Union[str, int]] internally as Union[Type[str], Type[int]]
      if (type is PyUnionType &&
          type.members.all { it is PyClassType && !it.isDefinition }
      ) {
        return Ref(type.map { (it as PyClassType).toClass() })
      }
      return Ref(PyAnyType.unknown)
    }

    private fun getAnyType(element: PsiElement, context: Context): Ref<PyType?>? {
      if (ANY == element.getQualifiedName()) {
        return Ref(PyAnyType.any)
      }
      if (context.typeRepresentationMode && ANY == element.text) {
        return Ref(PyAnyType.any)
      }
      return null
    }

    private fun getClassType(typeHint: PyExpression, element: PsiElement, parameterizeTopLevel: Boolean, context: Context): Ref<PyType?>? {
      if (typeHint is PyReferenceExpression && element is PyTypedElement) {
        val type = context.typeContext.getType(element)
        if (type is PyClassLikeType) {
          if (type.isDefinition) {
            // If we're interpreting a type hint like "MyGeneric" that is not followed by a list of type arguments (e.g., MyGeneric[int]),
            // we want to parameterize it with its type parameters defaults already here.
            // We need this check for the type argument list because getParameterizedType() relies on getClassType() for
            // getting the type corresponding to the subscription expression operand.
            val shouldParameterize = run {
              val isTopLevelExpression = PsiTreeUtil.skipParentsOfType(typeHint, PyParenthesizedExpression::class.java) is PyStatement
              (!isTopLevelExpression || parameterizeTopLevel) // old style alias
            }
            if (
              shouldParameterize &&
              type is PyClassType &&
              (typeHint.parent as? PySubscriptionExpression)?.operand != typeHint &&
              !isTypeHintInClassScope(typeHint) &&
              isGeneric(type, context.typeContext)
            ) {
              val parameterized = parameterizeType(type, context.typeContext)
              if (parameterized != null) {
                return Ref(parameterized.toInstance())
              }
            }
            val instanceType: PyType? = PyNumericTowerUtil.enrich(type.toInstance())
            return Ref(instanceType)
          }
        }
      }
      return null
    }

    private fun isTypeHintInClassScope(typeHint: PsiElement): Boolean {
      var anchor = getStubRetainedTypeHintContext(typeHint)
      // A quoted base argument has its own fragment inside the fragment for the base class expression.
      while (true) {
        val fragment = anchor.containingFile as? PyExpressionCodeFragment ?: break
        anchor = fragment.context ?: break
      }
      return anchor is PyClass || PsiTreeUtil.getStubOrPsiParentOfType(anchor, ScopeOwner::class.java) is PyClass
    }

    private fun getOptionalType(element: PsiElement, context: Context): Ref<PyType?>? {
      if (element is PySubscriptionExpression) {
        if (element.operand.resolvesToQualifiedNames(context.typeContext, OPTIONAL)) {
          val indexExpr = PyPsiUtils.flattenParens(element.indexExpression)
          val argExpr: PyExpression? = when (indexExpr) {
            is PyTupleExpression -> indexExpr.elements.singleOrNull() ?: indexExpr
            else -> indexExpr
          }

          var argType: PyType? = PyAnyType.unknown
          if (argExpr != null) {
            argType = getType(argExpr, context).derefOrUnknown()
          }
          return Ref(PyUnionType.unionOrUnknown(argType, PyBuiltinCache.getInstance(element).noneType ?: PyAnyType.unknown))
        }
      }
      return null
    }

    private fun getLiteralStringType(resolved: PsiElement, context: Context): Ref<PyType?>? {
      if (resolved is PyTargetExpression) {
        if (resolved.resolvesToQualifiedNames(context.typeContext, LITERALSTRING, LITERALSTRING_EXT)) {
          return Ref(create(resolved) ?: PyAnyType.unknown)
        }
      }

      return null
    }

    private fun getLiteralType(resolved: PsiElement, context: Context): Ref<PyType?>? {
      if (resolved is PySubscriptionExpression) {
        if (resolved.operand.resolvesToQualifiedNames(context, LITERAL, LITERAL_EXT)) {
          return resolved.indexExpression
            ?.let { PyLiteralType.fromLiteralParameter(it, context.typeContext, context.typeRepresentationMode) }
            ?.let { Ref(it) }
        }
      }

      return null
    }

    private fun getAnnotatedType(resolved: PsiElement, context: Context): Ref<PyType?>? {
      if (resolved is PySubscriptionExpression) {
        val operand = resolved.operand
        if (operand.resolvesToQualifiedNames(
            context.typeContext,
            ANNOTATED,
            ANNOTATED_EXT
          )
        ) {
          val indexExpr = resolved.indexExpression
          val type = if (indexExpr is PyTupleExpression) indexExpr.elements[0] else indexExpr
          if (type != null) {
            return getType(type, context)
          }
        }
      }

      return null
    }

    private fun getTypedDictSpecialItemType(resolved: PsiElement, context: Context): Ref<PyType?>? {
      if (resolved is PySubscriptionExpression) {
        val operand = resolved.operand
        if (operand.resolvesToQualifiedNames(
            context.typeContext,
            REQUIRED, REQUIRED_EXT,
            NOT_REQUIRED, NOT_REQUIRED_EXT,
            READONLY, READONLY_EXT,
          )
        ) {
          val indexExpr = resolved.indexExpression
          val type = if (indexExpr is PyTupleExpression) indexExpr.elements[0] else indexExpr
          if (type != null) {
            return getType(type, context)
          }
        }
      }

      return null
    }

    private fun unwrapTypeModifier(resolved: PsiElement, context: Context, vararg type: String?): Ref<PyType?>? {
      if (resolved is PySubscriptionExpression) {
        if (resolved.operand.resolvesToQualifiedNames(context.typeContext, *type)) {
          val indexExpr = resolved.indexExpression
          if (indexExpr != null) {
            return getType(indexExpr, context)
          }
        }
      }

      return null
    }

    private fun <T> typeHintedWithName(
      owner: T,
      context: TypeEvalContext,
      vararg names: String?,
    ): Boolean where T : PyTypeCommentOwner, T : PyAnnotationOwner {
      return names.any { it in resolveTypeHintsToQualifiedNames(owner, context) }
    }

    private fun <T> resolveTypeHintsToQualifiedNames(
      owner: T,
      context: TypeEvalContext,
    ): Collection<String> where T : PyTypeCommentOwner, T : PyAnnotationOwner {
      var annotation: PyExpression? = getAnnotationValue(owner, context)
      if (annotation is PyStringLiteralExpression) {
        val annotationText = annotation.stringValue
        annotation = PyUtil.createExpressionFromFragment(annotationText, owner)
        if (annotation == null) return mutableListOf()
      }

      if (annotation is PySubscriptionExpression) {
        return resolveToQualifiedNames(annotation.operand, context)
      }
      else if (annotation is PyReferenceExpression) {
        return resolveToQualifiedNames(annotation, context)
      }

      val typeCommentValue = owner.typeCommentAnnotation
      val typeComment = if (typeCommentValue == null) null else PyUtil.createExpressionFromFragment(typeCommentValue, owner)
      if (typeComment is PySubscriptionExpression) {
        return resolveToQualifiedNames(typeComment.operand, context)
      }
      else if (typeComment is PyReferenceExpression) {
        return resolveToQualifiedNames(typeComment, context)
      }

      return mutableListOf()
    }

    fun isFinal(decoratable: PyDecoratable, context: TypeEvalContext): Boolean {
      return PyKnownDecoratorUtil
        .getKnownDecorators(decoratable, context)
        .any { it === PyKnownDecorator.TYPING_FINAL || it === PyKnownDecorator.TYPING_FINAL_EXT }
    }

    /**
     * Returns true if and only if [cls] accepts no subclass. A class with the `@final` decorator
     * accepts none. An enum class with one member or more also accepts none.
     */
    @JvmStatic
    fun isFinalClass(cls: PyClass, context: TypeEvalContext): Boolean {
      return PyUtil.getParameterizedCachedValue(cls, context) {
        isFinal(cls, context) || PyStdlibTypeProvider.isFinalEnum(cls, context)
      }
    }

    @JvmStatic
    fun <T> isFinal(owner: T, context: TypeEvalContext): Boolean where T : PyTypeCommentOwner, T : PyAnnotationOwner {
      return PyUtil.getParameterizedCachedValue(owner, context) {
        typeHintedWithName(owner, context, FINAL, FINAL_EXT)
      }
    }

    @JvmStatic
    fun <T> isReadOnly(owner: T, context: TypeEvalContext): Boolean where T : PyTypeCommentOwner, T : PyAnnotationOwner {
      return PyUtil.getParameterizedCachedValue(owner, context) {
        typeHintedWithName(owner, context, READONLY, READONLY_EXT)
      }
    }

    @JvmStatic
    fun <T> isClassVar(owner: T, context: TypeEvalContext): Boolean where T : PyAnnotationOwner, T : PyTypeCommentOwner {
      return PyUtil.getParameterizedCachedValue(owner, context) {
        typeHintedWithName(owner, context, CLASS_VAR)
      }
    }

    private fun PyExpression.resolvesToQualifiedNames(context: Context, vararg names: String?): Boolean {
      if (!context.typeRepresentationMode) return resolvesToQualifiedNames(context.typeContext, *names)
      if (this !is PyReferenceExpression) return false
      val qualifier = this.qualifier ?: return false
      val qName = qualifier.name + "." + this.name
      return names.any { it == qName }
    }

    private fun PyExpression.resolvesToQualifiedNames(context: TypeEvalContext, vararg names: String?): Boolean {
      val qualifiedNames = resolveToQualifiedNames(this, context)
      return names.any { it in qualifiedNames }
    }

    @ApiStatus.Internal
    @JvmStatic
    fun getAnnotationValue(owner: PyAnnotationOwner, context: TypeEvalContext): PyExpression? {
      if (context.maySwitchToAST(owner)) {
        val annotation = owner.annotation
        if (annotation != null) {
          return annotation.value
        }
      }
      else {
        val annotationText = owner.annotationValue
        if (annotationText != null) {
          return PyUtil.createExpressionFromFragment(annotationText, owner)
        }
      }
      return null
    }

    @JvmStatic
    fun getStringBasedType(
      contents: String,
      anchor: PsiElement,
      context: TypeEvalContext,
    ): Ref<PyType?>? {
      return staticWithCustomContext(context) {
        getStringBasedType(contents, anchor, it)
      }
    }

    private fun getStringBasedType(contents: String, anchor: PsiElement, context: Context): Ref<PyType?>? {
      return RecursionManager.doPreventingRecursion(anchor to contents, true) {
        val expr = PyUtil.createExpressionFromFragment(contents, anchor)
        if (expr != null) getType(expr, context) else null
      }
    }

    private fun getStringLiteralType(element: PsiElement, context: Context): PyType? {
      if (element is PyStringLiteralExpression) {
        val contents = element.stringValue
        // A multiline string literal can contain a type expression unparsable without parentheses
        return Ref.deref(
          getStringBasedType(
            if ("\n" in contents) "($contents)" else contents,
            element,
            context
          )
        )
      }
      return null
    }

    private fun getVariableTypeCommentType(
      contents: String,
      element: PsiElement,
      context: Context,
    ): Ref<PyType?>? {
      val expr = PyPsiUtils.flattenParens(PyUtil.createExpressionFromFragment(contents, element))
      if (expr != null) {
        if (element is PyTargetExpression && expr is PyTupleExpression) {
          // Such syntax is specific to "# type:" comments, unpacking in type hints is not allowed anywhere else
          // XXX: Switches stub to AST
          val topmostTarget: PyExpression? = findTopmostTarget(element)
          if (topmostTarget != null) {
            val targetToExpr = mapTargetsToAnnotations(topmostTarget, expr)
            val typeExpr = targetToExpr[element]
            if (typeExpr != null) {
              return getType(typeExpr, context)
            }
          }
        }
        else {
          return getType(expr, context)
        }
      }
      return null
    }

    private fun findTopmostTarget(target: PyTargetExpression): PyExpression? {
      val validTargetParent = PsiTreeUtil.getParentOfType(
        target,
        PyForPart::class.java,
        PyWithItem::class.java,
        PyAssignmentStatement::class.java
      )
      if (validTargetParent == null) {
        return null
      }
      val topmostTarget = PsiTreeUtil.findPrevParent(validTargetParent, target) as? PyExpression
      if (validTargetParent is PyForPart && topmostTarget !== validTargetParent.target) {
        return null
      }
      if (validTargetParent is PyWithItem && topmostTarget !== validTargetParent.target) {
        return null
      }
      if (validTargetParent is PyAssignmentStatement &&
          validTargetParent.rawTargets.indexOf(topmostTarget) < 0
      ) {
        return null
      }
      return topmostTarget
    }

    @JvmStatic
    fun mapTargetsToAnnotations(
      targetExpr: PyExpression,
      typeExpr: PyExpression,
    ): Map<PyTargetExpression, PyExpression> {
      val targetsNoParen = PyPsiUtils.flattenParens(targetExpr)
      val typesNoParen = PyPsiUtils.flattenParens(typeExpr)
      if (targetsNoParen == null || typesNoParen == null) {
        return mutableMapOf()
      }
      if (targetsNoParen is PySequenceExpression && typesNoParen is PySequenceExpression) {
        val result = Ref<MutableMap<PyTargetExpression?, PyExpression?>>(LinkedHashMap())
        mapTargetsToExpressions(targetsNoParen, typesNoParen, result)
        return if (result.isNull) mutableMapOf()
        else Collections.unmodifiableMap<PyTargetExpression, PyExpression>(
          result.get()
        )
      }
      else if (targetsNoParen is PyTargetExpression && typesNoParen !is PySequenceExpression) {
        return ImmutableMap.of(targetsNoParen, typesNoParen)
      }
      return emptyMap()
    }

    private fun mapTargetsToExpressions(
      targetSequence: PySequenceExpression,
      valueSequence: PySequenceExpression,
      result: Ref<MutableMap<PyTargetExpression?, PyExpression?>>,
    ) {
      val targets = targetSequence.elements
      val values = valueSequence.elements

      if (targets.size != values.size) {
        result.set(null)
        return
      }

      for (i in targets.indices) {
        val target = PyPsiUtils.flattenParens(targets[i])
        val value = PyPsiUtils.flattenParens(values[i])

        if (target == null || value == null) {
          result.set(null)
          return
        }

        if (target is PySequenceExpression && value is PySequenceExpression) {
          mapTargetsToExpressions(target, value, result)
          if (result.isNull) {
            return
          }
        }
        else if (target is PyTargetExpression && value !is PySequenceExpression) {
          val map = checkNotNull(result.get())
          map[target] = value
        }
        else {
          result.set(null)
          return
        }
      }
    }

    private fun getCallableType(resolved: PsiElement, context: Context): PyType? {
      if (resolved is PySubscriptionExpression) {
        if (resolved.operand.resolvesToQualifiedNames(
            context.typeContext,
            CALLABLE,
            CALLABLE_EXT
          )
        ) {
          var returnType: PyType? = PyAnyType.unknown

          val indexExpr = resolved.indexExpression
          if (indexExpr is PyTupleExpression) {
            val elements = indexExpr.elements
            if (elements.size >= 2) {
              val parametersExpr = elements[0]
              val returnTypeExpr = elements[1]
              returnType = getType(returnTypeExpr, context).derefOrUnknown()
              if (returnType is PyVariadicType) {
                returnType = PyAnyType.unknown
              }
              if (parametersExpr is PyEllipsisLiteralExpression) {
                return PyCallableTypeImpl.withUnknownParameters(returnType)
              }
              val parametersType = Ref.deref(getType(parametersExpr, context))
              if (parametersType is PyCallableParameterListType) {
                return PyCallableTypeImpl(parametersType.parameters, returnType)
              }
              if (parametersType is PyCallableParameterVariadicType) {
                return PyCallableTypeImpl(parametersType, returnType)
              }
            }
          }
          return PyCallableTypeImpl.withUnknownParameters(returnType)
        }
      }
      else if (resolved is PyTargetExpression) {
        if (resolved.resolvesToQualifiedNames(
            context.typeContext,
            CALLABLE,
            CALLABLE_EXT,
          )
        ) {
          return PyCallableTypeImpl.withUnknownParameters(PyAnyType.unknown)
        }
      }
      return null
    }

    private fun getNeverType(element: PsiElement): PyType? {
      val qName: String? = element.getQualifiedName()
      if (qName == null) return null
      if (qName in listOf(NEVER, NEVER_EXT)) {
        return PyNeverType.NEVER
      }
      if (qName in listOf(NO_RETURN, NO_RETURN_EXT)) {
        return PyNeverType.NO_RETURN
      }
      return null
    }

    private fun getUnionType(element: PsiElement, context: Context): Ref<PyType?>? {
      if (element is PySubscriptionExpression) {
        if (element.operand.resolvesToQualifiedNames(context.typeContext, UNION)) {
          val union = PyUnionType.unionOrNever(getIndexTypes(element, context))
          return if (union != null) Ref(union) else null
        }
      }
      else if (element is PyBinaryExpression && element.operator === PyTokenTypes.OR) {
        val left = element.leftExpression ?: return null
        val right = element.rightExpression ?: return null

        if (isOperatorCallOperand(left, "__or__", context) ||
            isOperatorCallOperand(right, "__ror__", context)) return null

        val leftTypeRef = getType(left, context)
        val rightTypeRef = getType(right, context)
        if (leftTypeRef == null && rightTypeRef == null) return null

        val union = PyUnionType.unionOrUnknown(leftTypeRef.derefOrUnknown(), rightTypeRef.derefOrUnknown())
        return if (union != null) Ref(union) else null
      }
      return null
    }

    private fun getConcatenateType(element: PsiElement, context: Context): PyType? {
      if (element !is PySubscriptionExpression) return null
      if (!element.operand.resolvesToQualifiedNames(context.typeContext, CONCATENATE, CONCATENATE_EXT)) return null
      val tupleExpression = (element.indexExpression as? PyTupleExpression) ?: return null

      val arguments = tupleExpression.elements.toList()
      if (arguments.size < 2) return null

      val prefixTypeExprs = arguments.subList(0, arguments.size - 1)
      val prefixTypes = prefixTypeExprs.map { getType(it, context.typeContext).derefOrUnknown() }

      val lastTypeExpr = arguments[arguments.size - 1]
      val paramSpecType = if (lastTypeExpr is PyEllipsisLiteralExpression) {
        null
      }
      else {
        Ref.deref(getType(lastTypeExpr, context.typeContext)) as? PyParamSpecType
        ?: return null
      }
      return PyConcatenateType(prefixTypes, paramSpecType)
    }

    private fun getTypeParameterTypeFromDeclaration(element: PsiElement, context: Context): PyTypeParameterType? {
      if (element !is PyCallExpression) return null
      val typeParameterKind: PyAstTypeParameter.Kind? = getTypeParameterKindFromDeclaration(
        element,
        context.typeContext
      )
      if (typeParameterKind == null) return null
      val arguments = element.arguments
      val nameArgument = arguments.firstOrNull() as? PyStringLiteralExpression
      if (nameArgument !is PyStringLiteralExpression) return null
      val name: String = nameArgument.stringValue
      val defaultExpression = element.getKeywordArgument("default")
      val boundExpression = if (context.isComputeLegacyTypeParameterBoundsEnabled) element.getKeywordArgument("bound") else null
      val bound = boundExpression?.let { Ref.deref(getType(it, context)) } ?: PyAnyType.unknown
      val defaultType = if (defaultExpression != null) getType(defaultExpression, context) else null
      val variance: PyVariance = getTypeVarVarianceFromDeclaration(element)
      when (typeParameterKind) {
        PyAstTypeParameter.Kind.TypeVar -> {
          // TypeVar __init__ parameters:
          // (name, *constraints, bound = None, contravariant = False, covariant = False, infer_variance = False, default = ...)
          val constraints = if (context.isComputeLegacyTypeParameterBoundsEnabled) {
            arguments.drop(1).takeWhile { it !is PyKeywordArgument }.map { getType(it, context).derefOrUnknown() }
          }
          else emptyList()
          val assignStmt = element.getParent() as? PyAssignmentStatement
          val mappingPair = assignStmt?.targetsToValuesMapping?.firstOrNull { pair -> pair.second == element }
          val declarationElement = mappingPair?.first as? PyQualifiedNameOwner
          return PyTypeVarTypeImpl(name, constraints, bound, defaultType, variance).withDeclarationElement(declarationElement)
        }

        PyAstTypeParameter.Kind.TypeVarTuple -> {
          val defaultType = (Ref.deref(defaultType) as? PyPositionalVariadicType)?.let { Ref(it) }
          return PyTypeVarTupleTypeImpl(name)
            .withBound(bound)
            .withDefaultType(defaultType)
            .withVariance(variance)
        }

        PyAstTypeParameter.Kind.ParamSpec -> {
          return PyParamSpecType(name)
            .withBound(bound)
            .withDefaultType(getParamSpecDefaultType(defaultExpression, defaultType))
            .withVariance(variance)
        }
      }
    }

    @Suppress("KotlinConstantConditions") // caused by systematical if conditions
    private fun getTypeVarVarianceFromDeclaration(assignedCall: PyCallExpression): PyVariance {
      val covariant = PyEvaluator.evaluateAsBooleanNoResolve(assignedCall.getKeywordArgument("covariant"), false)
      val contravariant = PyEvaluator.evaluateAsBooleanNoResolve(assignedCall.getKeywordArgument("contravariant"), false)
      val inferVariance = PyEvaluator.evaluateAsBooleanNoResolve(assignedCall.getKeywordArgument("infer_variance"), false)

      if (covariant && !contravariant) {
        return PyVariance.COVARIANT
      }
      else if (contravariant && !covariant) {
        return PyVariance.CONTRAVARIANT
      }
      else if (contravariant && covariant) {
        // Note that Python does not officially support bivariance. Change this to invariant if necessary.
        return PyVariance.BIVARIANT
      }
      else if (inferVariance) {
        return PyVariance.INFER_VARIANCE
      }
      else {
        return PyVariance.INVARIANT
      }
    }

    @ApiStatus.Internal
    fun getTypeParameterKindFromDeclaration(
      callExpression: PyCallExpression,
      context: TypeEvalContext,
    ): PyAstTypeParameter.Kind? {
      val callee = callExpression.callee
      if (callee != null) {
        val calleeQNames = resolveToQualifiedNames(callee, context)
        if (TYPE_VAR_TUPLE in calleeQNames || TYPE_VAR_TUPLE_EXT in calleeQNames) return PyAstTypeParameter.Kind.TypeVarTuple
        if (TYPE_VAR in calleeQNames || TYPE_VAR_EXT in calleeQNames) return PyAstTypeParameter.Kind.TypeVar
        if (PARAM_SPEC in calleeQNames || PARAM_SPEC_EXT in calleeQNames) return PyAstTypeParameter.Kind.ParamSpec
      }
      return null
    }

    @JvmStatic
    @ApiStatus.Internal
    fun getTypeParameterTypeFromTypeParameter(
      typeParameter: PyTypeParameter,
      context: TypeEvalContext,
    ): PyTypeParameterType? {
      return staticWithCustomContext(context) {
        getTypeParameterTypeFromTypeParameter(typeParameter, it)
      }
    }

    /**
     * Returns true if [typeHint] is in the default or the bound of a type parameter of a list.
     * [typeParameter] must also be that type parameter or a later one of the same list.
     * Such a reference is invalid. A reference to an earlier type parameter is valid in a default.
     */
    private fun isSelfOrForwardTypeParameterReference(typeHint: PsiElement, typeParameter: PyTypeParameter): Boolean {
      val referringTypeParameter = PsiTreeUtil.getContextOfType(typeHint, PyTypeParameter::class.java, false) ?: return false
      val typeParameters = (referringTypeParameter.parent as? PyTypeParameterList)?.typeParameters ?: return false
      val index = typeParameters.indexOf(typeParameter)
      return index >= 0 && index >= typeParameters.indexOf(referringTypeParameter)
    }

    /** Whether [type] contains [typeParameter] or a later type parameter of the same list. */
    private fun containsSelfOrForwardTypeParameter(type: PyType?, typeParameter: PyTypeParameter, context: TypeEvalContext): Boolean {
      val typeParameters = (typeParameter.parent as? PyTypeParameterList)?.typeParameters ?: return false
      val index = typeParameters.indexOf(typeParameter)
      if (index < 0) return false
      return with(PyTypeChecker) { type.collectGenerics(context) }.allTypeParameters.any {
        typeParameters.indexOf(it.declarationElement as? PyTypeParameter) >= index
      }
    }

    /**
     * The type of the type parameter [element].
     * Without [withDefaultAndBound], the type has no default, no bound and no constraints.
     */
    private fun getTypeParameterTypeFromTypeParameter(
      element: PsiElement,
      context: Context,
      withDefaultAndBound: Boolean = true,
    ): PyTypeParameterType? {
      if (element !is PyTypeParameter) return null
      val name = element.name ?: return null

      val typeParameterOwner = ScopeUtil.getScopeOwner(element)
      val scopeOwner: PyQualifiedNameOwner? = typeParameterOwner as? PyQualifiedNameOwner

      val (defaultExpression, boundFragment) = if (withDefaultAndBound) getDefaultAndBoundFragments(element) else null to null
      val defaultType = defaultExpression?.let {
        val defaultExprWithoutParens = PyPsiUtils.flattenParens(it)
        if (defaultExprWithoutParens != null) {
          getTypePreventingRecursion(defaultExprWithoutParens, context)
        }
        else Ref<PyType?>(PyAnyType.unknown)
      }

      val boundExpression = PyPsiUtils.flattenParens(boundFragment)
      val (declaredBoundType, declaredConstraints) = when (boundExpression) {
        null -> PyAnyType.unknown to emptyList()

        is PyTupleExpression -> PyAnyType.unknown to boundExpression.elements.map {
          getTypePreventingRecursion(it, context).derefOrUnknown()
        }

        else -> getTypePreventingRecursion(boundExpression, context).derefOrUnknown() to emptyList()
      }
      val isInvalidBound = (declaredConstraints + declaredBoundType).any {
        containsSelfOrForwardTypeParameter(it, element, context.typeContext)
      }
      val boundType = if (isInvalidBound) PyAnyType.unknown else declaredBoundType
      val constraints = if (isInvalidBound) emptyList() else declaredConstraints

      val variance =
        if (scopeOwner is PyFunction) PyVariance.INVARIANT else PyVariance.INFER_VARIANCE

      val declarationElement = element as? PyQualifiedNameOwner

      return when (element.kind) {
        PyAstTypeParameter.Kind.TypeVar -> {
          PyTypeVarTypeImpl(name, constraints, boundType, defaultType, variance)
            .withScopeOwner(scopeOwner)
            .withDeclarationElement(declarationElement)
        }

        PyAstTypeParameter.Kind.TypeVarTuple -> {
          val defaultType = (defaultType?.get() as? PyPositionalVariadicType)?.let { Ref(it) }
          PyTypeVarTupleTypeImpl(name)
            .withScopeOwner(scopeOwner)
            .withBound(boundType)
            .withDefaultType(defaultType)
            .withVariance(variance)
            .withDeclarationElement(declarationElement)
        }

        PyAstTypeParameter.Kind.ParamSpec -> {
          PyParamSpecType(name)
            .withScopeOwner(scopeOwner)
            .withBound(boundType)
            .withDefaultType(getParamSpecDefaultType(defaultExpression, defaultType))
            .withVariance(variance)
            .withDeclarationElement(declarationElement)
        }
      }
    }

    /** The default and the bound of [typeParameter], parsed from their text once for each PSI change. */
    private fun getDefaultAndBoundFragments(typeParameter: PyTypeParameter): Pair<PyExpression?, PyExpression?> =
      CachedValuesManager.getCachedValue(typeParameter, CachedValueProvider {
        PyCodeInsightCounters.inc(PyCodeInsightCounters.Counter.TYPE_PARAMETER_FRAGMENT_PARSES)
        CachedValueProvider.Result.create(
          Pair(typeParameter.defaultExpressionText?.let { PyUtil.createExpressionFromFragment(it, typeParameter) },
               typeParameter.boundExpressionText?.let { PyUtil.createExpressionFromFragment(it, typeParameter) }),
          PsiModificationTracker.MODIFICATION_COUNT,
        )
      })

    /**
     * Returns [PyAnyType.unknown] for the `...` default of a ParamSpec.
     * An explicit `...` type argument of a ParamSpec gets the same type.
     */
    private fun getParamSpecDefaultType(defaultExpression: PyExpression?, defaultType: Ref<PyType?>?): Ref<PyType>? {
      if (PyPsiUtils.flattenParens(defaultExpression) is PyEllipsisLiteralExpression) {
        return Ref<PyType>(PyAnyType.unknown)
      }
      return (Ref.deref(defaultType) as? PyCallableParameterVariadicType)?.let { Ref<PyType>(it) }
    }

    private fun getTypePreventingRecursion(expression: PyExpression, context: Context): Ref<PyType?>? {
      return RecursionManager.doPreventingRecursion(expression, false) {
        getType(expression, context)
      }
    }

    // See https://peps.python.org/pep-0484/#scoping-rules-for-type-variables
    private fun getTypeParameterScope(
      name: String,
      typeHint: PyExpression,
      context: Context,
    ): PyQualifiedNameOwner? {
      if (!context.isComputeTypeParameterScopeEnabled) return null

      val typeHintContext = getStubRetainedTypeHintContext(typeHint)
      val typeParamOwnerCandidates =
        generateSequence(typeHintContext) { PsiTreeUtil.getStubOrPsiParentOfType(it, ScopeOwner::class.java) }
          .filter { it is PyFunction || it is PyClass }
          .map { it as PyQualifiedNameOwner }
          .toList()

      val closestOwner = typeParamOwnerCandidates.firstOrNull()
      // A class with a type parameter list does not bind traditional type variables, so an outer scope can bind them.
      val isNewStyleClass = closestOwner is PyClass && closestOwner.typeParameterList != null
      if (closestOwner is PyFunction || isNewStyleClass) {
        val typeParameterType = typeParamOwnerCandidates.asSequence()
          .drop(1)
          .firstNotNullOfOrNull { findSameTypeParameterInDefinition(it, name, context) }
        if (typeParameterType != null) {
          return typeParameterType.scopeOwner
        }
      }
      // In `def f(x: Unresolved[T])`, the annotation has no type, so the signature does not show `T`. The function still binds it.
      if (closestOwner is PyFunction && isArgumentOfUnresolvedGenericInSignature(typeHintContext, closestOwner, context.typeContext)) {
        return closestOwner
      }
      if (closestOwner != null && !isNewStyleClass) {
        val prevComputeTypeParameterScope = context.setComputeTypeParameterScopeEnabled(false)
        try {
          if (findSameTypeParameterInDefinition(closestOwner, name, context) != null) return closestOwner
        }
        finally {
          context.setComputeTypeParameterScopeEnabled(prevComputeTypeParameterScope)
        }
        // A class body can declare an old-style type alias with its own type parameters.
        if (closestOwner !is PyClass) return null
      }

      // old-style type aliases of form `ListOf = list[T]` or `ListOf: TypeAlias = list[T]`
      // Without the AST, the value of the alias is a fragment, and the target of the alias is its context.
      if (typeHintContext is PyTargetExpression) {
        val assignedValue = PyTypingAliasStubType.getAssignedValueStubLike(typeHintContext)
        if (assignedValue != null && PsiTreeUtil.isAncestor(assignedValue, typeHint, false) && isTypeAliasValue(assignedValue, context)) {
          return typeHintContext
        }
        return null
      }
      val assignment = PsiTreeUtil.getParentOfType(
        typeHintContext,
        PyAssignmentStatement::class.java,
        false,
        PyStatement::class.java
      )
      if (assignment != null) {
        val assignedValue = PyPsiUtils.flattenParens(assignment.assignedValue)
        if (PsiTreeUtil.isAncestor(assignedValue, typeHintContext, false)) {
          val target = PyPsiUtils.flattenParens(assignment.leftHandSideExpression)
          if (target is PyTargetExpression && isTypeAliasValue(assignedValue!!, context)) {
            return target
          }
        }
      }

      return null
    }

    private fun isTypeAliasValue(assignedValue: PyExpression, context: Context): Boolean {
      val isTypeParamDeclaration = assignedValue is PyCallExpression &&
                                   getTypeParameterKindFromDeclaration(assignedValue, context.typeContext) != null
      return !isTypeParamDeclaration && PyTypingAliasStubType.looksLikeTypeHint(assignedValue)
    }

    private fun isArgumentOfUnresolvedGenericInSignature(typeHint: PsiElement, function: PyFunction, context: TypeEvalContext): Boolean {
      if (!context.maySwitchToAST(function)) return false
      val annotation = PsiTreeUtil.getParentOfType(typeHint, PyAnnotation::class.java, true, ScopeOwner::class.java) ?: return false
      val annotated = annotation.parent
      if (annotated !== function && !(annotated is PyNamedParameter && annotated.parent?.parent === function)) return false
      val resolveContext = PyResolveContext.defaultContext(context)
      return generateSequence(typeHint.parent) { it.parent }
        .takeWhile { it !== annotation }
        .filterIsInstance<PySubscriptionExpression>()
        .mapNotNull { it.operand as? PyReferenceExpression }
        .any { operand ->
          PyResolveUtil.multiResolveDeclaration(operand.getReference(resolveContext), resolveContext).all { it is PyImportElement }
        }
    }

    private fun findSameTypeParameterInDefinition(
      owner: PyQualifiedNameOwner,
      name: String,
      context: Context,
    ): PyTypeParameterType? {
      // At this moment, the definition of the TypeVar should be the type alias at the top of the stack.
      if (context.isTypeAliasStackEmpty) {
        return null
      }
      // The check evaluates the signature of the owner with an empty alias stack.
      // Otherwise, the protection against recursive aliases hides the type parameters of the signature.
      // For example, it hides `T` in `def outer() -> Alias[T]` while `def inner(x: Alias[T])` is evaluated.
      return context.withEmptyTypeAliasStack {
        val typeParameters: Iterable<PyTypeParameterType> = when (owner) {
          is PyClass -> collectTypeParameters(owner, context)
          is PyFunction -> collectTypeParameters(owner, context.typeContext)
          else -> emptyList()
        }
        typeParameters.find { name == it.name }
      }
    }

    @ApiStatus.Internal
    fun collectTypeParameters(
      function: PyFunction,
      context: TypeEvalContext,
    ): Iterable<PyTypeParameterType> {
      return StreamEx.of(*function.parameterList.parameters)
        .select(PyNamedParameter::class.java)
        .map {
          PyTypingTypeProvider().getParameterType(
            it,
            function,
            context
          )
        }
        .append(PyTypingTypeProvider().getReturnType(function, context))
        .map { Ref.deref(it) }
        .map { it.collectGenerics(context) }
        .flatMap {
          StreamEx.of<PyTypeParameterType>(it.typeVars)
            .append(it.paramSpecs)
            .append(it.typeVarTuples)
        }
    }

    private fun getStubRetainedTypeHintContext(typeHintExpression: PsiElement): PsiElement {
      val containingFile = typeHintExpression.containingFile
      // Values from PSI stubs and regular type comments
      val fragmentOwner = containingFile.context
      if (fragmentOwner != null) {
        return fragmentOwner
      }
      else if (containingFile is PyFunctionTypeAnnotationFile || containingFile is PyTypeHintFile) {
        return PyPsiUtils.getRealContext(typeHintExpression)
      }
      else {
        return typeHintExpression
      }
    }

    fun getUnpackedType(element: PsiElement, context: TypeEvalContext): PyPositionalVariadicType? {
      var typeRef: Ref<PyType?>? = getTypeFromStarExpression(element, context)
      if (typeRef == null) {
        typeRef = getTypeFromUnpackOperator(element, context)
      }
      if (typeRef == null) {
        return null
      }
      val expressionType = typeRef.get()
      if (expressionType is PyTupleType) {
        return PyUnpackedTupleTypeImpl(expressionType.elementTypes, expressionType.isHomogeneous)
      }
      if (expressionType is PyTypeVarTupleType) {
        return expressionType
      }
      return null
    }

    private fun getTypeFromUnpackOperator(element: PsiElement, context: TypeEvalContext): Ref<PyType?>? {
      if (element !is PySubscriptionExpression ||
          !element.operand.resolvesToQualifiedNames(context, UNPACK, UNPACK_EXT)
      ) {
        return null
      }
      val indexExpression = element.indexExpression
      if (!(indexExpression is PyReferenceExpression || indexExpression is PySubscriptionExpression)) return null
      return Ref(getType(indexExpression, context).derefOrUnknown())
    }

    private fun getTypeFromStarExpression(element: PsiElement, context: TypeEvalContext): Ref<PyType?>? {
      if (element !is PyStarExpression) return null
      val starredExpression = element.expression
      if (!(starredExpression is PyReferenceExpression || starredExpression is PySubscriptionExpression)) return null
      return Ref(getType(starredExpression, context).derefOrUnknown())
    }

    private fun getIndexTypes(expression: PySubscriptionExpression, context: Context): List<PyType?> {
      val indexExpr = PyPsiUtils.flattenParens(expression.indexExpression)
      val elements = if (indexExpr is PyTupleExpression) indexExpr.elements.asList() else listOfNotNull(indexExpr)
      return elements.map { getType(it, context).derefOrUnknown() }
    }

    /**
     * Parameterizes [pyClass] through its generic definition when the raw [actualTypeParams] are not in the final shape.
     * This is the case when a type parameter has a default,
     * or when a class generic only over one ParamSpec gets `A[int, str]` as a shorthand for `A[[int, str]]`.
     */
    private fun parameterizeClassThroughDefinition(
      pyClass: PyClass,
      actualTypeParams: List<PyType?>,
      context: Context,
    ): PyClassType? {
      val genericDefinitionType = RecursionManager.doPreventingRecursion(pyClass, false) {
        findGenericDefinitionForParameterization(pyClass, context.typeContext)
      } ?: return null
      val typeParameters = genericDefinitionType.typeArguments
      val hasDefaults = typeParameters.any { it is PyTypeParameterType && it.defaultType != null }
      val isSingleParamSpecParameterization = actualTypeParams.isNotEmpty() && typeParameters.singleOrNull() is PyParamSpecType
      if (hasDefaults || isSingleParamSpecParameterization) {
        val parameterizedType = PyTypeChecker.parameterizeType(genericDefinitionType, actualTypeParams, context.typeContext)
        if (parameterizedType is PyClassType && parameterizedType.isParameterized) {
          return parameterizedType
        }
      }
      return null
    }

    @ApiStatus.Internal
    @JvmStatic
    fun parameterizeType(type: PyType, context: TypeEvalContext): PyClassType? {
      val classType = type as? PyClassType ?: return null
      if (classType is PyTypedDictType) return null

      if (type.classQName == PyNames.FQN.TUPLE && type !is PyTupleType) {
        return PyTupleType.createHomogeneous(type.pyClass, PyAnyType.unknown)
      }

      val collected = type.collectGenerics(context)

      // If the type already contains type parameters, keep it as-is
      if (!collected.isEmpty) {
        return PyTypeChecker.parameterizeType(type, emptyList(), context) as? PyClassType
      }

      val genericDef = RecursionManager.doPreventingRecursion(classType.pyClass, false) {
        findGenericDefinitionForParameterization(classType.pyClass, context)
      } ?: return null

      return PyTypeChecker.parameterizeType(genericDef, emptyList(), context) as? PyClassType
    }

    private fun findGenericDefinitionForParameterization(pyClass: PyClass, context: TypeEvalContext): PyClassType? {
      if (pyClass.typeParameterList != null) return PyTypeChecker.findGenericDefinitionType(pyClass, context)
      // Applying the arguments needs the defaults and parameter shape. A bound can refer back to this class.
      return staticWithCustomContext(context) {
        it.withoutLegacyTypeParameterBounds { PyTypeChecker.findGenericDefinitionType(pyClass, context) }
      }
    }

    private fun getTypeFromTypeAlias(
      alias: PyQualifiedNameOwner,
      typeHint: PsiElement,
      element: PsiElement,
      context: Context,
    ): Ref<PyType?>? {
      if (element is PyExpression) {
        if (alias is PyTypeAliasStatement) {
          return getTypeFromTypeAliasStatement(alias, typeHint, element, context)
        }

        val assignedTypeRef: Ref<PyType?>? = getType(element, context, parameterizeTopLevel = false)
        if (assignedTypeRef != null) {
          val assignedType = assignedTypeRef.get()
          if (assignedType.isAnyOrUnknown) {
            return assignedTypeRef
          }
          if (typeHint is PySubscriptionExpression) {
            val indexTypes = getIndexTypes(typeHint, context)
            return Ref(PyTypeChecker.parameterizeType(assignedType, indexTypes, context.typeContext) ?: PyAnyType.unknown)
          }
          if (typeHint is PyReferenceExpression) {
            if (assignedType !is PyTypeParameterType) {
              val typeAliasTypeParams =
                assignedType.collectGenerics(context.typeContext).allTypeParameters
              if (!typeAliasTypeParams.isEmpty()) {
                return Ref(
                  PyTypeChecker.parameterizeType(
                    assignedType,
                    emptyList(),
                    context.typeContext
                  )
                )
              }
              return Ref(assignedType)
            }
          }
        }
      }
      return null
    }

    private fun getTypeFromTypeAliasStatement(
      typeAliasStatement: PyTypeAliasStatement,
      typeHint: PsiElement,
      assignedExpression: PyExpression,
      context: Context,
    ): Ref<PyType?>? {
      val assignedTypeRef: Ref<PyType?>? = getType(assignedExpression, context)
      if (assignedTypeRef != null) {
        val assignedType = assignedTypeRef.get()
        if (assignedType == null) {
          return assignedTypeRef
        }
        val indexTypes = if (typeHint is PySubscriptionExpression)
          getIndexTypes(typeHint, context)
        else emptyList()

        val typeParameters = typeAliasStatement.typeParameterList?.typeParameters ?: emptyList()
        val typeAliasTypeParams = typeParameters.mapNotNull { getTypeParameterTypeFromTypeParameter(it, context) }
        if (!typeAliasTypeParams.isEmpty()) {
          val substitutions = PyTypeChecker.mapTypeParametersToSubstitutions(
            typeAliasTypeParams,
            indexTypes,
            PyTypeParameterMapping.Option.USE_DEFAULTS,
            PyTypeParameterMapping.Option.MAP_UNMATCHED_EXPECTED_TYPES_TO_ANY
          )

          return if (substitutions != null)
            Ref(PyTypeChecker.substitute(assignedType, substitutions, context.typeContext))
          else null
        }
        return assignedTypeRef
      }
      return null
    }

    private fun getParameterizedType(element: PsiElement, context: Context): PyType? {
      if (element is PySubscriptionExpression) {
        val operand = element.operand
        val indexExpr = element.indexExpression
        if (indexExpr != null) {
          val operandType = Ref.deref(getType(operand, context))
          val indexTypes = getIndexTypes(element, context)
          if (operandType != null) {
            if (operandType is PyNamedTupleType) {
              parameterizeNamedTupleType(operandType, indexTypes, context.typeContext)?.let {
                return it
              }
            }
            if (operandType is PyClassType) {
              if (operandType !is PyTupleType && PyNames.FQN.TUPLE == operandType.pyClass.qualifiedName) {
                if (indexExpr is PyTupleExpression) {
                  val arguments = indexExpr.elements.map { PyPsiUtils.flattenParens(it) }

                  if (arguments.size == 2 && arguments.last() is PyEllipsisLiteralExpression) {  // Homogeneous
                    if (arguments.first() is PyEllipsisLiteralExpression) {
                      return PyTupleType.createHomogeneous(element, PyAnyType.unknown)
                    }

                    val indexType = indexTypes.first()
                    if (indexType is PyPositionalVariadicType) {
                      return PyTupleType.createHomogeneous(element, PyAnyType.unknown)
                    }
                    return PyTupleType.createHomogeneous(element, indexType)
                  }

                  val elementTypes = arguments.zip(indexTypes) { argument, indexType ->
                    when (argument) {
                      is PyEllipsisLiteralExpression -> PyAnyType.unknown
                      is PyTupleExpression if argument.elements.isEmpty() -> PyAnyType.unknown
                      else -> indexType
                    }
                  }
                  return PyTupleType.create(element, elementTypes)
                }

                if (indexExpr is PyEllipsisLiteralExpression) {
                  return PyTupleType.create(element, listOf(PyAnyType.unknown))
                }
                return PyTupleType.create(element, indexTypes)
              }

              if (isGeneric(operandType, context.typeContext)) {
                parameterizeClassThroughDefinition(operandType.pyClass, indexTypes, context)?.let {
                  return it.toInstance()
                }
              }
              else {
                return null
              }
            }
            return PyTypeChecker.parameterizeType(operandType, indexTypes, context.typeContext)
          }
        }
      }
      return null
    }

    private fun getCollection(element: PsiElement, context: TypeEvalContext): PyType? {
      val typingName: String? = element.getQualifiedName()

      val builtinName: String? = BUILTIN_COLLECTION_CLASSES[typingName]
      if (builtinName != null) return PyLegacyDocstringTypeParser.getTypeByName(element, builtinName, context)

      val collectionName: String? = COLLECTIONS_CLASSES[typingName]
      if (collectionName != null) return PyLegacyDocstringTypeParser.getTypeByName(element, collectionName, context)

      return null
    }

    private fun tryResolving(expression: PyExpression, context: TypeEvalContext): List<PsiElement> {
      return tryResolvingWithAliases(expression, context, false).map { it.second }
    }

    private fun tryResolvingWithAliases(
      expression: PyExpression,
      context: TypeEvalContext,
      typeRepresentation: Boolean,
    ): List<Pair<PyQualifiedNameOwner?, PsiElement>> {
      val elements: MutableList<Pair<PyQualifiedNameOwner?, PsiElement>> = ArrayList()
      if (expression is PyReferenceExpression) {
        val results: List<PsiElement?>
        if (typeRepresentation) {
          results = expression.resolveTypeRepresentationReference(context)
        }
        else {
          if (context.maySwitchToAST(expression)) {
            val resolveContext = PyResolveContext.defaultContext(context)
            results = PyUtil.multiResolveTopPriority(expression, resolveContext)
          }
          else {
            results = tryResolvingOnStubs(expression, context)
          }
        }
        for (element in results) {
          val cls = PyUtil.turnConstructorIntoClass(element as? PyFunction)
          if (cls != null) {
            elements.add(null to cls)
            continue
          }
          val name: String? = element?.getQualifiedName()
          if (name != null && name in OPAQUE_NAMES) {
            elements.add(null to element)
            continue
          }
          // Presumably, a TypeVar definition or a type alias
          if (element is PyTargetExpression) {
            val assignedValue = PyTypingAliasStubType.getAssignedValueStubLike(element)
            if (assignedValue != null) {
              val typeAliasTypeValue = (assignedValue as? PyCallExpression)?.let { getTypeAliasTypeValue(it, context) }
              elements.add(element to (typeAliasTypeValue ?: assignedValue))
              continue
            }
          }
          if (element is PyTypeAliasStatement) {
            val assignedValue: PyExpression?
            if (context.maySwitchToAST(element)) {
              assignedValue = element.typeExpression
            }
            else {
              val assignedTypeText = element.typeExpressionText
              assignedValue =
                if (assignedTypeText != null) PyUtil.createExpressionFromFragment(assignedTypeText, element) else null
            }
            if (assignedValue != null) {
              elements.add(element to assignedValue)
              continue
            }
          }
          if (element != null) {
            elements.add(null to element)
          }
        }
      }
      if (expression is PySubscriptionExpression) {
        // Possibly a parameterized type alias
        val operandExpression = expression.operand
        val results = tryResolvingWithAliases(operandExpression, context, typeRepresentation)
        for (pair in results) {
          // If the parameterized type is a type alias
          if (pair.first != null) {
            elements.add(pair)
          }
        }
      }
      return elements.ifEmpty { listOf(null to expression) }
    }

    private fun PyReferenceExpression.resolveTypeRepresentationReference(context: TypeEvalContext): List<PsiElement?> {
      val qualifiedName = asQualifiedName() ?: return emptyList()
      val contextFile = FileContextUtil.getContextFile(this) ?: return emptyList()
      return PyPsiFacadeImpl.resolveQName(qualifiedName, contextFile)
        .ifEmpty { listOfNotNull(resolveByTypeEngineModuleName(qualifiedName, contextFile, context)) }
    }

    private fun tryResolvingOnStubs(
      expression: PyReferenceExpression,
      context: TypeEvalContext,
    ): List<PsiElement?> {
      val qualifiedName = expression.asQualifiedName()
      val pyFile = FileContextUtil.getContextFile(expression) as? PyFile

      val containingFile = expression.containingFile
      val anchor = containingFile.context
      if (containingFile is PyExpressionCodeFragment && anchor is PyClass && anchor.typeParameterList != null && qualifiedName != null) {
        return PyResolveUtil.resolveQualifiedNameInGenericClassHeader(qualifiedName, anchor, context)
      }
      val scopeOwner: ScopeOwner? = when {
        anchor == null -> pyFile
        // The scope owner of a fragment knows that a parameter or return annotation is resolved outside of the function
        containingFile is PyExpressionCodeFragment -> ScopeUtil.getScopeOwner(containingFile)
        anchor is ScopeOwner -> anchor
        else -> ScopeUtil.getScopeOwner(anchor)
      }

      if (scopeOwner != null && qualifiedName != null) {
        val unqualifiedName = qualifiedName.firstComponent
        val shouldPreferFileScopeForBuiltinGenericAlias = qualifiedName.componentCount == 1 &&
                                                          unqualifiedName in TYPING_BUILTINS_GENERIC_ALIASES.keys &&
                                                          pyFile != null &&
                                                          scopeOwner is PyClass

        if (shouldPreferFileScopeForBuiltinGenericAlias) {
          val fileLevelResults = PyResolveUtil.resolveQualifiedNameInScope(qualifiedName, pyFile, context)
          if (fileLevelResults.isNotEmpty()) {
            return fileLevelResults
          }
        }

        return PyResolveUtil.resolveQualifiedNameInScope(qualifiedName, scopeOwner, context)
      }
      return mutableListOf(expression)
    }

    fun resolveToQualifiedNames(expression: PyExpression, context: TypeEvalContext): Collection<String> =
      tryResolving(expression, context).flatMapTo(mutableSetOf()) { element ->
        val qName = element.getQualifiedName() ?: return@flatMapTo emptyList()
        // For builtins, QualifiedNameFinder now yields "builtins.<name>". Expose the short form too so callers
        // matching against bare builtin names (e.g. PyNames.TYPE) keep working.
        val shortName = PyNames.FQN.unqualifyBuiltinName(qName)
        if (shortName != null && shortName != qName) listOf(qName, shortName) else listOf(qName)
      }

    private fun PsiElement.getQualifiedName(): String? = when (this) {
      is PyQualifiedNameOwner -> this.qualifiedName
      is PyQualifiedExpression -> this.asQualifiedName().toString()
      else -> null
    }

    @JvmStatic
    fun toAsyncIfNeeded(function: PyFunction, returnType: PyType?): PyType? {
      if (function.isAsync && function.isAsyncAllowed) {
        if (!function.isGenerator) {
          return returnType.wrapInCoroutineType(function)
        }
        val desc = GeneratorTypeDescriptor.fromGenerator(returnType)
        if (desc != null) {
          val classType = PyPsiFacade.getInstance(function.project).createClassByQName(ASYNC_GENERATOR, function)
          val generics = listOf(desc.yieldType, desc.sendType)
          return if (classType != null) PyCollectionTypeImpl(classType, false, generics) else PyAnyType.unknown
        }
      }
      return returnType
    }

    /**
     * Bound narrowed types shouldn't leak out of its scope, since it is bound to a particular call site.
     */
    @JvmStatic
    fun removeNarrowedTypeIfNeeded(type: PyType?): PyType? {
      if (type is PyNarrowedType && type.isBound()) {
        return PyBuiltinCache.getInstance(type.original).boolType ?: PyAnyType.unknown
      }
      else {
        return type
      }
    }

    private fun PyType?.wrapInCoroutineType(anchor: PsiElement): PyType? {
      val facade = PyPsiFacade.getInstance(anchor.project)
      val targetClass =
        facade.createClassByQName(PyNames.FQN.COROUTINE_TYPE, anchor)
        ?: facade.createClassByQName(COROUTINE, anchor)
        ?: return PyAnyType.unknown
      return PyCollectionTypeImpl(
        targetClass,
        false,
        listOf(PyAnyType.unknown, PyAnyType.unknown, this)
      )
    }

    @JvmStatic
    fun wrapInGeneratorType(
      elementType: PyType?,
      sendType: PyType?,
      returnType: PyType?,
      anchor: PsiElement,
    ): PyType? {
      val generator = PyPsiFacade.getInstance(anchor.project).createClassByQName(GENERATOR, anchor)
      return if (generator != null) PyCollectionTypeImpl(
        generator,
        false,
        listOf(elementType, sendType, returnType)
      )
      else PyAnyType.unknown
    }

    @JvmStatic
    fun unwrapCoroutineReturnType(coroutineType: PyType?): Ref<PyType?>? {
      if (coroutineType !is PyClassType || !coroutineType.isParameterized) return null
      val qName = coroutineType.classQName

      if (AWAITABLE == qName) {
        return Ref(coroutineType.typeArguments.getOrNull(0))
      }

      if (qName in arrayOf(COROUTINE, PyNames.FQN.COROUTINE_TYPE)) {
        return Ref(coroutineType.typeArguments.getOrNull(2))
      }

      return null
    }

    @JvmStatic
    fun coroutineOrGeneratorElementType(coroutineOrGeneratorType: PyType?): Ref<PyType?>? {
      if (coroutineOrGeneratorType !is PyClassType || !coroutineOrGeneratorType.isParameterized) return null
      val qName = coroutineOrGeneratorType.classQName

      if (AWAITABLE == qName) {
        return Ref(coroutineOrGeneratorType.typeArguments.getOrNull(0))
      }

      if (qName in arrayOf(COROUTINE, PyNames.FQN.COROUTINE_TYPE, GENERATOR)) {
        return Ref(coroutineOrGeneratorType.typeArguments.getOrNull(2))
      }

      return null
    }

    /**
     * Returns the value of a `TypeAliasType(name, value, ...)` call, or `null` if [call] does not create a `TypeAliasType`.
     */
    @ApiStatus.Internal
    fun getTypeAliasTypeValue(call: PyCallExpression, context: TypeEvalContext): PyExpression? {
      if (!call.isCalleeText("TypeAliasType")) return null
      val callee = call.callee as? PyReferenceExpression ?: return null
      if (!callee.resolvesToQualifiedNames(context, TYPE_ALIAS_TYPE, TYPE_ALIAS_TYPE_EXT)) return null
      return call.getArgument(1, "value", PyExpression::class.java)
    }

    /**
     * Checks whether the given assignment is type hinted with `typing.TypeAlias`.
     *
     *
     * It can be done either with a variable annotation or a type comment.
     */
    @JvmStatic
    fun isExplicitTypeAlias(assignment: PyAssignmentStatement, context: TypeEvalContext): Boolean {
      val target = assignment.targets.firstOrNull() as? PyTargetExpression ?: return false
      return isExplicitTypeAlias(target, context)
    }

    fun isExplicitTypeAlias(targetExpression: PyTargetExpression, context: TypeEvalContext): Boolean {
      val annotationValue: PyExpression? = getAnnotationValue(targetExpression, context)
      if (annotationValue is PyReferenceExpression) {
        return annotationValue.resolvesToQualifiedNames(context, TYPE_ALIAS, TYPE_ALIAS_EXT)
      }
      val typeCommentAnnotation = targetExpression.typeCommentAnnotation
      if (typeCommentAnnotation != null) {
        val commentValue = PyUtil.createExpressionFromFragment(typeCommentAnnotation, targetExpression)
        if (commentValue is PyReferenceExpression) {
          return commentValue.resolvesToQualifiedNames(context, TYPE_ALIAS, TYPE_ALIAS_EXT)
        }
      }
      return false
    }

    /**
     * Detects whether the given element belongs to a self-evident type hint. Namely, these are:
     *
     *  * function and variable annotations
     *  * type comments
     *  * explicit type aliases marked with `TypeAlias`
     *
     * Note that `element` can belong to their AST directly or be a part of an injection inside one of such elements.
     */
    @JvmStatic
    fun isInsideTypeHint(element: PsiElement, context: TypeEvalContext): Boolean {
      val realContext = PyPsiUtils.getRealContext(element)

      if (PsiTreeUtil.getParentOfType(realContext, PyAnnotation::class.java, false, PyStatement::class.java) != null) {
        return true
      }

      val comment = PsiTreeUtil.getParentOfType(realContext, PsiComment::class.java, false, PyStatement::class.java)
      if (comment != null && getTypeCommentValue(comment.text) != null) {
        return true
      }

      val assignment = PsiTreeUtil.getParentOfType(
        realContext,
        PyAssignmentStatement::class.java,
        false,
        PyStatement::class.java
      )
      if (assignment != null &&
          PsiTreeUtil.isAncestor(assignment.assignedValue, realContext, false) &&
          isExplicitTypeAlias(assignment, context)
      ) {
        return true
      }

      val typeAlias = PsiTreeUtil.getParentOfType(
        realContext,
        PyTypeAliasStatement::class.java,
        false,
        PyStatement::class.java
      )
      return typeAlias != null && PsiTreeUtil.isAncestor(typeAlias.typeExpression, realContext, false)
    }

    private fun <T> staticWithCustomContext(context: TypeEvalContext, delegate: (Context) -> T): T {
      return staticWithCustomContext(context, false, delegate)
    }

    private fun <T> staticWithCustomContext(
      context: TypeEvalContext,
      typeRepresentationMode: Boolean,
      delegate: (Context) -> T,
    ): T {
      var customContext = context.processingContext.get(TYPE_HINT_EVAL_CONTEXT)
      val firstEntrance = customContext == null
      if (firstEntrance) {
        customContext = Context(context, typeRepresentationMode)
        context.processingContext.put(TYPE_HINT_EVAL_CONTEXT, customContext)
      }
      try {
        return delegate(customContext)
      }
      finally {
        if (firstEntrance) {
          context.processingContext.put(TYPE_HINT_EVAL_CONTEXT, null)
        }
      }
    }
  }
}

/**
 * Tells if a parameter of this type takes a `None` default without the implicit `| None`.
 * This is the case for a type that `None` matches, such as `Any`, `object` or `Hashable`.
 * It is also the case for a type variable that admits `None`, alone or in a union, because the `None` default solves it.
 * A type with an unknown member keeps the `| None`, because a match against an unknown type always passes.
 */
private fun PyType?.acceptsNoneDefault(noneType: PyType?, context: TypeEvalContext): Boolean {
  return noneType != null && asUnionSequence().none { it.isUnknown } && PyTypeChecker.match(this, noneType, context)
}
