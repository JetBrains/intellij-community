// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.completion.impl.k2

import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.KaScopeKind
import org.jetbrains.kotlin.analysis.api.components.compositeScope
import org.jetbrains.kotlin.analysis.api.symbols.KaClassLikeSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaDeclarationSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.typeParameters
import org.jetbrains.kotlin.analysis.api.types.KaCapturedType
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaDefinitelyNotNullType
import org.jetbrains.kotlin.analysis.api.types.KaFlexibleType
import org.jetbrains.kotlin.analysis.api.types.KaIntersectionType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType
import org.jetbrains.kotlin.analysis.api.types.createSubtypingUnificationSubstitutor
import org.jetbrains.kotlin.analysis.api.types.defaultType
import org.jetbrains.kotlin.analysis.api.types.isMarkedNullable
import org.jetbrains.kotlin.analysis.api.types.isSubtypeOf
import org.jetbrains.kotlin.analysis.api.types.typeCreation.typeCreator
import org.jetbrains.kotlin.analysis.api.types.upperBoundIfFlexible
import org.jetbrains.kotlin.idea.base.analysis.api.utils.isPossiblySubTypeOf
import org.jetbrains.kotlin.idea.codeinsight.utils.containsErrorType

/**
 * Checks whether [this] type of the suggested [declaration] can be a subtype of the [expectedType] at the position of the [context].
 * This function should be preferred over [isPossiblySubTypeOf] or [isSubtypeOf] for completion.
 * - [isSubtypeOf] treats free type parameters as fixed and excludes many types that could be a subtype in the [context]
 * - [isPossiblySubTypeOf] produces false positives because it allows anything to be passed to the type arguments
 *
 * Type parameters are considered free if the user can choose a type for them at the position of the [context], and fixed otherwise.
 * The type parameters of the [declaration] are always free, even if the position is inside the [declaration].
 * The [declaration] is `null` if [this] is the type of an expression without a declaration, such as `this` or `true`.
 *
 * Type arguments of the [expectedType] that contain an error type are ignored.
 * In an incomplete call, the type parameters of the called function that are not inferred yet appear as error types.
 * Ignoring them makes sure that we do not exclude results that could be valid in the completed call.
 *
 * [this] can differ from the declared type of the [declaration], for example because of a smart cast.
 */
context(_: KaSession, context: K2CompletionSectionContext<*>)
internal fun KaType.isUnifiableSubtypeOf(expectedType: KaType, declaration: KaDeclarationSymbol?): Boolean {
    // Unification always fails for error types.
    val typeWithoutErrors = expectedType.replaceErrorTypeArgumentsWithStarProjections()

    // We use `isPossiblySubTypeOf` first as a cheap check to avoid unification for most types that do not need it.
    // For some types, `isPossiblySubTypeOf` produces incorrect results so we skip it.
    val canUsePossiblySubtypeOf = typeWithoutErrors is KaClassType && (this is KaClassType || this is KaTypeParameterType)
    if (canUsePossiblySubtypeOf && !isPossiblySubTypeOf(typeWithoutErrors)) return false

    val substitutor = createSubtypingUnificationSubstitutor(
        listOf(this to typeWithoutErrors)
    ) { typeParameter ->
        typeParameter in declaration?.typeParameters.orEmpty() || typeParameter !in context.availableTypeParameters
    }
    return substitutor != null
}

/**
 * Replaces each type argument of [this] type that contains an error type with a star projection.
 */
context(_: KaSession)
private fun KaType.replaceErrorTypeArgumentsWithStarProjections(): KaType {
    val type = this
    if (type !is KaClassType || !type.containsErrorType()) return type

    return typeCreator.classType(type.symbol) {
        isMarkedNullable = type.isMarkedNullable
        for (typeArgument in type.typeArguments) {
            val containsErrorType = typeArgument.type?.containsErrorType() == true
            val fixedArgument = if (containsErrorType) starTypeProjection() else typeArgument

            typeArgument(fixedArgument)
        }
    }
}

/**
 * Checks whether type arguments exist for this class that make it a subtype of the [expectedType] at the current position.
 * See also [KaType.isUnifiableSubtypeOf].
 */
context(_: KaSession, _: K2CompletionSectionContext<*>)
internal fun KaClassLikeSymbol.isUnifiableSubtypeOf(expectedType: KaType): Boolean =
    defaultType.isUnifiableSubtypeOf(expectedType, declaration = this)

/**
 * Returns all type parameters that [this] type refers to, including the ones appearing
 * in the upper bounds of type parameters.
 */
context(_: KaSession)
internal fun KaType.collectTypeParameters(): Set<KaTypeParameterSymbol> = buildSet {
    collectTypeParametersTo(this)
}

context(_: KaSession)
private fun KaType.collectTypeParametersTo(result: MutableSet<KaTypeParameterSymbol>) {
    when (this) {
        is KaTypeParameterType -> if (result.add(symbol)) {
            symbol.upperBounds.forEach { it.collectTypeParametersTo(result) }
        }

        is KaClassType -> typeArguments.forEach { it.type?.collectTypeParametersTo(result) }
        is KaCapturedType -> projection.type?.collectTypeParametersTo(result)
        is KaDefinitelyNotNullType -> original.collectTypeParametersTo(result)
        is KaIntersectionType -> conjuncts.forEach { it.collectTypeParametersTo(result) }
        is KaFlexibleType -> {
            lowerBound.collectTypeParametersTo(result)
            upperBound.collectTypeParametersTo(result)
        }

        else -> {}
    }
}

/**
 * The type parameters that can be used at the position.
 */
internal val K2CompletionSectionContext<*>.availableTypeParameters: Set<KaTypeParameterSymbol> by LazyCompletionSessionProperty {
    contextOf<K2CompletionSectionContext<*>>().scopeContext
        .compositeScope { it is KaScopeKind.TypeParameterScope }
        .classifiers
        .filterIsInstance<KaTypeParameterSymbol>()
        .toSet()
}

/**
 * Returns [this] type if it is a type parameter that the user can choose a type for at the current position.
 */
context(_: KaSession, context: K2CompletionSectionContext<*>)
internal fun KaType.asFreeTypeParameterType(): KaTypeParameterType? =
    (this as? KaTypeParameterType)?.takeIf { it.symbol !in context.availableTypeParameters }

/**
 * The expected types that can determine the type arguments of a suggested function.
 *
 * A free type parameter cannot determine them, because its own type is inferred from the suggested function.
 * For example, `emptyList()` needs explicit type arguments in the call of `fun <T> consume(item: T)`.
 */
internal val K2CompletionSectionContext<*>.expectedTypesForTypeArguments: List<KaType> by LazyCompletionSessionProperty {
    contextOf<K2CompletionSectionContext<*>>().expectedTypes
        .filter { it.upperBoundIfFlexible().asFreeTypeParameterType() == null }
}
