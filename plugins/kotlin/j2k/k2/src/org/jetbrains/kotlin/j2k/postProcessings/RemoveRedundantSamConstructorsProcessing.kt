// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.j2k.postProcessings

import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.editor.asTextRange
import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiComment
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.createSmartPointer
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.resolution.function
import org.jetbrains.kotlin.analysis.api.resolution.resolveSuccessfulCall
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.idea.base.analysis.api.utils.samConstructorCallsToBeConverted
import org.jetbrains.kotlin.idea.base.psi.replaceSamConstructorCall
import org.jetbrains.kotlin.j2k.ConverterContext
import org.jetbrains.kotlin.j2k.FileBasedPostProcessing
import org.jetbrains.kotlin.j2k.PostProcessingApplier
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.psiUtil.anyDescendantOfType
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.getPossiblyQualifiedCallExpression
import org.jetbrains.kotlin.psi.psiUtil.getQualifiedExpressionForSelectorOrThis
import org.jetbrains.kotlin.psi.psiUtil.parents

internal class RemoveRedundantSamConstructorsProcessing : FileBasedPostProcessing() {
    override fun computeApplier(
        file: KtFile,
        allFiles: List<KtFile>,
        rangeMarker: RangeMarker?,
        converterContext: ConverterContext
    ): PostProcessingApplier {
        val range = if (rangeMarker == null) file.textRange else rangeMarker.asTextRange ?: return Applier(emptyList())
        val calls = file.collectDescendantsOfType<KtCallExpression>(
            canGoInside = { rangeMarker == null || range.intersects(it.textRange) }
        ) { call ->
            val expression = call.getQualifiedExpressionForSelectorOrThis()
            range.contains(expression.textRange) && expression.parent !is KtQualifiedExpression &&
                    call.lambdaArguments.isEmpty() && call.valueArguments.none { it.isNamed() } &&
                    call.valueArguments.any { argument ->
                        argument.getArgumentExpression()?.getPossiblyQualifiedCallExpression()?.lambdaArguments?.size == 1
                    }
        }
        if (calls.isEmpty()) return Applier(emptyList())

        return analyze(file) {
            val constructors = calls.flatMap { call ->
                ProgressManager.checkCanceled()
                call.redundantSamConstructors()
            }.toSet()
            Applier(constructors.mapNotNull { constructor ->
                // Leave nested replacements out when replacing their enclosing constructor.
                if (constructor.parents.filterIsInstance<KtCallExpression>().any { it in constructors }) null
                else constructor.createSmartPointer()
            })
        }
    }

    context(_: KaSession)
    private fun KtCallExpression.redundantSamConstructors(): Collection<KtCallExpression> {
        val target = resolveSuccessfulCall()?.function?.symbol as? KaNamedFunctionSymbol ?: return emptyList()
        // The shared check compares the target, not its inferred type arguments.
        if (target.typeParameters.isNotEmpty()) return emptyList()

        val constructors = samConstructorCallsToBeConverted(this)
        // Apply the entire set checked by the inspection, or leave the entire call unchanged.
        return if (constructors.all { it.canReplaceWithoutLosingComments() }) constructors else emptyList()
    }

    private fun KtCallExpression.canReplaceWithoutLosingComments(): Boolean {
        val lambda = lambdaArguments.singleOrNull()?.getLambdaExpression() ?: return false
        return !getQualifiedExpressionForSelectorOrThis().anyDescendantOfType<PsiComment> { !lambda.textRange.contains(it.textRange) }
    }

    private class Applier(private val constructors: List<SmartPsiElementPointer<KtCallExpression>>) : PostProcessingApplier {
        override fun apply() {
            for (constructor in constructors) {
                constructor.element?.let(::replaceSamConstructorCall)
            }
        }
    }
}
