// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.codeInsight.stdlib

import com.intellij.util.ThreeState
import com.jetbrains.python.PyTokenTypes
import com.jetbrains.python.psi.PyCallExpression
import com.jetbrains.python.psi.PyComprehensionForComponent
import com.jetbrains.python.psi.PyComprehensionIfComponent
import com.jetbrains.python.psi.PyExpression
import com.jetbrains.python.psi.PyGeneratorExpression
import com.jetbrains.python.psi.PyListCompExpression
import com.jetbrains.python.psi.PyPrefixExpression
import com.jetbrains.python.psi.PyReferenceExpression
import com.jetbrains.python.psi.PyTargetExpression
import com.jetbrains.python.psi.PyUtil
import com.jetbrains.python.psi.impl.PyBuiltinCache
import com.jetbrains.python.psi.impl.PyCallExpressionHelper
import com.jetbrains.python.psi.impl.PyPsiUtils
import com.jetbrains.python.psi.resolve.PyResolveContext
import com.jetbrains.python.psi.types.PyTupleType
import com.jetbrains.python.psi.types.PyType
import com.jetbrains.python.psi.types.PyTypeUtil
import com.jetbrains.python.psi.types.PyUnionType
import com.jetbrains.python.psi.types.TypeEvalContext
import org.jetbrains.annotations.ApiStatus

/**
 * The type of a call of the builtin `tuple` on a generator expression or a list comprehension that iterates over tuples of
 * fixed length, such as `tuple(v for v in (1, 2))`.
 */
@ApiStatus.Internal
object PyTupleFromComprehensionType {

  /** At most `2^6 = 64` tuples in the union of the result. */
  private const val MAX_UNKNOWN_DECISIONS = 6

  /** At most this many items in the product of several `for` clauses, or of a `for` clause with an `if` clause. */
  private const val MAX_PRODUCT_ITEMS = 256

  /**
   * Returns the type of [call], or `null` when the rule does not apply. [argument] is the only argument of [call].
   *
   * The rule applies when [argument] is a generator expression or a list comprehension whose `for` clauses have no
   * `async` and have distinct unqualified names as targets. The element must be one of these names. The iterable of each
   * `for` clause must have a tuple type of fixed length, and the callee must resolve to the builtin `tuple`, also through
   * assignments. The items of several `for` clauses are their product in the order of the loops. With several `for`
   * clauses or with an `if` clause, the product has at most [MAX_PRODUCT_ITEMS] items.
   *
   * An `if` clause runs once for each item of the `for` clauses before it, and it decides by the truthiness of its condition
   * type. A condition that is a target name bound before it, or `not` and such a name, takes the truthiness of the item
   * type of that `for` clause. Another condition has one type for all runs. An unknown truthiness gives one unknown
   * decision for each run. An item that depends on unknown decisions can be in the result or not, so the result is the
   * union of the tuples for each choice of the decisions. With more than [MAX_UNKNOWN_DECISIONS] decisions, the rule does
   * not apply.
   */
  @JvmStatic
  fun getCallType(call: PyCallExpression, argument: PyExpression, context: TypeEvalContext): PyType? {
    val comprehension = PyPsiUtils.flattenParens(argument)
    if (comprehension !is PyGeneratorExpression && comprehension !is PyListCompExpression) {
      return null
    }
    val forComponents = comprehension.forComponents
    if (forComponents.isEmpty() || forComponents.any { it.isAsync }) {
      return null
    }
    val targetNames = forComponents.map { component ->
      val target = component.getIteratorVariable<PyExpression>() as? PyTargetExpression ?: return null
      if (target.isQualified) {
        return null
      }
      target.name ?: return null
    }
    if (targetNames.toSet().size != targetNames.size) {
      return null
    }
    val elementLoop = targetNames.indexOfFirst { isReferenceTo(comprehension.resultExpression, it) }
    if (elementLoop < 0) {
      return null
    }
    if (!resolvesToBuiltinTuple(call, context)) {
      return null
    }

    val loopItemTypes = mutableListOf<List<PyType?>>()
    val conditions = mutableListOf<Condition>()
    for (component in comprehension.components) {
      when (component) {
        is PyComprehensionForComponent -> {
          val iterableType = context.getType(component.getIteratedList<PyExpression>() ?: return null)
          if (iterableType !is PyTupleType ||
              iterableType.isDefinition ||
              PyCallExpressionHelper.knownFixedTupleLength(iterableType) < 0) {
            return null
          }
          loopItemTypes.add(iterableType.elementTypes)
        }
        is PyComprehensionIfComponent -> {
          val test = PyPsiUtils.flattenParens(component.getTest<PyExpression>()) ?: return null
          conditions.add(getCondition(test, targetNames.subList(0, loopItemTypes.size), loopItemTypes, context))
        }
      }
    }
    val productSize = loopItemTypes.fold(1L) { product, items -> minOf(product * items.size, Int.MAX_VALUE.toLong()) }
    if ((loopItemTypes.size > 1 || conditions.isNotEmpty()) && productSize > MAX_PRODUCT_ITEMS) {
      return null
    }

    // Each kept item has the indices of the unknown decisions that keep it. A decision is an unknown condition in one run.
    val itemTypes = mutableListOf<PyType?>()
    val itemDecisions = mutableListOf<List<Int>>()
    val decisionIndices = HashMap<List<Int>, Int>()
    for (combination in combinations(loopItemTypes.map { it.size })) {
      val decisions = getUnknownDecisions(conditions, combination) ?: continue
      itemTypes.add(loopItemTypes[elementLoop][combination[elementLoop]])
      itemDecisions.add(decisions.map { decisionIndices.getOrPut(it) { decisionIndices.size } })
    }

    if (decisionIndices.size > MAX_UNKNOWN_DECISIONS) {
      return null
    }
    val tuples = (0 until (1 shl decisionIndices.size)).map { choice ->
      val kept = itemTypes.filterIndexed { index, _ -> itemDecisions[index].all { choice and (1 shl it) != 0 } }
      PyTupleType.create(call, kept) ?: return null
    }
    return PyUnionType.unionOrNever(tuples)
  }

  /**
   * Returns the unknown decisions that keep the item of [combination], or `null` when a condition drops it. A decision
   * is the index of a condition and the item indices of the `for` clauses before it, because the condition runs once for
   * each of them.
   */
  private fun getUnknownDecisions(conditions: List<Condition>, combination: IntArray): List<List<Int>>? {
    val decisions = mutableListOf<List<Int>>()
    for ((index, condition) in conditions.withIndex()) {
      when (condition.truthiness(combination)) {
        ThreeState.YES -> {}
        ThreeState.NO -> return null
        ThreeState.UNSURE -> decisions.add(listOf(index) + combination.take(condition.boundLoops))
      }
    }
    return decisions
  }

  /**
   * The truthiness of an `if` clause for each item.
   */
  private sealed interface Condition {
    /** The number of `for` clauses before the `if` clause. */
    val boundLoops: Int

    /** Returns the truthiness for the item of [combination], which holds the item index of each `for` clause. */
    fun truthiness(combination: IntArray): ThreeState

    class Fixed(override val boundLoops: Int, val state: ThreeState) : Condition {
      override fun truthiness(combination: IntArray): ThreeState = state
    }

    class PerItem(override val boundLoops: Int, val loop: Int, val states: List<ThreeState>) : Condition {
      override fun truthiness(combination: IntArray): ThreeState = states[combination[loop]]
    }
  }

  /**
   * Returns the condition of [test]. [boundNames] are the target names of the `for` clauses before [test].
   */
  private fun getCondition(
    test: PyExpression,
    boundNames: List<String>,
    loopItemTypes: List<List<PyType?>>,
    context: TypeEvalContext,
  ): Condition {
    val negated = test is PyPrefixExpression && test.operator == PyTokenTypes.NOT_KEYWORD
    val reference = if (negated) test.operand else test
    val loop = boundNames.indexOfFirst { isReferenceTo(reference, it) }
    if (loop >= 0) {
      return Condition.PerItem(boundNames.size, loop, loopItemTypes[loop].map { itemType ->
        val truthiness = PyTypeUtil.getTypeTruthiness(itemType, test, context)
        if (negated) not(truthiness) else truthiness
      })
    }
    // A target has the union of its item types here. A truthiness for the union holds for each item.
    return Condition.Fixed(boundNames.size, PyTypeUtil.getTypeTruthiness(context.getType(test), test, context))
  }

  /**
   * Returns the index combinations of loops with [sizes] items, in the order of nested loops.
   */
  private fun combinations(sizes: List<Int>): Sequence<IntArray> = sequence {
    if (sizes.any { it == 0 }) {
      return@sequence
    }
    val combination = IntArray(sizes.size)
    while (true) {
      yield(combination.copyOf())
      var loop = sizes.size - 1
      while (loop >= 0 && ++combination[loop] == sizes[loop]) {
        combination[loop] = 0
        loop--
      }
      if (loop < 0) {
        return@sequence
      }
    }
  }

  private fun isReferenceTo(expression: PyExpression?, name: String): Boolean {
    val reference = PyPsiUtils.flattenParens(expression) as? PyReferenceExpression ?: return false
    return !reference.isQualified && reference.referencedName == name
  }

  private fun not(state: ThreeState): ThreeState = when (state) {
    ThreeState.YES -> ThreeState.NO
    ThreeState.NO -> ThreeState.YES
    ThreeState.UNSURE -> ThreeState.UNSURE
  }

  /**
   * Returns `true` when the callee of [call] resolves to the builtin `tuple`, also through assignments. A subclass of
   * `tuple` without its own `__new__` calls the same function.
   */
  private fun resolvesToBuiltinTuple(call: PyCallExpression, context: TypeEvalContext): Boolean {
    val tupleClass = PyBuiltinCache.getInstance(call).getClass("tuple") ?: return false
    val callee = call.callee as? PyReferenceExpression ?: return false
    val resolved = PyUtil.filterTopPriorityResults(callee.multiFollowAssignmentsChain(PyResolveContext.defaultContext(context)))
    return resolved.isNotEmpty() && resolved.all { it.element == tupleClass }
  }
}
