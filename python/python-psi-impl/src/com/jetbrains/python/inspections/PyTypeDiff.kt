// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections

import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.Ref
import com.intellij.openapi.util.StackOverflowPreventedException
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.util.text.HtmlChunk
import com.jetbrains.python.ProtectionLevel
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.ast.PyAstSingleStarParameter
import com.jetbrains.python.ast.PyAstSlashParameter
import com.jetbrains.python.codeInsight.typing.PyTypingTypeProvider
import com.jetbrains.python.codeInsight.typing.isCallbackProtocolInstance
import com.jetbrains.python.documentation.PythonDocumentationProvider
import com.jetbrains.python.inspections.PyTypeDiffGrid.Cell
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyNamedParameter
import com.jetbrains.python.psi.PyTypeParameter
import com.jetbrains.python.psi.PyTypeParameterList
import com.jetbrains.python.psi.types.PyAnyType
import com.jetbrains.python.psi.types.PyCallableParameter
import com.jetbrains.python.psi.types.PyCallableParameterImpl
import com.jetbrains.python.psi.types.PyCallableParameterListType
import com.jetbrains.python.psi.types.PyCallableType
import com.jetbrains.python.psi.types.PyClassType
import com.jetbrains.python.psi.types.PyFunctionType
import com.jetbrains.python.psi.types.PyInferredVarianceJudgment
import com.jetbrains.python.psi.types.PyIntersectionType
import com.jetbrains.python.psi.types.PyNamedTupleType
import com.jetbrains.python.psi.types.PyParamSpecType
import com.jetbrains.python.psi.types.PyTupleType
import com.jetbrains.python.psi.types.PyType
import com.jetbrains.python.psi.types.PyTypeChecker
import com.jetbrains.python.psi.types.PyTypeParameterType
import com.jetbrains.python.psi.types.PyTypeRendererFeature
import com.jetbrains.python.psi.types.PyTypeVarTupleType
import com.jetbrains.python.psi.types.PyTypeVarType
import com.jetbrains.python.psi.types.PyUnionType
import com.jetbrains.python.psi.types.PyVariance
import com.jetbrains.python.psi.types.TypeEvalContext

/**
 * Renders a side-by-side structural "type diff" for the editor-hover tooltip of a type mismatch. The two types
 * are laid out as two aligned, code-styled rows (via [PyTypeDiffGrid]) whose matching sub-parts line up vertically
 * and whose incompatible sub-parts are highlighted. The first (top) row is the expected type, the second is the
 * actual (provided) one.
 *
 * The diff recurses into structure that both types share, aligning the corresponding pieces:
 * - **callables** — parameter names and types in separate aligned columns, defaults as `= ...`, `*args`/`/`/`*`
 *   handled (parameters are contravariant; the return type recurses and is covariant);
 * - **tuples** and **generic classes** (`list`/`Sequence`/…) of the same arity — each type argument is aligned
 *   and recursed into, e.g.
 *   ```
 *   tuple[bool, list    [str],    int]
 *   tuple[int,  Sequence[object], str]
 *   ```
 * - anything else is a leaf: the two type names are shown as a single aligned pair.
 *
 * A leaf-vs-leaf mismatch (a plain scalar like `int` vs `str`) has no internal structure to align, so
 * [diffTooltip] returns `null` there and the caller keeps its plain "Expected …, got …" tooltip.
 */
internal object PyTypeDiff {

  /** How deep the structural decomposition may nest before bailing out, to stop recursive types looping forever.
   *  Well beyond any realistically hand-written type, so it never truncates a genuine one. */
  private const val MAX_NESTING_DEPTH = 20

  /**
   * One aligned column: the cell shown on the actual (top) row and the cell shown on the expected (bottom) row.
   * [opensSlots] and [closesSlots] count the elidable slots (see [PyTypeDiffGrid.tooltip]) that start and end at this
   * column. Mark a slot with [asSlot], and rebuild a column with [withCells] so that its marks stay.
   */
  private class Col(val actual: Cell, val expected: Cell, val opensSlots: Int = 0, val closesSlots: Int = 0) {
    fun withCells(actual: Cell, expected: Cell): Col = Col(actual, expected, opensSlots, closesSlots)
  }

  /** Marks [columns] as one elidable slot: a parameter, a type argument, a type parameter or a union member. */
  private fun asSlot(columns: List<Col>): List<Col> =
    columns.mapIndexed { i, col ->
      Col(col.actual, col.expected,
          col.opensSlots + (if (i == 0) 1 else 0),
          col.closesSlots + (if (i == columns.lastIndex) 1 else 0))
    }

  /** The column ranges of the slots that [columns] mark. */
  private fun slotRanges(columns: List<Col>): List<IntRange> {
    val ranges = mutableListOf<IntRange>()
    val starts = ArrayDeque<Int>()
    columns.forEachIndexed { i, col ->
      repeat(col.opensSlots) { starts.addLast(i) }
      repeat(col.closesSlots) { ranges.add(starts.removeLast()..i) }
    }
    return ranges
  }

  /**
   * Builds the diff tooltip for an `expected`/`actual` pair of types with the default headline, or returns
   * `null` when there is no shared structure worth aligning (a plain scalar mismatch, or a bare `...` callable).
   */
  @JvmStatic
  @JvmOverloads
  @NlsContexts.Tooltip
  fun diffTooltip(expected: PyType?, actual: PyType?, context: TypeEvalContext, exact: Boolean = false): @NlsContexts.Tooltip String? =
    diffTooltip(expected, actual, defaultHeadline(expected, actual), context, exact)

  /**
   * The headline for a plain expected/actual mismatch. When either type is a named callable whose name the
   * aligned rows don't show — a callable `Protocol` (or other class with a `__call__`), or a function — the name
   * is woven into the sentence so the reader knows which type the structural signature belongs to (e.g.
   * "`fn` does not match the expected `Comparator`:"). Otherwise it is the generic provided-vs-expected wording.
   */
  private fun defaultHeadline(expected: PyType?, actual: PyType?): HtmlChunk {
    val expectedName = namedCallableType(expected)
    val actualName = namedCallableType(actual)
    val message = when {
      actualName != null && expectedName != null ->
        PyPsiBundle.message("INSP.type.checker.type.mismatch.header.named.both", actualName, expectedName)
      expectedName != null -> PyPsiBundle.message("INSP.type.checker.type.mismatch.header.named.expected", expectedName)
      actualName != null -> PyPsiBundle.message("INSP.type.checker.type.mismatch.header.named.provided", actualName)
      else -> PyPsiBundle.message("INSP.type.checker.type.mismatch.header")
    }
    // The header templates mark the type names with backticks; render those as `<code>` spans, not literal backticks.
    return HtmlChunk.raw(PyInspectionMessages.codeSpansToHtmlFragment(message))
  }

  /**
   * A user-facing name for a callable type whose structural rendering hides it: a callable `Protocol` (or any
   * other class with a `__call__`), shown by its class name, or a function/lambda, shown by its name. A bare
   * `Callable[...]` has no such name, and a non-callable type's own name (e.g. `list`) already appears in the
   * aligned rows — so both return `null` and the type isn't named in the headline.
   */
  @NlsSafe
  private fun namedCallableType(type: PyType?): String? {
    if (type !is PyCallableType || !type.isCallable) return null
    return when (type) {
      is PyClassType -> type.pyClass.name
      is PyFunctionType -> type.callable.name
      else -> null
    }
  }

  /**
   * Builds the diff tooltip for an `expected`/`actual` pair of types, showing [headline] (an inspection's own
   * message) above the diff and [footer] below it. Returns `null` when there is no shared structure worth aligning.
   */
  @JvmStatic
  @JvmOverloads
  @NlsContexts.Tooltip
  fun diffTooltip(
    expected: PyType?,
    actual: PyType?,
    headline: HtmlChunk,
    context: TypeEvalContext,
    exact: Boolean = false,
    footer: HtmlChunk = HtmlChunk.empty(),
  ): @NlsContexts.Tooltip String? {
    if (!diffTooltipsEnabled()) return null
    // `exact` (assert_type) requires the two types to be identical, so compare invariantly — any structural
    // difference shows, even one where a side would merely be assignable to the other.
    val variance = if (exact) Variance.INVARIANT else Variance.COVARIANT
    val columns = recursionSafe { structuredColumns(expected, actual, context, variance) } ?: return null
    // A diff that finds no differing part does not explain the mismatch, so the caller keeps its plain message.
    if (columns.none { PyTypeDiffGrid.hasMismatch(it.actual) || PyTypeDiffGrid.hasMismatch(it.expected) }) return null
    return render(columns, headline, footer)
  }

  /**
   * Builds the diff tooltip comparing two parameter lists only (no return type), for overload-vs-implementation
   * and method-override signature mismatches. The given [headline] is shown above the diff.
   */
  @JvmStatic
  @JvmOverloads
  @NlsContexts.Tooltip
  fun paramsDiffTooltip(
    expectedParameters: List<PyCallableParameter>,
    actualParameters: List<PyCallableParameter>,
    headline: HtmlChunk,
    context: TypeEvalContext,
    expectedTypeParameters: PyTypeParameterList? = null,
    actualTypeParameters: PyTypeParameterList? = null,
  ): @NlsContexts.Tooltip String {
    if (!diffTooltipsEnabled()) return plainTooltip(headline)
    // The `self`/`cls` receiver is kept in the rendered signature but its type is shown only when EXPLICITLY
    // annotated, and two implicit receivers are never flagged (their `Self@A` vs `Self@B` difference is legitimate) —
    // see [layout] (display) and [isTypeMismatch] (comparison).
    val paramColumns = recursionSafe { parameterListColumns(expectedParameters, actualParameters, context) }
                       ?: return plainTooltip(headline)
    // A leading `[T: bound]` type-parameter group (when the methods declare type parameters) so a differing bound —
    // base `def f[T: str]` overridden by `def f[T: int]` — is highlighted; otherwise the two rows look identical.
    val columns = typeParameterColumns(expectedTypeParameters, actualTypeParameters, context) + paramColumns
    return render(columns, headline)
  }

  /** A leading `[T: bound, …]` type-parameter-list group for the two signatures, aligned position by position so a
   *  differing bound (base `def f[T: str]` vs override `def f[T: int]`) is highlighted. Empty when neither declares any. */
  private fun typeParameterColumns(expected: PyTypeParameterList?, actual: PyTypeParameterList?, context: TypeEvalContext): List<Col> {
    val expectedParams = expected?.typeParameters.orEmpty()
    val actualParams = actual?.typeParameters.orEmpty()
    if (expectedParams.isEmpty() && actualParams.isEmpty()) return emptyList()
    val columns = mutableListOf(delimColumn("["))
    for (i in 0 until maxOf(expectedParams.size, actualParams.size)) {
      if (i > 0) columns.add(delimColumn(", "))
      columns.addAll(typeParameterSlot(expectedParams.getOrNull(i), actualParams.getOrNull(i), context))
    }
    columns.add(delimColumn("]"))
    return columns
  }

  /** One aligned type parameter: its name (highlighted only when the two sides name it differently) and, when either
   *  side bounds it, a `: ` and the recursed bound diff (so `T: str` vs `T: int` highlights just `str`/`int`). */
  private fun typeParameterSlot(expected: PyTypeParameter?, actual: PyTypeParameter?, context: TypeEvalContext): List<Col> {
    val nameMismatch = expected?.name.orEmpty() != actual?.name.orEmpty()
    val nameCol = Col(PyTypeDiffGrid.value(actual?.name.orEmpty(), nameMismatch), PyTypeDiffGrid.value(expected?.name.orEmpty(), nameMismatch))
    val expectedBound = typeParameterBound(expected, context)
    val actualBound = typeParameterBound(actual, context)
    if (expectedBound == null && actualBound == null) return asSlot(listOf(nameCol))
    return asSlot(buildList {
      add(nameCol)
      add(delimColumn(": "))
      addAll(columns(expectedBound, actualBound, context, Variance.INVARIANT))
    })
  }

  private fun typeParameterBound(typeParameter: PyTypeParameter?, context: TypeEvalContext): PyType? =
    typeParameter?.boundExpression?.let { Ref.deref(PyTypingTypeProvider.getType(it, context)) }

  /** Whether the structural side-by-side type-diff tooltips are enabled (registry-gated, off by default). When off,
   *  inspections fall back to their plain message tooltip; the Problems-view description is unaffected either way. */
  @JvmStatic
  fun diffTooltipsEnabled(): Boolean = Registry.`is`("python.type.checker.diff.tooltip", false)

  /** A cell that shows [type] (rendered as [name]) as one value: a union member by member, so each member keeps its
   *  syntax colour and link. The whole cell is highlighted when it is a [mismatch]. */
  fun typeCell(type: PyType?, @NlsSafe name: String, mismatch: Boolean, context: TypeEvalContext, @NlsSafe suffix: String = ""): Cell =
    unionAwareCell(type, name, mismatch, context, suffix = suffix) { true }

  /** The aligned cells of one value on the [actual] side and the [expected] side, with the column ranges of their slots. */
  class Alignment(val actual: List<Cell>, val expected: List<Cell>, val slots: List<IntRange>)

  /**
   * Aligns an [actual] value with an [expected] type the way an assignment diff does, so that a caller can put the
   * alignment into its own grid. Returns `null` when the two types share no structure to align, or when the alignment
   * finds no differing part.
   */
  fun alignment(expected: PyType?, actual: PyType?, context: TypeEvalContext): Alignment? {
    val columns = recursionSafe { structuredColumns(expected, actual, context) } ?: return null
    // An alignment that finds no differing part does not explain the mismatch.
    if (columns.none { PyTypeDiffGrid.hasMismatch(it.actual) || PyTypeDiffGrid.hasMismatch(it.expected) }) return null
    return Alignment(columns.map { it.actual }, columns.map { it.expected }, slotRanges(columns))
  }

  /**
   * Building the diff evaluates parameter/return types, which can hit the type system's recursion guard on
   * self-referential built-ins like `object`/`type` (it returns a null type in production, throws in tests). The
   * diff is a best-effort enhancement, so a prevented recursion just drops it — the caller keeps the plain message.
   */
  private inline fun recursionSafe(build: () -> List<Col>?): List<Col>? =
    try {
      build()
    }
    catch (_: StackOverflowPreventedException) {
      null
    }

  /** A minimal tooltip showing just [headline], with no diff grid. */
  @NlsContexts.Tooltip
  private fun plainTooltip(headline: HtmlChunk): @NlsContexts.Tooltip String =
    headline.wrapWith("html").toString()

  @NlsContexts.Tooltip
  private fun render(columns: List<Col>, headline: HtmlChunk, footer: HtmlChunk = HtmlChunk.empty()): @NlsContexts.Tooltip String {
    // The expected signature is shown on top and the provided (actual) one below, each clearly labeled. Like an
    // editor diff, the incompatible parts of the expected type are highlighted in green and those of the provided
    // value in red.
    val rows = listOf(
      PyTypeDiffGrid.Row(PyPsiBundle.message("INSP.type.checker.diff.expected.label"), columns.map { it.expected }, PyTypeDiffGrid.Side.EXPECTED),
      PyTypeDiffGrid.Row(PyPsiBundle.message("INSP.type.checker.diff.actual.label"), columns.map { it.actual }, PyTypeDiffGrid.Side.PROVIDED),
    )
    return PyTypeDiffGrid.tooltip(headline, rows, slotRanges(columns), footer)
  }

  // ---- Structural decomposition -------------------------------------------------------------------------------

  /**
   * The variance of a position in the type tree, controlling which direction of assignability must hold there
   * (and therefore which side is the union "source" and how the related-class check is oriented):
   * - **covariant** — the actual value must be assignable to the expected one (return types, tuple elements,
   *   most type arguments);
   * - **contravariant** — the expected value must be accepted by the actual one (callable parameter types);
   * - **invariant** — both must hold (e.g. the element of a `list`, which is invariant). An invariant position
   *   propagates through everything nested in it, so e.g. a `Callable` inside a `list` has invariant parameters.
   */
  private enum class Variance {
    COVARIANT, CONTRAVARIANT, INVARIANT;

    /** The variance of a position nested at [inner] variance inside a position of this variance (the usual
     *  variance "multiplication": invariant is absorbing, otherwise like signs multiply). */
    fun then(inner: Variance): Variance = when {
      this == INVARIANT || inner == INVARIANT -> INVARIANT
      this == inner -> COVARIANT
      else -> CONTRAVARIANT
    }
  }

  /** Whether the [actual]/[expected] pair is incompatible at a position of the given [variance]. */
  private fun typesMismatch(actual: PyType?, expected: PyType?, variance: Variance, context: TypeEvalContext): Boolean =
    breaksTypeVarBound(expected, actual, variance, context) ||
    when (variance) {
      Variance.COVARIANT -> !PyTypeChecker.match(expected, actual, context)
      Variance.CONTRAVARIANT -> !PyTypeChecker.match(actual, expected, context)
      Variance.INVARIANT -> !PyTypeChecker.match(expected, actual, context) || !PyTypeChecker.match(actual, expected, context)
    }

  /**
   * Whether [type] breaks the bound or the constraints of [typeVar], a type variable on the expected side, at a
   * position of the given [variance]. A part compared on its own leaves the type variable unsolved, so it accepts any
   * type. In a covariant position [type] must fit the bound. In a contravariant position, such as a callable
   * parameter, [type] must accept the bound. An invariant position needs both.
   */
  private fun breaksTypeVarBound(typeVar: PyType?, type: PyType?, variance: Variance, context: TypeEvalContext): Boolean {
    if (typeVar !is PyTypeVarType || type == null || type is PyTypeVarType) return false
    fun fits(limit: PyType?): Boolean = when (variance) {
      Variance.COVARIANT -> PyTypeChecker.match(limit, type, context)
      Variance.CONTRAVARIANT -> PyTypeChecker.match(type, limit, context)
      Variance.INVARIANT -> PyTypeChecker.match(limit, type, context) && PyTypeChecker.match(type, limit, context)
    }
    val bound = typeVar.bound
    if (bound != null && !fits(bound)) return true
    val constraints = typeVar.constraints
    return constraints.isNotEmpty() && constraints.none(::fits)
  }

  /** The declared (or inferred) variance of the [index]th type argument of [generic], mirroring
   *  `PyTypeChecker.findTypeParameterVariance`: tuples are covariant, unknown parameters default to covariant. */
  private fun declaredVariance(generic: PyClassType, index: Int, context: TypeEvalContext): Variance {
    if (generic is PyTupleType) return Variance.COVARIANT
    val definition = PyTypeChecker.findGenericDefinitionType(generic.pyClass, context)
    val typeParameter = definition?.typeArguments?.getOrNull(index) as? PyTypeParameterType ?: return Variance.COVARIANT
    if (typeParameter !is PyTypeVarType) return Variance.COVARIANT
    return when (PyInferredVarianceJudgment.getDeclaredOrInferredVariance(typeParameter, context)) {
      PyVariance.CONTRAVARIANT -> Variance.CONTRAVARIANT
      PyVariance.INVARIANT -> Variance.INVARIANT
      else -> Variance.COVARIANT
    }
  }

  /** The columns for one aligned pair: shared structure recursed into, or a single leaf pair. */
  private fun columns(expected: PyType?, actual: PyType?, context: TypeEvalContext, variance: Variance = Variance.COVARIANT, depth: Int = 0): List<Col> =
    structuredColumns(expected, actual, context, variance, depth) ?: leafColumns(expected, actual, context, variance)

  /** Like [columns] but returns `null` when neither side decomposes into alignable structure. */
  private fun structuredColumns(expected: PyType?, actual: PyType?, context: TypeEvalContext, variance: Variance = Variance.COVARIANT, depth: Int = 0): List<Col>? {
    // Recursive types (e.g. `class Node(list[Node])`) would otherwise decompose forever — and we descend the
    // structure directly rather than through PyTypeChecker, so there is no shared cycle guard. Past the limit,
    // stop decomposing and let the caller fall back to a flat leaf/cell.
    if (depth > MAX_NESTING_DEPTH) return null
    compositeColumns(expected, actual, context, variance, depth)?.let { return it }
    if (expected is PyCallableType && actual is PyCallableType && expected.isCallable && actual.isCallable) {
      callableColumns(expected, actual, context, variance, depth)?.let { return it }
    }
    tupleColumns(expected, actual, context, variance, depth)?.let { return it }
    genericColumns(expected, actual, context, variance, depth)?.let { return it }
    return null
  }

  /** A type name for the diff, with literals shown bare (`1`, not `Literal[1]`) — the `Literal[…]` wrapper is
   *  redundant noise in a structural diff, where the value alone is clearer. A callback protocol is shown as the
   *  signature of its `__call__`, because the signature is what the reader compares. */
  @NlsSafe
  private fun bareTypeName(type: PyType?, context: TypeEvalContext): String =
    PythonDocumentationProvider.getTypeName(type, context, PyTypeRendererFeature.BARE_LITERAL,
                                            PyTypeRendererFeature.CALLBACK_PROTOCOL_AS_CALLABLE)

  private fun leafColumns(expected: PyType?, actual: PyType?, context: TypeEvalContext, variance: Variance = Variance.COVARIANT): List<Col> {
    val actualName = bareTypeName(actual, context)
    val expectedName = bareTypeName(expected, context)
    val mismatch = typesMismatch(actual, expected, variance, context)
    // Either side may itself be a union with no member in common with the other side (a union with a shared member is
    // aligned by [compositeColumns] instead). A "source" side (whose values must be accepted) reds each member the
    // other can't take; a "target" side greens each alternative the source doesn't provide, to show what was wanted.
    // Covariant → actual is the source, expected the target; contravariant flips them; invariant treats each side as a
    // source (every member must round-trip).
    val actualMembers = unionMembers(actual)
    val expectedMembers = unionMembers(expected)
    return when (variance) {
      Variance.COVARIANT -> listOf(Col(
        unionAwareCell(actual, actualName, mismatch, context) { a -> !PyTypeChecker.match(expected, a, context) },
        unionAwareCell(expected, expectedName, mismatch, context) { e -> actualMembers.none { PyTypeChecker.match(e, it, context) } },
      ))
      Variance.CONTRAVARIANT -> listOf(Col(
        unionAwareCell(actual, actualName, mismatch, context) { a -> expectedMembers.none { PyTypeChecker.match(a, it, context) } },
        unionAwareCell(expected, expectedName, mismatch, context) { e -> !PyTypeChecker.match(actual, e, context) },
      ))
      Variance.INVARIANT -> listOf(Col(
        unionAwareCell(actual, actualName, mismatch, context) { a -> !PyTypeChecker.match(expected, a, context) },
        unionAwareCell(expected, expectedName, mismatch, context) { e -> !PyTypeChecker.match(actual, e, context) },
      ))
    }
  }

  /** Aligns two types when at least one is a union or intersection, so a top-level composite-type mismatch is shown
   *  member by member — the whole-type structural dispatch can't decompose a composite, so without this the diff
   *  would fall back to a plain message. Returns null when neither side is a union or intersection. */
  private fun compositeColumns(expected: PyType?, actual: PyType?, context: TypeEvalContext, variance: Variance, depth: Int): List<Col>? {
    val isUnion = expected is PyUnionType || actual is PyUnionType
    val isIntersection = expected is PyIntersectionType || actual is PyIntersectionType
    if (!isUnion && !isIntersection) return null
    // A composite is aligned member-by-member at every depth, so the `|`/`&` separators and the matching members line
    // up across the two rows (the grid pads each member into its own column; a member with no counterpart shows as a
    // gap). Two unions with no member in common have nothing to align: at the top level there is no diff, and a nested
    // pair stays a single per-member cell that shows the alternatives that were wanted. Intersections always align.
    alignedCompositeColumns(expected, actual, context, variance, isUnion, depth)?.let { return it }
    if (depth == 0) return null
    return leafColumns(expected, actual, context, variance)
  }

  /** One aligned member pair of two composite types: the member on the actual (top) row and the one on the expected
   *  (bottom) row; either is null when that side has no equivalent member there (rendered as a gap). */
  private class CompositeSlot(val actual: PyType?, val expected: PyType?)

  /**
   * Aligns the members of two composite types (both unions, or both intersections, or one of them a single type)
   * into grid columns: members that are equivalent — or that merely share structure, like `list[int]` and
   * `list[str]` — are paired so they line up in one column (recursing so only their differing inner parts show),
   * and the rest are left one-sided against a gap. A one-sided member is highlighted only when it is the
   * incompatible one (see [oneSidedMemberBad]); a gap is never highlighted.
   */
  private fun alignedCompositeColumns(expected: PyType?, actual: PyType?, context: TypeEvalContext, variance: Variance, isUnion: Boolean, depth: Int): List<Col>? {
    val separator = if (isUnion) " | " else " & "
    val expectedMembers = (if (isUnion) unionMembers(expected) else intersectionMembers(expected)).toList()
    val actualMembers = (if (isUnion) unionMembers(actual) else intersectionMembers(actual)).toList()
    val slots = alignCompositeMembers(expectedMembers, actualMembers, context, depth)
    // Two unions with no member in common are entirely disjoint: the "diff" would be only gaps, less useful than the
    // plain "expected …, got …" message, so don't show it (intersections still render — their members are the point).
    if (isUnion && slots.none { it.expected != null && it.actual != null }) return null
    val columns = mutableListOf<Col>()
    // A row shows the separator only between two of its own members, so a single type against a union has none.
    var actualShown = false
    var expectedShown = false
    slots.forEachIndexed { i, slot ->
      if (i > 0) {
        fun separatorCell(shown: Boolean) = PyTypeDiffGrid.delim(if (shown) separator else "")
        columns.add(Col(separatorCell(actualShown && slot.actual != null), separatorCell(expectedShown && slot.expected != null)))
      }
      actualShown = actualShown || slot.actual != null
      expectedShown = expectedShown || slot.expected != null
      if (slot.expected != null && slot.actual != null) {
        // Equivalent or structurally related: recurse so the pair lines up in one column and only the differing
        // inner parts (e.g. the `int` vs `str` of `list[int]`/`list[str]`) are highlighted.
        columns.addAll(asSlot(columns(slot.expected, slot.actual, context, variance, depth + 1)))
      }
      else {
        // A member on only one side: shown alone against a (never-highlighted) gap, and itself highlighted only
        // when it is the incompatible one.
        val member = slot.expected ?: slot.actual
        val onExpected = slot.expected != null
        val bad = oneSidedMemberBad(member, onExpected, isUnion, expected, actual, variance, context)
        val gap = PyTypeDiffGrid.value("", mismatch = false)
        // A non-highlighted STRUCTURED member (a callable/tuple/generic) would otherwise render as one flat,
        // un-syntax-coloured string (its type name alone carries no link); recurse it against itself so each part
        // gets the platform's colour + links, with the absent opposite side shown as a gap. A highlighted (bad)
        // member, and a plain leaf, keep the single [typeValue] cell (a leaf's own class name is already coloured).
        val decomposed = if (bad) null else structuredColumns(member, member, context, variance, depth + 1)
        if (decomposed != null) {
          columns.addAll(asSlot(decomposed.map { col ->
            if (onExpected) col.withCells(gap, col.expected) else col.withCells(col.actual, gap)
          }))
        }
        else {
          val cell = typeValue(member, bareTypeName(member, context), bad, context)
          columns.addAll(asSlot(listOf(if (onExpected) Col(gap, cell) else Col(cell, gap))))
        }
      }
    }
    return columns
  }

  /** Pairs each expected member with an actual member that is equivalent or, failing that, shares alignable
   *  structure (so `list[int]` pairs with `list[str]`), preserving expected order; unmatched expected members
   *  follow as one-sided slots, then any leftover actual members. */
  private fun alignCompositeMembers(expected: List<PyType?>, actual: List<PyType?>, context: TypeEvalContext, depth: Int): List<CompositeSlot> {
    val usedActual = BooleanArray(actual.size)
    val pairing = IntArray(expected.size) { -1 }
    fun pairBy(matches: (PyType?, PyType?) -> Boolean) {
      for (i in expected.indices) {
        if (pairing[i] >= 0) continue
        val j = actual.indices.firstOrNull { !usedActual[it] && matches(expected[i], actual[it]) }
        if (j != null) { pairing[i] = j; usedActual[j] = true }
      }
    }
    pairBy { e, a -> equivalentTypes(e, a, context) }                              // identical members first,
    pairBy { e, a -> relatedOrigins(e, a, context) && structuredColumns(e, a, context, depth = depth + 1) != null } // then same-shape related ones,
    pairBy { e, a -> structuredColumns(e, a, context, depth = depth + 1) != null } // then any partial (same-shape) matches
    val slots = mutableListOf<CompositeSlot>()
    for (i in expected.indices) slots.add(CompositeSlot(pairing[i].takeIf { it >= 0 }?.let { actual[it] }, expected[i]))
    actual.indices.filter { !usedActual[it] }.forEach { slots.add(CompositeSlot(actual[it], null)) }
    return slots
  }

  /** Whether two class types have related origins (one a subclass of the other), so `set[int]` pairs with `set[str]`
   *  before `list[int]`. Anything other than two class types counts as related. */
  private fun relatedOrigins(a: PyType?, b: PyType?, context: TypeEvalContext): Boolean {
    if (a !is PyClassType || b !is PyClassType) return true
    return a.pyClass.isSubclass(b.pyClass, context) || b.pyClass.isSubclass(a.pyClass, context)
  }

  private fun equivalentTypes(a: PyType?, b: PyType?, context: TypeEvalContext): Boolean =
    PyTypeChecker.match(a, b, context) && PyTypeChecker.match(b, a, context)

  /**
   * Whether a one-sided composite member is the incompatible one. A union under covariance flags only a provided
   * member the expected union can't accept — a provided value may legitimately omit some of the expected
   * alternatives, so an expected-only member stays plain; contravariance is the mirror; invariance flags either
   * side. Every intersection member is required, so any one-sided intersection member differs.
   */
  private fun oneSidedMemberBad(member: PyType?, onExpected: Boolean, isUnion: Boolean, expected: PyType?, actual: PyType?, variance: Variance, context: TypeEvalContext): Boolean {
    return !isUnion ||
           if (onExpected) variance != Variance.COVARIANT && !PyTypeChecker.match(actual, member, context)
           else variance != Variance.CONTRAVARIANT && !PyTypeChecker.match(expected, member, context)
  }

  /** A union's members, or the type itself as a single-member list, for member-by-member comparison. */
  private fun unionMembers(type: PyType?): Collection<PyType?> = (type as? PyUnionType)?.members ?: listOf(type)

  private fun intersectionMembers(type: PyType?): Collection<PyType?> = (type as? PyIntersectionType)?.members ?: listOf(type)

  private fun delimColumn(@NlsSafe text: String): Col = Col(PyTypeDiffGrid.delim(text), PyTypeDiffGrid.delim(text))

  /** [PyTypeDiffGrid.typeValue] with the short form of [type] (see [shortForm]) and its linked parts (see [linkedParts]). */
  private fun typeValue(type: PyType?, @NlsSafe name: String, mismatch: Boolean, context: TypeEvalContext,
                        alignRight: Boolean = false, @NlsSafe suffix: String = ""): Cell =
    PyTypeDiffGrid.typeValue(type, name, mismatch, alignRight, suffix, shortForm(type, name, context), linkedParts(type, name, mismatch, context))

  /** [PyTypeDiffGrid.typeSegment] with the short form of [type] (see [shortForm]) and its linked parts (see [linkedParts]). */
  private fun typeSegment(type: PyType?, @NlsSafe name: String, mismatch: Boolean, context: TypeEvalContext): PyTypeDiffGrid.Segment =
    PyTypeDiffGrid.typeSegment(type, name, mismatch, shortForm(type, name, context), linkedParts(type, name, mismatch, context))

  /**
   * The runs that render [type] (shown as [name]) with a link for each name in it: `dict[str, Any]` links `dict`, `str`
   * and `Any` each to its own declaration, and the brackets get no link. Returns `null` when [type] has no type arguments
   * or union members, or when its parts do not spell [name].
   */
  private fun linkedParts(type: PyType?, @NlsSafe name: String, mismatch: Boolean, context: TypeEvalContext): List<PyTypeDiffGrid.Segment>? {
    val parts = parts(type, name, mismatch, context)
    return parts.takeIf { it.size > 1 && it.joinToString("") { part -> part.text } == name }
  }

  private fun parts(type: PyType?, @NlsSafe name: String, mismatch: Boolean, context: TypeEvalContext): List<PyTypeDiffGrid.Segment> {
    fun joined(types: List<PyType?>, @NlsSafe separator: String): List<PyTypeDiffGrid.Segment> =
      types.flatMapIndexed { i, member ->
        val memberParts = parts(member, bareTypeName(member, context), mismatch, context)
        if (i == 0) memberParts else listOf(PyTypeDiffGrid.typeDelim(separator, mismatch)) + memberParts
      }

    if (type is PyUnionType) return joined(type.members.toList(), " | ")
    if (type is PyClassType && !type.isDefinition && type.isParameterized) {
      @NlsSafe val base = name.substringBefore('[', missingDelimiterValue = "")
      if (base.isNotEmpty()) {
        return listOf(PyTypeDiffGrid.typeSegment(type, base, mismatch), PyTypeDiffGrid.typeDelim("[", mismatch)) +
               joined(type.typeArguments, ", ") + PyTypeDiffGrid.typeDelim("]", mismatch)
      }
    }
    return listOf(PyTypeDiffGrid.typeSegment(type, name, mismatch))
  }

  /**
   * The short form of [type] (shown as [name]) for the grid to use in place of a long name: `Name[…]` for a
   * parameterized class, and `(…) -> R` for a callable or a callback protocol, with a long `R` in its own short form.
   * Each name in it keeps its syntax colour and link. Returns `null` when [name] is short enough to show in full, or
   * when [type] has no short form.
   */
  private fun shortForm(type: PyType?, @NlsSafe name: String, context: TypeEvalContext): List<PyTypeDiffGrid.Segment>? {
    if (name.length <= PyTypeDiffGrid.SHORTENED_TEXT_LENGTH || type is PyUnionType) return null
    val callable = type is PyCallableType && type.isCallable && (type !is PyClassType || type.isCallbackProtocolInstance(context))
    if (callable) {
      val returnType = type.getReturnType(context)
      val returnName = bareTypeName(returnType, context)
      val returnPart = shortForm(returnType, returnName, context) ?: listOf(PyTypeDiffGrid.typeSegment(returnType, returnName, mismatch = false))
      return listOf(PyTypeDiffGrid.segmentDelim("(${PyTypeDiffGrid.ELLIPSIS}) -> ")) + returnPart
    }
    if (type is PyClassType && !type.isDefinition) {
      @NlsSafe val base = name.substringBefore('[', missingDelimiterValue = "")
      if (base.isNotEmpty()) {
        return listOf(PyTypeDiffGrid.typeSegment(type, base, mismatch = false), PyTypeDiffGrid.segmentDelim("[${PyTypeDiffGrid.ELLIPSIS}]"))
      }
    }
    return null
  }

  /**
   * A value cell for [type] (pre-rendered as [typeName]). A union is rendered member by member. When the column is
   * a [mismatch], only the members for which [isBadMember] is true are highlighted, so only the part of the union that
   * actually fails stands out. Any other type is rendered whole (highlighted iff [mismatch]).
   */
  private fun unionAwareCell(
    type: PyType?,
    @NlsSafe typeName: String,
    mismatch: Boolean,
    context: TypeEvalContext,
    alignRight: Boolean = false,
    @NlsSafe suffix: String = "",
    isBadMember: (PyType?) -> Boolean,
  ): Cell {
    val members = (type as? PyUnionType)?.members
    if (members == null || members.size < 2) {
      return typeValue(type, typeName, mismatch, context, alignRight, suffix)
    }
    // A union is always split into its members, so each member keeps its syntax colour and link. The whole union has no
    // rich rendering of its own.
    val segments = mutableListOf<PyTypeDiffGrid.Segment>()
    members.forEachIndexed { i, member ->
      if (i > 0) segments.add(PyTypeDiffGrid.segmentDelim(" | "))
      val name = bareTypeName(member, context)
      segments.add(typeSegment(member, name, mismatch && isBadMember(member), context))
    }
    return PyTypeDiffGrid.segmented(segments, alignRight, suffix)
  }

  private fun tupleColumns(expected: PyType?, actual: PyType?, context: TypeEvalContext, variance: Variance, depth: Int): List<Col>? {
    if (expected !is PyTupleType || actual !is PyTupleType) return null
    // A named tuple is shown by its own name, so its fields are not aligned as the elements of a plain `tuple`.
    if (expected is PyNamedTupleType || actual is PyNamedTupleType) return null
    if (expected.isHomogeneous || actual.isHomogeneous) return null
    if (expected.elementCount != actual.elementCount || expected.elementCount == 0) return null
    // A tuple is covariant in its elements, so each element keeps the tuple's own variance.
    return bracketed("tuple", "tuple", argumentColumns(expected.elementTypes, actual.elementTypes, context, depth) { variance },
                     actualType = actual, expectedType = expected)
  }

  private fun genericColumns(expected: PyType?, actual: PyType?, context: TypeEvalContext, variance: Variance, depth: Int): List<Col>? {
    // Tuples are a `PyClassType` too, but they're aligned by [tupleColumns]; a tuple reaching here was
    // rejected there (homogeneous, or mismatched arity), so it must stay a flat leaf — not be decomposed as a
    // 1-argument generic (which would drop a homogeneous tuple's `...`). A named tuple has type arguments of its class.
    if ((expected is PyTupleType && expected !is PyNamedTupleType) || (actual is PyTupleType && actual !is PyNamedTupleType)) return null
    val expectedClass = expected as? PyClassType ?: return null
    val actualClass = actual as? PyClassType ?: return null
    // The type arguments of a named tuple belong to its own class. They do not align with those of another class.
    if ((expected is PyNamedTupleType || actual is PyNamedTupleType) && expectedClass.pyClass != actualClass.pyClass) return null
    val expectedArgs = expectedClass.typeArguments
    val actualArgs = actualClass.typeArguments
    if (expectedArgs.isEmpty() && actualArgs.isEmpty()) return null
    // The type arguments of related origins — the same class, or one a subclass of the other (either direction; the
    // per-argument variance below decides what is actually incompatible) — are aligned. Unrelated origins are aligned
    // only position by position with the same arity (a `list[int]` where a `set[int]` is expected), so the diff shows
    // the differing container; otherwise they are a single red leaf pair.
    val related = actualClass.pyClass.isSubclass(expectedClass.pyClass, context) ||
                  expectedClass.pyClass.isSubclass(actualClass.pyClass, context)
    if (!related && expectedArgs.size != actualArgs.size) return null
    val expectedName = expectedClass.pyClass.name ?: return null
    val actualName = actualClass.pyClass.name ?: return null
    // The container kinds themselves are incompatible when the actual class isn't a subclass of the expected one
    // (e.g. a `Sequence` assigned where a `list` is expected): then the base names are red too, not just the
    // differing type arguments. The reverse (a `list` where a `Sequence` is expected) is a fine container kind.
    val baseMismatch = !actualClass.pyClass.isSubclass(expectedClass.pyClass, context)
    val definition = PyTypeChecker.findGenericDefinitionType(expectedClass.pyClass, context)
    // A `ParamSpec` generic (`A[**P]`) is parameterized by a parameter list, so its arguments are rendered
    // exactly like a callable's parameters (parens, aligned names, per-type decomposition) rather than as plain
    // type arguments. `P` is invariant in the class, so the parameters are compared invariantly.
    if (definition?.typeArguments?.any { it is PyParamSpecType } == true) {
      if (!related) return null
      val paramColumns = parameterListColumns(paramSpecParameters(expectedArgs), paramSpecParameters(actualArgs), context, Variance.INVARIANT, depth)
      return bracketed(actualName, expectedName, paramColumns, baseMismatch, actualClass, expectedClass)
    }
    // Same arity: align type arguments one-to-one, each at the container position's variance composed with the
    // parameter's declared variance — so a `list` element (invariant) is invariant, `Sequence` (covariant) keeps
    // it, etc.
    val argColumns =
      if (expectedArgs.size == actualArgs.size)
        argumentColumns(expectedArgs, actualArgs, context, depth) { i -> variance.then(declaredVariance(expectedClass, i, context)) }
      // Differing arity is only alignable for a variadic generic (parameterized by a `TypeVarTuple`): it absorbs
      // the differing middle run; any leftover argument is shown as extra (red).
      else variadicArgColumns(definition, expectedClass, expectedArgs, actualArgs, variance, context, depth) ?: return null
    return bracketed(actualName, expectedName, argColumns, baseMismatch, actualClass, expectedClass)
  }

  /** The parameters captured by a `ParamSpec` argument: a `[a, b]`-style list contributes its parameters
   *  directly; a bare argument list (`A[int, str]`) is a series of anonymous positional parameters. */
  private fun paramSpecParameters(args: List<PyType?>): List<PyCallableParameter> {
    (args.singleOrNull() as? PyCallableParameterListType)?.let { return it.getParameters() }
    return args.map { PyCallableParameterImpl.nonPsi(it) }
  }

  /** One aligned generic type-argument: present on each side or not (a `TypeVarTuple` may absorb more arguments
   *  on one side than the other, leaving extras with no counterpart). */
  private class ArgSlot(
    val actual: PyType?,
    val expected: PyType?,
    val hasActual: Boolean,
    val hasExpected: Boolean,
    val variance: Variance,
  )

  /**
   * The column(s) for the type arguments of a variadic generic whose two instantiations have different arity.
   * Returns `null` when the generic isn't actually variadic (no `TypeVarTuple` in its [definition]) and so the
   * differing arity can't be aligned. The arguments fixed before/after the `TypeVarTuple` are matched up
   * positionally (from the left and from the right respectively); the `TypeVarTuple` itself absorbs the run in
   * between, aligned from the left, with any surplus argument on either side shown as an extra red cell.
   */
  private fun variadicArgColumns(
    definition: PyClassType?,
    generic: PyClassType,
    expectedArgs: List<PyType?>,
    actualArgs: List<PyType?>,
    variance: Variance,
    context: TypeEvalContext,
    depth: Int,
  ): List<Col>? {
    if (definition == null) return null
    // The TypeVarTuple's index is exactly the count of fixed parameters before it.
    val fixedLeft = definition.typeArguments.indexOfFirst { it is PyTypeVarTupleType }
    if (fixedLeft < 0) return null
    val fixedRight = definition.typeArguments.size - fixedLeft - 1
    if (expectedArgs.size < fixedLeft + fixedRight || actualArgs.size < fixedLeft + fixedRight) return null

    val slots = mutableListOf<ArgSlot>()
    for (i in 0 until fixedLeft) {
      slots.add(ArgSlot(actualArgs[i], expectedArgs[i], true, true, variance.then(declaredVariance(generic, i, context))))
    }
    val actualMiddle = actualArgs.subList(fixedLeft, actualArgs.size - fixedRight)
    val expectedMiddle = expectedArgs.subList(fixedLeft, expectedArgs.size - fixedRight)
    // The variadic parameter is invariant, so its absorbed elements are too.
    for (m in 0 until maxOf(actualMiddle.size, expectedMiddle.size)) {
      slots.add(ArgSlot(actualMiddle.getOrNull(m), expectedMiddle.getOrNull(m), m < actualMiddle.size, m < expectedMiddle.size, Variance.INVARIANT))
    }
    for (r in 0 until fixedRight) {
      val definitionIndex = fixedLeft + 1 + r
      slots.add(ArgSlot(actualArgs[actualArgs.size - fixedRight + r], expectedArgs[expectedArgs.size - fixedRight + r], true, true,
                        variance.then(declaredVariance(generic, definitionIndex, context))))
    }

    val columns = mutableListOf<Col>()
    slots.forEachIndexed { index, slot ->
      val elementColumns = asSlot(renderArgSlot(slot, context, depth + 1))
      columns.addAll(if (index < slots.lastIndex) withTrailingComma(elementColumns) else elementColumns)
    }
    return columns
  }

  private fun renderArgSlot(slot: ArgSlot, context: TypeEvalContext, depth: Int): List<Col> {
    if (slot.hasActual && slot.hasExpected) return columns(slot.expected, slot.actual, context, slot.variance, depth)
    // A surplus argument on one side has no counterpart, so it is the incompatibility: shown red, while the side
    // that lacks it gets an empty mismatch cell the grid paints as a missing-position block across the column.
    val actualCell = if (slot.hasActual) typeValue(slot.actual, bareTypeName(slot.actual, context), mismatch = true, context)
                     else PyTypeDiffGrid.value("", mismatch = true)
    val expectedCell = if (slot.hasExpected) typeValue(slot.expected, bareTypeName(slot.expected, context), mismatch = true, context)
                       else PyTypeDiffGrid.value("", mismatch = true)
    return listOf(Col(actualCell, expectedCell))
  }

  /** Wraps inner type-argument [inner] columns with the base name and brackets: `name[ … ]`. The base name is a
   *  type name, so it gets the normal (value) color — never muted; only the brackets and commas are muted
   *  delimiters. It is highlighted red on both sides when [baseMismatch] — the container kinds themselves are
   *  incompatible (e.g. a `Sequence` where a `list` is expected), not just their type arguments. */
  private fun bracketed(@NlsSafe actualName: String, @NlsSafe expectedName: String, inner: List<Col>, baseMismatch: Boolean = false,
                        actualType: PyType? = null, expectedType: PyType? = null): List<Col> =
    buildList {
      add(Col(PyTypeDiffGrid.typeValue(actualType, actualName, baseMismatch), PyTypeDiffGrid.typeValue(expectedType, expectedName, baseMismatch)))
      add(delimColumn("["))
      addAll(inner)
      add(delimColumn("]"))
    }

  /** The inner aligned columns (with separating commas) for same-arity type arguments — without the surrounding
   *  base name or brackets. Each argument is recursed into at the variance given by [elementVariance]. */
  private fun argumentColumns(
    expectedArgs: List<PyType?>,
    actualArgs: List<PyType?>,
    context: TypeEvalContext,
    depth: Int,
    elementVariance: (Int) -> Variance,
  ): List<Col> {
    val columns = mutableListOf<Col>()
    expectedArgs.indices.forEach { i ->
      val elementColumns = asSlot(columns(expectedArgs[i], actualArgs[i], context, elementVariance(i), depth + 1))
      // The comma after an element hugs it (and the padding falls after the comma), so attach it as a suffix
      // of the element's last column rather than as a separate column.
      columns.addAll(if (i < expectedArgs.lastIndex) withTrailingComma(elementColumns) else elementColumns)
    }
    return columns
  }

  private fun withTrailingComma(elementColumns: List<Col>): List<Col> {
    if (elementColumns.isEmpty()) return elementColumns
    val last = elementColumns.last()
    val withComma = last.withCells(PyTypeDiffGrid.withSuffix(last.actual, ", "), PyTypeDiffGrid.withSuffix(last.expected, ", "))
    return elementColumns.dropLast(1) + withComma
  }

  // ---- Callable layout ----------------------------------------------------------------------------------------

  private fun callableColumns(expected: PyCallableType, actual: PyCallableType, context: TypeEvalContext, variance: Variance = Variance.COVARIANT, depth: Int = 0): List<Col>? {
    val expectedParameters = expected.getParameters(context) ?: return null
    val actualParameters = actual.getParameters(context) ?: return null

    val expectedFunction = callableFunction(expected)
    val actualFunction = callableFunction(actual)
    var expectedAsync = expectedFunction?.isAsync == true
    var actualAsync = actualFunction?.isAsync == true
    // Only one side is an `async def`, but its coroutine is compatible with the other side's return type (for example
    // `Callable[..., Awaitable[int]]`). The source form would then show a false mismatch, so compare the real types.
    if (expectedAsync != actualAsync &&
        !typesMismatch(actual.getReturnType(context), expected.getReturnType(context), variance, context)) {
      expectedAsync = false
      actualAsync = false
    }

    val columns = mutableListOf<Col>()
    // The `async` modifier, in source form, on the side(s) whose callable is a coroutine function — highlighted
    // when only one side has it, since an `async def` isn't assignable where a plain callable is expected.
    if (expectedAsync || actualAsync) {
      val mismatch = expectedAsync != actualAsync
      columns.add(Col(asyncModifierCell(actualAsync, mismatch), asyncModifierCell(expectedAsync, mismatch)))
    }
    // The leading `[T, …]` type-parameter list, in source form, so a generic function reads `[T](T) -> …`; when both
    // sides are generic a differing name or bound is highlighted position-by-position.
    columns.addAll(callableTypeParameterColumns(expectedFunction?.typeParameterList, actualFunction?.typeParameterList, context))

    // Parameters are contravariant relative to the callable's own position; the return type keeps it. For an async
    // function the return is shown as its source form (`int`), not the desugared `Coroutine[Any, Any, int]`.
    val parameterVariance = variance.then(Variance.CONTRAVARIANT)
    columns.addAll(parameterListColumns(expectedParameters, actualParameters, context, parameterVariance, depth))
    columns.add(delimColumn(" -> "))
    columns.addAll(columns(sourceReturnType(expected, expectedAsync, context), sourceReturnType(actual, actualAsync, context), context, variance, depth + 1))
    return columns
  }

  /** The declaring function behind [type], when it is a plain `def`/`async def` (not a synthesized `Callable[…]`
   *  or a lambda) — the source of the `async` modifier and the type-parameter list. */
  private fun callableFunction(type: PyCallableType): PyFunction? = (type as? PyFunctionType)?.callable as? PyFunction

  /** The return type in source form: for an `async def` the awaited result (`int`), not the desugared coroutine
   *  ([PyCallableType.getReturnType] yields `Coroutine[Any, Any, int]`); everything else is returned unchanged. */
  private fun sourceReturnType(type: PyCallableType, isAsync: Boolean, context: TypeEvalContext): PyType? {
    val returnType = type.getReturnType(context)
    return if (isAsync) PyTypingTypeProvider.unwrapCoroutineReturnType(returnType)?.get() ?: returnType else returnType
  }

  private fun asyncModifierCell(present: Boolean, mismatch: Boolean): Cell =
    if (present) PyTypeDiffGrid.value("async ", mismatch) else PyTypeDiffGrid.value("", mismatch = false)

  /**
   * The leading `[T, …]` type-parameter group for the two callables. When only one side is generic there is nothing
   * to align, so its list is rendered as a plain (unhighlighted) prefix on that side and the other side stays bare;
   * when both are generic they are aligned position-by-position (reusing [typeParameterColumns]) so a differing name
   * or bound is highlighted.
   */
  private fun callableTypeParameterColumns(expected: PyTypeParameterList?, actual: PyTypeParameterList?, context: TypeEvalContext): List<Col> {
    val expectedParams = expected?.typeParameters.orEmpty()
    val actualParams = actual?.typeParameters.orEmpty()
    return when {
      expectedParams.isEmpty() && actualParams.isEmpty() -> emptyList()
      expectedParams.isEmpty() || actualParams.isEmpty() ->
        listOf(Col(plainTypeParameterList(actualParams, context), plainTypeParameterList(expectedParams, context)))
      else -> typeParameterColumns(expected, actual, context)
    }
  }

  /** A whole type-parameter list `[T, U: bound]` rendered as one plain, unhighlighted cell (empty when there are none). */
  private fun plainTypeParameterList(params: List<PyTypeParameter>, context: TypeEvalContext): Cell {
    if (params.isEmpty()) return PyTypeDiffGrid.value("", mismatch = false)
    return PyTypeDiffGrid.value(params.joinToString(", ", "[", "]") { typeParameterSource(it, context) }, mismatch = false)
  }

  /** A single type parameter in source form: its name, plus `: bound` when it is bounded. */
  @NlsSafe
  private fun typeParameterSource(param: PyTypeParameter, context: TypeEvalContext): String {
    val name = param.name.orEmpty()
    val bound = typeParameterBound(param, context) ?: return name
    return "$name: ${bareTypeName(bound, context)}"
  }

  private fun parameterListColumns(
    expectedParameters: List<PyCallableParameter>,
    actualParameters: List<PyCallableParameter>,
    context: TypeEvalContext,
    variance: Variance = Variance.CONTRAVARIANT,
    depth: Int = 0,
  ): List<Col> {
    val expectedLayout = layout(expectedParameters, context)
    val actualLayout = layout(actualParameters, context)
    // When the expected signature names none of its parameters (e.g. a bare `Callable[[str, int], int]`), the
    // actual parameter names are just noise on the rows that already line up — so they are hidden, except on the
    // parameters that actually differ, where the name still helps the reader spot which one is wrong.
    val hideMatchedNames = expectedLayout.columns.isNotEmpty() && expectedLayout.columns.all { it.rawName == null }

    val columns = mutableListOf(Col(PyTypeDiffGrid.delim("(" + actualLayout.leading), PyTypeDiffGrid.delim("(" + expectedLayout.leading)))
    for (slot in alignParameters(actualLayout.columns, expectedLayout.columns, context, variance)) {
      columns.addAll(renderSlot(slot, hideMatchedNames, context, variance, depth))
    }
    columns.add(delimColumn(")"))
    return columns
  }

  /**
   * One aligned grid slot: the actual-side and expected-side parameter shown on it. Either may be `null` for
   * padding, which happens when a `*args`/`**kwargs` container on one side absorbs several parameters from the
   * other: the container is rendered once and the parameters it absorbs are expanded opposite empty cells.
   *
   * [actualTypeMismatch]/[expectedTypeMismatch] are tracked per side because an absorbing container reds as a
   * whole when it rejects *any* of the parameters it absorbs, while each absorbed parameter reds on its own.
   * [expectedAgainst] is the actual-side type the expected cell is checked against (for per-union-member
   * highlighting) — the absorbing container's element type on the cells it absorbs.
   *
   * [actualMissing]/[expectedMissing] mark a one-to-one slot where that side has no parameter at all while the
   * other does (the provided signature lacks a parameter the expected one mandates, or vice versa). The empty
   * side is then painted as a visible "missing position" background block rather than an invisible empty cell.
   * They are never set on a container's absorbed-padding slots, whose empty side is intentional, not missing.
   */
  private class Slot(
    val actual: ParamColumn?,
    val expected: ParamColumn?,
    val actualTypeMismatch: Boolean,
    val expectedTypeMismatch: Boolean,
    val expectedAgainst: PyType?,
    val actualMissing: Boolean = false,
    val expectedMissing: Boolean = false,
  ) {
    init {
      PyAnyType.validate(expectedAgainst)
    }
  }

  /**
   * Aligns two parameter lists into [Slot]s, mirroring the spec's callable-compatibility mapping but tolerant of
   * mismatches (it keeps going past them so the whole diff can be shown). A `*args`/`**kwargs` container on one
   * side absorbs the run of plain parameters opposite it — each checked against the container's element type —
   * plus the other side's matching container, if any; the container is shown once and the absorbed parameters
   * are expanded against empty padding cells. Everything else is aligned one-to-one.
   */
  private fun alignParameters(actual: List<ParamColumn>, expected: List<ParamColumn>, context: TypeEvalContext, variance: Variance): List<Slot> {
    val slots = mutableListOf<Slot>()
    var i = 0
    var j = 0
    while (i < actual.size || j < expected.size) {
      val actualParam = actual.getOrNull(i)
      val expectedParam = expected.getOrNull(j)
      when {
        // An actual `*args`/`**kwargs` absorbs the opposite run of plain parameters (each checked against the
        // container's element type) plus the expected container, if present. It is shown on the first slot; the
        // absorbed parameters are expanded against empty actual cells on the following slots.
        actualParam != null && actualParam.container && expectedParam != null && !expectedParam.container -> {
          val absorbed = mutableListOf<ParamColumn>()
          while (j < expected.size && !expected[j].container) absorbed.add(expected[j++])
          if (j < expected.size) absorbed.add(expected[j++])
          val containerReds = absorbed.any { typesMismatch(actualParam.matchType, it.matchType, variance, context) }
          absorbed.forEachIndexed { index, e ->
            val reds = typesMismatch(actualParam.matchType, e.matchType, variance, context)
            slots.add(Slot(if (index == 0) actualParam else null, e, if (index == 0) containerReds else false, reds, actualParam.matchType))
          }
          i++
        }
        // Symmetric: an expected `*args`/`**kwargs` absorbs the opposite run of actual parameters.
        expectedParam != null && expectedParam.container && actualParam != null && !actualParam.container -> {
          val absorbed = mutableListOf<ParamColumn>()
          while (i < actual.size && !actual[i].container) absorbed.add(actual[i++])
          if (i < actual.size) absorbed.add(actual[i++])
          val containerReds = absorbed.any { typesMismatch(it.matchType, expectedParam.matchType, variance, context) }
          absorbed.forEachIndexed { index, a ->
            val reds = typesMismatch(a.matchType, expectedParam.matchType, variance, context)
            slots.add(Slot(a, if (index == 0) expectedParam else null, reds, if (index == 0) containerReds else false, expectedParam.matchType))
          }
          j++
        }
        else -> {
          val mismatch = isTypeMismatch(actualParam, expectedParam, variance, context)
          slots.add(Slot(actualParam, expectedParam, mismatch, mismatch, actualParam?.matchType ?: PyAnyType.unknown,
                    actualMissing = actualParam == null, expectedMissing = expectedParam == null))
          if (actualParam != null) i++
          if (expectedParam != null) j++
        }
      }
    }
    return slots
  }

  /** Renders one aligned [slot] as its name, type and default grid columns. */
  private fun renderSlot(slot: Slot, hideMatchedNames: Boolean, context: TypeEvalContext, variance: Variance, depth: Int): List<Col> {
    val actual = slot.actual
    val expected = slot.expected
    // A name is the incompatibility when keyword-callable parameters disagree on it, when one side can't be passed
    // the way the other requires (a keyword-only vs. positional-only parameter — see [isKindMismatch]), or when this
    // is a surplus/missing parameter — one side has it, the other doesn't: the WHOLE parameter is the mismatch, so
    // its name is highlighted alongside its type (e.g. a provided `a: int` where no parameter is expected reds both).
    val nameMismatch = isNameMismatch(actual, expected) || isKindMismatch(actual, expected) ||
                       slot.actualMissing || slot.expectedMissing
    val defaultMismatch = isDefaultMismatch(actual, expected)
    val showName = !hideMatchedNames || slot.actualTypeMismatch || slot.expectedTypeMismatch || defaultMismatch || nameMismatch
    // Name part: right-aligned so the `: type` parts line up vertically across both rows — EXCEPT when one side is
    // typed and the other isn't (a base `self: int` overridden by a bare `self`), where right-alignment would shove
    // the bare name under the other's `: `; there both are left-aligned so the identifiers line up instead. It is
    // highlighted only when the names themselves are the incompatibility (keyword-callable parameters must share a
    // name). An anonymous or positional-only parameter opposite a named one has no name to color, so its empty cell
    // is rendered as a missing-position gap by the grid (see [PyTypeDiffGrid.line]), making the absent name visible.
    val typeAsymmetric = actual != null && expected != null && actual.type.isEmpty() != expected.type.isEmpty()
    val nameColumn = Col(
      PyTypeDiffGrid.value(nameText(actual, hideMatchedNames, showName), nameMismatch, alignRight = !typeAsymmetric),
      PyTypeDiffGrid.value(nameText(expected, hideMatchedNames, showName), nameMismatch, alignRight = !typeAsymmetric),
    )
    val typeColumns = parameterTypeColumns(slot, context, variance, depth)
    // The ` = ...` default is its own cell so it can be highlighted on its own (a parameter that drops a
    // required default is incompatible even when the types match). The comma/separators hug it as a suffix.
    val defaultColumn = Col(
      PyTypeDiffGrid.value(actual?.default.orEmpty(), defaultMismatch, suffix = actual?.suffix.orEmpty()),
      PyTypeDiffGrid.value(expected?.default.orEmpty(), defaultMismatch, suffix = expected?.suffix.orEmpty()),
    )
    val columns = listOf(nameColumn) + typeColumns + defaultColumn
    // An absent parameter on one side is empty in every column; mark those cells as a mismatch so the grid paints
    // each as a missing-position gap across the column the other side occupies.
    return asSlot(when {
      slot.actualMissing -> columns.map { it.withCells(PyTypeDiffGrid.value("", mismatch = true), it.expected) }
      slot.expectedMissing -> columns.map { it.withCells(it.actual, PyTypeDiffGrid.value("", mismatch = true)) }
      else -> columns
    })
  }

  /**
   * The grid column(s) for a parameter's type at the given [variance] (usually contravariant, but e.g. invariant
   * for a parameter of a `Callable` nested in a `list`). When both sides share structure (a generic or tuple
   * whose element types differ, e.g. a `list` of `int` vs a `list` of `str`) the type is decomposed so only the
   * differing sub-part is highlighted — the shared wrapper stays plain. This applies to a `*args`/`**kwargs`
   * container too: its element type is decomposed against the parameter opposite it. Otherwise it is a single
   * cell: when contravariant the expected type is the source whose union members may individually fail and the
   * actual type is the whole acceptor; otherwise both sides are shown whole.
   */
  private fun parameterTypeColumns(slot: Slot, context: TypeEvalContext, variance: Variance, depth: Int): List<Col> {
    val actual = slot.actual
    val expected = slot.expected
    // Only decompose when both sides actually show a type. A hidden type (an implicit `self`, rendered as the bare
    // name) has nothing to align structurally — its real type is kept only to detect the mismatch, never to display.
    if (actual != null && expected != null && actual.type.isNotEmpty() && expected.type.isNotEmpty()) {
      structuredColumns(expected.matchType, actual.matchType, context, variance, depth + 1)?.let { return it }
    }
    val expectedTypeCell =
      if (expected != null && expected.container) typeValue(expected.matchType, expected.type, slot.expectedTypeMismatch, context)
      else if (variance == Variance.CONTRAVARIANT)
        unionAwareCell(expected?.matchType, expected?.type.orEmpty(), slot.expectedTypeMismatch, context) {
          !PyTypeChecker.match(slot.expectedAgainst, it, context)
        }
      else typeValue(expected?.matchType, expected?.type.orEmpty(), slot.expectedTypeMismatch, context)
    return listOf(Col(typeValue(actual?.matchType, actual?.type.orEmpty(), slot.actualTypeMismatch, context), expectedTypeCell))
  }

  /**
   * The text for a parameter's name cell. A `*args`/`**kwargs` marker is structural, not just a name, so it is
   * always shown — but when names are hidden its identifier is dropped, leaving just `*`/`**` (with a trailing
   * `: ` when the parameter is typed). Ordinary parameter names are shown only when [showName].
   */
  @NlsSafe
  private fun nameText(column: ParamColumn?, hideMatchedNames: Boolean, showName: Boolean): String {
    if (column == null) return ""
    if (column.container) {
      return if (hideMatchedNames) column.prefix + (if (column.type.isNotEmpty()) ": " else "") else column.name
    }
    return if (showName) column.name else ""
  }

  /** A parameter type is incompatible when it fails the assignability the [variance] requires (usually
   *  contravariant — the actual parameter must accept the expected one). A missing side is always a mismatch. */
  private fun isTypeMismatch(actual: ParamColumn?, expected: ParamColumn?, variance: Variance, context: TypeEvalContext): Boolean {
    if (actual == null && expected == null) return false
    if (actual == null || expected == null) return true
    // Two implicit `self`/`cls` receivers differ legitimately (`Self@A` vs `Self@B`) — never flag that. An explicit
    // annotation on either side IS a real constraint, so there it is compared against the other side's real receiver.
    if (actual.selfImplicit && expected.selfImplicit) return false
    return typesMismatch(actual.matchType, expected.matchType, variance, context)
  }

  /** The actual must keep any default the expected one has — otherwise it requires an argument the expected
   *  signature treats as optional, which makes it unassignable even when the types match. */
  private fun isDefaultMismatch(actual: ParamColumn?, expected: ParamColumn?): Boolean =
    actual != null && expected != null && expected.hasDefault && !actual.hasDefault

  /** Keyword-callable parameters must share a name. Positional-only (`/`) and anonymous parameters are matched
   *  by position, so a name difference there is not an incompatibility. */
  private fun isNameMismatch(actual: ParamColumn?, expected: ParamColumn?): Boolean {
    if (actual == null || expected == null) return false
    if (actual.positionalOnly || expected.positionalOnly) return false
    val actualName = actual.rawName ?: return false
    val expectedName = expected.rawName ?: return false
    return actualName != expectedName
  }

  /** The actual must accept every calling convention the expected one supports: if the expected parameter can be
   *  passed positionally the actual must accept a positional argument (a keyword-only `*, a` can't), and if the
   *  expected one can be passed by keyword the actual must accept it by name (a positional-only `a, /` can't).
   *  Either way the parameter doesn't match because of how it's named/passed, even when the types agree.
   *  Containers are aligned by absorption, not here. */
  private fun isKindMismatch(actual: ParamColumn?, expected: ParamColumn?): Boolean {
    if (actual == null || expected == null || actual.container || expected.container) return false
    val positionalBridgeFails = expected.acceptsPositional && !actual.acceptsPositional
    val keywordBridgeFails = expected.acceptsKeyword && !actual.acceptsKeyword
    return positionalBridgeFails || keywordBridgeFails
  }

  /** One aligned parameter column: a (right-aligned) name part, a (left-aligned) type part, a `= ...` default
   *  part, and a trailing run of commas and `/`/`*` separators. */
  private class ParamColumn(
    @NlsSafe val name: String,
    @NlsSafe val prefix: String,
    @NlsSafe val type: String,
    @NlsSafe val default: String,
    @NlsSafe val suffix: String,
    val matchType: PyType?,
    val hasDefault: Boolean,
    @NlsSafe val rawName: String?,
    val positionalOnly: Boolean,
    val keywordOnly: Boolean,
    val container: Boolean,
    /** A `self`/`cls` receiver with no explicit annotation: its (implicit) type is hidden, and two such receivers
     *  are never compared (`Self@A` vs `Self@B` differs by design). */
    val selfImplicit: Boolean,
  ) {
    init {
      PyAnyType.validate(matchType)
    }
    /** A keyword-only parameter (after a bare `*` or `*args`) can't be supplied positionally. */
    val acceptsPositional: Boolean get() = !keywordOnly
    /** A positional-only (`/` or anonymous) parameter has no name a caller can pass it by. */
    val acceptsKeyword: Boolean get() = rawName != null && !positionalOnly
  }

  private class Layout(@NlsSafe val leading: String, val columns: List<ParamColumn>)

  /**
   * Splits a parameter list into aligned columns. `/` and `*` separators do not become columns of their own —
   * they are folded into the trailing [ParamColumn.suffix] of the preceding real parameter (or into
   * [Layout.leading] when no parameter precedes them) so the real parameters keep lining up across both signatures.
   */
  private fun layout(parameters: List<PyCallableParameter>, context: TypeEvalContext): Layout {
    data class RealColumn(
      @NlsSafe val name: String,
      @NlsSafe val prefix: String,
      @NlsSafe val type: String,
      val hasDefault: Boolean,
      val matchType: PyType?,
      @NlsSafe val rawName: String?,
      var positionalOnly: Boolean,
      val keywordOnly: Boolean,
      val container: Boolean,
      val selfImplicit: Boolean,
      val separatorsAfter: MutableList<String>,
    )

    val realColumns = mutableListOf<RealColumn>()
    val leadingSeparators = mutableListOf<String>()
    // Everything after a bare `*` (or after a `*args`) is keyword-only and so can't be supplied positionally.
    var keywordOnly = false

    for (parameter in parameters) {
      val separator = separatorToken(parameter)
      if (separator != null) {
        if (realColumns.isEmpty()) leadingSeparators.add(separator) else realColumns.last().separatorsAfter.add(separator)
        // Every parameter before a `/` is positional-only, so its name doesn't participate in matching.
        if (parameter.isPositionOnlySeparator) realColumns.forEach { it.positionalOnly = true }
        if (parameter.isKeywordOnlySeparator) keywordOnly = true
        continue
      }
      val argumentType = parameter.getArgumentType(context)
      // The `self`/`cls` receiver's type is hidden unless EXPLICITLY annotated: an implicit receiver legitimately
      // differs between base and override (`Self@A` vs `Self@B`) and would just be noise. Its real type is still kept
      // in [ParamColumn.matchType] so that an explicit annotation on the OTHER side is compared (see [isTypeMismatch]).
      val selfImplicit = parameter.isSelf && (parameter.parameter as? PyNamedParameter)?.annotation == null
      val typeName = if (argumentType == null || selfImplicit) "" else bareTypeName(argumentType, context)
      val prefix = PyMismatchTooltips.containerPrefix(parameter)
      val name = parameter.name

      val (namePart, typePart) = when {
        name == null -> "" to typeName
        typeName.isEmpty() -> prefix + name to ""
        else -> "$prefix$name: " to typeName
      }
      // A leading-double-underscore name is positional-only by convention, so it doesn't participate in
      // name matching either (mirrors PyCallableParameterMapping's categorization).
      val positionalOnly = parameter.protectionLevel == ProtectionLevel.PRIVATE
      realColumns.add(RealColumn(namePart, prefix, typePart, parameter.hasDefaultValue(), argumentType, name, positionalOnly,
                                 keywordOnly, prefix.isNotEmpty(), selfImplicit, mutableListOf()))
      // Parameters following a `*args` positional container are keyword-only too.
      if (parameter.isPositionalContainer) keywordOnly = true
    }

    val columns = realColumns.mapIndexed { i, column ->
      val isLast = i == realColumns.lastIndex
      val suffix = column.separatorsAfter.joinToString("") { ", $it" } + (if (isLast) "" else ", ")
      val default = if (column.hasDefault) " = ..." else ""
      ParamColumn(column.name, column.prefix, column.type, default, suffix, column.matchType, column.hasDefault,
                  column.rawName, column.positionalOnly, column.keywordOnly, column.container, column.selfImplicit)
    }
    val leading = leadingSeparators.joinToString("") { "$it, " }
    return Layout(leading, columns)
  }

  private fun separatorToken(parameter: PyCallableParameter): String? = when {
    parameter.isPositionOnlySeparator -> PyAstSlashParameter.TEXT
    parameter.isKeywordOnlySeparator -> PyAstSingleStarParameter.TEXT
    else -> null
  }
}
