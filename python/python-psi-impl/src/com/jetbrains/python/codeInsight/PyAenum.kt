// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.codeInsight

import com.intellij.openapi.util.Ref
import com.jetbrains.python.codeInsight.stdlib.PyStdlibTypeProvider
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyExpression
import com.jetbrains.python.psi.PyStringLiteralUtil
import com.jetbrains.python.psi.PyTargetExpression
import com.jetbrains.python.psi.PyTupleExpression
import com.jetbrains.python.psi.impl.PyPsiUtils
import com.jetbrains.python.psi.stubs.PyLiteralKind
import com.jetbrains.python.psi.types.PyClassType
import com.jetbrains.python.psi.types.PyEnumMemberDeclarationProvider
import com.jetbrains.python.psi.types.PyType
import com.jetbrains.python.psi.types.TypeEvalContext
import org.jetbrains.annotations.ApiStatus

/**
 * The enums of the [aenum](https://pypi.org/project/aenum/) package. The bundled `aenum` stubs make each of them an enum
 * whose metaclass is a subclass of `aenum.EnumType`.
 */
@ApiStatus.Internal
object PyAenum {
  private const val ENUM_TYPE = "aenum.EnumType"
  private const val MULTI_VALUE_ENUM = "aenum.MultiValueEnum"
  private const val MULTI_VALUE = "MultiValue"

  /** Returns true if the metaclass of [enumClass] is `aenum.EnumType` or a subclass of it. */
  fun isAenumEnum(enumClass: PyClass, context: TypeEvalContext): Boolean =
    (enumClass.getMetaClassType(true, context) as? PyClassType)?.pyClass?.isSubclass(ENUM_TYPE, context) == true

  /**
   * The names that the `init` setting of the aenum enum [enumClass] lists. The metaclass gives each member an attribute
   * of each name, from the items of the value of the member. The `init` class keyword or the `_init_` attribute gives the
   * setting. The nearest class in the MRO that gives it wins.
   */
  fun getInitNames(enumClass: PyClass, context: TypeEvalContext): Set<String> {
    for (cls in sequenceOf(enumClass) + enumClass.getAncestorClasses(context)) {
      getClassKeywordArgumentText(cls, "init")?.let { return PyStdlibTypeProvider.splitNames(PyStringLiteralUtil.getStringValue(it)) }
      cls.findClassAttribute("_init_", false, context)?.let { return getListedNames(it, context) }
    }
    return emptySet()
  }

  /**
   * Returns true if only the first item of a tuple that a member of the aenum enum [enumClass] is assigned is the value of
   * the member. It is so when the `init` setting lists `value`, or when the settings hold `MultiValue`.
   */
  fun isValueFirstItem(enumClass: PyClass, context: TypeEvalContext): Boolean =
    "value" in getInitNames(enumClass, context) || hasMultiValue(enumClass, context)

  private fun hasMultiValue(enumClass: PyClass, context: TypeEvalContext): Boolean {
    if (enumClass.isSubclass(MULTI_VALUE_ENUM, context)) return true
    for (cls in sequenceOf(enumClass) + enumClass.getAncestorClasses(context)) {
      getClassKeywordArgumentText(cls, "settings")?.let { return MULTI_VALUE_WORD.containsMatchIn(it) }
      val settings = cls.findClassAttribute("_settings_", false, context) ?: continue
      val text = if (context.maySwitchToAST(settings)) settings.findAssignedValue()?.text else settings.assignedQName?.toString()
      return text != null && MULTI_VALUE_WORD.containsMatchIn(text)
    }
    return false
  }

  private val MULTI_VALUE_WORD = Regex("\\b$MULTI_VALUE\\b")

  private fun getListedNames(attribute: PyTargetExpression, context: TypeEvalContext): Set<String> {
    if (context.maySwitchToAST(attribute)) return PyStdlibTypeProvider.getListedNames(attribute, context)
    val stub = attribute.stub ?: return emptySet()
    if (stub.assignedLiteralKind != PyLiteralKind.STRING) return emptySet()
    return stub.assignedLiteralValue?.let { PyStdlibTypeProvider.splitNames(it) } ?: emptySet()
  }

  private fun getClassKeywordArgumentText(cls: PyClass, name: String): String? {
    val stub = cls.stub
    if (stub != null) {
      return stub.superClassesText.firstNotNullOfOrNull { entry ->
        val eqIndex = entry.indexOf('=')
        if (eqIndex >= 0 && entry.substring(0, eqIndex).trim() == name) entry.substring(eqIndex + 1).trim() else null
      }
    }
    return cls.superClassExpressionList?.getKeywordArgument(name)?.valueExpression?.text
  }
}

/**
 * Gives the value of a member of an aenum enum that is assigned a tuple, see [PyAenum.isValueFirstItem].
 */
@ApiStatus.Internal
class PyAenumMemberDeclarationProvider : PyEnumMemberDeclarationProvider {
  override fun getMemberValueType(enumClass: PyClass, valueExpression: PyExpression, context: TypeEvalContext): Ref<PyType>? {
    val tuple = PyPsiUtils.flattenParens(valueExpression) as? PyTupleExpression ?: return null
    val first = tuple.elements.firstOrNull() ?: return null
    if (!PyAenum.isAenumEnum(enumClass, context) || !PyAenum.isValueFirstItem(enumClass, context)) return null
    return Ref.create(context.getType(first))
  }
}
