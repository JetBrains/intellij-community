// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.base.analysisApiPlatform

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.stubs.StubIndex
import com.intellij.psi.stubs.StubIndexKey
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.platform.declarations.*
import org.jetbrains.kotlin.analysis.api.platform.mergeSpecificProviders
import org.jetbrains.kotlin.analysis.api.platform.projectStructure.KaGlobalSearchScopeMerger
import org.jetbrains.kotlin.analysis.api.platform.restrictedAnalysis.KotlinRestrictedAnalysisService
import org.jetbrains.kotlin.analysis.api.platform.restrictedAnalysis.withRestrictedDataAccess
import org.jetbrains.kotlin.analysis.api.projectStructure.KaModule
import org.jetbrains.kotlin.idea.base.indices.names.KotlinTopLevelCallableByPackageShortNameIndex
import org.jetbrains.kotlin.idea.base.indices.names.KotlinTopLevelClassLikeDeclarationByPackageShortNameIndex
import org.jetbrains.kotlin.idea.base.indices.names.getNamesInPackage
import org.jetbrains.kotlin.idea.base.indices.processElementsAndMeasure
import org.jetbrains.kotlin.idea.base.projectStructure.*
import org.jetbrains.kotlin.idea.base.projectStructure.modules.KaSourceModuleForOutsider
import org.jetbrains.kotlin.idea.stubindex.*
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.*

internal class IdeKotlinDeclarationProviderFactory(private val project: Project) : KotlinDeclarationProviderFactory {
    override fun createDeclarationProvider(scope: GlobalSearchScope, contextualModule: KaModule?): KotlinDeclarationProvider {
        val mainProvider = IdeKotlinDeclarationProvider(project, scope, contextualModule)

        if (contextualModule is KaSourceModuleForOutsider) {
            val fakeKtFile = PsiManager.getInstance(contextualModule.project).findFile(contextualModule.fakeVirtualFile)
            if (fakeKtFile is KtFile) {
                val providerForFake = KotlinFileBasedDeclarationProvider(fakeKtFile)
                return KotlinCompositeDeclarationProvider.create(listOf(providerForFake, mainProvider))
            }
        }

        return mainProvider
    }
}

internal class IdeKotlinDeclarationProviderMerger(private val project: Project) : KotlinDeclarationProviderMerger {
    override fun merge(providers: List<KotlinDeclarationProvider>): KotlinDeclarationProvider =
        providers.mergeSpecificProviders<_, IdeKotlinDeclarationProvider>(KotlinCompositeDeclarationProvider.factory) { targetProviders ->
            IdeKotlinDeclarationProvider(
                project,
                KaGlobalSearchScopeMerger.getInstance(project).union(targetProviders.map { it.scope }),
                contextualModule = null,
            )
        }
}

private class IdeKotlinDeclarationProvider(
    private val project: Project,
    val scope: GlobalSearchScope,
    private val contextualModule: KaModule?,
) : KotlinDeclarationProvider {
    private val stubIndex: StubIndex = StubIndex.getInstance()
    private val psiManager = PsiManager.getInstance(project)

    private val mayHaveDeclarationService: KotlinMayHaveDeclarationService? =
        KotlinMayHaveDeclarationService.getInstanceOrNull(project)?.takeIf { it.isEnabled }

    private val restrictedAnalysisService by lazy(LazyThreadSafetyMode.PUBLICATION) {
        KotlinRestrictedAnalysisService.getInstance(project)
    }

    private inline fun <IndexKey : Any, reified Psi : PsiElement> firstMatchingOrNull(
        stubKey: StubIndexKey<IndexKey, Psi>,
        key: IndexKey,
        crossinline filter: (Psi) -> Boolean = { true }
    ): Psi? {
        var result: Psi? = null
        processElementsAndMeasure(stubKey, log) {
            stubIndex.processElements(stubKey, key, project, scope, Psi::class.java) { candidate ->
                ProgressManager.checkCanceled()
                if (filter(candidate)) {
                    result = candidate
                    return@processElements false // do not continue searching over PSI
                }
                return@processElements true
            }
        }
        return result
    }

    override fun getClassLikeDeclarationByClassId(classId: ClassId): KtClassLikeDeclaration? = withRestrictedDataAccess {
        val classIdAsKey = classId.asStringForIndexes()
        val classOrObject = firstMatchingOrNull(
            stubKey = KotlinFullClassNameIndex.indexKey,
            key = classIdAsKey,
            filter = { it.getClassId() == classId },
        )

        val typeAlias = firstMatchingOrNull(
            stubKey = KotlinFullTypeAliasNameIndex.indexKey,
            key = classIdAsKey,
            filter = { it.getClassId() == classId },
        )

        selectClassLikeDeclaration(classOrObject, typeAlias)
    }

    private fun selectClassLikeDeclaration(classOrObject: KtClassOrObject?, typeAlias: KtTypeAlias?): KtClassLikeDeclaration? {
        if (classOrObject != null && typeAlias != null) {
            if (scope.compare(classOrObject.containingFile.virtualFile, typeAlias.containingFile.virtualFile) < 0) {
                return typeAlias
            }
        }

        return classOrObject ?: typeAlias
    }

    override fun getAllClassesByClassId(classId: ClassId): Collection<KtClassOrObject> = withRestrictedDataAccess {
        KotlinFullClassNameIndex.getAllElementsAsList(
            key = classId.asStringForIndexes(),
            project = project,
            scope = scope,
            filter = { it.getClassId() == classId },
        )
    }

    override fun getAllTypeAliasesByClassId(classId: ClassId): Collection<KtTypeAlias> = withRestrictedDataAccess {
        KotlinFullTypeAliasNameIndex.getAllElementsAsList(
            key = classId.asStringForIndexes(),
            project = project,
            scope = scope,
            filter = { it.getClassId() == classId },
        )
    }

    override fun getTopLevelCallableNamesInPackage(packageFqName: FqName): Set<Name> = withRestrictedDataAccess {
        getNamesInPackage(KotlinTopLevelCallableByPackageShortNameIndex.NAME, packageFqName, scope)
    }

    @KaExperimentalApi
    override val mayHaveTopLevelCallable: ((packageFqName: FqName, name: Name) -> Boolean)? =
        mayHaveDeclarationService?.let { service -> { packageFqName, name -> service.mayHaveTopLevelKotlinCallableDeclaration(packageFqName, name, scope) } }

    override fun getTopLevelKotlinClassLikeDeclarationNamesInPackage(packageFqName: FqName): Set<Name> = withRestrictedDataAccess {
        getNamesInPackage(KotlinTopLevelClassLikeDeclarationByPackageShortNameIndex.NAME, packageFqName, scope)
    }

    @KaExperimentalApi
    override val mayHaveTopLevelKotlinClassLikeDeclaration: ((classId: ClassId) -> Boolean)? =
        mayHaveDeclarationService?.let { service -> { classId -> service.mayHaveTopLevelKotlinClassLikeDeclaration(classId, scope) } }

    override fun findFilesForFacadeByPackage(packageFqName: FqName): Collection<KtFile> = withRestrictedDataAccess {
        KotlinFileFacadeClassByPackageIndex[packageFqName.asString(), project, scope]
    }

    override val hasSpecificClassifierPackageNamesComputation: Boolean get() = false
    override val hasSpecificCallablePackageNamesComputation: Boolean get() = false

    override fun computePackageNames(): Set<String>? = withRestrictedDataAccess {
        contextualModule?.let { KotlinModulePackageNamesProvider.getInstance(project).computePackageNames(it) }
    }

    override fun findFilesForFacade(facadeFqName: FqName): Collection<KtFile> = withRestrictedDataAccess {
        //TODO original LC has platformSourcesFirst()
        KotlinFileFacadeFqNameIndex[facadeFqName.asString(), project, scope]
    }

    override fun findInternalFilesForFacade(facadeFqName: FqName): Collection<KtFile> = withRestrictedDataAccess {
        KotlinMultiFileClassPartIndex[facadeFqName.asString(), project, scope]
    }

    override fun findFilesForScript(scriptFqName: FqName): Collection<KtScript> = withRestrictedDataAccess {
        KotlinScriptFqnIndex[scriptFqName.asString(), project, scope]
    }

    override fun getTopLevelProperties(callableId: CallableId): Collection<KtProperty> = withRestrictedDataAccess {
        KotlinTopLevelPropertyFqnNameIndex[callableId.asTopLevelStringForIndexes(), project, scope]
    }

    override fun getTopLevelDestructuringDeclarationEntries(callableId: CallableId): Collection<KtDestructuringDeclarationEntry> =
        withRestrictedDataAccess {
            KotlinTopLevelDestructuringDeclarationEntryFqNameIndex[callableId.asTopLevelStringForIndexes(), project, scope]
        }

    override fun getTopLevelFunctions(callableId: CallableId): Collection<KtNamedFunction> = withRestrictedDataAccess {
        KotlinTopLevelFunctionFqnNameIndex[callableId.asTopLevelStringForIndexes(), project, scope]
    }

    override fun getTopLevelCallableFiles(callableId: CallableId): Collection<KtFile> = withRestrictedDataAccess {
        val callableIdString = callableId.asTopLevelStringForIndexes()

        buildSet {
            collectContainingFilesTo(this, KotlinTopLevelPropertyFqnNameIndex.indexKey, callableIdString)
            collectContainingFilesTo(this, KotlinTopLevelFunctionFqnNameIndex.indexKey, callableIdString)
            collectContainingFilesTo(this, KotlinTopLevelDestructuringDeclarationEntryFqNameIndex.indexKey, callableIdString)
        }
    }

    override fun getTopLevelFunctionFiles(callableId: CallableId): Collection<KtFile> = withRestrictedDataAccess {
        buildSet {
            collectContainingFilesTo(this, KotlinTopLevelFunctionFqnNameIndex.indexKey, callableId.asTopLevelStringForIndexes())
        }
    }

    override fun getTopLevelPropertyFiles(callableId: CallableId): Collection<KtFile> = withRestrictedDataAccess {
        buildSet {
            collectContainingFilesTo(this, KotlinTopLevelPropertyFqnNameIndex.indexKey, callableId.asTopLevelStringForIndexes())
        }
    }

    override fun getTopLevelDestructuringDeclarationEntryFiles(callableId: CallableId): Collection<KtFile> = withRestrictedDataAccess {
        buildSet {
            collectContainingFilesTo(
                this,
                KotlinTopLevelDestructuringDeclarationEntryFqNameIndex.indexKey,
                callableId.asTopLevelStringForIndexes(),
            )
        }
    }

    private fun collectContainingFilesTo(
        destination: MutableSet<KtFile>,
        indexKey: StubIndexKey<String, out KtCallableDeclaration>,
        callableIdString: String,
    ) {
        stubIndex.getContainingFilesIterator(indexKey, callableIdString, project, scope).forEach { file ->
            //check canceled is done inside findFile
            (psiManager.findFile(file) as? KtFile)?.let(destination::add)
        }
    }

    private inline fun <R> withRestrictedDataAccess(crossinline action: () -> R): R =
        restrictedAnalysisService.withRestrictedDataAccess(action)

    companion object {
        private val log = Logger.getInstance(IdeKotlinDeclarationProvider::class.java)
    }
}

@ApiStatus.Internal
fun CallableId.asTopLevelStringForIndexes(): String {
    require(this.classId == null) {
        "Expecting top-level callable, but was $this"
    }

    if (packageName.isRoot) return callableName.asString()
    return "${packageName.asString()}.${callableName.asString()}"
}

@ApiStatus.Internal
fun ClassId.asStringForIndexes(): String {
    if (packageFqName.isRoot) return relativeClassName.asString()
    return "${packageFqName.asString()}.${relativeClassName.asString()}"
}
