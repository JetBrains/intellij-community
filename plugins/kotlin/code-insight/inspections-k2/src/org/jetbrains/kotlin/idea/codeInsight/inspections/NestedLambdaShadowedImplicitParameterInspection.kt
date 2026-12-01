// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.codeInsight.inspections

import com.intellij.codeInspection.InspectionManager
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.codeInspection.util.InspectionMessage
import com.intellij.codeInspection.util.IntentionFamilyName
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.createSmartPointer
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.findTopmostParentInFile
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.resolution.symbols
import org.jetbrains.kotlin.analysis.api.resolution.tryResolveSymbols
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.builtins.StandardNames
import org.jetbrains.kotlin.idea.base.codeInsight.KotlinDeclarationNameValidator
import org.jetbrains.kotlin.idea.base.codeInsight.KotlinNameSuggester
import org.jetbrains.kotlin.idea.base.codeInsight.KotlinNameSuggestionProvider
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.inspections.KotlinApplicableInspectionBase
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.inspections.KotlinModCommandQuickFix
import org.jetbrains.kotlin.idea.codeinsight.utils.addExplicitItParameter
import org.jetbrains.kotlin.idea.codeinsight.utils.callExpression
import org.jetbrains.kotlin.idea.codeinsight.utils.getImplicitLambdaParameterSymbol
import org.jetbrains.kotlin.idea.codeinsight.utils.isCallingAnyOf
import org.jetbrains.kotlin.idea.codeinsight.utils.scopeFunctionsList
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtVisitor
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.findDescendantOfType
import org.jetbrains.kotlin.psi.psiUtil.getParentOfTypesAndPredicate
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType
import org.jetbrains.kotlin.psi.referenceExpressionVisitor


internal class NestedLambdaShadowedImplicitParameterInspection :
    KotlinApplicableInspectionBase<KtNameReferenceExpression, NestedLambdaShadowedImplicitParameterInspection.Context>() {
    class Context(
        val ownerLambda: LambdaParameterRename,
        val outerLambda: LambdaParameterRename,
    )

    /**
     * Data of [RenameLambdaParameterFix] for one lambda.
     *
     * @property references the references to the `it` parameter of the lambda
     * @property suggestedNames the names that come from the type of the `it` parameter, the first name is the default
     */
    class LambdaParameterRename(
        val lambdaPointer: SmartPsiElementPointer<KtLambdaExpression>,
        val references: List<SmartPsiElementPointer<KtNameReferenceExpression>>,
        val suggestedNames: List<String>,
    )

    private fun getProblemDescription(): @InspectionMessage String {
        return KotlinBundle.message("implicit.parameter.it.of.enclosing.lambda.is.shadowed")
    }

    override fun InspectionManager.createProblemDescriptor(
        element: KtNameReferenceExpression,
        context: Context,
        rangeInElement: TextRange?,
        onTheFly: Boolean
    ): ProblemDescriptor {
        return createProblemDescriptor(
            /* psiElement = */ element,
            /* rangeInElement = */ rangeInElement,
            /* descriptionTemplate = */ getProblemDescription(),
            /* highlightType = */ ProblemHighlightType.GENERIC_ERROR_OR_WARNING,
            /* onTheFly = */ onTheFly,
            /* ...fixes = */
            RenameLambdaParameterFix(
                context.ownerLambda,
                KotlinBundle.message("replace.it.with.explicit.parameter"),
            ),
            RenameLambdaParameterFix(
                context.outerLambda,
                KotlinBundle.message("add.explicit.parameter.to.outer.lambda.fix.text"),
            ),
        )
    }

    override fun buildVisitor(
        holder: ProblemsHolder,
        isOnTheFly: Boolean
    ): KtVisitor<*, *> {
        return referenceExpressionVisitor { referenceExpression ->
            if (referenceExpression is KtNameReferenceExpression) {
                visitTargetElement(referenceExpression, holder, isOnTheFly)
            }
        }
    }

    override fun isApplicableByPsi(element: KtNameReferenceExpression): Boolean {
        if (element.getReferencedNameAsName() != StandardNames.IMPLICIT_LAMBDA_PARAMETER_NAME) return false
        val lambdaWithNoDeclaredParameters = element.getParentOfTypesAndPredicate(true, KtLambdaExpression::class.java) {
            it.valueParameters.isEmpty()
        }
        return lambdaWithNoDeclaredParameters != null
    }

    /**
     * Report warning if:
     * — referenced expression is an implicit `it` reference
     * — some other outer lambda also has an implicit `it` that has usages
     * — owner of the referenced `it` parameter is not a scope function call (`also`, `let`, `takeIf`, `takeUnless`) on an outer `it`
     */
    context(session: KaSession)
    override fun prepareContext(element: KtNameReferenceExpression): Context? {
        val enclosingLambdaImplicitItSymbol = element.getImplicitLambdaParameterSymbol()
        if (enclosingLambdaImplicitItSymbol == null) return null
        val ownerLambda = getOwnerLambdaExpression(enclosingLambdaImplicitItSymbol) ?: return null
        if (ownerLambda.isAllowedScopeFunctionLambdaArgument()) return null

        val outermostLambdaWithItParameter = ownerLambda.findTopmostParentInFile {
            it is KtLambdaExpression && it.hasItParameter()
        } as? KtLambdaExpression ?: return null

        val anotherItReferenceOutside = outermostLambdaWithItParameter.findDescendantOfType<KtNameReferenceExpression> { refExpression ->
            isShadowedItOfAnotherLambda(refExpression, ownerLambda, enclosingLambdaImplicitItSymbol)
        }

        val outerItSymbol = anotherItReferenceOutside?.getItParameterSymbol() ?: return null
        val outerLambda = getOwnerLambdaExpression(outerItSymbol) ?: return null
        return Context(
            createLambdaParameterRename(ownerLambda, enclosingLambdaImplicitItSymbol),
            createLambdaParameterRename(outerLambda, outerItSymbol),
        )
    }

    context(_: KaSession)
    private fun createLambdaParameterRename(
        lambda: KtLambdaExpression,
        itSymbol: KaValueParameterSymbol,
    ): LambdaParameterRename {
        val references = lambda.collectDescendantsOfType<KtNameReferenceExpression> { reference ->
            reference.getItParameterSymbol() == itSymbol
        }
        return LambdaParameterRename(
            lambda.createSmartPointer(),
            references.map { it.createSmartPointer() },
            suggestParameterNames(lambda, itSymbol),
        )
    }

    context(_: KaSession)
    private fun suggestParameterNames(lambda: KtLambdaExpression, itSymbol: KaValueParameterSymbol): List<String> {
        val body = lambda.bodyExpression ?: return emptyList()
        val nameValidator = KotlinDeclarationNameValidator(
            visibleDeclarationsContext = body,
            checkVisibleDeclarationsContext = true,
            target = KotlinNameSuggestionProvider.ValidatorTarget.PARAMETER,
        )
        return with(KotlinNameSuggester()) {
            suggestTypeNames(itSymbol.returnType)
                .map { name -> KotlinNameSuggester.suggestNameByName(name) { nameValidator.validate(it) } }
                .distinct()
                .toList()
        }
    }

    context(_: KaSession)
    private fun KtLambdaExpression.isAllowedScopeFunctionLambdaArgument(): Boolean {
        val qualifiedExpression = getStrictParentOfType<KtQualifiedExpression>() ?: return false
        if (qualifiedExpression.receiverExpression.text != StandardNames.IMPLICIT_LAMBDA_PARAMETER_NAME.identifier) return false
        return qualifiedExpression.callExpression?.isCallingAnyOf(*scopeFunctionsList) == true
    }

    /**
     * Returns true if the lambda has the implicit `it` parameter or one explicit parameter with the name `it`.
     */
    private fun KtLambdaExpression.hasItParameter(): Boolean {
        val parameter = valueParameters.singleOrNull() ?: return valueParameters.isEmpty()
        return parameter.destructuringDeclaration == null && parameter.nameAsName == StandardNames.IMPLICIT_LAMBDA_PARAMETER_NAME
    }

    /**
     * Returns the implicit `it` parameter, or an explicit lambda parameter with the name `it`, that the reference resolves to.
     */
    context(_: KaSession)
    private fun KtNameReferenceExpression.getItParameterSymbol(): KaValueParameterSymbol? {
        if (getReferencedNameAsName() != StandardNames.IMPLICIT_LAMBDA_PARAMETER_NAME) return null
        getImplicitLambdaParameterSymbol()?.let { return it }
        val parameterSymbol = tryResolveSymbols()?.symbols?.singleOrNull() as? KaValueParameterSymbol ?: return null
        val parameter = parameterSymbol.psi as? KtParameter ?: return null
        val lambda = parameter.getStrictParentOfType<KtLambdaExpression>() ?: return null
        return parameterSymbol.takeIf { parameter in lambda.valueParameters }
    }

    context(_: KaSession)
    private fun isShadowedItOfAnotherLambda(
        refExpression: KtNameReferenceExpression,
        primaryLambda: KtLambdaExpression,
        primaryLambdaItSymbol: KaValueParameterSymbol,
    ): Boolean {
        if (refExpression.getReferencedNameAsName() != StandardNames.IMPLICIT_LAMBDA_PARAMETER_NAME) return false
        // Not interested in `it` refs inside the primary lambda
        if (PsiTreeUtil.isAncestor(primaryLambda, refExpression, false)) return false
        val otherItSymbol = refExpression.getItParameterSymbol() ?: return false
        if (otherItSymbol == primaryLambdaItSymbol) return false
        // If an outer `it`'s owner lambda is not an ancestor of the primary lambda, then this `it` is not shadowed
        return PsiTreeUtil.isAncestor(getOwnerLambdaExpression(otherItSymbol), primaryLambda, false)
    }

    private fun getOwnerLambdaExpression(itParameterSymbol: KaValueParameterSymbol): KtLambdaExpression? {
        return itParameterSymbol.psi?.getStrictParentOfType<KtLambdaExpression>()
    }
}

private class RenameLambdaParameterFix(
    private val lambdaParameterRename: NestedLambdaShadowedImplicitParameterInspection.LambdaParameterRename,
    private val familyName: @IntentionFamilyName String,
) : KotlinModCommandQuickFix<KtNameReferenceExpression>() {
    override fun getFamilyName(): @IntentionFamilyName String = familyName

    override fun applyFix(
        project: Project,
        element: KtNameReferenceExpression,
        updater: ModPsiUpdater
    ) {
        val lambdaExpression = lambdaParameterRename.lambdaPointer.dereference()?.let(updater::getWritable) ?: return
        val references = lambdaParameterRename.references.mapNotNull { pointer -> pointer.dereference()?.let(updater::getWritable) }
        val lambdaParameter = lambdaExpression.valueParameters.singleOrNull() ?: lambdaExpression.addExplicitItParameter()
        val itName = StandardNames.IMPLICIT_LAMBDA_PARAMETER_NAME.identifier
        val suggestedNames = lambdaParameterRename.suggestedNames
        val newName = suggestedNames.firstOrNull()
        if (newName != null) {
            lambdaParameter.setName(newName)
            val psiFactory = KtPsiFactory(project)
            for (reference in references) {
                reference.getReferencedNameElement().replace(psiFactory.createNameIdentifier(newName))
            }
        }
        updater.rename(lambdaParameter, (suggestedNames + itName).distinct())
    }
}