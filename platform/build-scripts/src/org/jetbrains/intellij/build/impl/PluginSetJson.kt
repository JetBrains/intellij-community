// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import com.intellij.platform.bazel.runfiles.BazelLabel
import com.intellij.platform.bazel.runfiles.BazelRunfiles
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.intellij.build.BuildOptions
import org.jetbrains.intellij.build.JvmArchitecture
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.ProductProperties
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.readText

private const val CROSS_PLATFORM_PLUGIN_SET_PLATFORM = "jvm"

/** The name of the file in the distribution directory of an `ij_plugin` target that states the packed modules of the plugin. */
internal const val IJ_PLUGIN_PACKED_MODULES_FILE_NAME: String = "packed-modules.yaml"

/** The plugins of an `ij_plugin_set` or `ij_plugin_set_for_platforms` Bazel target, as its JSON file states them. */
@Serializable
internal class PluginSetJson(@JvmField val plugins: List<PluginSetJsonEntry>) {
  /** The distinct `pluginDescriptorModule` values, in the order of the file. */
  val pluginDescriptorModules: List<String> by lazy { plugins.mapTo(LinkedHashSet()) { it.pluginDescriptorModule }.toList() }

  /**
   * Returns the distribution directory that Bazel built for the plugin of [pluginDescriptorModule] for [os] and [arch], or `null`.
   * The directory holds the plugin directory, `packed-modules.yaml` and `file-attributes.txt`.
   */
  fun findDistributionDirectory(pluginDescriptorModule: String, os: OsFamily?, arch: JvmArchitecture?): Path? {
    val distDirectory = findEntry(pluginDescriptorModule, os, arch)?.distDirectory ?: return null
    // `packed-modules.yaml` is a regular file, so the runfiles manifest has an entry for it, unlike for a directory
    return BazelRunfiles.resolveRunfilePath("$distDirectory/$IJ_PLUGIN_PACKED_MODULES_FILE_NAME").parent
  }

  /**
   * Returns the entry of the plugin of [pluginDescriptorModule] for [os] and [arch], or `null`.
   * An entry without a platform applies to all platforms. The `jvm` entry applies when [os] or [arch] is `null`.
   */
  fun findEntry(pluginDescriptorModule: String, os: OsFamily?, arch: JvmArchitecture?): PluginSetJsonEntry? {
    val entries = plugins.filter { it.pluginDescriptorModule == pluginDescriptorModule }
    entries.firstOrNull { it.platform == null }?.let { return it }
    val platform = when {
      os == null || arch == null -> CROSS_PLATFORM_PLUGIN_SET_PLATFORM
      // `IJ_TARGET_PLATFORMS` has no OHOS entry, so only a plugin with the same layout for all platforms applies
      os == OsFamily.OHOS -> return null
      else -> distHostPlatform(os, arch)
    }
    return entries.firstOrNull { it.platform == platform }
  }
}

@Serializable
internal class PluginSetJsonEntry(
  @JvmField val pluginDescriptorModule: String,
  /** `jvm`, an entry of `IJ_TARGET_PLATFORMS`, or `null` when the plugin has the same layout for all platforms. */
  @JvmField val platform: String? = null,
  /** The rlocation path of the distribution directory, or `null` when the file does not give the distributions. */
  @JvmField val distDirectory: String? = null,
)

private val pluginSetJsonCache = ConcurrentHashMap<Path, PluginSetJson>()

private fun loadPluginSetJson(file: Path): PluginSetJson = pluginSetJsonCache.computeIfAbsent(file) { parsePluginSetJson(it.readText()) }

/**
 * Reads the JSON file with the plugin distributions that the `plugin_set` attribute of the build target gives.
 * [BuildOptions.pluginSetJsonFile] names it.
 */
internal fun loadPluginSetDistributionsJson(options: BuildOptions): PluginSetJson {
  val rlocationPath = checkNotNull(options.pluginSetJsonFile) {
    "The plugin distributions are not specified: set the `plugin_set` attribute of the build target"
  }
  return loadPluginSetJson(BazelRunfiles.resolveRunfilePath(rlocationPath))
}

private val pluginSetJsonFormat = Json { ignoreUnknownKeys = true }

internal fun parsePluginSetJson(text: String): PluginSetJson = pluginSetJsonFormat.decodeFromString(PluginSetJson.serializer(), text)
