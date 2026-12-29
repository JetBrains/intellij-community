// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.completion.impl.k2

import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.completion.PrefixMatcher
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.KaImplicitReceiver
import org.jetbrains.kotlin.analysis.api.components.KaScopeContext
import org.jetbrains.kotlin.analysis.api.components.importingScopeContext
import org.jetbrains.kotlin.analysis.api.components.scopeContext
import org.jetbrains.kotlin.analysis.api.expressions.expectedType
import org.jetbrains.kotlin.analysis.api.expressions.expressionType
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.resolution.symbols
import org.jetbrains.kotlin.analysis.api.resolution.tryResolveSymbols
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaErrorType
import org.jetbrains.kotlin.analysis.api.types.KaSubtypingErrorTypePolicy
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType
import org.jetbrains.kotlin.analysis.api.types.arrayElementType
import org.jetbrains.kotlin.analysis.api.types.typeCreation.typeCreator
import org.jetbrains.kotlin.analysis.api.types.upperBoundIfFlexible
import org.jetbrains.kotlin.analysis.api.types.withNullability
import org.jetbrains.kotlin.config.LanguageVersionSettings
import org.jetbrains.kotlin.idea.base.analysis.api.utils.CallParameterInfoProvider
import org.jetbrains.kotlin.idea.base.analysis.api.utils.KtSymbolFromIndexProvider
import org.jetbrains.kotlin.idea.base.analysis.api.utils.collectCallCandidates
import org.jetbrains.kotlin.idea.base.analysis.api.utils.getDefaultImportPaths
import org.jetbrains.kotlin.idea.base.util.ImportableFqNameClassifier
import org.jetbrains.kotlin.idea.completion.impl.k2.KotlinFirCompletionParameters.Companion.languageVersionSettings
import org.jetbrains.kotlin.idea.completion.impl.k2.KotlinFirCompletionParameters.Companion.useSiteModule
import org.jetbrains.kotlin.idea.completion.impl.k2.checkers.CompletionVisibilityChecker
import org.jetbrains.kotlin.idea.completion.impl.k2.contributors.helpers.CallableMetadataProvider
import org.jetbrains.kotlin.idea.completion.impl.k2.contributors.helpers.CallableMetadataProvider.replaceTypeArgumentsWithStarProjections
import org.jetbrains.kotlin.idea.completion.impl.k2.weighers.ContextualSymbolsCache
import org.jetbrains.kotlin.idea.completion.isPositionInsideImportOrPackageDirective
import org.jetbrains.kotlin.idea.completion.isPositionSuitableForNull
import org.jetbrains.kotlin.idea.util.positionContext.KotlinCallableReferencePositionContext
import org.jetbrains.kotlin.idea.util.positionContext.KotlinNameReferencePositionContext
import org.jetbrains.kotlin.idea.util.positionContext.KotlinRawPositionContext
import org.jetbrains.kotlin.idea.util.positionContext.KotlinSuperReceiverNameReferencePositionContext
import org.jetbrains.kotlin.idea.util.positionContext.KotlinTypeNameReferencePositionContext
import org.jetbrains.kotlin.idea.util.positionContext.KotlinWithSubjectEntryPositionContext
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.StandardClassIds
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBinaryExpressionWithTypeRHS
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtCatchClause
import org.jetbrains.kotlin.psi.KtCollectionLiteralExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtIsExpression
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtThrowExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtValueArgumentList
import org.jetbrains.kotlin.psi.psiUtil.getOutermostParenthesizerOrThis
import org.jetbrains.kotlin.psi.psiUtil.getQualifiedExpressionForSelectorOrThis
import org.jetbrains.kotlin.resolve.ImportPath
import org.jetbrains.kotlin.types.Variance

/**
 * This class contains data that is common for all contexts that run within the same [KaSession].
 * This means we do not have to recreate them per section and can reuse them for all sections run in the session.
 */
internal class K2CompletionSectionCommonData<P : KotlinRawPositionContext> private constructor(
    val completionContext: K2CompletionContext<P>,
    val prefixMatcher: PrefixMatcher,
    val visibilityChecker: CompletionVisibilityChecker,
    val importStrategyDetector: ImportStrategyDetector,
    val symbolFromIndexProvider: KtSymbolFromIndexProvider,
    val session: KaSession,
    val languageVersionSettings: LanguageVersionSettings,
    val scopeContext: KaScopeContext,
    val expectedTypes: List<KaType>,
    val preferredSubtype: KaClassType?,
    val actualReceiverTypes: List<List<KaType>>,
    val symbolsToSkip: Set<KaSymbol>,
    val contextualSymbolsCache: ContextualSymbolsCache,
    val importableFqNameClassifier: ImportableFqNameClassifier,
    val isPositionSuitableForNull: Boolean,
    val isPositionInsideImportOrPackageDirective: Boolean,
) {
    // This needs to be stored in the common data because the storage should be the same for all sections executed
    // within the same analysis session to avoid unnecessary computations.
    val sessionStorage = UserDataHolderBase()

    companion object {
        /**
         * Returns `null` if the completion cannot run in this session.
         * This is the case for smart completion at a name reference without an expected type.
         */
        context(session: KaSession)
        fun <P : KotlinRawPositionContext> create(
            completionContext: K2CompletionContext<P>,
        ): K2CompletionSectionCommonData<P>? {
            val parameters = completionContext.parameters
            val positionContext = completionContext.positionContext
            val nameReferenceContext = positionContext as? KotlinNameReferencePositionContext

            val expectedTypes = nameReferenceContext?.let { computeExpectedTypes(it) }.orEmpty()
            // Smart completion only works with expected types
            if (nameReferenceContext != null
                && parameters.completionType == CompletionType.SMART
                && expectedTypes.isEmpty()
            ) return null

            val completionFile = parameters.completionFile
            val scopeContext = nameReferenceContext?.let { parameters.originalFile.scopeContext(it.nameExpression) }
                ?: completionFile.importingScopeContext
            val defaultImportPaths = completionFile.getDefaultImportPaths(useSiteModule = parameters.useSiteModule).toSet()
            val position = positionContext.position

            return K2CompletionSectionCommonData(
                completionContext = completionContext,
                prefixMatcher = completionContext.resultSet.prefixMatcher,
                visibilityChecker = CompletionVisibilityChecker(parameters),
                importStrategyDetector = ImportStrategyDetector(parameters.originalFile, parameters.originalFile.project),
                symbolFromIndexProvider = KtSymbolFromIndexProvider(completionFile),
                session = session,
                languageVersionSettings = parameters.languageVersionSettings,
                scopeContext = scopeContext,
                expectedTypes = expectedTypes,
                preferredSubtype = nameReferenceContext?.let { computePreferredSubtype(it) },
                actualReceiverTypes = nameReferenceContext?.let { computeActualReceiverTypes(it, scopeContext) }.orEmpty(),
                symbolsToSkip = setOfNotNull(nameReferenceContext?.let { computeSymbolToSkip(it) }),
                contextualSymbolsCache = ContextualSymbolsCache.create(position, parameters.originalFile),
                importableFqNameClassifier = ImportableFqNameClassifier(completionFile) { defaultImportPaths.hasImport(it) },
                isPositionSuitableForNull = isPositionSuitableForNull(position),
                isPositionInsideImportOrPackageDirective = isPositionInsideImportOrPackageDirective(position),
            )
        }
    }
}

private fun KtElement.getParentForExpectedType(): PsiElement? {
    if (this !is KtExpression) return parent
    return getQualifiedExpressionForSelectorOrThis()
        .getOutermostParenthesizerOrThis()
        .parent
}

context(_: KaSession)
private fun computeExpectedTypes(positionContext: KotlinNameReferencePositionContext): List<KaType> {
    val nameExpression = positionContext.nameExpression
    val nameExpressionParent = nameExpression.getParentForExpectedType()
    return when {
        // during the sorting of completion suggestions expected type from position and actual types of suggestions are compared;
        // see `org.jetbrains.kotlin.idea.completion.weighers.ExpectedTypeWeigher`;
        // currently in case of callable references actual types are calculated incorrectly, which is why we don't use information
        // about expected type at all
        // TODO: calculate actual types for callable references correctly and use information about expected type
        positionContext is KotlinCallableReferencePositionContext -> emptyList()
        nameExpressionParent is KtValueArgument -> getValueArgumentExpectedTypes(nameExpressionParent, nameExpression.expectedType)
        nameExpression.expectedType != null -> listOfNotNull(nameExpression.expectedType)
        nameExpressionParent is KtBinaryExpression -> listOfNotNull(getEqualityExpectedType(nameExpression, nameExpressionParent))
        nameExpressionParent is KtCollectionLiteralExpression -> listOfNotNull(getAnnotationLiteralExpectedType(nameExpressionParent))
        nameExpressionParent is KtThrowExpression -> {
            listOf(typeCreator.classType(StandardClassIds.Throwable))
        }

        else -> emptyList()
    }
}

/**
 * Returns the type that this call expects for the passed [valueArgument].
 * If the call does not accept the [valueArgument], `null` is returned.
 */
context(_: KaSession)
private fun KaFunctionCall<*>.getExpectedType(valueArgument: KtValueArgument): KaType? {
    val parameter = valueArgumentMapping[valueArgument.getArgumentExpression()] ?: return null
    val isSpread = valueArgument.getSpreadElement() != null
    return when {
        // A spread or named argument of a `vararg` parameter expects an array, but the parameter has the element type
        parameter.symbol.isVararg && (isSpread || valueArgument.isNamed()) -> typeCreator.arrayType(parameter.returnType) {
            variance = Variance.OUT_VARIANCE
        }
        // Only a `vararg` parameter accepts a spread argument
        isSpread -> null
        else -> parameter.returnType
    }
}

/**
 * Returns the declared type of the parameter for the passed [valueArgument] if it is a type parameter, such as `T` in `fun <T> foo(item: T)`.
 * If the type parameter is not inferred yet, [getExpectedType] can return an error type, which has no information about the upper bounds.
 */
context(_: KaSession)
private fun KaFunctionCall<*>.getDeclaredTypeParameterType(valueArgument: KtValueArgument): KaType? =
    valueArgumentMapping[valueArgument.getArgumentExpression()]?.symbol?.returnType?.takeIf { it.upperBoundIfFlexible() is KaTypeParameterType }

/**
 * Returns the types that the overloads of the call expect at the position of the [valueArgument].
 * Overloads that do not accept the arguments before the [valueArgument] are only used if no other overload exists.
 *
 * The [resolvedExpectedType] is the single expected type from the Analysis API, which only considers one of the overloads.
 * It is the fallback if the overloads do not provide a type.
 */
context(_: KaSession)
private fun getValueArgumentExpectedTypes(
    valueArgument: KtValueArgument,
    resolvedExpectedType: KaType?,
): List<KaType> {
    val fallback = listOfNotNull(resolvedExpectedType)
    val valueArgumentList = valueArgument.parent as? KtValueArgumentList ?: return fallback
    val callElement = valueArgumentList.parent as? KtCallElement ?: return fallback
    val argumentIndex = valueArgumentList.arguments.indexOf(valueArgument)

    val calls = collectCallCandidates(callElement)
        .mapNotNull { it.candidate as? KaFunctionCall<*> }
        .filter { it.getExpectedType(valueArgument) != null }

    // The candidates are collected before type inference finishes, so a parameter type can still contain a type parameter
    // of the called function, such as `T` or `List<T>`. We cannot compare other types with it, so we handle these calls separately.
    val (uninferredCalls, concreteCalls) = calls
        .filterNot { call ->
            CallParameterInfoProvider.hasTypeMismatchBeforeCurrent(
                sourceElement = callElement,
                argumentMapping = call.valueArgumentMapping,
                currentArgumentIndex = argumentIndex,
                // An unresolved argument does not rule out an overload
                subtypingErrorTypePolicy = KaSubtypingErrorTypePolicy.LENIENT,
            )
        }.ifEmpty { calls }
        .partition {
            it.getExpectedType(valueArgument)?.containsUninferredTypeOf(it.symbol) == true
        }

    val concreteTypes = concreteCalls.mapNotNull {
        it.getExpectedType(valueArgument)
    }.distinct()
    if (uninferredCalls.isEmpty() && concreteTypes.isNotEmpty()) return concreteTypes

    val typesForUninferredCalls = if (resolvedExpectedType != null && resolvedExpectedType !in concreteTypes) {
        // Unlike the candidate, `resolvedExpectedType` has the inferred type, so we use the
        // Analysis API's expected type because it is more likely to be correct.
        fallback
    } else {
        // We replace uninferred types with star projections because anything can be passed to them
        uninferredCalls.mapNotNull {
            it.getExpectedType(valueArgument)?.replaceTypeArgumentsWithStarProjections()
                ?: it.getDeclaredTypeParameterType(valueArgument)
        }
    }

    return (concreteTypes + typesForUninferredCalls).distinct()
}

/**
 * Returns whether this parameter type of the called [symbol] contains a type parameter of the [symbol] that is not inferred.
 * The Analysis API represents some of these type parameters as error types.
 */
context(_: KaSession)
private fun KaType.containsUninferredTypeOf(symbol: KaFunctionSymbol): Boolean = when (val type = upperBoundIfFlexible()) {
    is KaErrorType -> true
    is KaTypeParameterType -> type.symbol in symbol.typeParameters
    is KaClassType -> type.typeArguments.any { it.type?.containsUninferredTypeOf(symbol) == true }
    else -> false
}

/**
 * Returns the expected type for elements within the [collectionLiteralExpression]
 *
 * TODO: It seems like a bug in the analysis API that this is required: KT-76480, KT-83737
 */
context(_: KaSession)
private fun getAnnotationLiteralExpectedType(
    collectionLiteralExpression: KtCollectionLiteralExpression,
): KaType? {
    // If the literal has an expected type, then the expected type inside the literal is the
    // array element type.
    return collectionLiteralExpression.expectedType?.arrayElementType
}

context(_: KaSession)
private fun getEqualityExpectedType(
    nameExpression: KtElement,
    binaryExpression: KtBinaryExpression,
): KaType? {
    val isEqualityCheck = when (binaryExpression.operationToken) {
        KtTokens.EQEQ, KtTokens.EXCLEQ,
        KtTokens.EQEQEQ, KtTokens.EXCLEQEQEQ -> true

        else -> false
    }
    if (!isEqualityCheck) return null

    val left = binaryExpression.left
        ?: return null
    val right = binaryExpression.right
        ?: return null

    val expression = when {
        PsiTreeUtil.isAncestor(binaryExpression.left, nameExpression, false) -> right
        PsiTreeUtil.isAncestor(binaryExpression.right, nameExpression, false) -> left
        else -> null
    }

    return expression?.expressionType
        ?.takeUnless { it is KaErrorType }
        ?.withNullability(true)
}

context(_: KaSession)
private fun computePreferredSubtype(positionContext: KotlinNameReferencePositionContext): KaClassType? {
    fun KtBinaryExpressionWithTypeRHS.isAsOrSafeAs(): Boolean {
        val operationElementType = operationReference.getReferencedNameElementType()
        return operationElementType == KtTokens.AS_KEYWORD || operationElementType == KtTokens.AS_SAFE
    }

    return when (positionContext) {
        is KotlinTypeNameReferencePositionContext -> {
            val typeReferenceOwner = positionContext.typeReference?.parent
            if (typeReferenceOwner?.parent?.parent is KtCatchClause) {
                // Prefer Throwables in catch clauses
                typeCreator.classType(StandardClassIds.Throwable) as? KaClassType
            } else {
                val leftHandExpression = when (typeReferenceOwner) {
                    is KtIsExpression -> typeReferenceOwner.leftHandSide
                    is KtBinaryExpressionWithTypeRHS if typeReferenceOwner.isAsOrSafeAs() -> typeReferenceOwner.left
                    else -> null
                }
                leftHandExpression?.getPreferredSealedType()
            }
        }

        else -> null
    }
}

// For `is` and `as` operations we want to prefer sealed inheritors
context(_: KaSession)
private fun KtExpression.getPreferredSealedType(): KaClassType? {
    val comparisonType = expressionType as? KaClassType ?: return null
    if (comparisonType.symbol.modality != KaSymbolModality.SEALED) return null
    return comparisonType
}

context(_: KaSession)
private fun computeSymbolToSkip(positionContext: KotlinNameReferencePositionContext): KaSymbol? = when (positionContext) {
    is KotlinWithSubjectEntryPositionContext -> (positionContext.subjectExpression as? KtSimpleNameExpression)
        ?.tryResolveSymbols()
        ?.symbols
        ?.singleOrNull()

    else -> null
}

context(_: KaSession)
private fun computeActualReceiverTypes(
    positionContext: KotlinNameReferencePositionContext,
    scopeContext: KaScopeContext,
): List<List<KaType>> {
    fun implicitReceivers(): List<KaImplicitReceiver> = when (positionContext) {
        // Implicit receivers do not match for this position completion context.
        is KotlinSuperReceiverNameReferencePositionContext -> emptyList()
        else -> scopeContext.implicitReceivers
    }

    return CallableMetadataProvider.calculateActualReceiverTypes(
        explicitReceiver = positionContext.explicitReceiver,
        implicitReceivers = ::implicitReceivers,
    )
}

private fun Set<ImportPath>.hasImport(name: FqName): Boolean {
    return ImportPath(name, false) in this || ImportPath(name.parent(), true) in this
}
