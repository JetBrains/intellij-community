// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeInsight.inspections.diagnosticBased

import com.intellij.codeInspection.ProblemsHolder
import com.intellij.codeInspection.util.InspectionMessage
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.createSmartPointer
import com.intellij.psi.util.startOffset
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.fir.diagnostics.KaFirDiagnostic
import org.jetbrains.kotlin.analysis.api.resolution.resolveSuccessfulCall
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.diagnostics.UnreachableCodePsiHelper
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.inspections.KotlinKtDiagnosticBasedInspectionBase
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.inspections.KotlinModCommandQuickFix
import org.jetbrains.kotlin.idea.codeinsight.utils.StandardKotlinNames
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtLambdaArgument
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtValueArgumentList
import org.jetbrains.kotlin.psi.KtVisitor
import org.jetbrains.kotlin.psi.KtVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.anyDescendantOfType
import org.jetbrains.kotlin.psi.psiUtil.getQualifiedExpressionForSelectorOrThis
import kotlin.reflect.KClass

class KotlinUnreachableCodeInspection : KotlinKtDiagnosticBasedInspectionBase<KtElement, KaFirDiagnostic.UnreachableCode, KotlinUnreachableCodeInspection.Context>() {
    /**
     * [reachableArgumentPointers] is not `null` when [element][prepareContextByDiagnostic] is an unreachable call with reachable arguments.
     * The fix then replaces the call with these arguments.
     */
    data class Context(
        val unreachableElementPointers: Collection<SmartPsiElementPointer<*>>,
        val reachableArgumentPointers: List<SmartPsiElementPointer<KtExpression>>? = null,
    )

    override val diagnosticType: KClass<KaFirDiagnostic.UnreachableCode>
        get() = KaFirDiagnostic.UnreachableCode::class

    context(session: KaSession)
    override fun prepareContextByDiagnostic(
        element: KtElement,
        diagnostic: KaFirDiagnostic.UnreachableCode
    ): Context? {
        val reachable = diagnostic.reachable.mapNotNullTo(HashSet()) { it as? KtElement }
        val unreachable = diagnostic.unreachable.mapNotNullTo(HashSet()) { it as? KtElement }
        if (element.containsTodoCall()) return null
        if (element.hasReachableConsumer(reachable)) return null

        val unreachableTextRanges =
            UnreachableCodePsiHelper
                .getUnreachableTextRanges(element, reachable, unreachable)
                .ifEmpty { return null }

        val unreachableElementPointers = buildList {
            val startOffset = element.startOffset
            for (textRange in unreachableTextRanges) {
                var offset = textRange.startOffset - startOffset
                while (offset < textRange.endOffset - startOffset) {
                    val findElementAt = element.findElementAt(offset) ?: break
                    offset += findElementAt.textLength
                    this += findElementAt.createSmartPointer()
                }
            }
        }
        if (unreachableElementPointers.isEmpty()) return null

        return Context(unreachableElementPointers, findReachableArguments(element, reachable)?.map { it.createSmartPointer() })
    }

    /**
     * Returns the receiver and the arguments of the call [element] that contain reachable code, without the ones that have no side effects.
     * When [element] is a property, the call is its initializer.
     * Returns `null` when there is no such call or no argument contains reachable code,
     * or also when [element] is not a statement of a block and the result is not one expression.
     */
    private fun findReachableArguments(element: KtElement, reachable: Set<KtElement>): List<KtExpression>? {
        val expression = if (element is KtProperty) {
            element.initializer ?: return null
        } else {
            element
        }

        val qualified = expression as? KtQualifiedExpression
        val call = (qualified?.selectorExpression ?: expression) as? KtCallExpression ?: return null
        val arguments = listOfNotNull(qualified?.receiverExpression) + call.valueArguments.mapNotNull { it.getArgumentExpression() }

        val reachableArguments =
            arguments.filter { arg -> arg in reachable || arg.anyDescendantOfType<KtElement> { it in reachable } }
        if (reachableArguments.isEmpty()) return null

        return reachableArguments
            .filterNot { it.hasNoSideEffects() }
            .takeIf { element.parent is KtBlockExpression || it.size == 1 }
    }

    /**
     * Returns `true` when this element is the receiver or an argument of a reachable call.
     */
    private fun KtElement.hasReachableConsumer(reachable: Set<KtElement>): Boolean {
        val call = when (val parent = parent) {
            is KtQualifiedExpression -> parent.takeIf { it.receiverExpression == this }
            is KtLambdaArgument -> parent.parent as? KtCallExpression
            is KtValueArgument -> (parent.parent as? KtValueArgumentList)?.parent as? KtCallExpression
            else -> null
        } ?: return false
        return call in reachable || call.getQualifiedExpressionForSelectorOrThis() in reachable
    }

    private fun KtExpression.hasNoSideEffects(): Boolean =
        when (val expression = KtPsiUtil.safeDeparenthesize(this)) {
            is KtConstantExpression, is KtNameReferenceExpression, is KtThisExpression -> true
            is KtStringTemplateExpression -> !expression.hasInterpolation()
            else -> false
        }

    context(_: KaSession)
    private fun KtElement.containsTodoCall(): Boolean = anyDescendantOfType<KtCallExpression> { it.isTodoCall() }

    context(_: KaSession)
    private fun KtCallExpression.isTodoCall(): Boolean {
        val symbol = resolveSuccessfulCall()?.symbol as? KaNamedFunctionSymbol
        return symbol?.callableId?.asSingleFqName() == StandardKotlinNames.TODO
    }

    override fun getProblemDescription(
        element: KtElement,
        context: Context
    ): @InspectionMessage String = KotlinBundle.message("inspection.unreachable.code")

    override fun createQuickFix(
        element: KtElement,
        context: Context
    ): KotlinModCommandQuickFix<KtElement> = object : KotlinModCommandQuickFix<KtElement>() {

        override fun getFamilyName(): String = KotlinBundle.message("inspection.unreachable.code.remove.unreachable.code")

        override fun applyFix(
            project: Project,
            element: KtElement,
            updater: ModPsiUpdater,
        ) {
            val reachableArgumentPointers = context.reachableArgumentPointers
            if (reachableArgumentPointers != null) {
                replaceWithArguments(element, reachableArgumentPointers.mapNotNull { it.element?.let(updater::getWritable) })
                return
            }
            context.unreachableElementPointers
                .mapNotNull {
                    it.element?.takeUnless { e -> e is PsiWhiteSpace }?.let(updater::getWritable)
                }.forEach(PsiElement::delete)
        }
    }

    private fun replaceWithArguments(element: KtElement, arguments: List<KtExpression>) {
        val block = element.parent as? KtBlockExpression
        if (block == null) {
            element.replace(arguments.singleOrNull() ?: return)
            return
        }
        val psiFactory = KtPsiFactory(element.project)
        for (argument in arguments) {
            block.addBefore(argument, element)
            block.addBefore(psiFactory.createNewLine(), element)
        }
        element.delete()
    }

    override fun buildVisitor(
        holder: ProblemsHolder,
        isOnTheFly: Boolean
    ): KtVisitor<*, *> = object : KtVisitorVoid() {
        override fun visitKtElement(element: KtElement) {
            visitTargetElement(element, holder, isOnTheFly)
        }
    }

    override fun registerProblem(
        ranges: List<TextRange>,
        holder: ProblemsHolder,
        element: KtElement,
        context: Context,
        isOnTheFly: Boolean
    ) {
        context.unreachableElementPointers.forEach { pointer ->
            val e = pointer.element ?: return@forEach
            val problemDescriptor = holder.manager.createProblemDescriptor(
                element,
                context,
                e.textRange.shiftLeft(element.startOffset),
                isOnTheFly,
            )
            holder.registerProblem(problemDescriptor)
        }
    }
}
