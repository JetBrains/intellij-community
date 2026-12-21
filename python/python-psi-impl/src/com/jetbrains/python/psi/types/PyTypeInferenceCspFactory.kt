// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.types

import com.intellij.openapi.util.Ref
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import com.jetbrains.python.codeInsight.PyCodeInsightCounters
import com.jetbrains.python.codeInsight.PyCodeInsightCounters.Counter
import com.jetbrains.python.psi.PyArgumentList
import com.jetbrains.python.psi.PyCallExpression
import com.jetbrains.python.psi.PyCallSiteExpression
import com.jetbrains.python.psi.PyDecoratorList
import com.jetbrains.python.psi.PyElement
import com.jetbrains.python.psi.PyExpression
import com.jetbrains.python.psi.PyKeywordArgument
import com.jetbrains.python.psi.PyListLiteralExpression
import com.jetbrains.python.psi.PyParenthesizedExpression
import com.jetbrains.python.psi.PyReferenceExpression
import com.jetbrains.python.psi.PySequenceExpression
import com.jetbrains.python.psi.PySetLiteralExpression
import com.jetbrains.python.psi.PyStarExpression
import com.jetbrains.python.psi.PyTupleExpression
import com.jetbrains.python.psi.PyTypedElement
import com.jetbrains.python.psi.impl.PyCallExpressionHelper
import com.jetbrains.python.psi.resolve.PyResolveContext
import com.jetbrains.python.psi.types.PyCollectionTypeUtil.flattenSequenceElements
import com.jetbrains.python.psi.types.PyExpectedTypeJudgement.getExpectedType
import com.jetbrains.python.psi.types.PyLiteralType.Companion.promoteToLiteral
import com.jetbrains.python.psi.types.PyTypeChecker.GenericSubstitutions
import com.jetbrains.python.psi.types.PyTypeChecker.collectGenerics
import com.jetbrains.python.psi.types.PyTypeChecker.hasGenerics
import com.jetbrains.python.psi.types.PyTypeInferenceCspFactory.enterCsp
import com.jetbrains.python.psi.types.TypeEvalContextImpl.Companion.CSP
import org.jetbrains.annotations.ApiStatus


@ApiStatus.Experimental
object PyTypeInferenceCspFactory {

  /**
   * Whether the registry key `python.disable.legacy.type.var.solver` is true.
   * Then [unifyGenericCall] does not use the legacy solver.
   */
  private fun isLegacyTypeVarSolverDisabled(): Boolean = Registry.`is`("python.disable.legacy.type.var.solver")

  @JvmStatic
  fun unifySequenceExpression(expression: PySequenceExpression, context: TypeEvalContext): GenericSubstitutions {
    val solution = enterCsp(SubstitutionsIdentifier(expression), context )
    return solution ?: PyCollectionTypeUtil.getSequenceSubstitutionsFallback(expression, context)
  }

  @JvmStatic
  fun unifyReceiver(argsMapping: PyCallExpression.PyArgumentsMapping, context: TypeEvalContext): GenericSubstitutions {
    val callSite = argsMapping.callSite
    val callSiteExpression = callSite as? PyExpression
    val callableType = argsMapping.callableType
    val si = if (callSiteExpression == null) null else SubstitutionsIdentifier(callSiteExpression, callableType)
    val solution = enterCsp(si, context)
    return solution ?: GenericSubstitutions()
  }

  /**
   * Solves the type variables of a generic call. It tries the constraint solver first.
   * When the constraint solver gives no solution, the legacy solver [PyTypeChecker.unifyGenericCall] solves the call,
   * unless the registry key `python.disable.legacy.type.var.solver` is true.
   * Returns `null` when no solver gives a solution.
   */
  @JvmStatic
  fun unifyGenericCall(
    callSite: PyElement?,
    callableType: PyCallableType?,
    mappedParameters: Map<PyCallableArgument, PyCallableParameter>,
    context: TypeEvalContext,
  ): GenericSubstitutions? {
    val callSiteExpression = callSite as? PyExpression
    val si = if (callSiteExpression == null) null else SubstitutionsIdentifier(callSiteExpression, callableType)
    val solution = enterCsp(si, context)
    @Suppress("DEPRECATION") // The legacy solver solves a call that the constraint solver does not solve, until PY-89565 removes this fallback.
    return solution ?: if (isLegacyTypeVarSolverDisabled()) null else PyTypeChecker.unifyGenericCall(mappedParameters, context)
  }

  /**
   * It is beneficial to solve nested CSPs in a single CSP at once instead of solving them independently.
   * The reason is that having a combined CSP that includes all nested CSPs allows for a better solution that fits all constraints.
   *
   * Nested CSPs can occur already in simple examples like shown below:
   * ```Python
   * class A: ...
   * class B(A): ...
   * def f[T](t: T) -> T: ...
   * x: A = f(B()) # no nesting, but CSP necessary for type inference
   * y: list[A] = [B()] # no nesting, but CSP necessary for type inference
   * z1: list[A] = f([B()]) # nesting of two CSPs
   * z2: list[A] = [f(B())] # nesting of two CSPs
   * ```
   *
   * To deal with nested CSPs, we first identify the top-most CSP. When creating its CSP,
   * also constraints from all nested CSPs will be included. Recursive calls to [enterCsp]
   * during CSP creation and solving will return only an empty [GenericSubstitutions].
   *
   * @return null if a fallback approach is necessary
   */
  private fun enterCsp(si: SubstitutionsIdentifier?, context: TypeEvalContext): GenericSubstitutions? {
    if (si == null) {
      return null // use old approach
    }
    if (!Registry.`is`("python.use.csp.type.inference")) {
      return null // use old approach
    }
    if (context !is TypeEvalContextImpl) {
      return null // use old approach
    }

    val topCsp = getTopCsp(si)
    if (topCsp == null) {
      return null // use old approach
    }

    val substitutions = context.cacheReturn(CSP, topCsp.expression, emptyMap()) {
      val builder = buildAndSolveCsp(topCsp, context)

      if (builder == null) {
        return@cacheReturn null  // fallback to old approach
      }

      val solution = builder.getSolution()
      if (solution.failed) {
        return@cacheReturn null // TODO: return instead a partly solution
      }

      val result : MutableMap<SubstitutionsIdentifier, GenericSubstitutions> = LinkedHashMap()
      for ((nestedSi, substitutions) in builder.getAllSubstitutions()) {
        val nestedInstantiations = solution.instantiations[nestedSi] ?: emptyMap()
        val solvedSubstitutions = substitutions.addToCopy(nestedInstantiations)
        val simplifiedSubstitutions = solvedSubstitutions.simplify(context)
        result[nestedSi] = simplifiedSubstitutions
      }

      result
    }

    if (substitutions == null) {
      return null  // CSP failed for some reason -> fallback to old approach
    }

    if (substitutions.isEmpty()) {
      return GenericSubstitutions()  // recursion
    }

    val substitution = substitutions[si]
    if (substitution == null) {
      return GenericSubstitutions()  // should not happen
    }

    return substitution
  }

  // TODO: wrong parameter mapping passed by testExplicitlyParameterizedGenericConstructorCall: self missing?


  private fun buildAndSolveCsp(si: SubstitutionsIdentifier, tmpContext: TypeEvalContextImpl) : CspBuilder? {
    try {
      PyCodeInsightCounters.inc(Counter.CSP_PROBLEMS_BUILT)
      val builder = CspBuilder(tmpContext)
      val returnType = buildNestedCsp(si.expression, builder, tmpContext)

      val expectedType = getExpectedType(si.expression, tmpContext)
      if (expectedType != null && !expectedType.isAnyOrUnknown && !returnType.isAnyOrUnknown) {
        builder.addConstraint(returnType, expectedType, PyVariance.COVARIANT, ConstraintPriority.LOW)
      }

      builder.solve()

      return builder
    }
    catch (_: NotSupportedException) {
      return null
    }
  }

  private fun buildNestedCsp(expression: PyExpression, builder: CspBuilder, context: TypeEvalContext) : PyType? {
    val actualCspAnchor = findChildCsp(expression)
    if (!isCsp(actualCspAnchor)) {
      if (actualCspAnchor is PyTypedElement) {
        val anchorType = context.getNarrowedType(actualCspAnchor)
        return normalizeType(anchorType, context)
      }
      else {
        return null
      }
    }

    return when (actualCspAnchor) {
      is PyCallExpression -> buildCallSiteExpressionCsp(actualCspAnchor, builder, context)
      is PySequenceExpression -> buildNestedCsp(SubstitutionsIdentifier(actualCspAnchor), builder, context)
      else -> throw NotSupportedException()
    }
  }

  private fun buildNestedCsp(si: SubstitutionsIdentifier, builder: CspBuilder, context: TypeEvalContext) : PyType? {
    return builder.cacheNestedCsp(si) {
      when (si.expression) {
        is PyCallExpression -> buildCallSiteExpressionCsp(si, builder, context)
        is PySequenceExpression -> buildSequenceExpressionCsp(si, builder, context)
        else -> throw NotSupportedException()
      }
    }
  }

  private fun buildSequenceExpressionCsp(si: SubstitutionsIdentifier, builder: CspBuilder, context: TypeEvalContext) : NestedCsp {
    val seqExpr = si.expression as? PySequenceExpression ?: throw NotSupportedException()
    val genericType = PyCollectionTypeUtil.findGenericDefinitionTypeOfSequence(seqExpr, context)
    val sequenceType = normalizeType(genericType, context) as? PyClassType ?: throw NotSupportedException()
    val cspSubstitutions = PyTypeChecker.unifyReceiver(sequenceType, context)

    val elementsPerTypeVar = mapElementsToTypeVars(seqExpr, sequenceType, cspSubstitutions)
    val typeArgumentIVs = mutableListOf<PyType?>()
    val inferenceVariables = addInferenceVariables(elementsPerTypeVar.map { it.first }, si, builder, context)
    for ((typeVar, elements) in elementsPerTypeVar) {
      val iv = inferenceVariables[typeVar] ?: typeVar
      typeArgumentIVs.add(iv)
      val elementTypes = elements.map { element -> buildNestedCspAndUnpack(seqExpr, element, builder, context) }
      builder.addConstraint(iv, PyUnionType.unionOrUnknown(elementTypes), PyVariance.CONTRAVARIANT, ConstraintPriority.MEDIUM)
    }

    val returnType = if (seqExpr is PyTupleExpression) {
      PyTupleType.create(seqExpr, typeArgumentIVs) ?: throw NotSupportedException()
    }
    else {
      PyCollectionTypeImpl(sequenceType.pyClass, false, typeArgumentIVs)
    }
    return NestedCsp(cspSubstitutions, returnType)
  }

  private fun buildNestedCspAndUnpack(expression: PySequenceExpression,
                                      element: PyExpression,
                                      builder: CspBuilder,
                                      context: TypeEvalContext
  ) : PyType? {
    val nestedReturnType = buildNestedCsp(element, builder, context)
    if (nestedReturnType is PyUnpackedTupleType && expression !is PyTupleExpression) {
      return PyUnionType.unionOrUnknown(nestedReturnType.elementTypes)
    }
    // An element without an expression to type, such as `(` with no body in incomplete code
    return nestedReturnType ?: PyAnyType.unknown
  }

  /**
   * Maps the element expressions of a sequence literal to the type variables retrieved from the receiver [substitutions].
   *
   * List and set literals have only a single type variable to which all (unpacked) elements are mapped.
   * Tuple literals are flattened via [PyCollectionTypeUtil.flattenSequenceElements]; the flattened element expressions appear
   * in the same positional order in which the tuple's type parameter is expanded to positional copies `_T_co#i`
   * (see [PyTypeChecker.expandTupleTypeParameters]), so the element at position `i` maps to the type variable of position `i`.
   */
  private fun mapElementsToTypeVars(
    expression: PySequenceExpression,
    sequenceType: PyClassType,
    substitutions: GenericSubstitutions,
  ): List<Pair<PyTypeVarType, List<PyExpression>>> {
    val ownTypeVars = substitutions.typeVars.keys.filter { it.scopeOwner == sequenceType.pyClass }
    when (expression) {
      is PyTupleExpression -> {
        val flattenedElements = flattenSequenceElements(expression)
        if (flattenedElements.isEmpty() || flattenedElements.size > 10) throw NotSupportedException()
        // An unflattenable splice (`*iterable`) breaks the positional mapping between expressions and type variables
        if (flattenedElements.any { it is PyStarExpression }) throw NotSupportedException()
        // TypeVars of tuples are expanded into `_T_co#i` for each position `i`
        val positionalTypeVars = sequenceType.typeArguments.filterIsInstance<PyTypeVarType>()
        if (positionalTypeVars.size != flattenedElements.size) throw NotSupportedException()
        return positionalTypeVars.zip(flattenedElements) { tv, element -> tv to listOf(element) }
      }
      is PyListLiteralExpression,
      is PySetLiteralExpression -> {
        // lists and sets have only a single type variable
        val typeVar = ownTypeVars.singleOrNull() ?: throw NotSupportedException()
        val elements = flattenSequenceElements(expression).take(10)
        return listOf(typeVar to elements)
      }
      else -> throw NotSupportedException()
    }
  }

  private fun buildCallSiteExpressionCsp(callSite: PyCallSiteExpression, builder: CspBuilder, context: TypeEvalContext) : PyType? {
    if (callSite !is PyCallExpression) throw NotSupportedException()
    val callee = callSite.callee ?: throw NotSupportedException()
    val calleeType = PyCallExpressionHelper.getCalleeType(callee, PyResolveContext.defaultContext(context))
    val arguments = callSite.arguments.map { PyCallableArgument(it) }
    val callableTypes = selectCallableTypes(calleeType, arguments, context)
    if (callableTypes.isEmpty()) {
      if (isTopCsp(callSite)) throw NotSupportedException()
      return PyAnyType.unknown
    }
    val returnTypes = mutableListOf<PyType?>()
    var allNotSupported = true
    for (callableType in callableTypes) {
      try {
        val si = SubstitutionsIdentifier(callSite, callableType)
        val returnType = buildNestedCsp(si, builder, context)
        returnTypes.add(returnType)
        allNotSupported = false
      } catch (_ : NotSupportedException) {}
    }
    if (allNotSupported) throw NotSupportedException()
    return PyUnionType.unionOrUnknown(returnTypes)
  }

  /**
   * Flattens [calleeType] to the callable types that take part in the CSP.
   * Of an overloaded callable, only the overloads that match the [arguments] take part, as in a call outside a CSP.
   */
  private fun selectCallableTypes(calleeType: PyType?, arguments: List<PyCallableArgument>, context: TypeEvalContext): List<PyCallableType> {
    return when (calleeType) {
      is PyCompositeType -> calleeType.members.flatMap { selectCallableTypes(it, arguments, context) }
      is PyOverloadType -> PyCallExpressionHelper.selectMatchingOverloads(calleeType.items, arguments, context).ifEmpty { calleeType.items }
      else -> PyTypeUtil.getCallableItems(calleeType)
    }
  }

  private fun buildCallSiteExpressionCsp(si: SubstitutionsIdentifier, builder: CspBuilder, context: TypeEvalContext) : NestedCsp {
    val (callSite, callableType) = si
    if (callSite !is PyCallExpression) throw NotSupportedException()
    if (callableType == null) throw NotSupportedException()
    val mapping = PyCallExpressionHelper.mapArgumentsWithDefaults(callSite, callableType, context)
    if (!mapping.isComplete) throw NotSupportedException()
    val mappedParameters = mapping.mappedParameters
    val cspSubstitutions = GenericSubstitutions()
    val declaredReturn = callableType.getReturnType(context)

    // find type variables
    val ivSubstitutionMap = LinkedHashMap<PyTypeVarType, Ref<PyType?>>()
    val generics = callableType.collectGenerics(context)
    if (generics.paramSpecs.isNotEmpty() || generics.typeVarTuples.isNotEmpty()) throw NotSupportedException()
    val inferenceVariables = addInferenceVariables(generics.typeVars, si, builder, context)
    for ((typeVarEntry, iv) in inferenceVariables) {
      ivSubstitutionMap[typeVarEntry] = Ref.create(iv)
      ensureBoundsAndConstraints(builder, typeVarEntry, iv, cspSubstitutions, context)
    }
    val ivSubstitutions = cspSubstitutions.addToCopy(typeVars = ivSubstitutionMap)

    // type arguments
    for ((key, value) in cspSubstitutions.typeVars) {
      if (value != null) {
        val keyIV = PyTypeChecker.substitute(key, ivSubstitutions, context)
        val valueIV = PyTypeChecker.substitute(value.get(), ivSubstitutions, context)
        builder.addConstraint(keyIV, valueIV, PyVariance.INVARIANT, ConstraintPriority.HIGH)
      }
    }

    // function arguments
    for ((argument, parameter) in mappedParameters) {
      if (parameter.isKeywordContainer) {
        throw NotSupportedException()
      }

      val nestedReturnType = buildNestedCsp(argument, builder, context)
      val expectedParameterType = parameter.getArgumentType(context)
      val passedArgumentType = nestedReturnType ?: getArgumentType(parameter, argument, expectedParameterType, ivSubstitutions, context)

      if (!expectedParameterType.isUnknown
          && (hasGenericsOrIVs(expectedParameterType, context) || hasGenericsOrIVs(passedArgumentType, context))
      ) {
        val expectedParamTypeSelfIV = PyTypeChecker.substitute(expectedParameterType, ivSubstitutions, context)
        val passedArgumentTypeIV = PyTypeChecker.substitute(passedArgumentType, ivSubstitutions, context)
        // semantics: Actual <: TV
        builder.addConstraint(expectedParamTypeSelfIV, passedArgumentTypeIV, PyVariance.CONTRAVARIANT, ConstraintPriority.MEDIUM)
      }
    }

    // return type
    return NestedCsp(cspSubstitutions, PyTypeChecker.substitute(declaredReturn, ivSubstitutions, context))
  }

  /** Adds inference variables only when no enclosing scope already binds a type parameter. */
  private fun <T : PyTypeVarType> addInferenceVariables(
    typeVars: Iterable<T>,
    si: SubstitutionsIdentifier,
    builder: CspBuilder,
    context: TypeEvalContext
  ): Map<T, PyInferenceVariable> {
    val result = LinkedHashMap<T, PyInferenceVariable>()
    for (typeVar in typeVars) {
      if (!isBound(typeVar, si, context)) {
        result[typeVar] = builder.addInferenceVariable(typeVar, si)
      }
    }
    return result
  }

  private fun isBound(typeVar: PyTypeParameterType, si: SubstitutionsIdentifier, context: TypeEvalContext): Boolean {
    val scopeOwner = typeVar.scopeOwner ?: return false
    if (!PsiTreeUtil.isAncestor(scopeOwner, si.expression, false)) return false
    return !opensScope(typeVar, si, scopeOwner, context)
  }

  private fun opensScope(
    typeVar: PyTypeParameterType,
    si: SubstitutionsIdentifier,
    scopeOwner: PsiElement,
    context: TypeEvalContext,
  ): Boolean {
    val callSite = si.expression as? PyCallExpression ?: return true
    val callableType = si.callableType ?: return false
    if (scopeOwner == callableType.callable) return true

    val callee = callSite.callee ?: return false
    val calleeType = context.getType(callee)
    if ((calleeType as? PyInstantiableType<*>)?.isDefinition == true) return true

    val qualifier = (callee as? PyReferenceExpression)?.qualifier
    if (qualifier == null) return false
    val receiverType = context.getType(qualifier)
    val receiverClassType = (receiverType as? PySelfType)?.scopeClassType ?: receiverType
    if ((receiverClassType as? PyInstantiableType<*>)?.isDefinition == true) return true

    if (receiverType is PySelfType && receiverType.scopeOwner == scopeOwner) return false
    return receiverClassType?.collectGenerics(context)?.typeVars?.contains(typeVar) != true
  }

  fun hasGenericsOrIVs(type: PyType?, context: TypeEvalContext): Boolean {
    if (type is PyInferenceVariable) return true
    if (type is PyTypeParameterType) return true
    if (type is PyClassType && type.typeArguments.filterIsInstance<PyInferenceVariable>().isNotEmpty()) return true
    if (type.hasGenerics(context)) return true
    return false
  }

  private fun getArgumentType(
    parameter: PyCallableParameter,
    argument: PyExpression,
    paramType: PyType?,
    substitutions: GenericSubstitutions,
    context: TypeEvalContext,
  ): PyType? {
    val promotedToLiteral = promoteToLiteral(argument, paramType, context, substitutions)
    val actualArgType = promotedToLiteral.takeIf { !it.isUnknown } ?: context.getType(argument)
    val argTypeSelfInstantiated = if (parameter.isSelf && actualArgType is PyClassLikeType && actualArgType.isDefinition)
      actualArgType.toInstance()
    else
      actualArgType
    val normalizedType = normalizeType(argTypeSelfInstantiated, context)
    return normalizedType
  }

  private fun ensureBoundsAndConstraints(
    builder: CspBuilder,
    tv: PyTypeParameterType,
    iv: PyInferenceVariable,
    ivGenericSubstitutions: GenericSubstitutions,
    context: TypeEvalContext
  ) {
    if (tv !is PyTypeVarType) return

    // bounds
    if (tv.bound != null && !tv.bound.isAnyOrUnknown) {
      val typeVarBoundIV = PyTypeChecker.substitute(tv.bound, ivGenericSubstitutions, context)
      // semantics: TV <: Bound
      builder.addConstraint(iv, typeVarBoundIV, PyVariance.COVARIANT, ConstraintPriority.HIGH, false)
    }
    else if (tv.getConstraints().isNotEmpty()) {
      // Note: The Python type variable constraint(s) cannot be fully modeled without a specific CSP constraint that would model a strict logical OR.
      // A logical OR does unfortunately come with a performance impact since it makes backtracking during the solving process inevitable.
      // As a solution, Python type variable constraints will be modeled using an approximation that ensures that the type variable is both
      // (1) a subtype of the given constraints and (2) a supertype of the given constraints. The former is done modeling the tv-constraints
      // as a union type, and the latter is done modeling the tv-constraints as an intersection type.
      // Only at the very end, during instantiation, an actual set of remaining tv-constraints is chosen.
      // Note that both of these bounds are necessary to ensure that the TV will be instantiated as exactly one of the given tv-constraints
      // and not as a subtype of one of the given tv-constraints.
      val constraintsIV = tv.getConstraints().map { PyTypeChecker.substitute(it, ivGenericSubstitutions, context) }
      val intersectionOfConstraints = PyIntersectionType.intersectionOrTop(constraintsIV)
      val unionOfConstraints = PyUnionType.unionOrUnknown(constraintsIV)
      // semantics: TV approximates CV_1 ⊕ CV_2 ⊕ ... ⊕ CV_n by
      // CV_1 & CV_2 & ... & CV_n <: TV <: CV_1 | CV_2 | ... | CV_n
      builder.addConstraint(iv, intersectionOfConstraints, PyVariance.CONTRAVARIANT, ConstraintPriority.HIGH, false)
      builder.addConstraint(iv, unionOfConstraints, PyVariance.COVARIANT, ConstraintPriority.HIGH, false)
    }
  }

  fun findChildCsp(expression: PyExpression?) : PyExpression? {
    when (expression) {
      is PyParenthesizedExpression
        -> return findChildCsp(expression.containedExpression)
      is PyKeywordArgument
        -> return findChildCsp(expression.valueExpression)
      else
        -> return expression
    }
  }

  fun findParentCsp(expression: PsiElement) : PsiElement? {
    val parent = expression.parent
    when (parent) {
      is PyCallExpression -> {
        when (expression) {
          is PyArgumentList,
          is PyKeywordArgument
            -> return parent
          else
            -> return null
        }
      }
      is PyArgumentList,
      is PyKeywordArgument,
      is PyParenthesizedExpression
        -> return findParentCsp(parent)
      else if (isCsp(parent))
        -> return parent
      else
        -> return null
    }
  }

  fun isTopCsp(expression: PyExpression) : Boolean {
    return expression == getTopCsp(SubstitutionsIdentifier(expression))?.expression
  }

  fun getTopCsp(si: SubstitutionsIdentifier) : SubstitutionsIdentifier? {
    var top: PyExpression? = null
    var cursor: PyExpression = si.expression
    while (isCsp(cursor)) {
      top = cursor
      val parent = findParentCsp(cursor)
      cursor = parent as? PyExpression ?: break
    }
    if (top == null) {
      return null
    }
    if (top == si.expression && top !is PyCallExpression) {
      return si
    }
    return SubstitutionsIdentifier(top)
  }

  private fun isCsp(expression: PsiElement?): Boolean {
    when (expression) {
      is PyCallExpression,
      is PyDecoratorList,
      is PyListLiteralExpression,
      is PySetLiteralExpression,
      is PyTupleExpression,
        -> {
        return true
      }
    }
    return false
  }
}

@ApiStatus.Internal
class NotSupportedException : RuntimeException()

@ApiStatus.Internal
fun normalizeType(type: PyType?, context: TypeEvalContext): PyType? {
  var normalizedType = type
  if (type is PyClassType && !type.isParameterized) {
    // convert raw types to generic types
    // keep the type variables for the CSP to be computed
    normalizedType = PyTypeChecker.findGenericDefinitionType(type.pyClass, type.isDefinition, context) ?: type
  }
  if (type is PyTupleType && type.elementTypes.isEmpty()) {
    // treat this as `tuple[()]` and normalize it to `tuple[Never, ...]`
    normalizedType = PyTupleType.createHomogeneous(type.declarationElement, PyNeverType.NEVER)
  }
  return normalizedType
}

@ApiStatus.Internal
fun TypeEvalContext.getNarrowedType(element: PyExpression): PyType? {
  return PyLiteralType.getLiteralType (element, this) ?: this.getType(element)
}