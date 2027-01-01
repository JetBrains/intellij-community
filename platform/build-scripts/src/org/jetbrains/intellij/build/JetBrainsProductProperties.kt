// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceJavaStaticMethodWithKotlinAnalog")

package org.jetbrains.intellij.build

import com.intellij.platform.buildScripts.licenses.SoftwareBillOfMaterials
import com.intellij.platform.buildScripts.licenses.SoftwareBillOfMaterials.Companion.Suppliers
import com.intellij.platform.ijent.community.buildConstants.IJENT_BOOT_CLASSPATH_MODULE
import com.jetbrains.plugin.structure.base.plugin.PluginCreationResult
import com.jetbrains.plugin.structure.base.plugin.PluginCreationSuccess
import com.jetbrains.plugin.structure.base.problems.InvalidDescriptorProblem
import com.jetbrains.plugin.structure.base.problems.InvalidPluginIDProblem
import com.jetbrains.plugin.structure.base.problems.InvalidPluginName
import com.jetbrains.plugin.structure.base.problems.PluginProblem
import com.jetbrains.plugin.structure.intellij.plugin.IdePlugin
import com.jetbrains.plugin.structure.intellij.problems.ForbiddenPluginIdPrefix
import com.jetbrains.plugin.structure.intellij.problems.NoDependencies
import com.jetbrains.plugin.structure.intellij.problems.ProhibitedModuleExposed
import com.jetbrains.plugin.structure.intellij.problems.ReleaseDateInFuture
import com.jetbrains.plugin.structure.intellij.problems.ReleaseVersionAndPluginVersionMismatch
import com.jetbrains.plugin.structure.intellij.problems.ServiceExtensionPointPreloadNotSupported
import com.jetbrains.plugin.structure.intellij.problems.TemplateWordInPluginId
import com.jetbrains.plugin.structure.intellij.problems.TemplateWordInPluginName
import com.jetbrains.plugin.structure.intellij.verifiers.DEFAULT_ILLEGAL_PREFIXES
import com.jetbrains.plugin.structure.intellij.verifiers.PRODUCT_ID_RESTRICTED_WORDS
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.plus
import org.jetbrains.intellij.build.impl.PlatformJarNames.PLATFORM_CORE_NIO_FS
import org.jetbrains.jps.model.module.JpsModule
import org.jetbrains.jps.util.JpsPathUtil
import java.nio.file.Path
import java.util.function.BiPredicate

fun isCommunityModule(module: JpsModule, context: BuildContext): Boolean {
  return module.contentRootsList.urls.all { url ->
    Path.of(JpsPathUtil.urlToPath(url)).startsWith(context.paths.communityHomeDir)
  }
}

val knownMissingModuleDependencies: List<String> = java.util.List.of(
  "intellij.rider.plugins.fsharp",
  "intellij.python.frontend",
)

/**
 * The presigned native libraries of every JetBrains product: the Maven artifact name of each, as
 * `getLibNameBySourceFile` reads it, to its folder under `lib/`. See [ProductProperties.presignedNativeLibs].
 * The folder is in the `lib/` directory of the plugin that owns the library jar.
 * Only `intellij-deps-rocksdbjni` is platform content, so its folder is `lib/rocksdbjni` of the distribution root.
 *
 * One map for all products, because the distribution packs a content module jar once for all of them. Only the
 * language servers ship `intellij-deps-rocksdbjni`.
 */
val PRESIGNED_NATIVE_LIBS: Map<String, String> = mapOf(
  "pty4j" to "pty4j",
  "jna" to "jna",
  "native" to "native", // sqlite-native
  "async-profiler" to "async-profiler",
  "skiko-awt-runtime-all" to "skiko-awt-runtime-all",
  "intellij-deps-rocksdbjni" to "rocksdbjni",
)

/**
 * The monorepo modules that map a test class to its code owner.
 * The published test frameworks use them only inside the monorepo, so no Maven artifact may reference them.
 */
internal val CODE_OWNER_MODULES: PersistentList<String> = persistentListOf(
  "intellij.codeowners",
  "intellij.codeowners.monorepo.resolver",
  "intellij.codeowners.runtime.resolver",
)

private val ALLOWED_PLUGIN_VENDORS: Set<String> = java.util.Set.of(
  "JetBrains", "JetBrains s.r.o.",
  "JetBrains, Google",
  "JetBrains Experimental", "JetBrains-Experimental",
)

/**
 * Describes a distribution of an IntelliJ-based IDE hosted in the IntelliJ repository.
 */
abstract class JetBrainsProductProperties : ProductProperties() {
  init {
    scrambleMainJar = true
    presignedNativeLibs = PRESIGNED_NATIVE_LIBS
    includeIntoSourcesArchiveFilter = BiPredicate(::isCommunityModule)
    sbomOptions.creator = "Organization: ${Suppliers.JETBRAINS}"
    sbomOptions.license = SoftwareBillOfMaterials.Options.DistributionLicense.JETBRAINS

    productLayout.addPlatformSpec { layout -> layout.withModule(IJENT_BOOT_CLASSPATH_MODULE, PLATFORM_CORE_NIO_FS) }
    mavenArtifacts.omittedModules += CODE_OWNER_MODULES
  }

  final override fun validatePlugin(pluginId: String?, result: PluginCreationResult<IdePlugin>): List<PluginProblem> {
    return findJetBrainsPluginProblems(pluginId, result)
  }
}

/** The rules of [ProductProperties.validatePlugin] for the plugins that JetBrains publishes. [pluginId] is `null` for a malformed descriptor. */
internal fun findJetBrainsPluginProblems(pluginId: String?, result: PluginCreationResult<IdePlugin>): List<PluginProblem> {
  return buildList {
    addAll(findPluginProblems(result).filterNot {
      isIntentionallyIgnored(it, pluginId) || isApplicableToThirdPartyPluginsOnly(it)
    })
    if (result is PluginCreationSuccess) {
      if (!ALLOWED_PLUGIN_VENDORS.contains(result.plugin.vendor)) {
        add(
          InvalidPluginDescriptorError(
            "${result.plugin.pluginId} is published not by JetBrains: ${result.plugin.vendor}.\n" +
            "Please use one of the following vendors:\n" + ALLOWED_PLUGIN_VENDORS.joinToString("\n")
          )
        )
      }
    }
  }
}

private class InvalidPluginDescriptorError(message: String) : InvalidDescriptorProblem(detailedMessage = message, descriptorPath = "") {
  override val level: Level
    get() = Level.ERROR
}

private fun isIntentionallyIgnored(problem: PluginProblem, pluginId: String?): Boolean {
  return when (problem) {
    is ServiceExtensionPointPreloadNotSupported ->
      // FIXME IJPL-169105
      pluginId == "com.jetbrains.remoteDevelopment" ||
      // FIXME IJPL-159498
      pluginId == "org.jetbrains.plugins.docker.gateway" ||
      // it's an internal plugin that should be compatible with older IDEA versions as well,
      // so it's ok to have preloading there
      pluginId == "com.intellij.monorepo.devkit"
    is NoDependencies ->
      // FIXME AE-121
      pluginId == "com.jetbrains.personalization"
    is InvalidPluginIDProblem ->
      // those plugins are already published, the value cannot be changed now
      pluginId == "Error-prone plugin" ||
      pluginId == "Lombook Plugin"
    is InvalidPluginName ->
      // those plugins are already published
      pluginId == "org.jetbrains.plugins.localization" || // GNU GetText Files Support (*.po)
      pluginId == "com.jetbrains.php.joomla" || // Joomla!
      pluginId == "com.intellij.zh" || // Chinese (Simplified) Language Pack / 中文语言包
      pluginId == "com.intellij.ko" || // Korean Language Pack / 한국어 언어 팩
      pluginId == "com.intellij.ja" || // Japanese Language Pack / 日本語言語パック
      pluginId == "com.intellij.clion.west" // CLion Integration for Zephyr® Project
    /**
     * According to https://plugins.jetbrains.com/docs/marketplace/add-required-parameters.html:
     * > Please make sure the `release-version` and the `version` parameters match.
     * > They should have similar integers at the beginning, like `release-version=20241` and `version=2024.1.1`.
     *
     * For JetBrains own plugins they never match,
     * `release-version` is [ApplicationInfoProperties.releaseVersionForLicensing]
     * and `version` is [BuildContext.pluginBuildNumber] by default
     */
    is ReleaseVersionAndPluginVersionMismatch -> true
    /**
     * The `release-date` attribute for a plugin.xml is pre-filled with an [ApplicationInfoProperties.majorReleaseDate]
     * which may be just an estimation and set in the future.
     * See IJI-673.
     */
    is ReleaseDateInFuture -> true
    else -> false
  }
}

private fun isApplicableToThirdPartyPluginsOnly(problem: PluginProblem): Boolean {
  return when (problem) {
    is ForbiddenPluginIdPrefix -> DEFAULT_ILLEGAL_PREFIXES.any {
      problem.message.contains("has a prefix '$it' that is not allowed", ignoreCase = true)
    }
    is TemplateWordInPluginId -> PRODUCT_ID_RESTRICTED_WORDS.any {
      problem.message.contains("should not include the word '$it'", ignoreCase = true)
    }
    /**
     * Copied from [com.jetbrains.plugin.structure.intellij.plugin.PLUGIN_NAME_RESTRICTED_WORDS]
     */
    is TemplateWordInPluginName -> sequenceOf(
      "plugin", "JetBrains", "IDEA", "PyCharm", "CLion", "AppCode", "DataGrip", "Fleet", "GoLand", "PhpStorm",
      "WebStorm", "Rider", "ReSharper", "TeamCity", "YouTrack", "RubyMine", "IntelliJ"
    ).any {
      problem.message.contains("should not include the word '$it'", ignoreCase = true)
    }
    /**
     * Copied from [com.jetbrains.plugin.structure.intellij.verifiers.jetBrainsModuleCommonPrefixes]
     */
    is ProhibitedModuleExposed -> sequenceOf("com.intellij", "org.jetbrains", "intellij").any {
      problem.message.contains("has prefix '$it'", ignoreCase = true)
    }
    else -> false
  }
}
