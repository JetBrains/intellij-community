// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeInsight.inspections

import com.intellij.codeInspection.ProblemsHolder
import com.intellij.codeInspection.util.InspectionMessage
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiFile
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.SmartPsiElementPointer
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.KaScopeImplicitArgumentValue
import org.jetbrains.kotlin.analysis.api.components.scopeContext
import org.jetbrains.kotlin.analysis.api.expressions.expressionType
import org.jetbrains.kotlin.analysis.api.resolution.resolveSuccessfulCall
import org.jetbrains.kotlin.analysis.api.resolution.resolveSuccessfulSymbol
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaContextParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaLocalVariableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.findTopLevelCallables
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.isSubtypeOf
import org.jetbrains.kotlin.config.LanguageFeature
import org.jetbrains.kotlin.idea.base.projectStructure.languageVersionSettings
import org.jetbrains.kotlin.idea.base.psi.deleteValueArgument
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.inspections.KotlinApplicableInspectionBase
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.inspections.KotlinModCommandQuickFix
import org.jetbrains.kotlin.idea.codeinsight.intentions.contexts.ContextParameterUtils.ContextParameterUsages
import org.jetbrains.kotlin.idea.codeinsight.intentions.contexts.ContextParameterUtils.consumedContextParameters
import org.jetbrains.kotlin.idea.codeinsight.utils.StandardKotlinNames.contextCallableId
import org.jetbrains.kotlin.idea.codeinsights.impl.base.applicators.ApplicabilityRanges
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtBreakExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtContinueExpression
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtDestructuringDeclaration
import org.jetbrains.kotlin.psi.KtEscapeStringTemplateEntry
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtExpressionWithLabel
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtLiteralStringTemplateEntry
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtVisitor
import org.jetbrains.kotlin.psi.callExpressionVisitor
import org.jetbrains.kotlin.psi.psiUtil.anyDescendantOfType
import org.jetbrains.kotlin.psi.psiUtil.forEachDescendantOfType
import org.jetbrains.kotlin.psi.psiUtil.getQualifiedExpressionForSelectorOrThis

internal class UnusedContextParameterCallInspection :
    KotlinApplicableInspectionBase.Simple<KtCallExpression, UnusedContextParameterCallInspection.BodyContext>() {

    data class BodyContext(
        val unusedArguments: List<SmartPsiElementPointer<KtValueArgument>>,
        val allArgumentsUnused: Boolean,
        val jumpsTargetingLambda: List<SmartPsiElementPointer<KtExpressionWithLabel>>,
        /** The new names of the remaining named arguments, from the `context` overload with fewer parameters. */
        val renamedArguments: List<Pair<SmartPsiElementPointer<KtValueArgument>, Name>> = emptyList(),
    )

    override fun isApplicableByPsi(element: KtCallExpression): Boolean {
        if (element.calleeExpression?.text != "context") return false
        val lambda = element.contextLambda() ?: return false
        val nonLambdaArgs = element.valueArguments.mapNotNull { arg ->
            arg.getArgumentExpression()?.takeUnless { it == lambda }
        }
        return (nonLambdaArgs.isNotEmpty())
    }

    // Trailing or non-trailing
    private fun KtCallExpression.contextLambda(): KtLambdaExpression? =
        lambdaArguments.lastOrNull()?.getLambdaExpression()
            ?: (valueArguments.lastOrNull()?.getArgumentExpression() as? KtLambdaExpression)


    override fun isAvailableForFile(file: PsiFile): Boolean {
        return super.isAvailableForFile(file) && file.languageVersionSettings.supportsFeature(LanguageFeature.ContextParameters)
    }

    override fun getProblemDescription(element: KtCallExpression, context: BodyContext): @InspectionMessage String =
        KotlinBundle.message("inspection.unused.context.parameter.call.description")

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): KtVisitor<*, *> =
        callExpressionVisitor { visitTargetElement(it, holder, isOnTheFly) }

    context(session: KaSession)
    override fun prepareContext(element: KtCallExpression): BodyContext? {
        if (element.resolveSuccessfulSymbol()?.callableId != contextCallableId) return null
        val lambda = element.contextLambda() ?: return null
        val contextParameters = lambda.functionLiteral.symbol.contextParameters
        if (contextParameters.isEmpty()) return null
        if (lambda.bodyExpression == null) return null

        val nonLambdaArguments = element.valueArguments.filter {
            it.getArgumentExpression() != lambda
        }
        if (nonLambdaArguments.size != contextParameters.size) return null
        val argumentsByContextParameter = nonLambdaArguments.sortedByParameterIndex(element) ?: return null

        val allSideEffectFree = nonLambdaArguments.all { argument ->
            val expression = argument.getArgumentExpression() ?: return@all false
            isSideEffectFree(expression)
        }
        if (!allSideEffectFree) return null
        val body = lambda.bodyExpression ?: return null
        val consumed = consumedContextParameters(body, contextParameters)

        val unusedArguments = contextParameters.indices
            .filter { contextParameters[it] !in consumed }
            .map { argumentsByContextParameter[it] }
        if (unusedArguments.isEmpty()) {
            return checkRedundantGivenContext(element, body, lambda, consumed, argumentsByContextParameter)
        }

        return createBodyContext(element, body, lambda, argumentsByContextParameter, unusedArguments, allArgumentsUnused = consumed.isEmpty())
    }

    /**
     * Returns the arguments in the order of the `context` parameters, which is the order of the context parameters of the lambda.
     * A named argument can stand in another position.
     */
    context(_: KaSession)
    private fun List<KtValueArgument>.sortedByParameterIndex(contextCall: KtCallExpression): List<KtValueArgument>? {
        val call = contextCall.resolveSuccessfulCall() ?: return null
        val valueParameters = call.symbol.valueParameters
        val indexByArgument = associateWith { argument ->
            val expression = argument.getArgumentExpression() ?: return null
            val parameter = call.valueArgumentMapping[expression]?.symbol ?: return null
            valueParameters.indexOf(parameter)
        }
        if (indexByArgument.values.sorted() != indices.toList()) return null
        return sortedBy { indexByArgument.getValue(it) }
    }

    context(_: KaSession)
    private fun createBodyContext(
        contextCall: KtCallExpression,
        body: KtBlockExpression,
        lambda: KtLambdaExpression,
        argumentsByContextParameter: List<KtValueArgument>,
        unusedArguments: Collection<KtValueArgument>,
        allArgumentsUnused: Boolean,
    ): BodyContext {
        val pointerManager = SmartPointerManager.getInstance(contextCall.project)
        val renamedArguments = if (allArgumentsUnused) emptyList() else {
            val remainingArguments = argumentsByContextParameter - unusedArguments.toSet()
            val newParameterNames = contextOverloadParameterNames(remainingArguments.size)
            remainingArguments.mapIndexedNotNull { index, argument ->
                val oldName = argument.getArgumentName()?.asName ?: return@mapIndexedNotNull null
                val newName = newParameterNames?.getOrNull(index) ?: return@mapIndexedNotNull null
                if (oldName == newName) null else pointerManager.createSmartPsiElementPointer(argument) to newName
            }
        }

        return BodyContext(
            unusedArguments = unusedArguments.map { pointerManager.createSmartPsiElementPointer(it) },
            allArgumentsUnused = allArgumentsUnused,
            jumpsTargetingLambda = body.collectJumpsTargetingLambda(lambda).map { pointerManager.createSmartPsiElementPointer(it) },
            renamedArguments = renamedArguments,
        )
    }

    /** Returns the names of the context value parameters of the `context` overload with [count] of them. */
    context(_: KaSession)
    private fun contextOverloadParameterNames(count: Int): List<Name>? =
        findTopLevelCallables(contextCallableId.packageName, contextCallableId.callableName)
            .filterIsInstance<KaNamedFunctionSymbol>()
            .firstOrNull { it.valueParameters.size == count + 1 }
            ?.valueParameters
            ?.dropLast(1)
            ?.map { it.name }

    context(session: KaSession)
    private fun isSideEffectFree(expression: KtExpression): Boolean {
        return when (val unwrapped = KtPsiUtil.deparenthesize(expression)) {
            is KtConstantExpression -> true
            is KtThisExpression -> true
            is KtStringTemplateExpression ->
                unwrapped.entries.all { it is KtLiteralStringTemplateEntry || it is KtEscapeStringTemplateEntry }

            is KtSimpleNameExpression -> {
                val symbol = unwrapped.resolveSuccessfulSymbol()
                symbol is KaLocalVariableSymbol || symbol is KaValueParameterSymbol || symbol is KaContextParameterSymbol
            }

            else -> false
        }
    }

    private fun KtBlockExpression.collectJumpsTargetingLambda(lambda: KtLambdaExpression): List<KtExpressionWithLabel> {
        val functionLiteral = lambda.functionLiteral
        val result = mutableListOf<KtExpressionWithLabel>()
        forEachDescendantOfType<KtExpressionWithLabel> { labeled ->
            if (labeled !is KtReturnExpression && labeled !is KtBreakExpression && labeled !is KtContinueExpression) {
                return@forEachDescendantOfType
            }
            val targetLabel = labeled.getTargetLabel() ?: return@forEachDescendantOfType
            val resolved = targetLabel.mainReference.resolve()
            if (resolved == functionLiteral) {
                result += labeled
            }
        }
        return result
    }

    context(_: KaSession)
    private fun checkRedundantGivenContext(
        contextCall: KtCallExpression,
        body: KtBlockExpression,
        lambda: KtLambdaExpression,
        consumed: Map<KaContextParameterSymbol, ContextParameterUsages>,
        argumentsByContextParameter: List<KtValueArgument>,
    ): BodyContext? {
        if (consumed.isEmpty()) return null

        val scopeContext = contextCall.containingKtFile.scopeContext(contextCall)
        val contextParameters = scopeContext.implicitValues.filterIsInstance<KaScopeImplicitArgumentValue>()
        val unusedArguments = mutableSetOf<KtValueArgument>()

        for (c in consumed) {
            val argument = contextCall.valueArguments.firstNotNullOfOrNull { argument ->
                val exprType = argument.getArgumentExpression()?.expressionType ?: return@firstNotNullOfOrNull null
                if (!c.value.signatureParameterTypes.any { exprType.isSubtypeOf(it) }) return@firstNotNullOfOrNull null

                val nameReference = argument.getArgumentExpression() as? KtNameReferenceExpression ?: return@firstNotNullOfOrNull null
                val parameter = nameReference.reference?.resolve() as? KtParameter ?: return@firstNotNullOfOrNull null

                var found: KtValueArgument? = null

                for (contextParameter in contextParameters) {
                    if (c.value.signatureParameterTypes.any { contextParameter.type.isSubtypeOf(it) }) {
                        found = argument.takeIf { contextParameter.symbol == parameter.symbol }
                        break
                    }
                }

                found
            } ?: continue

            unusedArguments.add(argument)
        }

        if (unusedArguments.isEmpty()) {
            return null
        }

        return createBodyContext(
            contextCall, body, lambda, argumentsByContextParameter, unusedArguments,
            allArgumentsUnused = unusedArguments.size == consumed.size,
        )
    }


    override fun createQuickFix(
        element: KtCallExpression,
        context: BodyContext
    ): KotlinModCommandQuickFix<KtCallExpression> = object : KotlinModCommandQuickFix<KtCallExpression>() {
        override fun getFamilyName(): @InspectionMessage String =
            KotlinBundle.message("inspection.unused.context.parameter.call.fix.family.name")

        override fun getName(): @InspectionMessage String =
            if (context.allArgumentsUnused) {
                KotlinBundle.message("inspection.unused.context.parameter.call.fix.family.name")
            } else {
                KotlinBundle.message("inspection.unused.context.parameter.call.fix.name.partial")
            }

        override fun applyFix(
            project: Project,
            element: KtCallExpression,
            updater: ModPsiUpdater
        ) {
            if (context.allArgumentsUnused) {
                removeWholeContextCall(project, element, updater)
            } else {
                removeUnusedArguments(element, updater)
            }
        }

        private fun removeUnusedArguments(
            element: KtCallExpression,
            updater: ModPsiUpdater
        ) {
            val argumentList = element.valueArgumentList ?: return
            val writableArguments = context.unusedArguments.mapNotNull { pointer ->
                pointer.element?.let { updater.getWritable(it) }
            }
            val writableRenamedArguments = context.renamedArguments.mapNotNull { (pointer, newName) ->
                pointer.element?.let { updater.getWritable(it) to newName }
            }
            writableArguments.forEach { argument ->
                argumentList.deleteValueArgument(argument)
            }
            val psiFactory = KtPsiFactory(element.project)
            writableRenamedArguments.forEach { (argument, newName) ->
                argument.replace(psiFactory.createArgument(argument.getArgumentExpression(), newName))
            }
        }

        private fun removeWholeContextCall(
            project: Project,
            element: KtCallExpression,
            updater: ModPsiUpdater
        ) {
            val psiFactory = KtPsiFactory(project)
            val body = element.contextLambda()?.bodyExpression ?: return
            val statements = body.statements
            val target = element.getQualifiedExpressionForSelectorOrThis()
            val parent = target.parent

            val hasLambdaJump = context.jumpsTargetingLambda.isNotEmpty()
            when {
                statements.isEmpty() -> {
                    if (parent is KtBlockExpression) target.delete()
                    else target.replace(psiFactory.createExpression("Unit"))
                }

                parent is KtBlockExpression && !hasLambdaJump && !hasNameClash(statements, target, parent) -> {
                    parent.addRangeBefore(statements.first(), statements.last(), target)
                    target.delete()
                }

                statements.size == 1 && !hasLambdaJump && statements.single() !is KtDeclaration -> {
                    target.replace(statements.single())
                }

                else -> {
                    context.jumpsTargetingLambda.forEach { pointer ->
                        val originalJump = pointer.element ?: return@forEach
                        val writableJump = updater.getWritable(originalJump)
                        val labelName = writableJump.getTargetLabel()?.getReferencedName() ?: return@forEach
                        writableJump.replace(
                            psiFactory.createExpression(writableJump.text.replaceFirst("@$labelName", "@run"))
                        )
                    }
                    element.valueArgumentList?.delete()
                    element.calleeExpression?.replace(psiFactory.createExpression("run"))
                }
            }
        }
    }

    /**
     * Returns true when a moved declaration of [statements] has the name of a declaration in [block],
     * or of a reference after [target] in [block].
     */
    private fun hasNameClash(statements: List<KtExpression>, target: KtExpression, block: KtBlockExpression): Boolean {
        val declaredNames = statements.flatMapTo(mutableSetOf()) { it.declaredNames() }
        if (declaredNames.isEmpty()) return false
        val siblings = block.statements
        if (siblings.any { it != target && it.declaredNames().any(declaredNames::contains) }) return true
        return siblings.drop(siblings.indexOf(target) + 1).any { sibling ->
            sibling.anyDescendantOfType<KtSimpleNameExpression> { it.getReferencedName() in declaredNames }
        }
    }

    private fun KtExpression.declaredNames(): List<String> = when (this) {
        is KtDestructuringDeclaration -> entries.mapNotNull { it.name }
        is KtNamedDeclaration -> listOfNotNull(name)
        else -> emptyList()
    }

    override fun getApplicableRanges(element: KtCallExpression): List<TextRange> {
        return ApplicabilityRanges.calleeExpression(element)
    }
}
