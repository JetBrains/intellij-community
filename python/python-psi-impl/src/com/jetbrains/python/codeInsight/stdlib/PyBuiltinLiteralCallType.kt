// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.codeInsight.stdlib

import com.intellij.util.ThreeState
import com.jetbrains.python.PyNames
import com.jetbrains.python.psi.PyCallExpression
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyKeywordArgument
import com.jetbrains.python.psi.PyReferenceExpression
import com.jetbrains.python.psi.PyStarArgument
import com.jetbrains.python.psi.PyUtil
import com.jetbrains.python.psi.impl.PyBuiltinCache
import com.jetbrains.python.psi.impl.PyCallExpressionHelper
import com.jetbrains.python.psi.impl.PyConstantFolder
import com.jetbrains.python.psi.impl.PyConstantValue
import com.jetbrains.python.psi.resolve.PyResolveContext
import com.jetbrains.python.psi.types.PyClassType
import com.jetbrains.python.psi.types.PyLiteralType
import com.jetbrains.python.psi.types.PyTupleType
import com.jetbrains.python.psi.types.PyType
import com.jetbrains.python.psi.types.PyTypeUtil
import com.jetbrains.python.psi.types.PyUnionType
import com.jetbrains.python.psi.types.TypeEvalContext
import org.jetbrains.annotations.ApiStatus
import java.math.BigInteger

/**
 * The literal types of calls of the builtins `len`, `ord`, `chr`, `str`, `int` and `bool`.
 * [PyConstantFolder.callBuiltin] computes the value of a call.
 */
@ApiStatus.Internal
object PyBuiltinLiteralCallType {

  private const val MAX_RESULTS = 64

  private val FUNCTIONS = setOf("len", "ord", "chr")

  private val CLASSES = setOf(PyNames.TYPE_STR, PyNames.TYPE_INT, "bool")

  /**
   * Returns the literal type of [call], or `null` when the call does not fold. [function] is the function that the call
   * invokes: the builtin `len`, `ord` or `chr`, or the `__new__` of the builtin `str`, `int` or `bool`. The callee of a
   * `__new__` call must be a reference that resolves to that builtin class, also through assignments. A subclass, a value
   * of type `type[str]` and a call such as `type(x)` do not fold. The call folds only when
   * [PyLiteralType.inferLiteralTypeForLiteralExpressions] is on.
   *
   * The call folds only with positional arguments, and only when the type of each argument is a literal type. A union
   * argument folds member by member, and the result is the union of at most [MAX_RESULTS] results. The call does not fold
   * when a member does not fold, or when Python raises an error.
   *
   * `len` of a tuple instance of fixed length gives its length, also when the items are not literals. A tuple class that
   * defines its own `__len__` does not fold. `bool` gives the truthiness that [PyTypeUtil.getTypeTruthiness] decides.
   */
  @JvmStatic
  fun getCallType(function: PyFunction, call: PyCallExpression, context: TypeEvalContext): PyType? {
    val name = getBuiltinName(function, call, context) ?: return null
    val arguments = call.arguments
    if (arguments.isEmpty() || arguments.any { it is PyKeywordArgument || it is PyStarArgument }) {
      return null
    }
    if (name == "bool") {
      val argument = arguments.singleOrNull() ?: return null
      val type = context.getType(argument)
      if (type is PyLiteralType && type.isDefinition) {
        return null
      }
      val truthiness = PyTypeUtil.getTypeTruthiness(type, argument, context)
      if (truthiness == ThreeState.UNSURE || !resolvesToCalledClass(function, call, context)) {
        return null
      }
      return PyLiteralType.boolLiteral(call, truthiness.toBoolean())
    }
    val combinations = arguments.fold(sequenceOf(emptyList<PyType?>())) { prefixes, argument ->
      val type = context.getType(argument)
      val members = if (type is PyUnionType) type.members else listOf(type)
      prefixes.flatMap { prefix -> members.asSequence().map { prefix + it } }
    }
    val results = LinkedHashSet<PyConstantValue>()
    for (combination in combinations) {
      results.add(fold(name, combination, call, context) ?: return null)
      if (results.size > MAX_RESULTS) {
        return null
      }
    }
    val types = results.map { PyLiteralType.fromConstantValue(call, it) ?: return null }
    return if (resolvesToCalledClass(function, call, context)) PyUnionType.union(types) else null
  }

  private fun getBuiltinName(function: PyFunction, call: PyCallExpression, context: TypeEvalContext): String? {
    val functionName = function.name
    val cls = function.containingClass
    val name = when {
      cls == null -> functionName?.takeIf { it in FUNCTIONS }
      functionName == PyNames.NEW -> cls.name?.takeIf { it in CLASSES }
      else -> null
    }
    if (name == null || !PyLiteralType.inferLiteralTypeForLiteralExpressions()) {
      return null
    }
    if (!PyBuiltinCache.getInstance(function).isBuiltin(function)) {
      return null
    }
    if (cls != null) {
      val callee = call.callee as? PyReferenceExpression ?: return null
      val calleeType = context.getType(callee)
      if (calleeType !is PyClassType || !calleeType.isDefinition || calleeType.pyClass != cls) {
        return null
      }
    }
    return name
  }

  /**
   * Returns `true` when [function] is not a method, or when the callee of [call] resolves to the class of [function], also
   * through assignments. A value of type `type[str]` has the type of the class `str`, but at runtime it can be a subclass.
   */
  private fun resolvesToCalledClass(function: PyFunction, call: PyCallExpression, context: TypeEvalContext): Boolean {
    val cls = function.containingClass ?: return true
    val callee = call.callee as? PyReferenceExpression ?: return false
    val resolved = PyUtil.filterTopPriorityResults(callee.multiFollowAssignmentsChain(PyResolveContext.defaultContext(context)))
    return resolved.isNotEmpty() && resolved.all { it.element == cls }
  }

  private fun fold(name: String, argumentTypes: List<PyType?>, call: PyCallExpression, context: TypeEvalContext): PyConstantValue? {
    if (name == "len") {
      val tupleType = argumentTypes.singleOrNull() as? PyTupleType
      val isTupleInstance = tupleType != null && !tupleType.isDefinition && hasBuiltinLength(tupleType, call, context)
      val length = if (isTupleInstance) PyCallExpressionHelper.knownFixedTupleLength(tupleType) else -1
      if (length >= 0) {
        return PyConstantValue.Int(BigInteger.valueOf(length.toLong()))
      }
    }
    val values = argumentTypes.map { type ->
      (type as? PyLiteralType)?.takeIf { !it.isDefinition }?.constantValue ?: return null
    }
    return PyConstantFolder.callBuiltin(name, values)
  }

  /**
   * Returns `true` when the `__len__` of [tupleType] is the one of the builtin `tuple`, not one of a subclass.
   */
  private fun hasBuiltinLength(tupleType: PyTupleType, anchor: PyCallExpression, context: TypeEvalContext): Boolean {
    val length = tupleType.pyClass.findMethodByName(PyNames.LEN, true, context) ?: return true
    return PyBuiltinCache.getInstance(anchor).isBuiltin(length)
  }
}
