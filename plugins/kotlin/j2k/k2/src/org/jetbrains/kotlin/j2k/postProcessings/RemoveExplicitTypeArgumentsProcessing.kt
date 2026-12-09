// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.j2k.postProcessings

import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.editor.asTextRange
import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiComment
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.createSmartPointer
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.idea.codeinsight.utils.RemoveExplicitTypeArgumentsUtils
import org.jetbrains.kotlin.idea.k2.refactoring.util.canRemoveTypeArgumentsPreservingResolution
import org.jetbrains.kotlin.j2k.ConverterContext
import org.jetbrains.kotlin.j2k.FileBasedPostProcessing
import org.jetbrains.kotlin.j2k.PostProcessingApplier
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPropertyAccessor
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtTypeArgumentList
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.getQualifiedExpressionForSelectorOrThis

internal class RemoveExplicitTypeArgumentsProcessing : FileBasedPostProcessing() {
    override fun computeApplier(
        file: KtFile,
        allFiles: List<KtFile>,
        rangeMarker: RangeMarker?,
        converterContext: ConverterContext
    ): PostProcessingApplier {
        val range = if (rangeMarker == null) file.textRange else rangeMarker.asTextRange ?: return Applier(emptyList())
        val candidates = file.collectDescendantsOfType<KtTypeArgumentList>(
            canGoInside = { rangeMarker == null || range.intersects(it.textRange) }
        ) { typeArguments ->
            val call = typeArguments.parent as? KtCallExpression ?: return@collectDescendantsOfType false
            val expression = call.getQualifiedExpressionForSelectorOrThis()
            range.contains(expression.textRange) && call.canCheckIndependently(expression) &&
                    RemoveExplicitTypeArgumentsUtils.isApplicableByPsi(call) &&
                    typeArguments.arguments.none { it.typeReference?.text == "_" } &&
                    PsiTreeUtil.findChildOfType(typeArguments, PsiComment::class.java) == null
        }
        if (candidates.isEmpty()) return Applier(emptyList())

        return analyze(file) {
            Applier(candidates.mapNotNull { typeArguments ->
                ProgressManager.checkCanceled()
                if (canRemoveTypeArgumentsPreservingResolution(typeArguments)) typeArguments.createSmartPointer() else null
            })
        }
    }

    /**
     * Limits edits to independent calls. A nested call or a lambda can depend on
     * an expected type supplied by the type arguments of an outer call.
     */
    private fun KtCallExpression.canCheckIndependently(expression: KtExpression): Boolean {
        if (expression is KtQualifiedExpression) {
            val receiver = expression.receiverExpression
            if (receiver !is KtNameReferenceExpression && receiver !is KtThisExpression) return false
        }
        if (lambdaArguments.isNotEmpty() || valueArguments.any { !it.getArgumentExpression().isSimpleArgument() }) return false
        val block = when (val parent = expression.parent) {
            is KtBlockExpression -> parent
            is KtProperty if parent.isLocal && parent.initializer == expression && parent.typeReference == null ->
                parent.parent as? KtBlockExpression
            is KtReturnExpression if parent.returnedExpression == expression && parent.getTargetLabel() == null ->
                parent.parent as? KtBlockExpression
            else -> return false
        }
        return when (val owner = block?.parent) {
            is KtNamedFunction -> owner.name != null
            is KtPropertyAccessor -> true
            else -> false
        }
    }

    private fun KtExpression?.isSimpleArgument(): Boolean = when (this) {
        is KtConstantExpression, is KtNameReferenceExpression, is KtThisExpression -> true
        is KtStringTemplateExpression -> !hasInterpolation()
        else -> false
    }

    private class Applier(private val arguments: List<SmartPsiElementPointer<KtTypeArgumentList>>) : PostProcessingApplier {
        override fun apply() {
            for (argumentList in arguments) {
                argumentList.element?.let(RemoveExplicitTypeArgumentsUtils::applyTo)
            }
        }
    }
}
