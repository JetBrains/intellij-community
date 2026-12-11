// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.j2k.conversions

import org.jetbrains.kotlin.builtins.StandardNames
import org.jetbrains.kotlin.config.ApiVersion
import org.jetbrains.kotlin.config.ApiVersion.Companion.KOTLIN_1_8
import org.jetbrains.kotlin.j2k.ConverterContext
import org.jetbrains.kotlin.j2k.Nullability.NotNull
import org.jetbrains.kotlin.j2k.JKSymbolProvider
import org.jetbrains.kotlin.j2k.RecursiveConversion
import org.jetbrains.kotlin.j2k.asLiteralTextWithPrefix
import org.jetbrains.kotlin.j2k.asStatement
import org.jetbrains.kotlin.j2k.callOn
import org.jetbrains.kotlin.j2k.conversions.ReplaceType.REPLACE_SELECTOR
import org.jetbrains.kotlin.j2k.conversions.ReplaceType.REPLACE_WITH_QUALIFIER
import org.jetbrains.kotlin.j2k.identifier
import org.jetbrains.kotlin.j2k.moduleApiVersion
import org.jetbrains.kotlin.j2k.parenthesize
import org.jetbrains.kotlin.j2k.parenthesizeIfCompoundExpression
import org.jetbrains.kotlin.j2k.symbols.JKFieldSymbol
import org.jetbrains.kotlin.j2k.symbols.JKMethodSymbol
import org.jetbrains.kotlin.j2k.symbols.JKSymbol
import org.jetbrains.kotlin.j2k.symbols.JKUnresolvedField
import org.jetbrains.kotlin.j2k.symbols.deepestFqName
import org.jetbrains.kotlin.j2k.tree.JKArgument
import org.jetbrains.kotlin.j2k.tree.JKArgumentImpl
import org.jetbrains.kotlin.j2k.tree.JKArgumentList
import org.jetbrains.kotlin.j2k.tree.JKBinaryExpression
import org.jetbrains.kotlin.j2k.tree.JKCallExpression
import org.jetbrains.kotlin.j2k.tree.JKCallExpressionImpl
import org.jetbrains.kotlin.j2k.tree.JKClassAccessExpression
import org.jetbrains.kotlin.j2k.tree.JKClassLiteralExpression
import org.jetbrains.kotlin.j2k.tree.JKExpression
import org.jetbrains.kotlin.j2k.tree.JKExpressionStatement
import org.jetbrains.kotlin.j2k.tree.JKFieldAccessExpression
import org.jetbrains.kotlin.j2k.tree.JKKtDestructuringDeclaration
import org.jetbrains.kotlin.j2k.tree.JKKtDestructuringDeclarationEntry
import org.jetbrains.kotlin.j2k.tree.JKKtItExpression
import org.jetbrains.kotlin.j2k.tree.JKKtOperatorImpl
import org.jetbrains.kotlin.j2k.tree.JKLabelEmpty
import org.jetbrains.kotlin.j2k.tree.JKLambdaExpression
import org.jetbrains.kotlin.j2k.tree.JKLiteralExpression
import org.jetbrains.kotlin.j2k.tree.JKLiteralExpression.LiteralType.INT
import org.jetbrains.kotlin.j2k.tree.JKLiteralExpression.LiteralType.STRING
import org.jetbrains.kotlin.j2k.tree.JKMethodAccessExpression
import org.jetbrains.kotlin.j2k.tree.JKNameIdentifier
import org.jetbrains.kotlin.j2k.tree.JKNamedArgument
import org.jetbrains.kotlin.j2k.tree.JKNewExpression
import org.jetbrains.kotlin.j2k.tree.JKOperatorToken
import org.jetbrains.kotlin.j2k.tree.JKParenthesizedExpression
import org.jetbrains.kotlin.j2k.tree.JKQualifiedExpression
import org.jetbrains.kotlin.j2k.tree.JKThisExpression
import org.jetbrains.kotlin.j2k.tree.JKTreeElement
import org.jetbrains.kotlin.j2k.tree.JKTypeArgumentList
import org.jetbrains.kotlin.j2k.tree.JKTypeCastExpression
import org.jetbrains.kotlin.j2k.tree.JKTypeElement
import org.jetbrains.kotlin.j2k.tree.clearFormatting
import org.jetbrains.kotlin.j2k.tree.copyTreeAndDetach
import org.jetbrains.kotlin.j2k.tree.detached
import org.jetbrains.kotlin.j2k.tree.withFormattingFrom
import org.jetbrains.kotlin.j2k.types.JKClassType
import org.jetbrains.kotlin.j2k.types.JKJavaPrimitiveType
import org.jetbrains.kotlin.j2k.types.JKType
import org.jetbrains.kotlin.j2k.types.JKTypeFactory
import org.jetbrains.kotlin.j2k.types.asPrimitiveType
import org.jetbrains.kotlin.j2k.types.isArrayType
import org.jetbrains.kotlin.j2k.types.isByte
import org.jetbrains.kotlin.j2k.types.isDouble
import org.jetbrains.kotlin.j2k.types.isFloat
import org.jetbrains.kotlin.j2k.types.isFloatingPoint
import org.jetbrains.kotlin.j2k.types.isInt
import org.jetbrains.kotlin.j2k.types.isLong
import org.jetbrains.kotlin.j2k.types.isNull
import org.jetbrains.kotlin.j2k.types.isShort
import org.jetbrains.kotlin.j2k.types.isStringType

/**
 * Converts some JDK method calls to Kotlin stdlib equivalents.
 * For example, `java.lang.String.strip` -> `kotlin.text.trim`.
 *
 * Note: when the Kotlin replacement function is overloaded, and the overloads contain parameters with primitive types,
 * it's better to specify the full signature of the right overload.
 * Otherwise, the symbol provider may return a different overload, and `ImplicitCastsConversion` may try to add incorrect casts later.
 */
class BuiltinMembersConversion(context: ConverterContext) : RecursiveConversion(context) {
    private val conversions: Map<String, List<Conversion>> =
        ConversionsHolder(symbolProvider, typeFactory).getConversions()

    override fun applyToElement(element: JKTreeElement): JKTreeElement {
        if (element !is JKExpression) return recurse(element)
        return recurse(element.convert() ?: element)
    }

    private fun JKExpression.convert(): JKExpression? {
        val selector = when (this) {
            is JKQualifiedExpression -> selector
            else -> this
        }

        val conversion = selector.getConversion() ?: return null
        val newSelector = conversion.createBuilder().build(selector)

        if (this is JKQualifiedExpression && conversion.replaceType == REPLACE_WITH_QUALIFIER) {
            newSelector.commentsAfter += receiver.commentsBefore
            newSelector.commentsAfter += receiver.commentsAfter
            newSelector.commentsAfter += selector.commentsBefore
            newSelector.commentsAfter += selector.commentsAfter
        }

        return when (conversion.replaceType) {
            REPLACE_SELECTOR -> {
                if (this is JKQualifiedExpression) {
                    this.selector = newSelector
                    this
                } else newSelector
            }

            REPLACE_WITH_QUALIFIER -> newSelector
        }.let { expression ->
            conversion.actionAfter?.invoke(expression.copyTreeAndDetach()) ?: expression
        }
    }

    private fun JKExpression.getConversion(): Conversion? = when (this) {
        is JKCallExpression ->
            conversions[identifier.deepestFqName()]?.firstOrNull { conversion ->
                if (conversion.from !is Method) return@firstOrNull false
                if (conversion.filter?.invoke(this) == false) return@firstOrNull false
                if (conversion.byArgumentsFilter?.invoke(arguments.arguments.map { it.value }) == false) return@firstOrNull false
                true
            }

        is JKFieldAccessExpression ->
            conversions[identifier.deepestFqName()]?.firstOrNull { conversion ->
                if (conversion.from !is Field) return@firstOrNull false
                if (conversion.filter?.invoke(this) == false) return@firstOrNull false
                true
            }

        is JKMethodAccessExpression ->
            conversions[identifier.deepestFqName()]?.firstOrNull { conversion ->
                if (conversion.from !is Method) return@firstOrNull false
                if (conversion.to !is Method) return@firstOrNull false
                if (conversion.filter?.invoke(this) == false) return@firstOrNull false
                true
            }

        is JKNewExpression ->
            conversions[classSymbol.deepestFqName()]?.firstOrNull { conversion ->
                if (conversion.from !is NewExpression) return@firstOrNull false
                if (conversion.filter?.invoke(this) == false) return@firstOrNull false
                if (conversion.byArgumentsFilter?.invoke(arguments.arguments.map { it.value }) == false) return@firstOrNull false
                true
            }

        else -> null
    }?.takeIf { conversion ->
        conversion.sinceKotlin?.let { it <= moduleApiVersion } ?: true
    }

    private interface ResultBuilder {
        fun build(from: JKExpression): JKExpression
    }

    private inner class MethodBuilder(
        private val fqName: String,
        private val parameterTypesFqNames: List<String>?,
        private val argumentsProvider: (JKArgumentList) -> JKArgumentList,
        private val canMoveLambdaOutsideParentheses: Boolean = false
    ) : ResultBuilder {
        override fun build(from: JKExpression): JKExpression {
            val methodSymbol = provideMethodSymbol(fqName, parameterTypesFqNames)
            val type = determineNewExpressionType(methodSymbol, from)

            return when (from) {
                is JKCallExpression -> {
                    JKCallExpressionImpl(
                        methodSymbol,
                        argumentsProvider(from::arguments.detached()),
                        from::typeArgumentList.detached(),
                        type,
                        canMoveLambdaOutsideParentheses
                    )
                }

                is JKFieldAccessExpression ->
                    JKCallExpressionImpl(
                        methodSymbol,
                        JKArgumentList(),
                        JKTypeArgumentList(),
                        type
                    )

                is JKMethodAccessExpression -> JKMethodAccessExpression(methodSymbol, type)
                is JKNewExpression ->
                    JKCallExpressionImpl(
                        methodSymbol,
                        argumentsProvider(from::arguments.detached()),
                        JKTypeArgumentList(),
                        type,
                        canMoveLambdaOutsideParentheses
                    )

                else -> error("Bad conversion")
            }.withFormattingFrom(from)
        }
    }

    private inner class FieldBuilder(private val fqName: String) : ResultBuilder {
        override fun build(from: JKExpression): JKExpression {
            if (from !is JKCallExpression && from !is JKFieldAccessExpression) error("Bad conversion")
            val symbol = symbolProvider.provideFieldSymbol(fqName)
            val type = determineNewExpressionType(symbol, from)
            return JKFieldAccessExpression(symbol, type).withFormattingFrom(from)
        }
    }

    private inner class ExtensionMethodBuilder(
        private val fqName: String,
        private val parameterTypesFqNames: List<String>?,
    ) : ResultBuilder {
        override fun build(from: JKExpression): JKExpression {
            if (from !is JKCallExpression) error("Bad conversion")

            // Before transforming the call to an extension function call,
            // we need to handle the implicit cast on the first argument.
            // Otherwise, it won't be handled later in the conversion pipeline,
            // since it won't be an argument anymore, but a call receiver.
            ImplicitCastsConversion(context).applyToElement(from)

            val methodSymbol = provideMethodSymbol(fqName, parameterTypesFqNames)
            val arguments = from.arguments::arguments.detached()
            val type = determineNewExpressionType(methodSymbol, from)

            return JKQualifiedExpression(
                arguments.first()::value.detached().parenthesizeIfCompoundExpression(),
                JKCallExpressionImpl(
                    methodSymbol,
                    JKArgumentList(arguments.drop(1)),
                    from::typeArgumentList.detached(),
                    type
                ),
                type
            ).withFormattingFrom(from)
        }
    }

    private inner class CustomExpressionBuilder(val builder: (JKExpression) -> JKExpression) : ResultBuilder {
        override fun build(from: JKExpression): JKExpression = builder(from)
    }

    private fun Conversion.createBuilder(): ResultBuilder = when (to) {
        is Method -> MethodBuilder(to.fqName, to.parameterTypesFqNames, argumentsProvider ?: { it }, to.canMoveLambdaOutsideParentheses)
        is Field -> FieldBuilder(to.fqName)
        is ExtensionMethod -> ExtensionMethodBuilder(to.fqName, to.parameterTypesFqNames)
        is CustomExpression -> CustomExpressionBuilder(to.expressionBuilder)
        else -> error("Bad conversion")
    }

    // Usually, the types of original and replacement expressions should be semantically the same,
    // but this is not always the case with number types (ex. with java.lang.Math vs. kotlin.math methods)
    private fun determineNewExpressionType(newSymbol: JKSymbol, originalExpression: JKExpression): JKType? {
        val symbolType = when (newSymbol) {
            is JKMethodSymbol -> newSymbol.returnType
            is JKFieldSymbol -> newSymbol.fieldType
            else -> null
        }
        return symbolType ?: originalExpression.calculateType(typeFactory)
    }

    private fun provideMethodSymbol(fqName: String, parameterTypesFqNames: List<String>?): JKMethodSymbol {
        return if (parameterTypesFqNames == null) {
            symbolProvider.provideMethodSymbol(fqName)
        } else {
            symbolProvider.provideMethodSymbolWithExactSignature(fqName, parameterTypesFqNames)
        }
    }
}

private enum class ReplaceType { REPLACE_SELECTOR, REPLACE_WITH_QUALIFIER }

private data class Conversion(
    val from: SymbolInfo,
    val to: Info,
    val sinceKotlin: ApiVersion? = null,
    val replaceType: ReplaceType = REPLACE_SELECTOR,
    val filter: ((JKExpression) -> Boolean)? = null,
    val byArgumentsFilter: ((List<JKExpression>) -> Boolean)? = null,
    val argumentsProvider: ((JKArgumentList) -> JKArgumentList)? = null,
    val actionAfter: ((JKExpression) -> JKExpression)? = null
) {
    infix fun sinceKotlin(apiVersion: ApiVersion): Conversion =
        copy(sinceKotlin = apiVersion)

    infix fun withReplaceType(replaceType: ReplaceType): Conversion =
        copy(replaceType = replaceType)

    infix fun withFilter(filter: (JKExpression) -> Boolean): Conversion =
        copy(filter = filter)

    infix fun withByArgumentsFilter(filter: (List<JKExpression>) -> Boolean): Conversion =
        copy(byArgumentsFilter = filter)

    infix fun withArgumentsProvider(argumentsProvider: (JKArgumentList) -> JKArgumentList): Conversion =
        copy(argumentsProvider = argumentsProvider)

    infix fun andAfter(actionAfter: (JKExpression) -> JKExpression): Conversion =
        copy(actionAfter = actionAfter)
}

private interface Info

private interface SymbolInfo : Info {
    val fqName: String

    infix fun convertTo(to: Info): Conversion = Conversion(this, to)
}

private data class Method(
    override val fqName: String,
    val parameterTypesFqNames: List<String>? = null,
    val canMoveLambdaOutsideParentheses: Boolean = false
) : SymbolInfo

private data class NewExpression(override val fqName: String) : SymbolInfo

private data class Field(override val fqName: String) : SymbolInfo

private data class ExtensionMethod(
    override val fqName: String,
    val parameterTypesFqNames: List<String>? = null
) : SymbolInfo

private data class CustomExpression(val expressionBuilder: (JKExpression) -> JKExpression) : Info

private class ConversionsHolder(private val symbolProvider: JKSymbolProvider, private val typeFactory: JKTypeFactory) {
    fun getConversions(): Map<String, List<Conversion>> {
        val conversions = primitiveConversions +
                objectConversions +
                collectionConversions +
                streamConversions +
                enumConversions +
                throwableConversions +
                stringConversions +
                arrayConversions +
                printlnConversions +
                mathConversions
        return conversions.groupBy { it.from.fqName }
    }

    private val neutralLocaleFQNames: List<String> = listOf(
        "java.util.Locale.ROOT",
        "java.util.Locale.US",
        "java.util.Locale.ENGLISH"
    )

    private val primitiveConversions: List<Conversion> = listOf(
        Method("java.lang.Boolean.valueOf") convertTo valueOfReplacement() withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Byte.valueOf") convertTo valueOfReplacement() withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Short.valueOf") convertTo valueOfReplacement() withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Integer.valueOf") convertTo valueOfReplacement() withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Long.valueOf") convertTo valueOfReplacement() withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Float.valueOf") convertTo valueOfReplacement() withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Double.valueOf") convertTo valueOfReplacement() withReplaceType REPLACE_WITH_QUALIFIER,

        Method("java.lang.Boolean.parseBoolean") convertTo ExtensionMethod("kotlin.text.toBoolean") withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Byte.parseByte") convertTo ExtensionMethod("kotlin.text.toByte") withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Short.parseShort") convertTo ExtensionMethod("kotlin.text.toShort") withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Integer.parseInt") convertTo ExtensionMethod("kotlin.text.toInt") withReplaceType REPLACE_WITH_QUALIFIER
                withByArgumentsFilter { it.size <= 2 },
        Method("java.lang.Long.parseLong") convertTo ExtensionMethod("kotlin.text.toLong") withReplaceType REPLACE_WITH_QUALIFIER
                withByArgumentsFilter { it.size <= 2 },
        Method("java.lang.Float.parseFloat") convertTo ExtensionMethod("kotlin.text.toFloat") withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Double.parseDouble") convertTo ExtensionMethod("kotlin.text.toDouble") withReplaceType REPLACE_WITH_QUALIFIER,

        Method("java.lang.Number.byteValue") convertTo Method("kotlin.Number.toByte"),
        Method("java.lang.Number.doubleValue") convertTo Method("kotlin.Number.toDouble"),
        Method("java.lang.Number.floatValue") convertTo Method("kotlin.Number.toFloat"),
        Method("java.lang.Number.intValue") convertTo Method("kotlin.Number.toInt"),
        Method("java.lang.Number.longValue") convertTo Method("kotlin.Number.toLong"),
        Method("java.lang.Number.shortValue") convertTo Method("kotlin.Number.toShort"),

        Method("java.lang.Boolean.toString") convertTo ExtensionMethod("kotlin.Boolean.toString") withByArgumentsFilter { it.size == 1 } withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Character.toString") convertTo ExtensionMethod("kotlin.Char.toString") withReplaceType REPLACE_WITH_QUALIFIER withByArgumentsFilter { arguments ->
            if (arguments.size != 1) return@withByArgumentsFilter false
            arguments[0].calculateType(typeFactory) == JKJavaPrimitiveType.CHAR
        },
        Method("java.lang.Byte.toString") convertTo ExtensionMethod("kotlin.Byte.toString") withByArgumentsFilter { it.size == 1 } withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Short.toString") convertTo ExtensionMethod("kotlin.Short.toString") withByArgumentsFilter { it.size == 1 } withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Integer.toString") convertTo ExtensionMethod("kotlin.Int.toString") withByArgumentsFilter { it.size == 1 } withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Integer.toString") convertTo primitiveToStringWithRadix() withByArgumentsFilter (::primitiveToStringWithRadixArgumentsFilter) withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Long.toString") convertTo ExtensionMethod("kotlin.Long.toString") withByArgumentsFilter { it.size == 1 } withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Long.toString") convertTo primitiveToStringWithRadix() withByArgumentsFilter (::primitiveToStringWithRadixArgumentsFilter) withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Float.toString") convertTo ExtensionMethod("kotlin.Float.toString") withByArgumentsFilter { it.size == 1 } withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Double.toString") convertTo ExtensionMethod("kotlin.Double.toString") withByArgumentsFilter { it.size == 1 } withReplaceType REPLACE_WITH_QUALIFIER,

        Field("java.lang.Byte.MIN_VALUE") convertTo Field("kotlin.Byte.Companion.MIN_VALUE") withReplaceType REPLACE_WITH_QUALIFIER,
        Field("java.lang.Byte.MAX_VALUE") convertTo Field("kotlin.Byte.Companion.MAX_VALUE") withReplaceType REPLACE_WITH_QUALIFIER,
        Field("java.lang.Short.MIN_VALUE") convertTo Field("kotlin.Short.Companion.MIN_VALUE") withReplaceType REPLACE_WITH_QUALIFIER,
        Field("java.lang.Short.MAX_VALUE") convertTo Field("kotlin.Short.Companion.MAX_VALUE") withReplaceType REPLACE_WITH_QUALIFIER,
        Field("java.lang.Integer.MIN_VALUE") convertTo Field("kotlin.Int.Companion.MIN_VALUE") withReplaceType REPLACE_WITH_QUALIFIER,
        Field("java.lang.Integer.MAX_VALUE") convertTo Field("kotlin.Int.Companion.MAX_VALUE") withReplaceType REPLACE_WITH_QUALIFIER,
        Field("java.lang.Long.MIN_VALUE") convertTo Field("kotlin.Long.Companion.MIN_VALUE") withReplaceType REPLACE_WITH_QUALIFIER,
        Field("java.lang.Long.MAX_VALUE") convertTo Field("kotlin.Long.Companion.MAX_VALUE") withReplaceType REPLACE_WITH_QUALIFIER,
        Field("java.lang.Float.MIN_VALUE") convertTo Field("kotlin.Float.Companion.MIN_VALUE") withReplaceType REPLACE_WITH_QUALIFIER,
        Field("java.lang.Float.MAX_VALUE") convertTo Field("kotlin.Float.Companion.MAX_VALUE") withReplaceType REPLACE_WITH_QUALIFIER,
        Field("java.lang.Float.POSITIVE_INFINITY") convertTo Field("kotlin.Float.Companion.POSITIVE_INFINITY") withReplaceType REPLACE_WITH_QUALIFIER,
        Field("java.lang.Float.NEGATIVE_INFINITY") convertTo Field("kotlin.Float.Companion.NEGATIVE_INFINITY") withReplaceType REPLACE_WITH_QUALIFIER,
        Field("java.lang.Float.NaN") convertTo Field("kotlin.Float.Companion.NaN") withReplaceType REPLACE_WITH_QUALIFIER,
        Field("java.lang.Double.MIN_VALUE") convertTo Field("kotlin.Double.Companion.MIN_VALUE") withReplaceType REPLACE_WITH_QUALIFIER,
        Field("java.lang.Double.MAX_VALUE") convertTo Field("kotlin.Double.Companion.MAX_VALUE") withReplaceType REPLACE_WITH_QUALIFIER,
        Field("java.lang.Double.POSITIVE_INFINITY") convertTo Field("kotlin.Double.Companion.POSITIVE_INFINITY") withReplaceType REPLACE_WITH_QUALIFIER,
        Field("java.lang.Double.NEGATIVE_INFINITY") convertTo Field("kotlin.Double.Companion.NEGATIVE_INFINITY") withReplaceType REPLACE_WITH_QUALIFIER,
        Field("java.lang.Double.NaN") convertTo Field("kotlin.Double.Companion.NaN") withReplaceType REPLACE_WITH_QUALIFIER,

        Method("java.lang.Character.toUpperCase") convertTo ExtensionMethod("kotlin.text.uppercaseChar") sinceKotlin ApiVersion.KOTLIN_1_5
                withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Character.toLowerCase") convertTo ExtensionMethod("kotlin.text.lowercaseChar") sinceKotlin ApiVersion.KOTLIN_1_5
                withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Character.toTitleCase") convertTo ExtensionMethod("kotlin.text.titlecaseChar") sinceKotlin ApiVersion.KOTLIN_1_5
                withReplaceType REPLACE_WITH_QUALIFIER,

        Method("java.lang.Character.digit") convertTo CustomExpression { expression ->
            val arguments = (expression as JKCallExpression).arguments.arguments
            if (arguments.size != 2) return@CustomExpression expression

            val digit = arguments[0]::value.detached()
            val radix = arguments[1]::value.detached()
            val argumentList = if (radix is JKLiteralExpression && radix.literal == "10") JKArgumentList() else JKArgumentList(radix)
            JKBinaryExpression(
                JKQualifiedExpression(
                    digit,
                    JKCallExpressionImpl(
                        symbolProvider.provideMethodSymbol("kotlin.text.digitToIntOrNull"),
                        argumentList
                    )
                ),
                JKLiteralExpression("-1", INT),
                JKKtOperatorImpl(JKOperatorToken.ELVIS, typeFactory.types.int)
            )
        }
                sinceKotlin ApiVersion.KOTLIN_1_5
                withReplaceType REPLACE_WITH_QUALIFIER,
    )

    private val objectConversions: List<Conversion> = listOf(
        Method("java.lang.Object.getClass") convertTo Field("kotlin.jvm.javaClass"),
        Method("java.lang.Object.notify") convertTo castReceiverToJavaLangObject() withReplaceType REPLACE_WITH_QUALIFIER
                withFilter ::filterReceiverCastToJavaLangObject,
        Method("java.lang.Object.notifyAll") convertTo castReceiverToJavaLangObject() withReplaceType REPLACE_WITH_QUALIFIER
                withFilter ::filterReceiverCastToJavaLangObject,
        Method("java.lang.Object.wait") convertTo castReceiverToJavaLangObject() withReplaceType REPLACE_WITH_QUALIFIER
                withFilter ::filterReceiverCastToJavaLangObject,
    )

    private val collectionConversions: List<Conversion> = listOf(
        Method("java.util.Iterable.forEach") convertTo Method(
            "kotlin.collections.Iterable.forEach",
            canMoveLambdaOutsideParentheses = true
        ),

        Method("java.util.Map.entrySet") convertTo Field("kotlin.collections.Map.entries"),
        Method("java.util.Map.keySet") convertTo Field("kotlin.collections.Map.keys"),
        Method("java.util.Map.size") convertTo Field("kotlin.collections.Map.size"),
        Method("java.util.Map.values") convertTo Field("kotlin.collections.Map.values"),
        Method("java.util.Map.compute") convertTo Method("java.util.Map.compute", canMoveLambdaOutsideParentheses = true),
        Method("java.util.Map.computeIfAbsent") convertTo Method("java.util.Map.computeIfAbsent", canMoveLambdaOutsideParentheses = true),
        Method("java.util.Map.computeIfPresent") convertTo Method("java.util.Map.computeIfPresent", canMoveLambdaOutsideParentheses = true),
        Method("java.util.Map.merge") convertTo Method("java.util.Map.merge", canMoveLambdaOutsideParentheses = true),
        Method("java.util.Map.replaceAll") convertTo Method("java.util.Map.replaceAll", canMoveLambdaOutsideParentheses = true),
        Method("java.util.Map.forEach") convertTo CustomExpression { expression ->
            val forEachExpression = expression as JKCallExpression
            val lambdaArgument = forEachExpression.arguments.arguments.singleOrNull()?.value as? JKLambdaExpression
                ?: return@CustomExpression expression
            if (lambdaArgument.parameters.size != 2) return@CustomExpression expression

            // Analogous to changes made by `JavaMapForEachInspection`
            JKCallExpressionImpl(
                symbolProvider.provideMethodSymbol("kotlin.collections.Map.forEach"),
                JKArgumentList(
                    JKLambdaExpression(
                        lambdaArgument::statement.detached(),
                        listOf(
                            JKKtDestructuringDeclaration(
                                lambdaArgument.parameters.map {
                                    JKKtDestructuringDeclarationEntry(it::type.detached(), it::name.detached())
                                }
                            )
                        )
                    )
                ),
                canMoveLambdaOutsideParentheses = true
            )
        },

        Method("java.util.Collection.size") convertTo Field("kotlin.collections.Collection.size"),
        Method("java.util.Collection.remove") convertTo Method("kotlin.collections.MutableCollection.remove"),
        Method("java.util.Collection.removeIf") convertTo Method(
            "kotlin.collections.MutableCollection.removeIf",
            canMoveLambdaOutsideParentheses = true
        ),
        Method("java.util.Collection.toArray") convertTo Method("kotlin.collections.toTypedArray") withByArgumentsFilter { it.isEmpty() },
        Method("java.util.Collection.toArray") convertTo Method("kotlin.collections.toTypedArray") withByArgumentsFilter {
            it.singleOrNull()?.let { parameter ->
                (parameter as? JKCallExpression)?.identifier?.fqName == "kotlin.arrayOfNulls"
            } == true
        } withArgumentsProvider { JKArgumentList() },

        Method("java.util.List.remove") convertTo Method("kotlin.collections.MutableCollection.removeAt"),
        Method("java.util.List.replaceAll") convertTo Method(
            "kotlin.collections.MutableCollection.replaceAll",
            canMoveLambdaOutsideParentheses = true
        ),
        Method("java.util.SequencedCollection.getFirst") convertTo Method("kotlin.collections.first")
                withFilter { (it as? JKCallExpression)?.identifier?.fqName == "java.util.List.getFirst" },
        Method("java.util.SequencedCollection.getLast") convertTo Method("kotlin.collections.last")
                withFilter { (it as? JKCallExpression)?.identifier?.fqName == "java.util.List.getLast" },
        Method("java.util.Map.Entry.getKey") convertTo Field("kotlin.collections.Map.Entry.key"),
        Method("java.util.Map.Entry.getValue") convertTo Field("kotlin.collections.Map.Entry.value"),

        *(Method("java.util.Set.of") convertTo Method(setOfFqName()) withReplaceType REPLACE_WITH_QUALIFIER withByArgumentsFilter ::setOfFilter)
            .orReadOnly("kotlin.collections.setOf"),
        *(Method("java.util.List.of") convertTo Method(listOfFqName()) withReplaceType REPLACE_WITH_QUALIFIER withByArgumentsFilter ::listOfFilter)
            .orReadOnly("kotlin.collections.listOf"),
        *(Method("java.util.Collections.singletonList") convertTo Method(listOfFqName()) withReplaceType REPLACE_WITH_QUALIFIER)
            .orReadOnly("kotlin.collections.listOf"),
        *(Method("java.util.Collections.singleton") convertTo Method(setOfFqName()) withReplaceType REPLACE_WITH_QUALIFIER)
            .orReadOnly("kotlin.collections.setOf"),
        *(Method("java.util.Collections.emptyList") convertTo Method(emptyListFqName()) withReplaceType REPLACE_WITH_QUALIFIER)
            .orReadOnly("kotlin.collections.emptyList"),
        *(Method("java.util.Collections.emptySet") convertTo Method(emptySetFqName()) withReplaceType REPLACE_WITH_QUALIFIER)
            .orReadOnly("kotlin.collections.emptySet"),
        *(Method("java.util.Collections.emptyMap") convertTo Method(emptyMapFqName()) withReplaceType REPLACE_WITH_QUALIFIER)
            .orReadOnly("kotlin.collections.emptyMap"),
    )

    // For now, these conversions only mark that the last lambda can be moved outside parentheses
    private val streamConversions: List<Conversion> = listOf(
        Method("java.util.stream.Stream.allMatch") convertTo Method(
            "java.util.stream.Stream.allMatch",
            canMoveLambdaOutsideParentheses = true
        ),
        Method("java.util.stream.Stream.anyMatch") convertTo Method(
            "java.util.stream.Stream.anyMatch",
            canMoveLambdaOutsideParentheses = true
        ),
        Method("java.util.stream.Stream.collect") convertTo Method(
            "java.util.stream.Stream.collect",
            canMoveLambdaOutsideParentheses = true
        ),
        Method("java.util.stream.Stream.dropWhile") convertTo Method(
            "java.util.stream.Stream.dropWhile",
            canMoveLambdaOutsideParentheses = true
        ),
        Method("java.util.stream.Stream.filter") convertTo Method("java.util.stream.Stream.filter", canMoveLambdaOutsideParentheses = true),
        Method("java.util.stream.Stream.flatMap") convertTo Method(
            "java.util.stream.Stream.flatMap",
            canMoveLambdaOutsideParentheses = true
        ),
        Method("java.util.stream.Stream.flatMapToDouble") convertTo Method(
            "java.util.stream.Stream.flatMapToDouble",
            canMoveLambdaOutsideParentheses = true
        ),
        Method("java.util.stream.Stream.flatMapToInt") convertTo Method(
            "java.util.stream.Stream.flatMapToInt",
            canMoveLambdaOutsideParentheses = true
        ),
        Method("java.util.stream.Stream.flatMapToLong") convertTo Method(
            "java.util.stream.Stream.flatMapToLong",
            canMoveLambdaOutsideParentheses = true
        ),
        Method("java.util.stream.Stream.forEach") convertTo Method(
            "java.util.stream.Stream.forEach",
            canMoveLambdaOutsideParentheses = true
        ),
        Method("java.util.stream.Stream.forEachOrdered") convertTo Method(
            "java.util.stream.Stream.forEachOrdered",
            canMoveLambdaOutsideParentheses = true
        ),
        Method("java.util.stream.Stream.generate") convertTo Method(
            "java.util.stream.Stream.generate",
            canMoveLambdaOutsideParentheses = true
        ),
        Method("java.util.stream.Stream.iterate") convertTo Method(
            "java.util.stream.Stream.iterate",
            canMoveLambdaOutsideParentheses = true
        ),
        Method("java.util.stream.Stream.map") convertTo Method("java.util.stream.Stream.map", canMoveLambdaOutsideParentheses = true),
        Method("java.util.stream.Stream.mapMulti") convertTo Method(
            "java.util.stream.Stream.mapMulti",
            canMoveLambdaOutsideParentheses = true
        ),
        Method("java.util.stream.Stream.mapMultiToDouble") convertTo Method(
            "java.util.stream.Stream.mapMultiToDouble",
            canMoveLambdaOutsideParentheses = true
        ),
        Method("java.util.stream.Stream.mapMultiToInt") convertTo Method(
            "java.util.stream.Stream.mapMultiToInt",
            canMoveLambdaOutsideParentheses = true
        ),
        Method("java.util.stream.Stream.mapMultiToLong") convertTo Method(
            "java.util.stream.Stream.mapMultiToLong",
            canMoveLambdaOutsideParentheses = true
        ),
        Method("java.util.stream.Stream.mapToDouble") convertTo Method(
            "java.util.stream.Stream.mapToDouble",
            canMoveLambdaOutsideParentheses = true
        ),
        Method("java.util.stream.Stream.mapToInt") convertTo Method(
            "java.util.stream.Stream.mapToInt",
            canMoveLambdaOutsideParentheses = true
        ),
        Method("java.util.stream.Stream.mapToLong") convertTo Method(
            "java.util.stream.Stream.mapToLong",
            canMoveLambdaOutsideParentheses = true
        ),
        Method("java.util.stream.Stream.noneMatch") convertTo Method(
            "java.util.stream.Stream.noneMatch",
            canMoveLambdaOutsideParentheses = true
        ),
        Method("java.util.stream.Stream.peek") convertTo Method("java.util.stream.Stream.peek", canMoveLambdaOutsideParentheses = true),
        Method("java.util.stream.Stream.reduce") convertTo Method("java.util.stream.Stream.reduce", canMoveLambdaOutsideParentheses = true),
        Method("java.util.stream.Stream.sorted") convertTo Method("java.util.stream.Stream.sorted", canMoveLambdaOutsideParentheses = true),
        Method("java.util.stream.Stream.takeWhile") convertTo Method(
            "java.util.stream.Stream.takeWhile",
            canMoveLambdaOutsideParentheses = true
        ),
        Method("java.util.stream.Stream.toArray") convertTo Method(
            "java.util.stream.Stream.toArray",
            canMoveLambdaOutsideParentheses = true
        ),
    )

    private val enumConversions: List<Conversion> = listOf(
        Method("java.lang.Enum.name") convertTo Field("kotlin.Enum.name"),
        Method("java.lang.Enum.ordinal") convertTo Field("kotlin.Enum.ordinal"),

        Method("java.lang.Enum.valueOf") convertTo CustomExpression { expression ->
            val arguments = (expression as JKCallExpression).arguments.arguments
            val classLiteral = arguments[0]::value.detached() as JKClassLiteralExpression
            val enumEntryName = arguments[1]::value.detached()
            val typeElement = classLiteral::classType.detached()
            JKCallExpressionImpl(
                symbolProvider.provideMethodSymbol("kotlin.enumValueOf"),
                JKArgumentList(enumEntryName),
                JKTypeArgumentList(typeElement),
                typeElement.type
            )
        }
                withReplaceType REPLACE_WITH_QUALIFIER
                withByArgumentsFilter { it.size == 2 && it.first() is JKClassLiteralExpression },
    )

    private val throwableConversions: List<Conversion> = listOf(
        Method("java.lang.Throwable.getCause") convertTo Field("kotlin.Throwable.cause"),
        Method("java.lang.Throwable.getMessage") convertTo Field("kotlin.Throwable.message"),
    )

    private val stringConversions: List<Conversion> = listOf(
        Method("java.lang.CharSequence.length") convertTo Field("kotlin.String.length"),
        Method("java.lang.CharSequence.charAt") convertTo Method("kotlin.String.get"),
        Method("java.lang.String.strip") convertTo Method("kotlin.text.trim") withByArgumentsFilter { it.isEmpty() },
        Method("java.lang.String.stripLeading") convertTo Method("kotlin.text.trimStart") withByArgumentsFilter { it.isEmpty() },
        Method("java.lang.String.stripTrailing") convertTo Method("kotlin.text.trimEnd") withByArgumentsFilter { it.isEmpty() },
        Method("java.lang.String.formatted") convertTo Method("kotlin.text.format"),

        Method("java.lang.String.indexOf")
                convertTo Method("kotlin.text.indexOf", parameterTypesFqNames = listOf("kotlin.String", "kotlin.Int", "kotlin.Boolean"))
                withByArgumentsFilter { it.firstOrNull()?.calculateType(typeFactory)?.isStringType() == true },
        Method("java.lang.String.indexOf")
                convertTo Method("kotlin.text.indexOf", parameterTypesFqNames = listOf("kotlin.Char", "kotlin.Int", "kotlin.Boolean"))
                withByArgumentsFilter { it.firstOrNull()?.calculateType(typeFactory)?.isStringType() == false },

        Method("java.lang.String.lastIndexOf")
                convertTo Method("kotlin.text.lastIndexOf", parameterTypesFqNames = listOf("kotlin.String", "kotlin.Int", "kotlin.Boolean"))
                withByArgumentsFilter { it.firstOrNull()?.calculateType(typeFactory)?.isStringType() == true },
        Method("java.lang.String.lastIndexOf")
                convertTo Method("kotlin.text.lastIndexOf", parameterTypesFqNames = listOf("kotlin.Char", "kotlin.Int", "kotlin.Boolean"))
                withByArgumentsFilter { it.firstOrNull()?.calculateType(typeFactory)?.isStringType() == false },

        Method("java.lang.String.getBytes") convertTo Method("kotlin.text.toByteArray")
                withByArgumentsFilter { it.singleOrNull()?.calculateType(typeFactory)?.isStringType() == true }
                withArgumentsProvider { arguments ->
            val argument = arguments.arguments.single()::value.detached()
            val call = JKCallExpressionImpl(
                symbolProvider.provideMethodSymbol("kotlin.text.charset"),
                JKArgumentList(argument)
            )
            JKArgumentList(call)
        },
        Method("java.lang.String.getBytes") convertTo Method("kotlin.text.toByteArray"),
        Method("java.lang.String.valueOf") convertTo ExtensionMethod("kotlin.Any.toString") withReplaceType REPLACE_WITH_QUALIFIER
                withByArgumentsFilter { it.isNotEmpty() && it.first().calculateType(typeFactory)?.isArrayType() == false },

        Method("java.lang.String.getChars") convertTo Method(
            "kotlin.text.toCharArray",
            parameterTypesFqNames = listOf("kotlin.CharArray", "kotlin.Int", "kotlin.Int", "kotlin.Int")
        )
                withByArgumentsFilter { it.size == 4 }
                withArgumentsProvider { argumentList ->
            val srcBeginArgument = argumentList.arguments[0]::value.detached()
            val srcEndArgument = argumentList.arguments[1]::value.detached()
            val dstArgument = argumentList.arguments[2]::value.detached()
            val dstBeginArgument = argumentList.arguments[3]::value.detached()
            JKArgumentList(dstArgument, dstBeginArgument, srcBeginArgument, srcEndArgument)
        },
        Method("java.lang.String.valueOf") convertTo Method("kotlin.String") withReplaceType REPLACE_WITH_QUALIFIER
                withByArgumentsFilter { it.isNotEmpty() && it.first().calculateType(typeFactory)?.isArrayType() == true },
        Method("java.lang.String.copyValueOf") convertTo Method("kotlin.String") withReplaceType REPLACE_WITH_QUALIFIER
                withByArgumentsFilter { it.isNotEmpty() && it.first().calculateType(typeFactory)?.isArrayType() == true },

        Method("java.lang.String.replaceAll")
                convertTo Method("kotlin.text.replace", parameterTypesFqNames = listOf("kotlin.text.Regex", "kotlin.String"))
                withArgumentsProvider ::convertFirstArgumentToRegex,

        Method("java.lang.String.replaceFirst")
                convertTo Method("kotlin.text.replaceFirst", parameterTypesFqNames = listOf("kotlin.text.Regex", "kotlin.String"))
                withArgumentsProvider ::convertFirstArgumentToRegex,

        Method("java.lang.String.equalsIgnoreCase")
                convertTo Method("kotlin.text.equals", parameterTypesFqNames = listOf("kotlin.String", "kotlin.Boolean"))
                withArgumentsProvider { arguments ->
            JKArgumentList(
                arguments::arguments.detached() + JKNamedArgument(
                    JKLiteralExpression("true", JKLiteralExpression.LiteralType.BOOLEAN),
                    JKNameIdentifier("ignoreCase")
                )
            )
        },

        Method("java.lang.String.toUpperCase") convertTo Method("kotlin.text.uppercase") sinceKotlin ApiVersion.KOTLIN_1_5
                withArgumentsProvider ::stringConversionArgumentsProvider,
        Method("java.lang.String.toLowerCase") convertTo Method("kotlin.text.lowercase") sinceKotlin ApiVersion.KOTLIN_1_5
                withArgumentsProvider ::stringConversionArgumentsProvider,
        Method("java.lang.String.compareToIgnoreCase") convertTo Method("kotlin.text.compareTo") withArgumentsProvider { arguments ->
            JKArgumentList(
                arguments::arguments.detached() + JKNamedArgument(
                    JKLiteralExpression("true", JKLiteralExpression.LiteralType.BOOLEAN),
                    JKNameIdentifier("ignoreCase")
                )
            )
        },
        Method("java.lang.String.matches") convertTo Method("kotlin.text.matches") withArgumentsProvider ::convertFirstArgumentToRegex,
        Method("java.lang.String.regionMatches") convertTo Method("kotlin.text.regionMatches") withByArgumentsFilter { it.size == 5 }
                withArgumentsProvider { arguments ->
            val detachedArguments = arguments::arguments.detached()
            JKArgumentList(
                detachedArguments.drop(1) + JKNamedArgument(
                    detachedArguments.first()::value.detached().also {
                        it.clearFormatting()
                    },
                    JKNameIdentifier("ignoreCase")
                )
            )
        },

        Method("java.lang.String.concat") convertTo CustomExpression { expression ->
            if (expression !is JKCallExpression) error("Expression should be JKCallExpression")
            val parent = expression.parent as JKQualifiedExpression
            val firstArgument = parent::receiver.detached()
            val secondArgument = expression.arguments.arguments.first()::value.detached()

            // Drop the line break to avoid awkward formatting of binary expression with operator on next line
            firstArgument.lineBreaksAfter = 0

            JKBinaryExpression(
                firstArgument,
                secondArgument,
                JKKtOperatorImpl(JKOperatorToken.PLUS, typeFactory.types.string)
            ).parenthesize().withFormattingFrom(parent)
        } withReplaceType REPLACE_WITH_QUALIFIER,

        // We request the `split` function with the exact signature `split(regex: Regex, limit: Int = 0)`
        // (see `JKSymbolProvider.provideMethodSymbolWithExactSignature`).
        // Otherwise, `JKSymbolProvider` might choose a `split` overload with different parameters
        // and `ImplicitCastsConversion` downstream will try to insert a nonsensical cast
        // of the `limit` argument to Boolean.
        Method("java.lang.String.split") convertTo Method(
            "kotlin.text.split",
            listOf("kotlin.text.Regex", "kotlin.Int")
        ) andAfter { expression ->
            val arguments = ((expression as JKQualifiedExpression).selector as JKCallExpression).arguments
            val patternArgument = arguments.arguments.first()::value.detached().callOn(
                symbolProvider.provideMethodSymbol("kotlin.text.toRegex")
            )
            val limit: Int? = if (arguments.arguments.size == 2) {
                arguments.arguments.last().value.asLiteralTextWithPrefix()?.toIntOrNull()
            } else {
                0
            }

            arguments.arguments = when {
                limit == null -> {
                    // limit is not a constant, need to make it non-negative
                    val limitArgument = arguments.arguments.last()::value.detached().callOn(
                        symbolProvider.provideMethodSymbol("kotlin.ranges.coerceAtLeast"),
                        listOf(JKLiteralExpression("0", INT)),
                        expressionType = typeFactory.types.int
                    )
                    listOf(JKArgumentImpl(patternArgument), JKArgumentImpl(limitArgument))
                }

                limit <= 0 -> {
                    // negative: same behavior as split(regex) in Kotlin
                    // zero or absent limit: cases are equivalent in Kotlin
                    listOf(JKArgumentImpl(patternArgument))
                }

                else -> {
                    // positive: same behavior as split(regex, limit) in Kotlin
                    val limitArgument = arguments.arguments.last()::value.detached()
                    listOf(
                        JKArgumentImpl(patternArgument),
                        JKNamedArgument(limitArgument, JKNameIdentifier("limit"))
                    )
                }
            }

            return@andAfter if (limit == 0) {
                // zero or absent limit: discard trailing empty strings to match Java behavior
                expression.callOn(
                    symbolProvider.provideMethodSymbol("kotlin.collections.dropLastWhile"),
                    listOf(
                        JKLambdaExpression(
                            JKKtItExpression(typeFactory.types.string).callOn(
                                symbolProvider.provideMethodSymbol("kotlin.text.isEmpty"),
                                expressionType = typeFactory.types.boolean
                            ).asStatement()
                        )
                    ),
                    canMoveLambdaOutsideParentheses = true
                )
            } else {
                expression
            }.castToTypedArray()
        },

        Method("java.lang.String.trim") convertTo Method("kotlin.text.trim", canMoveLambdaOutsideParentheses = true) withArgumentsProvider {
            JKArgumentList(
                JKLambdaExpression(
                    JKExpressionStatement(
                        JKBinaryExpression(
                            //TODO replace with `it` parameter
                            JKFieldAccessExpression(
                                JKUnresolvedField(
                                    StandardNames.IMPLICIT_LAMBDA_PARAMETER_NAME.identifier,
                                    typeFactory
                                )
                            ),
                            JKLiteralExpression("' '", JKLiteralExpression.LiteralType.CHAR),
                            JKKtOperatorImpl(JKOperatorToken.LTEQ, typeFactory.types.boolean)
                        )
                    )
                )
            )
        },
        Method("java.lang.String.format") convertTo CustomExpression { expression ->
            JKClassAccessExpression(symbolProvider.provideClassSymbol(StandardNames.FqNames.string))
                .callOn(
                    symbolProvider.provideMethodSymbol("kotlin.text.String.format"),
                    (expression as JKCallExpression).arguments::arguments.detached()
                )
        } withReplaceType REPLACE_WITH_QUALIFIER,

        Method("java.lang.String.lines") convertTo CustomExpression { expression ->
            if (expression !is JKCallExpression) error("Expression should be JKCallExpression")
            val parent = expression.parent as JKQualifiedExpression

            parent::receiver.detached()
                .callOn(symbolProvider.provideMethodSymbol("kotlin.text.lineSequence"))
                .callOn(symbolProvider.provideMethodSymbol("kotlin.streams.asStream"))
                .withFormattingFrom(parent)
        } withReplaceType REPLACE_WITH_QUALIFIER,

        // It is the constructor of "kotlin.String" and not "java.lang.String" because
        // java.lang.String was already converted to kotlin.String in a previous TypeMappingConversion
        NewExpression("kotlin.String") convertTo CustomExpression { newExpression ->
            if (newExpression !is JKNewExpression) throw IllegalStateException()

            fun stringFactoryFunctionCall(newArguments: List<JKArgument> = newExpression.arguments::arguments.detached()) =
                JKCallExpressionImpl(symbolProvider.provideMethodSymbol("kotlin.text.String"), JKArgumentList(newArguments))

            val arguments = newExpression.arguments.arguments
            return@CustomExpression when (arguments.size) {
                // `new String()` is the same as a literal empty string ""
                0 -> JKLiteralExpression("\"\"", type = STRING)

                1 -> {
                    val first = arguments.first().value
                    if (first.calculateType(typeFactory)?.isStringType() == true) {
                        first.detach(arguments.first())
                        if (first is JKLiteralExpression) {
                            // `new String("str")` is the same a literal string "str"
                            first
                        } else {
                            // Explicit String copy constructor call may be needed to optimize memory consumption
                            // See https://stackoverflow.com/a/1803312/992380
                            JKTypeCastExpression(
                                JKNewExpression(symbolProvider.provideClassSymbol("java.lang.String"), JKArgumentList(first)),
                                JKTypeElement(typeFactory.types.string)
                            ).parenthesize()
                        }
                    } else {
                        stringFactoryFunctionCall()
                    }
                }

                else -> {
                    val last = arguments.last().value
                    if ((arguments.size == 2 || arguments.size == 4) && last.calculateType(typeFactory)?.isStringType() == true) {
                        // the last argument is a charset in a string form, we need to convert it to a Charset object
                        val detachedArguments = newExpression.arguments::arguments.detached()
                        last.detach(arguments.last())
                        val charsetCall = JKCallExpressionImpl(
                            symbolProvider.provideMethodSymbol("kotlin.text.charset"),
                            JKArgumentList(last)
                        )
                        val newArguments = detachedArguments.dropLast(1) + listOf(JKArgumentImpl(charsetCall))
                        stringFactoryFunctionCall(newArguments)
                    } else {
                        stringFactoryFunctionCall()
                    }
                }
            }
        },
    )

    private val arrayConversions: List<Conversion> = listOf(
        Method("java.util.Arrays.copyOf") convertTo ExtensionMethod("kotlin.collections.copyOf") withReplaceType REPLACE_WITH_QUALIFIER
                withByArgumentsFilter { it.size == 2 },
        Method("java.util.Arrays.equals") convertTo ExtensionMethod("kotlin.collections.contentEquals") withReplaceType REPLACE_WITH_QUALIFIER
                withByArgumentsFilter { it.size == 2 },
        Method("java.util.Arrays.deepEquals") convertTo ExtensionMethod("kotlin.collections.contentDeepEquals") withReplaceType REPLACE_WITH_QUALIFIER
                withByArgumentsFilter { it.size == 2 },
        Method("java.util.Arrays.hashCode") convertTo ExtensionMethod("kotlin.collections.contentHashCode") withReplaceType REPLACE_WITH_QUALIFIER
                withByArgumentsFilter { it.size == 1 },
        Method("java.util.Arrays.deepHashCode") convertTo ExtensionMethod("kotlin.collections.contentDeepHashCode") withReplaceType REPLACE_WITH_QUALIFIER
                withByArgumentsFilter { it.size == 1 },
        Method("java.util.Arrays.toString") convertTo ExtensionMethod("kotlin.collections.contentToString") withReplaceType REPLACE_WITH_QUALIFIER
                withByArgumentsFilter { it.size == 1 },
        Method("java.util.Arrays.deepToString") convertTo ExtensionMethod("kotlin.collections.contentDeepToString") withReplaceType REPLACE_WITH_QUALIFIER
                withByArgumentsFilter { it.size == 1 },
        *(Method("java.util.Arrays.asList") convertTo Method("kotlin.collections.mutableListOf") withReplaceType REPLACE_WITH_QUALIFIER
                withByArgumentsFilter ::asListFilter).orReadOnly("kotlin.collections.listOf"),
    )

    private val printlnConversions: List<Conversion> = listOf(
        Method("java.io.PrintStream.println") convertTo Method("kotlin.io.println") withReplaceType REPLACE_WITH_QUALIFIER withFilter ::isSystemOutCall,
        Method("java.io.PrintStream.print") convertTo Method("kotlin.io.print") withReplaceType REPLACE_WITH_QUALIFIER withFilter ::isSystemOutCall
    )

    private val mathConversions: List<Conversion> = listOf(
        Method("java.lang.Math.abs")
                convertTo Method("kotlin.math.abs", parameterTypesFqNames = listOf("kotlin.Int"))
                withByArgumentsFilter {
            val type = it.firstOrNull()?.calculateType(typeFactory)?.asPrimitiveType() ?: return@withByArgumentsFilter false
            type.isInt() || type.isShort() || type.isByte()
        }
                withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Math.abs")
                convertTo Method("kotlin.math.abs", parameterTypesFqNames = listOf("kotlin.Long"))
                withByArgumentsFilter { it.firstOrNull()?.calculateType(typeFactory)?.asPrimitiveType()?.isLong() == true }
                withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Math.abs")
                convertTo Method("kotlin.math.abs", parameterTypesFqNames = listOf("kotlin.Float"))
                withByArgumentsFilter { it.firstOrNull()?.calculateType(typeFactory)?.asPrimitiveType()?.isFloat() == true }
                withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Math.abs")
                convertTo Method("kotlin.math.abs", parameterTypesFqNames = listOf("kotlin.Double"))
                withByArgumentsFilter { it.firstOrNull()?.calculateType(typeFactory)?.asPrimitiveType()?.isDouble() == true }
                withReplaceType REPLACE_WITH_QUALIFIER,

        Method("java.lang.Math.acos") convertTo Method("kotlin.math.acos") withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Math.asin") convertTo Method("kotlin.math.asin") withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Math.atan") convertTo Method("kotlin.math.atan") withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Math.atan2") convertTo Method("kotlin.math.atan2") withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Math.cbrt") convertTo Method("kotlin.math.cbrt") withReplaceType REPLACE_WITH_QUALIFIER sinceKotlin KOTLIN_1_8,
        Method("java.lang.Math.ceil") convertTo Method("kotlin.math.ceil") withReplaceType REPLACE_WITH_QUALIFIER,

        Method("java.lang.Math.copySign")
                convertTo ExtensionMethod("kotlin.math.withSign", parameterTypesFqNames = listOf("kotlin.Float"))
                withByArgumentsFilter { arguments ->
            val types = getTwoPrimitiveArgumentTypes(arguments) ?: return@withByArgumentsFilter false
            types.none { it.isDouble() }
        }
                withReplaceType REPLACE_WITH_QUALIFIER,

        Method("java.lang.Math.copySign")
                convertTo ExtensionMethod("kotlin.math.withSign", parameterTypesFqNames = listOf("kotlin.Double"))
                withByArgumentsFilter { arguments ->
            val types = getTwoPrimitiveArgumentTypes(arguments) ?: return@withByArgumentsFilter false
            types.any { it.isDouble() }
        }
                withReplaceType REPLACE_WITH_QUALIFIER,

        Method("java.lang.Math.cos") convertTo Method("kotlin.math.cos") withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Math.cosh") convertTo Method("kotlin.math.cosh") withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Math.exp") convertTo Method("kotlin.math.exp") withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Math.expm1") convertTo Method("kotlin.math.expm1") withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Math.floor") convertTo Method("kotlin.math.floor") withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Math.hypot") convertTo Method("kotlin.math.hypot") withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Math.IEEEremainder") convertTo ExtensionMethod("kotlin.math.IEEErem") withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Math.log") convertTo Method("kotlin.math.ln") withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Math.log1p") convertTo Method("kotlin.math.ln1p") withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Math.log10") convertTo Method("kotlin.math.log10") withReplaceType REPLACE_WITH_QUALIFIER,

        Method("java.lang.Math.max") convertTo Method("kotlin.math.max", parameterTypesFqNames = listOf("kotlin.Int", "kotlin.Int"))
                withByArgumentsFilter { arguments ->
            val types = getTwoPrimitiveArgumentTypes(arguments) ?: return@withByArgumentsFilter false
            types.none { it.isLong() || it.isFloatingPoint() }
        }
                withReplaceType REPLACE_WITH_QUALIFIER,

        Method("java.lang.Math.max") convertTo Method("kotlin.math.max", parameterTypesFqNames = listOf("kotlin.Long", "kotlin.Long"))
                withByArgumentsFilter { arguments ->
            val types = getTwoPrimitiveArgumentTypes(arguments) ?: return@withByArgumentsFilter false
            types.any { it.isLong() } && types.none { it.isFloatingPoint() }
        }
                withReplaceType REPLACE_WITH_QUALIFIER,

        Method("java.lang.Math.max") convertTo Method("kotlin.math.max", parameterTypesFqNames = listOf("kotlin.Float", "kotlin.Float"))
                withByArgumentsFilter { arguments ->
            val types = getTwoPrimitiveArgumentTypes(arguments) ?: return@withByArgumentsFilter false
            types.any { it.isFloat() } && types.none { it.isDouble() }
        }
                withReplaceType REPLACE_WITH_QUALIFIER,

        Method("java.lang.Math.max") convertTo Method("kotlin.math.max", parameterTypesFqNames = listOf("kotlin.Double", "kotlin.Double"))
                withByArgumentsFilter { arguments ->
            val types = getTwoPrimitiveArgumentTypes(arguments) ?: return@withByArgumentsFilter false
            types.any { it.isDouble() }
        }
                withReplaceType REPLACE_WITH_QUALIFIER,

        Method("java.lang.Math.min") convertTo Method("kotlin.math.min", parameterTypesFqNames = listOf("kotlin.Int", "kotlin.Int"))
                withByArgumentsFilter { arguments ->
            val types = getTwoPrimitiveArgumentTypes(arguments) ?: return@withByArgumentsFilter false
            types.none { it.isLong() || it.isFloatingPoint() }
        }
                withReplaceType REPLACE_WITH_QUALIFIER,

        Method("java.lang.Math.min") convertTo Method("kotlin.math.min", parameterTypesFqNames = listOf("kotlin.Long", "kotlin.Long"))
                withByArgumentsFilter { arguments ->
            val types = getTwoPrimitiveArgumentTypes(arguments) ?: return@withByArgumentsFilter false
            types.any { it.isLong() } && types.none { it.isFloatingPoint() }
        }
                withReplaceType REPLACE_WITH_QUALIFIER,

        Method("java.lang.Math.min") convertTo Method("kotlin.math.min", parameterTypesFqNames = listOf("kotlin.Float", "kotlin.Float"))
                withByArgumentsFilter { arguments ->
            val types = getTwoPrimitiveArgumentTypes(arguments) ?: return@withByArgumentsFilter false
            types.any { it.isFloat() } && types.none { it.isDouble() }
        }
                withReplaceType REPLACE_WITH_QUALIFIER,

        Method("java.lang.Math.min") convertTo Method("kotlin.math.min", parameterTypesFqNames = listOf("kotlin.Double", "kotlin.Double"))
                withByArgumentsFilter { arguments ->
            val types = getTwoPrimitiveArgumentTypes(arguments) ?: return@withByArgumentsFilter false
            types.any { it.isDouble() }
        }
                withReplaceType REPLACE_WITH_QUALIFIER,

        Method("java.lang.Math.nextDown") convertTo ExtensionMethod("kotlin.math.nextDown") withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Math.nextUp") convertTo ExtensionMethod("kotlin.math.nextUp") withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Math.pow") convertTo ExtensionMethod("kotlin.math.pow") withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Math.rint") convertTo Method("kotlin.math.round") withReplaceType REPLACE_WITH_QUALIFIER,

        Method("java.lang.Math.signum")
                convertTo Method("kotlin.math.sign", parameterTypesFqNames = listOf("kotlin.Float"))
                withByArgumentsFilter { it.firstOrNull()?.calculateType(typeFactory)?.asPrimitiveType()?.isDouble() == false }
                withReplaceType REPLACE_WITH_QUALIFIER,

        Method("java.lang.Math.signum")
                convertTo Method("kotlin.math.sign", parameterTypesFqNames = listOf("kotlin.Double"))
                withByArgumentsFilter { it.firstOrNull()?.calculateType(typeFactory)?.asPrimitiveType()?.isDouble() == true }
                withReplaceType REPLACE_WITH_QUALIFIER,

        Method("java.lang.Math.sin") convertTo Method("kotlin.math.sin") withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Math.sinh") convertTo Method("kotlin.math.sinh") withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Math.sqrt") convertTo Method("kotlin.math.sqrt") withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Math.tan") convertTo Method("kotlin.math.tan") withReplaceType REPLACE_WITH_QUALIFIER,
        Method("java.lang.Math.tanh") convertTo Method("kotlin.math.tanh") withReplaceType REPLACE_WITH_QUALIFIER,
    )

    private fun getTwoPrimitiveArgumentTypes(arguments: List<JKExpression>): List<JKJavaPrimitiveType>? {
        if (arguments.size != 2) return null
        val firstType = arguments[0].calculateType(typeFactory)?.asPrimitiveType() ?: return null
        val secondType = arguments[1].calculateType(typeFactory)?.asPrimitiveType() ?: return null
        return listOf(firstType, secondType)
    }

    private fun primitiveToStringWithRadix(): CustomExpression = CustomExpression { expression ->
        val arguments = (expression as JKCallExpression).arguments::arguments.detached()
        val receiver = arguments[0]::value.detached()
        val radix = arguments[1]::value.detached()

        val newRadix = if (radix is JKLiteralExpression) {
            val radixValue = radix.literal.toInt().coerceIn(2, 36)
            JKLiteralExpression(radixValue.toString(), INT)
        } else {
            radix.callOn(
                symbolProvider.provideMethodSymbol("kotlin.ranges.coerceIn"),
                listOf(JKLiteralExpression("2", INT), JKLiteralExpression("36", INT)),
                expressionType = typeFactory.types.int
            )
        }
        val newArguments = listOf(JKArgumentImpl(newRadix))
        receiver.callOn(symbolProvider.provideMethodSymbol("kotlin.text.toString"), newArguments, expressionType = typeFactory.types.string)
            .withFormattingFrom(expression)
    }

    private fun primitiveToStringWithRadixArgumentsFilter(arguments: List<JKExpression>): Boolean {
        if (arguments.size != 2) return false
        val radix = arguments[1]
        if (radix !is JKLiteralExpression) return true
        return radix.literal.toIntOrNull() != null
    }

    private fun castReceiverToJavaLangObject(): CustomExpression = CustomExpression { expr ->
        val parent = expr.parent ?: return@CustomExpression expr
        val (receiver, selector) = if (parent is JKQualifiedExpression) {
            parent.receiver.detach(parent)
            parent.selector.detach(parent)
            parent.receiver to parent.selector
        } else {
            JKThisExpression(JKLabelEmpty()) to expr.copyTreeAndDetach()
        }

        val objectTypeElement = JKTypeElement(JKClassType(symbolProvider.provideClassSymbol("java.lang.Object"), nullability = NotNull))
        val existingCast = (receiver as? JKParenthesizedExpression)?.expression as? JKTypeCastExpression

        return@CustomExpression if ((existingCast?.type?.type as? JKClassType)?.classReference?.fqName == "kotlin.Any") {
            // If we already have a cast to Any, replace "Any" with "Object" and don't produce a double cast
            existingCast.type = objectTypeElement
            JKQualifiedExpression(receiver, selector)
        } else {
            val cast = JKTypeCastExpression(receiver, objectTypeElement).parenthesize()
            JKQualifiedExpression(cast, selector)
        }
    }

    private fun filterReceiverCastToJavaLangObject(expr: JKExpression): Boolean {
        val parent = expr.parent as? JKQualifiedExpression ?: return true
        val receiver = parent.receiver as? JKParenthesizedExpression ?: return true
        val cast = receiver.expression as? JKTypeCastExpression ?: return true
        return (cast.type.type as? JKClassType)?.classReference?.fqName != "java.lang.Object"
    }

    private fun valueOfReplacement(): CustomExpression = CustomExpression { expression ->
        val arguments = (expression as JKCallExpression).arguments
        if (arguments.arguments.isEmpty()) return@CustomExpression expression
        val detachedArguments = arguments::arguments.detached()

        val firstArgument = detachedArguments[0]::value.detached()
        // Extract simple name of numeric class (for example, "Short" from "java.lang.Short.valueOf")
        val typeName = expression.identifier.fqName.split(".").dropLast(1).lastOrNull()?.let {
            if (it == "Integer") "Int" else it
        }
        val result = if (firstArgument.calculateType(typeFactory)?.isStringType() == true) {
            firstArgument.callOn(
                symbolProvider.provideMethodSymbol("kotlin.text.String.to$typeName"),
                detachedArguments.drop(1)
            )
        } else {
            // this is a call like `Short.valueOf(short)`, which can be converted to just `short`
            firstArgument
        }

        result.withFormattingFrom(expression)
    }

    private fun convertFirstArgumentToRegex(arguments: JKArgumentList): JKArgumentList {
        val detachedArguments = arguments::arguments.detached()
        val first =
            detachedArguments.first()::value.detached().callOn(
                symbolProvider.provideMethodSymbol("kotlin.text.toRegex")
            )
        return JKArgumentList(listOf(JKArgumentImpl(first)) + detachedArguments.drop(1))
    }

    private fun JKExpression.callOn(
        symbol: JKMethodSymbol,
        arguments: List<JKArgument> = emptyList(),
        expressionType: JKType? = null
    ) = JKQualifiedExpression(
        this.parenthesizeIfCompoundExpression(),
        JKCallExpressionImpl(symbol, JKArgumentList(arguments), JKTypeArgumentList(), expressionType),
        expressionType
    )

    private fun isSystemOutCall(expression: JKExpression): Boolean =
        (expression.parent as? JKQualifiedExpression)
            ?.receiver
            ?.let { receiver ->
                when (receiver) {
                    is JKFieldAccessExpression -> receiver
                    is JKQualifiedExpression -> receiver.selector as? JKFieldAccessExpression
                    else -> null
                }
            }?.identifier
            ?.deepestFqName() == "java.lang.System.out"

    private fun JKExpression.castToTypedArray(): JKQualifiedExpression =
        callOn(symbolProvider.provideMethodSymbol("kotlin.collections.toTypedArray"))

    private fun stringConversionArgumentsProvider(arguments: JKArgumentList): JKArgumentList {
        if (arguments.arguments.isEmpty()) {
            return JKArgumentList(
                JKArgumentImpl(
                    JKClassAccessExpression(symbolProvider.provideClassSymbol("java.util.Locale")).callOn(
                        symbolProvider.provideMethodSymbol("java.util.Locale.getDefault")
                    )
                )
            )
        }

        val singleArgument = arguments.arguments.singleOrNull() ?: return arguments
        val expression = (singleArgument.value as? JKQualifiedExpression) ?: return arguments

        if (expression.selector.identifier?.fqName in neutralLocaleFQNames) return JKArgumentList()
        return arguments
    }

    @Suppress("UNCHECKED_CAST")
    private fun listOfFilter(arguments: List<JKExpression>): Boolean =
        arguments.containsOnlyLiterals() && !(arguments as List<JKLiteralExpression>).containsNull()

    @Suppress("UNCHECKED_CAST")
    private fun asListFilter(arguments: List<JKExpression>): Boolean =
        arguments.containsOnlyLiterals() &&
                (arguments.size > 1 || !(arguments as List<JKLiteralExpression>).containsNull())

    @Suppress("UNCHECKED_CAST")
    private fun setOfFilter(arguments: List<JKExpression>): Boolean =
        arguments.containsOnlyLiterals() &&
                (arguments as List<JKLiteralExpression>).containsOnlyUnique()
                && !arguments.containsNull()

    private fun List<JKExpression>.containsOnlyLiterals(): Boolean =
        all { it is JKLiteralExpression }

    private fun List<JKLiteralExpression>.containsOnlyUnique(): Boolean =
        size == distinctBy { it.literal }.size

    private fun List<JKLiteralExpression>.containsNull(): Boolean =
        any { it.isNull() }

    private fun Conversion.orReadOnly(readOnlyFqName: String): Array<Conversion> =
        arrayOf(copy(to = Method(readOnlyFqName), filter = ::isReadOnlyResult), this)

    private fun isReadOnlyResult(expression: JKExpression): Boolean {
        val call = (expression.parent as? JKQualifiedExpression)?.psi ?: expression.psi ?: return false
        return call in typeFactory.typeInferenceInfo?.readOnlyCalls.orEmpty()
    }

    private fun setOfFqName(): String =
        "kotlin.collections.mutableSetOf"

    private fun listOfFqName(): String =
        "kotlin.collections.mutableListOf"

    private fun emptyListFqName(): String =
        "kotlin.collections.mutableListOf"

    private fun emptySetFqName(): String =
        "kotlin.collections.mutableSetOf"

    private fun emptyMapFqName(): String =
        "kotlin.collections.mutableMapOf"
}
