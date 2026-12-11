// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.kotlin.idea.compilerPlugin.lombok.maven

import com.intellij.openapi.project.Project
import org.jetbrains.idea.maven.project.MavenProject
import org.jetbrains.kotlin.idea.base.plugin.artifacts.KotlinArtifacts
import org.jetbrains.kotlin.idea.compilerPlugin.CompilerPluginSetup.PluginOption
import org.jetbrains.kotlin.idea.maven.compilerPlugin.AbstractMavenImportHandler
import org.jetbrains.kotlin.idea.maven.compilerPlugin.MAVEN_PLUGIN_DSL_RELEASE_VERSION
import org.jetbrains.kotlin.lombok.LombokPluginNames.CONFIG_OPTION_NAME
import org.jetbrains.kotlin.lombok.LombokPluginNames.PLUGIN_ID
import java.io.File
import java.nio.file.Path

class LombokMavenProjectImportHandler(project: Project) : AbstractMavenImportHandler(project) {
    override val compilerPluginId: String = PLUGIN_ID
    override val pluginName: String = MAVEN_SUBPLUGIN_NAME
    override val mavenPluginArtifactName: String = "kotlin-maven-lombok"
    override val pluginJarFileFromIdea: Path = KotlinArtifacts.lombokCompilerPluginPath
    override val embeddableArtifactId: String = "kotlin-lombok-compiler-plugin-embeddable"

    override fun mapDslToCompilerPluginsConfiguration(
        configuration: MavenPluginConfiguration
    ): ImplicitCompilerPluginConfiguration? {
        if (configuration.kotlinVersion.compare(MAVEN_PLUGIN_DSL_RELEASE_VERSION) < 0) return null

        if (!configuration.hasPlugin("lombok")) return null

        val configOption = configuration.getValue("lombok", "config")?.let { "$CONFIG_FILE_PREFIX$it" }
        return ImplicitCompilerPluginConfiguration(setOf(MAVEN_SUBPLUGIN_NAME), setOfNotNull(configOption))
    }

    override fun getOptions(
        mavenProject: MavenProject,
        enabledCompilerPlugins: List<String>,
        compilerPluginOptions: List<String>
    ): List<PluginOption>? {
        if (!enabledCompilerPlugins.contains(pluginName)) return null

        return compilerPluginOptions.mapNotNull { option ->
            if (option.startsWith(CONFIG_FILE_PREFIX)) {
                val location = File(option.substring(CONFIG_FILE_PREFIX.length))
                val correctedLocation =
                    if (!location.isAbsolute) File(mavenProject.directory, location.path)
                    else location
                PluginOption(CONFIG_OPTION_NAME, correctedLocation.absolutePath)
            } else {
                null
            }
        }
    }
}

private const val MAVEN_SUBPLUGIN_NAME = "lombok"
private const val CONFIG_FILE_PREFIX = "$MAVEN_SUBPLUGIN_NAME:$CONFIG_OPTION_NAME="
