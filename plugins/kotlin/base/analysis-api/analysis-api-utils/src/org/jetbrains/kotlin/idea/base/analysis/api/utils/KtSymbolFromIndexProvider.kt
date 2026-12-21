// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.analysis.api.utils

import com.intellij.openapi.extensions.impl.ExtensionPointImpl
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiField
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiShortNamesCache
import com.intellij.util.Processor
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.javaInterop.callableSymbol
import org.jetbrains.kotlin.analysis.api.javaInterop.namedClassSymbol
import org.jetbrains.kotlin.analysis.api.platform.projectStructure.KotlinProjectStructureProvider
import org.jetbrains.kotlin.analysis.api.projectStructure.KaDanglingFileModule
import org.jetbrains.kotlin.analysis.api.projectStructure.KaModule
import org.jetbrains.kotlin.analysis.api.projectStructure.KaSourceModule
import org.jetbrains.kotlin.analysis.api.resolve.extensions.resolveExtensionScopeWithTopLevelDeclarations
import org.jetbrains.kotlin.analysis.api.session.analysisScope
import org.jetbrains.kotlin.analysis.api.session.useSiteModule
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassLikeSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaDeclarationSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaEnumEntrySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.namedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.receiverType
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.KaBuiltinTypes
import org.jetbrains.kotlin.analysis.api.types.KaCapturedType
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaDefinitelyNotNullType
import org.jetbrains.kotlin.analysis.api.types.KaFlexibleType
import org.jetbrains.kotlin.analysis.api.types.KaIntersectionType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType
import org.jetbrains.kotlin.analysis.api.types.builtinTypes
import org.jetbrains.kotlin.analysis.api.types.directSupertypes
import org.jetbrains.kotlin.analysis.api.types.withNullability
import org.jetbrains.kotlin.base.analysis.isExcludedFromAutoImport
import org.jetbrains.kotlin.idea.base.psi.kotlinFqName
import org.jetbrains.kotlin.idea.stubindex.KotlinClassShortNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinExtensionsByReceiverTypeStubIndexHelper
import org.jetbrains.kotlin.idea.stubindex.KotlinExtensionsInObjectsByReceiverTypeIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinFunctionShortNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinPropertyShortNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinSubclassObjectNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelExtensionsByReceiverTypeIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelFunctionFqnNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelPropertyFqnNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTypeAliasByExpansionShortNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTypeAliasShortNameIndex
import org.jetbrains.kotlin.idea.stubindex.cancelableCollectFilterProcessor
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.platform.isMultiPlatform
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClassLikeDeclaration
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtTypeAlias
import org.jetbrains.kotlin.psi.psiUtil.isExpectDeclaration
import org.jetbrains.kotlin.psi.psiUtil.isExtensionDeclaration
import org.jetbrains.kotlin.serialization.deserialization.METADATA_FILE_EXTENSION

class KtSymbolFromIndexProvider(
    private val file: KtFile?,
) {

    private fun keyFilter(nameFilter: (Name) -> Boolean): (String) -> Boolean = { name ->
        val name = name.substringAfterLast('.')
        nameFilter(Name.identifier(name))
    }

    context(_: KaSession)
    private fun <T : PsiElement> T.isAcceptable(psiFilter: (T) -> Boolean): Boolean {
        if (!psiFilter(this)) return false

        if (kotlinFqName?.isExcludedFromAutoImport(project, file) == true) return false

        if (this !is KtDeclaration) {
            // no more checks for non-kotlin elements
            return true
        }

        if (isIgnoredExpectDeclaration()) {
            // filter out expect declarations outside of common modules
            return false
        }

        if (isFromKotlinMetadataOrBuiltins()) {
            return false
        }

        return true
    }

    context(_: KaSession)
    fun getKotlinClassesByName(
        name: Name,
        scope: GlobalSearchScope = analysisScope,
        psiFilter: (KtClassLikeDeclaration) -> Boolean = { true },
    ): Sequence<KaClassLikeSymbol> {
        val resolveExtensionScope = resolveExtensionScopeWithTopLevelDeclarations

        return getClassLikeSymbols(
            classDeclarations = KotlinClassShortNameIndex.getAllElements(name.asString(), useSiteModule.project, scope) {
                !it.isLocal && it.isAcceptable(psiFilter)
            },
            typeAliasDeclarations = KotlinTypeAliasShortNameIndex.getAllElements(name.asString(), useSiteModule.project, scope) {
                it.isAcceptable(psiFilter)
            },
            declarationsFromExtension = resolveExtensionScope.classifiers(name).filterIsInstance<KaClassLikeSymbol>(),
        )
    }

    context(_: KaSession)
    fun getKotlinClassesByNameFilter(
        nameFilter: (Name) -> Boolean,
        scope: GlobalSearchScope = analysisScope,
        psiFilter: (KtClassLikeDeclaration) -> Boolean = { true },
    ): Sequence<KaClassLikeSymbol> {
        val keyFilter: (String) -> Boolean = keyFilter(nameFilter)
        val resolveExtensionScope = resolveExtensionScopeWithTopLevelDeclarations

        return getClassLikeSymbols(
            classDeclarations = KotlinClassShortNameIndex.getAllElements(useSiteModule.project, scope, keyFilter) {
                !it.isLocal && it.isAcceptable(psiFilter)
            },
            typeAliasDeclarations = KotlinTypeAliasShortNameIndex.getAllElements(useSiteModule.project, scope, keyFilter) {
                it.isAcceptable(psiFilter)
            },
            declarationsFromExtension = resolveExtensionScope.classifiers(nameFilter).filterIsInstance<KaClassLikeSymbol>(),
        )
    }

    context(_: KaSession)
    private fun getClassLikeSymbols(
        classDeclarations: Sequence<KtClassOrObject>,
        typeAliasDeclarations: Sequence<KtTypeAlias>,
        declarationsFromExtension: Sequence<KaClassLikeSymbol>
    ): Sequence<KaClassLikeSymbol> =
        classDeclarations.mapNotNull { it.namedClassSymbol } +
                typeAliasDeclarations.map { it.symbol } +
                declarationsFromExtension

    /**
     * Collects [KaClassSymbol]s of objects with non-trivial base classes.
     *
     * @see KotlinSubclassObjectNameIndex
     */
    context(_: KaSession)
    fun getKotlinSubclassObjectsByNameFilter(
        nameFilter: (Name) -> Boolean,
        scope: GlobalSearchScope = analysisScope,
        psiFilter: (KtObjectDeclaration) -> Boolean = { true },
    ): Sequence<KaClassSymbol> = KotlinSubclassObjectNameIndex.getAllElements<KtObjectDeclaration>(
        useSiteModule.project,
        scope,
        keyFilter = keyFilter(nameFilter),
    ) { it.isAcceptable(psiFilter) }
        .map { it.symbol }

    context(_: KaSession)
    fun getKotlinEnumEntriesByNameFilter(
        nameFilter: (Name) -> Boolean,
        scope: GlobalSearchScope = analysisScope,
        psiFilter: (KtEnumEntry) -> Boolean = { true },
    ): Sequence<KaEnumEntrySymbol> = KotlinClassShortNameIndex.getAllElements<KtEnumEntry>(
        project = useSiteModule.project,
        scope = scope,
        keyFilter = keyFilter(nameFilter),
    ) { !it.isLocal && it.isAcceptable(psiFilter) }
        .map { it.symbol }

    context(_: KaSession)
    fun getKotlinEnumEntriesByName(
        name: Name,
        scope: GlobalSearchScope = analysisScope,
        psiFilter: (KtEnumEntry) -> Boolean = { true },
    ): Sequence<KaEnumEntrySymbol> = KotlinClassShortNameIndex.getAllElements(
        key = name.asString(),
        project = useSiteModule.project,
        scope = scope,
    ) { it is KtEnumEntry && it.isAcceptable(psiFilter) }
        .map { (it as KtEnumEntry).symbol }

    context(_: KaSession)
    fun getJavaClassesByNameFilter(
        nameFilter: (Name) -> Boolean,
        scope: GlobalSearchScope = analysisScope,
        psiFilter: (PsiClass) -> Boolean = { true }
    ): Sequence<KaNamedClassSymbol> {
        val names = buildSet {
            val processor = createNamesProcessor(nameFilter)

            getNonKotlinNamesCaches(useSiteModule.project).forEach {
                it.processAllClassNames(processor, scope, null)
            }
        }

        return names.asSequence()
            .flatMap { getJavaClassesByName(it, scope, psiFilter) }
    }

    context(_: KaSession)
    fun getJavaClassesByName(
        name: Name,
        scope: GlobalSearchScope = analysisScope,
        psiFilter: (PsiClass) -> Boolean = { true }
    ): Sequence<KaNamedClassSymbol> {
        val nameString = name.asString()

        return getNonKotlinNamesCaches(useSiteModule.project).flatMap { cache ->
            cache.getClassesByName(nameString, scope).asSequence()
        }.filter {
            ProgressManager.checkCanceled()
            it.isAcceptable(psiFilter)
        }.mapNotNull { it.namedClassSymbol }
    }

    context(_: KaSession)
    fun getKotlinCallableSymbolsByNameFilter(
        nameFilter: (Name) -> Boolean,
        scope: GlobalSearchScope = analysisScope,
        psiFilter: (KtCallableDeclaration) -> Boolean = { true },
    ): Sequence<KaCallableSymbol> = sequenceOf(
        KotlinFunctionShortNameIndex,
        KotlinPropertyShortNameIndex,
    ).flatMap { index ->
        index.getAllElements<KtCallableDeclaration>(
            project = useSiteModule.project,
            scope = scope,
            keyFilter = keyFilter(nameFilter),
        ) { declaration ->
            declaration.isAcceptable(psiFilter)
                    && !declaration.isExtensionDeclaration()
        }
    }.map { it.symbol }
        .filterIsInstance<KaCallableSymbol>() +
            resolveExtensionScopeWithTopLevelDeclarations.callables(nameFilter)

    context(_: KaSession)
    fun getKotlinCallableSymbolsByName(
        name: Name,
        scope: GlobalSearchScope = analysisScope,
        psiFilter: (KtCallableDeclaration) -> Boolean = { true },
    ): Sequence<KaCallableSymbol> = sequenceOf(
        KotlinFunctionShortNameIndex,
        KotlinPropertyShortNameIndex,
    ).flatMap { helper ->
        val results = mutableListOf<KtNamedDeclaration>()
        val processor = cancelableCollectFilterProcessor(results) { declaration: KtNamedDeclaration ->
            declaration is KtCallableDeclaration
                    && declaration.isAcceptable(psiFilter)
        }

        helper.processElements(
            key = name.asString(),
            project = useSiteModule.project,
            scope = scope,
            processor = processor,
        )

        results
    }.map { it.symbol }
        .filterIsInstance<KaCallableSymbol>() +
            resolveExtensionScopeWithTopLevelDeclarations.callables(name)

    context(_: KaSession)
    fun getJavaMethodsByName(
        name: Name,
        scope: GlobalSearchScope = analysisScope,
        psiFilter: (PsiMethod) -> Boolean = { true },
    ): Sequence<KaCallableSymbol> = getNonKotlinNamesCaches(useSiteModule.project).flatMap {
        it.getMethodsByName(name.asString(), scope).asSequence()
    }.filter {
        ProgressManager.checkCanceled()
        it.isAcceptable(psiFilter)
    }.mapNotNull { it.callableSymbol }

    context(_: KaSession)
    fun getJavaMethodsByNameFilter(
        nameFilter: (Name) -> Boolean,
        scope: GlobalSearchScope = analysisScope,
        psiFilter: (PsiMethod) -> Boolean = { true }
    ): Sequence<KaCallableSymbol> {
        val names = buildSet {
            val processor = createNamesProcessor(nameFilter)

            getNonKotlinNamesCaches(useSiteModule.project).forEach {
                it.processAllMethodNames(processor, scope, null)
            }
        }

        return names.asSequence()
            .flatMap { getJavaMethodsByName(it, scope, psiFilter) }
    }

    context(_: KaSession)
    fun getJavaFieldsByName(
        name: Name,
        scope: GlobalSearchScope = analysisScope,
        psiFilter: (PsiField) -> Boolean = { true },
    ): Sequence<KaCallableSymbol> = getNonKotlinNamesCaches(useSiteModule.project).flatMap {
        it.getFieldsByName(name.asString(), scope).asSequence()
    }.filter {
        ProgressManager.checkCanceled()
        it.isAcceptable(psiFilter)
    }.mapNotNull { it.callableSymbol }

    context(_: KaSession)
    fun getJavaFieldsByNameFilter(
        nameFilter: (Name) -> Boolean,
        scope: GlobalSearchScope = analysisScope,
        psiFilter: (PsiField) -> Boolean = { true }
    ): Sequence<KaCallableSymbol> {
        val names = buildSet {
            val processor = createNamesProcessor(nameFilter)

            getNonKotlinNamesCaches(useSiteModule.project).forEach {
                it.processAllFieldNames(processor, scope, null)
            }
        }

        return names.asSequence()
            .flatMap { getJavaFieldsByName(it, scope, psiFilter) }
    }

    /**
     * Returns all Java callables (methods and fields) matching the given [nameFilter] and [psiFilter].
     */
    context(_: KaSession)
    fun getJavaCallablesByNameFilter(
        nameFilter: (Name) -> Boolean,
        scope: GlobalSearchScope = analysisScope,
        psiFilter: (PsiMember) -> Boolean = { true }
    ): Sequence<KaCallableSymbol> {
        val names = buildSet {
            val processor = createNamesProcessor(nameFilter)

            getNonKotlinNamesCaches(useSiteModule.project).forEach {
                it.processAllMethodNames(processor, scope, null)
                it.processAllFieldNames(processor, scope, null)
            }
        }

        return names.asSequence()
            .flatMap {  getJavaMethodsByName(it, scope, psiFilter) + getJavaFieldsByName(it, scope, psiFilter) }
    }

    /**
     *  Returns top-level callables, excluding extensions. To obtain extensions use [getExtensionCallableSymbolsByNameFilter].
     */
    context(_: KaSession)
    fun getTopLevelCallableSymbolsByNameFilter(
        nameFilter: (Name) -> Boolean,
        scope: GlobalSearchScope = analysisScope,
        psiFilter: (KtCallableDeclaration) -> Boolean = { true }
    ): Sequence<KaCallableSymbol> = sequenceOf(
        KotlinTopLevelFunctionFqnNameIndex,
        KotlinTopLevelPropertyFqnNameIndex,
    ).flatMap { helper ->
        val results = mutableListOf<KtCallableDeclaration>()
        val processor = cancelableCollectFilterProcessor(results) { declaration: KtCallableDeclaration ->
            declaration.isAcceptable(psiFilter)
                    && declaration.receiverTypeReference == null
        }

        helper.processAllElements(
            project = useSiteModule.project,
            scope = scope,
            filter = keyFilter(nameFilter),
            processor = processor,
        )

        results
    }.map { it.symbol }
        .filterIsInstance<KaCallableSymbol>() +
            resolveExtensionScopeWithTopLevelDeclarations.callables(nameFilter)
                .filterNot { it.isExtension }

    /**
     * Returns top-level callables, including extensions.
     */
    context(_: KaSession)
    fun getTopLevelCallableSymbolsByNameFilterIncludingExtensions(
        nameFilter: (Name) -> Boolean,
        scope: GlobalSearchScope = analysisScope,
        psiFilter: (KtCallableDeclaration) -> Boolean = { true }
    ): Sequence<KaCallableSymbol> = sequenceOf(
        KotlinTopLevelFunctionFqnNameIndex,
        KotlinTopLevelPropertyFqnNameIndex,
    ).flatMap { helper ->
        val results = mutableListOf<KtCallableDeclaration>()
        val processor = cancelableCollectFilterProcessor(results) { declaration: KtCallableDeclaration ->
            declaration.isAcceptable(psiFilter)
        }

        helper.processAllElements(
            project = useSiteModule.project,
            scope = scope,
            filter = keyFilter(nameFilter),
            processor = processor,
        )

        results
    }.map { it.symbol }
        .filterIsInstance<KaCallableSymbol>() +
            resolveExtensionScopeWithTopLevelDeclarations.callables(nameFilter)

    /**
     * Important: currently, this function returns both regular extensions and companion extensions (like `companion fun Foo.bar() { ... }`).
     */
    context(_: KaSession)
    fun getExtensionCallableSymbolsByName(
        name: Name,
        receiverTypes: List<KaType>,
        scope: GlobalSearchScope = analysisScope,
        psiFilter: (KtCallableDeclaration) -> Boolean = { true },
    ): Sequence<KaCallableSymbol> {
        val receiverTypeNames = findAllNamesForTypes(
            project = useSiteModule.project,
            types = receiverTypes,
            scope = scope,
            builtinTypes = builtinTypes,
        )
        if (receiverTypeNames.isEmpty()) return emptySequence()

        val values = receiverTypeNames.asSequence()
            .flatMap { receiverTypeName ->
                sequenceOf(
                    KotlinTopLevelExtensionsByReceiverTypeIndex,
                    KotlinExtensionsInObjectsByReceiverTypeIndex,
                ).flatMap { indexHelper ->
                    val key = KotlinExtensionsByReceiverTypeStubIndexHelper.Companion.Key(receiverTypeName, name)

                    indexHelper.getAllElements(key.key, useSiteModule.project, scope) { declaration ->
                                declaration.isAcceptable(psiFilter)
                    }
                }
            }.map { it.symbol }
            .filterIsInstance<KaCallableSymbol>()

        return sequence {
            yieldAll(values)
            yieldAll(resolveExtensionScopeWithTopLevelDeclarations.callables(name).filterExtensionsByReceiverTypes(receiverTypes))
        }
    }

    context(_: KaSession)
    fun getExtensionCallableSymbolsByNameFilter(
        nameFilter: (Name) -> Boolean,
        receiverTypes: List<KaType>,
        scope: GlobalSearchScope = analysisScope,
        psiFilter: (KtCallableDeclaration) -> Boolean = { true },
    ): Sequence<KaCallableSymbol> {
        val receiverTypeNames = findAllNamesForTypes(
            project = useSiteModule.project,
            types = receiverTypes,
            scope = scope,
            builtinTypes = builtinTypes,
        )
        if (receiverTypeNames.isEmpty()) return emptySequence()

        val keyFilter: (String) -> Boolean = { key ->
            val (receiverTypeName, callableName) = KotlinExtensionsByReceiverTypeStubIndexHelper.Companion.Key(key)
            receiverTypeName in receiverTypeNames
                    && nameFilter(callableName)
        }

        val values = sequenceOf(
            KotlinTopLevelExtensionsByReceiverTypeIndex,
            KotlinExtensionsInObjectsByReceiverTypeIndex,
        ).flatMap { index ->
            index.getAllElements(useSiteModule.project, scope, keyFilter) { declaration: KtCallableDeclaration ->
                declaration.isAcceptable(psiFilter)
            }
        }.map { it.symbol }
            .filterIsInstance<KaCallableSymbol>()

        return sequence {
            yieldAll(values)
            yieldAll(resolveExtensionScopeWithTopLevelDeclarations.callables(nameFilter).filterExtensionsByReceiverTypes(receiverTypes))
        }
    }

    context(_: KaSession)
    private fun Sequence<KaCallableSymbol>.filterExtensionsByReceiverTypes(receiverTypes: List<KaType>): Sequence<KaCallableSymbol> {
        val nonNullableReceiverTypes = receiverTypes.map { it.withNullability(false) }

        return filter { symbol ->
            if (!symbol.isExtension) return@filter false
            val symbolReceiverType = symbol.receiverType ?: return@filter false

            nonNullableReceiverTypes.any { it isPossiblySubTypeOf symbolReceiverType }
        }
    }


    private fun getNonKotlinNamesCaches(project: Project): Sequence<PsiShortNamesCache> = PsiShortNamesCache.EP_NAME // PsiShortNamesCache should have been a project-level EP
        .getPoint(project) // could have been ::lazySequence in this case
        .let { it as ExtensionPointImpl<PsiShortNamesCache> }
        .filterNot { it::class.java.name == "org.jetbrains.kotlin.idea.caches.KotlinShortNamesCache" }

}

context(_: KaSession)
private fun findAllNamesForTypes(
    project: Project,
    types: List<KaType>,
    scope: GlobalSearchScope,
    builtinTypes: KaBuiltinTypes,
): Set<Name> {
    val visitedTypes = hashMapOf<ClassId, Set<Name>>()

    fun findAllNamesForType(type: KaType): Set<Name> = when (type) {
        is KaFlexibleType -> findAllNamesForType(type.lowerBound)

        is KaDefinitelyNotNullType -> findAllNamesForType(type.original)
        
        is KaIntersectionType -> findAllNamesForTypes(project, type.conjuncts, scope, builtinTypes)

        // The supertypes of a captured type are the upper bounds of its type parameter.
        // For an `out` projection, they also include the projection type.
        // For an `in` projection, the projection type is a lower bound, so the supertypes do not include it.
        is KaCapturedType -> type.directSupertypes.flatMapTo(mutableSetOf()) { findAllNamesForType(it) }

        is KaTypeParameterType -> {
            // when no explicit upper bounds, we consider `Any` to be an upper bound
            val upperBounds = type.symbol
                .upperBounds
                .ifEmpty { listOf(builtinTypes.any) }

            findAllNamesForTypes(project, upperBounds, scope, builtinTypes)
        }

        is KaClassType -> {
            val classId = type.classId
            val typeName = classId.shortClassName

            if (typeName.isSpecial) {
                emptySet()
            } else {
                visitedTypes[classId]?.let { return it }

                val names = buildSet {
                    add(typeName)
                    addAll(getPossibleTypeAliasExpansionNames(project, typeName, scope))

                    (type.symbol as? KaClassSymbol)
                        ?.superTypes
                        ?.asSequence()
                        ?.flatMap { findAllNamesForType(it) }
                        ?.forEach { add(it) }
                }
                visitedTypes[classId] = names
                names
            }
        }

        else -> emptySet()
    }

    return types.flatMapTo(mutableSetOf()) {
        findAllNamesForType(it)
    }
}

private fun getPossibleTypeAliasExpansionNames(
    project: Project,
    originalTypeName: Name,
    scope: GlobalSearchScope,
): Set<Name> = buildSet {
    fun searchRecursively(typeName: Name) {
        ProgressManager.checkCanceled()
        KotlinTypeAliasByExpansionShortNameIndex[typeName.identifier, project, scope]
            .asSequence()
            .mapNotNull { it.nameAsName }
            .filter(::add)
            .forEach(::searchRecursively)
    }

    searchRecursively(originalTypeName)
}

private val KotlinBuiltins = setOf(
    "kotlin/ArrayIntrinsicsKt",
    "kotlin/internal/ProgressionUtilKt",
)

private fun KtDeclaration.isFromKotlinMetadataOrBuiltins(): Boolean {
    val file = containingKtFile
    val virtualFile = file.virtualFile
    if (virtualFile.extension == METADATA_FILE_EXTENSION) return true
    if (this !is KtNamedFunction) return false
    return file.packageFqName.asString().replace(".", "/") + "/" + virtualFile.nameWithoutExtension in KotlinBuiltins
}

private fun MutableSet<Name>.createNamesProcessor(
    nameFilter: (Name) -> Boolean,
) = Processor { name: String ->
    Name.identifierIfValid(name)
        ?.takeIf(nameFilter)
        ?.let(this@createNamesProcessor::add)
    true
}

/**
 * Returns whether the module can declare expect declarations that could be implemented by an implementing module.
 */
private fun KaModule.canHaveExpectDeclarations(): Boolean {
    if (targetPlatform.isMultiPlatform()) return true

    val contextModule = (this as? KaDanglingFileModule)?.contextModule ?: this
    // We return true in this case out of caution, because we do not know for sure.
    if (contextModule !is KaSourceModule) return true

    // We can assume that only modules that have some implementing module can have expect declarations because otherwise
    // they do not make sense.
    return KotlinProjectStructureProvider.getInstance(project)
        .getImplementingModules(contextModule)
        .isNotEmpty()
}

/**
 * We ignore expect declarations within completion in leaf modules because they will already be filled by their (more relevant)
 * actual counterpart.
 */
@ApiStatus.Internal
context(_: KaSession)
fun KaDeclarationSymbol.isIgnoredExpectDeclaration(): Boolean {
    if (!isExpect) return false
    return !useSiteModule.canHaveExpectDeclarations()
}


/**
 * See [KaDeclarationSymbol.isIgnoredExpectDeclaration].
 */
@ApiStatus.Internal
context(_: KaSession)
fun KtDeclaration.isIgnoredExpectDeclaration(): Boolean {
    if (!isExpectDeclaration()) return false
    return !useSiteModule.canHaveExpectDeclarations()
}