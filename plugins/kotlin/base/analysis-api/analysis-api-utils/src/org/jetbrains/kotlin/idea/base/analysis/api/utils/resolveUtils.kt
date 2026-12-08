// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.kotlin.idea.base.analysis.api.utils

import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotationValue
import org.jetbrains.kotlin.analysis.api.base.KaConstantValue
import org.jetbrains.kotlin.analysis.api.components.resolveToSymbol
import org.jetbrains.kotlin.analysis.api.components.scopeContext
import org.jetbrains.kotlin.analysis.api.expressions.expressionType
import org.jetbrains.kotlin.analysis.api.resolution.KaCallCandidate
import org.jetbrains.kotlin.analysis.api.resolution.KaExplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall
import org.jetbrains.kotlin.analysis.api.resolution.KaImplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaSimpleCall
import org.jetbrains.kotlin.analysis.api.resolution.KaSmartCastedReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.function
import org.jetbrains.kotlin.analysis.api.resolution.single
import org.jetbrains.kotlin.analysis.api.resolution.tryResolveCall
import org.jetbrains.kotlin.analysis.api.signatures.KaFunctionSignature
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPackageSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeAliasSymbol
import org.jetbrains.kotlin.analysis.api.symbols.markers.KaAnnotatedSymbol
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.KaSubtypingErrorTypePolicy
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.defaultType
import org.jetbrains.kotlin.analysis.api.types.expandedSymbol
import org.jetbrains.kotlin.analysis.api.types.isMarkedNullable
import org.jetbrains.kotlin.analysis.api.types.isSubtypeOf
import org.jetbrains.kotlin.analysis.api.types.type
import org.jetbrains.kotlin.analysis.api.types.typeCreation.typeCreator
import org.jetbrains.kotlin.analysis.api.types.withNullability
import org.jetbrains.kotlin.analysis.api.visibility.KaUseSiteVisibilityChecker
import org.jetbrains.kotlin.analysis.api.visibility.createUseSiteVisibilityChecker
import org.jetbrains.kotlin.builtins.StandardNames
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.name.JvmStandardClassIds
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtArrayAccessExpression
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtConstructorDelegationCall
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtSafeQualifiedExpression
import org.jetbrains.kotlin.psi.psiUtil.getQualifiedExpressionForSelector
import org.jetbrains.kotlin.psi.psiUtil.referenceExpression
import org.jetbrains.kotlin.resolve.ArrayFqNames
import org.jetbrains.kotlin.utils.exceptions.errorWithAttachment
import org.jetbrains.kotlin.utils.exceptions.withPsiEntry
import org.jetbrains.kotlin.analysis.api.resolution.collectCallCandidates as collectAnalysisCallCandidates

// Analogous to Call.resolveCandidates() in plugins/kotlin/core/src/org/jetbrains/kotlin/idea/core/Utils.kt
context(_: KaSession)
fun collectCallCandidates(callElement: KtElement): List<KaCallCandidate> {
    val (candidates, explicitReceiver) = when (callElement) {
        is KtCallElement -> {
            val explicitReceiver = callElement.getQualifiedExpressionForSelector()?.receiverExpression
            callElement.collectAnalysisCallCandidates() to explicitReceiver
        }

        is KtArrayAccessExpression -> callElement.collectAnalysisCallCandidates() to callElement.arrayExpression
        else -> return emptyList()
    }

    if (candidates.isEmpty()) return emptyList()

    val visibilityChecker = createUseSiteVisibilityChecker(callElement.containingKtFile.symbol, explicitReceiver, callElement)
    return candidates.filter { filterCandidate(it, callElement, explicitReceiver, visibilityChecker) }
}

context(_: KaSession)
private fun filterCandidate(
    candidateInfo: KaCallCandidate,
    callElement: KtElement,
    explicitReceiver: KtExpression?,
    visibilityChecker: KaUseSiteVisibilityChecker,
): Boolean {
    val candidateCall = candidateInfo.candidate
    if (candidateCall !is KaFunctionCall<*>) return false
    val signature = candidateCall.signature
    val receiverTypes = candidateCall.implicitInvokeReceiverTypes(callElement)
        ?: collectReceiverTypesForElement(callElement, explicitReceiver)
    return filterCandidateByReceiverTypesAndVisibility(signature, callElement, receiverTypes, visibilityChecker)
}

/**
 * Returns the types of the callee value when this call is an implicit `invoke` on it, as in `a(1)` or `holder.a(1)`.
 * The types are the receiver type of the candidate and the type of the callee expression, which includes a smart cast.
 */
context(_: KaSession)
private fun KaFunctionCall<*>.implicitInvokeReceiverTypes(callElement: KtElement): List<KaType>? {
    val calleeExpression = (callElement as? KtCallExpression)?.calleeExpression ?: return null
    val receiver = extensionReceiver ?: return null
    val explicitReceiver = receiver.unwrapSmartCasts() as? KaExplicitReceiverValue ?: return null
    if (explicitReceiver.expression != calleeExpression) return null
    return listOfNotNull(receiver.type, calleeExpression.expressionType)
}

context(_: KaSession)
fun filterCandidateByReceiverTypeAndVisibility(
    signature: KaFunctionSignature<KaFunctionSymbol>,
    callElement: KtElement,
    explicitReceiver: KtExpression?,
    visibilityChecker: KaUseSiteVisibilityChecker,
    subtypingErrorTypePolicy: KaSubtypingErrorTypePolicy = KaSubtypingErrorTypePolicy.STRICT,
): Boolean = filterCandidateByReceiverTypesAndVisibility(
    signature,
    callElement,
    collectReceiverTypesForElement(callElement, explicitReceiver),
    visibilityChecker,
    subtypingErrorTypePolicy,
)

context(_: KaSession)
private fun filterCandidateByReceiverTypesAndVisibility(
    signature: KaFunctionSignature<KaFunctionSymbol>,
    callElement: KtElement,
    receiverTypes: List<KaType>,
    visibilityChecker: KaUseSiteVisibilityChecker,
    subtypingErrorTypePolicy: KaSubtypingErrorTypePolicy = KaSubtypingErrorTypePolicy.STRICT,
): Boolean {
    val candidateSymbol = signature.symbol
    if (callElement is KtConstructorDelegationCall) {
        // Exclude caller from candidates for `this(...)` delegated constructor calls.
        // The parent of KaDelegatedConstructorCall should be the KtConstructor. We don't need to get the symbol for the constructor
        // to determine if it's a self-call; we can just compare the candidate's PSI.
        val candidatePsi = candidateSymbol.psi
        if (candidatePsi != null && candidatePsi == callElement.parent) {
            return false
        }
    }

    // We want only the candidates that match the receiver type. E.g., if you have code like this:
    // ```
    // fun String.foo() {}
    // fun Int.foo() {}
    // fun call(i: Int?) {
    //   <expr>i?.foo()</expr>
    // }
    // ```
    // The available candidates are `String.foo()` and `Int.foo()`. When checking the receiver types for safe calls, we want to compare
    // the non-nullable receiver type against the candidate receiver type. E.g., that `Int` (and not the type of `i` which is `Int?`)
    // is subtype of `Int` (the candidate receiver type).
    val candidateReceiverType = signature.receiverType
    if (candidateReceiverType != null && receiverTypes.none {
            it.isSubtypeOf(candidateReceiverType, subtypingErrorTypePolicy) ||
                    it.isMarkedNullable && it.withNullability(false)
                        .isSubtypeOf(candidateReceiverType, subtypingErrorTypePolicy)
        }
    ) return false

    // Filter out candidates not visible from call site
    if (!visibilityChecker.isVisible(candidateSymbol)) return false

    return true
}

/**
 * If there is no explicit receiver, obtains scope context for [callElement] and returns implicit types from the context.
 * If explicit receiver is present and can be resolved, returns its type. Otherwise, returns empty list.
 */
context(_: KaSession)
fun collectReceiverTypesForElement(callElement: KtElement, explicitReceiver: KtExpression?): List<KaType> {
    return if (explicitReceiver != null) {
        collectReceiverTypesForExplicitReceiverExpression(explicitReceiver)
    } else {
        val scopeContext = callElement.containingKtFile.scopeContext(callElement)
        scopeContext.implicitReceivers.map { it.type }
    }
}

context(_: KaSession)
fun collectReceiverTypesForExplicitReceiverExpression(explicitReceiver: KtExpression): List<KaType> {
    val referenceExpression = when (explicitReceiver) {
        is KtDotQualifiedExpression -> explicitReceiver.selectorExpression ?: explicitReceiver
        else -> explicitReceiver
    }

    referenceExpression.referenceExpression()?.mainReference?.let { receiverReference ->
        val receiverSymbol = receiverReference.resolveToExpandedSymbol()
        if (receiverSymbol == null || receiverSymbol is KaPackageSymbol) return emptyList()

        if (receiverSymbol is KaNamedClassSymbol && explicitReceiver.parent is KtCallableReferenceExpression) {
            val receiverSymbolType = receiverSymbol.buildClassTypeBySymbolWithTypeArgumentsFromExpression(explicitReceiver)
            return listOfNotNull(receiverSymbolType, receiverSymbol.companionObject?.defaultType)
        }
    }

    val isSafeCall = explicitReceiver.parent is KtSafeQualifiedExpression

    val explicitReceiverType = explicitReceiver.expressionType ?:
        errorWithAttachment("Receiver should have a KaType") {
            withPsiEntry("explicitReceiver", explicitReceiver)
            withPsiEntry("file", explicitReceiver.containingKtFile)
        }
    
    val adjustedType = if (isSafeCall) {
        explicitReceiverType.withNullability(false)
    } else {
        explicitReceiverType
    }
    return listOf(adjustedType)
}

context(_: KaSession)
private fun KaNamedClassSymbol.buildClassTypeBySymbolWithTypeArgumentsFromExpression(expression: KtExpression): KaType =
    typeCreator.classType(this) {
        val typeArgumentTypesFromExpression =
            (expression as? KtCallExpression)?.typeArguments?.map { it.typeReference?.type } ?: emptyList()
        this@buildClassTypeBySymbolWithTypeArgumentsFromExpression.typeParameters.forEachIndexed { index, originalTypeParameter ->
            val typeArgumentFromExpression = typeArgumentTypesFromExpression.getOrElse(index) {
                /**
                 * [classType] fills lacking type arguments with star projections.
                 * To provide proper type hints instead of `*`, we explicitly pass a type parameter type here.
                 */
                typeParameterType(originalTypeParameter)
            }
            when {
                typeArgumentFromExpression != null -> invariantTypeArgument(typeArgumentFromExpression)
                else -> typeArgument(starTypeProjection())
            }
        }
    }

private val ARRAY_OF_FUNCTION_NAMES: Set<Name> = setOf(ArrayFqNames.ARRAY_OF_FUNCTION) +
        ArrayFqNames.PRIMITIVE_TYPE_TO_ARRAY.values +
        ArrayFqNames.EMPTY_ARRAY

context(_: KaSession)
fun isArrayOfCall(callElement: KtCallElement): Boolean {
    val resolvedCall = callElement.tryResolveCall()?.single?.function ?: return false
    val callableId = resolvedCall.signature.callableId ?: return false
    return callableId.packageName == StandardNames.BUILT_INS_PACKAGE_FQ_NAME && callableId.callableName in ARRAY_OF_FUNCTION_NAMES
}

/**
 * @return value of the [JvmName] annotation on [symbol] declaration if present, and `null` otherwise
 */
context(_: KaSession)
fun getJvmName(symbol: KaAnnotatedSymbol): String? {
    val jvmNameAnnotation = symbol.annotations[JvmStandardClassIds.Annotations.JvmName].firstOrNull() ?: return null
    val annotationValue = jvmNameAnnotation.arguments.singleOrNull()?.expression as? KaAnnotationValue.ConstantValue ?: return null
    val stringValue = annotationValue.value as? KaConstantValue.StringValue ?: return null
    return stringValue.value
}

context(_: KaSession)
fun KtReference.resolveToExpandedSymbol(): KaSymbol? = when (val symbol = resolveToSymbol()) {
    is KaTypeAliasSymbol -> symbol.expandedType.expandedSymbol
    else -> symbol
}

/**
 * @return implicit receivers of [this], including implicit receivers with smart casts, which are unwrapped to [KaImplicitReceiverValue]
 */
fun KaSimpleCall<*, *>.getImplicitReceivers(): List<KaImplicitReceiverValue> =
    listOfNotNull(dispatchReceiver, extensionReceiver)
    .map { it.unwrapSmartCasts() }
    .filterIsInstance<KaImplicitReceiverValue>()

/**
 * @return receiver value without smart casts if it has any or [this] otherwise
 */
tailrec fun KaReceiverValue.unwrapSmartCasts(): KaReceiverValue = when (this) {
    is KaSmartCastedReceiverValue -> original.unwrapSmartCasts()
    else -> this
}
