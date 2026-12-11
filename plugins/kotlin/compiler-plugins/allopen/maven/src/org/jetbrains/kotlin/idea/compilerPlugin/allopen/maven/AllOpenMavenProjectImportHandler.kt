// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.

package org.jetbrains.kotlin.idea.compilerPlugin.allopen.maven

import com.intellij.openapi.project.Project
import com.intellij.util.text.VersionComparatorUtil
import org.jetbrains.idea.maven.project.MavenProject
import org.jetbrains.kotlin.allopen.AllOpenPluginNames.ANNOTATION_OPTION_NAME
import org.jetbrains.kotlin.allopen.AllOpenPluginNames.PLUGIN_ID
import org.jetbrains.kotlin.allopen.AllOpenPluginNames.SUPPORTED_PRESETS
import org.jetbrains.kotlin.idea.base.plugin.artifacts.KotlinArtifacts
import org.jetbrains.kotlin.idea.compilerPlugin.CompilerPluginSetup.PluginOption
import org.jetbrains.kotlin.idea.maven.compilerPlugin.AbstractMavenImportHandler
import org.jetbrains.kotlin.idea.maven.compilerPlugin.MAVEN_PLUGIN_DSL_RELEASE_VERSION
import org.jetbrains.kotlin.idea.maven.getKotlinPlugin
import java.nio.file.Path

class AllOpenMavenProjectImportHandler(project: Project) : AbstractMavenImportHandler(project) {
    override val compilerPluginId: String = PLUGIN_ID
    override val pluginName: String = "allopen"
    override val mavenPluginArtifactName: String = "kotlin-maven-allopen"
    override val pluginJarFileFromIdea: Path = KotlinArtifacts.allopenCompilerPluginPath
    override val embeddableArtifactId: String = "kotlin-allopen-compiler-plugin-embeddable"

    override fun mapDslToCompilerPluginsConfiguration(
        configuration: MavenPluginConfiguration
    ): ImplicitCompilerPluginConfiguration? {
        if (configuration.kotlinVersion.compare(MAVEN_PLUGIN_DSL_RELEASE_VERSION) < 0) return null

        val compilerPlugins = buildSet {
            if (configuration.hasPlugin("allOpen")) {
                add("all-open")
            }
            addAll(listOf("spring", "jpa").filter(configuration::hasPlugin))
            // if spring/jpa are specified as presets, then still add them as a compiler plugin
            addAll(configuration.getValues("allOpen", "presets"))
        }
        val pluginOptions = configuration.getValues("allOpen", "annotations")
            .mapTo(mutableSetOf()) { "$ANNOTATION_PARAMETER_PREFIX$it" }
        return ImplicitCompilerPluginConfiguration(compilerPlugins, pluginOptions)
    }

    override fun getOptions(
        mavenProject: MavenProject,
        enabledCompilerPlugins: List<String>,
        compilerPluginOptions: List<String>
    ): List<PluginOption>? {
        if ("all-open" !in enabledCompilerPlugins &&
            "spring" !in enabledCompilerPlugins &&
            !mavenProject.isJpaWithAllOpenEnabled(enabledCompilerPlugins)
        ) {
            return null
        }

        val annotations = mutableListOf<String>()

        for ((presetName, presetAnnotations) in SUPPORTED_PRESETS) {
            if (presetName == "jpa" && !mavenProject.isKotlinPluginIncludesExtendedListOfJpaOptions()) continue
            if (presetName in enabledCompilerPlugins) {
                annotations.addAll(presetAnnotations)
            }
        }

        annotations.addAll(compilerPluginOptions.mapNotNull { text ->
            if (!text.startsWith(ANNOTATION_PARAMETER_PREFIX)) return@mapNotNull null
            text.substring(ANNOTATION_PARAMETER_PREFIX.length)
        })

        return annotations.map { PluginOption(ANNOTATION_OPTION_NAME, it) }
    }

    private fun MavenProject.isJpaWithAllOpenEnabled(
        enabledCompilerPlugins: List<String>
    ): Boolean =
        "jpa" in enabledCompilerPlugins && isKotlinPluginIncludesExtendedListOfJpaOptions()

    private fun MavenProject.isKotlinPluginIncludesExtendedListOfJpaOptions(): Boolean {
        val kotlinPluginVersion = getKotlinPlugin().version
        return VersionComparatorUtil.compare(kotlinPluginVersion, "2.3.20-Beta2") >= 0
    }
}

private const val ANNOTATION_PARAMETER_PREFIX = "all-open:$ANNOTATION_OPTION_NAME="
