// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
@file:JvmName("PyCallExpressionHelper")

package com.jetbrains.python.psi.impl

import com.intellij.codeInsight.completion.CompletionUtilCoreImpl
import com.intellij.openapi.util.Ref
import com.intellij.psi.PsiElement
import com.intellij.psi.ResolveResult
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.ThreeState
import com.intellij.util.containers.addIfNotNull
import com.jetbrains.python.ProtectionLevel
import com.jetbrains.python.PyNames
import com.jetbrains.python.PythonRuntimeService
import com.jetbrains.python.ast.PyAstBinaryExpression
import com.jetbrains.python.ast.PyAstFunction
import com.jetbrains.python.codeInsight.PyCodeInsightCounters
import com.jetbrains.python.codeInsight.PyCodeInsightCounters.Counter
import com.jetbrains.python.codeInsight.dataflow.scope.ScopeUtil
import com.jetbrains.python.codeInsight.typing.PyTypedDictTypeProvider.Helper.isTypingTypedDictInheritor
import com.jetbrains.python.codeInsight.typing.PyTypingTypeProvider
import com.jetbrains.python.codeInsight.typing.isProtocol
import com.jetbrains.python.inspections.PyInspectionMessages.ProblemMessage
import com.jetbrains.python.psi.AccessDirection
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.psi.PyAugAssignmentStatement
import com.jetbrains.python.psi.PyBinaryExpression
import com.jetbrains.python.psi.PyCallExpression
import com.jetbrains.python.psi.PyCallExpression.PyArgumentsMapping
import com.jetbrains.python.psi.PyCallSiteOwner
import com.jetbrains.python.psi.PyCallable
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyDocStringOwner
import com.jetbrains.python.psi.PyExpression
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyKeywordArgument
import com.jetbrains.python.psi.PyNamedParameter
import com.jetbrains.python.psi.PyParameter
import com.jetbrains.python.psi.PyParameterList
import com.jetbrains.python.psi.PyQualifiedElement
import com.jetbrains.python.psi.PyQualifiedExpression
import com.jetbrains.python.psi.PyReferenceExpression
import com.jetbrains.python.psi.PySequenceExpression
import com.jetbrains.python.psi.PyStarArgument
import com.jetbrains.python.psi.PyStarExpression
import com.jetbrains.python.psi.PySubscriptionExpression
import com.jetbrains.python.psi.PyTupleParameter
import com.jetbrains.python.psi.PyTypedElement
import com.jetbrains.python.psi.PyUtil
import com.jetbrains.python.psi.impl.references.PyOperatorReference
import com.jetbrains.python.psi.impl.references.PyOperatorReference.OperatorSide
import com.jetbrains.python.psi.resolve.PyResolveContext
import com.jetbrains.python.psi.resolve.PyResolveUtil
import com.jetbrains.python.psi.resolve.QualifiedRatedResolveResult
import com.jetbrains.python.psi.resolve.QualifiedResolveResult
import com.jetbrains.python.psi.types.PyAnyType
import com.jetbrains.python.psi.types.PyCallableArgument
import com.jetbrains.python.psi.types.PyCallableParameter
import com.jetbrains.python.psi.types.PyCallableParameterImpl
import com.jetbrains.python.psi.types.PyCallableParameterListType
import com.jetbrains.python.psi.types.PyCallableParameterListTypeImpl
import com.jetbrains.python.psi.types.PyCallableType
import com.jetbrains.python.psi.types.PyCallableTypeImpl
import com.jetbrains.python.psi.types.PyClassLikeType
import com.jetbrains.python.psi.types.PyClassType
import com.jetbrains.python.psi.types.PyClassTypeImpl
import com.jetbrains.python.psi.types.PyCompositeType
import com.jetbrains.python.psi.types.PyConcatenateType
import com.jetbrains.python.psi.types.PyFunctionType
import com.jetbrains.python.psi.types.PyImportedModuleType
import com.jetbrains.python.psi.types.PyIntersectionType
import com.jetbrains.python.psi.types.PyLiteralType
import com.jetbrains.python.psi.types.PyModuleType
import com.jetbrains.python.psi.types.PyNeverType
import com.jetbrains.python.psi.types.PyNeverType.Companion.convertNoReturnToNever
import com.jetbrains.python.psi.types.PyOverloadType
import com.jetbrains.python.psi.types.PyParamSpecType
import com.jetbrains.python.psi.types.PyPositionalVariadicType
import com.jetbrains.python.psi.types.PySelfType
import com.jetbrains.python.psi.types.PyStructuralType
import com.jetbrains.python.psi.types.PyTupleType
import com.jetbrains.python.psi.types.PyType
import com.jetbrains.python.psi.types.PyTypeChecker
import com.jetbrains.python.psi.types.PyTypeChecker.GenericSubstitutions
import com.jetbrains.python.psi.types.PyTypeMember
import com.jetbrains.python.psi.types.PyTypeChecker.hasGenerics
import com.jetbrains.python.psi.types.PyTypeParameterType
import com.jetbrains.python.psi.types.PyTypeUtil
import com.jetbrains.python.psi.types.PyTypeUtil.compositeComponents
import com.jetbrains.python.psi.types.PyTypeUtil.compositeMap
import com.jetbrains.python.psi.types.PyTypeUtil.toStream
import com.jetbrains.python.psi.types.PyUnionType
import com.jetbrains.python.psi.types.PyUnsafeUnionType
import com.jetbrains.python.psi.types.TypeEvalContext
import com.jetbrains.python.psi.types.isAny
import com.jetbrains.python.psi.types.isAnyOrUnknown
import com.jetbrains.python.psi.types.isNoneType
import com.jetbrains.python.psi.types.isUnknown
import com.jetbrains.python.pyi.PyiUtil
import com.jetbrains.python.toolbox.Maybe
import org.jetbrains.annotations.ApiStatus
import com.intellij.openapi.util.Pair as JBPair

/**
 * Functions common to different implementors of PyCallExpression, with different base classes.
 */
object PyCallExpressionHelper {
  private const val NOT_IMPLEMENTED_TYPE = "types.NotImplementedType"

  /**
   * Tries to interpret a call as a call to built-in `classmethod` or `staticmethod`.
   *
   * @param expression the possible call, generally a result of chasing a chain of assignments
   * @return a pair of wrapper name and wrapped function; for `staticmethod(foo)` it would be ("staticmethod", foo).
   */
  @JvmStatic
  fun interpretAsModifierWrappingCall(expression: PyCallExpression): JBPair<String, PyFunction>? {
    val redefiningCallee = expression.callee
    if (!expression.isCalleeText(PyNames.CLASSMETHOD, PyNames.STATICMETHOD)) return null
    val referenceExpr = redefiningCallee as? PyReferenceExpression? ?: return null
    val refName = referenceExpr.referencedName
    if (!(PyNames.CLASSMETHOD == refName || PyNames.STATICMETHOD == refName) || !PyBuiltinCache.isInBuiltins(referenceExpr)) return null
    // yes, really a case of "foo = classmethod(foo)"
    val argumentList = expression.argumentList ?: return null
    // really can't be any other way
    val possibleOriginalRef = argumentList.arguments.firstOrNull() as? PyReferenceExpression ?: return null
    val original = possibleOriginalRef.reference.resolve() as? PyFunction ?: return null
    // pinned down the original; replace our resolved callee with it and add flags.
    return JBPair.create(refName, original)
  }

  @JvmStatic
  fun resolveCalleeClass(expression: PyCallExpression): PyClass? {
    val callee = expression.callee

    val resolveResult: QualifiedResolveResult?
    val resolved: PsiElement? =
      if (callee is PyReferenceExpression) {
        // dereference
        resolveResult = callee.followAssignmentsChain(
          PyResolveContext.defaultContext(TypeEvalContext.codeInsightFallback(callee.project)))
        resolveResult.element
      }
      else {
        callee
      }
    // analyze
    if (resolved is PyClass) {
      return resolved
    }
    else if (resolved is PyFunction) {
      return resolved.containingClass
    }

    return null
  }

  /**
   * If the callee type is [PyClassType], returns a callable type that is either a class
   * constructor or a `__call__` method. Otherwise, returns the callee type as is.
   */
  @JvmStatic
  fun getCalleeType(callee: PyExpression, resolveContext: PyResolveContext): PyType? {
    return PyUtil.getNullableParameterizedCachedValue(callee, resolveContext) {
      PyUnionType.unionOrUnknown(
        buildList {
          add(getExplicitCalleeType(callee, it))
          addIfNotNull(getImplicitCalleeType(callee, it))
          addIfNotNull(getRemoteCalleeType(callee, it))
        }
      )
    }
  }

  @Deprecated(message = "Use `getCalleeType(PyExpression, PyResolveContext)`")
  @JvmStatic
  fun multiResolveCallee(callExpression: PyCallExpression, resolveContext: PyResolveContext): List<PyCallableType> {
    val calleeType = callExpression.callee?.let { getCalleeType(it, resolveContext) } ?: PyAnyType.unknown
    return calleeType.flattenToCallables()
  }

  private fun PyType?.flattenToCallables(): List<PyCallableType> {
    return when (this) {
      is PyCompositeType -> members.flatMap { it.flattenToCallables() }
      else -> PyTypeUtil.getCallableItems(this)
    }
  }

  @JvmStatic
  fun multiResolveOperator(
    operatorOwner: PyQualifiedElement,
    resolveContext: PyResolveContext,
  ): List<ResolvedOperator> {
    val context = resolveContext.typeEvalContext

    return PyOperatorReference(operatorOwner, resolveContext)
      .resolveOperator()
      .map {
        val selfType = it.selfType
        val resolveResults = it.resolveResults
        val boundType = if (selfType is PyClassType) {
          PyTypeUtil.getTypeOfBoundMember(selfType, resolveResults, context)
        }
        else {
          // Workaround for `CythonBuiltinType`. Since it doesn't implement `PyInstantiableType`,
          // methods cannot be bound to it. Just drop the first function parameter.
          // See `CythonTypeCheckerInspectionTest.testTypeCheckInCython`
          val type = PyTypeUtil.getTypeOfMember(resolveResults, context)
          PyTypeUtil.mapCallableType(type) { subType ->
            val parameters = subType.getParameters(context) ?: return@mapCallableType subType
            PyCallableTypeImpl(
              ParamHelper.dropSelf(parameters),
              subType.getReturnType(context),
              subType.callable,
              subType.modifier
            )
          }
        }
        ResolvedOperator(selfType, boundType, it.arguments, it.side)
      }
  }

  private fun getExplicitCalleeType(callee: PyExpression, resolveContext: PyResolveContext): PyType? {
    val context = resolveContext.typeEvalContext
    return context.getType(callee).compositeMap { type ->
      val provided = PyTypeProvider.EP_NAME.computeSafeIfAny { it.prepareCalleeTypeForCall(type, callee, context) }
      if (provided != null) {
        provided.get() ?: PyAnyType.unknown
      }
      // When invoking cls(), turn type[Self] into Self.
      // Otherwise, we will delegate to __init__() of its scope class and return a concrete type class
      // as a call result, losing Self.
      // See e.g. PyTypeAliasAndFormsTest.SelfTypeCheckerInspections.`Self in class methods`
      else if (type is PySelfType) {
        if (type.isDefinition && constructsAnotherType(type.scopeClassType, resolveContext)) {
          createCallableFromClass(type.scopeClassType, resolveContext)
        }
        else {
          type
        }
      }
      else if (type is PyClassType) {
        createCallableFromClass(type, resolveContext)
      }
      else {
        type
      }
    }
  }

  private fun getImplicitCalleeType(callee: PyExpression, resolveContext: PyResolveContext): PyType? {
    if (!resolveContext.allowImplicits()) return null

    val context = resolveContext.typeEvalContext
    if (callee is PyQualifiedExpression) {
      val referencedName = callee.referencedName
      if (referencedName == null) return null

      val qualifier = callee.qualifier
      if (qualifier == null || !canQualifyAnImplicitName(qualifier)) return null

      val qualifierType = context.getType(qualifier)
      if (PyTypeChecker.isUnknown(qualifierType, context) ||
          qualifierType is PyStructuralType && qualifierType.isInferredFromUsages
      ) {
        val resolveResults = ResolveResultList()
        PyResolveUtil.addImplicitResolveResults(referencedName, resolveResults, callee)

        val callables =
          PyUtil.filterTopPriorityElements(forEveryScopeTakeOverloadsOtherwiseImplementations(resolveResults, context) { it.element })
            .asSequence()
            .filterIsInstance<PyTypedElement>()
            .map { context.getType(it) }
            .flatMap { it.toStream() }
            .filterIsInstance<PyCallableType>()
            .toList()
        return if (callables.isEmpty()) null else PyUnionType.unionOrUnknown(callables)
      }
    }

    return null
  }

  private fun getRemoteCalleeType(callee: PyExpression, resolveContext: PyResolveContext): PyType? {
    if (!resolveContext.allowRemote()) return null
    val file = callee.containingFile
    if (file == null || !PythonRuntimeService.getInstance().isInPydevConsole(file)) return null

    val context = resolveContext.typeEvalContext
    if (callee !is PyReferenceExpression) {
      val callables = context.getType(callee).compositeComponents.filterIsInstance<PyCallableType>()
      return if (callables.isEmpty()) null else PyUnionType.unionOrUnknown(callables)
    }

    val expression = PyCallExpressionNavigator.getPyCallExpressionByCallee(callee) ?: return null

    val resolvedCallee = callee.multiFollowAssignmentsChain(resolveContext)
    val results = PyUtil.filterTopPriorityResults(
      forEveryScopeTakeOverloadsOtherwiseImplementations(resolvedCallee, context) { it.element }
    )

    val callableTypes = mutableListOf<PyType?>()
    for (result in results) {
      val clarified = clarifyResolveResult(result, context) ?: continue
      val clarifiedResolved = clarified.clarifiedResolved as? PyTypedElement ?: continue

      result.element
        ?.let { PyReferenceExpressionImpl.getReferenceTypeFromProviders(it, context, expression) }
        ?.get()
        .toStream().filterIsInstance<PyCallableType>()
        .ifEmpty {
          context.getType(clarifiedResolved).toStream().filterIsInstance<PyCallableType>()
        }
        .forEach {
          callableTypes.add(adjustCallableType(it, expression, clarified, context))
        }
    }
    val callables = PyUnionType.unionOrUnknown(callableTypes).compositeComponents.filterIsInstance<PyCallableType>()
    return if (callables.isEmpty()) null else PyUnionType.unionOrUnknown(callables)
  }

  private fun clarifyResolveResult(result: QualifiedRatedResolveResult, context: TypeEvalContext): ClarifiedResolveResult? {
    val resolved = result.element

    if (resolved is PyCallExpression) { // foo = classmethod(foo)

      val wrapperInfo = interpretAsModifierWrappingCall(resolved)
      if (wrapperInfo != null) {
        val wrapperName = wrapperInfo.first
        val wrappedModifier = if (PyNames.CLASSMETHOD == wrapperName)
          PyAstFunction.Modifier.CLASSMETHOD
        else
          if (PyNames.STATICMETHOD == wrapperName)
            PyAstFunction.Modifier.STATICMETHOD
          else
            null

        return ClarifiedResolveResult(result, wrapperInfo.second, wrappedModifier)
      }
    }
    else if (resolved is PyFunction) {
      val property = resolved.property
      if (property != null && property.getter.valueOrNull() == resolved && isQualifiedByInstance(resolved, result.qualifiers, context)) {
        val type = context.getReturnType(resolved)

        return if (type is PyFunctionType) ClarifiedResolveResult(result, type.callable, null) else null
      }
    }

    return if (resolved != null) ClarifiedResolveResult(result, resolved, null) else null
  }

  private fun adjustCallableType(
    callableType: PyCallableType,
    callExpression: PyCallExpression,
    resolveResult: ClarifiedResolveResult,
    context: TypeEvalContext,
  ): PyCallableType {
    val clarifiedResolved = resolveResult.clarifiedResolved
    if (clarifiedResolved is PyCallable) {
      val originalModifier = if (clarifiedResolved is PyFunction) clarifiedResolved.modifier else null
      val resolvedModifier = originalModifier ?: resolveResult.wrappedModifier

      val qualifiers = resolveResult.originalResolveResult.qualifiers

      val isByInstance = isQualifiedByInstance(clarifiedResolved, qualifiers, context)

      val lastQualifier = qualifiers.lastOrNull()
      val isByClass = lastQualifier != null && isQualifiedByClass(clarifiedResolved, lastQualifier, context)

      val resolvedImplicitOffset =
        getImplicitArgumentCount(clarifiedResolved, resolvedModifier, false, isByInstance, isByClass)

      if (callableType.modifier == resolvedModifier && resolvedImplicitOffset == 0) {
        return callableType
      }

      val parametersType = callableType.getParametersType(context)
      val newParametersType = if (resolvedImplicitOffset > 0 && parametersType is PyCallableParameterListType)
        PyCallableParameterListTypeImpl(parametersType.parameters.drop(resolvedImplicitOffset))
      else
        parametersType

      return PyCallableTypeImpl(
        callableType.getTypeParameters(context),
        newParametersType,
        callableType.getCallType(context, callExpression, callExpression.arguments.map { PyCallableArgument(it) }),
        clarifiedResolved,
        resolvedModifier
      )
    }

    return callableType
  }

  /**
   * Calls the [.getImplicitArgumentCount] (full version)
   * with null flags and with isByInstance inferred directly from call site (won't work with reassigned bound methods).
   *
   * @param expression@getImplicitArgumentCount the call site, where arguments are given.
   * @param function      resolved method which is being called; plain functions are OK but make little sense.
   * @return a non-negative number of parameters that are implicit to this call.
   */
  @JvmStatic
  fun getImplicitArgumentCount(expression: PyExpression, function: PyFunction, resolveContext: PyResolveContext): Int {
    val type = resolveContext.typeEvalContext.getType(expression)
    val isConstructorCall = type is PyClassType && type.isDefinition
    if (isConstructorCall) {
      return getImplicitArgumentCount(function, function.modifier, true, false, false)
    }
    if (expression !is PyReferenceExpression) {
      return 0
    }
    val followed = expression.followAssignmentsChain(resolveContext)
    val qualifiers = followed.qualifiers
    val firstQualifier = qualifiers.firstOrNull()
    val isByInstance = isQualifiedByInstance(function, qualifiers, resolveContext.typeEvalContext)
    val isByClass = firstQualifier != null && isQualifiedByClass(function, firstQualifier, resolveContext.typeEvalContext)
    return getImplicitArgumentCount(function, function.modifier, false, isByInstance, isByClass)
  }

  /**
   * Finds how many arguments are implicit in a given call.
   *
   * @param callable@getImplicitArgumentCount     resolved method which is being called; non-methods immediately return 0.
   * @param isByInstance true if the call is known to be by instance (not by class).
   * @return a non-negative number of parameters that are implicit to this call. E.g. for a typical method call 1 is returned
   * because one parameter ('self') is implicit.
   */
  private fun getImplicitArgumentCount(
    callable: PyCallable,
    modifier: PyAstFunction.Modifier?,
    isConstructorCall: Boolean,
    isByInstance: Boolean,
    isByClass: Boolean,
  ): Int {
    var implicitOffset = 0
    var firstIsArgsOrKwargs = false
    val parameters = callable.parameterList.parameters
    if (parameters.size > 0) {
      val first = parameters[0]
      val named = first.asNamed
      if (named != null && (named.isPositionalContainer || named.isKeywordContainer)) {
        firstIsArgsOrKwargs = true
      }
    }
    if (!firstIsArgsOrKwargs && (isByInstance || isConstructorCall)) {
      implicitOffset += 1
    }
    val method = callable.asMethod() ?: return implicitOffset

    if (PyUtil.isNewMethod(method)) {
      return if (isConstructorCall) 1 else 0
    }
    if (!isByInstance && !isByClass && PyUtil.isInitMethod(method)) {
      return 1
    }

    // decorators?
    if (modifier == PyAstFunction.Modifier.STATICMETHOD) {
      if (isByInstance && implicitOffset > 0) implicitOffset -= 1 // might have marked it as implicit 'self'
    }
    else if (modifier == PyAstFunction.Modifier.CLASSMETHOD) {
      if (!isByInstance) implicitOffset += 1 // Both Foo.method() and foo.method() have implicit the first arg
    }
    return implicitOffset
  }

  private fun isQualifiedByInstance(callable: PyCallable?, qualifiers: List<PyExpression?>, context: TypeEvalContext): Boolean {
    val owner = PsiTreeUtil.getStubOrPsiParentOfType(callable, PyDocStringOwner::class.java)
    if (owner !is PyClass) {
      return false
    }
    // true = call by instance
    if (qualifiers.isEmpty()) {
      return true // unqualified + method = implicit constructor call
    }
    for (qualifier in qualifiers) {
      if (qualifier == null) continue
      val byInstance = isQualifiedByInstance(callable, qualifier, context)
      if (byInstance != ThreeState.UNSURE) {
        return byInstance.toBoolean()
      }
    }
    return true
  }

  private fun isQualifiedByInstance(callable: PyCallable?, qualifier: PyExpression, context: TypeEvalContext): ThreeState {
    if (isQualifiedByClass(callable, qualifier, context)) {
      return ThreeState.NO
    }
    val qualifierType = context.getType(qualifier)
    // TODO: handle UnionType
    if (qualifierType is PyModuleType) {
      return ThreeState.UNSURE
    }
    return ThreeState.YES // NOTE. best guess: unknown qualifier is more probably an instance.
  }

  private fun isQualifiedByClass(callable: PyCallable?, qualifier: PyExpression, context: TypeEvalContext): Boolean {
    val qualifierType = context.getType(qualifier)

    if (qualifierType is PyClassType) {
      return qualifierType.isDefinition() && belongsToSpecifiedClassHierarchy(callable, qualifierType.pyClass, context)
    }
    else if (qualifierType is PyClassLikeType) {
      return qualifierType.isDefinition() // Any definition means callable is classmethod
    }
    else if (qualifierType is PyUnionType) {
      val members = qualifierType.members

      if (members.all { it == null || it.isNoneType || it is PyClassType }) {
        return members
          .filterIsInstance<PyClassType>()
          .filter { belongsToSpecifiedClassHierarchy(callable, it.pyClass, context) }
          .all { it.isDefinition() }
      }
    }

    return false
  }

  private fun belongsToSpecifiedClassHierarchy(element: PsiElement?, cls: PyClass, context: TypeEvalContext): Boolean {
    val parent = PsiTreeUtil.getStubOrPsiParentOfType(element, PyClass::class.java)
    return parent != null && (cls.isSubclass(parent, context) || parent.isSubclass(cls, context))
  }

  /**
   * This method should not be called directly,
   * please obtain its result via [TypeEvalContext.getType] with `call` as an argument.
   */
  @JvmStatic
  fun getCallType(expression: PyCallExpression, context: TypeEvalContext, @Suppress("unused") key: TypeEvalContext.Key): PyType? {
    val callee = expression.callee
    if (callee is PyReferenceExpression) {
      // hardwired special cases
      if (PyNames.SUPER == callee.text) {
        val superCallType = getSuperCallType(expression, context)
        if (superCallType.isDefined) {
          return superCallType.value()
        }
      }
      if ("type" == callee.text) {
        val args = expression.arguments
        if (args.size == 1) {
          val arg = args[0]
          val argType = context.getType(arg)
          if (argType is PyClassType) {
            if (!argType.isDefinition()) {
              return if (argType is PySelfType) argType.toClass() else context.getType(argType.pyClass)
            }
          }
          else {
            return PyAnyType.unknown
          }
        }
      }
    }
    val resolveContext = PyResolveContext.defaultContext(context)
    val calleeType = callee?.let { getCalleeType(it, resolveContext) } ?: PyAnyType.unknown
    return call(calleeType, expression, expression.arguments.map { PyCallableArgument(it) }, context).getType()
  }

  /**
   * This method should not be called directly,
   * please obtain its result via [TypeEvalContext.getType] with `subscription` as an argument.
   */
  @JvmStatic
  fun getCallType(expression: PySubscriptionExpression, context: TypeEvalContext, @Suppress("unused") key: TypeEvalContext.Key): PyType? {
    return getCallType(resolveOperatorCalls(expression, context))
  }

  private fun getCallType(calls: List<OperatorCall>): PyType? {
    return calls.map { it.getType() }.let(PyUnionType::unionOrUnknown)
  }

  /**
   * CPython's runtime rule "prefer rhs.__r<op>__ if rhs is a strict subclass of lhs" is not reproduced,
   * as it relies on runtime classes rather than annotations, making annotation-based approximation unsound.
   *
   * @see <a href="https://github.com/astral-sh/ty/issues/1154">#1154</a>
   * @see <a href="https://github.com/astral-sh/ty/issues/630">#630</a>
   */
  @JvmStatic
  fun getCallType(expression: PyBinaryExpression, context: TypeEvalContext, @Suppress("unused") key: TypeEvalContext.Key): PyType? {
    return withoutNotImplemented(getOperatorCallType(expression, context))
  }

  private fun getOperatorCallType(expression: PyBinaryExpression, context: TypeEvalContext): PyType? {
    val leftExpr = PyAstBinaryExpression.getChainedComparisonAwareLeftExpression(expression) as? PyExpression ?: return PyAnyType.unknown
    val rightExpr = expression.rightExpression ?: return PyAnyType.unknown

    val operators = resolveOperatorCalls(expression, context)
    val matchingOperators = operators.filter { it.matched }

    val leftType = context.getType(leftExpr)
    val rightType = context.getType(rightExpr)

    val isTypeUnionSyntax = expression.isOperator("|") &&
                            (leftType is PyClassType && leftType.isDefinition ||
                             rightType is PyClassType && rightType.isDefinition)

    if (PyTypingTypeProvider.isInsideTypeHint(expression, context) || isTypeUnionSyntax) {
      return getCallType(matchingOperators.ifEmpty { operators })
    }

    val normalOperators = matchingOperators.filter { it.side != OperatorSide.RIGHT }

    return if (normalOperators.isNotEmpty() && areAllTypesCoveredByCandidates(leftExpr, normalOperators, context)) {
      getCallType(normalOperators)
    }
    else {
      getCallType(matchingOperators.ifEmpty { operators })
    }
  }

  @JvmStatic
  fun getCallType(statement: PyAugAssignmentStatement, context: TypeEvalContext, @Suppress("unused") key: TypeEvalContext.Key): PyType? {
    return withoutNotImplemented(getOperatorCallType(statement, context))
  }

  private fun getOperatorCallType(statement: PyAugAssignmentStatement, context: TypeEvalContext): PyType? {
    val operators = resolveOperatorCalls(statement, context)

    val matchingOperators = operators.filter { it.matched }

    val inplaceOperators = matchingOperators.filter { it.side == OperatorSide.INPLACE }
    if (inplaceOperators.isNotEmpty() && areAllTypesCoveredByCandidates(statement.target, inplaceOperators, context)) {
      return getCallType(inplaceOperators)
    }

    val normalOperators = matchingOperators.filter { it.side == OperatorSide.LEFT }
    if (normalOperators.isNotEmpty() && areAllTypesCoveredByCandidates(statement.target, normalOperators, context)) {
      return getCallType(normalOperators)
    }

    val leftOperators = (inplaceOperators + normalOperators).distinct()
    if (leftOperators.isNotEmpty() && areAllTypesCoveredByCandidates(statement.target, leftOperators, context)) {
      return getCallType(leftOperators)
    }

    return getCallType(matchingOperators.ifEmpty { operators })
  }

  /**
   * Removes `NotImplementedType` from the union that the methods of an operator return.
   * `NotImplemented` is not the value of the operator expression: Python then calls the next method of the operator, or uses the fallback of the operator.
   * The result does not model that next method. A union of only `NotImplementedType` stays.
   */
  private fun withoutNotImplemented(type: PyType?): PyType? {
    if (type !is PyUnionType) return type
    val members = type.members.filterNot { it is PyClassType && !it.isDefinition && it.classQName == NOT_IMPLEMENTED_TYPE }
    return if (members.isEmpty() || members.size == type.members.size) type else PyUnionType.unionOrNever(members)
  }

  private fun areAllTypesCoveredByCandidates(
    operandExpression: PyExpression,
    candidates: List<OperatorCall>,
    context: TypeEvalContext,
  ): Boolean {
    return context.getType(operandExpression).toStream().allMatch { member ->
      member is PyClassType && candidates.any { it.selfType == member }
    }
  }

  private fun <T> resolveOperatorCalls(operator: T, context: TypeEvalContext): List<OperatorCall>
    where T : PyQualifiedElement, T : PyCallSiteOwner {
    return multiResolveOperator(operator, PyResolveContext.defaultContext(context)).map { op ->
      val arguments = op.arguments.map { PyCallableArgument(it) }
      val call = call(op.method, operator, arguments, context)
      OperatorCall(op.selfType, op.side, call.matched, call.getType)
    }
  }

  private class OperatorCall(
    val selfType: PyType,
    val side: OperatorSide,
    val matched: Boolean,
    val getType: () -> PyType?,
  )

  @ApiStatus.Internal
  @JvmStatic
  fun getSpecialMethodCallType(
    objectType: PyType?,
    methodName: String,
    arguments: List<PyCallableArgument>,
    context: TypeEvalContext,
  ): Ref<PyType?>? {
    if (objectType !is PyClassLikeType) return null
    val classType = if (objectType.isDefinition) {
      objectType.getMetaClassType(context, true) ?: return null
    } else {
      // An implicitly invoked special method is looked up on the type of the object. `resolveMember`
      // searches both the object and its type (the metaclass when `PyClassLikeType.isDefinition` is true).
      // To exclude metaclass attributes from the resolve result, we pass the instance and accept that
      // instance attributes may shadow the class ones.
      objectType
    }
    val resolveContext = PyResolveContext.defaultContext(context)
    val resolveResults = classType.resolveMember(methodName, null, AccessDirection.READ, resolveContext)
    if (resolveResults.isNullOrEmpty()) return null
    val memberType = PyTypeUtil.getTypeOfBoundMember(classType, resolveResults, context, selfType = objectType)
    return Ref.create(getCallType(memberType, arguments, context))
  }

  @ApiStatus.Internal
  @JvmStatic
  fun getCallType(type: PyType?, arguments: List<PyCallableArgument>, context: TypeEvalContext): PyType? {
    return call(type, null, arguments, context).getType()
  }

  /**
   * Tells if a module-level `__getattr__` of [module] has an effect.
   * In a stub, it has an effect at each language level, and it marks the stub as partial.
   * In other files, it has an effect from Python 3.7.
   */
  @ApiStatus.Internal
  @JvmStatic
  fun isModuleGetAttrSupported(module: PyFile): Boolean {
    return PyiUtil.isInsideStub(module) || module.languageLevel.isAtLeast(LanguageLevel.PYTHON37)
  }

  /** Returns the files of the module that [type] stands for: the file of [PyModuleType], or each import candidate of [PyImportedModuleType]. */
  @ApiStatus.Internal
  @JvmStatic
  fun getModuleFiles(type: PyType?): List<PyFile> {
    return when (type) {
      is PyModuleType -> listOf(type.module)
      is PyImportedModuleType -> type.importedModule.multiResolve().mapNotNull { PyUtil.turnDirIntoInit(it.element) as? PyFile }
      else -> emptyList()
    }
  }

  /** Returns the type that the module-level `__getattr__` of the first of [getModuleFiles] for [moduleType] gives to the attribute [name]. */
  @ApiStatus.Internal
  @JvmStatic
  fun getModuleGetAttrType(moduleType: PyType?, name: String, context: TypeEvalContext): Ref<PyType?>? {
    return getModuleFiles(moduleType).firstNotNullOfOrNull { getModuleGetAttrType(it, name, context) }
  }

  /**
   * Returns the type that the module-level `__getattr__` of [module] gives to the attribute [name].
   * Returns `null` when [module] defines no `__getattr__`, or when [isModuleGetAttrSupported] is false.
   * Also returns `null` for an attribute of `types.ModuleType`, because Python does not call `__getattr__` for it.
   */
  @ApiStatus.Internal
  @JvmStatic
  fun getModuleGetAttrType(module: PyFile, name: String, context: TypeEvalContext): Ref<PyType?>? {
    if (!isModuleGetAttrSupported(module)) return null
    val resolveResults = module.multiResolveName(PyNames.GETATTR)
    if (resolveResults.isEmpty()) return null
    val moduleClassType = PyModuleType(module).moduleClassType
    if (moduleClassType != null &&
        !moduleClassType.resolveMember(name, null, AccessDirection.READ, PyResolveContext.defaultContext(context)).isNullOrEmpty()) {
      return null
    }
    val getAttrType = PyTypeUtil.getTypeOfMember(resolveResults, context, module)
    val nameArgument = PyLiteralType.stringLiteral(module, name) ?: PyAnyType.unknown
    return Ref(getCallType(getAttrType, listOf(PyCallableArgument(nameArgument)), context))
  }

  private fun call(
    type: PyType?,
    callSite: PyCallSiteOwner?,
    arguments: List<PyCallableArgument>,
    context: TypeEvalContext,
  ): CallResult {
    return when (type) {
      is PyIntersectionType -> {
        val members = type.members.map { call(it, callSite, arguments, context) }
        val matchingMembers = members.filter { it.matched }
        CallResult(matchingMembers.isNotEmpty()) {
          PyIntersectionType.intersectionOrTop(matchingMembers.ifEmpty { members }.map { it.getType() })
        }
      }
      is PyUnsafeUnionType -> {
        val members = type.members.map { call(it, callSite, arguments, context) }
        CallResult(members.any { it.matched }) {
          PyUnsafeUnionType.unsafeUnion(members.map { it.getType() })
        }
      }
      is PyUnionType -> {
        val members = type.members.map { call(it, callSite, arguments, context) }
        CallResult(members.all { it.matched }) {
          PyUnionType.unionOrUnknown(members.map { it.getType() })
        }
      }
      is PyOverloadType, is PyCallableType -> {
        val overloads = PyTypeUtil.getCallableItems(type)
        // An overloaded function whose overloads have no callable type yet, e.g. while a type engine starts
        if (overloads.isEmpty()) return CallResult(false) { PyAnyType.unknown }
        val matchingOverloads = selectMatchingOverloads(overloads, arguments, context)
        CallResult(matchingOverloads.isNotEmpty()) {
          matchingOverloads.ifEmpty { overloads }
            .map { it.getCallType(context, callSite, arguments).convertNoReturnToNever() }
            .let(PyUnsafeUnionType::unsafeUnion)
        }
      }
      else -> CallResult(false) { PyAnyType.unknown }
    }
  }

  private class CallResult(val matched: Boolean, val getType: () -> PyType?)

  @ApiStatus.Internal
  @JvmStatic
  fun selectMatchingOverloads(
    overloads: List<PyCallableType>,
    arguments: List<PyCallableArgument>,
    context: TypeEvalContext,
  ): List<PyCallableType> {
    val matchingOverloads = overloads.filter { matchesByArgumentTypes(it, arguments, context) }
    if (matchingOverloads.size <= 1) return matchingOverloads
    val someArgumentsHaveUnknownType = arguments.any { it.getType(context).isAnyOrUnknown }
    return if (someArgumentsHaveUnknownType) matchingOverloads else listOf(matchingOverloads.first())
  }

  private fun getSuperCallType(expression: PyCallExpression, context: TypeEvalContext): Maybe<PyType?> {
    val callee = expression.callee
    if (callee !is PyReferenceExpression) return Maybe()
    val mustBeSuper = callee.reference.resolve()
    if (mustBeSuper !== PyBuiltinCache.getInstance(expression).getClass(PyNames.SUPER)) return Maybe()
    val args = expression.argumentList?.arguments ?: return Maybe()
    val containingClass = PsiTreeUtil.getParentOfType(expression, PyClass::class.java)
    if (containingClass != null && args.size > 1) {
      val firstArg = args[0]
      if (firstArg !is PyReferenceExpression) return Maybe()
      val qualifier = firstArg.qualifier
      if (qualifier != null && PyNames.__CLASS__ == firstArg.referencedName) {
        val element = qualifier.reference?.resolve()
        if (element is PyParameter) {
          val parameterList = PsiTreeUtil.getParentOfType(element, PyParameterList::class.java)
          if (parameterList != null && element === parameterList.parameters[0]) {
            return Maybe(getSuperCallTypeForArguments(context, containingClass, args[1]))
          }
        }
      }
      val possibleClass = firstArg.reference.resolve()
      if (possibleClass is PyClass && possibleClass.isNewStyleClass(context)) {
        return Maybe(getSuperCallTypeForArguments(context, possibleClass, args[1]))
      }
      if (possibleClass is PyNamedParameter) {
        val paramType = context.getType(possibleClass)
        if (paramType is PyClassType) {
          return Maybe(getSuperCallTypeForArguments(context, paramType.pyClass, args[1]))
        }
      }
    }
    else if ((expression.containingFile as? PyFile)?.languageLevel?.isPy3K == true && containingClass != null) {
      return Maybe(getSuperClassUnionType(containingClass, context))
    }
    return Maybe()
  }

  private fun getSuperCallTypeForArguments(context: TypeEvalContext, firstClass: PyClass, secondArg: PyExpression?): PyType? {
    // check 2nd argument, too; it should be an instance
    if (secondArg != null) {
      val secondType = context.getType(secondArg)
      if (secondType is PyClassType) {
        // imitate isinstance(secondArg, possibleClass)
        val secondClass = secondType.pyClass
        if (CompletionUtilCoreImpl.getOriginalOrSelf(firstClass) === secondClass) {
          return getSuperClassUnionType(firstClass, context)
        }
        if (secondClass.isSubclass(firstClass, context)) {
          val nextAfterFirstInMro =
            secondClass.getAncestorClasses(context)
              .dropWhile { it !== firstClass }
              .drop(1)
              .firstOrNull()

          if (nextAfterFirstInMro != null) {
            return createSuperType(PyClassTypeImpl(secondClass, false), nextAfterFirstInMro, context)
          }
        }
      }
    }
    // The arguments do not describe a class in the MRO, so `super` gives no class here.
    return PyAnyType.unknown
  }

  private fun getSuperClassUnionType(klass: PyClass, context: TypeEvalContext?): PyType? {
    // TODO: this is closer to being correct than simply taking first superclass type but still not entirely correct;
    // super can also delegate to sibling types
    // TODO handle __mro__ here
    val supers = klass.getSuperClasses(context)
    if (supers.size > 0) {
      val classType = PyClassTypeImpl(klass, false)
      if (supers.size == 1) {
        return createSuperType(classType, supers[0], context)
      }
      val superTypes = mutableListOf<PyType?>()
      for (aSuper in supers) {
        superTypes.add(createSuperType(classType, aSuper, context))
      }
      return PyUnsafeUnionType.unsafeUnion(superTypes)
    }
    return PyAnyType.unknown
  }

  /**
   * Returns the instance type of [superClass] that `super()` gives for an instance of [classType].
   *
   * A generic [superClass] with a default for a type parameter gets the type arguments that the bases of the class give.
   * A type parameter without a type argument gets its default, as for a bare base class in PEP 696.
   * For example, `super()` in `class Sub(Box)` gives `Box[str]` for `class Box[T = str]`.
   * Any other super class stays without type arguments.
   */
  private fun createSuperType(classType: PyClassType, superClass: PyClass, context: TypeEvalContext?): PyClassType {
    val superType = PyClassTypeImpl(superClass, false)
    if (context == null) return superType
    val genericDefinition = PyTypeChecker.findGenericDefinitionType(superClass, context) ?: return superType
    if (genericDefinition.typeArguments.none { it is PyTypeParameterType && it.defaultType != null }) return superType
    return PyTypeChecker.convertToType(classType, genericDefinition, context) as? PyClassType ?: superType
  }

  @JvmStatic
  fun mapArguments(expression: PyCallSiteOwner, callableType: PyCallableType, context: TypeEvalContext): PyArgumentsMapping {
    return mapArguments(expression, expression.getArguments(callableType.callable), callableType, context)
  }

  @JvmStatic
  fun mapArguments(
    expression: PyCallSiteOwner,
    arguments: List<PyExpression>,
    callableType: PyCallableType,
    context: TypeEvalContext,
  ): PyArgumentsMapping {
    val wrappedArguments = arguments.map { PyCallableArgument(it) }
    val parameters = callableType.getParameters(context)
        ?.let { unpackParameters(it, wrappedArguments, context) }

    if (parameters == null) return PyArgumentsMapping.empty(expression, arguments)

    return mapWrappedArguments(expression, arguments, wrappedArguments, callableType, parameters, context)
  }

  /**
   * Maps [arguments] to [parameters] as given, without the unpacking of container parameters.
   * The mapping refers to the same [PyCallableParameter] instances as [parameters].
   */
  @ApiStatus.Internal
  @JvmStatic
  fun mapArguments(
    expression: PyCallSiteOwner,
    arguments: List<PyExpression>,
    callableType: PyCallableType,
    parameters: List<PyCallableParameter>,
    context: TypeEvalContext,
  ): PyArgumentsMapping {
    return mapWrappedArguments(expression, arguments, arguments.map { PyCallableArgument(it) }, callableType, parameters, context)
  }

  private fun mapWrappedArguments(
    expression: PyCallSiteOwner,
    arguments: List<PyExpression>,
    wrappedArguments: List<PyCallableArgument>,
    callableType: PyCallableType,
    parameters: List<PyCallableParameter>,
    context: TypeEvalContext,
  ): PyArgumentsMapping {
    val mappingResults = analyzeArguments(wrappedArguments, parameters, context)

    return PyArgumentsMapping(expression,
                              arguments,
                              callableType,
                              mappingResults.mappedParameters.mapKeys { (argument, _) -> argument.expression!! },
                              mappingResults.unmappedParameters,
                              mappingResults.unmappedContainerParameters,
                              mappingResults.unmappedArguments.mapNotNull { it.expression },
                              mappingResults.parametersMappedToVariadicPositionalArguments,
                              mappingResults.parametersMappedToVariadicKeywordArguments,
                              mappingResults.mappedTupleParameters.mapKeys { (argument, _) -> argument.expression!! })
  }

  @JvmStatic
  fun mapArguments(expression: PyCallSiteOwner, resolveContext: PyResolveContext): List<PyArgumentsMapping> {
    val callableTypes = when (expression) {
      is PyCallExpression -> expression.multiResolveCallee(resolveContext)
      is PyClass -> expression.resolveInitSubclassCallee(resolveContext)
      is PyQualifiedExpression -> return multiResolveOperator(expression, resolveContext).flatMap { operator ->
        PyTypeUtil.getCallableItems(operator.method).map {
          mapArguments(expression, operator.arguments, it, resolveContext.typeEvalContext)
        }
      }
      else -> emptyList()
    }
    return callableTypes.map { mapArguments(expression, it, resolveContext.typeEvalContext) }
  }

  /**
   * Like [mapArguments], but parameters that get no argument and fall back to their default value
   * are also mapped: the default value expression is used as the key in [PyArgumentsMapping.getMappedParameters].
   *
   * Note that these keys are declaration-site expressions, not call-site arguments; they are not contained
   * in [PyArgumentsMapping.getArguments]. Only a parameter whose type has generics gets its default mapped.
   * When the callable's file may not be switched to AST, only a default
   * without names is mapped, as an expression parsed from the stub text of the default value.
   * Parameters whose default value has no PSI (e.g., synthetic callables) remain unmapped as in [mapArguments].
   */
  @JvmStatic
  fun mapArgumentsWithDefaults(
    call: PyCallExpression,
    callableType: PyCallableType,
    context: TypeEvalContext,
  ): PyArgumentsMapping {
    val callArguments = call.arguments.asList()
    val arguments = callArguments.map { PyCallableArgument(it) }
    val rawParameters = callableType.getParameters(context) ?: return PyArgumentsMapping.empty(call, callArguments)
    // Unpack the parameters once, so the identity comparisons below see the parameters of the mapping
    val parameters = unpackParameters(rawParameters, arguments, context)
    val mapping = analyzeArguments(arguments, parameters, context)

    val covered = buildSet {
      addAll(mapping.mappedParameters.values)
      addAll(mapping.mappedTupleParameters.values)
      addAll(mapping.parametersMappedToVariadicPositionalArguments)
      addAll(mapping.parametersMappedToVariadicKeywordArguments)
    }
    val defaultValueArguments = parameters
      .filter { it !in covered && it.hasDefaultValue() && !it.isPositionalContainer && !it.isKeywordContainer }
      .mapNotNull { parameter -> parameter.getDefaultValueStubSafe(context)?.let { it to parameter } }

    val mappedParameters = LinkedHashMap<PyExpression, PyCallableParameter>()
    mapping.mappedParameters.forEach { (argument, parameter) -> mappedParameters[argument.expression!!] = parameter }
    for ((defaultValue, parameter) in defaultValueArguments) {
      mappedParameters[defaultValue] = parameter
    }

    return PyArgumentsMapping(call,
                              callArguments,
                              callableType,
                              mappedParameters,
                              mapping.unmappedParameters,
                              mapping.unmappedContainerParameters,
                              mapping.unmappedArguments.mapNotNull { it.expression },
                              mapping.parametersMappedToVariadicPositionalArguments,
                              mapping.parametersMappedToVariadicKeywordArguments,
                              mapping.mappedTupleParameters.mapKeys { (argument, _) -> argument.expression!! })
  }

  /**
   * Tells if an `...` default of [parameter] only marks that the parameter has a default value.
   * This is the case in a stub file, in an overload signature, and in a protocol method.
   * Such a default does not solve a type variable, so [mapArgumentsWithDefaults] does not map it.
   */
  @JvmStatic
  fun isPlaceholderEllipsisDefault(parameter: PyParameter, context: TypeEvalContext): Boolean {
    if (PyiUtil.isInsideStub(parameter)) return true
    val function = PsiTreeUtil.getStubOrPsiParentOfType(parameter, PyFunction::class.java) ?: return false
    if (PyiUtil.isOverload(function, context)) return true
    return function.containingClass?.isProtocol(context) == true
  }

  private fun PyCallableParameter.getDefaultValueStubSafe(context: TypeEvalContext): PyExpression? {
    // A default value only solves a type variable, so a parameter type without generics needs no mapped default
    if (!getArgumentType(context).hasGenerics(context)) return null
    val psi = parameter ?: return defaultValue // non-PSI parameter: expression is held directly, no file access
    // both hasDefaultValue() and defaultValueText are answered from the stub
    if (!psi.hasDefaultValue()) return null
    val defaultValueText = psi.defaultValueText ?: return null
    if (defaultValueText == PyNames.ELLIPSIS && isPlaceholderEllipsisDefault(psi, context)) return null
    if (context.maySwitchToAST(psi)) return psi.defaultValue
    // Without the AST, the default is parsed from its stub text instead,
    // so that its type does not depend on whether the callable's file may be parsed.
    // A name in such a fragment is typed as Any (see PyReferenceExpressionImpl), so only a default without names is mapped.
    val fragment = PyUtil.createExpressionFromFragment(defaultValueText, psi) ?: return null
    return fragment.takeIf { PsiTreeUtil.findChildOfType(it, PyReferenceExpression::class.java, false) == null }
  }

  /**
   * Resolves the implicit `__init_subclass__` invoked when [this] is defined.
   *
   * Per PEP 487 the keyword arguments of a class definition (other than `metaclass`) are passed to the
   * `__init_subclass__` of the *parent* classes, so the class's own definition (which targets *its* subclasses)
   * is excluded and the lookup walks the ancestors' MRO, stopping at the first defining class.
   * `object.__init_subclass__`, which accepts no arguments, is the implicit fallback.
   *
   * The check is skipped when a metaclass other than `type` or `typing._ProtocolMeta` is involved, since its
   * `__new__`/`__init__` may consume the keyword arguments before they reach `__init_subclass__`.
   */
  private fun PyClass.resolveInitSubclassCallee(resolveContext: PyResolveContext): List<PyCallableType> {
    val context = resolveContext.typeEvalContext
    if (this.hasMetaClassThatMayConsumeClassKeywords(context)) return emptyList()
    // TypedDict class-definition keyword arguments (total, closed, ...) are validated by PyTypedDictInspection.
    if (isTypingTypedDictInheritor(context)) return emptyList()

    for (ancestor in getAncestorTypes(context)) {
      if (ancestor !is PyClassType) continue
      val resolved = ancestor.resolveMember(PyNames.INIT_SUBCLASS, null, AccessDirection.READ, resolveContext, false)
      if (resolved.isNullOrEmpty()) continue
      return PyTypeUtil.getCallableItems(PyTypeUtil.getTypeOfBoundMember(ancestor, resolved, context))
    }
    return emptyList()
  }

  private fun PyClass.hasMetaClassThatMayConsumeClassKeywords(context: TypeEvalContext): Boolean {
    val classType = context.getType(this) as? PyClassType ?: return false
    val metaClassType = classType.getMetaClassType(context, true) ?: return false
    // `typing._ProtocolMeta` passes the class keywords to `__init_subclass__`
    return metaClassType !== PyBuiltinCache.getInstance(this).typeType &&
           metaClassType.classQName != PyTypingTypeProvider.PROTOCOL_META
  }

  @JvmStatic
  fun <T> getArgumentsMappedToPositionalContainer(map: Map<T, PyCallableParameter>): List<T> {
    return map.filterValues { it.isPositionalContainer }.keys.toList()
  }

  @JvmStatic
  fun <T> getArgumentsMappedToKeywordContainer(map: Map<T, PyCallableParameter>): List<T> {
    return map.filterValues { it.isKeywordContainer }.keys.toList()
  }

  @JvmStatic
  fun <T> getRegularMappedParameters(map: Map<T, PyCallableParameter>): Map<T, PyCallableParameter> {
    return map.filterValues { !it.isPositionalContainer && !it.isKeywordContainer }
  }

  @JvmStatic
  fun <T> getMappedPositionalContainer(map: Map<T, PyCallableParameter>): PyCallableParameter? {
    return map.values.find { it.isPositionalContainer }
  }

  @JvmStatic
  fun <T> getMappedKeywordContainer(map: Map<T, PyCallableParameter>): PyCallableParameter? {
    return map.values.find { it.isKeywordContainer }
  }

  fun getImplicitlyInvokedMethod(
    type: PyClassType,
    resolveContext: PyResolveContext,
  ): List<PyTypeMember> {
    return if (type.isDefinition()) getConstructorTypes(type, resolveContext)
    else type.findMember(PyNames.CALL, resolveContext)
  }

  /**
   * If [classType] is a class instance, resolves its `__call__` method.
   * If [classType] is a class definition, synthesizes the class constructor.
   */
  @JvmStatic
  @JvmOverloads
  fun createCallableFromClass(
    classType: PyClassType,
    resolveContext: PyResolveContext,
    errors: MutableList<ProblemMessage>? = null,
  ): PyType? {
    val resolveContext = resolveContext.withoutProperties()
    val context = resolveContext.typeEvalContext

    if (!classType.isDefinition()) {
      val dunderCallResolveResults = classType.resolveMember(PyNames.CALL, null, AccessDirection.READ, resolveContext)
      val callType = PyTypeUtil.getTypeOfBoundMember(classType, dunderCallResolveResults, context, errors)
      return if (callType is PyClassType) createCallableFromClass(callType, resolveContext, errors) else callType
    }

    // https://typing.python.org/en/latest/spec/constructors.html
    // TODO:
    //  To handle a constructor call, the call of class `__new__`, `__init__`, and metaclass `__call__`
    //  methods need to be evaluated using the call arguments. However, the calling function
    //  `getExplicitCalleeType` expects all possible callables regardless of the call site.
    //  This needs to be reworked, though the current implementation, which relies on raw return types,
    //  covers most cases.

    val classType = stripDefaultTypeArguments(classType, context)
    val classTypeParams = classType.typeArguments.filterIsInstance<PyTypeParameterType>()

    val metaClassCall = resolveMetaClassCallMethod(classType, resolveContext)
    if (metaClassCall != null) {
      val skipNewAndInitEvaluation = isMethodReturnTypeIncompatibleWithClass(classType, metaClassCall.get(), context)
      if (skipNewAndInitEvaluation) {
        val metaClassCallType = metaClassCall.get()
        val constructorType = PyTypeUtil.mapCallableType(metaClassCallType) {
          val methodType = PyTypeUtil.bindFunction(it, classType, context)?.boundMethodType ?: return@mapCallableType null
          createConstructor(classTypeParams, methodType, context)
        }
        if (constructorType == null) {
          errors?.add(PyTypeUtil.methodBindingErrorMessage(classType, metaClassCallType, context))
          return PyAnyType.unknown
        }
        return constructorType
      }
    }

    val objectType = PyBuiltinCache.getInstance(classType.pyClass).objectType
    val new = if (classType.pyClass.isNewStyleClass(context)) {
      resolveMemberSkippingClass(classType, PyNames.NEW, objectType, resolveContext)
    }
    else null

    val skipInitEvaluation = new != null && isMethodReturnTypeIncompatibleWithClass(classType, new.get(), context)
    if (!skipInitEvaluation) {
      val init = resolveMemberSkippingClass(classType, PyNames.INIT, objectType, resolveContext)
      if (init != null) {
        // Bind `__init__` to class instance and use its specialized `self` parameter type
        // as the return type of the synthesized constructor callable.
        val selfType = classType.toInstance()
        val initType = init.get()
        val constructorType = PyTypeUtil.mapCallableType(initType) {
          val (methodType, firstParamType) = PyTypeUtil.bindFunction(it, selfType, context) ?: return@mapCallableType null
          createConstructor(classTypeParams, methodType, context, firstParamType)
        }
        if (constructorType == null) {
          errors?.add(PyTypeUtil.methodBindingErrorMessage(selfType, initType, context))
          return PyAnyType.unknown
        }
        return constructorType
      }
    }

    if (new != null) {
      val newType = new.get()
      val constructorType = PyTypeUtil.mapCallableType(newType) {
        val methodType = PyTypeUtil.bindFunction(it, classType, context)?.boundMethodType ?: return@mapCallableType null
        var returnType = methodType.getReturnType(context)
        // PY-6671
        if (returnType.isUnknown) {
          returnType = PyUnionType.createWeakType(classType.toInstance())
        }
        createConstructor(classTypeParams, methodType, context, returnType)
      }
      if (constructorType == null) {
        errors?.add(PyTypeUtil.methodBindingErrorMessage(classType, newType, context))
        return PyAnyType.unknown
      }
      return constructorType
    }

    return PyCallableTypeImpl(classTypeParams, PyCallableParameterListTypeImpl(listOf()),
                              classType.toInstance(), null, null)
  }

  // TODO: PY-90204
  internal fun stripDefaultTypeArguments(classType: PyClassType, context: TypeEvalContext): PyClassType {
    val genericDef = PyTypeChecker.findGenericDefinitionType(classType.pyClass, context) ?: return classType
    if (!classType.isParameterized) return genericDef.toClass()

    val allSubstitutions = PyTypeChecker.collectTypeSubstitutions(classType, context)
    val nonDefaultSubstitutions = GenericSubstitutions(
      allSubstitutions.typeVars.filterNot { (tv, ref) -> isDefault(tv, Ref.deref(ref)) },
      allSubstitutions.typeVarTuples.filterNot { (tvt, v) -> isDefault(tvt, v) },
      allSubstitutions.paramSpecs.filterNot { (ps, v) -> isDefault(ps, v) },
      allSubstitutions.selfType,
    )
    val result = PyTypeChecker.substitute(genericDef, nonDefaultSubstitutions, context)
    return if (result is PyClassType) result.toClass() else classType
  }

  private fun isDefault(tp: PyTypeParameterType, actual: Any?): Boolean {
    val default = Ref.deref(tp.defaultType)
    return default != null && default == actual
  }

  private fun createConstructor(
    classTypeParams: List<PyTypeParameterType>,
    callableType: PyCallableType,
    context: TypeEvalContext,
    returnType: PyType? = callableType.getReturnType(context),
  ): PyCallableType = PyCallableTypeImpl(
    classTypeParams + callableType.getTypeParameters(context).orEmpty(),
    callableType.getParametersType(context),
    returnType,
    callableType.callable,
    callableType.modifier,
  )

  private fun getConstructorTypes(type: PyClassType, resolveContext: PyResolveContext): List<PyTypeMember> {
    val initFunc = type.findMember(PyNames.INIT, resolveContext)
    if (initFunc.isNotEmpty()) {
      return initFunc
    }

    val newFunc = type.findMember(PyNames.NEW, resolveContext)
    if (newFunc.isNotEmpty()) {
      return newFunc
    }

    return emptyList()
  }

  private fun isReturnTypeAnnotated(type: PyCallableType, context: TypeEvalContext): Boolean {
    val callable = type.callable
    if (callable is PyFunction) {
      val returnTypeAnnotation = PyTypingTypeProvider.getReturnTypeAnnotation(callable, context)
      return returnTypeAnnotation != null
    }
    return false
  }

  private fun resolveMetaClassCallMethod(type: PyClassType, resolveContext: PyResolveContext): Ref<PyType?>? {
    val metaClassType = type.getMetaClassType(resolveContext.typeEvalContext, true)
    if (metaClassType !is PyClassType) return null

    val typeType = PyBuiltinCache.getInstance(type.pyClass).typeType
    if (metaClassType === typeType) return null

    return resolveMemberSkippingClass(metaClassType, PyNames.CALL, typeType, resolveContext)
  }

  private fun resolveMemberSkippingClass(
    type: PyClassType,
    name: String,
    skipMembersOf: PyClassType?,
    resolveContext: PyResolveContext,
  ): Ref<PyType?>? {
    val resolveResults = type.resolveMember(name, null, AccessDirection.READ, resolveContext)
    if (resolveResults.isNullOrEmpty()) return null
    if (skipMembersOf != null) {
      val containingClass = PyTypeUtil.getContainingClass(resolveResults)
      if (containingClass === skipMembersOf.pyClass) {
        return null
      }
    }
    val context = resolveContext.typeEvalContext
    val memberType = PyTypeUtil.getTypeOfMember(resolveResults, context)
    return Ref.create(PyTypeUtil.specializeMemberType(type, type, memberType, context))
  }

  /**
   * Returns true if a call of [classType] gives no instance of it,
   * because a metaclass `__call__` or a `__new__` declares another return type.
   */
  private fun constructsAnotherType(classType: PyClassType, resolveContext: PyResolveContext): Boolean {
    val context = resolveContext.typeEvalContext
    val metaClassCall = resolveMetaClassCallMethod(classType, resolveContext)
    if (metaClassCall != null && isMethodReturnTypeIncompatibleWithClass(classType, metaClassCall.get(), context)) {
      return true
    }
    if (!classType.pyClass.isNewStyleClass(context)) return false
    val objectType = PyBuiltinCache.getInstance(classType.pyClass).objectType
    val new = resolveMemberSkippingClass(classType, PyNames.NEW, objectType, resolveContext) ?: return false
    return isMethodReturnTypeIncompatibleWithClass(classType, new.get(), context)
  }

  private fun isMethodReturnTypeIncompatibleWithClass(
    classType: PyClassType,
    methodType: PyType?,
    context: TypeEvalContext,
  ): Boolean {
    val instanceType = classType.toInstance()
    return PyTypeUtil.getCallableItems(methodType).any { callableType ->
      isReturnTypeAnnotated(callableType, context) &&
      callableType.getReturnType(context).toStream().any {
        it.isAny || it is PyNeverType || !PyTypeChecker.match(instanceType, it, context)
      }
    }
  }

  private fun isLegacyPositionalOnly(parameter: PyCallableParameter): Boolean =
    !parameter.isSelf && parameter.protectionLevel == ProtectionLevel.PRIVATE

  @JvmStatic
  fun analyzeArguments(
    arguments: List<PyCallableArgument>,
    parametersType: PyCallableParameterListType,
    context: TypeEvalContext,
  ): ArgumentMappingResults {
    val parameters = unpackParameters(parametersType.parameters, arguments, context)
    return analyzeArguments(arguments, parameters, context)
  }

  @JvmStatic
  fun analyzeArguments(
    arguments: List<PyCallableArgument>,
    parameters: List<PyCallableParameter>,
    context: TypeEvalContext,
  ): ArgumentMappingResults {
    val hasSlashParameter = parameters.any { it.isPositionOnlySeparator }
    val firstExplicitParam = parameters.dropWhile { it.isSelf }.firstOrNull()
    val oldStylePositionalOnly = firstExplicitParam != null && isLegacyPositionalOnly(firstExplicitParam)
    var positionalOnlyMode = hasSlashParameter || oldStylePositionalOnly
    var keywordOnlyMode = false
    var mappedVariadicArgumentsToParameters = false
    val mappedParameters = LinkedHashMap<PyCallableArgument, PyCallableParameter>()
    val unmappedParameters = mutableListOf<PyCallableParameter>()
    val unmappedContainerParameters = mutableListOf<PyCallableParameter>()
    val unmappedArguments = mutableListOf<PyCallableArgument>()
    val parametersMappedToVariadicKeywordArguments = mutableListOf<PyCallableParameter>()
    val parametersMappedToVariadicPositionalArguments = mutableListOf<PyCallableParameter>()
    val tupleMappedParameters = mutableMapOf<PyCallableArgument, PyCallableParameter>()

    val positionalResults = filterPositionalAndVariadicArguments(arguments, context)
    val keywordArguments = arguments.filterTo(mutableListOf()) { it.expression is PyKeywordArgument }
    val variadicPositionalArguments = positionalResults.variadicPositionalArguments
    val positionalComponentsOfVariadicArguments = positionalResults.componentsOfVariadicPositionalArguments.toSet()
    val variadicKeywordArguments = filterVariadicKeywordArguments(arguments)

    val allPositionalArguments = positionalResults.allPositionalArguments
    val reservedForPostArgs = mutableListOf<PyCallableArgument?>()
    val trailingMatch = matchTrailingPositionalArguments(parameters, positionalResults, keywordArguments,
                                                         variadicKeywordArguments.isNotEmpty(), context)
    val trailingArgumentsBySlot = trailingMatch.argumentsBySlot

    for ((index, parameter) in parameters.withIndex()) {
      val psi = parameter.parameter

      if (index in trailingArgumentsBySlot) {
        val trailingArgument = trailingArgumentsBySlot[index]
        if (trailingArgument == null || positionalComponentsOfVariadicArguments.contains(trailingArgument)) {
          parametersMappedToVariadicPositionalArguments.add(parameter)
        }
        if (trailingArgument != null) {
          mappedParameters[trailingArgument] = parameter
        }
      }
      else if (parameter.isPositionOnlySeparator) {
        positionalOnlyMode = false
      }
      else if (parameter.isKeywordOnlySeparator) {
        keywordOnlyMode = true
      }
      else if (psi is PyNamedParameter || psi == null) {
        val parameterName = parameter.name
        if (!parameter.isSelf && !hasSlashParameter && !isLegacyPositionalOnly(parameter)) {
          positionalOnlyMode = false
        }
        if (parameter.isPositionalContainer) {
          // In a normal Python signature `*args` swallows all remaining positional arguments,
          // since nothing positional can follow it. However, `*tuple[T1, *tuple[U, ...], T2]`
          // expansion produces synthetic positional-only parameters AFTER `*args`
          // (e.g. `[__p0: T1, *args: U, __p1: T2]`).
          // Reserve trailing positional arguments here so they end up bound to
          // those post-`*args` parameters in subsequent iterations.
          val postArgsPositionalCount = parameters.subList(index + 1, parameters.size)
            .count { it.parameter == null && isLegacyPositionalOnly(it) }
          val toReserve = minOf(postArgsPositionalCount, allPositionalArguments.size)
          if (toReserve > 0) {
            val reserveFrom = allPositionalArguments.size - toReserve
            reservedForPostArgs.addAll(allPositionalArguments.subList(reserveFrom, allPositionalArguments.size))
            repeat(toReserve) {
              allPositionalArguments.removeLast()
            }
          }

          for (argument in allPositionalArguments) {
            if (argument != null) {
              mappedParameters[argument] = parameter
            }
          }
          if (variadicPositionalArguments.size == 1) {
            mappedParameters[variadicPositionalArguments[0]] = parameter
          }
          if (variadicPositionalArguments.size != 1 && allPositionalArguments.isEmpty()) {
            unmappedContainerParameters.add(parameter)
          }
          allPositionalArguments.clear()
          variadicPositionalArguments.clear()
          keywordOnlyMode = true
        }
        else if (parameter.isKeywordContainer) {
          for (argument in keywordArguments) {
            mappedParameters[argument] = parameter
          }
          for (variadicKeywordArg in variadicKeywordArguments) {
            mappedParameters[variadicKeywordArg] = parameter
          }
          keywordArguments.clear()
          variadicKeywordArguments.clear()
        }
        else if (keywordOnlyMode && psi == null && isLegacyPositionalOnly(parameter) || positionalOnlyMode) {
          // In a normal Python signature, positional-only parameters cannot follow `*args`
          // (anything after `*args` is keyword-only), so the `keywordOnlyMode` branch only fires
          // for synthetic positional-only parameters produced by `*tuple[T1, *tuple[U, ...], T2]`
          // expansion. For those, consume from arguments reserved at the `*args` branch above;
          // otherwise (no preceding `*args`) consume from the regular positional pool.
          val source = if (keywordOnlyMode) reservedForPostArgs else allPositionalArguments
          if (source.isNotEmpty()) {
            val positionalArgument = source.removeFirst()
            if (positionalArgument != null) {
              mappedParameters[positionalArgument] = parameter
            }
            else {
              // null = placeholder for a value already supplied by a fixed-length `*tuple` spread; no argument to map here.
              parametersMappedToVariadicPositionalArguments.add(parameter)
            }
          }
          else if (!variadicPositionalArguments.isEmpty()) {
            parametersMappedToVariadicPositionalArguments.add(parameter)
            mappedVariadicArgumentsToParameters = true
          }
          else if (!parameter.hasDefaultValue()) {
            unmappedParameters.add(parameter)
          }
        }
        else if (keywordOnlyMode) {
          val keywordArgument = removeKeywordArgument(keywordArguments, parameterName)
          if (keywordArgument != null) {
            mappedParameters[keywordArgument] = parameter
          }
          else if (!variadicKeywordArguments.isEmpty()) {
            parametersMappedToVariadicKeywordArguments.add(parameter)
            mappedVariadicArgumentsToParameters = true
          }
          else if (!parameter.hasDefaultValue()) {
            unmappedParameters.add(parameter)
          }
        }
        else if (isParamSpecOrConcatenate(parameter, context)) {
          for (argument in arguments) {
            mappedParameters[argument] = parameter
          }
          allPositionalArguments.clear()
          keywordArguments.clear()
          variadicPositionalArguments.clear()
          variadicKeywordArguments.clear()
        }
        else if (!allPositionalArguments.isEmpty()) {
          val positionalArgument = allPositionalArguments.removeFirst()
          if (positionalArgument == null) {
            // null = placeholder for a value already supplied by a fixed-length `*tuple` spread; no argument to map here.
            parametersMappedToVariadicPositionalArguments.add(parameter)
          }
          else {
            mappedParameters[positionalArgument] = parameter
            if (positionalComponentsOfVariadicArguments.contains(positionalArgument)) {
              parametersMappedToVariadicPositionalArguments.add(parameter)
            }
          }
        }
        else {
          val keywordArgument = removeKeywordArgument(keywordArguments, parameterName)
          if (keywordArgument != null) {
            mappedParameters[keywordArgument] = parameter
          }
          else if (!variadicPositionalArguments.isEmpty() || !variadicKeywordArguments.isEmpty()) {
            if (!variadicPositionalArguments.isEmpty()) {
              parametersMappedToVariadicPositionalArguments.add(parameter)
            }
            if (!variadicKeywordArguments.isEmpty()) {
              parametersMappedToVariadicKeywordArguments.add(parameter)
            }
            mappedVariadicArgumentsToParameters = true
          }
          else if (!parameter.hasDefaultValue()) {
            unmappedParameters.add(parameter)
          }
        }
      }
      else if (psi is PyTupleParameter) {
        if (allPositionalArguments.isNotEmpty()) {
          val positionalArgument = allPositionalArguments.removeFirst()
          if (positionalArgument != null) {
            tupleMappedParameters[positionalArgument] = parameter
            val tupleMappingResults = mapComponentsOfTupleParameter(positionalArgument.expression, psi)
            for ((component, componentParameter) in tupleMappingResults.parameters) {
              mappedParameters[PyCallableArgument(component)] = componentParameter
            }
            unmappedParameters.addAll(tupleMappingResults.unmappedParameters)
            tupleMappingResults.unmappedArguments.mapTo(unmappedArguments) { PyCallableArgument(it) }
          }
          else {
            // null = placeholder for a value already supplied by a fixed-length `*tuple` spread; no argument to map here.
            mappedVariadicArgumentsToParameters = true
          }
        }
        else if (variadicPositionalArguments.isEmpty()) {
          if (!parameter.hasDefaultValue()) {
            unmappedParameters.add(parameter)
          }
        }
        else {
          mappedVariadicArgumentsToParameters = true
        }
      }
      else if (!parameter.hasDefaultValue()) {
        unmappedParameters.add(parameter)
      }
    }

    if (mappedVariadicArgumentsToParameters) {
      variadicPositionalArguments.clear()
      variadicKeywordArguments.clear()
    }
    unmappedArguments.addAll(trailingMatch.surplusArguments)

    // Drop the `*tuple` placeholder slots: they stand for already-supplied values, not surplus arguments.
    unmappedArguments.addAll(allPositionalArguments.filterNotNull())
    unmappedArguments.addAll(keywordArguments)
    unmappedArguments.addAll(variadicPositionalArguments)
    unmappedArguments.addAll(variadicKeywordArguments)

    return ArgumentMappingResults(mappedParameters, unmappedParameters, unmappedContainerParameters, unmappedArguments,
                                  parametersMappedToVariadicPositionalArguments, parametersMappedToVariadicKeywordArguments,
                                  tupleMappedParameters)
  }

  /**
   * Like [analyzeArguments], but also maps each parameter that gets no argument and has a default value.
   * Only a parameter whose type has generics gets its default mapped.
   * The type of the default value becomes the argument of such a parameter.
   * The default value is evaluated in its declaration scope, not at the call site.
   */
  @JvmStatic
  fun analyzeArgumentsWithDefaults(
    arguments: List<PyCallableArgument>,
    parametersType: PyCallableParameterListType,
    context: TypeEvalContext,
  ): Map<PyCallableArgument, PyCallableParameter> {
    val parameters = unpackParameters(parametersType.parameters, arguments, context)
    val results = analyzeArguments(arguments, parameters, context)
    val covered = buildSet {
      addAll(results.mappedParameters.values)
      addAll(results.mappedTupleParameters.values)
      addAll(results.parametersMappedToVariadicPositionalArguments)
      addAll(results.parametersMappedToVariadicKeywordArguments)
    }
    val defaultValueArguments = parameters
      .filter { it !in covered && it.hasDefaultValue() && !it.isPositionalContainer && !it.isKeywordContainer }
      .mapNotNull { parameter -> parameter.getDefaultValueStubSafe(context)?.let { it to parameter } }
    if (defaultValueArguments.isEmpty()) return results.mappedParameters

    val mappedParameters = LinkedHashMap(results.mappedParameters)
    for ((defaultValue, parameter) in defaultValueArguments) {
      mappedParameters[PyCallableArgument(context.getType(defaultValue))] = parameter
    }
    return mappedParameters
  }

  private fun isParamSpecOrConcatenate(parameter: PyCallableParameter, context: TypeEvalContext): Boolean {
    // A ParamSpec or a Concatenate is always spelled out in an annotation or in a type comment, so there is no need to evaluate
    // the type of a parameter that has neither. Asking for it would make the mapping of the arguments of a call depend on the type
    // guessed for an unannotated parameter, which is in turn guessed from the arguments of that very call (PY-91387).
    val psiParameter = parameter.parameter
    if (psiParameter is PyNamedParameter && psiParameter.annotationValue == null && psiParameter.typeCommentAnnotation == null) {
      return false
    }
    val type = parameter.getType(context)
    return type is PyParamSpecType || type is PyConcatenateType
  }

  /**
   * Replaces the `*args: P.args, **kwargs: P.kwargs` parameters of [callableType] with the parameters that [call] gives to `P`.
   *
   * The other arguments of [call] solve `P`, for example the argument for `cls: Callable[P, T]`.
   * Returns [callableType] if it has no such parameters, or if these arguments do not solve `P`.
   */
  @ApiStatus.Internal
  @JvmStatic
  fun expandParamSpecArgsKwargs(call: PyCallExpression, callableType: PyCallableType, context: TypeEvalContext): PyCallableType {
    val parameters = callableType.getParameters(context) ?: return callableType
    val argsIndex = parameters.indexOfFirst { it.isPositionalContainer }
    if (argsIndex < 0 || argsIndex + 1 >= parameters.size) return callableType
    val args = parameters[argsIndex]
    val kwargs = parameters[argsIndex + 1]
    if (!kwargs.isKeywordContainer || !isParamSpecOrConcatenate(args, context)) return callableType
    val paramSpec = args.getType(context) as? PyParamSpecType ?: return callableType
    if (kwargs.getType(context) != paramSpec) return callableType

    val mapping = mapArguments(call, callableType, context)
    val regularArguments = getRegularMappedParameters(mapping.mappedParameters).mapKeys { (argument, _) -> PyCallableArgument(argument) }
    val substitutions = PyTypeChecker.unifyGenericCall(regularArguments, context) ?: return callableType
    val paramSpecParameters = substitutions.paramSpecs[paramSpec] as? PyCallableParameterListType ?: return callableType

    val forwardedParameters = paramSpecParameters.parameters
    var prefix: List<PyCallableParameter> = parameters.subList(0, argsIndex)
    // The parameters before a `/` of `P` are positional-only, so the prefix needs no `/` of its own.
    if (forwardedParameters.any { it.isPositionOnlySeparator }) {
      prefix = prefix.filterNot { it.isPositionOnlySeparator }
    }
    val expandedParameters = prefix + forwardedParameters + parameters.subList(argsIndex + 2, parameters.size)
    return PyCallableTypeImpl(callableType.getTypeParameters(context),
                              PyCallableParameterListTypeImpl(expandedParameters),
                              callableType.getReturnType(context),
                              callableType.callable,
                              callableType.modifier)
  }

  private fun <E : ResolveResult> forEveryScopeTakeOverloadsOtherwiseImplementations(
    es: List<E>,
    context: TypeEvalContext,
    mapper: (E) -> PsiElement?,
  ): List<E> {
    if (!containsOverloadsAndImplementations(es, context, mapper)) {
      return es
    }
    return es.groupBy {
      ScopeUtil.getScopeOwner(mapper(it))
    }
      .values
      .flatMap {
        takeOverloadsOtherwiseImplementations(it, context, mapper)
      }
  }

  private fun <E : ResolveResult> containsOverloadsAndImplementations(
    es: Collection<E>,
    context: TypeEvalContext,
    mapper: (E) -> PsiElement?,
  ): Boolean {
    var containsOverloads = false
    var containsImplementations = false

    for (element in es) {
      val mapped = mapper(element)
      if (mapped == null) continue

      val overload = PyiUtil.isOverload(mapped, context)
      containsOverloads = containsOverloads or overload
      containsImplementations = containsImplementations or !overload

      if (containsOverloads && containsImplementations) return true
    }

    return false
  }

  private fun <E : ResolveResult> takeOverloadsOtherwiseImplementations(
    es: List<E>,
    context: TypeEvalContext,
    mapper: (E) -> PsiElement?,
  ): Sequence<E> {
    if (!containsOverloadsAndImplementations(es, context, mapper)) {
      return es.asSequence()
    }

    return es.asSequence()
      .filter {
        val mapped = mapper(it)
        mapped != null && (PyiUtil.isInsideStub(mapped) || PyiUtil.isOverload(mapped, context))
      }
  }

  private fun matchesByArgumentTypes(function: PyCallableType, arguments: List<PyCallableArgument>, context: TypeEvalContext): Boolean {
    PyCodeInsightCounters.inc(Counter.OVERLOAD_CANDIDATES_CHECKED)
    val parameters = function.getParameters(context)?.let { unpackParameters(it, arguments, context) } ?: return true
    val mapping = analyzeArguments(arguments, parameters, context)
    return mapping.unmappedParameters.isEmpty() &&
           mapping.unmappedArguments.isEmpty() &&
           PyTypeChecker.unifyGenericCall(mapping.mappedParameters, context) != null
  }

  private fun mapComponentsOfTupleParameter(argument: PyExpression?, parameter: PyTupleParameter): TupleMappingResults {
    val unmappedParameters = mutableListOf<PyCallableParameter>()
    val unmappedArguments = mutableListOf<PyExpression>()
    val mappedParameters = mutableMapOf<PyExpression, PyCallableParameter>()
    val argument = PyPsiUtils.flattenParens(argument)
    if (argument is PySequenceExpression) {
      val argumentComponents = argument.elements
      val parameterComponents = parameter.contents
      for (i in parameterComponents.indices) {
        val param = parameterComponents[i]
        if (i < argumentComponents.size) {
          val arg = argumentComponents[i]
          if (arg != null) {
            when (param) {
              is PyNamedParameter -> {
                mappedParameters[arg] = PyCallableParameterImpl.psi(param)
              }
              is PyTupleParameter -> {
                val nestedResults = mapComponentsOfTupleParameter(arg, param)
                mappedParameters.putAll(nestedResults.parameters)
                unmappedParameters.addAll(nestedResults.unmappedParameters)
                unmappedArguments.addAll(nestedResults.unmappedArguments)
              }
              else -> {
                unmappedArguments.add(arg)
              }
            }
          }
          else {
            unmappedParameters.add(PyCallableParameterImpl.psi(param))
          }
        }
        else {
          unmappedParameters.add(PyCallableParameterImpl.psi(param))
        }
      }
      if (argumentComponents.size > parameterComponents.size) {
        for (i in parameterComponents.size..<argumentComponents.size) {
          val arg = argumentComponents[i]
          if (arg != null) {
            unmappedArguments.add(arg)
          }
        }
      }
    }
    return TupleMappingResults(mappedParameters, unmappedParameters, unmappedArguments)
  }

  /**
   * Matches the positional arguments after the last spread of unknown length to the last positional parameters.
   *
   * In `f(*xs, 1)` with `def f(a, b, c)`, the call fills the positional parameters in one way only, so `1` matches `c`.
   * A keyword argument for a parameter that is not positional-only ends the positional parameters before that parameter.
   *
   * The result is empty in these cases, because the count of the positional values is not certain:
   * - `*args`, a ParamSpec or a tuple parameter is among the positional parameters.
   * - The last positional parameter has a default value.
   * - The call has a `**kwargs` argument.
   *
   * When the positional arguments outnumber the positional parameters, the last arguments are surplus.
   */
  private fun matchTrailingPositionalArguments(
    parameters: List<PyCallableParameter>,
    positionalResults: PositionalArgumentsAnalysisResults,
    keywordArguments: List<PyCallableArgument>,
    hasVariadicKeywordArgument: Boolean,
    context: TypeEvalContext,
  ): TrailingArgumentsMatch {
    val trailingArguments = positionalResults.trailingPositionalArguments
    if (trailingArguments.isEmpty()) return TrailingArgumentsMatch.NONE

    val keywords = keywordArguments.mapNotNullTo(mutableSetOf()) { (it.expression as? PyKeywordArgument)?.keyword }
    val slashIndex = parameters.indexOfFirst { it.isPositionOnlySeparator }
    // As in PEP 484, a `__x` parameter is positional-only only in the leading run of such parameters.
    var inLegacyPositionalOnlyRun = slashIndex < 0
    val slots = mutableListOf<Int>()
    for ((index, parameter) in parameters.withIndex()) {
      if (parameter.isPositionOnlySeparator) continue
      if (parameter.isKeywordOnlySeparator || parameter.isKeywordContainer) break
      if (parameter.isPositionalContainer || parameter.parameter is PyTupleParameter || isParamSpecOrConcatenate(parameter, context)) {
        return TrailingArgumentsMatch.NONE
      }
      if (!parameter.isSelf && !isLegacyPositionalOnly(parameter)) {
        inLegacyPositionalOnlyRun = false
      }
      val positionalOnly = index < slashIndex || inLegacyPositionalOnlyRun && isLegacyPositionalOnly(parameter)
      if (!positionalOnly && parameter.name in keywords) break
      slots.add(index)
    }

    val surplusCount = positionalResults.allPositionalArguments.size + trailingArguments.size - slots.size
    if (surplusCount > 0) {
      return TrailingArgumentsMatch(emptyMap(), trailingArguments.takeLast(surplusCount).filterNotNull())
    }
    val lastSlot = slots.lastOrNull() ?: return TrailingArgumentsMatch.NONE
    if (parameters[lastSlot].hasDefaultValue() || hasVariadicKeywordArgument) return TrailingArgumentsMatch.NONE
    return TrailingArgumentsMatch(slots.takeLast(trailingArguments.size).zip(trailingArguments).toMap(), emptyList())
  }

  private fun removeKeywordArgument(arguments: MutableList<PyCallableArgument>, name: String?): PyCallableArgument? {
    name ?: return null
    val result = arguments.find { (it.expression as? PyKeywordArgument)?.keyword == name }
    if (result != null) {
      arguments.remove(result)
    }
    return result
  }

  private fun filterPositionalAndVariadicArguments(
    arguments: List<PyCallableArgument>,
    context: TypeEvalContext,
  ): PositionalArgumentsAnalysisResults {
    val variadicArguments = ArrayList<PyCallableArgument>()
    val allPositionalArguments = ArrayList<PyCallableArgument?>()
    val trailingPositionalArguments = ArrayList<PyCallableArgument?>()
    val componentsOfVariadicPositionalArguments = ArrayList<PyCallableArgument>()
    var seenVariadicPositionalArgument = false
    var seenVariadicKeywordArgument = false
    var seenKeywordArgument = false
    for ((index, argument) in arguments.withIndex()) {
      val argumentExpression = argument.expression
      if (argumentExpression is PyStarArgument) {
        if (argumentExpression.isKeyword) {
          seenVariadicKeywordArgument = true
        }
        else {
          val expr: PsiElement? = PyPsiUtils.flattenParens(PsiTreeUtil.getChildOfType(argumentExpression, PyExpression::class.java))
          // A display with a `*` element has no exact count, so it is a spread like any other.
          if (expr is PySequenceExpression && expr.elements.none { it is PyStarExpression }) {
            val elements = expr.elements.map { PyCallableArgument(it) }
            (if (seenVariadicPositionalArgument) trailingPositionalArguments else allPositionalArguments).addAll(elements)
            componentsOfVariadicPositionalArguments.addAll(elements)
          }
          else {
            // A fixed-length `*x` spread followed by positional arguments occupies known leading positions: reserve
            // them with `null` placeholders so the following arguments still map to the correct parameters (PY-40735),
            // e.g. `"2"` binding to `b` in `baz(*xe, "2")` where `xe: tuple[str]`.
            val knownLength = (expr as? PyExpression)?.let { knownFixedTupleSpreadLength(it, context) } ?: -1
            val followedByPositional = (index + 1..arguments.lastIndex).any {
              val next = arguments[it].expression
              next !is PyStarArgument && next !is PyKeywordArgument
            }
            if (knownLength >= 0 && followedByPositional) {
              val target = if (seenVariadicPositionalArgument) trailingPositionalArguments else allPositionalArguments
              repeat(knownLength) { target.add(null) }
            }
            else {
              seenVariadicPositionalArgument = true
              variadicArguments.add(argument)
              // The arguments between two spreads of unknown length have unknown positions.
              trailingPositionalArguments.clear()
            }
          }
        }
      }
      else if (argumentExpression is PyKeywordArgument) {
        seenKeywordArgument = true
      }
      else {
        if (seenKeywordArgument || seenVariadicKeywordArgument) {
          continue
        }
        (if (seenVariadicPositionalArgument) trailingPositionalArguments else allPositionalArguments).add(argument)
      }
    }
    return PositionalArgumentsAnalysisResults(allPositionalArguments, trailingPositionalArguments,
                                              componentsOfVariadicPositionalArguments, variadicArguments)
  }

  /** Number of values a `*operand` spread contributes for a fixed-length tuple, or `-1` when the length is indeterminate. */
  @ApiStatus.Internal
  fun knownFixedTupleSpreadLength(operand: PyExpression, context: TypeEvalContext): Int =
    knownFixedTupleLength(context.getType(operand))

  /** Number of values of [type] when it is a tuple of fixed length, or `-1` when the length is indeterminate. */
  @JvmStatic
  @ApiStatus.Internal
  fun knownFixedTupleLength(type: PyType?): Int {
    if (type !is PyTupleType || type.isHomogeneous) return -1
    if (type.elementTypes.any { it is PyPositionalVariadicType }) return -1
    return type.elementCount
  }

  private fun filterVariadicKeywordArguments(arguments: List<PyCallableArgument>): MutableList<PyCallableArgument> {
    val results = mutableListOf<PyCallableArgument>()
    for (argument in arguments) {
      val expression = argument.expression
      if (expression != null && isVariadicKeywordArgument(expression)) {
        results.add(argument)
      }
    }
    return results
  }

  @JvmStatic
  fun unpackParameters(
    parameters: List<PyCallableParameter>,
    arguments: List<PyCallableArgument>,
    context: TypeEvalContext,
  ): List<PyCallableParameter> {
    // Has **kwargs unpack in arguments -> expand only tuples (keep **kwargs container for unpacked TypedDict as is)
    return if (filterVariadicKeywordArguments(arguments).isEmpty()) {
      ParamHelper.unpackContainerParameters(parameters, context)
    }
    else {
      ParamHelper.unpackPositionalContainerParameters(parameters, context)
    }
  }

  @JvmStatic
  fun isVariadicKeywordArgument(expression: PyExpression): Boolean {
    return expression is PyStarArgument && expression.isKeyword
  }

  @JvmStatic
  fun isVariadicPositionalArgument(expression: PyExpression): Boolean {
    return expression is PyStarArgument && !expression.isKeyword
  }

  /**
   * Returns the overload declaration of this function that best matches the given call expression,
   * or null if no overload matches or overloads are unavailable in the current context.
   */
  @Deprecated(message = "Use `selectMatchingOverloads(List<PyCallableType>, List<PyCallableArgument>, TypeEvalContext)`")
  @ApiStatus.Internal
  @JvmStatic
  fun selectMatchingOverload(
    function: PyFunction,
    callExpression: PyCallExpression,
    context: TypeEvalContext,
  ): PyFunction? {
    val overloads = PyiUtil.getOverloads(function, context).toSet()
    if (overloads.isEmpty()) return null

    val overloadTypes = callExpression.multiResolveCallee(PyResolveContext.defaultContext(context))
      .filter { it.callable in overloads }
    return selectMatchingOverloads(overloadTypes, callExpression.getArguments(function).map { PyCallableArgument(it) }, context)
      .singleOrNull()?.callable as? PyFunction
  }

  @JvmStatic
  fun canQualifyAnImplicitName(expression: PyExpression): Boolean {
    if (expression !is PyCallExpression) return true
    val callee = expression.callee
    if (callee is PyReferenceExpression && PyNames.SUPER == callee.name) {
      val target = callee.reference.resolve()
      if (target != null && PyBuiltinCache.getInstance(expression).isBuiltin(target)) return false // super() of unresolved type
    }
    return true
  }

}

class ArgumentMappingResults internal constructor(
  val mappedParameters: Map<PyCallableArgument, PyCallableParameter>,
  val unmappedParameters: List<PyCallableParameter>,
  val unmappedContainerParameters: List<PyCallableParameter>,
  val unmappedArguments: List<PyCallableArgument>,
  val parametersMappedToVariadicPositionalArguments: List<PyCallableParameter>,
  val parametersMappedToVariadicKeywordArguments: List<PyCallableParameter>,
  val mappedTupleParameters: Map<PyCallableArgument, PyCallableParameter>,
)

private class TupleMappingResults(
  val parameters: Map<PyExpression, PyCallableParameter>,
  val unmappedParameters: List<PyCallableParameter>,
  val unmappedArguments: List<PyExpression>,
)

/**
 * The match of the positional arguments after the last spread of unknown length.
 * [argumentsBySlot] gives the argument for the index of a parameter. A `null` argument stands for a value of a fixed-length spread.
 */
private class TrailingArgumentsMatch(
  val argumentsBySlot: Map<Int, PyCallableArgument?>,
  val surplusArguments: List<PyCallableArgument>,
) {
  companion object {
    val NONE = TrailingArgumentsMatch(emptyMap(), emptyList())
  }
}

private class PositionalArgumentsAnalysisResults(
  val allPositionalArguments: MutableList<PyCallableArgument?>,
  /**
   * The positional arguments after the last spread of unknown length, such as `1` in `f(*xs, 1)`.
   * A `null` stands for a value of a fixed-length spread.
   */
  val trailingPositionalArguments: List<PyCallableArgument?>,
  val componentsOfVariadicPositionalArguments: List<PyCallableArgument>,
  val variadicPositionalArguments: MutableList<PyCallableArgument>,
)

private class ClarifiedResolveResult(
  val originalResolveResult: QualifiedRatedResolveResult,
  val clarifiedResolved: PsiElement,
  val wrappedModifier: PyAstFunction.Modifier?,
)

@ApiStatus.Internal
data class ResolvedOperator(
  val selfType: PyType,
  val method: PyType?,
  val arguments: List<PyExpression>,
  val side: OperatorSide,
)
