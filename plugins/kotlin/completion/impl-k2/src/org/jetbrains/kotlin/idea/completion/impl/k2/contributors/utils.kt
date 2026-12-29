// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.completion.impl.k2.contributors

import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.completion.PrefixMatcher
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.codeInsight.lookup.LookupElementPresentation
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.registry.Registry
import org.jetbrains.kotlin.analysis.api.KaImplementationDetail
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.KaScopeKind
import org.jetbrains.kotlin.analysis.api.signatures.KaCallableSignature
import org.jetbrains.kotlin.analysis.api.signatures.KaFunctionSignature
import org.jetbrains.kotlin.analysis.api.signatures.KaVariableSignature
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaVariableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.containingDeclaration
import org.jetbrains.kotlin.analysis.api.symbols.markers.KaNamedSymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaIntersectionType
import org.jetbrains.kotlin.analysis.api.types.KaStarTypeProjection
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeArgumentWithVariance
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType
import org.jetbrains.kotlin.analysis.api.types.abbreviationOrSelf
import org.jetbrains.kotlin.analysis.api.types.allSupertypes
import org.jetbrains.kotlin.analysis.api.types.defaultType
import org.jetbrains.kotlin.analysis.api.types.expandedSymbol
import org.jetbrains.kotlin.analysis.api.types.isMarkedNullable
import org.jetbrains.kotlin.analysis.api.types.isSubtypeOf
import org.jetbrains.kotlin.analysis.api.types.lowerBoundIfFlexible
import org.jetbrains.kotlin.analysis.api.types.symbol
import org.jetbrains.kotlin.analysis.api.types.typeCreation.typeCreator
import org.jetbrains.kotlin.idea.base.analysis.KotlinK2CodeFragmentUtils
import org.jetbrains.kotlin.idea.base.analysis.api.utils.buildClassTypeWithStarProjections
import org.jetbrains.kotlin.idea.codeinsight.utils.StandardKotlinNames
import org.jetbrains.kotlin.idea.completion.KOTLIN_CAST_REQUIRED_COLOR
import org.jetbrains.kotlin.idea.completion.api.serialization.ensureSerializable
import org.jetbrains.kotlin.idea.completion.impl.k2.K2CompletionSectionContext
import org.jetbrains.kotlin.idea.completion.impl.k2.KotlinFirCompletionParameters
import org.jetbrains.kotlin.idea.completion.impl.k2.contributors.helpers.CallableMetadataProvider
import org.jetbrains.kotlin.idea.completion.impl.k2.contributors.helpers.KtSymbolWithOrigin
import org.jetbrains.kotlin.idea.completion.impl.k2.expectedTypesForTypeArguments
import org.jetbrains.kotlin.idea.completion.impl.k2.handlers.AdaptToExplicitReceiverInsertionHandler
import org.jetbrains.kotlin.idea.completion.impl.k2.handlers.addRequiredTypeArgumentsIfNecessary
import org.jetbrains.kotlin.idea.completion.impl.k2.handlers.qualifyContextSensitiveResolutionIfNecessary
import org.jetbrains.kotlin.idea.completion.impl.k2.hasNoExplicitReceiver
import org.jetbrains.kotlin.idea.completion.impl.k2.lookups.CallableInsertionOptions
import org.jetbrains.kotlin.idea.completion.impl.k2.lookups.factories.FunctionCallLookupObject
import org.jetbrains.kotlin.idea.completion.impl.k2.lookups.factories.FunctionLookupElementFactory
import org.jetbrains.kotlin.idea.completion.impl.k2.lookups.factories.KotlinFirLookupElementFactory
import org.jetbrains.kotlin.idea.completion.impl.k2.smartCastTypeForSymbol
import org.jetbrains.kotlin.idea.completion.impl.k2.weighers.CallableWeigher.callableWeight
import org.jetbrains.kotlin.idea.completion.impl.k2.weighers.Weighers.applyWeighs
import org.jetbrains.kotlin.idea.util.positionContext.KotlinTypeNameReferencePositionContext
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.name.StandardClassIds
import org.jetbrains.kotlin.psi.KtCodeFragment
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.resolve.constants.evaluate.CompileTimeType
import org.jetbrains.kotlin.types.Variance
import org.jetbrains.kotlin.util.OperatorNameConventions

context(_: KaSession, context: K2CompletionSectionContext<*>)
internal fun createCallableLookupElements(
    signature: KaCallableSignature<*>,
    options: CallableInsertionOptions,
    scopeKind: KaScopeKind? = null,
    presentableText: @NlsSafe String? = null, // TODO decompose
    withTrailingLambda: Boolean = false, // TODO find a better solution
    aliasName: Name? = null,
): Sequence<LookupElementBuilder> {
    val callableSymbol = signature.symbol
    val namedSymbol = when (callableSymbol) {
        is KaNamedSymbol -> callableSymbol
        is KaConstructorSymbol -> callableSymbol.containingDeclaration as? KaNamedClassSymbol
        else -> null
    } ?: return emptySequence()

    val shortName = namedSymbol.name
    val expectedTypes = context.expectedTypes
    val symbolWithOrigin = KtSymbolWithOrigin(callableSymbol, scopeKind)

    val smartCastType = getSmartCastTypeForPresentation(signature, expectedTypes, scopeKind)

    return sequence {
        KotlinFirLookupElementFactory.createCallableLookupElement(
            name = shortName,
            signature = signature,
            options = options,
            expectedTypes = context.expectedTypesForTypeArguments,
            aliasName = aliasName,
            smartCastType = smartCastType,
        ).let { yield(it) }

        if (withTrailingLambda && signature is KaFunctionSignature<*>) {
            FunctionLookupElementFactory.createLookupWithTrailingLambda(
                shortName = shortName,
                signature = signature,
                options = options,
                aliasName = aliasName,
            )?.let { yield(it) }
        }

        if (namedSymbol is KaNamedFunctionSymbol &&
            signature is KaFunctionSignature<*> &&
            // Only offer bracket operators after dot, not for safe access or implicit receivers
            context.parameters.position.parent?.parent is KtDotQualifiedExpression
        ) {
            createOperatorLookupElement(context.expectedTypesForTypeArguments, signature, options, namedSymbol)?.let { yield(it) }
        }
    }.map { builder ->
        if (presentableText == null) builder
        else builder.withPresentableText(presentableText)
    }.map { lookup ->
        if (!context.isPositionInsideImportOrPackageDirective) {
            lookup.callableWeight = CallableMetadataProvider.getCallableMetadata(
                signature = signature,
                scopeKind = scopeKind,
                actualReceiverTypes = context.actualReceiverTypes,
                isFunctionalVariableCall = callableSymbol is KaVariableSymbol
                        && lookup.`object` is FunctionCallLookupObject,
            )
        }

        lookup.applyWeighs(symbolWithOrigin)
            .addRequiredTypeArgumentsIfNecessary(context.positionContext)
            .qualifyContextSensitiveResolutionIfNecessary(context.positionContext)
            .applyKindToPresentation()
    }
}

/**
 * The smart cast type returned by [smartCastTypeForSymbol] potentially returns an intersection type, which
 * is not suitable to be displayed to the user.
 * This function attempts to return the most relevant conjunct of the intersection type
 * given the [expectedTypes], one of which needs to be matched.
 *
 * If the [signature]'s type is already a type matching one of the [expectedTypes], no smart cast is necessary
 * and null will be returned.
 */
context(_: KaSession, context: K2CompletionSectionContext<*>)
private fun getSmartCastTypeForPresentation(
    signature: KaCallableSignature<*>,
    expectedTypes: List<KaType>,
    scopeKind: KaScopeKind?,
): KaType? {
    if (signature !is KaVariableSignature<*> || expectedTypes.isEmpty()) return null
    if (expectedTypes.any { signature.returnType.isSubtypeOf(it) }) return null

    val type = smartCastTypeForSymbol(signature.symbol, signature.returnType, scopeKind) ?: return null
    return when (type) {
        is KaIntersectionType -> type.conjuncts.firstOrNull { conjunct -> expectedTypes.any { conjunct.isSubtypeOf(it) } }
        else -> type.takeIf { expectedTypes.any { type.isSubtypeOf(it) } }
    }
}

// todo move to the corresponding assignment
private fun LookupElementBuilder.applyKindToPresentation(): LookupElementBuilder = when (callableWeight?.kind) {
    // Make the text bold if it's an immediate member of the receiver
    CallableMetadataProvider.CallableKind.THIS_CLASS_MEMBER,
    CallableMetadataProvider.CallableKind.THIS_TYPE_EXTENSION -> bold()

    // Make the text gray
    CallableMetadataProvider.CallableKind.RECEIVER_CAST_REQUIRED -> {
        val presentation = LookupElementPresentation().apply {
            renderElement(this)
        }

        withTailText(presentation.tailText, true)
            .withItemTextForeground(KOTLIN_CAST_REQUIRED_COLOR)
    }

    else -> this
}

context(_: KaSession)
internal fun createOperatorLookupElement(
    expectedTypes: List<KaType>,
    signature: KaFunctionSignature<*>,
    options: CallableInsertionOptions,
    namedSymbol: KaNamedFunctionSymbol,
): LookupElementBuilder? {
    if (!namedSymbol.isOperator) return null

    val operatorString = when (namedSymbol.name) {
        OperatorNameConventions.GET, OperatorNameConventions.SET -> "[]"
        OperatorNameConventions.INVOKE -> "()"
        else -> return null
    }
    return KotlinFirLookupElementFactory.createBracketOperatorLookupElement(
        operatorName = Name.identifier(operatorString),
        signature = signature,
        options = options,
        expectedTypes = expectedTypes,
    )
}

internal fun KotlinTypeNameReferencePositionContext.allowsClassifiersAndPackagesForPossibleExtensionCallables(
    parameters: KotlinFirCompletionParameters,
    prefixMatcher: PrefixMatcher,
): Boolean {
    return !this.hasNoExplicitReceiver()
            || parameters.invocationCount > 0
            || prefixMatcher.prefix.firstOrNull()?.isLowerCase() != true
}

internal fun LookupElementBuilder.adaptToExplicitReceiver(
    receiver: KtElement,
    typeText: String,
): LookupElement = withInsertHandler(
    AdaptToExplicitReceiverInsertionHandler(
        insertHandler = insertHandler?.ensureSerializable(),
        receiverTextRangeStart = receiver.textRange.startOffset,
        receiverTextRangeEnd = receiver.textRange.endOffset,
        receiverText = receiver.text,
        typeText = typeText,
    )
)

internal fun isRuntimeTypeEvaluatorAvailable(context: K2CompletionSectionContext<*>) =
    (context.parameters.originalFile as? KtCodeFragment)
        ?.getCopyableUserData(KotlinK2CodeFragmentUtils.RUNTIME_TYPE_EVALUATOR_K2) != null

@OptIn(KaImplementationDetail::class)
context(kaSession: KaSession)
internal fun KtExpression.evaluateRuntimeKaType(): KaType? {
    val expr = this
    val containingFile = containingFile as? KtCodeFragment
    val runtimeTypeEvaluator = containingFile?.getCopyableUserData(KotlinK2CodeFragmentUtils.RUNTIME_TYPE_EVALUATOR_K2)
    return runtimeTypeEvaluator?.invoke(expr)?.restore(kaSession)
}

/**
 * Returns [this] type adapted for casting in a code fragment.
 * Each type argument is adapted with [toNameableCodeFragmentCastType].
 * Type arguments that cannot be used in code fragment casts are replaced with star projections.
 * The function keeps all other type arguments.
 */
context(_: KaSession)
internal fun KaType.toCodeFragmentCastType(): KaType? {
    val type = abbreviationOrSelf
    val symbol = type.symbol ?: return null
    val typeArguments = (type as? KaClassType)?.typeArguments.orEmpty()
    if (typeArguments.size != symbol.typeParameters.size) return buildClassTypeWithStarProjections(symbol)
    return typeCreator.classType(symbol) {
        for (typeArgument in typeArguments) {
            val argumentType = (typeArgument as? KaTypeArgumentWithVariance)?.type?.toNameableCodeFragmentCastType()
            if (typeArgument is KaTypeArgumentWithVariance && argumentType != null) {
                typeArgument(typeArgument.variance, argumentType)
            } else {
                typeArgument(starTypeProjection())
            }
        }
    }
}

/**
 * Returns [this] type if it can be used in a cast in a code fragment (see [canBeNamedInCodeFragmentCast]).
 * Otherwise, returns [this] type without flexible types (see [withoutFlexibleTypes]) if that type can be used.
 * Returns `null` otherwise.
 */
context(_: KaSession)
private fun KaType.toNameableCodeFragmentCastType(): KaType? {
    if (canBeNamedInCodeFragmentCast()) return this
    return withoutFlexibleTypes().takeIf {
        it.canBeNamedInCodeFragmentCast()
    }
}

/**
 * Returns [this] type with each flexible type replaced by its lower bound, also in the nested type arguments.
 * For example, the platform type `(Mutable)List<String!>!` becomes `MutableList<String>`.
 */
context(_: KaSession)
private fun KaType.withoutFlexibleTypes(): KaType {
    val type = lowerBoundIfFlexible()
    if (type !is KaClassType || type.typeArguments.isEmpty()) return type
    return typeCreator.classType(type.symbol) {
        isMarkedNullable = type.isMarkedNullable
        for (typeArgument in type.typeArguments) {
            when (typeArgument) {
                is KaStarTypeProjection -> typeArgument(typeArgument)
                is KaTypeArgumentWithVariance -> typeArgument(typeArgument.variance, typeArgument.type.withoutFlexibleTypes())
            }
        }
    }
}

/**
 * Returns whether [this] type can be used as is in a cast in a code fragment.
 * This is the case if the type and all nested type arguments
 * - are a class type or a star projection (no flexible types allowed)
 * - do not mention any type parameters (only star projections or concrete types)
 * - are not an anonymous object type
 */
private fun KaType.canBeNamedInCodeFragmentCast(): Boolean =
    this is KaClassType &&
            (symbol as? KaClassSymbol)?.classKind != KaClassKind.ANONYMOUS_OBJECT &&
            typeArguments.all { it is KaStarTypeProjection || it.type?.canBeNamedInCodeFragmentCast() == true }

/**
 * Based on the [runtimeType] of an expression, checks which type parameters the [declaredType] of the expression forces,
 * to be some type and substitutes the type parameters in the [runtimeType] with the forced types.
 * For example: For `val b: Base<String> = Derived()` and `class Derived<T> : Base<T>()`, the result is `Derived<String>`.
 * A type parameter of the runtime class that the [declaredType] does not force stays a type parameter.
 * The [declaredType] does not force a type parameter if its class declares the matching parameter as `in` or `out`,
 * or if the supertype uses the type parameter as `T?`.
 */
context(_: KaSession)
internal fun inferRuntimeTypeArguments(runtimeType: KaType, declaredType: KaType): KaType {
    val runtimeClass = (runtimeType as? KaClassType)?.symbol as? KaClassSymbol ?: return runtimeType
    val runtimeSupertypes = (sequenceOf(runtimeClass.defaultType) + runtimeClass.defaultType.allSupertypes)
        .mapNotNull { it.lowerBoundIfFlexible() as? KaClassType }
        .toList()
    val declaredClassTypes = (sequenceOf(declaredType) + declaredType.allSupertypes)
        .mapNotNull { it.lowerBoundIfFlexible() as? KaClassType }

    val inferredTypes = mutableMapOf<Name, KaType>()
    for (declaredClassType in declaredClassTypes) {
        val declaredClass = declaredClassType.expandedSymbol ?: continue
        val superType = runtimeSupertypes.firstOrNull { it.expandedSymbol == declaredClass } ?: continue
        superType.typeArguments.zip(declaredClassType.typeArguments).forEachIndexed { index, (superTypeArgument, declaredTypeArgument) ->
            if (declaredClass.typeParameters.getOrNull(index)?.variance != Variance.INVARIANT) return@forEachIndexed
            val parameterType = superTypeArgument.type?.lowerBoundIfFlexible() as? KaTypeParameterType
            if (parameterType == null || parameterType.isMarkedNullable) return@forEachIndexed
            val declaredArgumentType = (declaredTypeArgument as? KaTypeArgumentWithVariance)
                ?.takeIf { it.variance == Variance.INVARIANT }
                ?.type ?: return@forEachIndexed
            inferredTypes.putIfAbsent(parameterType.name, declaredArgumentType)
        }
    }
    if (inferredTypes.isEmpty()) return runtimeType

    return typeCreator.classType(runtimeClass) {
        for (typeParameter in runtimeClass.typeParameters) {
            invariantTypeArgument(inferredTypes[typeParameter.name] ?: typeParameterType(typeParameter))
        }
    }
}

/**
 * Represents a [callableId] that has a variable number of generic parameters (variadic).
 * For completion, we want to group these as a single completion item to not clutter up the list
 * with often 25+ nearly identical results.
 *
 * We use the [representativeNumberOfValueArguments] as a performance measure to only show the completion item with
 * this number of arguments. This callable will be shown with the [renderedParameters] instead of its original parameter list.
 * All other callables with the same [callableId] but different number of arguments will be filtered out.
 */
internal class VariadicCallable(
    val callableId: CallableId,
    val renderedParameters: String,
    val representativeNumberOfValueArguments: Int,
)


/**
 * For performance reason, we statically register the variadic callables we want to group
 */
private val variadicCallableIds: Map<CallableId, VariadicCallable> = listOf(
    VariadicCallable(
        callableId = CallableId(StandardKotlinNames.context.parent(), StandardKotlinNames.context.shortName()),
        renderedParameters = "(a: A, ..., block: context(A, ...) () -> R)",
        representativeNumberOfValueArguments = 2,
    )
).associateBy { it.callableId }

/**
 * Returns a [VariadicCallable] in case the signature represents a registered variadic callable
 * found within [variadicCallableIds], otherwise returns `null`.
 */
internal fun KaCallableSignature<*>.toMatchingVariadicCallableOrNull(): VariadicCallable? {
    val callableId = callableId ?: return null
    return variadicCallableIds[callableId]
}

/**
 * Returns true if the [signature] belongs to a [VariadicCallable] that should be shown based on
 * [VariadicCallable.representativeNumberOfValueArguments] (i.e., it does have the representative number of arguments).
 * Returns true for non-variadic callables.
 */
context(_: KaSession)
internal fun isRepresentativeOrNonVariadicCallable(signature: KaCallableSignature<*>): Boolean {
    val variadicCallableId = signature.toMatchingVariadicCallableOrNull() ?: return true
    val functionSymbol = signature.symbol as? KaNamedFunctionSymbol ?: return true

    return variadicCallableId.representativeNumberOfValueArguments == functionSymbol.valueParameters.size
}

context(context: K2CompletionSectionContext<*>)
internal fun shouldShowElementsFromIndex(): Boolean {
    val prefix = context.prefixMatcher.prefix
    val completionType = context.completionContext.parameters.completionType

    return prefix.isNotEmpty() || completionType == CompletionType.SMART
}

/**
 * Returns the name filter for the index lookup of classifiers, top-level callables, object members and enum entries without a receiver.
 * For a prefix with fewer characters than the registry key `kotlin.k2.completion.index.min.prefix.length` says,
 * the filter accepts only a name of the prefix length that [prefixMatcher] matches.
 * Then the function also registers a restart of the completion on each change of the prefix.
 * An explicit second invocation, which is not a rerun, and a long enough prefix get [nameFilter].
 */
context(context: K2CompletionSectionContext<*>)
internal fun indexNameFilterForPrefixLength(
    nameFilter: (Name) -> Boolean,
    prefixMatcher: PrefixMatcher = context.prefixMatcher,
): (Name) -> Boolean {
    val prefix = prefixMatcher.prefix
    val minPrefixLength = Registry.intValue("kotlin.k2.completion.index.min.prefix.length", 1)
    if (prefix.isEmpty() || prefix.length >= minPrefixLength) return nameFilter
    if (context.parameters.invocationCount >= 2 && !context.parameters.isRerun) return nameFilter

    context.sink.restartCompletionOnAnyPrefixChange()
    return { name -> !name.isSpecial && name.identifier.length == prefix.length && prefixMatcher.prefixMatches(name.identifier) }
}

/**
 * A map of [ClassId]s that can be used in compile time evaluation, together with their [CompileTimeType].
 */
internal val COMPILE_TIME_TYPES: Map<ClassId, CompileTimeType> = mapOf(
    StandardClassIds.Byte to CompileTimeType.BYTE,
    StandardClassIds.Short to CompileTimeType.SHORT,
    StandardClassIds.Int to CompileTimeType.INT,
    StandardClassIds.Long to CompileTimeType.LONG,
    StandardClassIds.UByte to CompileTimeType.UBYTE,
    StandardClassIds.UShort to CompileTimeType.USHORT,
    StandardClassIds.UInt to CompileTimeType.UINT,
    StandardClassIds.ULong to CompileTimeType.ULONG,
    StandardClassIds.Double to CompileTimeType.DOUBLE,
    StandardClassIds.Float to CompileTimeType.FLOAT,
    StandardClassIds.Char to CompileTimeType.CHAR,
    StandardClassIds.Boolean to CompileTimeType.BOOLEAN,
    StandardClassIds.String to CompileTimeType.STRING,
    StandardClassIds.Any to CompileTimeType.ANY,
)