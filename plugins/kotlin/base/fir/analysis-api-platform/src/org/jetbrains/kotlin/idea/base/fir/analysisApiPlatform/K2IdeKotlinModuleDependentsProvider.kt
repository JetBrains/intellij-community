// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform

import com.intellij.openapi.project.Project
import com.intellij.util.containers.ContainerUtil
import org.jetbrains.kotlin.analysis.api.platform.projectStructure.KotlinAnchorModuleProvider
import org.jetbrains.kotlin.analysis.api.projectStructure.KaLibraryModule
import org.jetbrains.kotlin.analysis.api.projectStructure.KaModule
import org.jetbrains.kotlin.analysis.api.projectStructure.KaSourceModule
import org.jetbrains.kotlin.idea.base.analysisApiPlatform.projectStructure.IdeKotlinAnchorModuleProvider
import org.jetbrains.kotlin.idea.base.analysisApiPlatform.projectStructure.IdeKotlinModuleDependentsProvider
import org.jetbrains.kotlin.idea.base.projectStructure.symbolicId

internal class K2IdeKotlinModuleDependentsProvider(project: Project) : IdeKotlinModuleDependentsProvider(project) {
    override fun addAnchorModuleDependents(
        module: KaSourceModule,
        to: MutableSet<KaModule>
    ) {
        val kotlinAnchorModuleProvider = KotlinAnchorModuleProvider.getInstance(project) as IdeKotlinAnchorModuleProvider
        val anchorLibraries = kotlinAnchorModuleProvider.getAnchorLibraries(module).ifEmpty { return }
        for (library in anchorLibraries) {
            to.add(library)
            ContainerUtil.addIfNotNull(to, library.librarySources)
        }
    }

    override fun getDirectDependentsForLibraryNonSdkModule(module: KaLibraryModule, to: MutableSet<KaModule>) {
        to.addWorkspaceModelDependents(module.symbolicId)
    }
}
