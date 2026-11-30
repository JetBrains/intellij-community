// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.types

import com.intellij.openapi.util.RecursionManager
import com.intellij.psi.util.QualifiedName
import com.jetbrains.python.PyNames
import com.jetbrains.python.codeInsight.typing.PyTypingTypeProvider
import com.jetbrains.python.psi.PyCallExpression
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyTargetExpression
import com.jetbrains.python.psi.PyUtil
import org.jetbrains.annotations.ApiStatus

/**
 * Represents a sentinel object type.
 * A sentinel of [PEP 661](https://peps.python.org/pep-0661/), as in `MISSING = sentinel("MISSING")`, is an instance of
 * its sentinel class. A sentinel that `object()` creates, as in `SENTINEL = object()`, is an instance of `object`.
 * Each sentinel type has the sentinel object as its only member.
 */
@ApiStatus.Internal
class PySentinelType(
  val sentinelName: String,
  val qName: String,
  objectClass: PyClass,
) : PyClassTypeImpl(objectClass, false) {

  override val name: String = sentinelName

  val origin: Origin get() = if (PyUtil.isObjectClass(pyClass)) Origin.OBJECT_CALL else Origin.SENTINEL_CALL

  override fun toString(): String = "PySentinelType: $sentinelName"

  override fun equals(other: Any?): Boolean {
    if (!super.equals(other)) return false
    other as PySentinelType
    return qName == other.qName
  }

  override fun hashCode(): Int = 31 * pyClass.hashCode() + qName.hashCode()

  /** The kind of value that makes a target a sentinel. */
  enum class Origin {
    /**
     * An upper-case target with a value of the type `object`, as in `SENTINEL = object()`.
     * A parameter with this sentinel as its default value also accepts it.
     */
    OBJECT_CALL,

    /** `MISSING = sentinel("MISSING")` of PEP 661. Such a sentinel is only a value of a type that names it. */
    SENTINEL_CALL,
  }

  companion object {
    private val SENTINEL_FACTORY_NAMES = setOf("sentinel", "Sentinel")
    private val SENTINEL_CLASS_NAMES = setOf("sentinel", "typing_extensions.sentinel")

    /**
     * Returns the type of the PEP 661 sentinel that [target] holds, as in `MISSING = sentinel("MISSING")`.
     * The callee is `builtins.sentinel`, `typing_extensions.sentinel` or `typing_extensions.Sentinel`.
     * An annotated target, as in `MISSING: Final = sentinel("MISSING")`, holds no sentinel type.
     * The function does not need the AST of [target].
     */
    @JvmStatic
    fun fromSentinelCall(target: PyTargetExpression, context: TypeEvalContext): PySentinelType? {
      val calleeName = target.calleeName ?: return null
      if (calleeName.lastComponent !in SENTINEL_FACTORY_NAMES) return null
      if (target.annotationValue != null || target.typeCommentAnnotation != null) return null
      return PyUtil.getNullableParameterizedCachedValue(target, context) {
        RecursionManager.doPreventingRecursion(target, false) { computeSentinelType(target, calleeName, context) }
      }
    }

    private fun computeSentinelType(target: PyTargetExpression, calleeName: QualifiedName, context: TypeEvalContext): PySentinelType? {
      val name = target.name ?: return null
      // A sentinel in a function has no qualified name. Its offset in the file identifies it.
      val qName = target.qualifiedName ?: if (target.stub == null) "$name@${target.textOffset}" else return null
      val callee = if (context.maySwitchToAST(target)) {
        (target.findAssignedValue() as? PyCallExpression)?.callee
      }
      else {
        PyUtil.createExpressionFromFragment(calleeName.toString(), target)
      }
      // The type of the callee as a type hint is the instance of its class, also without the AST of the class
      val sentinelClass = (callee?.let { PyTypingTypeProvider.getType(it, context)?.get() } as? PyClassType)?.pyClass ?: return null
      if (!isSentinelClass(sentinelClass)) return null
      return PySentinelType(name, qName, sentinelClass)
    }

    private fun isSentinelClass(cls: PyClass): Boolean = PyNames.FQN.unqualifyBuiltinName(cls.qualifiedName) in SENTINEL_CLASS_NAMES
  }
}
