// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.

package org.jetbrains.kotlin.idea.completion.impl.k2.weighers

import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.openapi.util.Key
import kotlinx.serialization.Serializable
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.KaScopeKind
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaEnumEntrySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeAliasSymbol
import org.jetbrains.kotlin.analysis.api.symbols.isSubClassOf
import org.jetbrains.kotlin.analysis.api.types.KaStandardTypeClassIds
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType
import org.jetbrains.kotlin.analysis.api.types.classId
import org.jetbrains.kotlin.analysis.api.types.expandedSymbol
import org.jetbrains.kotlin.analysis.api.types.isMarkedNullable
import org.jetbrains.kotlin.analysis.api.types.isNullable
import org.jetbrains.kotlin.analysis.api.types.isSubtypeOf
import org.jetbrains.kotlin.analysis.api.types.lowerBoundIfFlexible
import org.jetbrains.kotlin.analysis.api.types.typeCreation.typeCreator
import org.jetbrains.kotlin.analysis.api.types.upperBoundIfFlexible
import org.jetbrains.kotlin.analysis.api.types.withNullability
import org.jetbrains.kotlin.idea.base.analysis.api.utils.isPossiblySubTypeOf
import org.jetbrains.kotlin.idea.codeinsight.utils.isEnum
import org.jetbrains.kotlin.idea.codeinsight.utils.isNullableAnyType
import org.jetbrains.kotlin.idea.completion.KeywordLookupObject
import org.jetbrains.kotlin.idea.completion.impl.k2.K2CompletionSectionContext
import org.jetbrains.kotlin.idea.completion.impl.k2.asFreeTypeParameterType
import org.jetbrains.kotlin.idea.completion.impl.k2.availableTypeParameters
import org.jetbrains.kotlin.idea.completion.impl.k2.collectTypeParameters
import org.jetbrains.kotlin.idea.completion.impl.k2.contributors.helpers.KtSymbolWithOrigin
import org.jetbrains.kotlin.idea.completion.impl.k2.isUnifiableSubtypeOf
import org.jetbrains.kotlin.idea.completion.impl.k2.lookups.factories.NamedArgumentLookupObject
import org.jetbrains.kotlin.idea.completion.impl.k2.smartCastTypeForSymbol
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.UserDataProperty


internal object ExpectedTypeWeigher : KotlinLookupElementWeigher("kotlin.expected.type"), KotlinSectionContextWeigher {

    override fun weigh(element: LookupElement): MatchesExpectedType =
        element.matchesExpectedType ?: MatchesExpectedType.NON_TYPABLE

    context(_: KaSession, sectionContext: K2CompletionSectionContext<*>)
    override fun addWeight(lookupElement: LookupElement, symbolWithOrigin: KtSymbolWithOrigin<*>?) {
        val symbol = symbolWithOrigin?.symbol

        // The expected type was already set elsewhere, we prefer these results
        if (lookupElement.matchesExpectedType != null) return

        // In case of flexible types, we choose the upper bound here to be more lenient for weighing purposes
        val expectedTypes = sectionContext.expectedTypes.map { it.upperBoundIfFlexible() }

        lookupElement.matchesExpectedType = when {
            symbol != null -> expectedTypes.minOfOrNull {
                symbol.matchesExpectedType(it, symbolWithOrigin.scopeKind)
            } ?: MatchesExpectedType.NON_TYPABLE

            lookupElement.`object` is NamedArgumentLookupObject -> MatchesExpectedType.MATCHES
            lookupElement.`object` is KeywordLookupObject -> expectedTypes.mapNotNull {
                keywordMatchesExpectedType(lookupElement.lookupString, it)
            }.minOrNull()

            else -> null
        }
    }

    context(_: KaSession, _: K2CompletionSectionContext<*>)
    private fun KaSymbol.matchesExpectedType(expectedType: KaType, scopeKind: KaScopeKind?): MatchesExpectedType {
        // If the symbol is a Typealias, we want to use the original symbol for matching the expected type
        val expandedSymbol = (this as? KaTypeAliasSymbol)?.expandedType?.expandedSymbol ?: this
        return when {
            expandedSymbol is KaEnumEntrySymbol && expectedType.isEnum() && expandedSymbol.returnType.isSubtypeOf(expectedType) ->
                MatchesExpectedType.MATCHES_PREFERRED

            expandedSymbol is KaClassSymbol && expectedType.expandedSymbol?.let { expandedSymbol == it || expandedSymbol.isSubClassOf(it) } == true ->
                MatchesExpectedType.MATCHES

            expandedSymbol !is KaCallableSymbol -> MatchesExpectedType.NON_TYPABLE

            expectedType.classId == KaStandardTypeClassIds.UNIT -> MatchesExpectedType.MATCHES
            else -> {
                val originalType = expandedSymbol.returnType
                val smartCastType = smartCastTypeForSymbol(this, originalType, scopeKind)
                val actualType = smartCastType ?: originalType
                val bestMatch = MatchesExpectedType.matches(actualType, expectedType)
                val freeTypeParameterType = expectedType.asFreeTypeParameterType()

                when (bestMatch) {
                    MatchesExpectedType.MATCHES_IGNORING_TYPE_ARGUMENTS -> {
                        if (expandedSymbol.matchesWithInferredTypeArguments(actualType, expectedType)) {
                            MatchesExpectedType.MATCHES
                        } else {
                            bestMatch
                        }
                    }

                    MatchesExpectedType.NOT_MATCHES if freeTypeParameterType != null -> {
                        matchFreeTypeParameter(actualType.lowerBoundIfFlexible(), freeTypeParameterType, callable = expandedSymbol)
                    }

                    else -> bestMatch
                }
            }
        }
    }

    /**
     * Checks whether type arguments can be inferred for this callable that make its [actualType] a subtype of the [expectedType].
     * For example, `listOf(): List<T>` matches `List<String>`.
     *
     * This function returns `false` if the [actualType] depends on the receiver, for example for `Iterable<T>.filter(): List<T>`.
     */
    context(_: KaSession, sectionContext: K2CompletionSectionContext<*>)
    private fun KaCallableSymbol.matchesWithInferredTypeArguments(actualType: KaType, expectedType: KaType): Boolean {
        val typeParametersInReceiver = receiverParameter?.returnType?.collectTypeParameters().orEmpty()
        val dependsOnReceiver = actualType.collectTypeParameters().any { typeParameter ->
            if (typeParameter in typeParameters) {
                typeParameter in typeParametersInReceiver
            } else {
                // The type parameter belongs to the containing class, so the dispatch receiver has its type argument.
                typeParameter !in sectionContext.availableTypeParameters
            }
        }
        if (dependsOnReceiver) return false

        return actualType.isUnifiableSubtypeOf(expectedType, declaration = this)
    }

    /**
     * Returns how the [actualType] of an expression without a declaration, such as `this` or `true`, matches the [expectedType].
     */
    context(_: KaSession, _: K2CompletionSectionContext<*>)
    internal fun matchExpressionType(actualType: KaType, expectedType: KaType): MatchesExpectedType {
        val bestMatch = MatchesExpectedType.matches(actualType, expectedType)
        if (bestMatch != MatchesExpectedType.NOT_MATCHES) return bestMatch

        val freeTypeParameterType = expectedType.asFreeTypeParameterType() ?: return bestMatch
        return matchFreeTypeParameter(actualType, freeTypeParameterType, callable = null)
    }

    /**
     * Returns how the [actualType] of the [callable] matches the [expectedType] if the [expectedType]
     * is not determined due to being an uninferred type parameter.
     * For example, `String` matches `T` in the call of `fun <T : CharSequence> consume(item: T)`.
     *
     * The [callable] is `null` if the [actualType] is the type of an expression without a declaration.
     */
    context(_: KaSession, _: K2CompletionSectionContext<*>)
    private fun matchFreeTypeParameter(
        actualType: KaType,
        expectedType: KaTypeParameterType,
        callable: KaCallableSymbol?,
    ): MatchesExpectedType {
        // These types match everything, but we should not give them priority.
        if (actualType.classId == KaStandardTypeClassIds.NOTHING || callable?.canReturnAnything(actualType) == true) {
            return MatchesExpectedType.NOT_MATCHES
        }

        // The upper bounds are a cheap check to avoid unification for most types.
        // The upper bounds of a Java type parameter are flexible types, which do not have a class symbol.
        val nonNullableActualType = actualType.withNullability(false)
        val upperBounds = expectedType.symbol.upperBounds.map { it.upperBoundIfFlexible() }
        if (upperBounds.any { !nonNullableActualType.isPossiblySubTypeOf(it) }) {
            return MatchesExpectedType.NOT_MATCHES
        }

        val hasNullabilityMismatch = actualType.isNullable && !expectedType.isNullable
        val allUpperBoundsAreAny = upperBounds.all { it.classId == KaStandardTypeClassIds.ANY }
        return when {
            allUpperBoundsAreAny && hasNullabilityMismatch -> MatchesExpectedType.MATCHES_WITHOUT_NULLABILITY
            allUpperBoundsAreAny -> MatchesExpectedType.MATCHES_UNBOUNDED_TYPE_PARAMETER
            !matchesUpperBounds(nonNullableActualType, expectedType, callable) -> MatchesExpectedType.MATCHES_IGNORING_TYPE_ARGUMENTS
            hasNullabilityMismatch -> MatchesExpectedType.MATCHES_WITHOUT_NULLABILITY
            else -> MatchesExpectedType.MATCHES
        }
    }

    context(_: KaSession, _: K2CompletionSectionContext<*>)
    private fun matchesUpperBounds(actualType: KaType, expectedType: KaTypeParameterType, callable: KaCallableSymbol?): Boolean {
        if (callable != null) {
            return callable.matchesWithInferredTypeArguments(actualType, expectedType)
        }
        return actualType.isUnifiableSubtypeOf(expectedType, declaration = null)
    }

    /**
     * Returns whether the [actualType] of this callable is a type parameter that
     * is determined solely by the expected type e.g. as in `fun <T> foo(): T`.
     */
    context(_: KaSession)
    private fun KaCallableSymbol.canReturnAnything(actualType: KaType): Boolean {
        if (actualType !is KaTypeParameterType || actualType.symbol !in typeParameters) return false
        return actualType.symbol !in receiverParameter?.returnType?.collectTypeParameters().orEmpty()
    }

    context(_: KaSession, _: K2CompletionSectionContext<*>)
    private fun keywordMatchesExpectedType(keyword: String, expectedType: KaType?): MatchesExpectedType? {
        if (expectedType == null) return null

        if (keyword == KtTokens.NULL_KEYWORD.value) {
            if (expectedType.isNullableAnyType()) {
                return MatchesExpectedType.MATCHES_PREFERRED
            }
            // `null` is not a subtype of the type parameter, but the user can choose a nullable type for it.
            if (expectedType.isNullable && expectedType.asFreeTypeParameterType() != null) {
                return MatchesExpectedType.MATCHES
            }
        }

        val actualType = keywordType(keyword) ?: return null
        return matchExpressionType(actualType, expectedType)
    }

    context(_: KaSession)
    private fun keywordType(keyword: String): KaType? = when (keyword) {
        KtTokens.NULL_KEYWORD.value -> typeCreator.classType(KaStandardTypeClassIds.NOTHING) {
            isMarkedNullable = true
        }

        KtTokens.TRUE_KEYWORD.value,
        KtTokens.FALSE_KEYWORD.value -> typeCreator.classType(KaStandardTypeClassIds.BOOLEAN)

        else -> null
    }

    internal var LookupElement.matchesExpectedType by UserDataProperty(Key<MatchesExpectedType>("MATCHES_EXPECTED_TYPE"))

    @Serializable
    enum class MatchesExpectedType {
        MATCHES_PREFERRED, // Matches and is also more likely to be something the user wants to use (e.g. enum entries when an enum is expected)
        MATCHES,

        /**
         * The expected type is a type parameter without an upper bound that the user can choose a type for, so every type matches it.
         */
        MATCHES_UNBOUNDED_TYPE_PARAMETER,

        /**
         * Actual type would match expected type if it was non-nullable.
         */
        MATCHES_WITHOUT_NULLABILITY,

        /**
         * Actual type would match the expected type if we ignore unsubstituted type parameters in the expected type.
         */
        MATCHES_IGNORING_TYPE_ARGUMENTS,
        NON_TYPABLE,
        NOT_MATCHES,
        ;

        companion object {

            /**
             * Checks if [actualType] could be a subtype of [expectedType] by replacing type parameters in [expectedType]
             * with star projections and ignoring nullability.
             * Returns false for cases where either type is just a type parameter because it would result in trivial matches.
             * See: [isPossiblySubTypeOf].
             *
             * In completion, we work with unsubstituted symbols where type parameters are not substituted.
             * This function provides a fast structural compatibility check (e.g., `List<Int>` matches `List<T>`, but not vice versa!)
             * that may produce false positives matches but avoids the performance cost of full constraint resolution.
             */
            context(_: KaSession)
            fun isPossiblySubtype(actualType: KaType, expectedType: KaType): Boolean {
                if (actualType is KaTypeParameterType) return false
                if (expectedType is KaTypeParameterType) return false
                return actualType.withNullability(false).isPossiblySubTypeOf(expectedType)
            }

            context(_: KaSession)
            fun matches(actualType: KaType, expectedType: KaType): MatchesExpectedType = when {
                // We exclude the Nothing type because it would match everything, but we should not give it priority.
                // The only exception where we should prefer is for the `null` constant, which will be of type `Nothing?`
                actualType.classId == KaStandardTypeClassIds.NOTHING && !actualType.isMarkedNullable -> NOT_MATCHES

                actualType.isSubtypeOf(expectedType) -> MATCHES

                // This matches for `null`, which should not ever be suggested for non-nullable expecte types
                actualType.classId == KaStandardTypeClassIds.NOTHING && actualType.isMarkedNullable && !expectedType.isNullable -> NOT_MATCHES

                actualType.withNullability(false).isSubtypeOf(expectedType) -> MATCHES_WITHOUT_NULLABILITY

                isPossiblySubtype(actualType, expectedType) -> MATCHES_IGNORING_TYPE_ARGUMENTS

                else -> NOT_MATCHES
            }
        }
    }
}

