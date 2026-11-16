// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.fir.projectStructure.modules.source

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.roots.TestModuleProperties
import com.intellij.platform.workspace.jps.entities.DependencyScope
import com.intellij.platform.workspace.jps.entities.InheritedSdkDependency
import com.intellij.platform.workspace.jps.entities.LibraryDependency
import com.intellij.platform.workspace.jps.entities.LibraryId
import com.intellij.platform.workspace.jps.entities.ModuleDependency
import com.intellij.platform.workspace.jps.entities.ModuleDependencyItem
import com.intellij.platform.workspace.jps.entities.ModuleSourceDependency
import com.intellij.platform.workspace.jps.entities.SdkDependency
import com.intellij.util.containers.ContainerUtil
import org.jetbrains.kotlin.analysis.api.projectStructure.KaModule
import org.jetbrains.kotlin.analysis.api.projectStructure.KaSourceModule
import org.jetbrains.kotlin.caches.project.cacheByClass
import org.jetbrains.kotlin.idea.base.facet.additionalVisibleModules
import org.jetbrains.kotlin.idea.base.facet.implementedModules
import org.jetbrains.kotlin.idea.base.facet.isHMPPEnabled
import org.jetbrains.kotlin.idea.base.fir.projectStructure.KotlinExportedDependenciesCollector
import org.jetbrains.kotlin.idea.base.fir.projectStructure.provider.K2IDEProjectStructureProviderCache
import org.jetbrains.kotlin.idea.base.projectStructure.KaSourceModuleKind
import org.jetbrains.kotlin.idea.base.projectStructure.openapiModule
import org.jetbrains.kotlin.idea.base.projectStructure.sourceModuleKind
import org.jetbrains.kotlin.idea.base.projectStructure.toKaLibraryModule
import org.jetbrains.kotlin.idea.base.projectStructure.toKaLibraryModules
import org.jetbrains.kotlin.idea.base.projectStructure.toKaSourceModule
import org.jetbrains.kotlin.idea.base.projectStructure.toKaSourceModuleForProduction
import org.jetbrains.kotlin.idea.base.projectStructure.toKaSourceModuleForTest
import org.jetbrains.kotlin.utils.closure
import com.intellij.openapi.module.Module as OpenapiModule

/**
 * A utility service for computing all types of dependencies for a [KaModule].
 *
 * This class encapsulates the large logic of dependency computation in one place.
 * It does not cache the results of the computation.
 */
@Service(Service.Level.PROJECT)
internal class KaSourceModuleDependenciesProvider(private val project: Project) {

    fun getDirectRegularDependencies(from: KaSourceModuleBase, extraDependencies: List<KaModule>): List<KaModule> =
        buildSet {
            val collector = RegularDependenciesCollector(from.kind, this, project)
            for (dependency in from.entity.dependencies) {
                collector.collect(dependency)
            }

            val dependencyFilter = from.getDependencyFilter()
            removeIf { !dependencyFilter.isSupportedDependency(it) }
            addAll(extraDependencies)
            remove(from)
        }.toList()

    fun getDirectDependsOnDependencies(from: KaSourceModuleBase): List<KaModule> {
        return from.module.implementedModules.mapNotNull { it.toKaSourceModule(from.kind) }
    }

    fun getDirectFriendDependencies(from: KaSourceModuleBase): List<KaModule> {
        val openapiModule = from.module
        val cacheKey = when (from.kind) {
            KaSourceModuleKind.PRODUCTION -> when (from) {
                is KaSourceModuleImpl -> ProductionKeyForModulesWhoseInternalsAreVisible.RegularSourceModule::class.java
                is KaSourceModuleForOutsiderImpl -> ProductionKeyForModulesWhoseInternalsAreVisible.OutsiderSourceModule::class.java
                else -> error("Unexpected ${KaSourceModuleBase::class}: $from")
            }
            KaSourceModuleKind.TEST ->  when (from) {
                is KaSourceModuleImpl -> TestKeyForModulesWhoseInternalsAreVisible.RegularSourceModule::class.java
                is KaSourceModuleForOutsiderImpl -> TestKeyForModulesWhoseInternalsAreVisible.OutsiderSourceModule::class.java
                else -> error("Unexpected ${KaSourceModuleBase::class}: $from")
            }
        }
        /**
        [getDirectFriendDependencies] may have itself in the result, so we remove it.
        For [KaSourceModuleForOutsiderImpl], it will be the original module
         */
        val extraModule = when (from) {
            is KaSourceModuleImpl -> from
            is KaSourceModuleForOutsiderImpl -> openapiModule.toKaSourceModule(from.sourceModuleKind)
            else -> error("Unexpected ${KaSourceModuleBase::class}: $from")
        }
        return (getDirectFriendDependencies(openapiModule, from.kind, cacheKey) - listOfNotNull(extraModule)).toList()
    }

    /**
     * may return self in a result
     */
    private fun getDirectFriendDependencies(
        openapiModule: OpenapiModule,
        kind: KaSourceModuleKind,
        cacheKey: Class<*>,
    ): Set<KaModule> {
        val projectStructureProviderCache = K2IDEProjectStructureProviderCache.getInstance(project)
        return when (kind) {
            KaSourceModuleKind.PRODUCTION -> {
                openapiModule.cacheByClass(
                    cacheKey,
                    projectStructureProviderCache.getCacheSourcesTracker(),
                    projectStructureProviderCache.getCacheSdkAndLibrariesTracker()
                    ) {
                    openapiModule.additionalVisibleModules
                        .mapNotNullTo(mutableSetOf()) { it.toKaSourceModuleForProduction() }
                        .ifEmpty { emptySet() }
                }
            }

            KaSourceModuleKind.TEST -> openapiModule.cacheByClass(
                cacheKey,
                projectStructureProviderCache.getCacheSourcesTracker(),
                projectStructureProviderCache.getCacheSdkAndLibrariesTracker()
            ) {
                val result = linkedSetOf<KaModule>()
                ContainerUtil.addIfNotNull(result, openapiModule.toKaSourceModuleForProduction())
                TestModuleProperties.getInstance(openapiModule).productionModule?.let {
                    ContainerUtil.addIfNotNull(result, it.toKaSourceModuleForProduction())
                }
                result.addAll(result.closure { dependency ->
                    if (dependency is KaSourceModule) {
                        dependency.openapiModule.implementedModules.mapNotNull {
                            it.toKaSourceModule(dependency.sourceModuleKind)
                        }
                    } else {
                        emptyList()
                    }
                })
                for (additionalVisibleModule in openapiModule.additionalVisibleModules) {
                    val productionModule = additionalVisibleModule.toKaSourceModuleForProduction()
                    if (productionModule != null) {
                        result.add(productionModule)
                    }
                    val originalModuleHasTestRoot = openapiModule.toKaSourceModuleForTest() != null
                    if (originalModuleHasTestRoot) {
                        // we should consider `testFixture` as an additional visible module for test sources
                        ContainerUtil.addIfNotNull(result, additionalVisibleModule.toKaSourceModuleForTest())
                    }
                }
                result.ifEmpty { emptySet() }
            }
        }
    }

    /**
     * Collects the direct regular dependencies of a source module of the given [kind] into [result].
     *
     * The exported closures of different dependencies can contain the same module or library many times. For example, when an aggregator
     * module and all other modules depend on each other with exported dependencies, the exported closure of each dependency of the
     * aggregator is the whole project (KT-88724). So the collector applies the contribution of equal dependency items only once.
     */
    private class RegularDependenciesCollector(
        private val kind: KaSourceModuleKind,
        private val result: MutableSet<KaModule>,
        private val project: Project,
    ) {
        private val exportedDependenciesCollector = KotlinExportedDependenciesCollector.getInstance(project)

        /**
         * The [ModuleDependency] items whose contribution is in [result]. For the constant [kind], the contribution of a
         * [ModuleDependency] depends only on the item itself.
         */
        private val collectedModuleDependencies = hashSetOf<ModuleDependency>()

        /**
         * The libraries of the exported [LibraryDependency] items whose contribution is in [result]. The contribution of an exported
         * [LibraryDependency] depends only on its library.
         */
        private val collectedExportedLibraries = hashSetOf<LibraryId>()

        fun collect(dependency: ModuleDependencyItem) {
            when (dependency) {
                is ModuleDependency -> {
                    collectModuleWithoutExported(dependency)
                    collectExportedDependencies(dependency)
                }

                is LibraryDependency -> {
                    when (dependency.scope) {
                        DependencyScope.COMPILE, DependencyScope.PROVIDED -> {
                            result += dependency.library.toKaLibraryModules(project)
                        }

                        DependencyScope.TEST -> {
                            if (kind == KaSourceModuleKind.TEST) {
                                result += dependency.library.toKaLibraryModules(project)
                            }
                        }

                        DependencyScope.RUNTIME -> {}
                    }
                }

                is SdkDependency -> {
                    val sdk = ProjectJdkTable.getInstance().findJdk(dependency.sdk.name, dependency.sdk.type) ?: return
                    result += sdk.toKaLibraryModule(project)
                }

                InheritedSdkDependency -> {
                    val sdk = ProjectRootManager.getInstance(project).projectSdk ?: return
                    result += sdk.toKaLibraryModule(project)
                }

                ModuleSourceDependency -> {}
            }
        }

        private fun collectExportedDependencies(dependency: ModuleDependency) {
            val exportedDependenciesAvailable = when (dependency.scope) {
                DependencyScope.COMPILE,
                DependencyScope.PROVIDED -> true

                DependencyScope.TEST -> kind == KaSourceModuleKind.TEST

                DependencyScope.RUNTIME -> false
            }

            if (!exportedDependenciesAvailable) return

            for (exportedDependency in exportedDependenciesCollector.getExportedDependencies(dependency)) {
                when (exportedDependency) {
                    is LibraryDependency -> {
                        val isUncollected = collectedExportedLibraries.add(exportedDependency.library)
                        if (isUncollected) {
                            result += exportedDependency.library.toKaLibraryModules(project)
                        }
                    }

                    is ModuleDependency -> {
                        collectModuleWithoutExported(exportedDependency)
                    }

                    else -> {}
                }
            }
        }

        private fun collectModuleWithoutExported(dependency: ModuleDependency) {
            val isUncollected = collectedModuleDependencies.add(dependency)
            if (!isUncollected) return

            val module = dependency.module
            when (dependency.scope) {
                DependencyScope.COMPILE, DependencyScope.PROVIDED -> {
                    ContainerUtil.addIfNotNull(result, module.toKaSourceModule(project, KaSourceModuleKind.PRODUCTION))

                    val dependsOnTest = when (kind) {
                        KaSourceModuleKind.PRODUCTION -> dependency.productionOnTest
                        KaSourceModuleKind.TEST -> true
                    }

                    if (dependsOnTest) {
                        ContainerUtil.addIfNotNull(result, module.toKaSourceModule(project, KaSourceModuleKind.TEST))
                    }
                }

                DependencyScope.TEST -> {
                    if (kind == KaSourceModuleKind.TEST) {
                        ContainerUtil.addIfNotNull(result, module.toKaSourceModule(project, KaSourceModuleKind.PRODUCTION))
                        ContainerUtil.addIfNotNull(result, module.toKaSourceModule(project, KaSourceModuleKind.TEST))
                    }
                }

                DependencyScope.RUNTIME -> {}
            }
        }
    }

    private fun KaSourceModuleBase.getDependencyFilter(): SourceModuleDependenciesFilter = when {
        module.isHMPPEnabled -> HmppSourceModuleDependencyFilter(targetPlatform)
        else -> NonHmppSourceModuleDependenciesFilter(targetPlatform)
    }

    companion object {
        fun getInstance(project: Project): KaSourceModuleDependenciesProvider =
            project.service<KaSourceModuleDependenciesProvider>()
    }
}


private class ProductionKeyForModulesWhoseInternalsAreVisible {
    class RegularSourceModule
    class OutsiderSourceModule
}
private object TestKeyForModulesWhoseInternalsAreVisible {
    class RegularSourceModule
    class OutsiderSourceModule
}
