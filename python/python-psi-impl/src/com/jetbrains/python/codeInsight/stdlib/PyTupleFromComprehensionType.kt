// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.codeInsight.stdlib

import com.intellij.util.ThreeState
import com.jetbrains.python.PyTokenTypes
import com.jetbrains.python.psi.PyCallExpression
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
 * The type of a call of the builtin `tuple` on a generator expression or a list comprehension that iterates over a tuple of
 * fixed length, such as `tuple(v for v in (1, 2))`.
 */
@ApiStatus.Internal
object PyTupleFromComprehensionType {

  /** At most `2^6 = 64` tuples in the union of the result. */
  private const val MAX_UNKNOWN_ITEMS = 6

  /**
   * Returns the type of [call], or `null` when the rule does not apply. [argument] is the only argument of [call].
   *
   * The rule applies when [argument] is a generator expression or a list comprehension with one `for` clause, without
   * `async`, whose target is an unqualified name and whose element is that name. The iterable must have a tuple type of fixed length,
   * and the callee must resolve to the builtin `tuple`, also through assignments.
   *
   * Each `if` clause decides for each item if the result keeps it, by the truthiness of its condition type. A condition
   * that is the target name, or `not` and the target name, takes the truthiness of the item type. Another condition has
   * one type for all items. An item with an unknown condition can be in the result or not, so the result is the union of
   * the tuples that keep the order of the items. With more than [MAX_UNKNOWN_ITEMS] such items, the rule does not apply.
   */
  @JvmStatic
  fun getCallType(call: PyCallExpression, argument: PyExpression, context: TypeEvalContext): PyType? {
    val comprehension = PyPsiUtils.flattenParens(argument)
    if (comprehension !is PyGeneratorExpression && comprehension !is PyListCompExpression) {
      return null
    }
    val forComponent = comprehension.forComponents.singleOrNull() ?: return null
    if (forComponent.isAsync) {
      return null
    }
    val target = forComponent.getIteratorVariable<PyExpression>() as? PyTargetExpression ?: return null
    if (target.isQualified) {
      return null
    }
    val targetName = target.name ?: return null
    if (!isReferenceTo(comprehension.resultExpression, targetName)) {
      return null
    }
    if (!resolvesToBuiltinTuple(call, context)) {
      return null
    }
    val iterableType = context.getType(forComponent.getIteratedList<PyExpression>() ?: return null)
    if (iterableType !is PyTupleType || iterableType.isDefinition || PyCallExpressionHelper.knownFixedTupleLength(iterableType) < 0) {
      return null
    }
    val itemTypes = iterableType.elementTypes

    val keeps = itemTypes.map { ThreeState.YES }.toMutableList()
    for (ifComponent in comprehension.ifComponents) {
      val test = PyPsiUtils.flattenParens(ifComponent.getTest<PyExpression>()) ?: return null
      val truthiness = conditionTruthiness(test, targetName, itemTypes, context)
      for (index in keeps.indices) {
        keeps[index] = and(keeps[index], truthiness[index])
      }
    }

    val unknownCount = keeps.count { it == ThreeState.UNSURE }
    if (unknownCount > MAX_UNKNOWN_ITEMS) {
      return null
    }
    val tuples = (0 until (1 shl unknownCount)).map { choice ->
      var unknownIndex = 0
      val kept = itemTypes.filterIndexed { index, _ ->
        when (keeps[index]) {
          ThreeState.YES -> true
          ThreeState.NO -> false
          ThreeState.UNSURE -> choice and (1 shl unknownIndex++) != 0
        }
      }
      PyTupleType.create(call, kept) ?: return null
    }
    return PyUnionType.unionOrNever(tuples)
  }

  /**
   * Returns the truthiness of [test] for each item of [itemTypes].
   */
  private fun conditionTruthiness(test: PyExpression, targetName: String, itemTypes: List<PyType?>, context: TypeEvalContext): List<ThreeState> {
    if (isReferenceTo(test, targetName)) {
      return itemTypes.map { PyTypeUtil.getTypeTruthiness(it, test, context) }
    }
    if (test is PyPrefixExpression && test.operator == PyTokenTypes.NOT_KEYWORD && isReferenceTo(test.operand, targetName)) {
      return itemTypes.map { not(PyTypeUtil.getTypeTruthiness(it, test, context)) }
    }
    // The target has the union of the item types here. A truthiness for the union holds for each item.
    val truthiness = PyTypeUtil.getTypeTruthiness(context.getType(test), test, context)
    return itemTypes.map { truthiness }
  }

  private fun isReferenceTo(expression: PyExpression?, name: String): Boolean {
    val reference = PyPsiUtils.flattenParens(expression) as? PyReferenceExpression ?: return false
    return !reference.isQualified && reference.referencedName == name
  }

  private fun and(left: ThreeState, right: ThreeState): ThreeState = when (left) {
    ThreeState.YES -> right
    ThreeState.NO -> ThreeState.NO
    ThreeState.UNSURE -> if (right == ThreeState.NO) ThreeState.NO else ThreeState.UNSURE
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
