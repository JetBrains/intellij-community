// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.maven.compilerPlugin

import com.intellij.openapi.project.Project
import org.jdom.Element
import org.jdom.Text
import org.jetbrains.annotations.VisibleForTesting
import org.jetbrains.idea.maven.project.MavenProject
import org.jetbrains.kotlin.config.IKotlinFacetSettings
import org.jetbrains.kotlin.idea.base.plugin.artifacts.KotlinArtifactConstants
import org.jetbrains.kotlin.idea.compiler.configuration.IdeKotlinVersion
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinArtifactsDownloader
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinJpsPluginSettings
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinPluginLayout
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinPluginLayoutService
import org.jetbrains.kotlin.idea.compilerPlugin.CompilerPluginSetup
import org.jetbrains.kotlin.idea.compilerPlugin.CompilerPluginSetup.PluginOption
import org.jetbrains.kotlin.idea.compilerPlugin.modifyCompilerArgumentsForPluginWithFacetSettings
import org.jetbrains.kotlin.idea.maven.MavenProjectImportHandler
import org.jetbrains.kotlin.idea.maven.findKotlinPlugin
import java.nio.file.Path
import kotlin.io.path.relativeTo

abstract class AbstractMavenImportHandler(protected val project: Project) : MavenProjectImportHandler {
    abstract val compilerPluginId: String
    abstract val pluginName: String
    abstract val mavenPluginArtifactName: String
    abstract val pluginJarFileFromIdea: Path
    abstract val embeddableArtifactId: String

    override fun invoke(facetSettings: IKotlinFacetSettings, mavenProject: MavenProject) {
        modifyCompilerArgumentsForPluginWithFacetSettings(
            facetSettings, getPluginSetup(mavenProject),
            compilerPluginId = compilerPluginId,
            pluginName = pluginName
        )
    }

    abstract fun getOptions(
        mavenProject: MavenProject,
        enabledCompilerPlugins: List<String>,
        compilerPluginOptions: List<String>
    ): List<PluginOption>?

    private fun getPluginSetup(mavenProject: MavenProject): CompilerPluginSetup? {
        val kotlinPlugin = mavenProject.findKotlinPlugin() ?: return null

        val configuration = kotlinPlugin.configurationElement ?: return null

        val enabledCompilerPlugins = configuration.getElement("compilerPlugins")
            ?.getElements()
            ?.flatMap { plugin -> plugin.content.mapNotNull { (it as? Text)?.text } }
            ?.toSet()
            .orEmpty()

        val compilerPluginOptions = configuration.getElement("pluginOptions")
            ?.getElements()
            ?.flatMap { it.content }
            ?.map { (it as Text).text }
            ?.toSet()
            .orEmpty()

        val dslConfiguration = kotlinPlugin.version?.let(IdeKotlinVersion::opt)?.let { kotlinVersion ->
            mapDslToCompilerPluginsConfiguration(MavenPluginConfiguration(configuration, kotlinVersion))
        }

        val layoutService = KotlinPluginLayoutService.getInstance(project)
        // resolve to remote kotlinc could take some time (e.g. copying files), and it is worth having it on the import phase
        layoutService.resolveRelativeToRemoteKotlinc(pluginJarFileFromIdea)

        val options = getOptions(
            mavenProject,
            (enabledCompilerPlugins + dslConfiguration?.compilerPlugins.orEmpty()).toList(),
            (compilerPluginOptions + dslConfiguration?.pluginOptions.orEmpty()).toList()
        ) ?: return null
        return CompilerPluginSetup(options, listOf(pluginClasspathEntry()))
    }

    private fun pluginClasspathEntry(): String {
        val bundledJarPath = pluginJarFileFromIdea.toJpsVersionAgnosticKotlinBundledPath()
        val jpsVersion = IdeKotlinVersion.opt(KotlinJpsPluginSettings.jpsVersion(project)) ?: return bundledJarPath
        if (!KotlinArtifactsDownloader.isBuildToolsApiEnabled(jpsVersion.kotlinVersion)) return bundledJarPath
        return KotlinArtifactsDownloader.resolveProjectCompilerPluginArtifact(
            project, KotlinArtifactConstants.KOTLIN_MAVEN_GROUP_ID, embeddableArtifactId, jpsVersion.artifactVersion,
        )?.toString() ?: bundledJarPath
    }

    /**
     * In 2.5.20 in KT-92371 we introduced DSL for Kotlin compiler plugins. Here we backport them as compilerPlugins/pluginOptions so that
     * they work with IDE import and JPS build as before.
     */
    protected open fun mapDslToCompilerPluginsConfiguration(
        configuration: MavenPluginConfiguration
    ): ImplicitCompilerPluginConfiguration? = null

    protected class ImplicitCompilerPluginConfiguration(
        val compilerPlugins: Set<String>,
        val pluginOptions: Set<String>
    )

    protected class MavenPluginConfiguration internal constructor(
        private val configuration: Element,
        val kotlinVersion: IdeKotlinVersion
    ) {
        fun hasPlugin(pluginTag: String): Boolean = configuration.getElement(pluginTag) != null

        fun getValue(pluginTag: String, optionTag: String): String? =
            configuration.getElement(pluginTag)?.getElement(optionTag)?.textTrim

        fun getValues(pluginTag: String, optionTag: String): List<String> =
            configuration.getElement(pluginTag)?.getElement(optionTag)?.getElements().orEmpty().map { it.textTrim }
    }
}

private fun Element.getElement(name: String) = content.firstOrNull { it is Element && it.name == name } as? Element

private fun Element.getElements() = content.filterIsInstance<Element>()

/*
 * Bundled Kotlin compiler plugin uses Paths of bundled kotlinc into IntelliJ for build.
 * Maven (back-ended by jps) could use a specific version of kotlinc, that could be different to
 * the originally bundled.
 * `$KOTLIN_BUNDLED$` path macro is used to specify a path to the compiler plugin within provided kotlinc.
 *
 * Note: function returns a String, not a Path, to emphasize that the result contains a macro
 */
@VisibleForTesting
fun Path.toJpsVersionAgnosticKotlinBundledPath(): String {
    val kotlincDirectory = KotlinPluginLayout.kotlincPath
    require(this.startsWith(kotlincDirectory)) { "$this should start with ${kotlincDirectory}" }
    val relativePath = this.relativeTo(kotlincDirectory)
    return $$"$KOTLIN_BUNDLED$/$$relativePath"
}

const val MAVEN_PLUGIN_DSL_RELEASE_VERSION: String = "2.5.20-Beta1"
