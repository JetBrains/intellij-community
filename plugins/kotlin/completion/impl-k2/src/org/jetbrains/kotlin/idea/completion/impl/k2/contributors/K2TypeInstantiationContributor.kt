// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.completion.impl.k2.contributors

import com.intellij.codeInsight.completion.CompletionType
import com.intellij.lang.jvm.JvmModifier
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.util.containers.ContainerUtil
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.javaInterop.namedClassSymbol
import org.jetbrains.kotlin.analysis.api.scopes.memberScope
import org.jetbrains.kotlin.analysis.api.session.canBeAnalysed
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaClassLikeSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolVisibility
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeAliasSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.findClassLike
import org.jetbrains.kotlin.analysis.api.symbols.samConstructor
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaDefinitelyNotNullType
import org.jetbrains.kotlin.analysis.api.types.KaStandardTypeClassIds
import org.jetbrains.kotlin.analysis.api.types.KaStarTypeProjection
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeArgumentWithVariance
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType
import org.jetbrains.kotlin.analysis.api.types.KaTypeProjection
import org.jetbrains.kotlin.analysis.api.types.allSupertypes
import org.jetbrains.kotlin.analysis.api.types.defaultType
import org.jetbrains.kotlin.analysis.api.types.expandedSymbol
import org.jetbrains.kotlin.analysis.api.types.symbol
import org.jetbrains.kotlin.analysis.api.types.typeCreation.typeCreator
import org.jetbrains.kotlin.analysis.api.types.upperBoundIfFlexible
import org.jetbrains.kotlin.analysis.api.types.withNullability
import org.jetbrains.kotlin.builtins.jvm.JavaToKotlinClassMap
import org.jetbrains.kotlin.idea.base.analysis.api.utils.findSamSymbolOrNull
import org.jetbrains.kotlin.idea.base.projectStructure.languageVersionSettings
import org.jetbrains.kotlin.idea.base.psi.kotlinFqName
import org.jetbrains.kotlin.idea.base.util.isImported
import org.jetbrains.kotlin.idea.codeinsight.utils.isOpen
import org.jetbrains.kotlin.idea.completion.impl.k2.K2CompletionContributor
import org.jetbrains.kotlin.idea.completion.impl.k2.K2CompletionSectionContext
import org.jetbrains.kotlin.idea.completion.impl.k2.K2CompletionSetupScope
import org.jetbrains.kotlin.idea.completion.impl.k2.K2ContributorSectionPriority
import org.jetbrains.kotlin.idea.completion.impl.k2.LazyCompletionSessionProperty
import org.jetbrains.kotlin.idea.completion.impl.k2.allowsOnlyNamedArguments
import org.jetbrains.kotlin.idea.completion.impl.k2.availableTypeParameters
import org.jetbrains.kotlin.idea.completion.impl.k2.collectTypeParameters
import org.jetbrains.kotlin.idea.completion.impl.k2.contributors.K2TypeInstantiationContributor.InheritanceSubstitutionResult.SubstitutionNotPossible
import org.jetbrains.kotlin.idea.completion.impl.k2.contributors.K2TypeInstantiationContributor.InheritanceSubstitutionResult.SuccessfulSubstitution
import org.jetbrains.kotlin.idea.completion.impl.k2.contributors.K2TypeInstantiationContributor.InheritanceSubstitutionResult.UnresolvedParameter
import org.jetbrains.kotlin.idea.completion.impl.k2.contributors.helpers.KtSymbolWithOrigin
import org.jetbrains.kotlin.idea.completion.impl.k2.contributors.helpers.getAliasNameIfExists
import org.jetbrains.kotlin.idea.completion.impl.k2.isAfterRangeOperator
import org.jetbrains.kotlin.idea.completion.impl.k2.isUnifiableSubtypeOf
import org.jetbrains.kotlin.idea.completion.impl.k2.lookups.ImportStrategy
import org.jetbrains.kotlin.idea.completion.impl.k2.lookups.factories.KotlinFirLookupElementFactory
import org.jetbrains.kotlin.idea.completion.impl.k2.lookups.factories.KotlinFirLookupElementFactory.createAnonymousObjectLookupElement
import org.jetbrains.kotlin.idea.completion.impl.k2.lookups.factories.KotlinFirLookupElementFactory.createSamObjectLookupElement
import org.jetbrains.kotlin.idea.completion.impl.k2.weighers.ExpectedTypeWeigher
import org.jetbrains.kotlin.idea.completion.impl.k2.weighers.ExpectedTypeWeigher.matchesExpectedType
import org.jetbrains.kotlin.idea.completion.impl.k2.weighers.Weighers.applyWeighs
import org.jetbrains.kotlin.idea.imports.ImportMapper
import org.jetbrains.kotlin.idea.searching.inheritors.findAllInheritors
import org.jetbrains.kotlin.idea.util.positionContext.KotlinNameReferencePositionContext
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.platform.jvm.JvmPlatform
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.psiUtil.isAbstract

/**
 * This contributor is responsible for completing type instantiation items for Kotlin classes and objects.
 * Type instantiation items are:
 *   - Constructor invocations
 *   - Usages of objects matching the expected type (even though it technically is not a type instantiation)
 *   - Creating anonymous subclasses
 * It is split into two parts:
 *   1. Contributing type instantiation items that match exactly the expected type
 *   2. Completing type instantiation items for matching types that are proper subtypes of the expected type.
 * Note that 2. is only done in smart completion.
 *
 * This contributor overlaps in parts with the [K2ClassifierCompletionContributor], so it should be ensured
 * that no duplicate results are emitted because of it.
 */
internal class K2TypeInstantiationContributor : K2CompletionContributor<KotlinNameReferencePositionContext>(
    KotlinNameReferencePositionContext::class
) {

    context(_: KaSession, context: K2CompletionSectionContext<KotlinNameReferencePositionContext>)
    override fun shouldExecute(): Boolean {
        return !context.positionContext.isAfterRangeOperator() && !context.positionContext.allowsOnlyNamedArguments()
    }

    override fun K2CompletionSetupScope<KotlinNameReferencePositionContext>.isAppropriatePosition(): Boolean {
        // Cannot have type instantiation items when we have a receiver.
        return position.explicitReceiver == null
    }

    override fun K2CompletionSetupScope<KotlinNameReferencePositionContext>.registerCompletions() {
        completion("Exact Expected Type", priority = K2ContributorSectionPriority.HEURISTIC) {
            completeExactExpectedTypeMatch()
        }

        // We only add subtypes for smart completion
        if (completionContext.parameters.completionType != CompletionType.SMART) return
        completion("Subtypes", priority = K2ContributorSectionPriority.FROM_INDEX) {
            completeSubtypes()
        }
    }

    /**
     * Contains information about the expected class type.
     * In case of the expected type being a type parameter, the first class super type is used for [classType]
     * and the original type parameter is stored as the [typeParameterType].
     * In other cases, [typeParameterType] is null and [classType] is the class type.
     */
    private data class ExpectedClassType(
        val classType: KaClassType,
        val typeParameterType: KaTypeParameterType? = null,
    )

    /**
     * The expected types that are class types, without their nullability.
     * Type parameters are replaced with an upper bound class type if the user can choose a type for them.
     */
    private val K2CompletionSectionContext<*>.expectedClassTypes: List<ExpectedClassType> by LazyCompletionSessionProperty {
        contextOf<K2CompletionSectionContext<*>>().expectedTypes
            .mapNotNull { expectedType ->
                when (val type = expectedType.upperBoundIfFlexible().withNullability(false).unwrapDefinitelyNotNull()) {
                    is KaClassType -> ExpectedClassType(type)
                    is KaTypeParameterType -> type.symbol.findClassUpperBound()?.let {
                        ExpectedClassType(it, type)
                    }

                    else -> null
                }
            }.distinct()
    }

    /**
     * Searches super types of this type parameter for the first upper bound that is a class type.
     * Returns `null` if the only upper bound is `Any` to avoid too many matches.
     * Also returns `null` if the type parameter is available at the position, because no concrete class matches it.
     * This also excludes recursive calls, where the user could choose a type.
     */
    context(_: KaSession, context: K2CompletionSectionContext<*>)
    private fun KaTypeParameterSymbol.findClassUpperBound(
        visited: MutableSet<KaTypeParameterSymbol> = mutableSetOf()
    ): KaClassType? {
        if (this in context.availableTypeParameters || !visited.add(this)) return null

        return upperBounds.firstNotNullOfOrNull { upperBound ->
            val type = upperBound.upperBoundIfFlexible()
                .withNullability(false)
                .unwrapDefinitelyNotNull()

            when (type) {
                is KaClassType -> type.takeUnless { it.classId == KaStandardTypeClassIds.ANY }
                is KaTypeParameterType -> type.symbol.findClassUpperBound(visited)
                else -> null
            }
        }
    }

    private fun KaType.unwrapDefinitelyNotNull(): KaType = (this as? KaDefinitelyNotNullType)?.original ?: this

    /**
     * Returns a key that is equal for all [PsiElement]s of the same class.
     * Local classes do not have a fqName, so the element itself is the key.
     */
    context(_: KaSession)
    private fun getClassKey(symbolPsi: PsiElement): Any = getClassFqName(symbolPsi) ?: symbolPsi

    /**
     * Completes type instantiation items for the expected types.
     * This does not complete subtypes of the expected types, which is done in [completeSubtypes].
     */
    context(_: KaSession, context: K2CompletionSectionContext<KotlinNameReferencePositionContext>)
    private fun completeExactExpectedTypeMatch() {
        val completedClasses = mutableSetOf<Any>()
        for ((expectedType, typeParameterType) in context.expectedClassTypes) {
            val expectedSymbol = expectedType.symbol as? KaNamedClassSymbol ?: continue
            val symbolPsi = expectedSymbol.psi ?: continue

            val classKey = getClassKey(symbolPsi)
            if (classKey in completedClasses) continue

            val isCompleted = completeElementsForSymbol(
                symbolPsi = symbolPsi,
                expectedType = expectedType,
                expectedTypeParamMap = expectedType.getTypeParameterMapping(),
                typeParameterType = typeParameterType,
                alreadyResolvedSymbol = expectedSymbol,
            )
            if (isCompleted) completedClasses += classKey
        }
    }

    /**
     * Completes type instantiation items for matching types that are proper subtypes of one of the expected types.
     */
    context(_: KaSession, context: K2CompletionSectionContext<KotlinNameReferencePositionContext>)
    private fun completeSubtypes() {
        val expectedTypes = context.expectedClassTypes

        // An expected type can be a subtype of another expected type.
        // [completeExactExpectedTypeMatch] already completes it, unless its class does not match all upper bounds of the type parameter.
        val completedClasses = expectedTypes
            .filter { (classType, typeParameterType) ->
                typeParameterType == null || classType.symbol.isUnifiableSubtypeOf(typeParameterType)
            }.mapNotNullTo(mutableSetOf()) { type ->
                type.classType.symbol.psi?.let { getClassKey(it) }
            }

        for ((expectedType, typeParameterType) in expectedTypes) {
            // There would be too many results as every class would match
            if (expectedType.classId == KaStandardTypeClassIds.ANY) continue

            val expectedTypeParamMap = expectedType.getTypeParameterMapping()

            val inheritingClasses = expectedType.symbol.psi?.findAllInheritorsWithJavaAnalogs() ?: continue
            for (inheritor in inheritingClasses) {
                // A class can be a subtype of several expected types
                val classKey = getClassKey(inheritor)
                if (classKey in completedClasses) continue

                val isCompleted = completeElementsForSymbol(
                    symbolPsi = inheritor,
                    expectedType = expectedType,
                    expectedTypeParamMap = expectedTypeParamMap,
                    typeParameterType = typeParameterType,
                    isFromIndex = true,
                )
                if (isCompleted) completedClasses += classKey
            }
        }
    }

    /**
     * Completes the type instantiation items of the class [symbolPsi] that match the [expectedType].
     * If [typeParameterType] is not `null`, the class must also match the upper bounds of the type parameter.
     *
     * @return `true` if the class matches the [expectedType], so other expected types do not need to be checked for it
     */
    context(_: KaSession, context: K2CompletionSectionContext<KotlinNameReferencePositionContext>)
    private fun completeElementsForSymbol(
        symbolPsi: PsiElement,
        expectedType: KaClassType,
        expectedTypeParamMap: Map<KaTypeParameterSymbol, KaTypeProjection>,
        typeParameterType: KaTypeParameterType?,
        isFromIndex: Boolean = false,
        alreadyResolvedSymbol: KaNamedClassSymbol? = null
    ): Boolean {
        val fqName = getClassFqName(symbolPsi)
        val aliasName = fqName?.let { context.parameters.completionFile.getAliasNameIfExists(it) }
        val prefix = context.completionContext.prefixMatcher.prefix

        // The name fqName will be null for local classes because they do not have a fqName
        val className = aliasName ?: fqName?.shortName()
        val nameFilter = if (isFromIndex) context.completionContext.getIndexNameFilter() else context.completionContext.scopeNameFilter

        // Use prefix matcher to avoid resolving too many symbols
        // To match, the name needs to either start with the prefix or be the start of `object` in the case of anonymous objects
        if (!KtTokens.OBJECT_KEYWORD.value.startsWith(prefix) && (className != null && !nameFilter(className))) return false

        val canBeInherited = symbolPsi.canBeInherited()
        val canBeInstantiated = symbolPsi.canBeInstantiated()
        val isVisibleObject = symbolPsi.isVisibleObject()
        // Fast path of returning without resolving symbols
        if (!canBeInherited && !canBeInstantiated && !isVisibleObject) return false

        val symbol = alreadyResolvedSymbol ?: resolveClassSymbol(symbolPsi) ?: return false
        if (symbol.classKind == KaClassKind.ENUM_CLASS) {
            // Enum is not allowed to be instantiated
            return false
        }

        val kotlinAliasSymbolOrSelf = symbol.mapJavaToKotlinAliasOrSelf()
        if (typeParameterType != null && !kotlinAliasSymbolOrSelf.isUnifiableSubtypeOf(typeParameterType)) return false

        val substitutionResult = substituteTypeArgumentsToMatchExpectedSupertype(
            inheritorSymbol = kotlinAliasSymbolOrSelf,
            expectedSuperTypeParameterMapping = expectedTypeParamMap,
            expectedSuperType = expectedType,
        )

        val importStrategy = if (aliasName == null) {
            context.importStrategyDetector.detectImportStrategyForClassifierSymbol(kotlinAliasSymbolOrSelf)
        } else {
            // If we have an alias in scope, then we do not need to import anything, just use the alias name.
            ImportStrategy.DoNothing
        }

        // Note: These if statements are not necessarily mutually exclusive, e.g., for open classes.
        if (isVisibleObject && substitutionResult !is SubstitutionNotPossible) {
            addObjectLookupElement(
                symbol = symbol,
                importingStrategy = importStrategy,
                aliasName = aliasName,
            )
        }

        if (canBeInherited && substitutionResult !is SubstitutionNotPossible) {
            val typeArgs = when (substitutionResult) {
                is SuccessfulSubstitution -> substitutionResult.typeArguments
                UnresolvedParameter -> null // show the result, but let user complete type arguments
            }

            addAnonymousObjectLookupElement(
                symbol = kotlinAliasSymbolOrSelf,
                typeArguments = typeArgs,
                importingStrategy = importStrategy,
                aliasName = aliasName
            )

            // For now, we only show the SAM element if there are no required type arguments that need to be inserted.
            // Otherwise, we might be in a situation where the user both needs to complete the type arguments and
            // possibly name the parameters of the lambda.
            if (typeArgs != null) {
                addSamObjectLookupElement(
                    symbol = kotlinAliasSymbolOrSelf,
                    importingStrategy = importStrategy,
                    aliasName = aliasName,
                )
            }
        }

        if (canBeInstantiated && substitutionResult !is SubstitutionNotPossible) {
            val typeArgsRequired = when (substitutionResult) {
                // If symbol == expectedType.symbol, the type arguments will be inferred correctly and can be omitted
                is SuccessfulSubstitution -> substitutionResult.typeArguments.isNotEmpty() && kotlinAliasSymbolOrSelf != expectedType.symbol
                UnresolvedParameter -> true
            }
            addConstructorCallLookupElements(
                symbol = kotlinAliasSymbolOrSelf,
                inputTypeArgumentsAreRequired = typeArgsRequired,
                importStrategy = importStrategy,
                aliasName = aliasName,
            )
        }

        return substitutionResult !is SubstitutionNotPossible
    }

    /**
     * Given an [expectedSuperType] with its corresponding [expectedSuperTypeParameterMapping], this function calculates
     * a mapping of the [inheritorSymbol]'s type parameters so that when applied will result in a type that will
     * be a subtype of the [expectedSuperType].
     * If it is not possible to instantiate the [inheritorSymbol] in such a way, then the function returns [SubstitutionNotPossible].
     * If there are unresolved type parameters or there are multiple ways to instantiate the symbol,
     * then the function returns [UnresolvedParameter].
     *
     * Note: this does not work in all cases and there are more complex cases that are not covered.
     * These cases will return [UnresolvedParameter] as a safe behavior which is sufficient for now.
     */
    context(_: KaSession, context: K2CompletionSectionContext<KotlinNameReferencePositionContext>)
    private fun substituteTypeArgumentsToMatchExpectedSupertype(
        inheritorSymbol: KaClassLikeSymbol,
        expectedSuperTypeParameterMapping: Map<KaTypeParameterSymbol, KaTypeProjection>,
        expectedSuperType: KaClassType,
    ): InheritanceSubstitutionResult {
        if (expectedSuperType.expandedSymbol == inheritorSymbol.expandedSymbolOrSelf) {
            val typeArguments = expectedSuperType.typeArguments

            if (typeArguments.any { it.hasUnavailableTypeParameter() }) return UnresolvedParameter

            return SuccessfulSubstitution(typeArguments.map { it.upperBoundIfFlexible() })
        }


        val superType = inheritorSymbol.defaultType.allSupertypes.firstOrNull { it.symbol == expectedSuperType.symbol }
                as? KaClassType ?: return SubstitutionNotPossible
        if (!inheritorSymbol.isUnifiableSubtypeOf(expectedSuperType)) return SubstitutionNotPossible

        val superTypeMapping = superType.getTypeParameterMapping()

        // Create a reverse mapping from super type
        val reverseSuperTypeMapping = buildList {
            for ((preImage, image) in superTypeMapping) {
                val imageType = image.type
                if (imageType !is KaTypeParameterType) continue
                add(imageType.symbol to preImage)
            }
        }.groupBy({ it.first }) { it.second }

        // Example:
        // superSymbolParameterMapping: Comparable<String> => in T -> String
        // reverseSuperTypeMapping: Foo<T> : Comparable<T> => T -> in T
        // Now compose the reverseSuperTypeMapping and the superSymbolParameterMapping
        val mappedTypeArgs = inheritorSymbol.typeParameters.map { typeParamSymbol ->
            // Note: there might be multiple results here, which is fine as long as all the results
            // map to a _single_ result in the end.
            val reverseTypes = reverseSuperTypeMapping[typeParamSymbol] ?: return UnresolvedParameter
            val mappedTypes = reverseTypes.mapTo(mutableSetOf()) { expectedSuperTypeParameterMapping[it] }
            // Only take the result if it maps to a single output type in the end
            val singleMappedType = mappedTypes.distinctBy { it?.type }.singleOrNull()
            singleMappedType?.upperBoundIfFlexible() ?: return UnresolvedParameter
        }

        if (mappedTypeArgs.any { it.hasUnavailableTypeParameter() }) return UnresolvedParameter

        // Return the types that will be used to instantiate the type parameters in symbol.
        return SuccessfulSubstitution(mappedTypeArgs)
    }

    /**
     * Returns whether [this] type argument contains a type parameter that cannot be used at the current position.
     * The user has to fill in such a type argument.
     */
    context(_: KaSession, context: K2CompletionSectionContext<*>)
    private fun KaTypeProjection.hasUnavailableTypeParameter(): Boolean =
        type?.collectTypeParameters().orEmpty().any { it !in context.availableTypeParameters }

    /**
     * Given the type, returns a map of how the corresponding symbol's type arguments are mapped
     * to instantiate the symbol to the type.
     */
    context(_: KaSession)
    private fun KaClassType.getTypeParameterMapping(): Map<KaTypeParameterSymbol, KaTypeProjection> {
        return symbol.typeParameters.zip(typeArguments).toMap()
    }

    context(_: KaSession, context: K2CompletionSectionContext<KotlinNameReferencePositionContext>)
    private fun addAnonymousObjectLookupElement(
        symbol: KaClassLikeSymbol,
        typeArguments: List<KaTypeProjection>?,
        importingStrategy: ImportStrategy,
        aliasName: Name?
    ) {
        val expandedSymbol = symbol.expandedSymbolOrSelf as? KaNamedClassSymbol ?: return
        val classKind = expandedSymbol.classKind
        if (classKind.isClass) {
            // For creating anonymous objects of open/abstract classes, we also
            // need to check that some constructor in the base class is visible to be called
            // by the inheriting class.
            val constructorSymbols = expandedSymbol.memberScope.constructors
                .filter {
                    it.visibility == KaSymbolVisibility.PROTECTED ||
                            context.visibilityChecker.isVisible(it, context.positionContext)
                }.toList()
            if (constructorSymbols.isEmpty()) return
        }

        val element = createAnonymousObjectLookupElement(symbol, classKind, typeArguments, importingStrategy, aliasName)
        element.matchesExpectedType = ExpectedTypeWeigher.MatchesExpectedType.MATCHES
        element.applyWeighs(KtSymbolWithOrigin(symbol))
        addElement(element)
    }

    context(_: KaSession, context: K2CompletionSectionContext<KotlinNameReferencePositionContext>)
    private fun addSamObjectLookupElement(
        symbol: KaClassLikeSymbol,
        importingStrategy: ImportStrategy,
        aliasName: Name?
    ) {
        val expandedSymbol = symbol.expandedSymbolOrSelf as? KaNamedClassSymbol ?: return
        if (expandedSymbol.classKind != KaClassKind.INTERFACE || !expandedSymbol.isFun) return
        val samFunction = expandedSymbol.findSamSymbolOrNull(useDeclaredMemberScope = false) ?: return
        val samConstructorSymbol = symbol.samConstructor ?: return

        val element = createSamObjectLookupElement(
            samInterfaceSymbol = symbol,
            samFunction = samFunction,
            samConstructorSymbol = samConstructorSymbol,
            inputTypeArgumentsAreRequired = false,
            importingStrategy = importingStrategy,
            aliasName = aliasName,
        )

        element.matchesExpectedType = ExpectedTypeWeigher.MatchesExpectedType.MATCHES
        element.applyWeighs(KtSymbolWithOrigin(symbol))
        addElement(element)
    }

    context(_: KaSession, context: K2CompletionSectionContext<KotlinNameReferencePositionContext>)
    private fun addObjectLookupElement(
        symbol: KaClassLikeSymbol,
        importingStrategy: ImportStrategy,
        aliasName: Name?
    ) {
        KotlinFirLookupElementFactory.createClassifierLookupElement(
            symbol = symbol,
            importingStrategy = importingStrategy,
            aliasName = aliasName,
        )?.let { element ->
            element.matchesExpectedType = ExpectedTypeWeigher.MatchesExpectedType.MATCHES
            element.applyWeighs(KtSymbolWithOrigin(symbol))
            addElement(element)
        }
    }

    context(_: KaSession, context: K2CompletionSectionContext<KotlinNameReferencePositionContext>)
    private fun addConstructorCallLookupElements(
        symbol: KaClassLikeSymbol,
        inputTypeArgumentsAreRequired: Boolean,
        importStrategy: ImportStrategy,
        aliasName: Name?
    ) {
        val originalClassOrSelf = symbol.expandedSymbolOrSelf
        if (originalClassOrSelf !is KaNamedClassSymbol) return
        val constructorSymbols = originalClassOrSelf.memberScope.constructors
            .filter { context.visibilityChecker.isVisible(it, context.positionContext) }
            .toList()

        if (originalClassOrSelf.isInner) {
            // TODO: we do not return inner classes from this contributor, but they are returned by other contributors
            return
        }

        KotlinFirLookupElementFactory.createConstructorCallLookupElement(
            containingSymbol = symbol,
            visibleConstructorSymbols = constructorSymbols,
            importingStrategy = importStrategy,
            aliasName = aliasName,
            inputTypeArgumentsAreRequired = inputTypeArgumentsAreRequired,
        )?.let { element ->
            element.matchesExpectedType = ExpectedTypeWeigher.MatchesExpectedType.MATCHES
            element.applyWeighs(KtSymbolWithOrigin(symbol))
            addElement(element)
        }
    }

    /**
     * Returns if the given [PsiElement] is an object that is visible at the position of the completion context, taking
     * into account visibility rules.
     */
    context(context: K2CompletionSectionContext<KotlinNameReferencePositionContext>)
    private fun PsiElement.isVisibleObject(): Boolean {
        if (this !is KtObjectDeclaration) return false
        return context.visibilityChecker.canBeVisible(this)
    }

    /**
     * Returns if the given [PsiElement] can potentially be instantiated at the position of the completion context, taking
     * into account visibility rules and whether the element allows instantiation at all.
     */
    context(context: K2CompletionSectionContext<KotlinNameReferencePositionContext>)
    private fun PsiElement.canBeInstantiated(): Boolean = when (this) {
        is KtClass -> context.visibilityChecker.canBeVisible(this) && !isAbstract()
        is PsiClass -> context.visibilityChecker.canBeVisible(this) && !hasModifier(JvmModifier.ABSTRACT) && !isInterface
        else -> false
    }

    /**
     * Returns if the given [PsiElement] can be inherted at the position of the completion context, taking
     * into account visibility rules and whether the element allows inheritance at all.
     */
    context(context: K2CompletionSectionContext<KotlinNameReferencePositionContext>)
    private fun PsiElement.canBeInherited(): Boolean = when (this) {
        is KtClass -> context.visibilityChecker.canBeVisible(this) &&
                (isOpen() || isAbstract()) && !isSealed()

        is PsiClass ->
            // For Java classes we only show results for abstract classes or interfaces to not
            // pollute the results too much because Java classes are open by default
            context.visibilityChecker.canBeVisible(this) && (isInterface || hasModifier(JvmModifier.ABSTRACT))

        else -> false
    }

    context(_: KaSession)
    private fun getClassFqName(psiElement: PsiElement): FqName? = when (psiElement) {
        is KtClassOrObject -> psiElement.fqName
        is PsiClass -> psiElement.kotlinFqName
        else -> null
    }

    context(_: KaSession)
    private fun resolveClassSymbol(psiElement: PsiElement): KaNamedClassSymbol? = when (psiElement) {
        is KtClassOrObject -> psiElement.symbol as? KaNamedClassSymbol
        is PsiClass -> psiElement.namedClassSymbol
        else -> null
    }

    private sealed interface InheritanceSubstitutionResult {
        object SubstitutionNotPossible : InheritanceSubstitutionResult
        object UnresolvedParameter : InheritanceSubstitutionResult
        class SuccessfulSubstitution(val typeArguments: List<KaTypeProjection>) : InheritanceSubstitutionResult
    }

    /**
     * Given the [FqName], if it is a Kotlin FqName that is mapped to a Java class (e.g., typealiases or `Throwable`),
     * returns the corresponding original Java PsiElement, or null otherwise.
     */
    context(_: KaSession)
    private fun FqName.mapToJavaElement(): PsiElement? {
        val mappedJavaType = JavaToKotlinClassMap.mapKotlinToJava(toUnsafe()) ?: return null
        return findClassLike(mappedJavaType)?.psi
    }

    private fun FqName.isImported(file: KtFile): Boolean = file.importDirectives.any { importDirective ->
        val importPath = importDirective.importPath ?: return@any false
        isImported(importPath, skipAliasedImports = false)
    }

    /**
     * Given the [KaClassLikeSymbol], if it is a JVM class mapped to a Kotlin class, returns
     * the corresponding Kotlin symbol. Otherwise, the original [KaClassLikeSymbol] is returned.
     */
    context(_: KaSession, context: K2CompletionSectionContext<KotlinNameReferencePositionContext>)
    private fun KaClassLikeSymbol.mapJavaToKotlinAliasOrSelf(): KaClassLikeSymbol {
        if (psi !is PsiClass) return this // not a Java class
        val javaFqName = classId?.asSingleFqName() ?: return this

        val apiVersion = context.completionContext.originalFile.languageVersionSettings.apiVersion
        val kotlinAliasFqName = ImportMapper.findCorrespondingKotlinFqName(javaFqName, apiVersion) ?: return this

        // If the Java class is imported explicitly in the file, do not map it to a Kotlin alias
        if (javaFqName.isImported(context.completionContext.originalFile)) return this

        return findClassLike(ClassId.topLevel(kotlinAliasFqName)) ?: this
    }

    /**
     * Returns a sequence of all inheritors of [this], taking into account that some classes
     * might be defined in Kotlin source code but actually do not exist during runtime on the JVM.
     * Such a case is `kotlin.Throwable`, which is defined as its own class in Kotlin stdlib source code,
     * unrelated to java.lang.Throwable, but will actually always be an instance of `java.lang.Throwable` at runtime.
     *
     * Care is taken by this function to avoid duplicates caused by also returning the Java analogs.
     */
    context(session: KaSession)
    private fun PsiElement.findAllInheritorsWithJavaAnalogs(): Sequence<PsiElement> = sequence {
        val seenFqNames = mutableSetOf<FqName>()
        for (inheritor in findAllInheritors()) {
            if (!inheritor.canBeAnalysed()) continue
            yield(inheritor)
            ContainerUtil.addIfNotNull(seenFqNames, inheritor.kotlinFqName)
        }

        val componentPlatforms = session.useSiteModule.targetPlatform.componentPlatforms
        if (componentPlatforms.singleOrNull() !is JvmPlatform) {
            // The code below is only relevant for JVM
            return@sequence
        }

        // Since the above might not get all inheritors due to what is described in the description of this function,
        // we need to re-run finding the inheritors for the mapped java class.
        // Because this might lead to duplicates, we also filter out any duplicates here.
        val originalJavaPsi = kotlinFqName?.mapToJavaElement() ?: return@sequence

        for (inheritor in originalJavaPsi.findAllInheritors()) {
            if (!inheritor.canBeAnalysed()) continue
            if (inheritor.kotlinFqName in seenFqNames) continue
            yield(inheritor)
        }
    }
}

private val KaClassLikeSymbol.expandedSymbolOrSelf: KaClassLikeSymbol
    get() = (this as? KaTypeAliasSymbol)?.expandedType?.symbol ?: this

context(_: KaSession)
private fun KaTypeProjection.upperBoundIfFlexible(): KaTypeProjection = when(this) {
    is KaStarTypeProjection -> this
    is KaTypeArgumentWithVariance -> typeCreator.typeProjection(variance, type.upperBoundIfFlexible())
}
