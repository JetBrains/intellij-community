// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeinsight.fixes

import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.modcommand.Presentation
import com.intellij.openapi.util.TextRange
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.resolveToSymbol
import org.jetbrains.kotlin.analysis.api.fir.diagnostics.KaFirDiagnostic
import org.jetbrains.kotlin.analysis.api.rendering.KaRenderer
import org.jetbrains.kotlin.analysis.api.rendering.renderToString
import org.jetbrains.kotlin.analysis.api.resolution.KaSimpleCall
import org.jetbrains.kotlin.analysis.api.resolution.resolveSuccessfulCall
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.isNullable
import org.jetbrains.kotlin.analysis.api.types.semanticallyEquals
import org.jetbrains.kotlin.analysis.api.types.type
import org.jetbrains.kotlin.idea.base.analysis.api.utils.shortenReferences
import org.jetbrains.kotlin.idea.base.psi.EditCommaSeparatedListHelper
import org.jetbrains.kotlin.idea.base.psi.addMemberDeclarationAfter
import org.jetbrains.kotlin.idea.base.psi.removeModifierKeyword
import org.jetbrains.kotlin.idea.base.psi.setCallableTypeReference
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.intentions.KotlinPsiUpdateModCommandAction
import org.jetbrains.kotlin.idea.codeinsight.api.applicators.fixes.KotlinQuickFixFactory
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.idea.util.CommentSaver
import org.jetbrains.kotlin.idea.util.withQualifiedDenotableSupertypes
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.render
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBinaryExpressionWithTypeRHS
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtIsExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtSafeQualifiedExpression
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.KtWhenConditionIsPattern
import org.jetbrains.kotlin.psi.KtWhenConditionWithExpression
import org.jetbrains.kotlin.psi.KtWhenEntry
import org.jetbrains.kotlin.psi.KtWhenExpression
import org.jetbrains.kotlin.psi.psiUtil.anyDescendantOfType
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject
import org.jetbrains.kotlin.psi.psiUtil.getQualifiedExpressionForSelector
import org.jetbrains.kotlin.util.OperatorNameConventions

/**
 * Adds the typed `equals(other: C)` to an inline value class and makes `equals(other: Any?)` call it.
 *
 * The typed function gets the body of `equals(other: Any?)`. The parameter has the non-null type `C` there.
 * So the fix removes the checks of the parameter against `C` and against `null`, and the safe calls on the parameter.
 */
internal object AddTypedEqualsFixFactory {
    val inefficientEqualsOverridingInValueClassFixFactory =
        KotlinQuickFixFactory.ModCommandBased { diagnostic: KaFirDiagnostic.InefficientEqualsOverridingInValueClass ->
            val function = diagnostic.psi
            val parameter = function.valueParameters.singleOrNull() ?: return@ModCommandBased emptyList()
            if (parameter.nameIdentifier == null || parameter.typeReference == null) return@ModCommandBased emptyList()
            if (!function.hasBody() || function.containingClassOrObject !is KtClass) return@ModCommandBased emptyList()
            if (function.callsEqualsOnThis()) return@ModCommandBased emptyList()
            if (function.anyDescendantOfType<KtWhenConditionIsPattern>()) return@ModCommandBased emptyList()

            val parameterChecks = collectParameterChecks(function, parameter.symbol, diagnostic.type) ?: return@ModCommandBased emptyList()
            val typeText = KaRenderer.withQualifiedDenotableSupertypes.renderToString(diagnostic.type)
            listOf(AddTypedEqualsFix(function, ElementContext(typeText, parameterChecks)))
        }

    private fun KtNamedFunction.callsEqualsOnThis(): Boolean =
        anyDescendantOfType<KtCallExpression> { call ->
            if (call.calleeExpression?.text != OperatorNameConventions.EQUALS.asString()) return@anyDescendantOfType false
            val qualified = call.getQualifiedExpressionForSelector() as? KtQualifiedExpression ?: return@anyDescendantOfType true
            qualified.receiverExpression is KtThisExpression
        }

    /**
     * Returns the checks of [parameter] in [function], with the ranges relative to [function]:
     * the `is`, `!is` and `as` checks against [classType], the comparisons with `null`, the `null` conditions of `when`,
     * the safe calls and the elvis operators.
     * They apply to [parameter] and to each call chain on it that has a non-null type in the typed function, as in `other?.v?.rem(10)`.
     * Returns `null` when [function] checks [parameter] against another type, because that check does not compile on the typed parameter.
     */
    context(_: KaSession)
    private fun collectParameterChecks(function: KtNamedFunction, parameter: KaSymbol, classType: KaType): List<ParameterCheck>? {
        val functionStart = function.textRange.startOffset
        val checks = mutableListOf<ParameterCheck>()

        fun add(expression: KtExpression, kind: ParameterCheckKind) {
            checks += ParameterCheck(expression.textRange.shiftLeft(functionStart), kind)
        }

        fun KtExpression?.isNonNullInTypedEquals(): Boolean {
            return when (val expression = KtPsiUtil.safeDeparenthesize(this ?: return false)) {
                is KtQualifiedExpression -> expression.receiverExpression.isNonNullInTypedEquals() &&
                        expression.selectorExpression.hasNonNullReturnType()

                is KtBinaryExpressionWithTypeRHS -> expression.isCastOfParameter(parameter, classType)
                else -> expression.isReferenceTo(parameter)
            }
        }

        fun addTypeCheck(expression: KtExpression, checked: KtExpression?, typeReference: KtTypeReference?, kind: ParameterCheckKind): Boolean {
            if (!checked.isReferenceTo(parameter)) return true
            if (typeReference?.type?.semanticallyEquals(classType) != true) return false
            add(expression, kind)
            return true
        }

        for (isExpression in function.collectDescendantsOfType<KtIsExpression>()) {
            val kind = if (isExpression.isNegated) ParameterCheckKind.ALWAYS_FALSE else ParameterCheckKind.ALWAYS_TRUE
            if (!addTypeCheck(isExpression, isExpression.leftHandSide, isExpression.typeReference, kind)) return null
        }
        for (cast in function.collectDescendantsOfType<KtBinaryExpressionWithTypeRHS>()) {
            val operation = cast.operationReference.getReferencedNameElementType()
            if (operation != KtTokens.AS_KEYWORD && operation != KtTokens.AS_SAFE) continue
            if (!addTypeCheck(cast, cast.left, cast.right, ParameterCheckKind.CAST)) return null
        }
        for (comparison in function.collectDescendantsOfType<KtBinaryExpression>()) {
            val left = comparison.left ?: continue
            val right = comparison.right ?: continue
            val kind = when (comparison.operationToken) {
                KtTokens.EQEQ, KtTokens.EQEQEQ -> ParameterCheckKind.ALWAYS_FALSE
                KtTokens.EXCLEQ, KtTokens.EXCLEQEQEQ -> ParameterCheckKind.ALWAYS_TRUE
                KtTokens.ELVIS -> {
                    if (left.isNonNullInTypedEquals() && KtPsiUtil.safeDeparenthesize(left) !is KtBinaryExpressionWithTypeRHS) {
                        add(comparison, ParameterCheckKind.ELVIS)
                    }
                    continue
                }

                else -> continue
            }
            val isNullCheck = left.isNonNullInTypedEquals() && KtPsiUtil.isNullConstant(right) ||
                    right.isNonNullInTypedEquals() && KtPsiUtil.isNullConstant(left)
            if (isNullCheck) add(comparison, kind)
        }
        for (whenExpression in function.collectDescendantsOfType<KtWhenExpression>()) {
            val subject = whenExpression.subjectVariable?.initializer ?: whenExpression.subjectExpression
            if (!subject.isNonNullInTypedEquals()) continue
            for (condition in whenExpression.entries.flatMap { it.conditions.asList() }) {
                val nullConstant = (condition as? KtWhenConditionWithExpression)?.expression ?: continue
                if (KtPsiUtil.isNullConstant(nullConstant)) add(nullConstant, ParameterCheckKind.WHEN_NULL_CONDITION)
            }
        }
        for (safeCall in function.collectDescendantsOfType<KtSafeQualifiedExpression>()) {
            if (safeCall.receiverExpression.isNonNullInTypedEquals()) add(safeCall, ParameterCheckKind.SAFE_CALL)
        }
        return checks
    }

    context(_: KaSession)
    private fun KtExpression?.hasNonNullReturnType(): Boolean {
        val call: KaSimpleCall<*, *> = when (this) {
            is KtCallExpression -> resolveSuccessfulCall()
            is KtNameReferenceExpression -> resolveSuccessfulCall()
            else -> null
        } ?: return false
        return !call.signature.returnType.isNullable
    }

    context(_: KaSession)
    private fun KtBinaryExpressionWithTypeRHS.isCastOfParameter(parameter: KaSymbol, classType: KaType): Boolean {
        val operation = operationReference.getReferencedNameElementType()
        if (operation != KtTokens.AS_KEYWORD && operation != KtTokens.AS_SAFE) return false
        return left.isReferenceTo(parameter) && right?.type?.semanticallyEquals(classType) == true
    }

    context(_: KaSession)
    private fun KtExpression?.isReferenceTo(symbol: KaSymbol): Boolean {
        val reference = KtPsiUtil.safeDeparenthesize(this ?: return false) as? KtNameReferenceExpression ?: return false
        return reference.mainReference.resolveToSymbol() == symbol
    }

    private enum class ParameterCheckKind { ALWAYS_TRUE, ALWAYS_FALSE, CAST, SAFE_CALL, ELVIS, WHEN_NULL_CONDITION }

    private data class ParameterCheck(val range: TextRange, val kind: ParameterCheckKind)

    private data class ElementContext(val typeText: String, val parameterChecks: List<ParameterCheck>)

    private class AddTypedEqualsFix(
        element: KtNamedFunction,
        elementContext: ElementContext,
    ) : KotlinPsiUpdateModCommandAction.ElementBased<KtNamedFunction, ElementContext>(element, elementContext) {
        override fun getFamilyName(): String = KotlinBundle.message("fix.add.typed.equals.family")

        override fun getActionPresentation(context: ActionContext, element: KtNamedFunction): Presentation {
            val parameterName = element.valueParameters.singleOrNull()?.nameAsSafeName?.render() ?: return Presentation.of(familyName)
            val typeText = getElementContext(context, element).typeText.substringAfterLast('.')
            return Presentation.of(KotlinBundle.message("fix.add.typed.equals.text", "$parameterName: $typeText"))
        }

        override fun invoke(
            actionContext: ActionContext,
            element: KtNamedFunction,
            elementContext: ElementContext,
            updater: ModPsiUpdater,
        ) {
            val klass = element.containingClassOrObject as? KtClass ?: return
            val parameterName = element.valueParameters.singleOrNull()?.nameAsSafeName?.render() ?: return
            val psiFactory = KtPsiFactory(actionContext.project)

            val typedEquals = element.copy() as KtNamedFunction
            removeParameterChecks(typedEquals, elementContext.parameterChecks, psiFactory)
            simplifyBooleanConstants(typedEquals)
            typedEquals.docComment?.delete()
            typedEquals.removeModifierKeyword(KtTokens.OVERRIDE_KEYWORD)
            val typedParameter = typedEquals.valueParameters.singleOrNull() ?: return
            typedParameter.setCallableTypeReference(psiFactory.createType(elementContext.typeText))

            val bridge = psiFactory.createFunction(
                "fun equals($parameterName: Any?): Boolean {\n" +
                        "if ($parameterName !is ${elementContext.typeText}) return false\n" +
                        "return equals($parameterName)\n" +
                        "}"
            )
            replaceBody(element, bridge, psiFactory)

            val addedTypedEquals = klass.addMemberDeclarationAfter(typedEquals, element)
            shortenReferences(element)
            shortenReferences(addedTypedEquals)
        }

        private fun removeParameterChecks(function: KtNamedFunction, parameterChecks: List<ParameterCheck>, psiFactory: KtPsiFactory) {
            val functionStart = function.textRange.startOffset
            val expressions = function.collectDescendantsOfType<KtExpression>()
            val targets = parameterChecks.mapNotNull { check ->
                val expression = expressions.firstOrNull { it.textRange.shiftLeft(functionStart) == check.range } ?: return@mapNotNull null
                expression to check.kind
            }
            val innerFirst = compareByDescending<Pair<KtExpression, ParameterCheckKind>> { it.first.textRange.startOffset }
                .thenBy { it.first.textLength }
            for ((expression, kind) in targets.sortedWith(innerFirst)) {
                when (kind) {
                    ParameterCheckKind.ALWAYS_TRUE -> expression.replace(psiFactory.createExpression("true"))
                    ParameterCheckKind.ALWAYS_FALSE -> expression.replace(psiFactory.createExpression("false"))
                    ParameterCheckKind.SAFE_CALL -> {
                        val safeCall = expression as? KtSafeQualifiedExpression ?: continue
                        val operationStart = safeCall.operationTokenNode.startOffset - safeCall.textRange.startOffset
                        val text = safeCall.text
                        val dotCallText = text.substring(0, operationStart) + "." +
                                text.substring(operationStart + safeCall.operationTokenNode.textLength)
                        safeCall.replace(psiFactory.createExpression(dotCallText))
                    }

                    ParameterCheckKind.ELVIS -> {
                        val left = (expression as? KtBinaryExpression)?.left ?: continue
                        replaceKeepingComments(expression, left)
                    }

                    ParameterCheckKind.CAST -> {
                        val operand = (expression as? KtBinaryExpressionWithTypeRHS)?.left ?: continue
                        val cast = expression.parent as? KtParenthesizedExpression ?: expression
                        val elvis = (cast.parent as? KtBinaryExpression)?.takeIf { it.operationToken == KtTokens.ELVIS && it.left == cast }
                        val replaced = elvis ?: cast
                        if (replaced.parent is KtBlockExpression) replaced.delete() else replaceKeepingComments(replaced, operand)
                    }

                    ParameterCheckKind.WHEN_NULL_CONDITION -> {
                        val condition = expression.parent as? KtWhenConditionWithExpression ?: continue
                        val entry = condition.parent as? KtWhenEntry ?: continue
                        if (entry.conditions.size == 1) entry.delete() else EditCommaSeparatedListHelper.removeItem(condition)
                    }
                }
            }
        }

        private fun replaceKeepingComments(expression: KtExpression, replacement: KtExpression) {
            val commentSaver = CommentSaver(expression)
            commentSaver.restore(expression.replace(replacement))
        }

        private fun simplifyBooleanConstants(function: KtNamedFunction) {
            while (true) {
                val simplified = function.collectDescendantsOfType<KtExpression>().asReversed().any { simplify(it) }
                if (!simplified) return
            }
        }

        private fun simplify(expression: KtExpression): Boolean {
            when (expression) {
                is KtParenthesizedExpression -> {
                    val inner = expression.expression ?: return false
                    if (inner.booleanConstant() == null) return false
                    expression.replace(inner)
                    return true
                }

                is KtBinaryExpression -> {
                    val left = expression.left ?: return false
                    val right = expression.right ?: return false
                    val result = when (expression.operationToken) {
                        KtTokens.ANDAND -> when {
                            left.booleanConstant() == true -> right
                            right.booleanConstant() == true -> left
                            left.booleanConstant() == false -> left
                            else -> null
                        }

                        KtTokens.OROR -> when {
                            left.booleanConstant() == false -> right
                            right.booleanConstant() == false -> left
                            left.booleanConstant() == true -> left
                            else -> null
                        }

                        else -> null
                    } ?: return false
                    expression.replace(result)
                    return true
                }

                is KtIfExpression -> {
                    val condition = expression.condition?.booleanConstant() ?: return false
                    val branch = if (condition) expression.then else expression.`else`
                    val block = expression.parent as? KtBlockExpression
                    when {
                        branch == null && block != null -> expression.delete()
                        branch == null -> return false
                        branch is KtBlockExpression && block != null -> {
                            for (statement in branch.statements) {
                                block.addBefore(statement, expression)
                                block.addBefore(KtPsiFactory(expression.project).createNewLine(), expression)
                            }
                            expression.delete()
                        }

                        else -> expression.replace(branch)
                    }
                    return true
                }

                else -> return false
            }
        }

        private fun KtExpression.booleanConstant(): Boolean? {
            val constant = KtPsiUtil.safeDeparenthesize(this) as? KtConstantExpression ?: return null
            return when (constant.text) {
                "true" -> true
                "false" -> false
                else -> null
            }
        }

        private fun replaceBody(function: KtNamedFunction, bridge: KtNamedFunction, psiFactory: KtPsiFactory) {
            val bridgeBody = bridge.bodyBlockExpression ?: return
            function.bodyBlockExpression?.let { body ->
                body.replace(bridgeBody)
                return
            }

            if (function.typeReference == null) {
                function.setCallableTypeReference(psiFactory.createType("kotlin.Boolean"))
            }
            val typeReference = function.typeReference ?: return
            function.deleteChildRange(typeReference.nextSibling ?: return, function.lastChild)
            function.addAfter(bridgeBody, typeReference)
            function.addAfter(psiFactory.createWhiteSpace(), typeReference)
        }
    }
}
