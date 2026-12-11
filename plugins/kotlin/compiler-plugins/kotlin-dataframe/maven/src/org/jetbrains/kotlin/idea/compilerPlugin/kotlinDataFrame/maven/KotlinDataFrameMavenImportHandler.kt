// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.compilerPlugin.kotlinDataFrame.maven

import com.intellij.openapi.project.Project
import org.jetbrains.idea.maven.project.MavenProject
import org.jetbrains.kotlin.idea.base.plugin.artifacts.KotlinArtifacts
import org.jetbrains.kotlin.idea.compilerPlugin.CompilerPluginSetup.PluginOption
import org.jetbrains.kotlin.idea.maven.compilerPlugin.AbstractMavenImportHandler
import org.jetbrains.kotlin.idea.maven.compilerPlugin.MAVEN_PLUGIN_DSL_RELEASE_VERSION
import java.nio.file.Path

class KotlinDataFrameMavenImportHandler(project: Project) : AbstractMavenImportHandler(project) {
    override val compilerPluginId: String = "org.jetbrains.kotlin.dataframe"
    override val pluginName: String = "dataframe"
    override val mavenPluginArtifactName: String = "kotlin-maven-dataframe"
    override val pluginJarFileFromIdea: Path
        get() = KotlinArtifacts.kotlinDataFrameCompilerPluginPath
    override val embeddableArtifactId: String = "kotlin-dataframe-compiler-plugin-embeddable"

    override fun mapDslToCompilerPluginsConfiguration(
        configuration: MavenPluginConfiguration
    ): ImplicitCompilerPluginConfiguration? {
        if (configuration.kotlinVersion.compare(MAVEN_PLUGIN_DSL_RELEASE_VERSION) < 0) return null
        if (!configuration.hasPlugin("dataframe")) return null

        val disableTopLevelExtensions = configuration.getValue("dataframe", DISABLE_TOP_LEVEL_EXTENSION_PROPERTIES)?.toBoolean()?.toString()
        val schemasPath = configuration.getValue("dataframe", SCHEMAS_PATH)

        val pluginOptions = listOfNotNull(
            disableTopLevelExtensions?.let { it to DISABLE_TOP_LEVEL_EXTENSION_PROPERTIES },
            schemasPath?.let { it to SCHEMAS_PATH },
        ).mapTo(mutableSetOf()) { "$MAVEN_SUBPLUGIN_NAME:${it.second}=${it.first}" }

        return ImplicitCompilerPluginConfiguration(setOf(MAVEN_SUBPLUGIN_NAME), pluginOptions)
    }

    override fun getOptions(
        mavenProject: MavenProject,
        enabledCompilerPlugins: List<String>,
        compilerPluginOptions: List<String>
    ): List<PluginOption>? {
        if (MAVEN_SUBPLUGIN_NAME !in enabledCompilerPlugins) return null

        return OPTION_NAMES.flatMap { name ->
            val prefix = "$MAVEN_SUBPLUGIN_NAME:$name="
            compilerPluginOptions.mapNotNull { option ->
                if (option.startsWith(prefix)) PluginOption(name, option.substring(prefix.length)) else null
            }
        }
    }
}

private const val MAVEN_SUBPLUGIN_NAME = "kotlin-dataframe"
private const val DISABLE_TOP_LEVEL_EXTENSION_PROPERTIES = "disableTopLevelExtensionProperties"
private const val SCHEMAS_PATH = "schemasPath"
private val OPTION_NAMES = listOf(DISABLE_TOP_LEVEL_EXTENSION_PROPERTIES, SCHEMAS_PATH)
