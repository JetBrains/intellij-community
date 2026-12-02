/*
 * Copyright 2010-2018 JetBrains s.r.o. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package org.jetbrains.kotlin.jps.model

import org.jetbrains.jps.model.ex.JpsElementBase
import org.jetbrains.jps.model.ex.JpsElementChildRoleBase
import org.jetbrains.jps.model.java.JpsJavaExtensionService
import org.jetbrains.jps.model.module.JpsModule
import org.jetbrains.kotlin.cli.common.arguments.CommonCompilerArguments
import org.jetbrains.kotlin.cli.common.arguments.K2JVMCompilerArguments
import org.jetbrains.kotlin.cli.common.arguments.copyOf
import org.jetbrains.kotlin.config.CompilerSettings
import org.jetbrains.kotlin.config.KotlinFacetSettings
import org.jetbrains.kotlin.config.KotlinModuleKind
import org.jetbrains.kotlin.platform.TargetPlatform

val JpsModule.kotlinFacet: JpsKotlinFacetModuleExtension?
    get() = container.getChild(JpsKotlinFacetModuleExtension.KIND)

val JpsModule.platform: TargetPlatform?
    get() = kotlinFacet?.settings?.targetPlatform

val JpsModule.kotlinKind: KotlinModuleKind
    get() = kotlinFacet?.settings?.kind ?: KotlinModuleKind.DEFAULT

val JpsModule.isTestModule: Boolean
    get() = kotlinFacet?.settings?.isTestModule ?: false

/**
 * Modules which is imported from sources sets of the compilation represented by this module.
 * This module is not included.
 */
val JpsModule.sourceSetModules: List<JpsModule>
    get() = findDependencies(kotlinFacet?.settings?.sourceSetNames)

/**
 * Legacy. List of modules with `expectedBy` dependency.
 */
val JpsModule.expectedByModules: List<JpsModule>
    get() = findDependencies(kotlinFacet?.settings?.implementedModuleNames)

private fun JpsModule.findDependencies(moduleNames: List<String>?): List<JpsModule> {
    if (moduleNames == null || moduleNames.isEmpty()) return listOf()

    val result = mutableSetOf<JpsModule>()

    JpsJavaExtensionService.dependencies(this)
        .forEachModule {
            if (it.name in moduleNames) {
                // Note, production sources should be added for both production and tests targets
                result.add(it)
            }
        }

    return result.toList()
}

val JpsModule.productionOutputFilePath: String?
    get() {
        val facetSettings = kotlinFacet?.settings ?: return null
        if (facetSettings.useProjectSettings) return null
        return facetSettings.productionOutputPath
    }

val JpsModule.testOutputFilePath: String?
    get() {
        val facetSettings = kotlinFacet?.settings ?: return null
        if (facetSettings.useProjectSettings) return null
        return facetSettings.testOutputPath
    }

val JpsModule.kotlinCompilerSettings: CompilerSettings
    get() {
        val defaultSettings = project.kotlinCompilerSettings.copyOf()
        val facetSettings = kotlinFacet?.settings ?: return defaultSettings
        if (facetSettings.useProjectSettings) return defaultSettings
        return facetSettings.compilerSettings ?: defaultSettings
    }

/**
 * The effective compiler arguments of the module: the facet settings with the additional command line parameters
 * parsed into them, or the project settings. Everything that depends on the values the build runs with, such as the
 * rebuild fingerprint and the module name, reads these.
 */
val JpsModule.kotlinCompilerArguments
    get() = getCompilerArguments<CommonCompilerArguments>(parseAdditionalParameters = true)

val JpsModule.k2JvmCompilerArguments
    get() = getCompilerArguments<K2JVMCompilerArguments>(parseAdditionalParameters = true)

/**
 * The compiler arguments of the settings fields, without the additional command line parameters, or the project
 * settings. A compilation serializes them onto its command line and appends the additional parameters once: a
 * parameter parsed into these arguments would reach the compiler a second time behind its parsed copy, which hides
 * the value of the field it overrode (KTIJ-40969).
 */
val JpsModule.kotlinCompilerArgumentsForCommandLine
    get() = getCompilerArguments<CommonCompilerArguments>(parseAdditionalParameters = false)

val JpsModule.k2JvmCompilerArgumentsForCommandLine
    get() = getCompilerArguments<K2JVMCompilerArguments>(parseAdditionalParameters = false)

private inline fun <reified T : CommonCompilerArguments> JpsModule.getCompilerArguments(parseAdditionalParameters: Boolean): T {
    val projectSettings = project.kotlinCompilerSettingsContainer[T::class.java]
    val projectSettingsCopy = projectSettings.copyOf()

    val facetSettings = kotlinFacet?.settings ?: return projectSettingsCopy
    if (facetSettings.useProjectSettings) return projectSettingsCopy
    if (parseAdditionalParameters) {
        facetSettings.updateMergedArguments()
        return facetSettings.mergedCompilerArguments as? T ?: projectSettingsCopy
    }
    // The build owns the classpath, as `updateMergedArguments` does for the effective arguments
    return facetSettings.compilerArguments?.copyOf()?.apply {
        if (this is K2JVMCompilerArguments) classpath = ""
    } as? T ?: projectSettingsCopy
}

class JpsKotlinFacetModuleExtension(val settings: KotlinFacetSettings) : JpsElementBase<JpsKotlinFacetModuleExtension>() {
    companion object {
        val KIND = JpsElementChildRoleBase.create<JpsKotlinFacetModuleExtension>("kotlin facet extension")
        // These must be changed in sync with KotlinFacetType.TYPE_ID and KotlinFacetType.NAME
        val FACET_TYPE_ID = "kotlin-language"
        val FACET_NAME = "Kotlin"
    }
}