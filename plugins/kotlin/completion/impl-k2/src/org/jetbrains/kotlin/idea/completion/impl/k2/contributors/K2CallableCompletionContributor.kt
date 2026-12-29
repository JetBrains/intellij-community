// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.completion.impl.k2.contributors

import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.lang.jvm.JvmModifier
import com.intellij.openapi.util.NlsSafe
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiEnumConstant
import com.intellij.psi.PsiField
import com.intellij.psi.PsiPrimitiveType
import com.intellij.psi.util.childrenOfType
import com.intellij.psi.util.parents
import com.intellij.util.containers.addIfNotNull
import com.intellij.util.containers.sequenceOfNotNull
import org.jetbrains.kotlin.KtNodeTypes
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.KaExtensionApplicabilityResult
import org.jetbrains.kotlin.analysis.api.components.KaScopeKind
import org.jetbrains.kotlin.analysis.api.components.KaScopeWithKindImpl
import org.jetbrains.kotlin.analysis.api.dataflow.smartCastInfo
import org.jetbrains.kotlin.analysis.api.expressions.expressionType
import org.jetbrains.kotlin.analysis.api.expressions.returnType
import org.jetbrains.kotlin.analysis.api.javaInterop.callableSymbol
import org.jetbrains.kotlin.analysis.api.lifetime.KaLifetimeOwner
import org.jetbrains.kotlin.analysis.api.lifetime.KaLifetimeToken
import org.jetbrains.kotlin.analysis.api.lifetime.withValidityAssertion
import org.jetbrains.kotlin.analysis.api.rendering.KaRenderer
import org.jetbrains.kotlin.analysis.api.rendering.renderToString
import org.jetbrains.kotlin.analysis.api.resolution.symbols
import org.jetbrains.kotlin.analysis.api.resolution.tryResolveSymbols
import org.jetbrains.kotlin.analysis.api.scopes.KaScope
import org.jetbrains.kotlin.analysis.api.scopes.asCompositeScope
import org.jetbrains.kotlin.analysis.api.scopes.declarationScope
import org.jetbrains.kotlin.analysis.api.scopes.memberScope
import org.jetbrains.kotlin.analysis.api.scopes.packageScope
import org.jetbrains.kotlin.analysis.api.scopes.scope
import org.jetbrains.kotlin.analysis.api.scopes.staticMemberScope
import org.jetbrains.kotlin.analysis.api.session.canBeAnalysed
import org.jetbrains.kotlin.analysis.api.signatures.KaCallableSignature
import org.jetbrains.kotlin.analysis.api.signatures.KaFunctionSignature
import org.jetbrains.kotlin.analysis.api.signatures.KaVariableSignature
import org.jetbrains.kotlin.analysis.api.signatures.asSignature
import org.jetbrains.kotlin.analysis.api.signatures.substitute
import org.jetbrains.kotlin.analysis.api.symbols.KaBackingFieldSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassifierSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaEnumEntrySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaJavaFieldSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaKotlinPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaLocalVariableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPackageSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolLocation
import org.jetbrains.kotlin.analysis.api.symbols.KaSyntheticJavaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.containingSymbol
import org.jetbrains.kotlin.analysis.api.symbols.fakeOverrideOriginal
import org.jetbrains.kotlin.analysis.api.symbols.receiverType
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.KaErrorType
import org.jetbrains.kotlin.analysis.api.types.KaIntersectionType
import org.jetbrains.kotlin.analysis.api.types.KaStandardTypeClassIds
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.allSupertypes
import org.jetbrains.kotlin.analysis.api.types.classId
import org.jetbrains.kotlin.analysis.api.types.defaultType
import org.jetbrains.kotlin.analysis.api.types.expandedSymbol
import org.jetbrains.kotlin.analysis.api.types.isDenotable
import org.jetbrains.kotlin.analysis.api.types.isSubtypeOf
import org.jetbrains.kotlin.analysis.api.types.lowerBoundIfFlexible
import org.jetbrains.kotlin.analysis.api.types.semanticallyEquals
import org.jetbrains.kotlin.analysis.api.types.symbol
import org.jetbrains.kotlin.analysis.api.types.withNullability
import org.jetbrains.kotlin.config.LanguageFeature
import org.jetbrains.kotlin.idea.base.analysis.api.utils.allOverriddenSymbolsWithSelf
import org.jetbrains.kotlin.idea.base.analysis.api.utils.collectReceiverTypesForExplicitReceiverExpression
import org.jetbrains.kotlin.idea.base.analysis.api.utils.isIgnoredExpectDeclaration
import org.jetbrains.kotlin.idea.base.analysis.api.utils.isJavaSourceOrLibrary
import org.jetbrains.kotlin.idea.base.analysis.api.utils.isPossiblySubTypeOf
import org.jetbrains.kotlin.idea.base.analysis.api.utils.resolveToExpandedSymbol
import org.jetbrains.kotlin.idea.base.projectStructure.languageVersionSettings
import org.jetbrains.kotlin.idea.base.psi.isInsideAnnotationEntryArgumentList
import org.jetbrains.kotlin.idea.codeinsight.utils.canBeUsedAsExtension
import org.jetbrains.kotlin.idea.codeinsight.utils.isEnum
import org.jetbrains.kotlin.idea.completion.impl.k2.K2CompletionSectionContext
import org.jetbrains.kotlin.idea.completion.impl.k2.K2CompletionSetupScope
import org.jetbrains.kotlin.idea.completion.impl.k2.K2ContributorSectionPriority
import org.jetbrains.kotlin.idea.completion.impl.k2.K2SimpleCompletionContributor
import org.jetbrains.kotlin.idea.completion.impl.k2.LazyCompletionSessionProperty
import org.jetbrains.kotlin.idea.completion.impl.k2.allowsOnlyNamedArguments
import org.jetbrains.kotlin.idea.completion.impl.k2.checkers.ApplicableExtension
import org.jetbrains.kotlin.idea.completion.impl.k2.context.getOriginalDeclarationOrSelf
import org.jetbrains.kotlin.idea.completion.impl.k2.contributors.helpers.CallableMetadataProvider
import org.jetbrains.kotlin.idea.completion.impl.k2.contributors.helpers.KtOutsideTowerScopeKinds
import org.jetbrains.kotlin.idea.completion.impl.k2.contributors.helpers.ShadowedCallablesFilter
import org.jetbrains.kotlin.idea.completion.impl.k2.contributors.helpers.collectLocalAndMemberNonExtensionsFromScopeContext
import org.jetbrains.kotlin.idea.completion.impl.k2.contributors.helpers.collectNonExtensionsForType
import org.jetbrains.kotlin.idea.completion.impl.k2.contributors.helpers.collectNonExtensionsFromScope
import org.jetbrains.kotlin.idea.completion.impl.k2.contributors.helpers.getAliasNameIfExists
import org.jetbrains.kotlin.idea.completion.impl.k2.contributors.helpers.staticScope
import org.jetbrains.kotlin.idea.completion.impl.k2.expectedTypesForTypeArguments
import org.jetbrains.kotlin.idea.completion.impl.k2.handlers.WithImportInsertionHandler
import org.jetbrains.kotlin.idea.completion.impl.k2.isAfterRangeOperator
import org.jetbrains.kotlin.idea.completion.impl.k2.lookups.CallableInsertionOptions
import org.jetbrains.kotlin.idea.completion.impl.k2.lookups.CallableInsertionStrategy
import org.jetbrains.kotlin.idea.completion.impl.k2.lookups.ImportStrategy
import org.jetbrains.kotlin.idea.completion.impl.k2.lookups.factories.FunctionInsertionHelper
import org.jetbrains.kotlin.idea.completion.impl.k2.weighers.CallableWeigher.callableWeight
import org.jetbrains.kotlin.idea.completion.reference
import org.jetbrains.kotlin.idea.core.NotPropertiesService
import org.jetbrains.kotlin.idea.util.positionContext.KDocLinkNamePositionContext
import org.jetbrains.kotlin.idea.util.positionContext.KotlinCallableReferencePositionContext
import org.jetbrains.kotlin.idea.util.positionContext.KotlinExpressionNameReferencePositionContext
import org.jetbrains.kotlin.idea.util.positionContext.KotlinInfixCallPositionContext
import org.jetbrains.kotlin.idea.util.positionContext.KotlinNameReferencePositionContext
import org.jetbrains.kotlin.idea.util.positionContext.KotlinWithSubjectEntryPositionContext
import org.jetbrains.kotlin.idea.util.withQualifiedNames
import org.jetbrains.kotlin.kdoc.psi.impl.KDocName
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.name.StandardClassIds
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.psiUtil.nextSiblingOfSameType
import org.jetbrains.kotlin.psi.psiUtil.parentsWithSelf
import org.jetbrains.kotlin.resolve.ArrayFqNames
import org.jetbrains.kotlin.resolve.constants.evaluate.canEvalOp
import kotlin.reflect.KClass

private val NOT_PROPERTIES = NotPropertiesService.DEFAULT.toSet()

/**
 * This contributor is responsible for emitting callable elements (e.g. properties, methods).
 * Implementations can emit different callables depending on the semantics of the [positionContextClass].
 */
internal abstract class K2AbstractCallableCompletionContributor<P : KotlinNameReferencePositionContext>(
    positionContextClass: KClass<P>,
) : K2SimpleCompletionContributor<P>(
    positionContextClass = positionContextClass,
    priority = K2ContributorSectionPriority.HEURISTIC,
) {

    context(_: KaSession, context: K2CompletionSectionContext<P>)
    protected open fun getImportStrategy(
        signature: KaCallableSignature<*>,
        isImportDefinitelyNotRequired: Boolean
    ): ImportStrategy =
        if (isImportDefinitelyNotRequired) {
            ImportStrategy.DoNothing
        } else {
            context.importStrategyDetector.detectImportStrategyForCallableSymbol(signature.symbol)
        }

    protected open fun getInsertionStrategy(signature: KaCallableSignature<*>): CallableInsertionStrategy =
        when (signature) {
            is KaFunctionSignature<*> -> CallableInsertionStrategy.AsCall
            else -> CallableInsertionStrategy.AsIdentifier
        }

    @KaExperimentalApi
    context(_: KaSession)
    protected open fun getInsertionStrategyForFunctionalVariables(
        applicabilityResult: KaExtensionApplicabilityResult.ApplicableAsFunctionalVariableCall,
    ): CallableInsertionStrategy? = CallableInsertionStrategy.AsCall

    context(_: KaSession, context: K2CompletionSectionContext<P>)
    private fun getOptions(
        signature: KaCallableSignature<*>,
        isImportDefinitelyNotRequired: Boolean = false
    ): CallableInsertionOptions = CallableInsertionOptions(
        getImportStrategy(signature, isImportDefinitelyNotRequired),
        getInsertionStrategy(signature)
    )

    context(_: KaSession)
    protected open fun filter(symbol: KaCallableSymbol): Boolean = !symbol.isIgnoredExpectDeclaration()

    // todo replace with a sealed hierarchy; too many arguments
    protected data class CallableWithMetadataForCompletion(
        private val _signature: KaCallableSignature<*>,
        val options: CallableInsertionOptions,
        val scopeKind: KaScopeKind? = null, // index
        val showReceiver: Boolean = false, // todo extract; only used for objects/enums/static members
        private val _explicitReceiverTypeHint: KaType? = null, // todo extract; only used for smart casts
        val aliasName: Name? = null
    ) : KaLifetimeOwner {
        override val token: KaLifetimeToken
            get() = _signature.token

        val signature: KaCallableSignature<*> get() = withValidityAssertion { _signature }

        val explicitReceiverTypeHint: KaType? get() = withValidityAssertion { _explicitReceiverTypeHint }

        context(_: KaSession)
        fun getItemText(): @NlsSafe String? {
            val callableId = signature.takeIf { showReceiver }
                ?.callableId
                ?: return null

            var className = callableId.className
                ?: return null

            // We do not want to use the reference shortener here as using it is expensive, but we want to
            // remove redundant companion object references cheaply in most cases.
            // This is good enough for the ItemText. When the item is inserted, the
            // reference shortener is used to do expensive full shortening correctly.
            if (className.shortNameOrSpecial().asString() == "Companion") {
                val containingSymbol = signature.symbol.containingSymbol
                if (containingSymbol is KaClassSymbol && containingSymbol.classKind == KaClassKind.COMPANION_OBJECT) {
                    className = className.parent()
                }
            }

            return "$className.${callableId.callableName}"
        }
    }

    private fun K2CompletionSectionContext<P>.isWithTrailingLambda(): Boolean =
        positionContext is KotlinExpressionNameReferencePositionContext

    context(_: KaSession, context: K2CompletionSectionContext<P>)
    private fun Sequence<CallableWithMetadataForCompletion>.createFilteredLookupElements(
        shadowedCallablesFilter: ShadowedCallablesFilter
    ): Sequence<LookupElement> =
        filterIfInsideAnnotationEntryArgument(context.positionContext.position, context.expectedTypes)
            .filter { hasRequiredContextArguments(it.signature) }
            .mapNotNull(shadowIfNecessary(context, shadowedCallablesFilter))
            .filter { isRepresentativeOrNonVariadicCallable(it.signature) }
            .filterNot(isUninitializedCallable(context))
            .flatMap { callableWithMetadata ->
                createCallableLookupElements(
                    signature = callableWithMetadata.signature,
                    options = callableWithMetadata.options,
                    scopeKind = callableWithMetadata.scopeKind,
                    presentableText = callableWithMetadata.getItemText(),
                    withTrailingLambda = context.isWithTrailingLambda(),
                    aliasName = callableWithMetadata.aliasName,
                ).map { builder ->
                    val receiver = context.positionContext.explicitReceiver ?: return@map builder

                    if (builder.callableWeight?.kind != CallableMetadataProvider.CallableKind.RECEIVER_CAST_REQUIRED)
                        return@map builder

                    val explicitReceiverTypeHint = callableWithMetadata.explicitReceiverTypeHint
                        ?.resolveDenotableConjunct(callableWithMetadata.signature.symbol)
                        ?: return@map builder

                    val castType = explicitReceiverTypeHint.toCodeFragmentCastType()
                        ?: return@map builder

                    builder.adaptToExplicitReceiver(
                        receiver = receiver,
                        typeText = KaRenderer.withQualifiedNames.renderToString(castType),
                    )
                }
            }

    private val K2CompletionSectionContext<P>.availableContextArgumentsCache: MutableMap<KaType, Boolean> by LazyCompletionSessionProperty {
        mutableMapOf()
    }

    /**
     * Checks whether the context parameters required by the [signature] are available in the [context].
     * Could lead to some erroneous results due to using [isPossiblySubTypeOf] for performance reason
     * and to avoid missing some results with free type variables.
     */
    context(_: KaSession, context: K2CompletionSectionContext<P>)
    protected open fun hasRequiredContextArguments(signature: KaCallableSignature<*>): Boolean {
        val parameters = signature.contextParameters
        if (parameters.isEmpty()) return true

        val implicitValues = context.scopeContext.implicitValues
        val availableContextArguments = context.availableContextArgumentsCache

        for (parameter in parameters) {
            val requiredType = parameter.returnType
            val hasArgument = availableContextArguments.getOrPut(requiredType) {
                implicitValues.any { it.type.isPossiblySubTypeOf(requiredType) }
            }
            if (!hasArgument) return false
        }

        return true
    }

    context(_: KaSession, context: K2CompletionSectionContext<P>)
    fun completeFromLocalScope(
        shadowedCallablesFilter: ShadowedCallablesFilter,
        forRuntimeType: Boolean
    ) {
        val positionContext = context.positionContext

        val receiver = positionContext.explicitReceiver
        if (receiver == null) return
        val elements = collectDotCompletionFromLocalScope(receiver, forRuntimeType = forRuntimeType)
        elements.createFilteredLookupElements(shadowedCallablesFilter)
            .forEach { addElement(it) }
    }

    context(_: KaSession, context: K2CompletionSectionContext<P>)
    private fun createAndFilterMetadataForMemberCallables(
        callables: Sequence<KaCallableSymbol>,
    ): Sequence<CallableWithMetadataForCompletion> = callables.filter { filter(it) }
        .filter { context.visibilityChecker.isVisible(it, context.positionContext) }
        .map { it.asSignature() }
        .map { signature ->
            CallableWithMetadataForCompletion(
                _signature = signature,
                options = getOptions(signature),
                showReceiver = true,
            )
        }

    /**
     * Returns all top-level callables from index, included nested ones, both from Java and Kotlin.
     * Applicable Kotlin callables are returned before Java ones.
     */
    context(_: KaSession, context: K2CompletionSectionContext<P>)
    private fun getAllTopLevelCallablesFromIndex(): Sequence<KaCallableSymbol> {
        val scopeNameFilter = indexNameFilterForPrefixLength(context.completionContext.getIndexNameFilter())
        val kotlinCallables = context.symbolFromIndexProvider.getKotlinCallableSymbolsByNameFilter(scopeNameFilter) {
            if (!context.visibilityChecker.canBeVisible(it)) return@getKotlinCallableSymbolsByNameFilter false
            // We should not show class members when we do not have a receiver.
            val containingSymbol = it.symbol.containingSymbol
            // non-static fields are defined either in the class body or the constructor
            (containingSymbol !is KaClassSymbol || containingSymbol.classKind.isObject) && containingSymbol !is KaConstructorSymbol
        }

        val javaCallables = context.symbolFromIndexProvider
            .getJavaCallablesByNameFilter(nameFilter = scopeNameFilter) {
                // We only show static members
                context.visibilityChecker.canBeVisible(it) && it.hasModifier(JvmModifier.STATIC)
            }

        return kotlinCallables + javaCallables
    }

    context(_: KaSession, context: K2CompletionSectionContext<P>)
    private fun completeWithoutReceiverFromIndex(): Sequence<CallableWithMetadataForCompletion> = sequence {
        val invocationCount = context.parameters.invocationCount
        val scopeContext = context.scopeContext


        if (shouldShowElementsFromIndex()) {
            val callablesFromIndex = if (invocationCount > 1) {
                getAllTopLevelCallablesFromIndex()
            } else {
                val nameFilter = indexNameFilterForPrefixLength(context.completionContext.getTopLevelCallableIndexNameFilter())
                context.symbolFromIndexProvider.getTopLevelCallableSymbolsByNameFilter(nameFilter) {
                    context.visibilityChecker.canBeVisible(it)
                }
            }
            yieldAll(createAndFilterMetadataForMemberCallables(callablesFromIndex))
        }

        val extensionDescriptors = collectExtensionsFromIndexAndResolveExtensionScope(
            receiverTypes = scopeContext.implicitReceivers.map { it.type },
            forRuntimeType = false
        )
        yieldAll(extensionDescriptors)
    }

    context(_: KaSession, context: K2CompletionSectionContext<P>)
    fun completeFromIndex(
        shadowedCallablesFilter: ShadowedCallablesFilter,
        forRuntimeType: Boolean
    ) {
        val positionContext = context.positionContext

        val receiver = positionContext.explicitReceiver
        val elements = if (receiver == null) {
            completeWithoutReceiverFromIndex()
        } else {
            collectDotCompletionFromIndex(receiver, forRuntimeType = forRuntimeType)
        }
        elements.createFilteredLookupElements(shadowedCallablesFilter)
            .forEach { addElement(it) }
    }

    context(_: KaSession, context: K2CompletionSectionContext<P>)
    protected open fun collectDotCompletionFromLocalScope(
        explicitReceiver: KtElement,
        showReceiver: Boolean = false,
        forRuntimeType: Boolean,
    ): Sequence<CallableWithMetadataForCompletion> {
        explicitReceiver as KtExpression

        return when (val symbol = explicitReceiver.reference()?.resolveToExpandedSymbol()) {
            is KaPackageSymbol -> collectDotCompletionForPackageReceiver(context, symbol)

            else -> sequence {
                if (symbol is KaNamedClassSymbol) {
                    yieldAll(collectDotCompletionFromStaticScope(context, symbol, showReceiver))
                }

                if (symbol !is KaNamedClassSymbol || symbol.canBeUsedAsReceiver) {
                    yieldAll(
                        collectDotCompletionForCallableReceiver(
                            explicitReceiver = explicitReceiver,
                            forRuntimeType = forRuntimeType
                        )
                    )
                }

                if (!showReceiver && this@K2AbstractCallableCompletionContributor is K2ChainCompletionContributor) {
                    context.sink.registerChainContributor(this@K2AbstractCallableCompletionContributor)
                }
            }
        }
    }

    /**
     * Collects all the receiver types at the position with the given [explicitReceiver],
     * see [collectReceiverTypesForExplicitReceiverExpression].
     * Additionally, if the receiver is a classifier and [receiverClass] is not null, the
     * type of the [receiverClass] is added too.
     */
    context(_: KaSession, context: K2CompletionSectionContext<P>)
    protected fun collectReceiverTypesIncludingClassQualifier(explicitReceiver: KtExpression): List<KaType> {
        return collectReceiverTypesForExplicitReceiverExpression(explicitReceiver) + listOfNotNull(context.receiverClass?.defaultType)
    }

    context(_: KaSession, context: K2CompletionSectionContext<P>)
    protected open fun collectDotCompletionFromIndex(
        explicitReceiver: KtElement,
        showReceiver: Boolean = false,
        forRuntimeType: Boolean,
    ): Sequence<CallableWithMetadataForCompletion> {
        explicitReceiver as KtExpression

        return when (val symbol = explicitReceiver.reference()?.resolveToExpandedSymbol()) {
            is KaPackageSymbol -> emptySequence()

            else -> sequence {
                if (symbol !is KaNamedClassSymbol || symbol.canBeUsedAsReceiver) {
                    val types = collectReceiverTypesIncludingClassQualifier(explicitReceiver)
                    yieldAll(
                        collectDotCompletionForCallableReceiverFromIndex(
                            typesOfPossibleReceiver = if (forRuntimeType) listOfNotNull(context.runtimeType) else types,
                            forRuntimeType = forRuntimeType
                        )
                    )
                }
            }
        }
    }

    protected val KaNamedClassSymbol.hasImportantStaticMemberScope: Boolean
        get() = classKind == KaClassKind.ENUM_CLASS ||
                origin.isJavaSourceOrLibrary() ||
                (psi as? KtClassOrObject)?.companionBlocks?.isNotEmpty() == true

    private val KaNamedClassSymbol.canBeUsedAsReceiver: Boolean
        get() = classKind.isObject || companionObject != null || (psi as? KtClassOrObject)?.companionBlocks?.isNotEmpty() == true

    context(_: KaSession)
    private fun collectDotCompletionForPackageReceiver(
        context: K2CompletionSectionContext<P>,
        packageSymbol: KaPackageSymbol,
    ): Sequence<CallableWithMetadataForCompletion> = packageSymbol.packageScope
        .callables(context.completionContext.scopeNameFilter)
        .filterNot { it.isExtension }
        .filter { context.visibilityChecker.isVisible(it, context.positionContext) }
        .filter { filter(it) }
        .map { (it.asSignature()) }
        .map { signature ->
            CallableWithMetadataForCompletion(
                _signature = signature,
                options = CallableInsertionOptions(
                    importingStrategy = ImportStrategy.DoNothing,
                    insertionStrategy = getInsertionStrategy(signature),
                ),
                scopeKind = KtOutsideTowerScopeKinds.PackageMemberScope,
            )
        }

    context(_: KaSession, context: K2CompletionSectionContext<P>)
    protected fun collectDotCompletionForCallableReceiver(
        explicitReceiver: KtExpression,
        forRuntimeType: Boolean
    ): Sequence<CallableWithMetadataForCompletion> = sequence {
        val receiverType = explicitReceiver.expressionType ?: return@sequence

        val callablesWithMetadata = collectDotCompletionForCallableReceiver(
            typesOfPossibleReceiver = listOfNotNull(if (forRuntimeType) context.runtimeType else receiverType),
            forRuntimeType = forRuntimeType
        )
        if (forRuntimeType) {
            val declaredClasses = receiverType.classesWithSupertypes()
            yieldAll(
                callablesWithMetadata.filterNot { it.signature.symbol.isOrOverridesMemberOf(declaredClasses) }
            )
        } else {
            yieldAll(callablesWithMetadata)
        }

        val smartCastInfo = explicitReceiver.smartCastInfo
            ?: return@sequence
        if (smartCastInfo.isStable) return@sequence
        val smartCastType = smartCastInfo.smartCastType
        val explicitReceiverTypeHint = smartCastType.takeIf { it.isDenotable }

        // Collect members available from unstable smartcast as well.
        val callablesWithMetadataFromUnstableSmartCast = collectDotCompletionForCallableReceiver(
            typesOfPossibleReceiver = listOf(smartCastType),
            forRuntimeType = false
        ) + collectDotCompletionForCallableReceiverFromIndex(
            typesOfPossibleReceiver = listOf(smartCastType),
            forRuntimeType = false
        )
        yieldAll(callablesWithMetadataFromUnstableSmartCast.map {
            if (explicitReceiverTypeHint != null) {
                // Only offer the hint if the type is denotable.
                it.copy(_explicitReceiverTypeHint = explicitReceiverTypeHint)
            } else {
                it
            }
        })
    }

    context(_: KaSession, context: K2CompletionSectionContext<P>)
    protected fun collectDotCompletionForCallableReceiver(
        typesOfPossibleReceiver: List<KaType>,
        forRuntimeType: Boolean
    ): Sequence<CallableWithMetadataForCompletion> = sequence {
        val nonExtensionMembers = typesOfPossibleReceiver.asSequence().flatMap { typeOfPossibleReceiver ->
            collectNonExtensionsForType(
                parameters = context.parameters,
                positionContext = context.positionContext,
                receiverType = typeOfPossibleReceiver,
                visibilityChecker = context.visibilityChecker,
                scopeNameFilter = context.completionContext.scopeNameFilter,
                symbolFilter = { filter(it) },
            ).map {
                it.createCallableWithMetadata(
                    scopeKind = KtOutsideTowerScopeKinds.TypeScope,
                    isImportDefinitelyNotRequired = true,
                    explicitReceiverTypeHint = if (forRuntimeType) context.runtimeType else null,
                )
            }
        }
        val extensionNonMembers = collectSuitableExtensions(
            explicitReceiverTypes = typesOfPossibleReceiver,
            forRuntimeType = forRuntimeType
        )

        yieldAll(nonExtensionMembers)
        yieldAll(extensionNonMembers)
    }

    /**
     * Returns the class of [this] type and the classes of all its supertypes.
     * For a type parameter type, the supertypes include the upper bounds of the type parameter.
     */
    context(_: KaSession)
    private fun KaType.classesWithSupertypes(): Set<KaClassSymbol> =
        (sequenceOf(this) + allSupertypes).mapNotNullTo(mutableSetOf()) { it.lowerBoundIfFlexible().expandedSymbol }

    /**
     * Returns true if [this] member of the runtime type is, or overrides any member of [declaredClasses].
     */
    context(_: KaSession)
    private fun KaCallableSymbol.isOrOverridesMemberOf(declaredClasses: Set<KaClassSymbol>): Boolean {
        if (isExtension) return false
        return allOverriddenSymbolsWithSelf.any { symbol -> symbol.containingSymbol in declaredClasses }
    }

    context(_: KaSession, context: K2CompletionSectionContext<P>)
    protected fun collectDotCompletionForCallableReceiverFromIndex(
        typesOfPossibleReceiver: List<KaType>,
        forRuntimeType: Boolean,
    ): Sequence<CallableWithMetadataForCompletion> {
        return collectExtensionsFromIndexAndResolveExtensionScope(
            receiverTypes = typesOfPossibleReceiver,
            forRuntimeType = forRuntimeType
        ).filter { filter(it.signature.symbol) }.asSequence()
    }

    context(_: KaSession)
    protected fun collectDotCompletionFromStaticScope(
        context: K2CompletionSectionContext<P>,
        symbol: KaNamedClassSymbol,
        showReceiver: Boolean,
    ): Sequence<CallableWithMetadataForCompletion> {
        if (!symbol.hasImportantStaticMemberScope) return emptySequence()

        val nonExtensions = collectNonExtensionsFromScope(
            parameters = context.parameters,
            positionContext = context.positionContext,
            scope = symbol.staticScope(withCompanionScope = false),
            visibilityChecker = context.visibilityChecker,
            scopeNameFilter = context.completionContext.scopeNameFilter,
        ) { filter(it) }

        return nonExtensions.map { signature ->
            CallableWithMetadataForCompletion(
                _signature = signature,
                options = CallableInsertionOptions(
                    importingStrategy = ImportStrategy.DoNothing,
                    insertionStrategy = getInsertionStrategy(signature),
                ),
                scopeKind = KtOutsideTowerScopeKinds.StaticMemberScope,
                showReceiver = showReceiver,
            )
        }
    }

    /**
     * If the position has an explicit receiver that is a reference to a class, returns the symbol of that class.
     * For example: `SomeClass.<caret>` will return the symbol of `SomeClass`.
     * However, if the call is a value rather than a reference to a classifier, returns null.
     */
    private val K2CompletionSectionContext<P>.receiverClass: KaClassifierSymbol? by LazyCompletionSessionProperty {
        val context = contextOf<K2CompletionSectionContext<P>>()
        val explicitReceiver = context.positionContext.explicitReceiver
        explicitReceiver?.reference()?.resolveToExpandedSymbol() as? KaClassifierSymbol
    }

    context(_: KaSession, context: K2CompletionSectionContext<P>)
    private fun collectExtensionsFromIndexAndResolveExtensionScope(
        receiverTypes: List<KaType>,
        forRuntimeType: Boolean
    ): Collection<CallableWithMetadataForCompletion> {
        if (receiverTypes.isEmpty()) return emptyList()

        val extensionsFromIndex = context.symbolFromIndexProvider.getExtensionCallableSymbolsByNameFilter(
            context.completionContext.scopeNameFilter,
            receiverTypes,
        ) { context.visibilityChecker.canBeVisible(it) && it.canBeAnalysed() }

        return extensionsFromIndex
            .filter { filter(it) }
            .filter { context.visibilityChecker.isVisible(it, context.positionContext) }
            .mapNotNull { checkApplicabilityAndSubstitute(context, it, forRuntimeType) }
            .let {
                ShadowedCallablesFilter.sortExtensions(it.toList(), receiverTypes)
            }.map { applicableExtension ->
                CallableWithMetadataForCompletion(
                    _signature = applicableExtension.signature,
                    options = applicableExtension.insertionOptions,
                    _explicitReceiverTypeHint = if (forRuntimeType) context.runtimeType else null,
                )
            }
    }

    context(_: KaSession, context: K2CompletionSectionContext<P>)
    private fun collectSuitableExtensions(
        explicitReceiverTypes: List<KaType>? = null,
        forRuntimeType: Boolean
    ): Sequence<CallableWithMetadataForCompletion> {
        val scopeContext = context.scopeContext
        val receiverTypes = (explicitReceiverTypes
            ?: scopeContext.implicitReceivers.map { it.type })
            .filterNot { it is KaErrorType }
        if (receiverTypes.isEmpty()) return emptySequence()

        return scopeContext.scopes
            .asSequence()
            .flatMap { scopeWithKind ->
                val suitableExtensions = collectSuitableExtensions(
                    scope = scopeWithKind.scope,
                    forRuntimeType = forRuntimeType
                ).toList()

                ShadowedCallablesFilter.sortExtensions(suitableExtensions, receiverTypes)
                    .map { extension ->
                        val aliasName = context.parameters.completionFile.getAliasNameIfExists(extension.signature.symbol)
                        CallableWithMetadataForCompletion(
                            _signature = extension.signature,
                            options = extension.insertionOptions,
                            scopeKind = scopeWithKind.kind,
                            aliasName = aliasName,
                            _explicitReceiverTypeHint = if (forRuntimeType) context.runtimeType else null,
                        )
                    }
            }
    }

    context(_: KaSession, context: K2CompletionSectionContext<P>)
    private fun collectSuitableExtensions(
        scope: KaScope,
        forRuntimeType: Boolean
    ): Sequence<ApplicableExtension> =
        scope.callables(context.completionContext.scopeNameFilter)
            .filter { it.canBeUsedAsExtension() }
            .filter { context.visibilityChecker.isVisible(it, context.positionContext) }
            .filter { filter(it) }
            .mapNotNull { callable -> checkApplicabilityAndSubstitute(context, callable, forRuntimeType) }

    context(_: KaSession)
    protected fun createApplicableExtension(
        signature: KaCallableSignature<*>,
        importingStrategy: ImportStrategy,
        insertionStrategy: CallableInsertionStrategy = getInsertionStrategy(signature),
    ): ApplicableExtension = ApplicableExtension(
        _signature = signature,
        insertionOptions = CallableInsertionOptions(importingStrategy, insertionStrategy),
    )

    /**
     * If [candidate] is applicable returns substituted signature and insertion options, otherwise, null.
     * When the extensionChecker from the [context] is null, no check is carried and applicability result is null.
     */
    context(_: KaSession)
    protected open fun checkApplicabilityAndSubstitute(
        context: K2CompletionSectionContext<P>,
        candidate: KaCallableSymbol,
        forRuntimeType: Boolean
    ): ApplicableExtension? {
        val explicitReceiver = context.positionContext.explicitReceiver
        if (candidate.isCompanion && context.receiverClass == null) {
            // Companion extensions can only be called on qualifiers, never on values or calls.
            // Passing them to the extension checker would cause an exception.
            return null
        }

        if (explicitReceiver is KtConstantExpression && explicitReceiver.iElementType == KtNodeTypes.NULL) {
            // Technically, we can call extension functions on `null` but the use case for this is basically non-existent.
            // It is much more likely the user wants to complete something else (commands, postfix), so we hide the extension results.
            return null
        }

        val extensionChecker = if (forRuntimeType) context.runtimeTypeExtensionChecker else context.extensionChecker
        val applicabilityResult = extensionChecker?.computeApplicability(candidate) as? KaExtensionApplicabilityResult.Applicable
            ?: return null

        val substitutor = applicabilityResult.substitutor
        return when (applicabilityResult) {
            is KaExtensionApplicabilityResult.ApplicableAsExtensionCallable -> {
                val signature = candidate.substitute(substitutor)
                createApplicableExtension(
                    signature = signature,
                    importingStrategy = context.importStrategyDetector.detectImportStrategyForCallableSymbol(symbol = signature.symbol)
                )
            }

            is KaExtensionApplicabilityResult.ApplicableAsFunctionalVariableCall -> {
                val insertionStrategy = getInsertionStrategyForFunctionalVariables(applicabilityResult)
                    ?: return null

                createApplicableExtension(
                    signature = candidate.substitute(substitutor), // do not run before null check
                    importingStrategy = context.importStrategyDetector.detectImportStrategyForCallableSymbol(
                        symbol = candidate,
                        isFunctionalVariableCall = true,
                    ),
                    insertionStrategy = insertionStrategy,
                )
            }
        }
    }

    /**
     * If the signature is that of certain synthetic java properties (e.g. `AtomicInteger.getAndIncrement`),
     * we do not want to use the synthetic property (e.g. `andIncrement`) because it would be unnatural as they are not real properties.
     * For these cases, this function will return the signature of the underlying Java getter instead.
     *
     * @see NotPropertiesService
     */
    context(_: KaSession)
    private fun KaCallableSignature<*>.getJavaGetterSignatureIfNotProperty(): KaCallableSignature<*>? {
        if (this !is KaVariableSignature<*>) return null
        val symbol = symbol
        if (symbol !is KaSyntheticJavaPropertySymbol || symbol.javaSetterSymbol != null) return null

        val fqName = symbol.javaGetterSymbol.callableId?.asSingleFqName()?.asString() ?: return null
        if (fqName !in NOT_PROPERTIES) return null
        return symbol.javaGetterSymbol.asSignature()
    }

    /**
     * Note, that [isImportDefinitelyNotRequired] should be set to true only if the callable is available without import, and it doesn't
     * require import or fully-qualified name to be resolved unambiguously.
     */
    context(_: KaSession, context: K2CompletionSectionContext<P>)
    protected fun KaCallableSignature<*>.createCallableWithMetadata(
        scopeKind: KaScopeKind,
        isImportDefinitelyNotRequired: Boolean = false,
        options: CallableInsertionOptions = getOptions(this, isImportDefinitelyNotRequired),
        aliasName: Name? = null,
        explicitReceiverTypeHint: KaType? = null,
    ): CallableWithMetadataForCompletion {
        val javaGetterIfNotProperty = this.getJavaGetterSignatureIfNotProperty()
        val optionsToUse = if (javaGetterIfNotProperty != null && options.insertionStrategy == CallableInsertionStrategy.AsIdentifier) {
            options.copy(insertionStrategy = CallableInsertionStrategy.AsCall)
        } else {
            options
        }
        return CallableWithMetadataForCompletion(
            _signature = javaGetterIfNotProperty ?: this,
            options = optionsToUse,
            scopeKind = scopeKind,
            aliasName = aliasName,
            _explicitReceiverTypeHint = explicitReceiverTypeHint,
        )
    }

    /**
     * In case type of the receiver is an intersection type (for `object : A(), B, C { ... }` the type is (`A & B & C`)),
     * we should pick the single conjunct that declares [symbol] and use that to generate a type hint.
     */
    context(_: KaSession)
    private fun KaType.resolveDenotableConjunct(symbol: KaCallableSymbol): KaType? {
        if (this !is KaIntersectionType) return this
        val expectedReceiverType = symbol.receiverType
            ?: (symbol.fakeOverrideOriginal.containingSymbol as? KaClassSymbol)?.defaultType
        val matching = expectedReceiverType?.let {
            conjuncts.firstOrNull { conjunct -> conjunct.isDenotable && conjunct.isSubtypeOf(it) }
        }
        return matching
    }

    private fun isUninitializedCallable(
        context: K2CompletionSectionContext<P>,
    ): (CallableWithMetadataForCompletion) -> Boolean {
        val uninitializedCallablesForPosition = buildSet<KtCallableDeclaration> {
            for (parent in context.positionContext.position.parents(withSelf = false)) {
                when (val grandParent = parent.parent) {
                    is KtParameter -> {
                        if (grandParent.defaultValue == parent) {
                            // Filter out the current parameter and all parameters initialized after the current one.
                            // In the following example:
                            // ```
                            // fun test(a, b: Int = <caret>, c: Int) {}
                            // ```
                            // `a` and `b` should not show up in completion.
                            val originalOrSelf = getOriginalDeclarationOrSelf(
                                declaration = grandParent,
                                originalKtFile = context.parameters.originalFile,
                            )
                            generateSequence(originalOrSelf) { it.nextSiblingOfSameType() }
                                .forEach(::add)
                        }
                    }

                    is KtProperty -> {
                        if (grandParent.initializer == parent) {
                            val declaration = getOriginalDeclarationOrSelf(
                                declaration = grandParent,
                                originalKtFile = context.parameters.originalFile,
                            )
                            add(declaration)
                        }
                    }
                }

                if (parent is KtDeclaration) break // we can use variable inside lambda or anonymous object located in its initializer
            }
        }

        return { callable: CallableWithMetadataForCompletion ->
            callable.signature.symbol.psi in uninitializedCallablesForPosition
        }
    }

    context(_: KaSession)
    private fun shadowIfNecessary(
        context: K2CompletionSectionContext<P>,
        shadowedCallablesFilter: ShadowedCallablesFilter
    ) = object : Function1<CallableWithMetadataForCompletion, CallableWithMetadataForCompletion?> {

        override fun invoke(callableWithMetadata: CallableWithMetadataForCompletion): CallableWithMetadataForCompletion? {
            val insertionOptions = callableWithMetadata.options
            val (excludeFromCompletion, newImportStrategy) = shadowedCallablesFilter.excludeFromCompletion(
                callableSignature = callableWithMetadata.signature,
                options = insertionOptions,
                scopeKind = callableWithMetadata.scopeKind,
                importStrategyDetector = context.importStrategyDetector,
            ) {
                !FunctionInsertionHelper.functionCanBeCalledWithoutExplicitTypeArguments(it, context.expectedTypesForTypeArguments)
            }

            return if (excludeFromCompletion) null
            else if (newImportStrategy == null) callableWithMetadata
            else callableWithMetadata.copy(options = insertionOptions.copy(importingStrategy = newImportStrategy))
        }
    }

    context(_: KaSession)
    private fun Sequence<CallableWithMetadataForCompletion>.filterIfInsideAnnotationEntryArgument(
        position: PsiElement,
        expectedTypes: List<KaType>,
    ): Sequence<CallableWithMetadataForCompletion> {
        if (!position.isInsideAnnotationEntryArgumentList()) return this

        val isIntrinsicConstEvaluationEnabled =
            position.languageVersionSettings.supportsFeature(LanguageFeature.IntrinsicConstEvaluation)

        return filter { callableWithMetadata ->
            val symbol = callableWithMetadata.signature.symbol

            if (symbol.hasConstEvaluationAnnotation()) return@filter true
            if (isIntrinsicConstEvaluationEnabled && symbol.isCompileTimeBuiltin()) return@filter true

            when (symbol) {
                is KaJavaFieldSymbol -> symbol.isStatic && symbol.isVal && symbol.hasPrimitiveOrStringReturnType()
                is KaKotlinPropertySymbol -> symbol.isConst
                is KaEnumEntrySymbol -> true
                is KaNamedFunctionSymbol -> {
                    val isArrayOfCall = symbol.callableId?.asSingleFqName() in ArrayFqNames.ARRAY_CALL_FQ_NAMES

                    isArrayOfCall && (expectedTypes.isEmpty() || expectedTypes.any { symbol.returnType.isPossiblySubTypeOf(it) })
                }

                else -> false
            }
        }
    }

    context(_: KaSession)
    private fun KaJavaFieldSymbol.hasPrimitiveOrStringReturnType(): Boolean =
        (psi as? PsiField)?.type is PsiPrimitiveType || returnType.classId == KaStandardTypeClassIds.STRING

    context(_: KaSession)
    private fun KaCallableSymbol.hasConstEvaluationAnnotation(): Boolean =
        annotations.any { it.classId == StandardClassIds.Annotations.IntrinsicConstEvaluation }

    /**
     * Checks whether the symbol can be used for compile-time constants.
     */
    context(_: KaSession)
    private fun KaCallableSymbol.isCompileTimeBuiltin(): Boolean {
        val callableId = when (this) {
            is KaNamedFunctionSymbol -> callableId
            is KaPropertySymbol -> fakeOverrideOriginal.callableId
            else -> null
        } ?: return false

        val valueParameters = (this as? KaNamedFunctionSymbol)?.valueParameters.orEmpty()
        if (valueParameters.size > 1) return false
        val firstParameter = valueParameters.firstOrNull()

        // Only overloads of the supported functions that take at most one compile-time type can be used.
        val firstParameterCompileTimeType = firstParameter?.let {
            // A parameter that is not a compile time type cannot be used compile-time constants.
            COMPILE_TIME_TYPES[it.returnType.classId] ?: return false
        }
        val receiverClassId = (containingSymbol as? KaClassSymbol)?.classId ?: receiverType?.classId
        val receiverCompileTimeType = COMPILE_TIME_TYPES[receiverClassId]

        // This function is the Kotlin compiler's internal way of checking whether the callable can be
        // used in a compile-time constant.
        return canEvalOp(callableId, receiverCompileTimeType, firstParameterCompileTimeType)
    }

    context(_: KaSession)
    protected fun KaNamedClassSymbol.staticScope(withCompanionScope: Boolean = true): KaScope = buildList {
        if (withCompanionScope) {
            addIfNotNull(companionObject?.memberScope)
        }
        add(staticMemberScope)
    }.asCompositeScope()


    /**
     * Returns the expected types that are enums, without their nullability.
     */
    context(_: KaSession, context: K2CompletionSectionContext<P>)
    private fun getExpectedEnumTypes(): List<KaType> = context.expectedTypes
        .filterNot { it is KaErrorType }
        .map { it.withNullability(false) }
        .filter { it.isEnum() }
        .distinct()

    context(_: KaSession, context: K2CompletionSectionContext<P>)
    fun completeEnumEntriesFromPsi(
        shadowedCallablesFilter: ShadowedCallablesFilter,
    ) {
        // If the expected type is an enum, we want to yield the enum entries very early on so they will
        // definitely be available before the elements are frozen.
        val receiver = context.positionContext.explicitReceiver
        if (receiver != null) return

        val enumEntries = getExpectedEnumTypes().asSequence().flatMap { expectedEnumType ->
            when (val enumClass = expectedEnumType.symbol?.psi) {
                is KtClassOrObject -> {
                    enumClass.body?.enumEntries?.asSequence()?.map { it.symbol } ?: emptySequence()
                }

                is PsiClass -> {
                    enumClass.childrenOfType<PsiEnumConstant>().asSequence().mapNotNull { it.callableSymbol }
                }

                else -> emptySequence()
            }
        }

        createAndFilterMetadataForMemberCallables(enumEntries)
            .createFilteredLookupElements(shadowedCallablesFilter)
            .forEach { addElement(it) }
    }

    /**
     * Checks whether the position of the [context] can access the scope of the [classSymbol].
     */
    context(_: KaSession, context: K2CompletionSectionContext<P>)
    fun isPositionInsideClass(classSymbol: KaNamedClassSymbol): Boolean {
        val positionParents = context.positionContext.position.parentsWithSelf
        val classId = classSymbol.classId

        return positionParents.any { psiParent ->
            val psiClass = psiParent as? KtClass ?: return@any false
            val namedClassSymbol = psiClass.symbol as? KaNamedClassSymbol ?: return@any false
            namedClassSymbol.classId == classId
        }
    }

    /**
     * Completion section responsible for completing values from the companion object
     * of the expected types.
     */
    context(_: KaSession, context: K2CompletionSectionContext<P>)
    fun completeCompanionObjectValues(
        shadowedCallablesFilter: ShadowedCallablesFilter,
    ) {
        if (context.positionContext.explicitReceiver != null) return
        context.expectedTypes
            .map { it.withNullability(false) }
            .distinct()
            .forEach { completeCompanionObjectValues(it, shadowedCallablesFilter) }
    }

    context(_: KaSession, context: K2CompletionSectionContext<P>)
    private fun completeCompanionObjectValues(
        expectedType: KaType,
        shadowedCallablesFilter: ShadowedCallablesFilter,
    ) {
        val symbol = expectedType.symbol as? KaNamedClassSymbol ?: return
        if (isPositionInsideClass(symbol)) {
            // We are already in a scope that should have the companion object values available
            return
        }

        val companionObjectSymbol = symbol.companionObject ?: return
        val staticScope = companionObjectSymbol.staticScope ?: return

        val availableCompanionObjectValues = collectNonExtensionsFromScope(
            parameters = context.parameters,
            positionContext = context.positionContext,
            scope = staticScope.scope,
            visibilityChecker = context.visibilityChecker,
            scopeNameFilter = context.completionContext.scopeNameFilter,
            symbolFilter = { filter(it) },
        ).filter {
            // Check that the return type is correct, ignoring nullability
            it.returnType.lowerBoundIfFlexible()
                .withNullability(false)
                .semanticallyEquals(expectedType)
        }.map { signature -> signature.symbol }

        createAndFilterMetadataForMemberCallables(availableCompanionObjectValues)
            .createFilteredLookupElements(shadowedCallablesFilter)
            .forEach { addElement(it) }
    }

    context(_: KaSession, context: K2CompletionSectionContext<P>)
    fun completeLocalVariables(
        shadowedCallablesFilter: ShadowedCallablesFilter,
    ) {
        if (context.positionContext.explicitReceiver != null) return
        val availableLocalAndMemberNonExtensions = collectLocalAndMemberNonExtensionsFromScopeContext(
            parameters = context.parameters,
            positionContext = context.positionContext,
            scopeContext = context.scopeContext,
            visibilityChecker = context.visibilityChecker,
            scopeNameFilter = context.completionContext.scopeNameFilter,
        ) { filter(it) }
            .map { signatureWithKind ->
                signatureWithKind.signature
                    .createCallableWithMetadata(signatureWithKind.scopeKind)
            }

        availableLocalAndMemberNonExtensions.createFilteredLookupElements(shadowedCallablesFilter)
            .forEach { addElement(it) }
    }

    context(_: KaSession, context: K2CompletionSectionContext<P>)
    fun completeLocalExtensions(
        shadowedCallablesFilter: ShadowedCallablesFilter,
        forRuntimeType: Boolean
    ) {
        if (context.positionContext.explicitReceiver != null) return
        val scopeContext = context.scopeContext
        val extensionsWhichCanBeCalled = collectSuitableExtensions(forRuntimeType = forRuntimeType)
        val availableStaticAndTopLevelNonExtensions = scopeContext.scopes
            .asSequence()
            .filterNot { it.kind is KaScopeKind.LocalScope || it.kind is KaScopeKind.TypeScope }
            .flatMap { scopeWithKind ->
                collectNonExtensionsFromScope(
                    parameters = context.parameters,
                    positionContext = context.positionContext,
                    scope = scopeWithKind.scope,
                    visibilityChecker = context.visibilityChecker,
                    scopeNameFilter = context.completionContext.scopeNameFilter,
                    symbolFilter = { filter(it) },
                ).map { signature ->
                    val aliasName = context.parameters.completionFile.getAliasNameIfExists(signature.symbol)
                    signature.createCallableWithMetadata(scopeWithKind.kind, aliasName = aliasName)
                }
            }

        (extensionsWhichCanBeCalled + availableStaticAndTopLevelNonExtensions)
            .createFilteredLookupElements(shadowedCallablesFilter)
            .forEach { addElement(it) }
    }

    context(_: KaSession, context: K2CompletionSectionContext<P>)
    fun completeEnumEntriesFromIndex(
        shadowedCallablesFilter: ShadowedCallablesFilter,
    ) {
        if (context.positionContext.explicitReceiver != null) return
        val prefix = context.prefixMatcher.prefix
        val invocationCount = context.parameters.invocationCount

        val expectedEnumTypes = getExpectedEnumTypes()

        fun KaCallableSymbol.hasExpectedEnumType(): Boolean {
            val enumType = returnType.withNullability(false)
            return expectedEnumTypes.any { enumType.semanticallyEquals(it) }
        }

        val indexNameFilter by lazy {
            val hasEnumWithoutPsiEntries = expectedEnumTypes.any {
                val enumPsi = it.symbol?.psi
                enumPsi !is KtClassOrObject && enumPsi !is PsiClass
            }
            if (hasEnumWithoutPsiEntries) {
                context.completionContext.scopeNameFilter
            } else {
                indexNameFilterForPrefixLength(context.completionContext.scopeNameFilter)
            }
        }

        val enumEntries = sequence {
            val psiFilter: (KtEnumEntry) -> Boolean = if (invocationCount > 2) { _ -> true }
            else if (invocationCount > 1 && prefix.isNotEmpty()) context.visibilityChecker::canBeVisible
            else if (expectedEnumTypes.isNotEmpty()) { enumEntry ->
                context.visibilityChecker.canBeVisible(enumEntry) && enumEntry.symbol.hasExpectedEnumType()
            }
            else return@sequence

            val enumEntries = context.symbolFromIndexProvider.getKotlinEnumEntriesByNameFilter(
                nameFilter = indexNameFilter,
                psiFilter = psiFilter,
            )
            yieldAll(enumEntries)
        }

        val enumConstants = sequence {
            // todo KtCodeFragments
            if (invocationCount <= 2
                && (invocationCount <= 1 || prefix.isEmpty())
                && expectedEnumTypes.isEmpty()
            ) return@sequence

            val constants = context.symbolFromIndexProvider.getJavaFieldsByNameFilter(indexNameFilter) {
                it is PsiEnumConstant
            }.filterIsInstance<KaEnumEntrySymbol>()
                .filter { expectedEnumTypes.isEmpty() || it.hasExpectedEnumType() }
            yieldAll(constants)
        }
        createAndFilterMetadataForMemberCallables(enumEntries + enumConstants)
            .createFilteredLookupElements(shadowedCallablesFilter)
            .forEach { addElement(it) }
    }

    context(_: KaSession, context: K2CompletionSectionContext<P>)
    override fun complete() {
        // TODO: Apart from de-duplication this an all be done in the separate threads.
        //  we should consider doing the filtering later in the pipeline and run these all in parallel.
        val shadowedCallablesFilter = ShadowedCallablesFilter()
        context.completeLaterInSameSession("Enum Entries from PSI", priority = K2ContributorSectionPriority.HEURISTIC) {
            completeEnumEntriesFromPsi(shadowedCallablesFilter)
        }
        context.completeLaterInSameSession("Companion object values for expected type", priority = K2ContributorSectionPriority.HEURISTIC) {
            completeCompanionObjectValues(shadowedCallablesFilter)
        }
        context.completeLaterInSameSession("Local Variables", priority = K2ContributorSectionPriority.HEURISTIC) {
            completeLocalVariables(shadowedCallablesFilter)
        }
        context.completeLaterInSameSession("Local Extensions") {
            completeLocalExtensions(shadowedCallablesFilter, false)
        }
        context.completeLaterInSameSession("Local Completion") {
            completeFromLocalScope(shadowedCallablesFilter, false)
        }
        context.completeLaterInSameSession("Enums from Index", K2ContributorSectionPriority.FROM_INDEX) {
            completeEnumEntriesFromIndex(shadowedCallablesFilter)
        }
        context.completeLaterInSameSession("Index Completion", K2ContributorSectionPriority.FROM_INDEX) {
            completeFromIndex(shadowedCallablesFilter, false)
        }
        // Compute completions for the receiver's runtime type separately
        // to avoid blocking all the other completions in case evaluation of the runtime type takes time, IDEA-383645
        if (!isRuntimeTypeEvaluatorAvailable(context)) return
        context.completeLaterInSameSession("Local Extensions with Runtime Type", K2ContributorSectionPriority.FROM_INDEX) {
            completeLocalExtensions(shadowedCallablesFilter, true)
        }
        context.completeLaterInSameSession("Local Completion with Runtime Type", K2ContributorSectionPriority.FROM_INDEX) {
            completeFromLocalScope(shadowedCallablesFilter, true)
        }
        context.completeLaterInSameSession("Index Completion with Runtime Type", K2ContributorSectionPriority.FROM_INDEX) {
            completeFromIndex(shadowedCallablesFilter, true)
        }
    }
}

internal class K2CallableCompletionContributor : K2AbstractCallableCompletionContributor<KotlinNameReferencePositionContext>(
    KotlinNameReferencePositionContext::class
), K2ChainCompletionContributor {
    override fun K2CompletionSetupScope<KotlinNameReferencePositionContext>.isAppropriatePosition(): Boolean = when (position) {
        is KotlinExpressionNameReferencePositionContext,
        is KotlinWithSubjectEntryPositionContext -> true

        else -> false
    }

    override fun K2CompletionSectionContext<KotlinNameReferencePositionContext>.getGroupPriority(): Int = when (positionContext) {
        is KotlinWithSubjectEntryPositionContext -> 2
        else -> 0
    }

    context(_: KaSession, context: K2CompletionSectionContext<KotlinNameReferencePositionContext>)
    override fun shouldExecute(): Boolean {
        return !context.positionContext.isAfterRangeOperator() && !context.positionContext.allowsOnlyNamedArguments()
    }

    context(_: KaSession, context: K2CompletionSectionContext<KotlinExpressionNameReferencePositionContext>)
    override fun createChainedLookupElements(
        receiverExpression: KtDotQualifiedExpression,
        nameToImport: FqName,
    ): Sequence<LookupElement> {
        val fromLocalScope =  collectDotCompletionFromLocalScope(
            explicitReceiver = receiverExpression,
            showReceiver = true,
            forRuntimeType = false
        )
        val fromIndex = collectDotCompletionFromIndex(
            explicitReceiver = receiverExpression,
            showReceiver = true,
            forRuntimeType = false
        )
        return (fromLocalScope + fromIndex)
            .filter { hasRequiredContextArguments(it.signature) }
            .flatMap { callableWithMetadata ->
                val signature = callableWithMetadata.signature

                createCallableLookupElements(
                    signature = signature,
                    options = callableWithMetadata.options,
                    scopeKind = callableWithMetadata.scopeKind,
                    presentableText = callableWithMetadata.getItemText(),
                    withTrailingLambda = true,
                ).map {
                    it.withChainedInsertHandler(WithImportInsertionHandler(listOf(nameToImport)))
                }
            }
    }
}

internal class K2CallableReferenceCompletionContributor : K2AbstractCallableCompletionContributor<KotlinCallableReferencePositionContext>(
    KotlinCallableReferencePositionContext::class
) {
    override fun K2CompletionSectionContext<KotlinCallableReferencePositionContext>.getGroupPriority(): Int = 1

    context(_: KaSession, context: K2CompletionSectionContext<KotlinCallableReferencePositionContext>)
    override fun getImportStrategy(
        signature: KaCallableSignature<*>,
        isImportDefinitelyNotRequired: Boolean
    ): ImportStrategy {
        if (isImportDefinitelyNotRequired) return ImportStrategy.DoNothing

        return signature.callableId?.let { ImportStrategy.AddImport(it.asSingleFqName()) } ?: ImportStrategy.DoNothing
    }

    override fun getInsertionStrategy(signature: KaCallableSignature<*>): CallableInsertionStrategy =
        CallableInsertionStrategy.AsIdentifier

    @KaExperimentalApi
    context(_: KaSession)
    override fun getInsertionStrategyForFunctionalVariables(
        applicabilityResult: KaExtensionApplicabilityResult.ApplicableAsFunctionalVariableCall,
    ): CallableInsertionStrategy? = null

    context(_: KaSession)
    override fun filter(symbol: KaCallableSymbol): Boolean = when {
        // References to elements which are members and extensions at the same time are not allowed
        symbol.isExtension && symbol.location == KaSymbolLocation.CLASS -> false

        // References to variables and parameters are unsupported
        symbol is KaValueParameterSymbol || symbol is KaLocalVariableSymbol || symbol is KaBackingFieldSymbol -> false

        // References to enum entries aren't supported
        symbol is KaEnumEntrySymbol -> false

        else -> true
    }


    context(_: KaSession, context: K2CompletionSectionContext<KotlinCallableReferencePositionContext>)
    override fun collectDotCompletionFromLocalScope(
        explicitReceiver: KtElement,
        showReceiver: Boolean,
        forRuntimeType: Boolean
    ): Sequence<CallableWithMetadataForCompletion> {
        explicitReceiver as KtExpression

        return when (val symbol = explicitReceiver.reference()?.resolveToExpandedSymbol()) {
            is KaPackageSymbol -> emptySequence()
            is KaNamedClassSymbol -> sequence {
                yieldAll(collectDotCompletionFromStaticScope(context, symbol, showReceiver))

                val types = collectReceiverTypesIncludingClassQualifier(explicitReceiver)
                yieldAll(
                    collectDotCompletionForCallableReceiver(
                        typesOfPossibleReceiver = types,
                        forRuntimeType =  forRuntimeType
                    )
                )
            }

            else -> collectDotCompletionForCallableReceiver(
                explicitReceiver = explicitReceiver,
                forRuntimeType = forRuntimeType
            )
        }
    }
}

internal class K2InfixCallableCompletionContributor : K2AbstractCallableCompletionContributor<KotlinInfixCallPositionContext>(
    KotlinInfixCallPositionContext::class
) {

    override fun getInsertionStrategy(signature: KaCallableSignature<*>): CallableInsertionStrategy =
        CallableInsertionStrategy.InfixCallableInsertionStrategy

    @KaExperimentalApi
    context(_: KaSession)
    override fun getInsertionStrategyForFunctionalVariables(
        applicabilityResult: KaExtensionApplicabilityResult.ApplicableAsFunctionalVariableCall,
    ): CallableInsertionStrategy? = null

    context(_: KaSession)
    override fun filter(symbol: KaCallableSymbol): Boolean =
        symbol is KaNamedFunctionSymbol
                && symbol.isInfix
                && super.filter(symbol)
}

internal class K2KDocCallableCompletionContributor : K2AbstractCallableCompletionContributor<KDocLinkNamePositionContext>(
    KDocLinkNamePositionContext::class
) {

    override fun getInsertionStrategy(signature: KaCallableSignature<*>): CallableInsertionStrategy =
        CallableInsertionStrategy.AsIdentifier

    /**
     * Is not used directly, @see [checkApplicabilityAndSubstitute].
     */
    @KaExperimentalApi
    context(_: KaSession)
    override fun getInsertionStrategyForFunctionalVariables(
        applicabilityResult: KaExtensionApplicabilityResult.ApplicableAsFunctionalVariableCall,
    ): CallableInsertionStrategy = throw RuntimeException("Should not be used directly")

    context(_: KaSession)
    override fun checkApplicabilityAndSubstitute(
        context: K2CompletionSectionContext<KDocLinkNamePositionContext>,
        candidate: KaCallableSymbol,
        forRuntimeType: Boolean
    ): ApplicableExtension {
        val signature = candidate.asSignature()
        val importStrategy = context.importStrategyDetector.detectImportStrategyForCallableSymbol(symbol = signature.symbol)
        return createApplicableExtension(signature, importStrategy)
    }

    context(_: KaSession, context: K2CompletionSectionContext<KDocLinkNamePositionContext>)
    override fun hasRequiredContextArguments(signature: KaCallableSignature<*>): Boolean = true

    // No dot completion from index necessary for KDocs
    context(_: KaSession, context: K2CompletionSectionContext<KDocLinkNamePositionContext>)
    override fun collectDotCompletionFromIndex(
        explicitReceiver: KtElement,
        showReceiver: Boolean,
        forRuntimeType: Boolean
    ): Sequence<CallableWithMetadataForCompletion> = emptySequence()

    context(_: KaSession, context: K2CompletionSectionContext<KDocLinkNamePositionContext>)
    override fun collectDotCompletionFromLocalScope(
        explicitReceiver: KtElement,
        showReceiver: Boolean,
        forRuntimeType: Boolean
    ): Sequence<CallableWithMetadataForCompletion> = sequence {
        if (explicitReceiver !is KDocName) return@sequence

        val resolvedSymbols = explicitReceiver.tryResolveSymbols()?.symbols.orEmpty()
        val scopesWithKinds = resolvedSymbols.flatMap { parentSymbol ->
            when (parentSymbol) {
                is KaPackageSymbol -> sequenceOfNotNull(parentSymbol.staticScope)

                is KaNamedClassSymbol -> sequence {
                    parentSymbol.defaultType
                        .scope
                        ?.declarationScope
                        ?.let {
                            KaScopeWithKindImpl(
                                backingScope = it,
                                backingKind = KtOutsideTowerScopeKinds.TypeScope,
                            )
                        }?.let { yield(it) }

                    val scopeWithKind = KaScopeWithKindImpl(
                        backingScope = parentSymbol.staticScope(),
                        backingKind = KtOutsideTowerScopeKinds.StaticMemberScope,
                    )
                    yield(scopeWithKind)
                }

                else -> emptySequence()
            }
        }

        for (scopeWithKind in scopesWithKinds) {
            for (callableSymbol in scopeWithKind.scope.callables(context.completionContext.scopeNameFilter)) {
                if (callableSymbol is KaSyntheticJavaPropertySymbol) continue

                val aliasName = context.parameters.completionFile.getAliasNameIfExists(callableSymbol)
                val value = callableSymbol.asSignature()
                    .createCallableWithMetadata(scopeWithKind.kind, isImportDefinitelyNotRequired = true, aliasName = aliasName)
                yield(value)
            }
        }
    }
}
