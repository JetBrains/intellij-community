// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.types

import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.RecursionManager
import com.intellij.openapi.util.Ref
import com.intellij.openapi.util.component1
import com.intellij.openapi.util.component2
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import com.intellij.python.sdk.backend.languageLevel
import com.intellij.util.ArrayUtil
import com.intellij.util.containers.ContainerUtil
import com.intellij.xml.util.XmlStringUtil
import com.jetbrains.python.ProtectionLevel
import com.jetbrains.python.PyCustomType
import com.jetbrains.python.PyNames
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.codeInsight.PyCodeInsightCounters
import com.jetbrains.python.codeInsight.PyCodeInsightCounters.Counter
import com.jetbrains.python.codeInsight.stdlib.PyStdlibTypeProvider
import com.jetbrains.python.codeInsight.typing.ProtocolAndSubclassElements
import com.jetbrains.python.codeInsight.typing.PyTypingTypeProvider
import com.jetbrains.python.codeInsight.typing.getAllProtocolMembers
import com.jetbrains.python.codeInsight.typing.getProtocolChain
import com.jetbrains.python.codeInsight.typing.inspectProtocolSubclass
import com.jetbrains.python.codeInsight.typing.isProtocol
import com.jetbrains.python.documentation.PythonDocumentationProvider
import com.jetbrains.python.inspections.PyInspectionMessages
import com.jetbrains.python.inspections.PyInspectionMessages.ProblemMessage
import com.jetbrains.python.psi.AccessDirection
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyExpression
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyListLiteralExpression
import com.jetbrains.python.psi.PyNamedParameter
import com.jetbrains.python.psi.PyQualifiedNameOwner
import com.jetbrains.python.psi.PySequenceExpression
import com.jetbrains.python.psi.PyStarExpression
import com.jetbrains.python.psi.PyTargetExpression
import com.jetbrains.python.psi.PyTupleExpression
import com.jetbrains.python.psi.PyUtil
import com.jetbrains.python.psi.impl.ParamHelper
import com.jetbrains.python.psi.impl.PyBuiltinCache
import com.jetbrains.python.psi.impl.PyCallExpressionHelper
import com.jetbrains.python.psi.impl.PyCallExpressionHelper.getSpecialMethodCallType
import com.jetbrains.python.psi.impl.PyPsiUtils
import com.jetbrains.python.psi.impl.PyTargetExpressionImpl
import com.jetbrains.python.psi.impl.PyTypeProvider
import com.jetbrains.python.psi.resolve.PyResolveContext
import com.jetbrains.python.psi.resolve.pythonInterpreterIfReady
import com.jetbrains.python.psi.types.PyCallableParameterMapping.mapCallableParameters
import com.jetbrains.python.psi.types.PyInferredVarianceJudgment.getDeclaredOrInferredVariance
import com.jetbrains.python.psi.types.PyLiteralStringType.Companion.match
import com.jetbrains.python.psi.types.PyLiteralType.Companion.match
import com.jetbrains.python.psi.types.PyRecursiveTypeVisitor.PyTypeTraverser
import com.jetbrains.python.psi.types.PyTypeChecker.MAX_OVERLOAD_PARAMETER_COMBINATIONS
import com.jetbrains.python.psi.types.PyTypeChecker.convertToType
import com.jetbrains.python.psi.types.PyTypeChecker.expandTupleTypeParameters
import com.jetbrains.python.psi.types.PyTypeChecker.matchAnyMember
import com.jetbrains.python.psi.types.PyTypeChecker.matchImpl
import com.jetbrains.python.psi.types.PyTypeChecker.matchRigidTypeVar
import com.jetbrains.python.psi.types.PyTypeChecker.matchSingleCallableAgainstOverloads
import com.jetbrains.python.psi.types.PyTypeChecker.recordFrame
import com.jetbrains.python.psi.types.PyTypeChecker.recordFrameBool
import com.jetbrains.python.psi.types.PyTypeChecker.recordLeaf
import com.jetbrains.python.psi.types.PyTypeChecker.withoutRecording
import com.jetbrains.python.psi.types.PyTypeParameterMapping.Option.USE_DEFAULTS
import com.jetbrains.python.psi.types.PyTypeUtil.derefOrUnknown
import com.jetbrains.python.psi.types.PyTypeUtil.toStream
import com.jetbrains.python.pyi.PyiFile
import com.jetbrains.python.pyi.PyiUtil
import org.jetbrains.annotations.ApiStatus
import java.util.Collections
import java.util.Optional
import kotlin.contracts.ExperimentalContracts
import kotlin.contracts.contract
import kotlin.jvm.optionals.getOrDefault
import kotlin.jvm.optionals.getOrElse

/**
 * The subtype check of the Python type system, and the legacy solver of type variables.
 *
 * [match] decides whether one type is assignable to another. [PyTypeInferenceCspSolver] uses it too.
 *
 * The legacy solver is [unifyGenericCall] and the substitutions that [match] collects in [GenericSubstitutions].
 * [PyTypeInferenceCspFactory] falls back to it when the constraint solver does not apply or fails, and PY-89565 removes that fallback.
 */
object PyTypeChecker {

  private val MATCH_CACHE_KEY = TaintTrackingCache.CacheKey<CachedMatchResult>("typeMatch", TaintTrackingCache.ElementRetention.STRONG)

  /**
   * The largest number of parameter combinations that [matchSingleCallableAgainstOverloads] checks.
   * Above it, the check is [matchAnyMember] only.
   */
  private const val MAX_OVERLOAD_PARAMETER_COMBINATIONS = 24

  /**
   * The widest composite type that still gets a per-member breakdown. Past it, matching short-circuits and
   * records one summarizing reason. `0` means no bound.
   */
  @ApiStatus.Internal
  @JvmStatic
  fun maxBreakdownMembers(): Int = Registry.intValue("python.typing.composite.breakdown.max.members", 5)

  /**
   * See [matchUncached] for description.
   */
  @JvmStatic
  fun matchUncached(expected: PyType?, actual: PyType?, context: TypeEvalContext): Boolean {
    val substitutions = GenericSubstitutions()
    return match(expected, actual, MatchContext(context, substitutions, false)).getOrDefault(true)
  }

  /** Checks whether [actual] matches [expected] and caches the result when no other match is active. */
  @JvmStatic
  fun match(expected: PyType?, actual: PyType?, context: TypeEvalContext): Boolean {
    ProgressManager.checkCanceled()
    return match(expected, actual, MatchContext(context, GenericSubstitutions(), false, true)).getOrDefault(true)
  }

  /**
   * Checks whether a type `actual` can be placed where `expected` is expected.
   *
   *
   * For example `int` matches `object`, while `str` doesn't match `int`.
   * Work for builtin types, classes, tuples etc.
   *
   *
   * Whether it's unknown if `actual` match `expected` the method returns `true`.
   *
   * @param expected      expected type
   * @param actual        type to be matched against expected
   * @param context       type evaluation context
   * @param substitutions map of substitutions for `expected` type
   * @return `false` if `expected` and `actual` don't match, true otherwise
   * @implNote This behavior may be changed in future by replacing `boolean` with `Optional<Boolean>` and updating the clients.
   */
  @JvmStatic
  fun matchUncached(
    expected: PyType?,
    actual: PyType?,
    context: TypeEvalContext,
    substitutions: GenericSubstitutions,
  ): Boolean {
    return match(expected, actual, MatchContext(context, substitutions, false))
      .getOrDefault(true)
  }

  @JvmStatic
  fun match(
    expected: PyType?,
    actual: PyType?,
    context: TypeEvalContext,
    substitutions: GenericSubstitutions,
  ): Boolean {
    return match(expected, actual, MatchContext(context, substitutions, false, true))
      .getOrDefault(true)
  }

  /**
   * Re-runs the match between [expected] and [actual], collecting a structured breakdown of *why*
   * they do not match (see [PyTypeMismatchExplanation]).
   *
   * Returns `null` when the types actually match, or when the failing category has not been
   * instrumented (in which case the caller should fall back to a flat message). Collecting the
   * breakdown is comparatively expensive, so this is intentionally separate from [matchUncached]: callers
   * run it only once a type error is about to be reported.
   *
   * [substitutions], when provided, is copied so the re-run starts from the same pre-bound state as
   * the original match without perturbing it.
   */
  @JvmStatic
  @JvmOverloads
  @ApiStatus.Internal
  fun explainMismatch(
    expected: PyType?,
    actual: PyType?,
    context: TypeEvalContext,
    anchor: PsiElement? = null,
    substitutions: GenericSubstitutions? = null,
  ): PyTypeMismatchExplanation? {
    val (matchContext, collector) = explanationContext(context, anchor, substitutions)
    val matched = match(expected, actual, matchContext).getOrDefault(true)
    if (matched) return null
    val roots = collector.current
    return when (roots.size) {
      0 -> null
      1 -> roots.single()
      else -> PyTypeMismatchExplanation(
        PyPsiBundle.problemMessage("INSP.type.checker.type.not.assignable", codifiedType(matchContext, actual),
                                   codifiedType(matchContext, expected)),
        roots.toList(),
        PyMismatchStep.Combined,
      )
    }
  }

  /**
   * Explains why the type [parameterType] of a parameter does not accept [argumentType], a type that a caller can pass to it.
   * The breakdown names the parameter as the match of two parameter lists does: by [parameterName], or by [oneBasedIndex]
   * when the parameter has no name.
   *
   * Returns `null` when the types match. [substitutions] is copied, as in [explainMismatch].
   */
  @ApiStatus.Internal
  fun explainParameterMismatch(
    parameterName: String?,
    oneBasedIndex: Int?,
    parameterType: PyType?,
    argumentType: PyType?,
    context: TypeEvalContext,
    anchor: PsiElement?,
    substitutions: GenericSubstitutions?,
  ): PyTypeMismatchExplanation? {
    val (matchContext, collector) = explanationContext(context, anchor, substitutions)
    val matched = recordFrame(matchContext, { parameterTypeIncompatible(parameterName) }, {
      PyMismatchStep.ContravariantParameter(parameterName, oneBasedIndex,
                                            codifiedContravariantType(matchContext, argumentType),
                                            codifiedContravariantType(matchContext, parameterType))
    }) {
      match(parameterType, argumentType, matchContext)
    }
    if (matched.getOrDefault(true)) return null
    return collector.current.singleOrNull()
  }

  private fun explanationContext(
    context: TypeEvalContext,
    anchor: PsiElement?,
    substitutions: GenericSubstitutions?,
  ): Pair<MatchContext, DiagnosticsCollector> {
    val baseSubstitutions = substitutions?.addToCopy(null, null, null) ?: GenericSubstitutions()
    val collector = DiagnosticsCollector()
    val matchContext = MatchContext(context, baseSubstitutions, false)
    matchContext.diagnostics = collector
    matchContext.anchor = anchor
    return matchContext to collector
  }

  private fun parameterTypeIncompatible(parameterName: String?): ProblemMessage =
    if (parameterName != null) PyPsiBundle.problemMessage("INSP.type.checker.breakdown.parameter.type.incompatible.named", parameterName)
    else PyPsiBundle.problemMessage("INSP.type.checker.breakdown.parameter.type.incompatible")

  /**
   * Runs [body] and, only while a breakdown is being collected, records a node carrying [message]
   * whenever [body] reports a mismatch. The node's children are whatever nested frames [body]
   * recorded, so the resulting tree follows exactly the path that explains the failure; successful
   * or abandoned branches discard their buffer and leave no trace.
   *
   * Inlined so there is genuinely no allocation when diagnostics are off (the common case).
   */
  private inline fun recordFrame(
    context: MatchContext,
    message: () -> ProblemMessage,
    step: () -> PyMismatchStep? = { null },
    body: () -> Optional<Boolean>,
  ): Optional<Boolean> {
    val collector = context.diagnostics ?: return body()
    val parent = collector.current
    val child = mutableListOf<PyTypeMismatchExplanation>()
    collector.current = child
    val result: Optional<Boolean>
    try {
      result = body()
    }
    finally {
      collector.current = parent
    }
    if (result.orElse(true) == false) {
      parent.add(PyTypeMismatchExplanation(message(), child.toList(), step()))
    }
    return result
  }

  /** [recordFrame] for the many helpers that return a plain [Boolean]. */
  private inline fun recordFrameBool(
    context: MatchContext,
    message: () -> ProblemMessage,
    step: () -> PyMismatchStep? = { null },
    body: () -> Boolean,
  ): Boolean {
    val collector = context.diagnostics ?: return body()
    val (result, child) = collectInto(collector, body)
    if (!result) {
      collector.current.add(PyTypeMismatchExplanation(message(), child, step()))
    }
    return result
  }

  /**
   * Runs [body] with recording diverted to a fresh buffer, and returns its result with what it recorded.
   *
   * This lets a branch that explores several candidates choose the shape of its breakdown after the walk, so
   * no candidate is matched a second time just to record it. [recordFrameBool] and [withoutRecording] are the
   * two degenerate cases: attach the buffer to the parent, or drop it.
   */
  private inline fun <T> collectInto(
    collector: DiagnosticsCollector,
    body: () -> T,
  ): Pair<T, List<PyTypeMismatchExplanation>> {
    val parent = collector.current
    val child = mutableListOf<PyTypeMismatchExplanation>()
    collector.current = child
    try {
      return body() to child.toList()
    }
    finally {
      collector.current = parent
    }
  }

  /** Records a terminal reason (no children) at the current frame, if a breakdown is being collected. */
  private inline fun recordLeaf(context: MatchContext, step: () -> PyMismatchStep? = { null }, message: () -> ProblemMessage) {
    val collector = context.diagnostics ?: return
    collector.current.add(PyTypeMismatchExplanation(message(), emptyList(), step()))
  }

  /**
   * Runs [body] with recording diverted to a throwaway buffer, so nested matches leave no nodes.
   * Used when a branch explores many candidates (e.g. union members) and we want to emit a single
   * summarizing reason instead of one node per dead-end candidate.
   */
  private inline fun <T> withoutRecording(context: MatchContext, body: () -> T): T {
    val collector = context.diagnostics ?: return body()
    return collectInto(collector, body).first
  }

  /** Runs [body] with normal short-circuiting and without creating nested explanations. */
  private inline fun <T> withoutDiagnostics(context: MatchContext, body: () -> T): T {
    val collector = context.diagnostics ?: return body()
    context.diagnostics = null
    try {
      return body()
    }
    finally {
      context.diagnostics = collector
    }
  }

  /**
   * Renders [type] as a [PyInspectionMessages.CodifiedParam] for a breakdown message: the description is the plain
   * type name (so [PyTypeMismatchExplanation.message]'s description stays the same text the Problems view would show),
   * and the tooltip is the same type with highlighted, clickable class links — resolved against [MatchContext.anchor].
   * When no anchor is available (a programmatic [explainMismatch] call), the tooltip falls back to a plain `<code>` span.
   */
  private fun codifiedType(context: MatchContext, type: PyType?): PyInspectionMessages.CodifiedParam {
    val anchor = context.anchor
    if (anchor != null) {
      return PyInspectionMessages.CodifiedParam.ofType(type, anchor, context.context)
    }
    val name = PythonDocumentationProvider.getTypeName(type, context.context)
    return PyInspectionMessages.CodifiedParam(name, "<code>" + XmlStringUtil.escapeString(name) + "</code>")
  }

  /**
   * The covariant read-only supertype the user could annotate a target with to sidestep an invariant-container
   * mismatch: `list` -> `Sequence`, `set` -> `AbstractSet`, `dict` -> `Mapping`. Null for any other owner, so the
   * renderer only offers the hint where it is genuinely useful and correct. `Mapping` is invariant in its key type,
   * so it is offered only for the value type argument ([typeArgIndex] 1) of a `dict`.
   */
  private fun readOnlyAlternativeFor(ownerClass: PyClass, typeArgIndex: Int): String? = when (ownerClass.qualifiedName) {
    "builtins.list" -> "Sequence"
    "builtins.set" -> "AbstractSet"
    "builtins.dict" -> if (typeArgIndex == 1) "Mapping" else null
    else -> null
  }

  /** The plain-text leaf message for a TypedDict key mismatch (the description; prose is built from the step). */
  private fun typedDictKeyMessage(mismatch: PyTypedDictType.TypedDictKeyMismatch): ProblemMessage {
    val key = mismatch.key
    val bundleKey = when (mismatch.problem) {
      TypedDictKeyProblem.MISSING -> "INSP.type.checker.breakdown.typed.dict.key.missing"
      TypedDictKeyProblem.VALUE_TYPE -> "INSP.type.checker.breakdown.typed.dict.key.type"
      TypedDictKeyProblem.READONLY -> "INSP.type.checker.breakdown.typed.dict.key.readonly"
      TypedDictKeyProblem.REQUIRED -> "INSP.type.checker.breakdown.typed.dict.key.required"
    }
    return PyPsiBundle.problemMessage(bundleKey, key)
  }

  /** The structured prose step for a TypedDict key mismatch, or null when the expected side isn't a TypedDict. */
  private fun typedDictStep(
    context: MatchContext,
    expected: PyType?,
    mismatch: PyTypedDictType.TypedDictKeyMismatch?,
  ): PyMismatchStep? {
    if (expected !is PyTypedDictType || mismatch == null) return null
    val actualValue = mismatch.actualValue?.let { codifiedType(context, it) }
    val expectedValue = mismatch.expectedValue?.let { codifiedType(context, it) }
    return PyMismatchStep.TypedDictKey(codifiedType(context, expected), mismatch.key, mismatch.problem, actualValue, expectedValue)
  }

  /**
   * The type span for the contravariant line, pre-rendered so the sentence's words stay outside the code block:
   * a protocol reads "protocol `X`" (only `X` in a code span, keeping its link), everything else reads "`X`". The
   * "protocol" marker matters because otherwise two differently-named protocols look like unrelated,
   * arbitrarily-incompatible names. The result already carries its own `<code>` span, so the contravariant
   * templates embed it without backticks.
   */
  private fun codifiedContravariantType(context: MatchContext, type: PyType?): PyInspectionMessages.CodifiedParam {
    val base = codifiedType(context, type)
    val key = if ((type as? PyClassLikeType)?.isProtocol(context.context) == true)
      "INSP.type.checker.prose.protocol.type"
    else
      "INSP.type.checker.prose.plain.type"
    val wrapped = PyPsiBundle.problemMessage(key, base)
    return PyInspectionMessages.CodifiedParam(wrapped.description, PyInspectionMessages.tooltipFragment(wrapped))
  }

  /**
   * Records a single "not assignable" leaf for a failed overload match (when [matched] is `false`) and
   * returns [matched] unchanged, so the overload branches stay one-liners.
   */
  private fun recordOverloadLeaf(context: MatchContext, expected: PyType?, actual: PyType?, matched: Boolean): Boolean {
    if (!matched) {
      recordLeaf(context, { PyMismatchStep.Nominal(codifiedType(context, actual), codifiedType(context, expected)) }) {
        PyPsiBundle.problemMessage("INSP.type.checker.type.not.assignable", codifiedType(context, actual), codifiedType(context, expected))
      }
    }
    return matched
  }

  /**
   * Best-effort reason a protocol member didn't match, used as the breakdown node above the type leaf.
   * The name of the protocol member links to [subclassMember], the member that this frame checks.
   */
  private fun protocolMemberFailureMessage(
    protocolMember: PyTypeMember,
    subclassMember: PyTypeMember,
    candidates: List<PyTypeMember>,
    context: TypeEvalContext,
  ): ProblemMessage {
    val name: Any? = protocolMember.name?.let { memberReference(subclassMember, it) ?: it }
    val candidate = candidates.singleOrNull()
    if (candidate != null) {
      if (PyTypeUtil.isSettable(protocolMember, context) && !PyTypeUtil.isSettable(candidate, context)) {
        return PyPsiBundle.problemMessage("INSP.type.checker.breakdown.member.not.writable", name)
      }
      if (protocolMember.isClassVar != candidate.isClassVar) {
        return PyPsiBundle.problemMessage("INSP.type.checker.breakdown.member.classvar.mismatch", name)
      }
    }
    return PyPsiBundle.problemMessage("INSP.type.checker.breakdown.member.incompatible", name)
  }

  /** [name] as a link to the declaration of [member], or null when the declaration has no qualified name. */
  private fun memberReference(member: PyTypeMember, name: String): PyInspectionMessages.CodifiedParam? =
    (member.element as? PyQualifiedNameOwner)?.let { PyInspectionMessages.CodifiedParam.ofReference(it, name) }

  private fun match(expected: PyType?, actual: PyType?, context: MatchContext): Optional<Boolean> {
    PyCodeInsightCounters.inc(Counter.MATCH_STEPS)
    val substitutions = context.mySubstitutions.cacheSnapshot(KeyImpl)
    val question = MatchQuestion(expected, actual, substitutions, context.reversedSubstitutions, context.tracksBoundSides)
    val recursionFallback = CachedMatchResult(Optional.of(true), substitutions)
    ProgressManager.checkCanceled()
    PyAnyType.validate(expected)
    PyAnyType.validate(actual)

    val computation = Computable {
      val result = matchImpl(expected, actual, context)
      CachedMatchResult(result, context.mySubstitutions.cacheSnapshot(KeyImpl))
    }
    val cachedResult = if (context.doCache) {
      context.context.cacheReturn(MATCH_CACHE_KEY, question, recursionFallback, computation)
    }
    else {
      context.context.guardRecursion(MATCH_CACHE_KEY, question, recursionFallback, computation)
    }

    context.mySubstitutions.restoreCacheSnapshot(cachedResult.substitutions, KeyImpl)
    return cachedResult.result
  }

  private data class MatchQuestion(
    val expected: PyType?,
    val actual: PyType?,
    val substitutions: GenericSubstitutions.CacheSnapshot,
    val reversedSubstitutions: Boolean,
    val tracksBoundSides: Boolean,
  )

  private data class CachedMatchResult(
    val result: Optional<Boolean>,
    val substitutions: GenericSubstitutions.CacheSnapshot,
  )

  /**
   * Perform type matching.
   *
   *
   * Implementation details:
   *
   *  * The method mutates `context.substitutions` map adding new entries into it
   *  * The order of match subroutine calls is important
   *  * The method may recursively call itself
   *
   */
  private fun matchImpl(expected: PyType?, actual: PyType?, context: MatchContext): Optional<Boolean> {
    if (expected == actual) {
      return Optional.of(true)
    }

    val extensionResult = PyTypeCheckerExtension.EP_NAME.computeSafeIfAny {
      it.match(expected, actual, context.context, context.mySubstitutions).takeIf { result -> result.isPresent }
    }
    if (extensionResult != null) {
      return extensionResult
    }

    if (expected is PyTypeFormType) {
      return Optional.of(match(expected, actual, context))
    }

    if (expected is PyClassType) {
      val match = matchObject(expected, actual)
      if (match.isPresent) {
        return match
      }
    }

    // `PyTopType` is the top type `object`: every type is assignable to it, just like `matchObject` accepts
    // any `actual` when `expected` is the `object` class.
    if (expected is PyTopType) {
      return Optional.of(true)
    }

    if (actual is PyNarrowedType && expected is PyNarrowedType) {
      return match(expected, actual, context)
    }

    if (actual is PyTypeVarType && actual in context.mySubstitutions.getRigidTypeVars(KeyImpl)) {
      return Optional.of(matchRigidTypeVar(expected, actual, context))
    }

    if (actual is PyTypeVarTupleType && context.reversedSubstitutions) {
      return Optional.of(match(actual, expected, context))
    }

    if (expected is PyPositionalVariadicType) {
      return Optional.of(match(expected, actual, context))
    }

    if (actual is PyTypeVarType && context.reversedSubstitutions) {
      return Optional.of(match(actual, expected, context))
    }

    if (expected is PyTypeVarType && expected in context.mySubstitutions.getRigidTypeVars(KeyImpl)) {
      return Optional.of(matchRigidExpectedTypeVar(expected, actual, context))
    }

    if (expected is PyTypeVarType) {
      return Optional.of(match(expected, actual, context))
    }

    if (expected is PySelfType) {
      return Optional.of(match(expected, actual, context))
    }

    if (actual is PySelfType && context.reversedSubstitutions) {
      return Optional.of(match(actual, expected, context))
    }

    if (actual is PyParamSpecType && context.reversedSubstitutions) {
      return Optional.of(match(actual, expected, context))
    }

    if (expected is PyParamSpecType) {
      return Optional.of(match(expected, actual, context))
    }

    if (expected is PyConcatenateType) {
      return Optional.of(match(expected, actual, context))
    }

    if (expected.isAnyOrUnknown || actual.containsAny(context = context.context)) {
      return Optional.of(true)
    }

    if (expected is PyCallableParameterListType) {
      return Optional.of(match(expected, actual, context))
    }

    if (actual is PyNeverType) {
      return Optional.of(true)
    }

    if (expected is PyNeverType) {
      return Optional.of(false)
    }

    // Composite types (PY-91327). The six branches below look alike but differ per branch:
    //
    //   branch                         quantifier   breakdown
    //   actual is PyUnionType          strict flag  per failing member
    //   expected is PyUnionType        any          one summary frame
    //   actual is PyUnsafeUnionType    any          none
    //   expected is PyUnsafeUnionType  any          one summary frame
    //   expected is PyIntersectionType all          per failing member
    //   actual is PyIntersectionType   any          one summary frame
    //
    // Unions match actual-first, intersections expected-first, because the `all` quantifier must be the outer
    // check for a composite-vs-composite match to distribute. It sits on the actual side of a union and the
    // expected side of an intersection, so `A & B <: C & D` unfolds as
    // `(A <: C or B <: C) and (A <: D or B <: D)`.
    //
    // Both sides are walked, so composite-vs-composite costs |actual| x |expected|; [maxBreakdownMembers]
    // caps the per-member detail.

    if (actual is PyUnionType) {
      return Optional.of(match(expected, actual, context))
    }

    if (expected is PyUnionType) {
      return Optional.of(match(expected, actual, context))
    }

    if (actual is PyUnsafeUnionType) {
      return Optional.of(match(expected, actual, context))
    }

    if (expected is PyUnsafeUnionType) {
      return Optional.of(match(expected, actual, context))
    }

    if (expected is PyIntersectionType) {
      return Optional.of(match(expected, actual, context))
    }

    if (actual is PyIntersectionType) {
      return Optional.of(match(expected, actual, context))
    }

    if (actual is PyCustomType) {
      return Optional.of(match(expected, actual, context))
    }

    // `TypeGuard[T]` and `TypeIs[T]` are assignable to `bool`, but `bool` is not assignable to them.
    if (expected is PyNarrowedType) {
      recordLeaf(context, { PyMismatchStep.Nominal(codifiedType(context, actual), codifiedType(context, expected)) }) {
        PyPsiBundle.problemMessage("INSP.type.checker.type.not.assignable", codifiedType(context, actual), codifiedType(context, expected))
      }
      return Optional.of(false)
    }

    if (expected is PyClassType && actual is PyClassType) {
      val collector = context.diagnostics
      val reasonsBefore = collector?.current?.size ?: 0
      val match = match(expected, actual, context)
      if (match.isPresent) {
        // Several class-vs-class sub-branches (e.g. an outright incompatible pair like `bytes`/`int`)
        // decide `false` without recording a reason, unlike the protocol/TypedDict/type-argument paths.
        // Add the universal leaf only when nothing was recorded, so breakdowns never lose a member.
        if (collector != null && !match.get() && collector.current.size == reasonsBefore) {
          recordLeaf(context, { PyMismatchStep.Nominal(codifiedType(context, actual), codifiedType(context, expected)) }) {
            PyPsiBundle.problemMessage("INSP.type.checker.type.not.assignable", codifiedType(context, actual), codifiedType(context, expected))
          }
        }
        return match
      }
    }

    if (actual is PyStructuralType && actual.isInferredFromUsages) {
      return Optional.of(true)
    }

    if (expected is PyStructuralType) {
      return Optional.of(match(expected, actual, context.context))
    }

    if (actual is PyStructuralType && expected is PyClassType) {
      val expectedAttributes = expected.getMemberNames(true, context.context)
      return Optional.of(expectedAttributes.containsAll(actual.attributeNames))
    }

    if (actual is PyCallableType && expected is PyCallableType) {
      val match = if (actual is PyClassType && actual.isDefinition && expected !is PyClassLikeType) {
        matchClassAsCallable(expected, actual, context)
      }
      else {
        match(expected, actual, context)
      }
      if (match.isPresent) return match
    }

    if (expected is PyModuleType) {
      return Optional.of(actual is PyModuleType && expected.module === actual.module)
    }

    if (expected is PyClassType && actual is PyModuleType) {
      if (expected.isProtocol(context.context)) {
        return Optional.of(match(expected, actual, context))
      }
      return match(expected, actual.moduleClassType ?: PyAnyType.unknown, context)
    }

    // For assignability, an overload is the intersection of its items: the expected side needs `all` items,
    // the actual side needs `any` item. A callable class or protocol first gives its `__call__` type.
    // Each branch discards the per-item dead-ends ([withoutRecording]) and records a single summarizing leaf instead.
    if (expected is PyOverloadType) {
      val matched = withoutRecording(context) {
        if (actual is PyClassLikeType && actual.isCallable) {
          matchOverloadWithCallable(expected, actual, context, true)
        }
        else {
          // An actual overload can match an item with any of its own items, so the choice is arbitrary.
          matchAllMembers(expected, expected.items, actual, if (actual is PyOverloadType) context.withoutBoundSides() else context)
        }
      }
      return Optional.of(recordOverloadLeaf(context, expected, actual, matched))
    }

    if (actual is PyOverloadType) {
      if (expected is PyClassLikeType) {
        val protocolMembers = expected.protocolMembersBesideCall(context.context)
        if (protocolMembers != null && !matchFunctionAttributes(expected, protocolMembers, actual, context)) {
          return Optional.of(false)
        }
      }
      val matched = withoutRecording(context) {
        when {
          expected is PyClassLikeType && expected.isCallable -> matchOverloadWithCallable(actual, expected, context, false)
          expected is PyCallableType && expected !is PyClassLikeType -> matchSingleCallableAgainstOverloads(expected, actual, context)
          else -> matchAnyMember(expected, actual, actual.items, context, onCopy = true)
        }
      }
      return Optional.of(recordOverloadLeaf(context, expected, actual, matched))
    }

    val numericMatch = !PyNumericTowerUtil.isEnabled && matchNumericTypes(expected, actual)
    if (!numericMatch) {
      // Universal terminal reason: every plain class / numeric mismatch funnels through here.
      recordLeaf(context, { PyMismatchStep.Nominal(codifiedType(context, actual), codifiedType(context, expected)) }) {
        PyPsiBundle.problemMessage("INSP.type.checker.type.not.assignable", codifiedType(context, actual), codifiedType(context, expected))
      }
    }
    return Optional.of(numericMatch)
  }

  /**
   * Matches with the first of [candidates] that [matches] accepts, and keeps its substitutions.
   * Each candidate is tried on a copy, so that a failed candidate leaves no trace in [context].
   * When more than one candidate matches, the choice is arbitrary, so the substitutions do not keep their bound sides.
   */
  private fun <T> matchFirstCandidate(candidates: Iterable<T>, context: MatchContext, matches: (T, MatchContext) -> Boolean): Boolean {
    var firstMatch: Pair<T, GenericSubstitutions>? = null
    for (candidate in candidates) {
      val substitutions = context.mySubstitutions.copy(KeyImpl)
      if (!matches(candidate, context.withSubstitutions(substitutions))) continue
      val first = firstMatch
      if (first == null) {
        firstMatch = candidate to substitutions
        continue
      }
      return matchOnCopy(context.withoutBoundSides()) { Optional.of(matches(first.first, it)) } == Optional.of(true)
    }
    val (_, firstSubstitutions) = firstMatch ?: return false
    context.mySubstitutions.replaceWith(firstSubstitutions, KeyImpl)
    return true
  }

  private fun match(
    expectedNarrowedType: PyNarrowedType,
    actualNarrowedType: PyNarrowedType,
    context: MatchContext,
  ): Optional<Boolean> {
    // The negation of a narrowed type is a plain `bool`.
    if (expectedNarrowedType.typeIs != actualNarrowedType.typeIs || expectedNarrowedType.negated != actualNarrowedType.negated) {
      recordLeaf(context, { PyMismatchStep.Nominal(codifiedType(context, actualNarrowedType), codifiedType(context, expectedNarrowedType)) }) {
        PyPsiBundle.problemMessage("INSP.type.checker.type.not.assignable",
                                   codifiedType(context, actualNarrowedType), codifiedType(context, expectedNarrowedType))
      }
      return Optional.of(false)
    }
    val expectedTarget = expectedNarrowedType.narrowedType
    val actualTarget = actualNarrowedType.narrowedType
    if (!expectedNarrowedType.typeIs) {
      return Optional.of(recordTypeArgumentFrame(context, 0, null, null, expectedTarget, actualTarget) {
        match(expectedTarget, actualTarget, context).getOrElse { false }
      })
    }
    return Optional.of(matchInvariant(
      expectedTarget, actualTarget, context,
      inFrame = { body -> recordTypeArgumentFrame(context, 0, null, null, expectedTarget, actualTarget, body) },
    ) {
      val typeIs = PyInspectionMessages.CodifiedParam("TypeIs", "<code>TypeIs</code>")
      recordLeaf(context, {
        PyMismatchStep.Invariant("T", typeIs, codifiedType(context, actualTarget), codifiedType(context, expectedTarget))
      }) {
        PyPsiBundle.problemMessage("INSP.type.checker.breakdown.type.argument.invariant",
                                   "T", typeIs, codifiedType(context, actualTarget), codifiedType(context, expectedTarget))
      }
    })
  }

  private fun match(expected: PyTypeFormType, actual: PyType?, context: MatchContext): Boolean {
    if (actual == null) {
      return true
    }
    val representedActual = PyTypeFormType.representedTypeOf(actual)
    if (representedActual == null) {
      // `actual` does not denote a type expression; only an unknown type may still match.
      return actual.isAnyOrUnknown || actual.containsAny(context = context.context)
    }
    return match(expected.representedType, representedActual, context).getOrDefault(true)
  }

  /**
   * Check whether `expected` is Python *object* or *type*.
   *
   *
   * {@see PyTypeChecker#match(PyType, PyType, TypeEvalContext, Map)}
   */
  private fun matchObject(expected: PyClassType, actual: PyType?): Optional<Boolean> {
    if (ArrayUtil.contains(expected.name, PyNames.OBJECT, PyNames.TYPE)) {
      val builtinCache = PyBuiltinCache.getInstance(expected.pyClass)
      if (expected == builtinCache.objectType) {
        return Optional.of(true)
      }
      if (expected == builtinCache.typeType &&
          actual is PyInstantiableType<*> && actual.isDefinition
      ) {
        return Optional.of(true)
      }
    }
    return Optional.empty()
  }

  /**
   * Matches [actual], a rigid type variable (see [rigidSubstitutions]).
   * A type variable that the match solves takes [actual] as its substitution, and a union matches when one of its members matches.
   * Otherwise, the bound or the constraints of [actual] must match [expected].
   */
  private fun matchRigidTypeVar(expected: PyType?, actual: PyTypeVarType, context: MatchContext): Boolean {
    if (expected.isAnyOrUnknown) return true
    if (expected is PyTypeVarType) {
      return expected !in context.mySubstitutions.getRigidTypeVars(KeyImpl) && match(expected, actual, context)
    }
    if (expected is PyUnionType &&
        withoutDiagnostics(context) { matchOnCopy(context) { Optional.of(match(expected, actual, it)) } }.get()) {
      return true
    }
    val upperBound = upperBound(actual) ?: return true
    return match(expected, upperBound, context).getOrDefault(true)
  }

  /**
   * Matches [actual] with [expected], a rigid type variable (see [rigidSubstitutions]) other than [actual].
   * Only an unknown type, `Never`, a union of matching members, and a type parameter that the match does not fix match it.
   * A rigid type variable in [actual] went to [matchRigidTypeVar] before.
   */
  private fun matchRigidExpectedTypeVar(expected: PyType, actual: PyType?, context: MatchContext): Boolean {
    return when {
      actual.isAnyOrUnknown || actual is PyNeverType || actual is PyTypeParameterType -> true
      actual is PyUnionType -> match(expected, actual, context)
      else -> false
    }
  }

  /**
   * The bound or the constraints of [typeVar], or `object` when it has neither.
   * It is the class object of that type when [typeVar] is a definition.
   */
  private fun upperBound(typeVar: PyTypeVarType): PyType? {
    val bound = typeVar.effectiveBound
    val upperBound = if (bound.isUnknown) {
      val anchor = typeVar.scopeOwner ?: typeVar.declarationElement ?: return null
      PyBuiltinCache.getInstance(anchor).objectType ?: return null
    }
    else bound
    return if (typeVar.isDefinition) convertToClass(upperBound) else upperBound
  }

  /**
   * Match `actual` versus [PyTypeVarType] expected.
   *
   *
   * The method mutates `context.substitutions` map adding new entries into it
   */
  private fun match(expected: PyTypeVarType, actual: PyType?, context: MatchContext): Boolean {
    if (expected.isDefinition && actual is PyInstantiableType<*> && !actual.isDefinition) {
      return false
    }

    var substitutedRef = context.mySubstitutions.typeVars[expected]
    val defaultTypeRef = expected.defaultType
    if (defaultTypeRef != null) {
      val defaultType: PyType? = defaultTypeRef.get()
      // Skip default substitution
      if (defaultType != null && defaultType == Ref.deref(substitutedRef)) {
        substitutedRef = null
      }
    }
    var bound = expected.bound ?: PyAnyType.unknown
    var constraints = expected.constraints
    // Promote int in Type[TypeVar('T', int)] to Type[int] before checking that bounds match
    if (expected.isDefinition) {
      bound = convertToClass(bound)
      constraints = constraints.map { convertToClass(it) }
    }

    // Remove value-specific components from the actual type to make it safe to propagate
    var safeActual = if (constraints.isEmpty() && bound is PyLiteralStringType) actual else replaceLiteralStringWithStr(actual, context.context)
    safeActual = PyNumericTowerUtil.enrich(safeActual)

    var newBoundSide = context.boundSide
    if (substitutedRef != null) {
      val substitution = substitutedRef.get()
      if (expected == safeActual || expected == substitution) {
        return true
      }

      val matchHelper = MyMatchHelper(expected, context)
      if (matchHelper.match(substitution, safeActual)) {
        return true
      }
      if (expected in context.mySubstitutions.getFrozenTypeVars(KeyImpl)) {
        return false
      }
      // A lower bound and an upper bound that are not compatible leave no solution, so widening would hide the error.
      val substitutionBoundSide = context.mySubstitutions.getTypeVarBoundSide(expected, KeyImpl)
      if (newBoundSide != null && substitutionBoundSide != null && newBoundSide != substitutionBoundSide) {
        return false
      }
      // A widened substitution keeps the part with no known side, so it gets no side either.
      if (substitutionBoundSide == null) {
        newBoundSide = null
      }
      if (!matchHelper.match(safeActual, substitution)) {
        safeActual = PyUnionType.unionOrUnknown(substitution, safeActual)
      }
    }

    var matchedConstraintIndex = -1
    if (constraints.isEmpty()) {
      val match = match(bound, safeActual, context)
      if (match.isPresent && !match.get()) {
        return false
      }
    }
    else {
      val finalSafeActual = safeActual
      matchedConstraintIndex =
        constraints.indexOfFirst { constraint -> match(constraint, finalSafeActual, context).getOrDefault(true) }
      if (matchedConstraintIndex == -1) {
        return false
      }
    }

    if (!safeActual.isUnknown) {
      val type = if (constraints.isEmpty())
        // temporary special casing to avoid Literal problems PY-90366
        if (isWidenBoundsCase(expected, context.context)) PyLiteralType.upcastLiteralToClass(safeActual)
        else safeActual
      else constraints[matchedConstraintIndex]
      if (!occursIn(expected, type, context.context)) {
        context.mySubstitutions.putTypeVar(expected, Ref(type), KeyImpl, boundSide = newBoundSide)
      }
    }
    else {
      val effectiveBound = expected.effectiveBound
      if (!effectiveBound.isUnknown) {
        context.mySubstitutions.putTypeVar(expected, Ref(PyUnionType.createWeakType(effectiveBound)), KeyImpl)
      }
    }

    return true
  }

  /**
   * Returns true if [type] is not [typeVar] itself but contains it, for example `T` in `list[T]`.
   * A binding of [typeVar] to such a type is cyclic, and a later match against it recurses endlessly.
   *
   * TODO: After [MatchContext.reversedSubstitutions] is obsolete (i.e., when CSP is the single instance to
   *       compute substitutions), re-visit this check and remove it if it is no longer needed.
   */
  private fun occursIn(typeVar: PyTypeVarType, type: PyType?, context: TypeEvalContext): Boolean {
    if (type == null || type == typeVar) {
      return false
    }
    val normalized = if (typeVar.isDefinition) typeVar.toInstance() else typeVar
    return normalized in type.collectGenerics(context).allTypeParameters
  }

  private fun match(expected: PySelfType, actual: PyType?, context: MatchContext): Boolean {
    if (actual.isAnyOrUnknown) return true
    val selfType = context.mySubstitutions.selfType
    if (selfType != null && selfType !is PySelfType) {
      val substitution = if (expected.isDefinition) selfType.toClass() else selfType.toInstance()
      return match(substitution, actual, context).getOrDefault(false)
    }
    if (actual !is PySelfType) {
      // A class with an `Any` or an unresolved base, such as `NotImplementedType`, matches `Self` as `matchClasses` matches it to a class.
      if (actual is PyClassType && actual.isDefinition == expected.isDefinition &&
          PyUtil.hasUnresolvedAncestors(actual.pyClass, context.context)) {
        return true
      }
      // A final class has no subclass, so `Self` in it denotes the class itself. A class with own type parameters
      // is excluded: `Self` then denotes the class with those parameters, which the bare scope type cannot express.
      return PyTypingTypeProvider.isFinalClass(expected.pyClass, context.context) &&
             !hasOwnTypeParameters(expected.pyClass, context.context) &&
             match(expected.scopeClassType, actual, context).getOrDefault(false)
    }
    return expected.isDefinition == actual.isDefinition &&
           match(expected.scopeClassType, actual.scopeClassType, context).getOrDefault(false)
  }

  /**
   * Returns true if and only if [cls] declares its own type parameters. A class that only specializes
   * a generic ancestor, for example `class C(list[int])`, declares none.
   */
  private fun hasOwnTypeParameters(cls: PyClass, context: TypeEvalContext): Boolean {
    return PyTypeProvider.EP_NAME.findFirstSafe { it.getGenericType(cls, context) != null } != null
  }

  private fun convertToClass(type: PyType?): PyType? {
    return type.toStream()
      .map { if (it is PyInstantiableType<*>) it.toClass() else it }
      .collect(PyTypeUtil.toUnion(type))
  }

  private fun match(expected: PyPositionalVariadicType, actual: PyType?, context: MatchContext): Boolean {
    if (actual.isUnknown) {
      return true
    }
    if (actual !is PyPositionalVariadicType) {
      return false
    }
    if (expected is PyUnpackedTupleType) {
      // The actual type is just a TypeVarTuple
      if (actual !is PyUnpackedTupleType) {
        return false
      }
      if (expected.isUnbound) {
        val repeatedExpectedType = expected.elementTypes[0]
        if (actual.isUnbound) {
          return match(repeatedExpectedType, actual.elementTypes[0], context).getOrDefault(false)
        }
        else {
          return actual.elementTypes
            .all { singleActualType -> match(repeatedExpectedType, singleActualType, context).getOrDefault(false) }
        }
      }
      else {
        if (actual.isUnbound) {
          val repeatedActualType: PyType? = actual.elementTypes[0]
          return expected.elementTypes
            .all { singleExpectedType -> match(singleExpectedType, repeatedActualType, context).getOrDefault(false) }
        }
        else {
          return matchTypeParameters(null, expected.elementTypes, actual.elementTypes, context)
        }
      }
    }
    else {
      val substitution = context.mySubstitutions.typeVarTuples[expected]
      val safeActual: PyPositionalVariadicType = enrichVariadicType(actual)
      if (substitution != null && substitution != PyUnpackedTupleTypeImpl.UNSPECIFIED) {
        if (expected == safeActual || substitution == expected) {
          return true
        }
        return if (context.reversedSubstitutions) match(safeActual, substitution, context)
        else match(
          substitution,
          safeActual,
          context
        )
      }
      if (expected is PyTypeVarTupleType && safeActual is PyUnpackedTupleType) {
        val bound = expected.bound
        val match = if (bound is PyUnpackedTupleType) {
          match(bound, actual, context)
        }
        else {
          safeActual.elementTypes.all {
            match(bound, it, context).get()
          }
        }
        if (!match) {
          return false
        }
      }
      val normalizedActual =
        if (safeActual is PyUnpackedTupleType)
        // TODO: consider how widening should work with more complex types like: `tuple[Sequence[Literal[1]]`
          PyUnpackedTupleTypeImpl(safeActual.elementTypes.map { PyLiteralType.upcastLiteralToClass(it) }, safeActual.isUnbound)
        else safeActual
      context.mySubstitutions.putTypeVarTuple(expected as PyTypeVarTupleType, normalizedActual, KeyImpl)
    }
    return true
  }

  private fun enrichVariadicType(variadic: PyPositionalVariadicType): PyPositionalVariadicType {
    if (variadic is PyUnpackedTupleType) {
      val enrichedElements = variadic.getElementTypes().map(PyNumericTowerUtil::enrich)
      return PyUnpackedTupleTypeImpl(enrichedElements, variadic.isUnbound())
    }
    return variadic
  }

  private fun replaceLiteralStringWithStr(actual: PyType?, context: TypeEvalContext): PyType? {
    return PyCloningTypeVisitor.clone(actual, object : PyCloningTypeVisitor(context) {
      override fun visitPyLiteralStringType(literalStringType: PyLiteralStringType): PyType {
        return PyClassTypeImpl(literalStringType.pyClass, false)
      }
    })
  }

  private fun match(expected: PyParamSpecType, actual: PyType?, context: MatchContext): Boolean {
    if (actual.isAnyOrUnknown) return true
    if (actual !is PyCallableParameterVariadicType) return false

    val bound = expected.bound

    // Remove value-specific components from the actual type to make it safe to propagate
    var safeActual = if (bound is PyLiteralStringType) actual else replaceLiteralStringWithStr(actual, context.context)
    safeActual = PyNumericTowerUtil.enrich(safeActual)

    val match = match(bound, safeActual, context)
    if (match.isPresent && !match.get()) {
      return false
    }

    context.mySubstitutions.putParamSpec(expected, actual, KeyImpl)
    return true
  }

  /**
   * Matches the parameters [actual] against `Concatenate[X1, ..., Xn, P]`.
   * The prefix types are positional-only parameters, so each one needs a parameter of [actual] that takes it as a positional
   * argument. A parameter is contravariant, so that parameter must accept the prefix type.
   * The parameters of [actual] after the prefix match `P`.
   */
  private fun match(expected: PyConcatenateType, actual: PyType?, context: MatchContext): Boolean {
    if (actual == null) return true
    val expectedFirstTypes = expected.firstTypes
    val expectedPrefixSize = expectedFirstTypes.size
    val expectedParamSpec = expected.paramSpec
    if (actual is PyConcatenateType) {
      if (expectedPrefixSize > actual.firstTypes.size) {
        return false
      }
      val prefixMatches = expectedFirstTypes.zip(actual.firstTypes).all { (expectedType, actualType) ->
        matchParameterType(expectedType, actualType, context).getOrDefault(true)
      }
      if (!prefixMatches) {
        return false
      }
      if (expectedParamSpec == null) {
        return true
      }
      val actualRestTypes = actual.firstTypes.subList(expectedPrefixSize, actual.firstTypes.size)
      val actualRest = if (actualRestTypes.isEmpty()) actual.paramSpec else PyConcatenateType(actualRestTypes, actual.paramSpec)
      return match(expectedParamSpec, actualRest, context)
    }
    else if (actual is PyCallableParameterListType) {
      val restParameters = matchConcatenatePrefix(expectedFirstTypes, actual.parameters, context) ?: return false
      if (expectedParamSpec == null) {
        return true
      }
      return match(expectedParamSpec, PyCallableParameterListTypeImpl(restParameters), context)
    }
    return false
  }

  /**
   * Matches the positional-only [prefixTypes] of a `Concatenate` against the first of [parameters].
   * Returns the parameters that remain for the `ParamSpec`, or null when the prefix does not match.
   * A `*args` parameter takes each remaining prefix type and stays in the result, because it takes more positional arguments.
   */
  private fun matchConcatenatePrefix(
    prefixTypes: List<PyType?>,
    parameters: List<PyCallableParameter>,
    context: MatchContext,
  ): List<PyCallableParameter>? {
    val unpackedParameters = ParamHelper.unpackPositionalContainerParameters(parameters, context.context)
    var index = 0
    for (prefixType in prefixTypes) {
      while (unpackedParameters.getOrNull(index)?.isPositionOnlySeparator == true) {
        index++
      }
      val parameter = unpackedParameters.getOrNull(index) ?: return null
      if (parameter.isKeywordOnlySeparator || parameter.isKeywordContainer) {
        return null
      }
      val parameterType = parameter.getArgumentType(context.context)
      if (!parameter.isPositionalContainer) {
        index++
      }
      else if (parameterType is PyPositionalVariadicType) {
        // A `*args: *Ts` takes positional arguments of the types that solve `Ts`
        continue
      }
      if (!matchParameterType(prefixType, parameterType, context).getOrDefault(true)) {
        return null
      }
    }
    if (unpackedParameters.getOrNull(index)?.isPositionOnlySeparator == true) {
      index++
    }
    return unpackedParameters.subList(index, unpackedParameters.size)
  }

  /**
   * Matches the parameter type [actualType] of the actual callable against the parameter type [expectedType] of the expected one.
   * A parameter is contravariant: the actual callable must accept every argument that the expected callable accepts.
   */
  private fun matchParameterType(expectedType: PyType?, actualType: PyType?, context: MatchContext): Optional<Boolean> {
    val reversedContext = context.reverseSubstitutions()
    return if (reversedContext.reversedSubstitutions)
      match(actualType, expectedType, reversedContext)
    else
      match(expectedType, actualType, reversedContext)
  }

  private fun match(
    expectedParameters: PyCallableParameterListType,
    actual: PyType?,
    context: MatchContext,
  ): Boolean {
    if (actual == null) return true
    if (actual is PyConcatenateType) return matchConcatenateAgainstParameters(expectedParameters.parameters, actual, context)
    if (actual !is PyCallableParameterListType) return false
    return match(expectedParameters, actual, context)
  }

  /**
   * Matches the actual parameters `Concatenate[X1, ..., Xn, ...]` against [expectedParameters].
   * A call through the expected callable must pass the first n arguments by position, so each one needs a positional-only
   * parameter of [expectedParameters], or `*args`, of a type that the prefix type accepts. The `...` takes the other
   * arguments. A `ParamSpec` in place of the `...` is not matched against a parameter list.
   */
  private fun matchConcatenateAgainstParameters(
    expectedParameters: List<PyCallableParameter>,
    actual: PyConcatenateType,
    context: MatchContext,
  ): Boolean {
    if (actual.paramSpec != null) return false
    val parameters = ParamHelper.unpackPositionalContainerParameters(expectedParameters, context.context)
    val positionOnlySeparatorIndex = parameters.indexOfFirst { it.isPositionOnlySeparator }
    var index = 0
    for (prefixType in actual.firstTypes) {
      while (parameters.getOrNull(index)?.isPositionOnlySeparator == true) {
        index++
      }
      val parameter = parameters.getOrNull(index) ?: return false
      val parameterType = parameter.getArgumentType(context.context)
      if (parameter.isPositionalContainer && parameterType is PyPositionalVariadicType) {
        // A `*args: *Ts` takes positional arguments of the types that solve `Ts`
        continue
      }
      if (!parameter.isPositionalContainer) {
        val isPositionOnly = index < positionOnlySeparatorIndex || parameter.name == null ||
                             parameter.protectionLevel == ProtectionLevel.PRIVATE
        if (!isPositionOnly || parameter.isKeywordOnlySeparator || parameter.isKeywordContainer) {
          return false
        }
        index++
      }
      if (!matchParameterType(parameterType, prefixType, context).getOrDefault(true)) {
        return false
      }
    }
    return true
  }

  /** Whether [composite] is too wide for a per-member breakdown. See [maxBreakdownMembers]. */
  private fun exceedsBreakdownBound(composite: PyCompositeTypeBase): Boolean {
    return exceedsBreakdownBound(composite.members)
  }

  /** Whether [members] are too many for a per-member breakdown. See [maxBreakdownMembers]. */
  private fun exceedsBreakdownBound(members: Collection<PyType?>): Boolean {
    val bound = maxBreakdownMembers()
    return bound > 0 && members.size > bound
  }

  private fun match(expected: PyType, actual: PyUnionType, context: MatchContext): Boolean {
    if (expected is PyTupleType) {
      // XXX A type-widening hack for cases like PyTypeTest.testDictFromTuple
      val match = match(expected, actual, context)
      if (match.isPresent) {
        return match.get()
      }
    }

    // `||` short-circuits, so when strict semantics are off the literal scan still runs exactly as before.
    val requireAll = PyUnionType.isStrictSemanticsEnabled() || // checking strictly separately until PY-24834 gets implemented
                     actual.members.any { it is PyLiteralStringType || it is PyLiteralType }
    // Short-circuit when no breakdown is collected, and when the union is too wide to break down.
    if (context.diagnostics == null || exceedsBreakdownBound(actual)) {
      val shortCircuited = withoutDiagnostics(context) {
        if (requireAll) actual.members.all { match(expected, it, context).getOrDefault(false) }
        else actual.members.any { match(expected, it, context).getOrDefault(false) }
      }
      if (!shortCircuited) {
        recordLeaf(context, {
          PyMismatchStep.NoUnionMember(codifiedType(context, actual), codifiedType(context, expected), actualIsUnion = true)
        }) {
          PyPsiBundle.problemMessage("INSP.type.checker.breakdown.union.member.not.assignable",
                                     codifiedType(context, actual), codifiedType(context, expected))
        }
      }
      return shortCircuited
    }

    // One walk: buffer each failing member's reasons ([collectInto]), then pick the shape below. The shape
    // depends on how many members fail, which is only known at the end.
    val collector = context.diagnostics!!
    val failing = mutableListOf<Pair<PyType?, List<PyTypeMismatchExplanation>>>()
    for (member in actual.members) {
      val (memberMatched, reasons) = collectInto(collector) { match(expected, member, context).getOrDefault(false) }
      if (!memberMatched) {
        failing.add(member to reasons)
      }
    }
    val matched = if (requireAll) failing.isEmpty() else failing.size < actual.members.size
    if (matched) return true

    if (failing.size == 1) {
      // Exactly one incompatible member: the "Not all members …" umbrella and a naming frame would only add
      // redundant levels (the member's own reason already names it, e.g. "`C` is incompatible with protocol `P`"),
      // so record that reason directly under the headline, which already shows the whole union.
      collector.current.addAll(failing.single().second)
    }
    else {
      // Several incompatible members: the "Not all members of X are assignable to Y" umbrella, then a frame per
      // failing member that NAMES it (carrying a UnionMember step), so the several otherwise-indistinguishable
      // structural reasons can be told apart. The prose renderer FOLDS a member whose reason self-names (a missing
      // or wrong-typed protocol attribute) into one arm line and drops this wrapper, keeping the wrapper line above
      // the reason only when it doesn't (e.g. two callables differing by a parameter name).
      recordFrameBool(context, {
        PyPsiBundle.problemMessage("INSP.type.checker.breakdown.union.member.not.assignable",
                                   codifiedType(context, actual), codifiedType(context, expected))
      }, {
        // The PROVIDED value is the union here (`expected` is the single required type each member failed against),
        // so mark the direction — a call-site renderer must not read the required type as a "union with members".
        PyMismatchStep.NoUnionMember(codifiedType(context, actual), codifiedType(context, expected), actualIsUnion = true)
      }) {
        for ((member, reasons) in failing) {
          val message = PyPsiBundle.problemMessage("INSP.type.checker.breakdown.union.member.incompatible",
                                                   codifiedType(context, member), codifiedType(context, expected))
          collector.current.add(PyTypeMismatchExplanation(message, reasons, PyMismatchStep.UnionMember(codifiedType(context, member))))
        }
        false
      }
    }
    return false
  }

  private fun match(
    expected: PyTupleType,
    actual: PyUnionType,
    context: MatchContext,
  ): Optional<Boolean> {
    val elementCount = expected.elementCount

    if (!expected.isHomogeneous) {
      val widenedActual = widenUnionOfTuplesToTupleOfUnions(actual, elementCount)
      if (widenedActual != null) {
        return match(expected, widenedActual, context)
      }
    }

    return Optional.empty()
  }

  private fun match(expected: PyUnionType, actual: PyType, context: MatchContext): Boolean {
    if (actual in expected.members) {
      return true
    }
    // When collecting a breakdown, record why `actual` fails against every member under one summary
    // node (each member's own match contributes its sub-reasons); otherwise this collapses to the
    // original `any` with zero overhead.
    return recordFrameBool(context, {
      PyPsiBundle.problemMessage("INSP.type.checker.breakdown.not.assignable.to.union",
                                 codifiedType(context, actual), codifiedType(context, expected))
    }, {
      PyMismatchStep.NoUnionMember(codifiedType(context, actual), codifiedType(context, expected))
    }) {
      // Past the bound the summary node keeps its line but loses the per-member sub-reasons.
      val matchesMember = if (exceedsBreakdownBound(expected)) {
        withoutDiagnostics(context) { matchAnyUnionMember(expected.members, actual, context) }
      }
      else {
        matchAnyUnionMember(expected.members, actual, context)
      }
      matchesMember || matchLiteralExpansion(expected, actual, context)
    }
  }

  /**
   * Matches each literal value of [actual] against the union [expected], for example `bool` against `Literal[True, False]`.
   * A `bool` is one of its two literals, and an enum is one of its members, unless it derives from `enum.Flag`.
   * The match runs on a copy of the substitutions and only when [expected] has a `bool` literal or a member literal of
   * the class of [actual].
   */
  private fun matchLiteralExpansion(expected: PyUnionType, actual: PyType, context: MatchContext): Boolean {
    if (actual !is PyClassType || actual is PyLiteralType || actual.isDefinition || actual.isParameterized) return false
    val actualClass = actual.pyClass
    val isBool = actualClass == PyBuiltinCache.getInstance(actualClass).boolType?.pyClass
    val hasLiteralOfActualClass = expected.members.any {
      it is PyLiteralType && it.pyClass == actualClass && (isBool || it.enumMemberName != null)
    }
    if (!hasLiteralOfActualClass) return false
    val expectedType: PyType = expected
    val matchesLiteral = { literal: PyType, copy: MatchContext -> match(expectedType, literal, copy).getOrDefault(false) }
    if (isBool) {
      val literals = listOf(true, false).map { PyLiteralType.boolLiteral(actualClass, it) ?: return false }
      return matchOnCopy(context) { copy -> Optional.of(literals.all { matchesLiteral(it, copy) }) } == Optional.of(true)
    }
    val typeEvalContext = context.context
    if (!PyStdlibTypeProvider.isCustomEnum(actualClass, typeEvalContext) || actualClass.isSubclass(PyNames.TYPE_ENUM_FLAG, typeEvalContext)) {
      return false
    }
    return matchOnCopy(context) { copy ->
      var hasMembers = false
      val allMatch = PyStdlibTypeProvider.getEnumMembers(actualClass, typeEvalContext).allMatch { hasMembers = true; matchesLiteral(it, copy) }
      Optional.of(hasMembers && allMatch)
    } == Optional.of(true)
  }

  /**
   * Matches [actual] against any of the expected union [members].
   * When the match solves type variables and more than one member matches, the choice is arbitrary.
   * Then the substitutions do not keep their bound sides.
   */
  private fun matchAnyUnionMember(members: Collection<PyType?>, actual: PyType, context: MatchContext): Boolean {
    val matchesMember = { member: PyType?, memberContext: MatchContext -> match(member, actual, memberContext).getOrDefault(true) }
    // In a reversed match, the type variables to solve are in [actual].
    if (!context.tracksBoundSides || !actual.hasGenerics(context.context) && members.none { it.hasGenerics(context.context) }) {
      return members.any { matchesMember(it, context) }
    }
    if (matchFirstCandidate(members, context, matchesMember)) return true
    // Run the failed match again on [context], so that it records the breakdown.
    if (context.diagnostics != null) {
      for (member in members) {
        val _ = matchesMember(member, context)
      }
    }
    return false
  }

  /**
   * The provided value is the intersection, so the quantifier is `any`: a value that is both `A` and `B` is
   * accepted wherever either member is. Mirrors the expected-side union case.
   */
  private fun match(expected: PyType, actual: PyIntersectionType, context: MatchContext): Boolean {
    return matchAnyMember(expected, actual, actual.members, context, onCopy = false)
  }

  /**
   * Matches [expected] against the provided value [actual] that has all of [members], for example an intersection or an overload.
   * The quantifier is `any`. With [onCopy], each member runs on a copy of the substitutions.
   * Then a failed member binds no type parameters for the next member.
   * When more than one member can match, the choice is arbitrary, so the substitutions do not keep their bound sides.
   */
  private fun matchAnyMember(
    expected: PyType?,
    actual: PyType?,
    members: Collection<PyType?>,
    context: MatchContext,
    onCopy: Boolean,
  ): Boolean {
    val matchesAnyMember = {
      when {
        onCopy && context.tracksBoundSides ->
          matchFirstCandidate(members, context) { member, memberContext -> match(expected, member, memberContext) == Optional.of(true) }
        onCopy -> members.any { member -> matchOnCopy(context) { match(expected, member, it) } == Optional.of(true) }
        else -> {
          val memberContext = if (members.size > 1) context.withoutBoundSides() else context
          members.any { member -> match(expected, member, memberContext).getOrDefault(false) }
        }
      }
    }
    return recordFrameBool(context, {
      PyPsiBundle.problemMessage("INSP.type.checker.breakdown.intersection.member.not.assignable",
                                 codifiedType(context, actual), codifiedType(context, expected))
    }, {
      PyMismatchStep.NoIntersectionMember(codifiedType(context, expected), codifiedType(context, actual))
    }) {
      if (exceedsBreakdownBound(members)) {
        withoutDiagnostics(context) { matchesAnyMember() }
      }
      else {
        matchesAnyMember()
      }
    }
  }

  /**
   * The required side is the intersection, so the quantifier is `all`: every member is an independent
   * requirement, and each failing one earns its own frame.
   */
  private fun match(expected: PyIntersectionType, actual: PyType, context: MatchContext): Boolean {
    return matchAllMembers(expected, expected.members, actual, context)
  }

  /**
   * Matches the provided value [actual] against the required [expected] that has all of [members], for example an intersection
   * or an overload. The quantifier is `all`.
   */
  private fun matchAllMembers(expected: PyType?, members: Collection<PyType?>, actual: PyType?, context: MatchContext): Boolean {
    val collector = context.diagnostics
    if (collector == null || exceedsBreakdownBound(members)) {
      val shortCircuited = withoutDiagnostics(context) {
        members.all { type: PyType? -> match(type, actual, context).getOrDefault(true) }
      }
      if (!shortCircuited) {
        recordLeaf(context, {
          PyMismatchStep.NoIntersectionMember(codifiedType(context, actual), codifiedType(context, expected),
                                              expectedIsIntersection = true)
        }) {
          PyPsiBundle.problemMessage("INSP.type.checker.breakdown.not.assignable.to.intersection",
                                     codifiedType(context, actual), codifiedType(context, expected))
        }
      }
      return shortCircuited
    }

    // One walk, one buffer per failing member, as the actual-side union does.
    val failing = mutableListOf<Pair<PyType?, List<PyTypeMismatchExplanation>>>()
    for (member in members) {
      val (memberMatched, reasons) = collectInto(collector) { match(member, actual, context).getOrDefault(true) }
      if (!memberMatched) {
        failing.add(member to reasons)
      }
    }
    if (failing.isEmpty()) return true

    if (failing.size == 1) {
      // One unmet requirement: its own reason already names the member, so an umbrella would only add a level.
      collector.current.addAll(failing.single().second)
    }
    else {
      recordFrameBool(context, {
        PyPsiBundle.problemMessage("INSP.type.checker.breakdown.not.assignable.to.intersection",
                                   codifiedType(context, actual), codifiedType(context, expected))
      }, {
        PyMismatchStep.NoIntersectionMember(codifiedType(context, actual), codifiedType(context, expected),
                                            expectedIsIntersection = true)
      }) {
        for ((member, reasons) in failing) {
          val message = PyPsiBundle.problemMessage("INSP.type.checker.breakdown.intersection.member.incompatible",
                                                   codifiedType(context, actual), codifiedType(context, member))
          collector.current.add(PyTypeMismatchExplanation(message, reasons,
                                                          PyMismatchStep.IntersectionMember(codifiedType(context, member))))
        }
        false
      }
    }
    return false
  }

  private fun match(expected: PyType, actual: PyUnsafeUnionType, context: MatchContext): Boolean {
    val memberContext = if (actual.members.size > 1) context.withoutBoundSides() else context
    return actual.members.any { type: PyType? -> match(expected, type, memberContext).getOrDefault(false) }
  }

  private fun match(expected: PyUnsafeUnionType, actual: PyType, context: MatchContext): Boolean {
    if (actual in expected.members) {
      return true
    }
    // Mirror of the [PyUnionType] case: record a per-member breakdown when collecting, otherwise plain `any`,
    // and drop the sub-reasons past the breakdown bound.
    return recordFrameBool(context, {
      PyPsiBundle.problemMessage("INSP.type.checker.breakdown.not.assignable.to.union",
                                 codifiedType(context, actual), codifiedType(context, expected))
    }, {
      PyMismatchStep.NoUnionMember(codifiedType(context, actual), codifiedType(context, expected))
    }) {
      if (exceedsBreakdownBound(expected)) {
        withoutDiagnostics(context) { matchAnyUnionMember(expected.members, actual, context) }
      }
      else {
        matchAnyUnionMember(expected.members, actual, context)
      }
    }
  }

  // PyCustomType operates as an implicit intersection of its "typesToMimic"
  private fun match(expected: PyType, actual: PyCustomType, context: MatchContext): Boolean {
    return actual.typesToMimic.any { type: PyType? -> match(expected, type, context).orElse(false)!! }
  }

  private fun match(
    expected: PyClassType,
    actual: PyClassType,
    matchContext: MatchContext,
  ): Optional<Boolean> {
    if (expected == actual) {
      return Optional.of(true)
    }

    val context = matchContext.context

    if (expected.isDefinition xor actual.isDefinition && !expected.isProtocol(context)) {
      if (!expected.isDefinition && actual.isDefinition) {
        val metaClass = actual.getMetaClassType(context, true)
        return Optional.of(
          metaClass != null && match(expected as PyType, metaClass.toInstance(), matchContext).getOrDefault(true)
        )
      }
      return Optional.of(false)
    }

    if (expected is PyTupleType && actual is PyTupleType) {
      return match(expected, actual, matchContext)
    }

    if (expected is PyLiteralType) {
      return Optional.of(actual is PyLiteralType && match(expected, actual))
    }

    if (expected is PyTypedDictType && actual !is PyTypedDictType) {
      recordLeaf(matchContext,
                 { PyMismatchStep.Nominal(codifiedType(matchContext, actual), codifiedType(matchContext, expected)) }) {
        PyPsiBundle.problemMessage("INSP.type.checker.breakdown.typed.dict.incompatible",
                                   codifiedType(matchContext, actual), codifiedType(matchContext, expected))
      }
      return Optional.of(false)
    }

    if (actual is PyTypedDictType) {
      // Capture which key fails only while collecting a breakdown; null sink keeps normal matching cheap.
      var keyMismatch: PyTypedDictType.TypedDictKeyMismatch? = null
      val matchResult = PyTypedDictType.match(expected, actual, context,
                                              if (matchContext.diagnostics != null) ({ m -> keyMismatch = m }) else null)
      if (matchResult != null) {
        if (!matchResult) {
          recordLeaf(matchContext, { typedDictStep(matchContext, expected, keyMismatch) }) {
            val mismatch = keyMismatch
            when (expected) {
              is PyTypedDictType ->
                if (mismatch != null) typedDictKeyMessage(mismatch)
                else PyPsiBundle.problemMessage("INSP.type.checker.breakdown.typed.dict.incompatible",
                                                codifiedType(matchContext, actual), codifiedType(matchContext, expected))
              else ->
                PyPsiBundle.problemMessage("INSP.type.checker.type.not.assignable",
                                           codifiedType(matchContext, actual), codifiedType(matchContext, expected))
            }
          }
        }
        return Optional.of(matchResult)
      }
    }

    if (expected is PyLiteralStringType) {
      return Optional.of(match(expected, actual))
    }

    // A sentinel of PEP 661 is an instance of its sentinel class, so the nominal match below decides on it
    if (expected is PySentinelType || actual is PySentinelType && actual.origin == PySentinelType.Origin.OBJECT_CALL) {
      return Optional.of(false)
    }

    val superClass = expected.pyClass
    val subClass = actual.pyClass

    // For class definitions with custom metaclasses, always use protocol matching.
    // Python's data model uses type(obj).__iter__ (metaclass method) for dunder protocols on class objects,
    // so even if the class explicitly inherits from e.g., Iterable via a base class, the metaclass method takes priority.
    val isDefinitionWithCustomMetaclass = actual.isDefinition && !expected.isDefinition && run {
      val metaClassType = actual.getMetaClassType(context, true)
      metaClassType is PyClassType && PyNames.TYPE != metaClassType.name
    }

    if (expected.isProtocol(context) &&
        (!subClass.isSubclass(superClass, context) || isDefinitionWithCustomMetaclass)) {
      return recordProtocolFrame(matchContext, expected, actual) {
        Optional.of(matchProtocols(expected, actual, matchContext))
      }
    }

    if (expected.isParameterized) {
      return Optional.of(matchParameterizedClass(expected, actual, matchContext))
    }

    if (matchClasses(superClass, subClass, context)) {
      if (expected is PyTypingNewType && (expected != actual) && superClass == subClass) {
        return Optional.of(expected in actual.getAncestorTypes(context))
      }
      return Optional.of(true)
    }
    return Optional.empty()
  }

  /** [recordFrame] for a match of [actual] against the protocol [expected]. */
  private inline fun recordProtocolFrame(
    matchContext: MatchContext,
    expected: PyClassLikeType,
    actual: PyType,
    body: () -> Optional<Boolean>,
  ): Optional<Boolean> =
    recordFrame(matchContext,
                { PyPsiBundle.problemMessage("INSP.type.checker.breakdown.incompatible.with.protocol",
                                             codifiedType(matchContext, actual), codifiedType(matchContext, expected)) },
                { PyMismatchStep.Protocol(codifiedType(matchContext, actual), codifiedType(matchContext, expected)) },
                body)

  /** Records that no member of the actual type matches [protocolMember]. A callable protocol member is a method. */
  private fun recordMissingProtocolMember(matchContext: MatchContext, protocolMember: PyTypeMember) {
    val memberType = protocolMember.type
    val isMethod = memberType is PyFunctionType || (memberType as? PyCallableType)?.isCallable == true
    recordLeaf(matchContext, { protocolMember.name?.let { PyMismatchStep.Missing(it, isMethod) } }) {
      PyPsiBundle.problemMessage(
        if (isMethod) "INSP.type.checker.breakdown.method.missing" else "INSP.type.checker.breakdown.member.missing",
        protocolMember.name)
    }
  }

  private fun matchProtocols(expected: PyClassType, actual: PyClassType, matchContext: MatchContext): Boolean {
    // A missing member decides the match. Only a breakdown needs the match of the other members.
    if (matchContext.diagnostics == null &&
        inspectProtocolSubclass(expected, actual, matchContext.context).any { (_, members) -> members.isEmpty() }) {
      return false
    }

    // See https://typing.python.org/en/latest/spec/generics.html#use-in-protocols
    // > If a protocol uses Self in methods or attribute annotations, then a class Foo is assignable to the protocol
    //   if its corresponding methods and attribute annotations use either Self or Foo or any of Foo’s subclasses.
    //
    // It should be equivalent to replacing Self in the protocol with the Foo class we're matching it with.
    val protocolContext = protocolMatchContext(actual, matchContext)

    val matchingMembers = getMatchingProtocolMembers(expected, actual, protocolContext)
    val hasMissingMatch = matchingMembers.any { pair -> pair.second.isEmpty() }
    if (hasMissingMatch) {
      return false
    }

    if (expected.isParameterized && expected.hasGenerics(matchContext.context)) {
      val concreteExpected: PyClassType = checkNotNull(
        substitute(expected, protocolContext.mySubstitutions, protocolContext.context) as PyClassType?
      )
      // This match is supposed to succeed since all protocol members were compatible.
      // Effectively, we're just copying substitutions for the terminal type parameters e.g.
      // extracting: T@func -> str
      // from: Iterable[T@func] <- Iterable[str]
      // When more than one overload of a member matches, the substitutions mix their bounds.
      val isOverloadChoiceArbitrary = matchingMembers.any { (_, members) -> members.size > 1 }
      return matchGenericClassesParameterWise(expected, concreteExpected,
                                              if (isOverloadChoiceArbitrary) matchContext.withoutBoundSides() else matchContext)
    }

    return true
  }

  @ApiStatus.Internal
  fun getMatchingProtocolMembers(expected: PyClassType, actual: PyClassType, substitutions: GenericSubstitutions,context: TypeEvalContext): List<ProtocolAndSubclassElements> {
    substitutions.selfType = actual.toInstance()
    val protocolContext = MatchContext(context, substitutions, false)
    protocolContext.tracksBoundSides = false
    return getMatchingProtocolMembers(expected, actual, protocolContext)
  }

  private fun getMatchingProtocolMembers(expected: PyClassType, actual: PyClassType, protocolContext: MatchContext): List<ProtocolAndSubclassElements> {
    val context = protocolContext.context
    val expectedSubstitutions = collectTypeSubstitutions(expected, context)
    val actualSubstitutions = collectTypeSubstitutions(actual, context)
    val result = mutableListOf<Pair<PyTypeMember, List<PyTypeMember>>>()

    for ((protocolMember, subclassElementMembers) in inspectProtocolSubclass(expected, actual, context)) {
      val matchingMembers = matchProtocolMember(expected, actual, protocolMember, subclassElementMembers,
                                                expectedSubstitutions, actualSubstitutions, protocolContext)
      result.add(Pair(protocolMember, matchingMembers))
    }

    return result
  }

  /** The members of [subclassElementMembers] that match [protocolMember]. When none matches, the breakdown gets the reason. */
  private fun matchProtocolMember(
    expected: PyClassType,
    actual: PyClassType,
    protocolMember: PyTypeMember,
    subclassElementMembers: List<PyTypeMember>,
    expectedSubstitutions: GenericSubstitutions,
    actualSubstitutions: GenericSubstitutions,
    protocolContext: MatchContext,
  ): List<PyTypeMember> {
    val context = protocolContext.context
    if (subclassElementMembers.isEmpty()) {
      recordMissingProtocolMember(protocolContext, protocolMember)
      return emptyList()
    }

    val rawProtocolElementType = dropSelfInProtocolMember(expected, protocolMember.type, context)
    val protocolElementType = substitute(rawProtocolElementType, expectedSubstitutions, context)

    return subclassElementMembers.filter { subclassElementMember ->
      recordFrameBool(
        protocolContext,
        { protocolMemberFailureMessage(protocolMember, subclassElementMember, subclassElementMembers, context) },
        // The subclass's type for the attribute, so the Attribute step can report the attribute's own types when the
        // mismatch is buried inside a parameterized type (`list[set[int]]` vs `list[set[None]]`).
        { protocolMember.name?.let {
            PyMismatchStep.Attribute(it,
                                     subclassElementType(expected, actual, subclassElementMember, subclassElementMember.type, actualSubstitutions, protocolContext)
                                       ?.let { t -> codifiedType(protocolContext, t) },
                                     codifiedType(protocolContext, protocolElementType),
                                     memberReference(subclassElementMember, it)) } },
        { isMatchingProtocolMember(expected, actual, protocolMember, subclassElementMember, protocolElementType, expectedSubstitutions, actualSubstitutions, protocolContext) }
      )
    }
  }

  /** The context of a match against a protocol: `Self` of the protocol is [actual]. */
  private fun protocolMatchContext(actual: PyClassType, matchContext: MatchContext): MatchContext {
    val protocolSubstitutions = GenericSubstitutions()
    protocolSubstitutions.selfType = actual.toInstance()
    val protocolContext = MatchContext(matchContext.context, protocolSubstitutions, matchContext.reversedSubstitutions, matchContext.doCache)
    protocolContext.diagnostics = matchContext.diagnostics
    protocolContext.anchor = matchContext.anchor
    protocolContext.tracksBoundSides = false
    return protocolContext
  }

  /** The protocol members other than `__call__`, or null when this type is not a protocol with `__call__`. */
  private fun PyClassLikeType.protocolMembersBesideCall(context: TypeEvalContext): List<PyTypeMember>? {
    if (!isProtocol(context)) return null
    if (getProtocolChain(context).none { PyNames.CALL in it.getMemberNames(false, context) }) return null
    val protocolMembers = getAllProtocolMembers(context)
    if (protocolMembers.none { it.name == PyNames.CALL }) return null
    return protocolMembers.filter { it.name != PyNames.CALL }
  }

  /**
   * Matches [protocolMembers] of the protocol [expected] against the attributes of a function object, which are the
   * members of the builtin class `function`. [actual] is the callable that the breakdown names.
   */
  private fun matchFunctionAttributes(
    expected: PyClassLikeType,
    protocolMembers: List<PyTypeMember>,
    actual: PyType,
    matchContext: MatchContext,
  ): Boolean {
    val context = matchContext.context
    if (protocolMembers.isEmpty()) return true
    val functionType = (expected as? PyClassType)?.let { PyBuiltinCache.getInstance(it.pyClass).getObjectType(PyNames.FUNCTION) }
    return recordProtocolFrame(matchContext, expected, actual) {
      if (expected !is PyClassType || functionType == null) return@recordProtocolFrame Optional.of(false)
      val protocolContext = protocolMatchContext(functionType, matchContext)
      val expectedSubstitutions = collectTypeSubstitutions(expected, context)
      val actualSubstitutions = collectTypeSubstitutions(functionType, context)
      val resolveContext = PyResolveContext.defaultContext(context)
      var matched = true
      for (protocolMember in protocolMembers) {
        val functionMembers = protocolMember.name?.let { functionType.findMember(it, resolveContext) }.orEmpty()
        if (matchProtocolMember(expected, functionType, protocolMember, functionMembers,
                                expectedSubstitutions, actualSubstitutions, protocolContext).isEmpty()) {
          matched = false
          // While collecting a breakdown, keep going to name each member that does not match
          if (matchContext.diagnostics == null) break
        }
      }
      Optional.of(matched)
    }.get()
  }

  private fun isMatchingProtocolMember(expected: PyClassType, actual: PyClassType, protocolMember: PyTypeMember, subclassElementMember: PyTypeMember, protocolElementType: PyType?, expectedSubstitutions: GenericSubstitutions, actualSubstitutions: GenericSubstitutions, protocolContext: MatchContext): Boolean  {
    val context = protocolContext.context
    val isSettableProtocolMember = PyTypeUtil.isSettable(protocolMember, context)
    if (isSettableProtocolMember && !PyTypeUtil.isSettable(subclassElementMember, context)) {
      return false
    }
    if (protocolMember.isDeletable && !subclassElementMember.isDeletable) {
      return false
    }
    val isProtocolMemberClassVar = protocolMember.isClassVar
    val isSubclassMemberClassVar = subclassElementMember.isClassVar
    if (isSubclassMemberClassVar != isProtocolMemberClassVar) {
      return false
    }

    val subclassElementType = subclassElementType(expected, actual, subclassElementMember, subclassElementMember.type, actualSubstitutions, protocolContext)
    if (!match(protocolElementType, subclassElementType, protocolContext).getOrDefault(true)) {
      return false
    }
    if (isSettableProtocolMember) {
      // The write type is contravariant. For a plain attribute, it is the member type, so the member is invariant.
      val protocolWriteType = substitute(dropSelfInProtocolMember(expected, protocolMember.writeType(context), context),
                                         expectedSubstitutions, context)
      // An inferred `float` attribute takes an `int` value too, as the enriched `float | int` of an annotation does.
      val subclassWriteType = subclassElementType(expected, actual, subclassElementMember, subclassElementMember.writeType(context), actualSubstitutions, protocolContext)
        .widenClassObjectLiteral(context)
        ?.let(PyNumericTowerUtil::enrich)
      return match(subclassWriteType, protocolWriteType, protocolContext).getOrDefault(true)
    }
    return true
  }

  /** The subclass member's element type as compared against the protocol: `self` bound to [actual] and dropped, then
   *  the subclass's own type substitutions applied. */
  private fun subclassElementType(
    expected: PyClassType, actual: PyClassType, subclassElementMember: PyTypeMember, subclassElementType: PyType?,
    actualSubstitutions: GenericSubstitutions, protocolContext: MatchContext,
  ): PyType? {
    val context = protocolContext.context
    var result = substituteSelfInProtocolMember(actual, subclassElementType, context)
    result = dropSelfInProtocolMember(expected, result, context)
    result = substitute(result, actualSubstitutions, context)
    // An unannotated attribute can take any value of its class, so its inferred literal type widens to the class.
    return if (subclassElementMember.isUnannotatedAttribute()) PyLiteralType.upcastLiteralToClassDeep(result, context) else result
  }

  private fun match(expectedProtocol: PyClassType, actualModule: PyModuleType, matchContext: MatchContext): Boolean {
    val context = matchContext.context
    val module = actualModule.module

    val moduleElements =
      (module.topLevelAttributes + module.topLevelFunctions)
        .asSequence()
        .filter {
          it.protectionLevel == ProtectionLevel.PUBLIC
        }
        .associateBy { it.name }

    val protocolElements =
      inspectProtocolSubclass(expectedProtocol, expectedProtocol, context)

    if (protocolElements.size != moduleElements.size) return false

    val substitutions = collectTypeSubstitutions(expectedProtocol, context)
    for (pair in protocolElements) {
      val pm = pair.first.element
      if (pm !is PsiNamedElement) {
        continue
      }
      val name = pm.name
      val moduleElement = moduleElements[name]
      if (moduleElement != null) {
        val expectedProtocolMemberType =
          substitute(dropSelfInProtocolMember(expectedProtocol, pair.first.type, context), substitutions, context)
        val actualModuleElementType = context.getType(moduleElement)
        if (!match(expectedProtocolMemberType, actualModuleElementType, context)) {
          return false
        }
        continue
      }
      return false
    }
    return true
  }

  /**
   * Returns true when the member is a plain attribute without a type annotation.
   */
  private fun PyTypeMember.isUnannotatedAttribute(): Boolean {
    val target = element as? PyTargetExpression ?: return false
    return target.annotationValue == null && target.typeCommentAnnotation == null
  }

  /**
   * Returns the type that the member accepts on a write.
   * For a property with a setter, it is the type of the value parameter of the setter.
   * For a plain attribute, it is the member type.
   */
  private fun PyTypeMember.writeType(context: TypeEvalContext): PyType? {
    val setter = setter
    if (setter is PyFunction && setter !== getter) {
      val valueParam = setter.parameterList.parameters
        .filterIsInstance<PyNamedParameter>()
        .lastOrNull { !it.isSelf }
      if (valueParam != null) return context.getType(valueParam)
    }
    return type
  }

  /**
   * Widens a class object of a literal type to a class object of the literal class, for example `type[Literal[1]]` to `type[int]`.
   */
  private fun PyType?.widenClassObjectLiteral(context: TypeEvalContext): PyType? {
    if (this is PyInstantiableType<*> && this.isDefinition) {
      val widenedInstance = PyLiteralType.upcastLiteralToClassDeep(this.toInstance(), context)
      return (widenedInstance as? PyInstantiableType<*>)?.toClass() ?: widenedInstance
    }
    return this
  }

  private fun dropSelfInProtocolMember(classType: PyClassType, elementType: PyType?, context: TypeEvalContext): PyType? {
    if (elementType is PyCallableType) {
      if (PyUtil.isInitOrNewMethod(elementType.callable) || !classType.isDefinition) {
        return elementType.dropSelf(context)
      }
    }
    return elementType
  }

  /**
   * Binds TypeVars from the self parameter annotation of protocol member to [classType].
   * For an instance, it also replaces `Self` in the member with [classType].
   */
  private fun substituteSelfInProtocolMember(classType: PyClassType, elementType: PyType?, context: TypeEvalContext): PyType? {
    // A member of type `Self` has no self parameter to bind, for example `object.__class__`. Bind `Self` directly.
    if (elementType is PySelfType) {
      val selfSubstitutions = GenericSubstitutions()
      selfSubstitutions.selfType = classType.toInstance()
      return substitute(elementType, selfSubstitutions, context)
    }
    if (elementType !is PyCallableType) return elementType
    val parameters = elementType.getParameters(context)
    if (parameters.isNullOrEmpty() || !parameters.first().isSelf) return elementType
    val selfParamType = parameters.first().getType(context) ?: return elementType
    if (selfParamType is PySelfType) {
      // A class object keeps its `Self`. Resolving it breaks the match of a class object against a `__call__` protocol.
      if (classType.isDefinition) return elementType
      // Without another `Self`, the member needs no substitution and keeps its function type
      if (!hasSelfOutsideSelfParameter(elementType, parameters, context)) return elementType
    }
    val selfSubstitutions = GenericSubstitutions()
    if (!classType.isDefinition) {
      selfSubstitutions.selfType = classType
    }

    // An unannotated `self` has the `Self` type. It binds no type variable, so the self match is skipped.
    if (selfParamType !is PySelfType) {
      /**
       * Note: intentionally does not propagate [literalInference] into the self-binding sub-context;
       * binding `self` is a separate concern from the conversion of [convertToType], so this match keeps the widening default.
       */
      val selfMatchContext = MatchContext(context, selfSubstitutions, false)
      if (!match(selfParamType, classType, selfMatchContext).getOrDefault(true)) return elementType
    }
    return substitute(elementType, selfSubstitutions, context) as? PyCallableType ?: elementType
  }

  private fun hasSelfOutsideSelfParameter(
    callable: PyCallableType,
    parameters: List<PyCallableParameter>,
    context: TypeEvalContext,
  ): Boolean {
    return callable.getReturnType(context).collectGenerics(context).self != null ||
           parameters.asSequence().drop(1).any { it.getType(context).collectGenerics(context).self != null }
  }

  // https://typing.python.org/en/latest/spec/tuples.html#type-compatibility-rules
  private fun match(
    expected: PyTupleType,
    actual: PyTupleType,
    context: MatchContext,
  ): Optional<Boolean> {
    // A NamedTuple is a nominal type: a value is assignable to it only if it is an instance of the same
    // NamedTuple (or a subclass), not an arbitrary structurally-matching tuple such as `(1,)`.
    if (expected is PyNamedTupleType &&
        (actual !is PyNamedTupleType || !actual.pyClass.isSubclass(expected.pyClass, context.context))) {
      return Optional.of(false)
    }
    // The fields of a generic named tuple follow from the type arguments of its class, so the type arguments are matched.
    if (expected is PyNamedTupleType && expected.isParameterized) {
      return Optional.of(matchGenerics(expected, actual, context))
    }
    if (actual.isHomogeneous) {
      // The type tuple[Any, ...] is consistent with any tuple
      val elementType = actual.iteratedItemType
      if (elementType.isAnyOrUnknown) {
        return Optional.of(true)
      }
    }
    // TODO Delegate to UnpackedTupleType here, once it's introduced
    if (!expected.isHomogeneous && !actual.isHomogeneous) {
      val isUnbound =
        { type: PyType? -> (type is PyUnpackedTupleType && type.isUnbound) || type is PyTypeVarTupleType }
      val expectedContainsUnboundTypes =
        expected.elementTypes.any(isUnbound)
      val actualContainsUnboundTypes =
        actual.elementTypes.any(isUnbound)

      if (actualContainsUnboundTypes && !expectedContainsUnboundTypes) {
        return Optional.of(false)
      }

      return Optional.of(matchTypeParameters(expected, expected.elementTypes, actual.elementTypes, context))
    }

    if (expected.isHomogeneous && !actual.isHomogeneous) {
      val expectedElementType = expected.iteratedItemType
      return Optional.of(
        actual.iteratedItemType.toStream()
          .allMatch { type: PyType? -> match(expectedElementType, type, context).getOrDefault(true) }
      )
    }

    if (!expected.isHomogeneous && actual.isHomogeneous) {
      return Optional.of(false)
    }

    return match(expected.iteratedItemType, actual.iteratedItemType, context)
  }

  private fun matchParameterizedClass(expected: PyClassType, actual: PyClassType, context: MatchContext): Boolean {
    if (actual is PyTupleType) {
      return matchParameterizedClass(expected, actual, context)
    }

    val superClass = expected.pyClass
    val subClass = actual.pyClass

    return matchClasses(superClass, subClass, context.context) && matchGenerics(expected, actual, context)
  }

  private fun matchParameterizedClass(expected: PyClassType, actual: PyTupleType, context: MatchContext): Boolean {
    if (!matchClasses(expected.pyClass, actual.pyClass, context.context)) {
      return false
    }

    val superElementType = expected.iteratedItemType
    val subElementType = actual.iteratedItemType

    return match(superElementType, subElementType, context).getOrDefault(true)
  }

  private fun match(expected: PyStructuralType, actual: PyType, context: TypeEvalContext): Boolean {
    if (actual is PyStructuralType) {
      return match(expected, actual)
    }
    if (actual is PyClassType) {
      return match(expected, actual, context)
    }
    if (actual is PyModuleType) {
      val module = actual.module
      if (module.languageLevel.isAtLeast(LanguageLevel.PYTHON37) && definesGetAttr(module, context)) {
        return true
      }
    }

    val resolveContext = PyResolveContext.defaultContext(context)
    return !expected.attributeNames.any { attribute: String? ->
      ContainerUtil
        .isEmpty(actual.resolveMember(attribute!!, null, AccessDirection.READ, resolveContext))
    }
  }

  private fun match(expected: PyStructuralType, actual: PyStructuralType): Boolean {
    if (expected.isInferredFromUsages) {
      return true
    }
    return expected.attributeNames.containsAll(actual.attributeNames)
  }

  private fun match(expected: PyStructuralType, actual: PyClassType, context: TypeEvalContext): Boolean {
    if (overridesGetAttr(actual, context)) {
      return true
    }
    val actualAttributes = actual.getMemberNames(true, context)
    return actualAttributes.containsAll(expected.attributeNames)
  }

  private fun match(
    expectedParametersType: PyCallableParameterListType,
    actualParametersType: PyCallableParameterListType,
    matchContext: MatchContext,
  ): Boolean {
    val context = matchContext.context
    val expectedParameters = expectedParametersType.parameters
    val actualParameters = actualParametersType.parameters

    var startIndex = 0
    if (!expectedParameters.isEmpty() && !actualParameters.isEmpty()) {
      val firstExpectedParam: PyCallableParameter = expectedParameters.first()
      val firstActualParam: PyCallableParameter = actualParameters.first()
      if (firstExpectedParam.isSelf && firstActualParam.isSelf) {
        if (!match(firstExpectedParam.getType(context), firstActualParam.getType(context), matchContext).getOrDefault(true)) {
          return false
        }
        startIndex = 1
      }
    }

    // Capture the specific structural reason only while collecting a breakdown; null sink keeps normal matching cheap.
    var listMismatchReason: ProblemMessage? = null
    // Collected only while building a breakdown, to name the offending parameter in the per-parameter message.
    val parameterNames = if (matchContext.diagnostics != null) mutableListOf<String?>() else null
    val mapping = mapCallableParameters(
      ContainerUtil.subList(expectedParameters, startIndex),
      ContainerUtil.subList(actualParameters, startIndex),
      context,
      if (matchContext.diagnostics != null) ({ reason -> listMismatchReason = reason }) else null,
      parameterNames
    )
    if (mapping == null) {
      recordLeaf(matchContext) {
        listMismatchReason ?: PyPsiBundle.problemMessage("INSP.type.checker.breakdown.parameter.list.incompatible")
      }
      return false
    }
    // The collected names align with the mapped pairs only when every pair came from a plain parameter; a shorter list
    // means a container/variadic reshuffled the mapping, so fall back to the position-less message.
    val alignedNames = parameterNames?.takeIf { it.size == mapping.mappedTypes.size }
    // actual callable type could accept more general parameter type
    for ((index, pair) in mapping.mappedTypes.withIndex()) {
      val parameterName = alignedNames?.get(index)
      val matched = recordFrame(matchContext, { parameterTypeIncompatible(parameterName) }, {
        // A callable parameter is contravariant: the actual callable must accept everything the expected one
        // may be called with, so the required type is the expected callable's parameter (`first`) and the
        // narrower provided type is the actual callable's parameter (`second`). Name it, or fall back to its
        // 1-based position for the unnamed positional parameters of a `Callable[[…], …]`.
        PyMismatchStep.ContravariantParameter(parameterName, index + 1,
                                              codifiedContravariantType(matchContext, pair.getFirst()),
                                              codifiedContravariantType(matchContext, pair.getSecond()))
      }) {
        matchParameterType(pair.getFirst(), pair.getSecond(), matchContext)
      }
      if (!matched.getOrDefault(true)) {
        return false
      }
    }
    return true
  }

  private fun match(
    expected: PyCallableType,
    actual: PyCallableType,
    matchContext: MatchContext,
  ): Optional<Boolean> {
    if (actual is PyFunctionType && expected is PyClassType && PyNames.FUNCTION == expected.name
        && expected == PyBuiltinCache.getInstance(actual.callable).getObjectType(PyNames.FUNCTION)
    ) {
      return Optional.of(true)
    }

    val context = matchContext.context

    if (expected is PyClassLikeType) {
      val protocolMembers = expected.protocolMembersBesideCall(context)
      if (protocolMembers != null) {
        if (!matchFunctionAttributes(expected, protocolMembers, actual, matchContext)) {
          return Optional.of(false)
        }
      }
      else {
        return if (PyTypingTypeProvider.CALLABLE == expected.classQName)
          Optional.of(actual.isCallable)
        else
          Optional.empty()
      }
    }

    // Here a class type is a protocol with `__call__`, and its other members match
    if (expected is PyClassType && actual is PyFunctionType) {
      val expectedOverloads = expected.findMember(PyNames.CALL, PyResolveContext.defaultContext(context)).map { it.type }
      val actualCallable = actual.callable
      val actualOverloads = if (actualCallable is PyFunction) {
        PyiUtil.getOverloads(actualCallable, context)
          .map { context.getType(it) }
          .takeIf { it.isNotEmpty() } ?: listOf(actual)
      }
      else {
        listOf(actual)
      }
      val overloadContext = if (actualOverloads.size > 1) matchContext.withoutBoundSides() else matchContext
      return Optional.of(expectedOverloads.all { expectedCall ->
        actualOverloads.any { actualCall ->
          match(dropSelfInProtocolMember(expected, expectedCall, context),
                actualCall, overloadContext).getOrDefault(true)
        }
      })
    }

    if (expected.isCallable && actual.isCallable) {
      val expectedParametersType = expected.getParametersType(context)
      val actualParametersType = actual.getParametersType(context)

      var allMatched = true
      if (expectedParametersType != null && actualParametersType != null) {
        if (!match(expectedParametersType, actualParametersType, matchContext).getOrDefault(true)) {
          // While collecting a breakdown, keep going to record the return-type reason too, so a callable that is
          // wrong in both a parameter and its return type explains both; when matching normally, short-circuit.
          if (matchContext.diagnostics == null) return Optional.of(false)
          allMatched = false
        }
      }
      val returnMatched = recordFrame(matchContext,
                                      { PyPsiBundle.problemMessage("INSP.type.checker.breakdown.return.type.incompatible") },
                                      { PyMismatchStep.Return }) {
        match(expected.getReturnType(context), getActualReturnType(actual, context), matchContext)
      }
      if (!returnMatched.getOrDefault(true)) {
        allMatched = false
      }
      return Optional.of(allMatched)
    }
    return Optional.empty()
  }

  /**
   * Matches the class [actual] against the callable [expected]. A class used as a callable exposes only the first overload of
   * its constructor. When that overload does not match, each constructor overload is tried.
   */
  private fun matchClassAsCallable(expected: PyCallableType, actual: PyCallableType, matchContext: MatchContext): Optional<Boolean> {
    // Another constructor overload can also match, so the first overload is an arbitrary choice.
    val firstOverloadMatch = matchOnCopy(matchContext.withoutBoundSides()) { match(expected, actual, it) }
    if (firstOverloadMatch != Optional.of(false)) return firstOverloadMatch
    val constructorType = PyCallExpressionHelper.createCallableFromClass(actual as PyClassType, PyResolveContext.defaultContext(matchContext.context))
    // A failed match runs again on [matchContext], so that it records the breakdown.
    return if (constructorType is PyOverloadType) match(expected, constructorType, matchContext) else match(expected, actual, matchContext)
  }

  /**
   * Runs [body] on a copy of the substitutions and without a breakdown.
   * A successful match keeps the substitutions of the copy. A failed match leaves no trace in [matchContext].
   */
  private inline fun matchOnCopy(matchContext: MatchContext, body: (MatchContext) -> Optional<Boolean>): Optional<Boolean> {
    val substitutions = matchContext.mySubstitutions.copy(KeyImpl)
    val result = body(matchContext.withSubstitutions(substitutions))
    if (result == Optional.of(true)) {
      matchContext.mySubstitutions.replaceWith(substitutions, KeyImpl)
    }
    return result
  }

  private fun getActualReturnType(actual: PyCallableType, context: TypeEvalContext): PyType? {
    if (actual is PyCallableTypeImpl) {
      return actual.getReturnType(context)
    }
    val callable = actual.callable
    if (callable is PyFunction) {
      return PyUtil.getReturnTypeToAnalyzeAsCallType(callable, context)
    }
    return actual.getReturnType(context)
  }

  private fun widenUnionOfTuplesToTupleOfUnions(unionType: PyUnionType, elementCount: Int): PyTupleType? {
    val consistsOfSameSizeTuples =
      unionType.members.all { member -> member is PyTupleType && !member.isHomogeneous && elementCount == member.elementCount }
    if (!consistsOfSameSizeTuples) {
      return null
    }
    val newTupleElements = List(elementCount) { index ->
      unionType.members.asSequence()
        .filterIsInstance<PyTupleType>()
        .map { it.getElementType(index) }
        .toList()
        .let(PyUnionType::unionOrUnknown)
    }
    val tupleClass = (unionType.members.firstOrNull() as PyTupleType).pyClass
    return PyTupleType(tupleClass, newTupleElements, false)
  }

  private fun matchGenerics(expected: PyClassType, actual: PyClassType, context: MatchContext): Boolean {
    if (actual.isParameterized && expected.pyClass == actual.pyClass) {
      return matchGenericClassesParameterWise(expected, actual, context)
    }

    val expectedGenericType = findGenericDefinitionType(expected.pyClass, context.context)
    if (expectedGenericType != null) {
      val actualSubstitutions = collectTypeSubstitutions(actual, context.context)
      val concreteExpected: PyClassType =
        checkNotNull(substitute(expectedGenericType, actualSubstitutions, context.context) as PyClassType?)
      return matchGenericClassesParameterWise(expected, concreteExpected, context)
    }
    return true
  }

  // TODO Make it a part of PyClassType interface
  /**
   * Extract all type substitutions from a generic class instance. For instance, for the type of `x`
   *
   * <pre>`class Base[T1, T2]: ... class Sub[T3](Base[int, T3]): ... x: Sub[str] `</pre>
   *
   *
   * we should extract
   *
   * <pre>`T1@Base -> int T2@Base -> Sub@T3 Sub@T3 -> str `</pre>
   */
  fun collectTypeSubstitutions(classType: PyClassType, context: TypeEvalContext): GenericSubstitutions {
    val result = GenericSubstitutions()
    // Collect substitutions from ancestor classes. In the example above these are: T1@Base -> int and T2@Base -> Sub@T3
    for (provider in PyTypeProvider.EP_NAME.extensionList) {
      val substitutionsFromClassDefinition = provider.getGenericSubstitutions(classType.pyClass, context)
      for ((key, value) in substitutionsFromClassDefinition) {
        when (key) {
          is PyTypeVarType -> result.putTypeVar(key, Ref(value), KeyImpl)
          is PyTypeVarTupleType -> result.putTypeVarTuple(key, value as PyPositionalVariadicType, KeyImpl)
          is PyParamSpecType -> if (value is PyCallableParameterVariadicType)
            result.putParamSpec(key, value, KeyImpl)
        }
      }
      // Collect own type parameters. In the example above these are: Sub@T3 -> str
      val genericDefinitionType = provider.getGenericType(classType.pyClass, context) as? PyClassType
      // TODO Re-use PyTypeParameterMapping, at the moment C[*Ts] <- C leads to *Ts being mapped to *tuple[], which breaks inference later on
      if (genericDefinitionType != null) {
        val definitionTypeParameters = genericDefinitionType.typeArguments

        // Inside method bodies, where Self type can appear, we map class' own type parameters to themseleves,
        // not to consider them unbound. For instance, here
        //
        // class B[T]:...
        // class C[T2](B[T2]):
        //     attr: T
        //     def m(self):
        //         self.attr
        //
        // when collecting substitutions for `self` in `m`, we will map T@B -> T2@C, but T2@C -> T2@C.
        //
        // See Py3TypeTest.testApplyingSuperSubstitutionToBoundedGenericClass
        // and Py3TypeTest#testApplyingSuperSubstitutionToGenericClass
        when {
          classType is PySelfType -> {
            mapTypeParametersToSubstitutions(
              result, definitionTypeParameters, definitionTypeParameters,
              PyTypeParameterMapping.Option.MAP_UNMATCHED_EXPECTED_TYPES_TO_ANY
            )
          }
          !classType.isParameterized -> {
            for (typeParameter in definitionTypeParameters) {
              when (typeParameter) {
                is PyTypeVarType -> result.putTypeVar(typeParameter, Ref(PyAnyType.unknown), KeyImpl)
                is PyTypeVarTupleType -> result.putTypeVarTuple(typeParameter, null, KeyImpl)
                is PyParamSpecType -> result.putParamSpec(typeParameter, null, KeyImpl)
              }
            }
          }
          else -> {
            var elementTypes = classType.typeArguments
            var typeParameters = definitionTypeParameters

            if (shouldExpandElementwiseCollectionType(classType)) {
              /** treat tuples as `class tuple[_T_co#1, _T_co#2, ..., _T_co#n](Sequence[_T_co]): ...`. @see [expandTupleTypeParameters]. */
              val actualArguments = classType.typeArguments - definitionTypeParameters
              val expandedTypeParameters = expandTupleTypeParameters(definitionTypeParameters, actualArguments.size)
              if (expandedTypeParameters != null) {
                val unionTypes = actualArguments.flatMap { et -> if (et is PyUnpackedTupleType) et.elementTypes else listOf(et) }
                elementTypes = listOf(PyUnionType.unionOrUnknown(unionTypes)) + actualArguments
                typeParameters = definitionTypeParameters + expandedTypeParameters
              }
            }
            mapTypeParametersToSubstitutions(
              result, typeParameters, elementTypes,
              PyTypeParameterMapping.Option.MAP_UNMATCHED_EXPECTED_TYPES_TO_ANY
            )
          }
        }
      }
      if (result.typeVars.isNotEmpty() || result.typeVarTuples.isNotEmpty() || result.paramSpecs.isNotEmpty()) {
        return result
      }
    }
    return result
  }

  /** @see [expandTupleTypeParameters] */
  private fun shouldExpandElementwiseCollectionType(classType: PyClassType): Boolean {
    // The type arguments of a named tuple belong to its class, not to its elements.
    if (classType is PyTupleType && classType !is PyNamedTupleType) {
      return !classType.isHomogeneous
    }
    return false
  }

  /**
   * Creates [size] synthetic copies of the single type variable in [definitionTypeParameters].
   * Each copy gets the name `"<name>#<index>"` to keep the copies distinct. Returns null when the expansion is not possible.
   *
   * Note that Python tuple types are defined as `class tuple(Sequence[_T_co]): ...`. This models the upwards type hierarchy.
   * However, tuples can be used as `tuple[int, str]` which is not represented by that definition. The expansion will create additional
   * type variables for tuples that can be roughly understood as `class tuple[_T_co#1, _T_co#2](Sequence[_T_co]): ...`
   * with `_T_co = _T_co#1 | _T_co#2 | ... | _T_co#n`.
   *
   * Also note the explanations at the use-site of expanded type parameters: [ConstraintReducer.subtract]
   */
  internal fun expandTupleTypeParameters(definitionTypeParameters: List<PyType?>, size: Int): List<PyType?>? {
    if (definitionTypeParameters.size != 1 || size <= 1) {
      return null
    }
    val typeVar = definitionTypeParameters.single() as? PyTypeVarType ?: return null
    val result = ArrayList<PyType?>(size)
    for (index in 1..size) {
      result.add(
        @Suppress("UNCHECKED_CAST") // cast is necessary to select the correct constructor
        PyTypeVarTypeImpl(
          "${typeVar.name}#$index",
          typeVar.constraints,
          typeVar.bound,
          typeVar.defaultType as Ref<PyType>?,
          typeVar.variance
        )
          .withScopeOwner(typeVar.scopeOwner)
          .withDeclarationElement(typeVar.declarationElement)
      )
    }
    return result
  }

  @ApiStatus.Internal
  fun findGenericDefinitionType(pyClass: PyClass, isDefinition: Boolean, context: TypeEvalContext): PyClassType? {
    val genericDefinitionType = findGenericDefinitionType(pyClass, context) ?: return null
    if (isDefinition) genericDefinitionType.toClass()
    return genericDefinitionType
  }

  @JvmStatic
  @ApiStatus.Internal
  fun findGenericDefinitionType(pyClass: PyClass, context: TypeEvalContext): PyClassType? {
    return PyTypeProvider.EP_NAME.computeSafeIfAny {
      (it.getGenericType(pyClass, context) as? PyClassType)?.takeIf { definitionType -> definitionType.isParameterized }
    }
  }

  private fun matchGenericClassesParameterWise(
    expected: PyClassType,
    actual: PyClassType,
    context: MatchContext,
  ): Boolean {
    if (expected == actual) {
      return true
    }
    if (expected.pyClass != actual.pyClass) {
      return false
    }
    val expectedElementTypes = expected.typeArguments
    val actualElementTypes = actual.typeArguments
    if (context.reversedSubstitutions) {
      // The swap of the sides also swaps the bound sides of the type variables, so they are not recorded.
      return matchTypeParameters(actual, actualElementTypes, expectedElementTypes, context.resetSubstitutions().withoutBoundSides())
    }
    else {
      return matchTypeParameters(expected, expectedElementTypes, actualElementTypes, context)
    }
  }

  private fun matchTypeParameters(
    genericType: PyClassType?,
    expectedTypeParameters: List<PyType?>,
    actualTypeParameters: List<PyType?>,
    context: MatchContext,
  ): Boolean {
    if (Registry.`is`("python.subtypechecks.respect.variance")) {
      return matchTypeParametersRespectVariance(genericType, expectedTypeParameters, actualTypeParameters, context)
    }
    else {
      return matchTypeParametersIgnoreVariance(genericType, expectedTypeParameters, actualTypeParameters, context)
    }
  }

  private fun matchTypeParametersIgnoreVariance(
    genericType: PyClassType?,
    expectedTypeParameters: List<PyType?>,
    actualTypeParameters: List<PyType?>,
    context: MatchContext,
  ): Boolean {
    val mapping = PyTypeParameterMapping.mapByShape(expectedTypeParameters, actualTypeParameters, USE_DEFAULTS)
    if (mapping == null) {
      return false
    }
    var allMatched = true
    for ((typeArgIndex, pair) in mapping.mappedTypes.withIndex()) {
      // Record the per-argument frame (naming the type variable + owner when resolvable, else the position; expected
      // = the target's arg, `first`) so the breakdown names and drills in even on this variance-ignoring path; the
      // match direction still respects reversedSubstitutions.
      // The type parameter only names the breakdown frame, so skip the lookup on the plain matching path.
      val typeParameter = if (context.diagnostics != null) findTypeParameter(genericType, typeArgIndex, context) else null
      val matched = recordTypeArgumentFrame(context, typeArgIndex, typeParameter, genericType, pair.getFirst(), pair.getSecond()) {
        (if (context.reversedSubstitutions) match(pair.getSecond(), pair.getFirst(), context)
         else match(pair.getFirst(), pair.getSecond(), context)).getOrDefault(true)
      }
      if (!matched) {
        // While collecting a breakdown, keep going to explain every incompatible type argument, not just the first.
        if (context.diagnostics == null) return false
        allMatched = false
      }
    }
    return allMatched
  }

  private fun matchTypeParametersRespectVariance(
    genericType: PyClassType?,
    expectedTypeParameters: List<PyType?>,
    actualTypeParameters: List<PyType?>,
    context: MatchContext,
  ): Boolean {
    val mapping = PyTypeParameterMapping.mapByShape(expectedTypeParameters, actualTypeParameters, USE_DEFAULTS) ?: return false
    var allMatched = true
    for ((typeArgIndex, pair) in mapping.mappedTypes.withIndex()) {
      val (first, second) = pair
      val typeParameter = findTypeParameter(genericType, typeArgIndex, context)
      val variance = if (typeParameter == null) PyVariance.COVARIANT else getDeclaredOrInferredVariance(typeParameter, context.context)

      val matched = if (context.reversedSubstitutions)
        matchCapturedType(typeParameter, genericType, typeArgIndex, variance, second, first, context)
      else
        matchCapturedType(typeParameter, genericType, typeArgIndex, variance, first, second, context)
      if (!matched) {
        // While collecting a breakdown, keep going to explain every incompatible type argument, not just the first.
        if (context.diagnostics == null) return false
        allMatched = false
      }
    }
    return allMatched
  }

  /**
   * Wraps [body] in the "Type argument N has an incompatible type" frame for the type argument [typeArgIndex].
   * [expected]/[actual] are the argument's types at this level (in display orientation — expected is the target's,
   * regardless of which direction [body] matches), recorded so the breakdown can drill in readably.
   */
  private inline fun recordTypeArgumentFrame(
    context: MatchContext,
    typeArgIndex: Int,
    typeParameter: PyTypeParameterType?,
    genericType: PyClassType?,
    expected: PyType?,
    actual: PyType?,
    body: () -> Boolean,
  ): Boolean =
    recordFrameBool(context, {
      // Name the parameter and its owner (`` `T` of `A` ``) when they can be resolved — the owner as a clickable
      // reference, the type variable as a plain code span — else fall back to the 1-based position.
      val name = typeParameter?.name
      val ownerClass = genericType?.pyClass
      if (name != null && ownerClass != null)
        PyPsiBundle.problemMessage("INSP.type.checker.breakdown.type.argument.named",
                                   name, PyInspectionMessages.CodifiedParam.ofReference(ownerClass))
      else
        PyPsiBundle.problemMessage("INSP.type.checker.breakdown.type.argument", typeArgIndex + 1)
    }, {
      // Record the argument's types at this level (display orientation: expected is the target's) so the prose
      // breakdown can drill in readably (`expected set[int], but got set[None]`).
      PyMismatchStep.TypeArgument(typeArgIndex + 1, codifiedType(context, actual), codifiedType(context, expected),
                                  genericType?.pyClass?.let { PyInspectionMessages.CodifiedParam.ofReference(it) },
                                  typeParameter?.name)
    }, body)

  /**
   * The declared type parameter at [typeArgumentIndex] of [genericType]'s class, or null when there isn't one
   * (no generic class, a plain tuple, or an index past the declared parameters). Used both to find the
   * variance and to name the parameter in breakdowns.
   */
  private fun findTypeParameter(
    genericType: PyClassType?,
    typeArgumentIndex: Int,
    context: MatchContext,
  ): PyTypeParameterType? {
    if (genericType == null) return null
    if (genericType is PyTupleType && genericType !is PyNamedTupleType) return null
    val genericDefType = findGenericDefinitionType(genericType.pyClass, context.context)
    return genericDefType?.typeArguments?.getOrNull(typeArgumentIndex) as? PyTypeParameterType
  }

  private fun matchCapturedType(
    typeParameter: PyTypeParameterType?,
    genericType: PyClassType?,
    typeArgIndex: Int,
    variance: PyVariance,
    expectedType: PyType?,
    actualType: PyType?,
    context: MatchContext,
  ): Boolean {
    if (expectedType is PyTypeParameterType && actualType is PyTypeParameterType) {
      return recordTypeArgumentFrame(context, typeArgIndex, typeParameter, genericType, expectedType, actualType) { match(expectedType, actualType, context).getOrElse { false } }
    }

    return when (variance) {
      PyVariance.INVARIANT -> matchInvariant(
        expectedType, actualType, context,
        inFrame = { body -> recordTypeArgumentFrame(context, typeArgIndex, typeParameter, genericType, expectedType, actualType, body) },
      ) {
        recordLeaf(context, {
          // The prose form only earns the educational "even though … is a subtype of …" clause here, on the
          // surprising path: the forward leg already succeeded, so the actual argument IS a
          // subtype of the expected one and invariance is the sole reason. Requires the owner class.
          val ownerClass = genericType?.pyClass
          if (ownerClass != null)
            PyMismatchStep.Invariant(typeParameter?.name ?: (typeArgIndex + 1).toString(),
                                     PyInspectionMessages.CodifiedParam.ofReference(ownerClass),
                                     codifiedType(context, actualType), codifiedType(context, expectedType),
                                     readOnlyAlternativeFor(ownerClass, typeArgIndex))
          else null
        }) {
          // Name the offending type variable and its owner (e.g. "`_T` of `list`"); fall back to the 1-based
          // position only if the declared parameter can't be resolved (it always can in the invariant case).
          // The owner class is rendered as a clickable reference; the type variable stays a plain code span
          // (the tooltip link handler resolves only classes and functions, so a type-variable link is dead).
          val typeVarName = typeParameter?.name ?: (typeArgIndex + 1).toString()
          val ownerClass = genericType?.pyClass
          val owner: Any = if (ownerClass != null) PyInspectionMessages.CodifiedParam.ofReference(ownerClass) else ""
          PyPsiBundle.problemMessage("INSP.type.checker.breakdown.type.argument.invariant",
                                     typeVarName, owner,
                                     codifiedType(context, actualType), codifiedType(context, expectedType))
        }
      }
      PyVariance.COVARIANT -> recordTypeArgumentFrame(context, typeArgIndex, typeParameter, genericType, expectedType, actualType) { match(expectedType, actualType, context).getOrElse { false } }
      PyVariance.CONTRAVARIANT -> recordTypeArgumentFrame(context, typeArgIndex, typeParameter, genericType, expectedType, actualType) {
        match(actualType, expectedType, context.reverseSubstitutions()).getOrElse { false }
      }
      PyVariance.BIVARIANT -> recordTypeArgumentFrame(context, typeArgIndex, typeParameter, genericType, expectedType, actualType) { match(expectedType, actualType, context).getOrElse { false } }
      else -> false
    }
  }

  /**
   * Matches [actual] with [expected] at an invariant position, where each must be assignable to the other.
   * [inFrame] runs the forward leg under the frame of the position, so a failure there keeps its own reason.
   * When only the reverse leg fails, [actual] is a strict subtype, and its reason would read backwards
   * ("int is not assignable to bool"). So the reverse leg records nothing, and [recordInvariance] records the reason.
   */
  private inline fun matchInvariant(
    expected: PyType?,
    actual: PyType?,
    context: MatchContext,
    inFrame: (body: () -> Boolean) -> Boolean,
    recordInvariance: () -> Unit,
  ): Boolean {
    if (expected is PyTypeParameterType && actual is PyTypeParameterType) {
      return inFrame { match(expected, actual, context).getOrElse { false } }
    }
    if (!inFrame { match(expected, actual, context).getOrElse { false } }) {
      return false
    }
    val sameType = isUnboundTypeParameterOnActualSide(expected, context) ||
                   withoutRecording(context) { match(actual, expected, context).getOrElse { false } }
    if (!sameType) {
      recordInvariance()
    }
    return sameType
  }

  /**
   * Returns true if [type] is a type parameter that the reverse leg of an invariance check would see on its actual side.
   * The forward leg has already bound it. [matchImpl] treats such a [PyTypeVarType] as unknown (see [containsAny]).
   * A [PyTypeVarTupleType] or a [PyParamSpecType] gets the same treatment here, because the dedicated matchers
   * for a positional variadic or a `Concatenate` on the expected side run before that check and reject it.
   */
  private fun isUnboundTypeParameterOnActualSide(type: PyType?, context: MatchContext): Boolean {
    return !context.reversedSubstitutions && (type is PyTypeVarType || type is PyTypeVarTupleType || type is PyParamSpecType)
  }

  private fun matchNumericTypes(expected: PyType?, actual: PyType?): Boolean {
    if (expected is PyClassType && actual is PyClassType) {
      val superName = expected.pyClass.name
      val subName = actual.pyClass.name
      val subIsBool = "bool" == subName
      val subIsInt = PyNames.TYPE_INT == subName
      val subIsLong = PyNames.TYPE_LONG == subName
      val subIsFloat = PyNames.TYPE_FLOAT == subName
      val subIsComplex = PyNames.TYPE_COMPLEX == subName
      if (superName == null || subName == null ||
          isSameQualifiedClass(expected.pyClass, actual.pyClass) ||
          (PyNames.TYPE_INT == superName && subIsBool) ||
          ((PyNames.TYPE_LONG == superName || PyNames.ABC_INTEGRAL == superName) && (subIsBool || subIsInt)) ||
          ((PyNames.TYPE_FLOAT == superName || PyNames.ABC_REAL == superName) && (subIsBool || subIsInt || subIsLong)) ||
          ((PyNames.TYPE_COMPLEX == superName || PyNames.ABC_COMPLEX == superName) && (subIsBool || subIsInt || subIsLong || subIsFloat)) ||
          (PyNames.ABC_NUMBER == superName && (subIsBool || subIsInt || subIsLong || subIsFloat || subIsComplex))
      ) {
        return true
      }
    }
    return false
  }

  /**
   * Compares an overload type against the bound `__call__` type of a callable class or protocol.
   * Both types match like intersections of their items.
   */
  private fun matchOverloadWithCallable(
    overloadType: PyOverloadType,
    callableType: PyClassLikeType,
    matchContext: MatchContext,
    expectedIsOverload: Boolean,
  ): Boolean {
    // Any overload can match, so the choice of an overload is arbitrary.
    val context = matchContext.withoutBoundSides()
    val resolveContext = PyResolveContext.defaultContext(context.context)
    val resolveResults = callableType.resolveMember(PyNames.CALL, null, AccessDirection.READ, resolveContext)
    if (resolveResults.isNullOrEmpty()) {
      return false
    }

    // All overloads of `__call__`, not only the first one, bound to the instance.
    val callType = PyTypeUtil.getTypeOfBoundMember(callableType, resolveResults, context.context)

    if (callType !is PyOverloadType && callType !is PyCallableType) {
      return false
    }
    // Each expected item needs some actual item, so an overloaded `__call__` on the expected side spreads over its items first.
    return when {
      expectedIsOverload -> matchAllMembers(overloadType, overloadType.items, callType, context)
      callType is PyOverloadType -> matchAllMembers(callType, callType.items, overloadType, context)
      callType is PyCallableType -> matchSingleCallableAgainstOverloads(callType, overloadType, context)
      else -> false
    }
  }

  /**
   * Decides whether the overload type [actual] matches the single callable [expected].
   *
   * Some overload item must accept each call that [expected] accepts.
   * First, the check looks for one item that matches all of [expected], as [matchAnyMember] does.
   * When no item matches, each union parameter of [expected] splits into its members.
   * Then each combination of the members must match some item.
   * Thus the items `(x: int) -> int` and `(x: str) -> str` match `(x: int | str) -> int | str`.
   *
   * The split keeps the arity of [expected]. Items that cover an optional parameter by their arity do not match.
   * Above [MAX_OVERLOAD_PARAMETER_COMBINATIONS] combinations, the result is the result of [matchAnyMember].
   * Each combination is an independent call, so it matches on its own copy of the substitutions.
   * The split keeps none of these substitutions.
   */
  private fun matchSingleCallableAgainstOverloads(
    expected: PyCallableType,
    actual: PyOverloadType,
    context: MatchContext,
  ): Boolean {
    if (matchAnyMember(expected, actual, actual.items, context, onCopy = true)) return true

    val combinations = unionParameterCombinations(expected, context.context) ?: return false
    val typeParameters = expected.getTypeParameters(context.context)
    val returnType = expected.getReturnType(context.context)
    return combinations.all { parameters ->
      val combination = PyCallableTypeImpl(typeParameters, PyCallableParameterListTypeImpl(parameters), returnType,
                                           expected.callable, expected.modifier)
      val combinationContext = context.withSubstitutions(context.mySubstitutions.copy(KeyImpl))
      matchAnyMember(combination, actual, actual.items, combinationContext, onCopy = true)
    }
  }

  /**
   * Returns each combination of the members of the union parameters of [callable].
   * Returns `null` when [callable] has no union parameter, or more than [MAX_OVERLOAD_PARAMETER_COMBINATIONS] combinations.
   */
  private fun unionParameterCombinations(callable: PyCallableType, context: TypeEvalContext): List<List<PyCallableParameter>>? {
    val parameters = callable.getParameters(context) ?: return null
    val variants = parameters.map { parameter ->
      distributableUnionMembers(parameter, context)?.map { withParameterType(parameter, it) } ?: listOf(parameter)
    }
    var count = 1
    for (parameterVariants in variants) {
      // The same as `count * parameterVariants.size > MAX_OVERLOAD_PARAMETER_COMBINATIONS`, with no overflow.
      if (parameterVariants.size > MAX_OVERLOAD_PARAMETER_COMBINATIONS / count) return null
      count *= parameterVariants.size
    }
    if (count == 1) return null
    return variants.fold(listOf<List<PyCallableParameter>>(emptyList())) { prefixes, parameterVariants ->
      prefixes.flatMap { prefix -> parameterVariants.map { prefix + it } }
    }
  }

  private fun distributableUnionMembers(parameter: PyCallableParameter, context: TypeEvalContext): List<PyType?>? {
    if (parameter.isSelf || parameter.isPositionalContainer || parameter.isKeywordContainer ||
        parameter.isPositionOnlySeparator || parameter.isKeywordOnlySeparator) {
      return null
    }
    val type = parameter.getArgumentType(context)
    return if (type is PyUnionType && type.members.size > 1) type.members.toList() else null
  }

  private fun withParameterType(parameter: PyCallableParameter, type: PyType?): PyCallableParameter {
    return PyCallableParameterImpl(
      parameter.name,
      Ref.create(type),
      parameter.defaultValue,
      parameter.defaultValueText,
      parameter.parameter,
      parameter.isPositionalContainer,
      parameter.isKeywordContainer,
      parameter.isSelf,
      parameter.isKeywordOnlySeparator,
      parameter.isPositionOnlySeparator,
      parameter.declarationElement,
    )
  }

  @JvmOverloads
  @OptIn(ExperimentalContracts::class)
  fun PyType?.containsAny(genericsAreUnknown: Boolean = true, context: TypeEvalContext): Boolean {
    contract {
      returns(false) implies (this@containsAny != null)
    }
    // TODO Don't consider other type parameters unknown (PY-85653)
    // Since Self is always bound, don't consider it unknown, e.g. in Py3TypeCheckerInspectionTest.testSelfAssignedToOtherTypeBad
    if (this.isAnyOrUnknown || (genericsAreUnknown && this is PyTypeParameterType && (this !is PySelfType))) {
      return true
    }
    return when (this) {
      is PyUnionType -> {
        if (!PyUnionType.isStrictSemanticsEnabled()) {
          members.any { it.containsAny(genericsAreUnknown, context) }
        }
        else members.all { it.containsAny(genericsAreUnknown, context) }
      }
      is PyUnsafeUnionType -> {
        members.any { it.containsAny(genericsAreUnknown, context) }
      }
      is PyIntersectionType -> {
        members.any { it.containsAny(genericsAreUnknown, context) }
      }
      else -> false
    }
  }

  @Deprecated("use containsAny", ReplaceWith("type.containsAny(context = context)"))
  @OptIn(ExperimentalContracts::class)
  @JvmStatic
  fun isUnknown(type: PyType?, context: TypeEvalContext): Boolean {
    contract {
      returns(false) implies (type != null)
    }
    return type.containsAny(context = context)
  }

  @Deprecated("use containsAny", ReplaceWith("type.containsAny(genericsAreUnknown, context)"))
  @OptIn(ExperimentalContracts::class)
  @JvmStatic
  fun isUnknown(type: PyType?, genericsAreUnknown: Boolean, context: TypeEvalContext): Boolean {
    contract {
      returns(false) implies (type != null)
    }
    return type.containsAny(genericsAreUnknown, context)
  }

  @JvmStatic
  fun getSubstitutionsWithUnresolvedReturnGenerics(
    callableType: PyCallableType,
    returnType: PyType?,
    substitutions: GenericSubstitutions?,
    context: TypeEvalContext,
  ): GenericSubstitutions {
    val substitutions = substitutions ?: GenericSubstitutions()

    val typeParameters = callableType.getTypeParameters(context).orEmpty()
    typeParameters.forEach { typeParameter ->
      when (typeParameter) {
        is PyTypeVarType -> {
          @Suppress("UNCHECKED_CAST")
          substitutions.putTypeVar(typeParameter, typeParameter.defaultType as Ref<PyType?>?, KeyImpl, true)
        }
        is PyTypeVarTupleType -> {
          substitutions.putTypeVarTuple(typeParameter, Ref.deref(typeParameter.defaultType), KeyImpl, true)
        }
        is PyParamSpecType -> {
          substitutions.putParamSpec(typeParameter, Ref.deref(typeParameter.defaultType) as? PyCallableParameterVariadicType, KeyImpl, true)
        }
      }
    }

    // Restrict defaulting to `callableType`-scoped type parameters.
    val resolvableTypeParams = GenericsImpl()
    val callable = callableType.callable
    if (callable != null) {
      callableType.getParameters(context)?.forEach { parameter ->
        collectGenerics(parameter.getArgumentType(context), context, resolvableTypeParams)
      }
      resolvableTypeParams.typeVars.removeAll { it.scopeOwner !== callable }
      resolvableTypeParams.typeVarTuples.removeAll { it.scopeOwner !== callable }
      resolvableTypeParams.paramSpecs.removeAll { it.scopeOwner !== callable }
    }

    return substituteUnboundTypeVarsWithDefaultOrAny(returnType, resolvableTypeParams, substitutions, context)
  }

  private fun substituteUnboundTypeVarsWithDefaultOrAny(
    targetType: PyType?,
    resolvableTypeParams: Generics,
    substitutions: GenericSubstitutions?,
    context: TypeEvalContext,
  ): GenericSubstitutions {
    val existingSubstitutions = substitutions ?: GenericSubstitutions()
    val requiredTypeParams = targetType.collectGenerics(context)
    // TODO Handle unmatched TypeVarTuples here as well
    if (requiredTypeParams.typeVars.isEmpty() && requiredTypeParams.paramSpecs.isEmpty()) {
      return existingSubstitutions
    }

    for (typeVar in requiredTypeParams.typeVars) {
      val isResolvable = resolvableTypeParams.typeVars.contains(typeVar) ||
                         resolvableTypeParams.typeVars.contains(typeVar.invert())
      val isAlreadyBound = existingSubstitutions.typeVars.containsKey(typeVar) ||
                           existingSubstitutions.typeVars.containsKey(typeVar.invert())
      if (isResolvable && !isAlreadyBound) {
        if (typeVar.defaultType != null) {
          @Suppress("UNCHECKED_CAST")
          existingSubstitutions.putTypeVar(typeVar, typeVar.defaultType as Ref<PyType?>?, KeyImpl)
        }
        else {
          existingSubstitutions.putTypeVar(typeVar, Ref.create<PyType?>(PyAnyType.unknown), KeyImpl)
        }
      }
    }
    for (paramSpecType in requiredTypeParams.paramSpecs) {
      val isResolvable = resolvableTypeParams.paramSpecs.contains(paramSpecType)
      val isAlreadyBound = existingSubstitutions.paramSpecs.containsKey(paramSpecType)
      if (isResolvable && !isAlreadyBound) {
        if (paramSpecType.defaultType != null) {
          existingSubstitutions.putParamSpec(paramSpecType, Ref.deref(paramSpecType.defaultType) as? PyCallableParameterVariadicType, KeyImpl)
        }
        else {
          existingSubstitutions.putParamSpec(paramSpecType, PyCallableParameterListTypeImpl(
            listOf(PyCallableParameterImpl.positionalContainerNonPsi("args", PyAnyType.unknown),
            PyCallableParameterImpl.keywordContainerNonPsi("kwargs", PyAnyType.unknown))), KeyImpl
          )
        }
      }
    }
    return existingSubstitutions
  }


  private fun <T : PyInstantiableType<T>> PyInstantiableType<T>.invert(): T {
    return if (isDefinition) toInstance() else toClass()
  }

  @JvmStatic
  fun PyType?.hasGenerics(context: TypeEvalContext): Boolean {
    return !this.collectGenerics(context).isEmpty
  }

  @JvmStatic
  @ApiStatus.Internal
  fun PyType?.collectGenerics(context: TypeEvalContext): Generics {
    val result = GenericsImpl()
    collectGenerics(this, context, result)
    return result
  }

  private fun collectGenerics(
    type: PyType?,
    context: TypeEvalContext,
    generics: GenericsImpl,
  ) {
    PyRecursiveTypeVisitor.traverse(type, context, object : PyTypeTraverser() {
      override fun visitPyTypeVarType(typeVarType: PyTypeVarType): PyRecursiveTypeVisitor.Traversal? {
        generics.typeVars.add(typeVarType)
        return super.visitPyTypeVarType(typeVarType)
      }

      override fun visitPyTypeVarTupleType(typeVarTupleType: PyTypeVarTupleType): PyRecursiveTypeVisitor.Traversal? {
        generics.typeVarTuples.add(typeVarTupleType)
        return super.visitPyTypeVarTupleType(typeVarTupleType)
      }

      override fun visitPySelfType(selfType: PySelfType): PyRecursiveTypeVisitor.Traversal {
        generics.self = selfType
        return super.visitPySelfType(selfType)
      }

      override fun visitPyParamSpecType(paramSpecType: PyParamSpecType): PyRecursiveTypeVisitor.Traversal {
        generics.paramSpecs.add(paramSpecType)
        return super.visitPyParamSpecType(paramSpecType)
      }

      override fun visitPyTypeParameterType(typeParameterType: PyTypeParameterType): PyRecursiveTypeVisitor.Traversal {
        // Record a type variable in its instance form, so that a variable used both as `T` and as `type[T]`
        // is the same parameter rather than two distinct ones
        val normalized = if (typeParameterType is PyTypeVarType && typeParameterType.isDefinition)
          typeParameterType.toInstance()
        else
          typeParameterType
        generics.allTypeParameters.add(normalized)
        return PyRecursiveTypeVisitor.Traversal.PRUNE
      }
    })
  }

  /**
   * All type parameters in the given type are substituted according to the given substitutions mapping.
   * While doing so, inserted tuple literals are widened when substituted into a generic class.
   * TODO: PY-90853
   */
  @JvmStatic
  fun substitute(
    type: PyType?,
    substitutions: GenericSubstitutions,
    context: TypeEvalContext,
  ): PyType? = substituteImpl(type, substitutions, context, false)

  /**
   * Does the same as [substitute], but replaces a type variable with `Unknown` when the substitutions for it are cyclic,
   * for example `{T: U, U: T}` from `class C[T = U, U = T]`. [substitute] keeps the type variable in that case.
   *
   * Call it for the return type of a call, where each type variable must have a final type.
   * Use [substitute] where a type variable can stay in the result, for example in the type of a declaration.
   *
   * [PyCloningTypeVisitor] finds some of these cycles first and returns `Unknown` for them.
   * With [substitute], the type of a call then depends on which cycle guard finds the cycle.
   */
  @JvmStatic
  @ApiStatus.Internal
  fun substituteCallResult(
    type: PyType?,
    substitutions: GenericSubstitutions,
    context: TypeEvalContext,
  ): PyType? = substituteImpl(type, substitutions, context, true)

  private fun substituteImpl(
    type: PyType?,
    substitutions: GenericSubstitutions,
    context: TypeEvalContext,
    unknownOnTypeParameterCycle: Boolean,
  ): PyType? {
    ProgressManager.checkCanceled()
    return PyCloningTypeVisitor.clone(type, object : PyCloningTypeVisitor(context) {
      // Type variables currently being expanded along the active substitution path. A substitution map can be
      // mutually recursive (e.g. {T: S, S: T}) or self-referential (e.g. {T: list[T]}), and the transformations
      // below (toClass/invert/deref) create fresh-but-equal PyTypeVarType instances, so PyCloningTypeVisitor's
      // identity-based cycle guard never trips on them. This equality-based, path-scoped set breaks such cycles
      // to avoid a StackOverflowError.
      val typeVarsBeingSubstituted = HashSet<PyTypeVarType>()

      // The same guard for TypeVarTuples, for example {Ts: *tuple[*Ts]} from the invalid default in `class C[*Ts = *tuple[*Ts]]`.
      val typeVarTuplesBeingSubstituted = HashSet<PyTypeVarTupleType>()

      fun flattenUnpackedTuple(type: PyType?): List<PyType?> {
        return if (type is PyUnpackedTupleType && !type.isUnbound) {
          type.elementTypes
        }
        else listOf(type)
      }

      override fun visitPyUnpackedTupleType(unpackedTupleType: PyUnpackedTupleType): PyType {
        return PyUnpackedTupleTypeImpl(
          unpackedTupleType.elementTypes.flatMap {
            flattenUnpackedTuple(clone(it))
          },
          unpackedTupleType.isUnbound)
      }

      override fun visitPyTypeVarTupleType(typeVarTupleType: PyTypeVarTupleType): PyType? {
        if (typeVarTupleType !in substitutions.typeVarTuples) {
          return typeVarTupleType
        }
        val substitution = substitutions.typeVarTuples[typeVarTupleType]
        if (typeVarTupleType != substitution && substitution.hasGenerics(context)) {
          if (!typeVarTuplesBeingSubstituted.add(typeVarTupleType)) {
            return typeVarTupleType
          }
          try {
            return clone(substitution)
          }
          finally {
            typeVarTuplesBeingSubstituted.remove(typeVarTupleType)
          }
        }
        // TODO This should happen in getSubstitutionsWithUnresolvedReturnGenerics, but it won't work for inherited constructors
        //   as in testVariadicGenericCheckTypeAliasesRedundantParameter, investigate why
        // Replace unknown TypeVarTuples by *tuple[Any, ...] instead of plain Any
        return substitution ?: PyUnpackedTupleTypeImpl.UNSPECIFIED
      }

      override fun visitPyTypeVarType(typeVarType: PyTypeVarType): PyType? {
        // Normalize to the instance form so that the `type[T]` (definition) and `T` (instance) variants produced by
        // the substitution transformations below map to the same cycle key.
        val cycleKey = if (typeVarType.isDefinition) typeVarType.toInstance() else typeVarType
        if (!typeVarsBeingSubstituted.add(cycleKey)) {
          // Reached this type variable again while still expanding it: the substitution map is cyclic.
          // Call-result substitution uses Unknown, as PyCloningTypeVisitor does for identity-based cycles.
          return if (unknownOnTypeParameterCycle) PyAnyType.unknown else typeVarType
        }
        try {
          // Both mappings of kind {T: T2} (and no mapping for T2) and {T: T} mean the substitution process should stop for T.
          // The first one occurs in the situations like
          //
          // def f(x: T1) -> T1: ...
          // def g(y: T2): f(y)
          //
          // when we're inferring the return type of "g".
          // The second is a plug for type hints like
          //
          // def g() -> Callable[[T], T]
          //
          // where we want to prevent replacing T with Any, even though it cannot be inferred at a call site.
          if (typeVarType !in substitutions.typeVars && typeVarType.invert() !in substitutions.typeVars) {
            val substitution = substitutions.typeVars.keys.firstOrNull { typeVarType2 ->
              typeVarType2.declarationElement != null && (typeVarType.scopeOwner == null || (typeVarType2.scopeOwner === typeVarType.scopeOwner))
              && typeVarType2.declarationElement == typeVarType.declarationElement
            } ?: PyAnyType.unknown

            if (!substitution.isUnknown) {
              return clone(substitution)
            }
            return typeVarType
          }
          val substitutionRef = substitutions.typeVars[typeVarType]
          var substitution = substitutionRef.derefOrUnknown()
          if (substitutionRef == null) {
            val invertedTypeVar: PyInstantiableType<*> = typeVarType.invert()
            val invertedSubstitution = substitutions.typeVars[invertedTypeVar]?.get() as? PyInstantiableType<*>
            if (invertedSubstitution != null && !invertedSubstitution.isUnknown) {
              substitution = invertedSubstitution.invert()
            }
          }
          if (substitution is PyTypeVarType) {
            val sameScopeSubstitution = substitutions.typeVars.keys.firstOrNull { typeVarType2 ->
              (typeVarType2 != substitution) && typeVarType2.declarationElement != null && typeVarType2.declarationElement == substitution.declarationElement
              && typeVarType2.scopeOwner === substitution.scopeOwner
            }

            if (sameScopeSubstitution != null && substitution.defaultType != null) {
              return clone(sameScopeSubstitution)
            }
          }
          // Keep the class-object form when the type variable stands for `type[T]`, so that e.g.
          // `Alias = type[T]` parameterized with `int` yields `type[int]`, not `int` (PY-60614).
          if (typeVarType.isDefinition && substitution is PyInstantiableType<*> && !substitution.isDefinition) {
            substitution = substitution.toClass()
          }
          // TODO remove !typeVar.equals(substitution) part, it's necessary due to the logic in unifyReceiverWithParamSpecs
          if ((typeVarType != substitution) && (substitution !is PySelfType) && substitution.hasGenerics(context)) {
            return clone(substitution)
          }
          return substitution
        }
        finally {
          typeVarsBeingSubstituted.remove(cycleKey)
        }
      }

      override fun visitPyParamSpecType(paramSpecType: PyParamSpecType): PyType? {
        if (paramSpecType !in substitutions.paramSpecs) {
          val sameScopeSubstitution = substitutions.paramSpecs.keys.firstOrNull { typeVarType ->
            typeVarType.declarationElement != null && typeVarType.declarationElement == paramSpecType.declarationElement
            && (paramSpecType.scopeOwner == null || typeVarType.scopeOwner === paramSpecType.scopeOwner)
          }

          if (sameScopeSubstitution != null) {
            return clone(sameScopeSubstitution)
          }
          return paramSpecType
        }
        val substitution = substitutions.paramSpecs[paramSpecType]
        if (substitution != null && (substitution != paramSpecType) && substitution.hasGenerics(context)) {
          return clone(substitution)
        }
        // TODO For ParamSpecs, replace Any with (*args: Any, **kwargs: Any) as it's a logical "wildcard" for this kind of type parameter
        return substitution ?: PyAnyType.unknown
      }

      override fun visitPySelfType(selfType: PySelfType): PyType {
        val qType = substitutions.selfType ?: return selfType
        val selfScopeClassType = selfType.scopeClassType
        // An enum member has a value-refined literal type (`Literal[E.a]`), but `Self` denotes the enum class itself
        val normalizedQType = if (qType is PyLiteralType && qType.enumMemberName != null)
          PyClassTypeImpl(qType.pyClass, false)
        else
          qType

        val result = if (selfScopeClassType.isDefinition) normalizedQType.toClass() else normalizedQType.toInstance()

        // If qualifier type does not match Self's scope class, Self was probably inferred from a different context
        // (e.g. protocol matching for a parameter type) and should be preserved as-is.
        return if (match(selfScopeClassType, result, context)) result else selfType
      }

      override fun visitPyClassType(classType: PyClassType): PyType? {
        if (!classType.isParameterized) {
          return super.visitPyClassType(classType)
        }
        val clonedClassType = PyCollectionTypeImpl(
          classType.pyClass, classType.isDefinition,
          substituteTypeArguments(classType.typeArguments)
        )
        return if (classType is PyClassTypeImpl) classType.withUserDataCopy(clonedClassType) else clonedClassType
      }

      fun substituteTypeArguments(typeArguments: List<PyType?>): List<PyType?> {
        return typeArguments.flatMap { typeArg ->
          flattenUnpackedTuple(clone<PyType>(typeArg))
        }
      }

      /**
       * The items are substituted through [substitute] rather than through this visitor, so that the
       * parameterized TypedDict holds the substitutions it needs rather than the traversal that produced it, and each
       * item is substituted on a traversal of its own once something asks for it.
       */
      override fun visitPyTypedDictType(typedDictType: PyTypedDictType): PyType {
        return PyTypedDictType(
          typedDictType.name,
          { evalContext ->
            typedDictType.fields(evalContext).mapValues { (_, field) ->
              PyTypedDictType.FieldTypeAndTotality(
                field.value,
                substitute(field.type, substitutions, evalContext),
                field.qualifiers,
              )
            }
          },
          typedDictType.pyClass,
          typedDictType.isDefinition,
          typedDictType.declarationElement,
          typedDictType.isClosed,
          { evalContext ->
            val extraItems = typedDictType.extraItems(evalContext)
            PyTypedDictType.FieldTypeAndTotality(
              extraItems.value,
              substitute(extraItems.type, substitutions, evalContext),
              extraItems.qualifiers,
            )
          },
          typedDictType.declaredTypeParameters,
          substituteTypeArguments(typedDictType.typeArgumentsOrDeclaredParameters.orEmpty()),
        )
      }

      override fun visitPyNamedTupleType(namedTupleType: PyNamedTupleType): PyType {
        return namedTupleType.mapTypes({ clone(it) }, { substituteTypeArguments(it) })
      }

      override fun visitPyTupleType(tupleType: PyTupleType): PyType {
        val tupleClass = tupleType.pyClass
        val oldElementTypes = if (tupleType.isHomogeneous) listOf(tupleType.iteratedItemType)
        else
          tupleType.elementTypes
        return PyTupleType(
          tupleClass,
          oldElementTypes.flatMap {
            flattenUnpackedTuple(
              clone(it))
          },
          tupleType.isHomogeneous,
        )
      }

      override fun visitPyFunctionType(functionType: PyFunctionType): PyType? {
        // TODO legacy behavior
        if (functionType.hasGenerics(context)) {
          return super.visitPyFunctionType(functionType)
        }
        return functionType
      }

      override fun visitPyCallableType(callableType: PyCallableType): PyType {
        val substitutedParams = callableType.getParametersType(context)?.let { parametersType ->
          when (val it = clone<PyType?>(parametersType)) {
            is PyCallableParameterVariadicType -> it
            else if it.isUnknown -> null
            else -> error("Unexpected type: ${it.javaClass.simpleName}")
          }
        }

        return PyCallableTypeImpl(
          callableType.getTypeParameters(context),
          substitutedParams,
          clone(callableType.getReturnType(context)),
          callableType.callable,
          callableType.modifier,
        )
      }

      override fun visitPyOverloadType(overloadType: PyOverloadType): PyType? {
        return overloadType.map { visitPyCallableType(it) as PyCallableType }
      }

      override fun visitPyCallableParameterListType(callableParameterListType: PyCallableParameterListType): PyType {
        val parameters = callableParameterListType.parameters

        val isSelfArgsKwargs = ParamHelper.isSelfArgsKwargsSignature(parameters)
        val isArgsKwargs = ParamHelper.isArgsKwargsSignature(parameters)
        // substitutes (*args: P.args, **kwargs: P.kwargs) with actual signature
        if (isSelfArgsKwargs || isArgsKwargs) {
          val kwargsType: PyType? = parameters.last().getType(context)
          val substituted = substitutions.paramSpecs[kwargsType]

          if (substituted is PyCallableParameterListType) {
            var newParams = substituted.parameters
            if (isSelfArgsKwargs) {
              newParams = ContainerUtil.prepend(newParams, parameters.first())
            }
            return PyCallableParameterListTypeImpl(newParams)
          }
        }

        val substitutedParams = parameters
          .flatMap { param ->
            val paramPsi = param.parameter
            flattenUnpackedTuple(clone(param.getType(context)))
              .map { paramSubType ->
                if (paramPsi != null) {
                  PyCallableParameterImpl.psi(paramPsi, paramSubType)
                }
                else {
                  PyCallableParameterImpl(
                    param.name,
                    Ref.create(paramSubType),
                    param.defaultValue,
                    param.defaultValueText,
                    param.parameter,
                    param.isPositionalContainer,
                    param.isKeywordContainer,
                    param.isSelf,
                    param.isKeywordOnlySeparator,
                    param.isPositionOnlySeparator,
                    param.declarationElement
                  )
                }
              }
          }

        return PyCallableParameterListTypeImpl(substitutedParams)
      }

      override fun visitPyConcatenateType(concatenateType: PyConcatenateType): PyType? {
        val firstParamTypeSubs = concatenateType.firstTypes.flatMap {
          flattenUnpackedTuple(clone(it))
        }
        if (concatenateType.paramSpec == null) return PyConcatenateType(firstParamTypeSubs, null)
        val paramSpecSubs = when (val it = clone<PyType?>(concatenateType.paramSpec)) {
          is PyCallableParameterVariadicType -> it
          else if it.isUnknown -> null
          else -> error("Unexpected type for paramSpec: ${it::class.java.simpleName}")
        }

        return when (paramSpecSubs) {
          is PyCallableParameterListType -> {
            PyCallableParameterListTypeImpl(
              firstParamTypeSubs.map { PyCallableParameterImpl.nonPsi(it) } + paramSpecSubs.parameters
            )
          }
          is PyParamSpecType -> PyConcatenateType(firstParamTypeSubs, paramSpecSubs)
          is PyConcatenateType -> {
            PyConcatenateType(
              firstParamTypeSubs + paramSpecSubs.firstTypes,
              paramSpecSubs.paramSpec
            )
          }
          // An unknown `ParamSpec`, such as the `...` of `Alias[...]`, keeps the prefix
          null -> PyConcatenateType(firstParamTypeSubs, null)
          else -> PyAnyType.unknown
        }
      }
    })
  }

  /**
   * Solves the type variables of [arguments] with the legacy solver (see [PyTypeChecker]).
   * Returns `null` when an argument does not match its parameter.
   * Call [PyTypeInferenceCspFactory.unifyGenericCall] or [PyTypeInferenceCspFactory.unifyGenericCallWithLegacySolver] instead.
   * They choose between the constraint solver and this function.
   */
  @Deprecated("PyTypeChecker.unifyGenericCall is legacy, use PyTypeInferenceCspFactory where possible", ReplaceWith("PyTypeInferenceCspFactory.unifyGenericCall", "com.jetbrains.python.psi.types.PyTypeInferenceCspFactory"))
  @JvmStatic
  fun unifyGenericCall(arguments: Map<PyCallableArgument, PyCallableParameter>, context: TypeEvalContext): GenericSubstitutions? {
    val substitutions = GenericSubstitutions()
    return if (matchArguments(arguments, substitutions, context)) substitutions else null
  }

  private fun matchArguments(
    arguments: Map<PyCallableArgument, PyCallableParameter>,
    substitutions: GenericSubstitutions,
    context: TypeEvalContext,
    expandedParamSpecs: Set<PyParamSpecType> = emptySet(),
  ): Boolean {
    for ((argument, parameter) in PyCallExpressionHelper.getRegularMappedParameters(arguments).entries) {
      val expectedType = parameter.getArgumentType(context)
      val promotedToLiteral = argument.expression?.let { PyLiteralType.promoteToLiteral(it, expectedType, context, substitutions) }
      val actualType = promotedToLiteral?.takeUnless { it.isUnknown } ?: argument.getType(context)
      val matchedByTypes = match(expectedType, actualType, context, substitutions)
      if (!matchedByTypes) {
        return false
      }
    }
    var paramSpec: PyParamSpecType? = null
    val forwardedArguments = mutableListOf<PyCallableArgument>()
    val containers = listOf(
      PyCallExpressionHelper.getMappedPositionalContainer(arguments) to
        PyCallExpressionHelper.getArgumentsMappedToPositionalContainer(arguments),
      PyCallExpressionHelper.getMappedKeywordContainer(arguments) to
        PyCallExpressionHelper.getArgumentsMappedToKeywordContainer(arguments),
    )
    for ((container, containerArguments) in containers) {
      val containerType = container?.getArgumentType(context)
      if (containerType is PyParamSpecType) {
        paramSpec = containerType
        forwardedArguments += containerArguments
      }
      else if (!matchContainer(container, containerArguments, substitutions, context)) {
        return false
      }
    }
    return paramSpec == null || matchParamSpecArguments(paramSpec, forwardedArguments, substitutions, context, expandedParamSpecs)
  }

  /**
   * Matches the arguments for `*args: P.args` and `**kwargs: P.kwargs` against the parameters of `P`.
   * The other arguments of the call solve `P`. If they do not solve it, nothing is checked.
   * The match fails if an argument has no parameter of `P`, or a required parameter of `P` has no argument.
   * [expandedParamSpecs] stops the recursion when the parameters of `P` refer to `P` again.
   */
  private fun matchParamSpecArguments(
    paramSpec: PyParamSpecType,
    arguments: List<PyCallableArgument>,
    substitutions: GenericSubstitutions,
    context: TypeEvalContext,
    expandedParamSpecs: Set<PyParamSpecType>,
  ): Boolean {
    if (paramSpec in expandedParamSpecs) return true
    val parameters = substitutions.paramSpecs[paramSpec] as? PyCallableParameterListType ?: return true
    val mapping = PyCallExpressionHelper.analyzeArguments(arguments, parameters, context)
    return mapping.unmappedArguments.isEmpty() &&
           mapping.unmappedParameters.isEmpty() &&
           matchArguments(mapping.mappedParameters, substitutions, context, expandedParamSpecs + paramSpec)
  }

  private fun matchContainer(
    container: PyCallableParameter?, arguments: List<PyCallableArgument>,
    substitutions: GenericSubstitutions, context: TypeEvalContext,
  ): Boolean {
    if (container == null) {
      return true
    }
    val actualArgumentTypes = arguments.map { it.getType(context) }
    val expectedArgumentType = container.getArgumentType(context)
    if (container.isPositionalContainer && expectedArgumentType is PyPositionalVariadicType) {
      return match(
        expectedArgumentType, PyUnpackedTupleTypeImpl.create(actualArgumentTypes),
        MatchContext(context, substitutions, false)
      )
    }
    return match(expectedArgumentType, PyUnionType.unionOrUnknown(actualArgumentTypes), context, substitutions)
  }

  /**
   * Returns substitutions that make each of [typeVars] rigid in a match.
   * A rigid type variable is one fixed type of its bound, as in the body of its generic function. The match does not solve it.
   * In the actual type, it matches itself, a type variable that the match solves, and a supertype of its bound.
   * In the expected type, it accepts itself, but no other known type.
   * A reversed match swaps the sides of type arguments, so use a rigid type variable only in a match that is not reversed.
   * A `TypeVarTuple` or a `ParamSpec` cannot be rigid.
   */
  @ApiStatus.Internal
  @JvmStatic
  fun rigidSubstitutions(typeVars: Set<PyTypeVarType>): GenericSubstitutions =
    GenericSubstitutions().also { it.setRigidTypeVars(typeVars, KeyImpl) }

  @Deprecated(message = "Use PyTypeChecker.unifyReceiver(PyType, TypeEvalContext)")
  @JvmStatic
  fun unifyReceiver(receiver: PyExpression?, context: TypeEvalContext): GenericSubstitutions {
    if (receiver != null) {
      val receiverType = context.getType(receiver)
      return unifyReceiver(receiverType, context)
    }
    return GenericSubstitutions()
  }

  @JvmStatic
  fun unifyReceiver(receiverType: PyType?, context: TypeEvalContext): GenericSubstitutions {
    if (receiverType is PyClassType) {
      val substitutions = collectTypeSubstitutions(receiverType, context)
      substitutions.selfType = receiverType
      substitutions.setFrozenTypeVars(HashSet(substitutions.typeVars.keys), KeyImpl)
      return substitutions
    }
    return GenericSubstitutions()
  }

  private fun matchClasses(superClass: PyClass?, subClass: PyClass?, context: TypeEvalContext): Boolean {
    return if (superClass == null || subClass == null ||
               subClass.isSubclass(superClass, context) ||
               PyABCUtil.isSubclass(subClass, superClass, context) ||
               isStrUnicodeMatch(subClass, superClass) ||
               isPython2BytearrayStrMatch(subClass, superClass) ||
               PyUtil.hasUnresolvedAncestors(subClass, context)
    ) {
      true
    }
    else {
      isSameQualifiedClass(superClass, subClass)
    }
  }

  /**
   * Returns true when two class declarations declare one class.
   * They have the same qualified name, or one of them is the class of the `.pyi` stub of the other.
   * Two classes with only the same short name, such as `a.Foo` and `b.Foo`, are different classes.
   * A class without a qualified name, such as a class in a function, is only the same as itself.
   */
  private fun isSameQualifiedClass(first: PyClass, second: PyClass): Boolean {
    if (first.name != second.name) return false
    val qualifiedName = first.qualifiedName
    if (qualifiedName != null && qualifiedName == second.qualifiedName) return true
    return PyiUtil.getPythonStub(first) == second || PyiUtil.getPythonStub(second) == first
  }

  private fun isStrUnicodeMatch(subClass: PyClass, superClass: PyClass): Boolean {
    // TODO: Check for subclasses as well
    return PyNames.TYPE_STR == subClass.name && PyNames.TYPE_UNICODE == superClass.name
  }

  /** Python 2 accepts a `bytearray` where a `str` is expected. */
  private fun isPython2BytearrayStrMatch(subClass: PyClass, superClass: PyClass): Boolean {
    if (PyNames.TYPE_BYTEARRAY != subClass.name || PyNames.TYPE_STR != superClass.name) return false

    val subClassFile = subClass.containingFile

    val isPy2 = if (subClassFile is PyiFile)
      (subClassFile.pythonInterpreterIfReady()?.languageLevel ?: LanguageLevel.getDefault()).isPython2
    else
      LanguageLevel.forElement(subClass).isPython2

    return isPy2
  }

  @JvmStatic
  val PyType?.isCallable: Boolean?
    get() {
      PyAnyType.validate(this)
      return when (this) {
        null, is PyAnyType -> null
        is PyUnionType -> isCallable
        is PyUnsafeUnionType -> isCallable
        is PyIntersectionType -> isCallable
        is PyOverloadType -> true
        is PyCallableType -> isCallable
        is PyStructuralType if isInferredFromUsages -> true
        is PyTypeVarType -> if (isDefinition) true else effectiveBound.isCallable
        else -> false
      }
    }

  /**
   * If any are not callable -- it is not callable.
   * If any are unknown -- it is unknown.
   * It is true otherwise.
   */
  private val PyUnionType.isCallable: Boolean?
    get() = if (PyUnionType.isStrictSemanticsEnabled())
      members.allCallable()
    else
      members.anyCallable()

  /**
   * If at least one is callable -- it is callable.
   * If at least one is unknown -- it is unknown.
   * It is false otherwise.
   */
  private val PyUnsafeUnionType.isCallable: Boolean?
    get() = members.anyCallable()

  /**
   * A value typed as an intersection is callable if at least one member is.
   * This is the same disjunctive rule as an unsafe union.
   */
  private val PyIntersectionType.isCallable: Boolean?
    get() = members.anyCallable()

  private fun Iterable<PyType?>.anyCallable(): Boolean? {
    var seenNull = false
    for (member in this) {
      when (member.isCallable) {
        true -> return true
        null -> seenNull = true
        false -> {}
      }
    }
    return if (seenNull) null else false
  }

  private fun Iterable<PyType?>.allCallable(): Boolean? {
    var seenNull = false
    for (member in this) {
      when (member.isCallable) {
        false -> return false
        null -> seenNull = true
        true -> {}
      }
    }
    return if (seenNull) null else true
  }

  @JvmStatic
  fun definesGetAttr(file: PyFile, context: TypeEvalContext): Boolean {
    val type = context.getType(file) ?: return false
    return resolveTypeMember(type, PyNames.GETATTR, context) != null
  }

  @JvmStatic
  @JvmOverloads
  fun overridesGetAttr(classType: PyClassType, context: TypeEvalContext, name: String? = null): Boolean {
    return getGetAttrType(classType, context, name) != null
  }

  private fun getGetAttrType(classType: PyClassType, context: TypeEvalContext, name: String? = null): Ref<PyType?>? {
    val pyClass = classType.pyClass
    val nameArg = if (name != null) PyLiteralType.stringLiteral(pyClass, name) else PyLiteralStringType.create(pyClass)
    val arguments = listOf(PyCallableArgument(nameArg))
    return getSpecialMethodCallType(classType, PyNames.GETATTR, arguments, context, onlyMatched = true) ?:
           // For some reason __getattribute__ is declared directly on `builtins.object` returning `Any`
           getSpecialMethodCallType(classType, PyNames.GETATTRIBUTE, arguments, context, onlyMatched = true, skipObject = true)
  }


  private fun resolveTypeMember(type: PyType, name: String, context: TypeEvalContext): PsiElement? {
    val resolveContext = PyResolveContext.defaultContext(context)
    val results = type.resolveMember(name, null, AccessDirection.READ, resolveContext)
    return results?.getOrNull(0)?.element
  }

  @JvmStatic
  fun getTargetTypeFromTupleAssignment(
    target: PyExpression,
    parentTupleOrList: PySequenceExpression,
    assignedTupleType: PyTupleType,
    context: TypeEvalContext,
  ): PyType? {
    val count = assignedTupleType.elementCount
    val elements = parentTupleOrList.elements

    // Handle starred target (e.g. `head, *tail = (1, "b")`)
    val starElementIndex = elements.indexOfFirst { it is PyStarExpression }
    if (starElementIndex >= 0) {
      val starElement = elements[starElementIndex] as PyStarExpression

      if (assignedTupleType.isHomogeneous) {
        val elementType = PyLiteralType.upcastLiteralToClass(assignedTupleType.getIteratedItemType())
        if (starElement.expression == target) {
          val listClass = PyBuiltinCache.getInstance(target).getClass("list") ?: return PyAnyType.unknown
          return PyCollectionTypeImpl(listClass, false, listOf(elementType))
        }
        return elementType.takeIf { target in elements }
      }

      val nonStarCount = elements.lastIndex
      if (count < nonStarCount) return null

      if (starElement.expression == target) {
        // Star target collects the middle slice of the assigned tuple as a list
        val afterCount = nonStarCount - starElementIndex
        val sliceTypes = (starElementIndex..<(count - afterCount)).map { assignedTupleType.getElementType(it) }
        // Widen literal types: the slice becomes a `list`, whose element type should not be a literal
        val elementType = PyLiteralType.upcastLiteralToClass(PyUnionType.unionOrUnknown(sliceTypes))
        val listClass = PyBuiltinCache.getInstance(target).getClass("list") ?: return PyAnyType.unknown
        return PyCollectionTypeImpl(listClass, false, listOf(elementType))
      }

      // Non-star target: map each LHS position to the corresponding assigned-tuple index,
      // accounting for the star element that consumes the middle slice, and recurse into
      // nested sequence targets (e.g. `(x,)` in `((x,), *_) = ...`).
      for (i in elements.indices) {
        if (i == starElementIndex) continue
        val effectiveIndex = if (i < starElementIndex) i else count - (elements.size - i)
        if (effectiveIndex !in 0 until count) continue
        val element = PyPsiUtils.flattenParens(elements[i])
        if (element == target) {
          return assignedTupleType.getElementType(effectiveIndex)
        }
        if ((element is PyTupleExpression || element is PyListLiteralExpression)
            && element.textRange.contains(target.textRange)) {
          // The target is nested inside this element; unpack the corresponding item type into it. Delegating to the
          // iterable-unpacking entry point handles a nested homogeneous iterable (e.g. a `list` inside the tuple),
          // not just a nested tuple.
          val elementType = assignedTupleType.getElementType(effectiveIndex) ?: return null
          return PyTargetExpressionImpl.getTargetTypeFromIterableUnpacking(target, element, null, elementType, context)
        }
      }
      return null
    }

    if (elements.size == count || assignedTupleType.isHomogeneous) {
      val index = elements.indexOf(target)
      if (index >= 0) {
        return assignedTupleType.getElementType(index)
      }
      for (i in 0..<count) {
        val element = PyPsiUtils.flattenParens(elements[i])
        if ((element is PyTupleExpression || element is PyListLiteralExpression)
            && element.textRange.contains(target.textRange)) {
          // The target is nested inside this element; unpack the corresponding item type into it. Delegating to the
          // iterable-unpacking entry point handles a nested homogeneous iterable (e.g. a `list` inside the tuple),
          // not just a nested tuple.
          val elementType = assignedTupleType.getElementType(i) ?: return null
          return PyTargetExpressionImpl.getTargetTypeFromIterableUnpacking(target, element, null, elementType, context)
        }
      }
    }
    return null
  }

  /**
   * Populates an existing generic type with given actual type parameters in their original order.
   *
   * @return a parameterized version of the original type or `null` if it cannot be meaningfully parameterized.
   */
  @ApiStatus.Internal
  @JvmStatic
  fun parameterizeType(
    genericType: PyType,
    actualTypeParams: List<PyType?>,
    context: TypeEvalContext,
  ): PyType? {
    val typeParams = genericType.collectGenerics(context)
    if (!typeParams.isEmpty) {
      val expectedTypeParams = ArrayList(LinkedHashSet(typeParams.allTypeParameters))
      val substitutions = mapTypeParametersToSubstitutions(
        expectedTypeParams,
        actualTypeParams,
        PyTypeParameterMapping.Option.MAP_UNMATCHED_EXPECTED_TYPES_TO_ANY,
        USE_DEFAULTS,
      ) ?: return null
      return substitute(genericType, substitutions, context)
    }
    else if (genericType is PyClassType && genericType.isParameterized) {
      return genericType
    }
    else if (genericType is PyClassType) {
      val cls = genericType.pyClass
      return PyCollectionTypeImpl(cls, false, actualTypeParams)
    }
    return null
  }

  @JvmStatic
  @ApiStatus.Internal
  fun mapTypeParametersToSubstitutions(
    expectedTypes: List<PyType?>,
    actualTypes: List<PyType?>,
    vararg options: PyTypeParameterMapping.Option,
  ): GenericSubstitutions? {
    return mapTypeParametersToSubstitutions(GenericSubstitutions(), expectedTypes, actualTypes, *options)
  }

  private fun mapTypeParametersToSubstitutions(
    substitutions: GenericSubstitutions,
    expectedTypes: List<PyType?>,
    actualTypes: List<PyType?>,
    vararg options: PyTypeParameterMapping.Option,
  ): GenericSubstitutions? {
    val mapping = PyTypeParameterMapping.mapByShape(expectedTypes, actualTypes, *options) ?: return null
    for (pair in mapping.mappedTypes) {
      val first = pair.first
      val second = pair.second
      when (first) {
        is PyTypeVarType -> substitutions.putTypeVar(first, Ref(second), KeyImpl)
        is PyTypeVarTupleType -> substitutions.putTypeVarTuple(first, second as? PyPositionalVariadicType, KeyImpl)
        is PyParamSpecType -> substitutions.putParamSpec(first, second as? PyCallableParameterVariadicType, KeyImpl)
      }
    }
    return substitutions
  }

  @JvmStatic
  @ApiStatus.Internal
  fun convertToType(type: PyType?, superType: PyClassType, context: TypeEvalContext): PyType? {
    val matchContext = MatchContext(context, GenericSubstitutions(), false)
    val matched = match(superType, type, matchContext)
    if (matched.getOrDefault(false)) {
      // There is a tricky problem with handling type parameter binds to Any. Namely, during matching list[Any] to Iterable[T@Iterable],
      // we don't keep the bind T@Iterable -> Any (see the implementation of `match(PyTypeVarType, PyType, MatchContext)`).
      // As a workaround, until we migrate to type checking with CSP, we consider that
      // all parameter of the super types should be bound, and if they aren't, we fall back them to Any.
      val resolvableTypeParams = superType.collectGenerics(context)
      val substitutions = substituteUnboundTypeVarsWithDefaultOrAny(superType, resolvableTypeParams, matchContext.mySubstitutions, context)
      return substitute(superType, substitutions, context)
    }
    return null
  }

  /**
   * Computes the type produced when iterating over an instance of [classType], or `null` if it is not iterable.
   *
   * The first type argument cannot be assumed to be the iterated element: a class may parameterize its `Iterable`
   * ancestor with a concrete type (e.g. `class A\[T](list\[str])` iterates over `str`, not `T`) or remap its type
   * parameters (e.g. a mapping iterates over its key). The element is therefore resolved by upcasting to the
   * (sync or async) `Iterable` protocol, except for the iterable/iterator protocols themselves, whose first type
   * argument is returned directly so that literal type arguments are preserved.
   */
  @JvmStatic
  @ApiStatus.Internal
  fun getIteratedItemType(classType: PyClassType, context: TypeEvalContext): PyType? {
    val typeArguments = classType.typeArguments
    // For the (sync/async) iterable and iterator protocols themselves the first type argument *is* the element type.
    // Shortcut them so that a literal type argument (e.g. `Iterator[LiteralString]`) is preserved instead of being
    // widened by upcasting to `Iterable[T]`.
    if (PyTypingTypeProvider.ITERABLE == classType.classQName ||
        PyTypingTypeProvider.ITERATOR == classType.classQName ||
        PyTypingTypeProvider.ASYNC_ITERABLE == classType.classQName ||
        PyTypingTypeProvider.ASYNC_ITERATOR == classType.classQName) {
      return typeArguments.firstOrNull()
    }
    val iterable = with(PyTypeUtil) { classType.convertToType(PyTypingTypeProvider.ITERABLE, classType.pyClass, context) }
    if (iterable is PyClassType && iterable.isParameterized) {
      return getIteratedItemType(iterable, context)
    }
    val asyncIterable = with(PyTypeUtil) { classType.convertToType(PyTypingTypeProvider.ASYNC_ITERABLE, classType.pyClass, context) }
    if (asyncIterable is PyClassType && asyncIterable.isParameterized) {
      return getIteratedItemType(asyncIterable, context)
    }
    return PyAnyType.unknown
  }

  private class MyMatchHelper(private val myKey: Any, private val myContext: MatchContext) {
    fun match(expected: PyType?, actual: PyType?): Boolean {
      val result = RecursionManager.doPreventingRecursion(
        myKey, false, if (myContext.reversedSubstitutions)
          Computable { match(actual, expected, myContext) }
        else
          Computable { match(expected, actual, myContext) }
      )
      return result != null && result.getOrDefault(false)
    }
  }

  fun Generics(): Generics = GenericsImpl()

  @ApiStatus.Internal
  sealed interface Generics {
    val typeVars: Set<PyTypeVarType>
    val typeVarTuples: Set<PyTypeVarTupleType>
    val allTypeParameters: List<PyTypeParameterType>
    val paramSpecs: Set<PyParamSpecType>
    val self: PySelfType?
    val isEmpty: Boolean
  }

  private data class GenericsImpl(
    override val typeVars: MutableSet<PyTypeVarType> = LinkedHashSet(),
    override val typeVarTuples: MutableSet<PyTypeVarTupleType> = LinkedHashSet(),
    override val allTypeParameters: MutableList<PyTypeParameterType> = ArrayList(),
    override val paramSpecs: MutableSet<PyParamSpecType> = LinkedHashSet(),
    override var self: PySelfType? = null,
  ) : Generics {
    override val isEmpty: Boolean get() = typeVars.isEmpty() && typeVarTuples.isEmpty() && paramSpecs.isEmpty() && self == null
  }

  /**
   * The solutions of the type parameters of a match or a call.
   * Its state for each type variable controls how [match] treats a type variable, and only [match] reads it.
   * This state is the frozen and the rigid type variables and the bound sides. Add no new kind of such state (see [PyTypeChecker]).
   */
  @ApiStatus.Experimental
  class GenericSubstitutions() {
    private val myTypeVars: MutableMap<PyTypeVarType, Ref<PyType?>?> = LinkedHashMap()
    val typeVars: Map<PyTypeVarType, Ref<PyType?>?>
      get() = Collections.unmodifiableMap(myTypeVars)

    private val myTypeVarTuples: MutableMap<PyTypeVarTupleType, PyPositionalVariadicType?> = LinkedHashMap()
    val typeVarTuples: Map<PyTypeVarTupleType, PyPositionalVariadicType?>
      get() = Collections.unmodifiableMap(myTypeVarTuples)

    private val myParamSpecs: MutableMap<PyParamSpecType, PyCallableParameterVariadicType?> = LinkedHashMap()
    val paramSpecs: Map<PyParamSpecType, PyCallableParameterVariadicType?>
      get() = Collections.unmodifiableMap(myParamSpecs)

    // Substitution for `typing.Self`
    var selfType: PyInstantiableType<*>? = null

    private var frozenTypeVars: Set<PyTypeVarType> = emptySet()

    private var rigidTypeVars: Set<PyTypeVarType> = emptySet()

    private val myTypeVarBoundSides: MutableMap<PyTypeVarType, TypeVarBoundSide> = HashMap()

    internal data class CacheSnapshot(
      val typeVars: Map<PyTypeVarType, TypeVarSnapshot>,
      val typeVarTuples: Map<PyTypeVarTupleType, PyPositionalVariadicType?>,
      val paramSpecs: Map<PyParamSpecType, PyCallableParameterVariadicType?>,
      val selfType: PyInstantiableType<*>?,
      val frozenTypeVars: Set<PyTypeVarType>,
      val rigidTypeVars: Set<PyTypeVarType>,
      val boundSides: Map<PyTypeVarType, TypeVarBoundSide>,
    )

    internal data class TypeVarSnapshot(val hasReference: Boolean, val value: PyType?)

    constructor(typeParameters: Map<PyTypeParameterType, PyType?>) : this() {
      for ((key, value) in typeParameters) {
        when (key) {
          is PyTypeVarType -> myTypeVars[key] = Ref(PyNumericTowerUtil.enrich(value))
          is PyTypeVarTupleType -> if (value is PyPositionalVariadicType) myTypeVarTuples[key] = value
          is PyParamSpecType -> if (value is PyCallableParameterVariadicType) myParamSpecs[key] = value
        }
      }
    }

    constructor(
      typeVars: Map<PyTypeVarType, Ref<PyType?>?>,
      typeVarTuples: Map<PyTypeVarTupleType, PyPositionalVariadicType?>,
      paramSpecs: Map<PyParamSpecType, PyCallableParameterVariadicType?>,
      selfType: PyInstantiableType<*>?,
    ) : this() {
      for ((key, value) in typeVars) {
        putTypeVar(key, value, KeyImpl)
      }
      this.myTypeVarTuples.putAll(typeVarTuples)
      this.myParamSpecs.putAll(paramSpecs)
      this.selfType = selfType
    }

    fun addToCopy(typeParameters: Map<PyTypeParameterType, Ref<PyType?>?>) : GenericSubstitutions {
      val typeVars = HashMap<PyTypeVarType, Ref<PyType?>?>()
      val typeVarTuples = HashMap<PyTypeVarTupleType, PyPositionalVariadicType>()
      val paramSpecs = HashMap<PyParamSpecType, PyCallableParameterVariadicType>()
      for ((key, value) in typeParameters) {
        when (key) {
          is PyTypeVarType -> typeVars[key] = value
          is PyTypeVarTupleType -> if (value is PyPositionalVariadicType) typeVarTuples[key] = value
          is PyParamSpecType -> if (value is PyCallableParameterVariadicType) paramSpecs[key] = value
        }
      }
      return addToCopy(typeVars, typeVarTuples, paramSpecs)
    }

    fun addToCopy(
      typeVars: Map<PyTypeVarType, Ref<PyType?>?>? = null,
      typeVarTuples: Map<PyTypeVarTupleType, PyPositionalVariadicType>? = null,
      paramSpecs: Map<PyParamSpecType, PyCallableParameterVariadicType>? = null,
    ) : GenericSubstitutions {
      val newTypeVars = LinkedHashMap(this.typeVars)
      if (typeVars != null) {
        newTypeVars.putAll(typeVars)
      }
      val newTypeVarTuples = LinkedHashMap(this.typeVarTuples)
      if (typeVarTuples != null) {
        newTypeVarTuples.putAll(typeVarTuples)
      }
      val newParamSpecs = LinkedHashMap(this.paramSpecs)
      if (paramSpecs != null) {
        newParamSpecs.putAll(paramSpecs)
      }
      val result = GenericSubstitutions(newTypeVars, newTypeVarTuples, newParamSpecs, selfType)
      result.rigidTypeVars = rigidTypeVars
      for ((typeVar, boundSide) in myTypeVarBoundSides) {
        if (typeVars == null || typeVar !in typeVars) {
          result.myTypeVarBoundSides[typeVar] = boundSide
        }
      }
      return result
    }

    fun simplify(context: TypeEvalContext) : GenericSubstitutions {
      val simplifiedTypeVars : Map<PyTypeVarType, Ref<PyType?>?> = myTypeVars.mapValues { Ref(substitute(it.value?.get(), this, context)) }
      return GenericSubstitutions(simplifiedTypeVars, typeVarTuples, paramSpecs, selfType)
    }

    @ApiStatus.Internal
    fun getFrozenTypeVars(@Suppress("unused") key: Key): Set<PyTypeVarType> = frozenTypeVars

    /** An exact copy, with the frozen type variables. */
    @ApiStatus.Internal
    fun copy(key: Key): GenericSubstitutions = GenericSubstitutions().also { it.replaceWith(this, key) }

    private val EMPTY_CACHE_SNAPSHOT = CacheSnapshot(
      typeVars = emptyMap(),
      typeVarTuples = emptyMap(),
      paramSpecs = emptyMap(),
      selfType = null,
      frozenTypeVars = emptySet(),
      rigidTypeVars = emptySet(),
      boundSides = emptyMap(),
    )

    internal fun cacheSnapshot(@Suppress("unused") key: Key): CacheSnapshot {
      if (myTypeVars.isEmpty() &&
          myTypeVarTuples.isEmpty() &&
          myParamSpecs.isEmpty() &&
          selfType == null &&
          frozenTypeVars.isEmpty() &&
          rigidTypeVars.isEmpty() &&
          myTypeVarBoundSides.isEmpty()) {
        return EMPTY_CACHE_SNAPSHOT
      }
      val typeVars = LinkedHashMap<PyTypeVarType, TypeVarSnapshot>(myTypeVars.size)
      for ((typeVar, reference) in myTypeVars) {
        typeVars[typeVar] = TypeVarSnapshot(reference != null, reference?.get())
      }
      return CacheSnapshot(
        Collections.unmodifiableMap(typeVars),
        Collections.unmodifiableMap(LinkedHashMap(myTypeVarTuples)),
        Collections.unmodifiableMap(LinkedHashMap(myParamSpecs)),
        selfType,
        Collections.unmodifiableSet(LinkedHashSet(frozenTypeVars)),
        Collections.unmodifiableSet(LinkedHashSet(rigidTypeVars)),
        Collections.unmodifiableMap(LinkedHashMap(myTypeVarBoundSides)),
      )
    }

    internal fun restoreCacheSnapshot(snapshot: CacheSnapshot, @Suppress("unused") key: Key) {
      myTypeVars.clear()
      for ((typeVar, value) in snapshot.typeVars) {
        myTypeVars[typeVar] = if (value.hasReference) Ref(value.value) else null
      }
      myTypeVarTuples.clear()
      myTypeVarTuples.putAll(snapshot.typeVarTuples)
      myParamSpecs.clear()
      myParamSpecs.putAll(snapshot.paramSpecs)
      selfType = snapshot.selfType
      frozenTypeVars = snapshot.frozenTypeVars
      rigidTypeVars = snapshot.rigidTypeVars
      myTypeVarBoundSides.clear()
      myTypeVarBoundSides.putAll(snapshot.boundSides)
    }

    /** Replaces all substitutions and the frozen type variables with the ones of [other]. */
    @ApiStatus.Internal
    fun replaceWith(other: GenericSubstitutions, @Suppress("unused") key: Key) {
      if (other === this) return
      myTypeVars.clear()
      myTypeVars.putAll(other.myTypeVars)
      myTypeVarTuples.clear()
      myTypeVarTuples.putAll(other.myTypeVarTuples)
      myParamSpecs.clear()
      myParamSpecs.putAll(other.myParamSpecs)
      selfType = other.selfType
      frozenTypeVars = other.frozenTypeVars
      rigidTypeVars = other.rigidTypeVars
      myTypeVarBoundSides.clear()
      myTypeVarBoundSides.putAll(other.myTypeVarBoundSides)
    }

    @ApiStatus.Internal
    fun setFrozenTypeVars(value: Set<PyTypeVarType>, @Suppress("unused") key: Key) {
      frozenTypeVars = value
    }

    /** The type variables that a match does not solve. See [rigidSubstitutions]. */
    @ApiStatus.Internal
    fun getRigidTypeVars(@Suppress("unused") key: Key): Set<PyTypeVarType> = rigidTypeVars

    @ApiStatus.Internal
    fun setRigidTypeVars(value: Set<PyTypeVarType>, @Suppress("unused") key: Key) {
      rigidTypeVars = value
    }

    /**
     * The side of the bound that gave the substitution of [typeVar].
     * It is null when the substitution is not a bound of a match, for example a class type argument or a default.
     * It is also null when the substitution comes from an arbitrary choice among overloads or union members.
     */
    @ApiStatus.Internal
    fun getTypeVarBoundSide(typeVar: PyTypeVarType, @Suppress("unused") key: Key): TypeVarBoundSide? = myTypeVarBoundSides[typeVar]

    @ApiStatus.Internal
    fun putTypeVar(
      typeVar: PyTypeVarType,
      substitute: Ref<PyType?>?,
      @Suppress("unused") key: Key,
      ifAbsent: Boolean = false,
      boundSide: TypeVarBoundSide? = null,
    ) {
      if (ifAbsent && myTypeVars[typeVar] != null) return
      myTypeVars[typeVar] = substitute?.let { Ref(PyNumericTowerUtil.enrich(it.derefOrUnknown())) }
      if (boundSide != null) myTypeVarBoundSides[typeVar] = boundSide
      else myTypeVarBoundSides.remove(typeVar)
    }

    @ApiStatus.Internal
    fun putTypeVarTuple(
      typeVarTuple: PyTypeVarTupleType,
      substitute: PyPositionalVariadicType?,
      @Suppress("unused") key: Key,
      ifAbsent: Boolean = false,
    ) {
      if (ifAbsent) myTypeVarTuples.putIfAbsent(typeVarTuple, substitute)
      else myTypeVarTuples[typeVarTuple] = substitute
    }

    @ApiStatus.Internal
    fun putParamSpec(
      paramSpec: PyParamSpecType,
      substitute: PyCallableParameterVariadicType?,
      @Suppress("unused") key: Key,
      ifAbsent: Boolean = false,
    ) {
      if (ifAbsent) myParamSpecs.putIfAbsent(paramSpec, substitute)
      else myParamSpecs[paramSpec] = substitute
    }

    override fun toString(): String =
      "GenericSubstitutions(typeVars=$typeVars, typeVarTuples$typeVarTuples, paramSpecs=$paramSpecs, selfType=$selfType)"
  }

  sealed class Key
  private object KeyImpl : Key()

  /** The side of a type variable that a match constrains: `actual <: T` gives a lower bound, `T <: expected` an upper. */
  @ApiStatus.Internal
  enum class TypeVarBoundSide { LOWER, UPPER }

  /**
   * The state of one [match].
   * [reversedSubstitutions] flips at each contravariant position, where the match swaps its two arguments.
   * When it is true, the type parameters to solve are in the `actual` argument.
   * It is part of the solving of type variables in [match]. Add no new use of it (see [PyTypeChecker]).
   */
  private class MatchContext(
    val context: TypeEvalContext,
    val mySubstitutions: GenericSubstitutions,
    val reversedSubstitutions: Boolean,
    val doCache: Boolean = false,
  ) {
    /**
     * `null` during normal (cheap) matching, so it adds no overhead. Non-null only while
     * [explainMismatch] re-runs the match to collect a breakdown for an already-decided type error.
     * Declared as a settable field rather than a constructor parameter so the many `MatchContext(...)`
     * call sites need no changes; it is propagated only along the copy methods and the protocol
     * sub-context, which are the parts of the match that form the user-facing failure narrative.
     */
    @JvmField
    var diagnostics: DiagnosticsCollector? = null

    /**
     * The element a collected breakdown is reported on, used to resolve type and class names to their
     * declarations so the tooltip can show clickable links. Set together with [diagnostics] by
     * [explainMismatch] and propagated, like it, along the copy methods and the protocol sub-context.
     */
    @JvmField
    var anchor: PsiElement? = null

    /**
     * Whether a type variable match records the bound side of its substitution.
     * When it is true, a match also rejects a bound on the other side that the substitution does not satisfy.
     * It is false after an arbitrary choice among overloads or union members, because another choice can give a compatible bound.
     * It is also false inside protocol members, and in a reversed match of a generic class, which swaps the sides.
     */
    @JvmField
    var tracksBoundSides: Boolean = true

    /** The bound that a match of a type variable in the expected type gives, or null when [tracksBoundSides] is false. */
    val boundSide: TypeVarBoundSide?
      get() = when {
        !tracksBoundSides -> null
        reversedSubstitutions -> TypeVarBoundSide.UPPER
        else -> TypeVarBoundSide.LOWER
      }

    fun reverseSubstitutions(): MatchContext {
      return MatchContext(context, mySubstitutions, !reversedSubstitutions, doCache)
        .also { it.diagnostics = diagnostics; it.anchor = anchor; it.tracksBoundSides = tracksBoundSides }
    }

    fun resetSubstitutions(): MatchContext {
      return MatchContext(context, mySubstitutions, false, doCache)
        .also { it.diagnostics = diagnostics; it.anchor = anchor; it.tracksBoundSides = tracksBoundSides }
    }

    fun withoutBoundSides(): MatchContext {
      return MatchContext(context, mySubstitutions, reversedSubstitutions, doCache)
        .also { it.diagnostics = diagnostics; it.anchor = anchor; it.tracksBoundSides = false }
    }

    /** A context on [substitutions] that records no breakdown. */
    fun withSubstitutions(substitutions: GenericSubstitutions): MatchContext {
      return MatchContext(context, substitutions, reversedSubstitutions, doCache).also { it.tracksBoundSides = tracksBoundSides }
    }
  }

  /** Accumulates the [PyTypeMismatchExplanation] tree as [recordFrame]/[recordLeaf] descend the failing path. */
  private class DiagnosticsCollector {
    var current: MutableList<PyTypeMismatchExplanation> = mutableListOf()
  }
}
