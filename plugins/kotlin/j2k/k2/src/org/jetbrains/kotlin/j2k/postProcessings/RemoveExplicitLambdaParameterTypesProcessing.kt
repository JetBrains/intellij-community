// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.j2k.postProcessings

import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.editor.asTextRange
import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiComment
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.createSmartPointer
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.analysis.api.KaImplementationDetail
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.diagnostics.KaSeverity
import org.jetbrains.kotlin.analysis.api.diagnostics.diagnostics
import org.jetbrains.kotlin.analysis.api.expressions.expressionType
import org.jetbrains.kotlin.analysis.api.resolution.function
import org.jetbrains.kotlin.analysis.api.resolution.resolveSuccessfulCall
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.pointers.restoreSymbol
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaErrorType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypePointer
import org.jetbrains.kotlin.analysis.api.types.semanticallyEquals
import org.jetbrains.kotlin.idea.codeinsight.utils.isAnnotatedDeep
import org.jetbrains.kotlin.idea.codeinsight.utils.removeExplicitParameterTypes
import org.jetbrains.kotlin.j2k.ConverterContext
import org.jetbrains.kotlin.j2k.FileBasedPostProcessing
import org.jetbrains.kotlin.j2k.PostProcessingApplier
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtValueArgumentList
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.getQualifiedExpressionForSelectorOrThis

internal class RemoveExplicitLambdaParameterTypesProcessing : FileBasedPostProcessing() {
    override fun computeApplier(
        file: KtFile,
        allFiles: List<KtFile>,
        rangeMarker: RangeMarker?,
        converterContext: ConverterContext
    ): PostProcessingApplier {
        val range = if (rangeMarker == null) file.textRange else rangeMarker.asTextRange ?: return Applier(emptyList())
        val candidates = file.collectDescendantsOfType<KtLambdaExpression>(
            canGoInside = { rangeMarker == null || range.intersects(it.textRange) }
        ).mapNotNull { lambda ->
            val call = lambda.containingCall() ?: return@mapNotNull null
            val expression = call.getQualifiedExpressionForSelectorOrThis()
            if (!range.contains(expression.textRange) || !lambda.canRemoveTypesByPsi()) return@mapNotNull null
            if (call.valueArguments.singleOrNull()?.getArgumentExpression() != lambda) return@mapNotNull null
            val owner = expression.independentFunctionBody() ?: return@mapNotNull null
            Candidate(lambda, call, owner)
        }
        if (candidates.isEmpty()) return Applier(emptyList())

        return analyze(file) {
            Applier(candidates.mapNotNull { candidate ->
                ProgressManager.checkCanceled()
                candidate.lambda.takeIf { candidate.canRemoveTypes() }?.createSmartPointer()
            })
        }
    }

    private fun KtLambdaExpression.canRemoveTypesByPsi(): Boolean {
        val parameterList = functionLiteral.valueParameterList ?: return false
        if (PsiTreeUtil.findChildOfType(parameterList, PsiComment::class.java) != null) return false
        return valueParameters.isNotEmpty() && valueParameters.all { parameter ->
            val type = parameter.typeReference ?: return@all false
            parameter.destructuringDeclaration == null && parameter.annotationEntries.isEmpty() &&
                    parameter.nameIdentifier?.text == parameter.name && !type.isAnnotatedDeep()
        } && bodyExpression?.collectDescendantsOfType<KtLambdaExpression>()?.isEmpty() == true
    }

    private fun KtLambdaExpression.containingCall(): KtCallExpression? {
        val argument = parent as? KtValueArgument ?: return null
        return when (val container = argument.parent) {
            is KtCallExpression -> container
            is KtValueArgumentList -> container.parent as? KtCallExpression
            else -> null
        }
    }

    /**
     * Keeps edits separate from calls and lambdas whose types can affect one another.
     */
    private fun KtExpression.independentFunctionBody(): KtNamedFunction? {
        if (this is KtQualifiedExpression && receiverExpression !is KtNameReferenceExpression &&
            receiverExpression !is KtThisExpression
        ) return null
        val block = when (val parent = parent) {
            is KtBlockExpression -> parent
            is KtProperty if parent.isLocal && parent.initializer == this && parent.typeReference == null ->
                parent.parent as? KtBlockExpression
            is KtReturnExpression if parent.returnedExpression == this && parent.getTargetLabel() == null ->
                parent.parent as? KtBlockExpression
            else -> null
        }
        return (block?.parent as? KtNamedFunction)?.takeIf { it.name != null && !it.hasModifier(KtTokens.OVERRIDE_KEYWORD) }
    }

    private data class Candidate(val lambda: KtLambdaExpression, val call: KtCallExpression, val owner: KtNamedFunction)

    context(_: KaSession)
    private fun Candidate.canRemoveTypes(): Boolean {
        val outerTarget = call.nonGenericTarget() ?: return false
        val outerPointer = outerTarget.createPointer()
        val types = lambda.parameterTypes() ?: return false
        val typePointers = types.map { it.createPointer() }
        val result = call.getQualifiedExpressionForSelectorOrThis().expressionType ?: return false
        if (!result.isSimpleClassType() || call.hasErrors()) return false
        val resultPointer = result.createPointer()
        val bodyTargets = lambda.bodyTargets()?.map { it.createPointer() } ?: return false

        val updatedLambda = lambdaWithInferredTypes() ?: return false
        val updatedCall = updatedLambda.containingCall() ?: return false
        return analyze(updatedCall) {
            if (updatedCall.nonGenericTarget()?.let { it == outerPointer.restoreSymbol() } != true) return false
            val updatedTypes = updatedLambda.parameterTypes() ?: return false
            if (updatedTypes.size != typePointers.size) return false
            if (typePointers.zip(updatedTypes).any { (original, updated) -> !original.matches(updated) }) return false
            val updatedResult = updatedCall.getQualifiedExpressionForSelectorOrThis().expressionType ?: return false
            if (!updatedResult.isSimpleClassType() || !resultPointer.matches(updatedResult) || updatedCall.hasErrors()) return false
            val updatedTargets = updatedLambda.bodyTargets() ?: return false
            updatedTargets.size == bodyTargets.size &&
                    bodyTargets.zip(updatedTargets).all { (original, updated) -> original.restoreSymbol() == updated }
        }
    }

    private fun Candidate.lambdaWithInferredTypes(): KtLambdaExpression? {
        val factory = KtPsiFactory(lambda.project, markGenerated = false)
        val replacement = factory.createExpression(lambda.text) as? KtLambdaExpression ?: return null
        replacement.removeExplicitParameterTypes()
        val expression = call.getQualifiedExpressionForSelectorOrThis()
        val statement = expression.parent as? KtProperty ?: expression.parent as? KtReturnExpression ?: expression
        val range = lambda.textRange.shiftLeft(statement.textRange.startOffset)
        val fragment = factory.createBlockCodeFragment(
            statement.text.replaceRange(range.startOffset, range.endOffset, replacement.text),
            statement
        )
        return PsiTreeUtil.findElementOfClassAtRange(
            fragment, range.startOffset, range.startOffset + replacement.textLength, KtLambdaExpression::class.java
        )
    }

    context(_: KaSession)
    private fun KtLambdaExpression.bodyTargets(): List<KaNamedFunctionSymbol>? =
        collectDescendantsOfType<KtCallExpression>().map { it.nonGenericTarget() ?: return null }

    context(_: KaSession)
    private fun KtCallExpression.nonGenericTarget(): KaNamedFunctionSymbol? =
        (resolveSuccessfulCall()?.function?.symbol as? KaNamedFunctionSymbol)?.takeIf { it.typeParameters.isEmpty() }

    context(_: KaSession)
    private fun KtLambdaExpression.parameterTypes(): List<KaType>? =
        valueParameters.map { parameter -> parameter.symbol.returnType.takeIf { it.isSimpleClassType() } ?: return null }

    private fun KaType.isSimpleClassType(): Boolean =
        this is KaClassType && this !is KaErrorType && qualifiers.all { it.typeArguments.isEmpty() }

    @OptIn(KaImplementationDetail::class)
    context(session: KaSession)
    private fun KaTypePointer<KaType>.matches(type: KaType): Boolean = restore(session)?.semanticallyEquals(type) == true

    context(_: KaSession)
    private fun KtCallExpression.hasErrors(): Boolean = diagnostics().any { it.severity == KaSeverity.ERROR }

    private class Applier(private val lambdas: List<SmartPsiElementPointer<KtLambdaExpression>>) : PostProcessingApplier {
        override fun apply() {
            for (lambda in lambdas) {
                lambda.element?.removeExplicitParameterTypes()
            }
        }
    }
}
