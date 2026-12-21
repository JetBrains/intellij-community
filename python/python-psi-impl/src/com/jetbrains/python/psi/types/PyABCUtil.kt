// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.types

import com.jetbrains.python.PyNames
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyUtil
import com.jetbrains.python.psi.types.PyTypeUtil.toStream
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
object PyABCUtil {
  /**
   * The structural requirement of a `**` operand, as in `_typeshed.SupportsKeysAndGetItem`.
   * CPython calls only `keys()` and `__getitem__` of an operand that is not a `dict`.
   */
  const val SUPPORTS_KEYS_AND_GET_ITEM: String = "SupportsKeysAndGetItem"

  /** The modules that declare or re-export the standard protocols and ABCs that [isSubclass] knows by their short names. */
  private val STANDARD_PROTOCOL_MODULES: Set<String> = setOf(
    "typing", "typing_extensions", "collections.abc", "_collections_abc", "contextlib", "numbers", "_typeshed",
  )

  /**
   * Checks [subClass] against [superClass] by the methods that the standard protocol or ABC of that name requires.
   * A class of another module with the same short name, such as a user class `Sequence`, is not a standard protocol.
   */
  @JvmStatic
  fun isSubclass(subClass: PyClass, superClass: PyClass, context: TypeEvalContext?): Boolean {
    val superName = superClass.name ?: return false
    val superModule = superClass.qualifiedName?.substringBeforeLast('.', "") ?: return false
    return superModule in STANDARD_PROTOCOL_MODULES && isSubclass(subClass, superName, true, context)
  }

  @JvmStatic
  fun isSubclass(subClass: PyClass, superClassName: String, context: TypeEvalContext?): Boolean {
    return isSubclass(subClass, superClassName, true, context)
  }

  @JvmStatic
  fun isSubclass(
    subClass: PyClass,
    superClassName: String,
    inherited: Boolean,
    context: TypeEvalContext?,
  ): Boolean {
    if (PyNames.CALLABLE == superClassName) {
      return hasMethod(subClass, PyNames.CALL, inherited, context)
    }
    if (PyNames.HASHABLE == superClassName) {
      return hasMethod(subClass, PyNames.HASH, inherited, context)
    }
    val hasIter = hasMethod(subClass, PyNames.ITER, inherited, context)
    val hasGetItem = hasMethod(subClass, PyNames.GETITEM, inherited, context)
    if (PyNames.ITERABLE == superClassName) {
      return hasIter || hasGetItem
    }
    if (SUPPORTS_KEYS_AND_GET_ITEM == superClassName) {
      // CPython finds `__getitem__` on the type, but `keys` by a normal attribute lookup on the instance.
      return hasGetItem && (hasMethod(subClass, PyNames.KEYS, inherited, context) ||
                            subClass.findInstanceAttribute(PyNames.KEYS, inherited) != null ||
                            hasMethod(subClass, PyNames.GETATTR, inherited, context) ||
                            hasOwnGetAttribute(subClass, inherited, context))
    }
    if (PyNames.ITERATOR == superClassName) {
      return (hasIter && (hasMethod(subClass, PyNames.NEXT, inherited, context) || hasMethod(
        subClass,
        PyNames.DUNDER_NEXT, inherited, context
      ))) ||
             hasGetItem
    }
    val isSized = hasMethod(subClass, PyNames.LEN, inherited, context)
    if (PyNames.SIZED == superClassName) {
      return isSized
    }
    val isContainer = hasMethod(subClass, PyNames.CONTAINS, inherited, context)
    if (PyNames.CONTAINER == superClassName) {
      return isContainer
    }
    if (PyNames.SEQUENCE == superClassName) {
      return isSized && hasIter && isContainer && hasGetItem
    }
    if (PyNames.MAPPING == superClassName) {
      return isSized && hasIter && isContainer && hasGetItem && hasMethod(subClass, PyNames.KEYS, inherited, context)
    }
    if (PyNames.MUTABLE_MAPPING == superClassName) {
      val hasSetItem = hasMethod(subClass, PyNames.SETITEM, inherited, context)
      val hasUpdate = hasMethod(subClass, PyNames.UPDATE, inherited, context)
      return isSized && hasIter && isContainer && hasGetItem && hasSetItem && hasUpdate
    }
    if (PyNames.ABC_SET == superClassName) {
      return isSized && hasIter && isContainer
    }
    if (PyNames.ABC_MUTABLE_SET == superClassName) {
      return isSized && hasIter && isContainer &&
             hasMethod(subClass, "discard", inherited, context) &&
             hasMethod(subClass, "add", inherited, context)
    }
    if (PyNames.ABC_COMPLEX == superClassName) {
      return hasMethod(subClass, PyNames.COMPLEX, inherited, context)
    }
    if (PyNames.ABC_REAL == superClassName) {
      return hasMethod(subClass, PyNames.FLOAT, inherited, context)
    }
    if (PyNames.ABC_INTEGRAL == superClassName) {
      return hasMethod(subClass, PyNames.INT, inherited, context)
    }
    if (PyNames.ABC_NUMBER == superClassName && "Decimal" == subClass.name) {
      return true
    }
    if (PyNames.ASYNC_ITERABLE == superClassName) {
      return hasMethod(subClass, PyNames.AITER, inherited, context)
    }
    if (PyNames.AWAITABLE == superClassName) {
      return hasMethod(subClass, PyNames.DUNDER_AWAIT, inherited, context)
    }
    if (PyNames.ABSTRACT_CONTEXT_MANAGER == superClassName) {
      return hasMethod(subClass, PyNames.ENTER, inherited, context) && hasMethod(subClass, PyNames.EXIT, inherited, context)
    }
    if (PyNames.ABSTRACT_ASYNC_CONTEXT_MANAGER == superClassName) {
      return hasMethod(subClass, PyNames.AENTER, inherited, context) && hasMethod(subClass, PyNames.AEXIT, inherited, context)
    }
    return false
  }

  @JvmStatic
  fun isSubtype(type: PyType, superClassName: String, context: TypeEvalContext): Boolean {
    if (type is PyStructuralType) {
      // TODO: Convert abc types to structural types and check them properly
      return true
    }
    if (type is PyClassType) {
      val pyClass = type.pyClass
      if (type.isDefinition) {
        val metaClassType = type.getMetaClassType(context, true)
        if (metaClassType is PyClassType) {
          return isSubclass(metaClassType.pyClass, superClassName, true, context)
        }
      }
      else {
        return isSubclass(pyClass, superClassName, true, context)
      }
    }
    return when (type) {
      is PyUnionType -> {
        if (!PyUnionType.isStrictSemanticsEnabled()) {
          type.toStream().filter { !it.isAnyOrUnknown }.anyMatch { isSubtype(it!!, superClassName, context) }
        }
        else type.toStream().filter { !it.isAnyOrUnknown }.allMatch { isSubtype(it!!, superClassName, context) }
      }
      is PyUnsafeUnionType -> type.toStream().filter { !it.isAnyOrUnknown }.anyMatch { isSubtype(it!!, superClassName, context) }
      is PyIntersectionType -> type.toStream().filter { !it.isAnyOrUnknown }.anyMatch { isSubtype(it!!, superClassName, context) }
      else -> false
    }
  }

  /** True when [cls] or an ancestor other than `object` defines `__getattribute__`, which can give any attribute. */
  private fun hasOwnGetAttribute(cls: PyClass, inherited: Boolean, context: TypeEvalContext?): Boolean {
    val owner = cls.findMethodByName(PyNames.GETATTRIBUTE, inherited, context)?.containingClass ?: return false
    return !PyUtil.isObjectClass(owner)
  }

  /** The question that [hasMethod] answers for a class, and the key of its answer. */
  internal val HAS_METHOD_CACHE_KEY = TaintTrackingCache.CacheKey.scoped<Boolean>("hasMethod", TaintTrackingCache.ElementRetention.STRONG)

  private data class MethodQuestion(
    override val anchor: PyClass,
    val name: String,
    val inherited: Boolean,
  ) : TaintTrackingCache.Anchored

  private fun hasMethod(cls: PyClass, name: String, inherited: Boolean, context: TypeEvalContext?): Boolean {
    if (context == null) {
      return computeHasMethod(cls, name, inherited, null)
    }
    return context.cacheReturn(HAS_METHOD_CACHE_KEY, MethodQuestion(cls, name, inherited), false) {
      computeHasMethod(cls, name, inherited, context)
    }
  }

  private fun computeHasMethod(cls: PyClass, name: String, inherited: Boolean, context: TypeEvalContext?): Boolean {
    return cls.findMethodByName(name, inherited, context) != null || cls.findClassAttribute(name, inherited, context) != null
  }
}
