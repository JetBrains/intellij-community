// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.types

import com.intellij.openapi.util.Ref
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.PsiElement
import com.jetbrains.python.PyNames
import com.jetbrains.python.PyTokenTypes
import com.jetbrains.python.codeInsight.dataflow.scope.ScopeUtil
import com.jetbrains.python.codeInsight.stdlib.PyStdlibTypeProvider
import com.jetbrains.python.codeInsight.typing.PyTypingTypeProvider
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyConditionalExpression
import com.jetbrains.python.psi.PyDictCompExpression
import com.jetbrains.python.psi.PyDictLiteralExpression
import com.jetbrains.python.psi.PyElement
import com.jetbrains.python.psi.PyEllipsisLiteralExpression
import com.jetbrains.python.psi.PyExpression
import com.jetbrains.python.psi.PyFormattedStringElement
import com.jetbrains.python.psi.PyKeyValueExpression
import com.jetbrains.python.psi.PyListCompExpression
import com.jetbrains.python.psi.PyListLiteralExpression
import com.jetbrains.python.psi.PyLiteralExpression
import com.jetbrains.python.psi.PyNoneLiteralExpression
import com.jetbrains.python.psi.PyNumericLiteralExpression
import com.jetbrains.python.psi.PyPlainStringElement
import com.jetbrains.python.psi.PyPrefixExpression
import com.jetbrains.python.psi.PyReferenceExpression
import com.jetbrains.python.psi.PySetCompExpression
import com.jetbrains.python.psi.PySetLiteralExpression
import com.jetbrains.python.psi.PyDoubleStarExpression
import com.jetbrains.python.psi.PyStarExpression
import com.jetbrains.python.psi.PyStringLiteralExpression
import com.jetbrains.python.psi.PySubscriptionExpression
import com.jetbrains.python.psi.PyTupleExpression
import com.jetbrains.python.psi.PyUtil
import com.jetbrains.python.psi.impl.PyBuiltinCache
import com.jetbrains.python.psi.impl.PyConstantFolder
import com.jetbrains.python.psi.impl.PyConstantValue
import com.jetbrains.python.psi.impl.PyEvaluator
import com.jetbrains.python.psi.resolve.PyResolveContext
import com.jetbrains.python.psi.resolve.PyResolveUtil
import com.jetbrains.python.psi.stubs.PyLiteralKind
import com.jetbrains.python.psi.types.PyTypeUtil.asUnionSequence
import com.jetbrains.python.psi.types.PyTypeUtil.toStream
import org.jetbrains.annotations.ApiStatus
import java.math.BigInteger


private sealed interface PyLiteralValue {
  val text: String

  /**
   * The value of a builtin `str`, `int` or `bool` literal. A `str` literal keeps its [sourceText], if it has one.
   */
  class Constant(val value: PyConstantValue, private val sourceText: String? = null) : PyLiteralValue {
    override val text: String
      get() = sourceText ?: when (value) {
        is PyConstantValue.Str -> "\"${value.value}\""
        is PyConstantValue.Int -> value.value.toString()
        is PyConstantValue.Bool -> if (value.value) PyNames.TRUE else PyNames.FALSE
        is PyConstantValue.Sequence -> throw IllegalStateException("A literal type has no sequence value")
      }

    // Different string literals may have the same value: 'str' vs "str"
    override fun equals(other: Any?): Boolean = this === other || other is Constant && value == other.value
    override fun hashCode(): Int = value.hashCode()
  }

  /**
   * The decoded value of a string literal of a class other than `str`, such as `bytes`.
   */
  class StringValue(val stringValue: String, override val text: String) : PyLiteralValue {
    override fun equals(other: Any?): Boolean = this === other || other is StringValue && stringValue == other.stringValue
    override fun hashCode(): Int = stringValue.hashCode()
  }

  data class EnumMemberValue(private val enumClass: PyClass, val memberName: String) : PyLiteralValue {
    override val text: String get() = "${enumClass.name}.${memberName}"
  }
}


/**
 * Represents literal type introduced in PEP 586.
 */
class PyLiteralType private constructor(
  cls: PyClass,
  private val value: PyLiteralValue,
  isDefinition: Boolean = false,
) : PyClassTypeImpl(cls, isDefinition) {

  override val name: String = "Literal[${expressionText}]"

  @get:ApiStatus.Internal
  val expressionText: String get() = value.text

  /**
   * Returns the decoded string value if this literal type represents a string, `null` otherwise.
   */
  val stringValue: String?
    get() = when (value) {
      is PyLiteralValue.Constant -> (value.value as? PyConstantValue.Str)?.value
      is PyLiteralValue.StringValue -> value.stringValue
      is PyLiteralValue.EnumMemberValue -> null
    }

  /**
   * Returns the integer value if this literal type represents an integer, `null` otherwise.
   */
  val intValue: BigInteger?
    get() = (constantValue as? PyConstantValue.Int)?.value

  /**
   * Returns the boolean value if this literal type represents a boolean, `null` otherwise.
   */
  val boolValue: Boolean?
    get() = (constantValue as? PyConstantValue.Bool)?.value

  /**
   * Returns the enum member name if this literal type represents an enum member, `null` otherwise.
   * The enum class itself is available via [pyClass].
   */
  val enumMemberName: String?
    get() = (value as? PyLiteralValue.EnumMemberValue)?.memberName

  /**
   * Returns the value of a builtin `str`, `int` or `bool` literal type, or `null` for another literal type, such as a `bytes`
   * literal or an enum member. A `bool` literal gives a [PyConstantValue.Bool]. Like [intValue], it does not check [isDefinition].
   * [fromConstantValue] is the reverse conversion.
   */
  @get:ApiStatus.Internal
  val constantValue: PyConstantValue?
    get() = when (value) {
      is PyLiteralValue.Constant -> value.value
      is PyLiteralValue.StringValue, is PyLiteralValue.EnumMemberValue -> null
    }

  override fun toString(): String = "PyLiteralType: $expressionText"

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (javaClass != other?.javaClass) return false
    other as PyLiteralType
    return myIsDefinition == other.myIsDefinition && pyClass == other.pyClass && value == other.value
  }

  override fun hashCode(): Int = 31 * (31 * pyClass.hashCode() + value.hashCode()) + if (myIsDefinition) 1 else 0

  override fun <T> acceptTypeVisitor(visitor: PyTypeVisitor<T>): T? {
    if (visitor is PyTypeVisitorExt) {
      return visitor.visitPyLiteralType(this)
    }
    return visitor.visitPyClassType(this)
  }

  override fun toClass(): PyClassType {
    return if (myIsDefinition) this else PyLiteralType(pyClass, value, true)
  }

  override fun toInstance(): PyClassType {
    return if (!myIsDefinition) this else PyLiteralType(pyClass, value, false)
  }

  companion object {
    /**
     * Whether literal expressions (integer, boolean and string literals) infer their own literal type
     * (e.g. `Literal[42]` for `42`) instead of the corresponding wide type (`int`).
     *
     * Controlled by the `python.typing.literal.types.for.literals` registry flag, enabled by default.
     */
    @JvmStatic
    fun inferLiteralTypeForLiteralExpressions(): Boolean = Registry.`is`("python.typing.literal.types.for.literals", true)

    /**
     * Tries to construct literal type for index passed to `typing.Literal[...]`
     */
    fun fromLiteralParameter(expression: PyExpression, context: TypeEvalContext): PyType? =
      when (expression) {
        is PyTupleExpression -> {
          val elements = expression.elements
          val classes = elements.mapNotNull { createFromLiteralParameter(it, context) }
          if (elements.size == classes.size) PyUnionType.unionOrUnknown(classes) else null
        }
        else -> createFromLiteralParameter(expression, context)
      }

    @JvmStatic
    fun enumMember(enumClass: PyClass, memberName: String): PyLiteralType {
      return PyLiteralType(enumClass, PyLiteralValue.EnumMemberValue(enumClass, memberName))
    }

    @JvmStatic
    fun stringLiteral(anchor: PsiElement, value: String): PyLiteralType? = fromConstantValue(anchor, PyConstantValue.Str(value))

    /**
     * Build a `Literal[<integer>]` type from a raw [BigInteger] value, anchored at [anchor]
     * so the `int` class is resolved through that element's builtin cache. Returns `null`
     * when `int` cannot be resolved (e.g. broken interpreter).
     */
    @JvmStatic
    fun intLiteral(anchor: PsiElement, value: BigInteger): PyLiteralType? = fromConstantValue(anchor, PyConstantValue.Int(value))

    /**
     * Build a `Literal[True]` or `Literal[False]` type from a raw [Boolean] value, anchored
     * at [anchor] so the `bool` class is resolved through that element's builtin cache.
     * Returns `null` when `bool` cannot be resolved.
     */
    @JvmStatic
    fun boolLiteral(anchor: PsiElement, value: Boolean): PyLiteralType? = fromConstantValue(anchor, PyConstantValue.Bool(value))

    /**
     * Returns the literal type of a `str`, an `int` or a `bool` [value]. The builtin cache of [anchor] gives the class.
     * Returns `null` for a sequence, or when the class does not resolve. [constantValue] is the reverse conversion.
     */
    @ApiStatus.Internal
    @JvmStatic
    fun fromConstantValue(anchor: PsiElement, value: PyConstantValue): PyLiteralType? {
      val builtinCache = PyBuiltinCache.getInstance(anchor)
      val classType = when (value) {
        is PyConstantValue.Str -> builtinCache.strType
        is PyConstantValue.Int -> builtinCache.intType
        is PyConstantValue.Bool -> builtinCache.boolType
        is PyConstantValue.Sequence -> return null
      }
      return classType?.let { PyLiteralType(it.pyClass, PyLiteralValue.Constant(value)) }
    }

    /**
     * Build a [PyLiteralType] from a [PyLiteralKind] and the literal's textual value, as stored in the target
     * expression stub or produced by `PyTargetExpressionImpl.getAssignedLiteralValueText`. Returns `null` for kinds
     * that don't carry a literal type (`FLOAT`/`NONE`) or when the backing class cannot be resolved. Keeps stub-based
     * and AST-based literal inference in sync.
     */
    @ApiStatus.Internal
    @JvmStatic
    fun fromLiteralKind(anchor: PsiElement, kind: PyLiteralKind, valueText: String): PyLiteralType? = when (kind) {
      PyLiteralKind.INT -> intLiteral(anchor, BigInteger(valueText))
      PyLiteralKind.STRING -> stringLiteral(anchor, valueText)
      PyLiteralKind.BOOL -> boolLiteral(anchor, valueText.toBoolean())
      PyLiteralKind.FLOAT, PyLiteralKind.NONE -> null
    }

    /**
     * Builds a `Literal[b"..."]` type from the decoded [value]. The builtin cache of [anchor] gives the `bytes` class.
     * Returns `null` when `bytes` does not resolve.
     */
    @ApiStatus.Internal
    @JvmStatic
    fun bytesLiteral(anchor: PsiElement, value: String): PyLiteralType? {
      val bytesClass = PyBuiltinCache.getInstance(anchor).getObjectType(PyNames.TYPE_BYTES)?.pyClass
      return bytesClass?.let { PyLiteralType(it, PyLiteralValue.StringValue(value, "b\"$value\"")) }
    }

    @ApiStatus.Internal
    @JvmStatic
    fun upcastLiteralToClass(type: PyType?): PyType? {
      return when (type) {
        is PyUnionType -> type.map(::upcastLiteralToClass)
        is PyLiteralStringType -> PyClassTypeImpl(type.cls, false)
        is PyLiteralType -> PyClassTypeImpl(type.pyClass, false)
        else -> type
      }
    }

    /**
     * Like [upcastLiteralToClass], but also widens literal types nested inside generic types, callables and tuples
     * (e.g. `Callable[..., Literal[42]]` -> `Callable[..., int]`, `Generator[Literal["s"], Any, Literal[1]]` ->
     * `Generator[str, Any, int]`). Use when generating a declaration-friendly type annotation for an inferred type.
     */
    @ApiStatus.Internal
    @JvmStatic
    fun upcastLiteralToClassDeep(type: PyType?, context: TypeEvalContext): PyType? {
      return PyCloningTypeVisitor.clone(type, object : PyCloningTypeVisitor(context) {
        override fun visitPyLiteralType(literalType: PyLiteralType): PyType = PyClassTypeImpl(literalType.pyClass, false)
        override fun visitPyLiteralStringType(literalStringType: PyLiteralStringType): PyType = PyClassTypeImpl(literalStringType.cls, false)
      })
    }

    private class TypePromoter(private val context: TypeEvalContext, private val inferLiteralTypes: Boolean) {
      fun promoteToType(expectedType: PyType?, expression: PyExpression): PyType? {
        val value = PyUtil.peelArgument(expression) ?: return PyAnyType.unknown
        return when (value) {
          is PyDictLiteralExpression -> {
            promoteDictLiteral(expectedType, value)
          }
          is PyDictCompExpression -> {
            promoteDictLiteralOrDictComprehension(expectedType, value, listOfNotNull(value.resultExpression as? PyKeyValueExpression))
          }
          is PyTupleExpression -> {
            promoteTuple(value)
          }
          is PySetLiteralExpression -> {
            promoteListOrSet(expectedType, value, value.elements.asList(), PyNames.SET) // TODO: PY-90855
          }
          is PySetCompExpression -> {
            promoteListOrSet(expectedType, value, listOfNotNull(value.resultExpression), PyNames.SET)
          }
          is PyListLiteralExpression -> {
            promoteListOrSet(expectedType, value, value.elements.asList(), "list") // TODO: PY-90855
          }
          is PyListCompExpression -> {
            promoteListOrSet(expectedType, value, listOfNotNull(value.resultExpression), "list")
          }
          else -> {
            val type = if (inferLiteralTypes) getLiteralOrLiteralStringType(value, context) else null
            type ?: context.getType(value)
          }
        }
      }

      private fun promoteDictLiteral(expectedType: PyType?, dictLiteral: PyDictLiteralExpression): PyType? {
        for (candidate in expectedType.asUnionSequence()) {
          if (candidate is PyTypedDictType) {
            val typeCheckingResult = PyTypedDictType.TypeCheckingResult()
            PyTypedDictType.checkExpression(candidate, dictLiteral, context, typeCheckingResult)
            if (!typeCheckingResult.hasErrors) {
              return candidate
            }
          }
          else if (candidate is PyClassType && !candidate.isDefinition && acceptsDictLiteral(candidate, dictLiteral)) {
            return candidate
          }
        }
        // Per-entry promotion would drop the `**` entries, so defer to regular inference, as for a starred tuple.
        if (dictLiteral.children.any { it is PyDoubleStarExpression }) {
          return context.getType(dictLiteral)
        }
        return promoteDictLiteralOrDictComprehension(expectedType, dictLiteral, dictLiteral.elements.asList())
      }

      private fun acceptsDictLiteral(expectedType: PyClassType, dictLiteral: PyDictLiteralExpression): Boolean {
        return PyDictLiteralPromotionExtension.EP_NAME.findFirstSafe {
          it.acceptsDictLiteral(expectedType, dictLiteral, ::promoteToType, context)
        } != null
      }

      private fun promoteDictLiteralOrDictComprehension(
        expectedType: PyType?,
        anchor: PyElement,
        elements: Collection<PyKeyValueExpression>,
      ): PyType? {
        val (expectedKeyType, expectedValueType) = if (expectedType is PyClassType && PyNames.FQN.unqualifyBuiltinName(expectedType.classQName) == PyNames.DICT && expectedType.typeArguments.size >= 2) {
          expectedType.typeArguments[0] to expectedType.typeArguments[1]
        }
        else {
          null to null
        }
        val keyType = PyUnionType.unionOrUnknown(elements.map { promoteToType(expectedKeyType, it.key) })
        val valueType = PyUnionType.unionOrUnknown(
          elements.mapNotNull { keyValue -> keyValue.value?.let { promoteToType(expectedValueType, it) } }
        )
        return PyCollectionTypeImpl.createTypeByQName(anchor, PyNames.DICT, false, listOf(keyType, valueType)) ?: PyAnyType.unknown
      }

      private fun promoteTuple(tupleExpression: PyTupleExpression): PyType? {
        // Per-element promotion would collapse a starred element to a single `Any` slot, so defer to regular
        // inference, which expands the star while still inferring literals for the fixed elements.
        if (tupleExpression.elements.any { it is PyStarExpression }) {
          return context.getType(tupleExpression)
        }
        val elementTypes = tupleExpression.elements.map { promoteToType(/*TODO*/null, it) }
        return PyTupleType.create(tupleExpression, elementTypes) ?: PyAnyType.unknown
      }

      private fun promoteListOrSet(
        expectedType: PyType?,
        expr: PyExpression,
        elements: Collection<PyExpression>,
        className: String,
      ): PyType? {
        val expectedElementType = if (expectedType is PyClassType && PyNames.FQN.unqualifyBuiltinName(expectedType.classQName) == className && expectedType.isParameterized) {
          expectedType.typeArguments.firstOrNull()
        }
        else {
          null
        }
        val elementType = PyUnionType.unionOrUnknown(elements.map { promoteToType(expectedElementType, it) })
        return PyCollectionTypeImpl.createTypeByQName(expr, className, false, listOf(elementType)) ?: PyAnyType.unknown
      }
    }

    /**
     * [actual] matches [expected] if it has the same type and its value equals
     */
    fun match(expected: PyLiteralType, actual: PyLiteralType): Boolean {
      return expected.pyClass == actual.pyClass && expected.value == actual.value
    }

    /**
     * If [expected] type is `typing.Literal[...]`,
     * then tries to infer `typing.Literal[...]` for [expression],
     * otherwise returns type inferred by [context].
     */
    fun promoteToLiteral(
      expression: PyExpression,
      expected: PyType?,
      context: TypeEvalContext,
      substitutions: PyTypeChecker.GenericSubstitutions?,
    ): PyType? {
      val substitution = if (substitutions != null) PyTypeChecker.substitute(expected, substitutions, context) else expected
      val substitutionOrBound = if (substitution is PyTypeVarType) substitution.effectiveBound else substitution
      // PEP 747: a string literal whose contents are a valid type expression is a valid `TypeForm` value.
      if (substitutionOrBound is PyTypeFormType) {
        val value = PyUtil.peelArgument(expression)
        if (value is PyStringLiteralExpression && !value.isInterpolated) {
          val contents = value.stringValue
          // A multiline string literal can contain a type expression unparsable without parentheses.
          val toParse = if ("\n" in contents) "($contents)" else contents
          val denoted = Ref.deref(PyTypingTypeProvider.getStringBasedType(toParse, value, context))
          if (denoted != null) {
            PyTypeFormType.create(value, denoted)?.let { return it }
          }
        }
      }
      if (substitutionOrBound.isUnknown) return PyAnyType.unknown
      return TypePromoter(context, containsLiteral(substitutionOrBound)).promoteToType(substitutionOrBound, expression)
    }

    private fun containsLiteral(type: PyType?): Boolean {
      return type is PyLiteralType || type is PyLiteralStringType ||
             type is PyUnionType && type.members.any { containsLiteral(it) } ||
             type is PyClassType && type.typeArguments.any { containsLiteral(it) }
    }

    @ApiStatus.Internal
    @JvmStatic
    fun isNone(expression: PyExpression): Boolean {
      return expression is PyNoneLiteralExpression ||
             expression is PyReferenceExpression &&
             expression.name == PyNames.NONE &&
             LanguageLevel.forElement(expression).isPython2
    }

    private fun createFromLiteralParameter(expression: PyExpression, context: TypeEvalContext): PyType? {
      if (isNone(expression)) return PyBuiltinCache.getInstance(expression).noneType

      if (expression is PyReferenceExpression || expression is PySubscriptionExpression) {
        val subLiteralType = Ref.deref(PyTypingTypeProvider.getType(expression, context))
        if (subLiteralType.toStream().all { it is PyLiteralType || it.isNoneType }) return subLiteralType
      }

      return literalType(expression, context, true) ?: unfoldedStringType(expression, context)
    }

    /**
     * Returns the type `str` for a `str` literal that a `Literal[...]` subscript accepts, but whose value
     * [PyEvaluator.evaluateStringLiteral] does not fold, such as `'\N{NBSP}'`. Python accepts such a literal, so the
     * subscript stays valid, and its member has no value.
     */
    private fun unfoldedStringType(expression: PyExpression, context: TypeEvalContext): PyType? {
      if (expression !is PyStringLiteralExpression) return null
      val cls = classOfAcceptableLiteral(expression, context, true) ?: return null
      return if (cls.name == PyNames.TYPE_STR) PyClassTypeImpl(cls, false) else null
    }

    @ApiStatus.Internal
    @JvmStatic
    fun getLiteralType(expression: PyExpression, context: TypeEvalContext): PyType? {
      if (expression is PyConditionalExpression) {
        return PyUnionType.unionOrUnknown(
          listOf(expression.truePart, expression.falsePart).map {
            it?.let { getLiteralType(it, context) } ?: PyAnyType.unknown
          }
        )
      }
      return literalType(expression, context, false)
    }

    private fun getLiteralOrLiteralStringType(expression: PyExpression, context: TypeEvalContext): PyType? {
      if (expression is PyStringLiteralExpression && expression.isInterpolated) {
        val allLiteralStringFragments = expression.stringElements
          .filterIsInstance<PyFormattedStringElement>()
          .flatMap { it.fragments }
          .mapNotNull { it.expression }
          .map { context.getType(it) }
          .all { it is PyLiteralStringType }
        if (allLiteralStringFragments) {
          return PyLiteralStringType.create(expression)
        }
      }
      return expression.getLiteralType(context)
    }

    private fun literalType(expression: PyExpression, context: TypeEvalContext, index: Boolean): PyLiteralType? {
      if (expression is PyReferenceExpression && expression.isQualified) {
        // When regular reference resolution yields nothing because the reference lives in a stub-only file rather than
        // the one being analyzed (e.g. an overload signature `Literal[E.a]` in an imported module), fall back to
        // stub-safe scope resolution of the enum member's qualified name. Without this, the literal type is lost and
        // overload resolution can't tell the overloads apart. PY-42473.
        val type = PyUtil.multiResolveTopPriority(expression, PyResolveContext.defaultContext(context)).firstNotNullOfOrNull {
          PyStdlibTypeProvider.getEnumMemberType(it!!, context)
        } ?: resolveEnumMemberInScope(expression, context)
        if (type != null) {
          return type
        }
      }
      val cls = classOfAcceptableLiteral(expression, context, index) ?: return null
      val value = extractLiteralValue(expression, cls) ?: return null
      return PyLiteralType(cls, value)
    }

    private fun resolveEnumMemberInScope(reference: PyReferenceExpression, context: TypeEvalContext): PyLiteralType? {
      val qualifiedName = reference.asQualifiedName() ?: return null
      val scopeOwner = ScopeUtil.getScopeOwner(reference) ?: return null
      return PyResolveUtil.resolveQualifiedNameInScope(qualifiedName, scopeOwner, context)
        .firstNotNullOfOrNull { PyStdlibTypeProvider.getEnumMemberType(it, context) }
    }

    /**
     * Returns the value of an [expression] that [classOfAcceptableLiteral] accepts as a literal of [cls].
     * A string literal keeps its text for the name of the type. A `str` literal that [PyEvaluator.evaluateStringLiteral] does
     * not fold gives `null`.
     */
    private fun extractLiteralValue(expression: PyExpression, cls: PyClass): PyLiteralValue? {
      if (expression is PyStringLiteralExpression) {
        if (cls.name != PyNames.TYPE_STR) {
          return PyLiteralValue.StringValue(expression.stringValue, expression.text)
        }
        val value = PyEvaluator.evaluateStringLiteral(expression) ?: return null
        return PyLiteralValue.Constant(PyConstantValue.Str(value), expression.text)
      }
      val value = when (expression) {
        is PyNumericLiteralExpression -> integerLiteralValue(expression)
        // classOfAcceptableLiteral accepts only `+` and `-` on an integer literal
        is PyPrefixExpression -> PyConstantFolder.prefix(expression.operator, integerLiteralValue(expression.operand))
        else -> PyEvaluator.getBooleanLiteralValue(expression)?.let { PyConstantValue.Bool(it) }
      }
      return value?.let { PyLiteralValue.Constant(it) }
    }

    private fun integerLiteralValue(expression: PyExpression?): PyConstantValue.Int? {
      return if (expression is PyNumericLiteralExpression && expression.isIntegerLiteral) PyConstantValue.Int(expression.bigIntegerValue)
      else null
    }

    private fun classOfAcceptableLiteral(expression: PyExpression, context: TypeEvalContext, index: Boolean): PyClass? {
      return when (expression) {
        is PyNumericLiteralExpression -> if (expression.isIntegerLiteral) getPyClass(expression, context) else null
        is PyStringLiteralExpression -> if (isAcceptableStringLiteral(expression, index)) getPyClass(expression, context) else null
        is PyEllipsisLiteralExpression, is PyNoneLiteralExpression -> null
        is PyLiteralExpression -> getPyClass(expression, context)
        is PyPrefixExpression if (expression.operator == PyTokenTypes.PLUS || expression.operator == PyTokenTypes.MINUS) -> {
          val operand = expression.operand
          if (operand is PyNumericLiteralExpression && operand.isIntegerLiteral) getPyClass(operand, context) else null
        }
        else -> if (PyEvaluator.getBooleanLiteralValue(expression) != null) {
          getPyClass(expression, context)
        }
        else null
      }
    }

    private fun getPyClass(expression: PyExpression, context: TypeEvalContext) = (context.getType(expression) as? PyClassType)?.pyClass

    private fun isAcceptableStringLiteral(expression: PyStringLiteralExpression, index: Boolean): Boolean {
      val stringElements = expression.stringElements
      if (stringElements.isEmpty()) return false

      val singleElement = stringElements.singleOrNull()
      if (!index && singleElement is PyFormattedStringElement) {
        return singleElement.fragments.isEmpty()
      }
      return stringElements.all { it is PyPlainStringElement }
    }
  }
}
