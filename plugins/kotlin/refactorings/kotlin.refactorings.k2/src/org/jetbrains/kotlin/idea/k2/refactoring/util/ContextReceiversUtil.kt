// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.util

import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.createSmartPointer
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.renderer.render
import org.jetbrains.kotlin.analysis.api.renderer.types.impl.KaTypeRendererForSource.WITH_SHORT_NAMES_WITHOUT_PARAMETER_NAMES
import org.jetbrains.kotlin.analysis.api.resolution.KaExplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall
import org.jetbrains.kotlin.analysis.api.resolution.KaImplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaSimpleCall
import org.jetbrains.kotlin.analysis.api.resolution.KaVariableAccessCall
import org.jetbrains.kotlin.analysis.api.resolution.resolveSuccessfulCall
import org.jetbrains.kotlin.analysis.api.resolution.simple
import org.jetbrains.kotlin.analysis.api.resolution.single
import org.jetbrains.kotlin.analysis.api.resolution.tryResolveCall
import org.jetbrains.kotlin.analysis.api.symbols.KaAnonymousObjectSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaContextParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaReceiverParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.containingSymbol
import org.jetbrains.kotlin.analysis.api.symbols.name
import org.jetbrains.kotlin.analysis.api.types.isDenotable
import org.jetbrains.kotlin.analysis.api.types.symbol
import org.jetbrains.kotlin.idea.base.analysis.api.utils.allowAnalysisFromWriteActionInEdt
import org.jetbrains.kotlin.idea.base.analysis.api.utils.unwrapSmartCasts
import org.jetbrains.kotlin.idea.codeinsight.utils.getImplicitReceiverInfo
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.KotlinChangeInfoBase
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.KotlinParameterInfo
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClassLikeDeclaration
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtLambdaArgument
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType
import org.jetbrains.kotlin.psi.psiUtil.quoteIfNeeded
import org.jetbrains.kotlin.resolution.KtResolvableCall
import org.jetbrains.kotlin.types.Variance

context(session: KaSession)
internal fun createReplacementForContextArgument(
    resolvedCall: KaSimpleCall<*, *>,
    contextArgumentIndex: Int,
    qualifyThis: Boolean = false,
): String? {
    val contextArgumentReceiverValue = resolvedCall.contextArguments.getOrNull(contextArgumentIndex) ?: return null
    val withUnwrappedSmartCasts = contextArgumentReceiverValue.unwrapSmartCasts()
    if (withUnwrappedSmartCasts is KaExplicitReceiverValue) {
        if (qualifyThis) {
            val expression = withUnwrappedSmartCasts.expression
            if (expression is KtThisExpression && expression.labelQualifier == null) {
                val target = expression.instanceReference.mainReference.resolve()
                val label = when (target) {
                    is KtClassOrObject -> target.name
                    is KtTypeReference -> target.getParentOfType<KtCallableDeclaration>(true)?.name
                    else -> null
                }
                if (label != null) {
                    return "this@${label.quoteIfNeeded()}"
                }
            }
            if (expression is KtCallExpression || expression is KtSimpleNameExpression) {
                val label = expression.getImplicitReceiverInfo()?.receiverLabel
                if (label != null) {
                    return "this@${label.asString().quoteIfNeeded()}.${expression.text}"
                }
            }
        }
        return withUnwrappedSmartCasts.expression.text
    }
    return when (val symbol = (withUnwrappedSmartCasts as? KaImplicitReceiverValue)?.symbol) {
        is KaReceiverParameterSymbol -> symbol.containingSymbol?.name?.asString()?.let { "this@$it" } ?: "this"

        is KaContextParameterSymbol -> {
            val name = symbol.name
            if (!name.isSpecial) {
                name.asString()
            } else {
                prepareContextOf(symbol, resolvedCall, contextArgumentIndex)
            }
        }

        else -> {
            null
        }
    }
}


/**
 * Creates a `kotlin.contextOf` call to materialize an anonymous context parameter passed as a context argument to [resolvedCall].
 * [contextArgumentIndex] is an index in the resolved call, not in the [anonymousContextParameterSymbol]'s declaration.
 *
 * There's no guarantee that a denotable type for the context argument can be found.
 * If the type is not found, an empty `contextOf()` is returned and the user will have to provide a type argument manually.
 */
context(session: KaSession)
private fun prepareContextOf(
    anonymousContextParameterSymbol: KaContextParameterSymbol,
    resolvedCall: KaSimpleCall<*, *>,
    contextArgumentIndex: Int,
): String {
    val returnType = anonymousContextParameterSymbol.returnType
    val returnTypeSymbol = returnType.symbol
    val substitutedDenotableExpectedType =
        resolvedCall.signature.contextParameters.getOrNull(contextArgumentIndex)?.returnType?.takeIf { it.isDenotable }
    val typeToRender = when {
        substitutedDenotableExpectedType != null -> substitutedDenotableExpectedType
        returnType.isDenotable -> returnType
        returnTypeSymbol is KaAnonymousObjectSymbol -> returnTypeSymbol.superTypes.firstOrNull()
        else -> null
    }
    val hasSpecialClassName = (typeToRender?.symbol as? KaNamedClassSymbol)?.name?.isSpecial == true
    return if (typeToRender != null && !hasSpecialClassName) {
        val renderedType = typeToRender.render(WITH_SHORT_NAMES_WITHOUT_PARAMETER_NAMES, Variance.INVARIANT)
        "contextOf<$renderedType>()"
    } else {
        "contextOf()"
    }
}

context(session: KaSession)
internal fun createContextArgumentReplacementMapForVariableAccess(
    callElement: KtSimpleNameExpression
): Map<Int, SmartPsiElementPointer<KtExpression>>? =
    createContextArgumentReplacementMap<KaVariableAccessCall>(callElement)

context(session: KaSession)
internal fun createContextArgumentReplacementMapForFunctionCall(
    callElement: KtCallElement
): Map<Int, SmartPsiElementPointer<KtExpression>>? =
    createContextArgumentReplacementMap<KaFunctionCall<*>>(callElement)

context(session: KaSession)
private inline fun <reified T : KaSimpleCall<*, *>> createContextArgumentReplacementMap(
    callElement: KtElement
): Map<Int, SmartPsiElementPointer<KtExpression>>? {
    val singleCall = (callElement as? KtResolvableCall)?.tryResolveCall()?.single?.simple as? T ?: return null
    val psiFactory = KtPsiFactory.contextual(callElement)
    val map = mutableMapOf<Int, SmartPsiElementPointer<KtExpression>>()
    singleCall.contextArguments.indices.forEach { idx ->
        val replacement = createReplacementForContextArgument(singleCall, idx) ?: return@forEach
        map[idx] = psiFactory.createExpression(replacement).createSmartPointer()
    }
    return map
}

internal fun createReplacementReceiverArgumentExpression(
    psiFactory: KtPsiFactory,
    newReceiverInfo: KotlinParameterInfo,
    argumentMapping: Map<Int, SmartPsiElementPointer<KtExpression>>,
    contextParameters: Map<Int, SmartPsiElementPointer<KtExpression>>?,
): KtExpression {
    val receiverArgument = when {
        !newReceiverInfo.wasContextParameter -> argumentMapping[newReceiverInfo.oldIndex]?.element
        else -> contextParameters?.get(newReceiverInfo.oldIndex)?.element
    }
    val defaultValueForCall = newReceiverInfo.defaultValueForCall
    return receiverArgument?.let { psiFactory.createExpression(it.text) }
        ?: defaultValueForCall
        ?: psiFactory.createExpression("contextOf<${newReceiverInfo.currentType.text}>()").takeIf {
            newReceiverInfo.wasContextParameter && newReceiverInfo.currentType.text != null
        }
        ?: psiFactory.createExpression("_")
}

internal fun collectContextParameterValues(
    changeInfo: KotlinChangeInfoBase,
    contextArgumentPointer: (KotlinParameterInfo) -> SmartPsiElementPointer<KtExpression>?,
): List<String> =
    changeInfo.newParameters.filter { it.isContextParameter && !it.wasContextParameter }.mapNotNull { parameter ->
        val pointer = contextArgumentPointer(parameter) ?: return@mapNotNull parameter.defaultValueForCall?.text
        val expression = pointer.element ?: return@mapNotNull null
        when {
            expression is KtThisExpression -> null
            (expression.mainReference?.resolve() as? KtParameter)?.isContextParameter == true -> null
            allowAnalysisFromWriteActionInEdt(expression) { isProvidedByEnclosingContext(expression) } -> null
            else -> expression.text
        }
    }

context(session: KaSession)
internal fun isProvidedByEnclosingContext(expression: KtExpression): Boolean {
    val contextNames = setOf("with", "context")
    val contextFQNames = contextNames.map { FqName("kotlin.$it") }

    val containingLambda = PsiTreeUtil.getParentOfType(expression, KtLambdaArgument::class.java, true, KtClassLikeDeclaration::class.java) ?: return false
    val referencedDeclaration = expression.mainReference?.resolve() ?: return false
    return generateSequence(containingLambda) {
        PsiTreeUtil.getParentOfType(it, KtLambdaArgument::class.java, true, KtClassLikeDeclaration::class.java)
    }.any { lambdaArgument ->
        val call = lambdaArgument.parent as? KtCallExpression ?: return@any false
        val text = call.calleeExpression?.text ?: return@any false
        if (text !in contextNames) return@any false
        val callableId = call.resolveSuccessfulCall()?.signature?.callableId?.asSingleFqName()
        if (callableId !in contextFQNames) return@any false
        call.valueArguments.any {
            it.getArgumentExpression()?.mainReference?.resolve() == referencedDeclaration
        }
    }
}
