// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.j2k.postProcessings

import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.editor.asTextRange
import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiComment
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.createSmartPointer
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.KtNodeTypes
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.expressions.expressionType
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.types.KaStandardTypeClassIds
import org.jetbrains.kotlin.analysis.api.types.classId
import org.jetbrains.kotlin.idea.codeinsights.impl.base.buildStringTemplateForBinaryExpression
import org.jetbrains.kotlin.idea.codeinsights.impl.base.isStringPlusExpressionWithoutNewLineInOperands
import org.jetbrains.kotlin.j2k.ConverterContext
import org.jetbrains.kotlin.j2k.FileBasedPostProcessing
import org.jetbrains.kotlin.j2k.PostProcessingApplier
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtEscapeStringTemplateEntry
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.isSingleQuoted

private val scalarTypes = KaStandardTypeClassIds.PRIMITIVES + KaStandardTypeClassIds.STRING

internal class ConvertToStringTemplateProcessing : FileBasedPostProcessing() {
    override fun computeApplier(
        file: KtFile,
        allFiles: List<KtFile>,
        rangeMarker: RangeMarker?,
        converterContext: ConverterContext
    ): PostProcessingApplier {
        val range = if (rangeMarker == null) file.textRange else rangeMarker.asTextRange ?: return Applier(emptyList())
        val candidates = file.collectDescendantsOfType<KtBinaryExpression>(
            canGoInside = { rangeMarker == null || range.intersects(it.textRange) }
        ) { expression ->
            if (expression.operationToken != KtTokens.PLUS || !range.contains(expression.textRange)) return@collectDescendantsOfType false
            val parent = expression.parent as? KtBinaryExpression ?: return@collectDescendantsOfType true
            parent.operationToken != KtTokens.PLUS || parent.left != expression
        }
        if (candidates.isEmpty()) return Applier(emptyList())

        return analyze(file) {
            Applier(candidates.mapNotNull { expression ->
                ProgressManager.checkCanceled()
                val template = expression.buildTemplate() ?: return@mapNotNull null
                Replacement(expression.createSmartPointer(), template)
            })
        }
    }

    /**
     * Converts chains of literals and scalar references. Other operands can depend on the expected type
     * of `plus`, or have a `toString()` with side effects.
     */
    context(_: KaSession)
    private fun KtBinaryExpression.buildTemplate(): KtStringTemplateExpression? {
        if (textContains('\n') || PsiTreeUtil.findChildOfType(this, PsiComment::class.java) != null) return null

        val chain = generateSequence(this) { it.left as? KtBinaryExpression }.toList()
        val operands = listOf(chain.last().left ?: return null) + chain.asReversed().map { it.right ?: return null }
        val references = operands.filterIsInstance<KtNameReferenceExpression>()
        if (references.isEmpty() || references.size == operands.size) return null
        if (!operands.all { it.isLiteralOrReference() }) return null
        if (!chain.all { isStringPlusExpressionWithoutNewLineInOperands(it) }) return null
        if (!references.all { it.expressionType?.classId in scalarTypes }) return null

        val template = buildStringTemplateForBinaryExpression(this)
        val entries = template.entries
        // The renderer can emit a Java form-feed escape, which Kotlin PSI parses but the compiler rejects.
        if (entries.any { it is KtEscapeStringTemplateEntry && it.textMatches("\\f") }) return null
        if (entries.none { it.expression == null }) return null
        if (entries.mapNotNull { it.expression?.text } != references.map { it.text }) return null
        return template.takeUnless { PsiTreeUtil.hasErrorElements(it) }
    }

    private fun KtExpression.isLiteralOrReference(): Boolean = when (this) {
        is KtNameReferenceExpression -> true
        is KtConstantExpression -> node.elementType == KtNodeTypes.CHARACTER_CONSTANT
        is KtStringTemplateExpression -> interpolationPrefix == null && isSingleQuoted() && !hasInterpolation()
        else -> false
    }

    private data class Replacement(
        val expression: SmartPsiElementPointer<KtBinaryExpression>,
        val template: KtStringTemplateExpression
    )

    private class Applier(private val replacements: List<Replacement>) : PostProcessingApplier {
        override fun apply() {
            for ((expression, template) in replacements) {
                expression.element?.replace(template)
            }
        }
    }
}
