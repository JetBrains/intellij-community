// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.parameterInfo

import com.intellij.lang.documentation.QuickDocHighlightingHelper
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.KaSpiExtensionPoint
import org.jetbrains.kotlin.analysis.api.rendering.KaPiece
import org.jetbrains.kotlin.analysis.api.rendering.KaRenderer
import org.jetbrains.kotlin.analysis.api.rendering.KaRenderingOutput
import org.jetbrains.kotlin.analysis.api.rendering.KaTextAttribute
import org.jetbrains.kotlin.analysis.api.rendering.render
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeAliasSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeParameterSymbol
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.idea.highlighter.KotlinHighlightingColors
import org.jetbrains.kotlin.idea.util.withShortNames

/**
 * Builds the HTML of the colored parameter info, with the colors of the Kotlin editor.
 */
internal object KotlinParameterInfoHtml {
    /** Returns [text], escaped and colored with [key]. */
    fun styled(text: String, key: TextAttributesKey): String =
        QuickDocHighlightingHelper.getStyledFragment(StringUtil.escapeXmlEntities(text), key)

    /** Returns [text], escaped. */
    fun plain(text: String): String = StringUtil.escapeXmlEntities(text)

    /** Returns the Kotlin [code], escaped and colored by the lexer. */
    fun code(project: Project, code: String): String =
        QuickDocHighlightingHelper.getStyledCodeFragment(project, KotlinLanguage.INSTANCE, code)

    /** Returns [type] with short names, escaped and colored. */
    context(_: KaSession)
    fun type(type: KaType): String {
        val output = HtmlRenderingOutput()
        KaRenderer.withShortNames.render(type, output)
        return output.toString()
    }
}

/**
 * Converts the output of a [KaRenderer] to HTML spans with the colors of the Kotlin editor.
 * The parameter info needs no links, so the output has none.
 */
private class HtmlRenderingOutput : KaRenderingOutput {
    private val html = StringBuilder()
    private val pieces = ArrayDeque<KaPiece<*>>()
    private var lastCharacter: Char? = null
    private var pendingSpace = false

    @KaSpiExtensionPoint
    override fun enter(piece: KaPiece<*>) {
        pieces.addLast(piece)
    }

    @KaSpiExtensionPoint
    override fun leave(piece: KaPiece<*>) {
        check(pieces.removeLast() == piece)
    }

    override fun append(text: String, attributes: Set<KaTextAttribute>): KaRenderingOutput {
        if (text.isEmpty()) return this
        if (pendingSpace) html.append(' ')
        pendingSpace = false
        lastCharacter = text.last()

        val symbol = attributes.firstNotNullOfOrNull { (it as? KaTextAttribute.Symbol)?.symbol }
        val key = when {
            KaTextAttribute.Keyword in attributes -> KotlinHighlightingColors.KEYWORD
            KaTextAttribute.Punctuation in attributes -> punctuationKey(text)
            KaTextAttribute.Identifier in attributes -> identifierKey(symbol)
            else -> null
        }
        html.append(if (key == null) KotlinParameterInfoHtml.plain(text) else KotlinParameterInfoHtml.styled(text, key))
        return this
    }

    private fun punctuationKey(text: String): TextAttributesKey? = when (text) {
        "." -> KotlinHighlightingColors.DOT
        "," -> KotlinHighlightingColors.COMMA
        ":" -> KotlinHighlightingColors.COLON
        "::" -> KotlinHighlightingColors.DOUBLE_COLON
        "->" -> KotlinHighlightingColors.ARROW
        "(", ")", "()" -> KotlinHighlightingColors.PARENTHESIS
        "[", "]", "[]" -> KotlinHighlightingColors.BRACKETS
        "{", "}", "{}" -> KotlinHighlightingColors.BRACES
        "?" -> KotlinHighlightingColors.QUEST
        "!" -> KotlinHighlightingColors.EXCLEXCL
        "@" -> KotlinHighlightingColors.ANNOTATION
        "<", ">", "=", "&", "*", ".." -> KotlinHighlightingColors.OPERATOR_SIGN
        else -> null
    }

    private fun identifierKey(symbol: KaSymbol?): TextAttributesKey? {
        when (pieces.lastOrNull()) {
            KaPiece.ErrorType -> return KotlinHighlightingColors.RESOLVED_TO_ERROR
            KaPiece.FunctionTypeParameter -> return KotlinHighlightingColors.PARAMETER
            KaPiece.ClassName -> if (pieces.getOrNull(pieces.lastIndex - 1) == KaPiece.Annotation) return KotlinHighlightingColors.ANNOTATION
            else -> Unit
        }
        return when (symbol) {
            is KaClassSymbol -> when (symbol.classKind) {
                KaClassKind.CLASS, KaClassKind.ENUM_CLASS, KaClassKind.INTERFACE -> KotlinHighlightingColors.CLASS
                KaClassKind.ANNOTATION_CLASS -> KotlinHighlightingColors.ANNOTATION
                KaClassKind.OBJECT, KaClassKind.COMPANION_OBJECT, KaClassKind.ANONYMOUS_OBJECT -> KotlinHighlightingColors.OBJECT
            }
            is KaTypeParameterSymbol -> KotlinHighlightingColors.TYPE_PARAMETER
            is KaTypeAliasSymbol -> KotlinHighlightingColors.TYPE_ALIAS
            else -> null
        }
    }

    override fun space(): KaRenderingOutput {
        pendingSpace = lastCharacter?.isWhitespace() == false
        return this
    }

    override fun pushIndent(): KaRenderingOutput = this

    override fun popIndent(): KaRenderingOutput = this

    override fun newLine(): KaRenderingOutput {
        html.append(' ')
        lastCharacter = ' '
        pendingSpace = false
        return this
    }

    override fun toString(): String = html.toString()
}
