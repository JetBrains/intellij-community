// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl.plugins

import com.intellij.platform.bazel.runfiles.BazelRunfiles
import io.opentelemetry.api.common.AttributeKey
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.JvmArchitecture
import org.jetbrains.intellij.build.NativeBinaryDownloader
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.PLUGIN_XML_RELATIVE_PATH
import org.jetbrains.intellij.build.SearchableOptionSetDescriptor
import org.jetbrains.intellij.build.classPath.PluginBuildResult
import org.jetbrains.intellij.build.generateInclusionReasonForContentModule
import org.jetbrains.intellij.build.impl.BuildContextImpl
import org.jetbrains.intellij.build.impl.DescriptorCacheContainer
import org.jetbrains.intellij.build.impl.IJ_PLUGIN_PACKED_MODULES_FILE_NAME
import org.jetbrains.intellij.build.impl.PluginLayout
import org.jetbrains.intellij.build.impl.ScopedCachedDescriptorContainer
import org.jetbrains.intellij.build.impl.SearchableOptionsEntry
import org.jetbrains.intellij.build.impl.SearchableOptionsInjection
import org.jetbrains.intellij.build.impl.injectSearchableOptionsWithDistInstaller
import org.jetbrains.intellij.build.impl.loadPluginSetDistributionsJson
import org.jetbrains.intellij.build.impl.projectStructureMapping.DistributionFileEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.ModuleOutputEntry
import org.jetbrains.intellij.build.io.copyDir
import org.jetbrains.intellij.build.io.readEntryFromZip
import org.jetbrains.intellij.build.mapConcurrent
import org.jetbrains.intellij.build.telemetry.TraceManager.spanBuilder
import org.jetbrains.intellij.build.telemetry.use
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

internal data class PluginsSplitByBuildingMethod(
  val inProcess: Collection<PluginLayout>,
  val byBazel: List<PluginBuiltByBazelDescriptor>,
)

internal data class PluginBuiltByBazelDescriptor(
  val mainModule: String,
  /** The directory that holds the plugin directory, `packed-modules.yaml` and `file-attributes.txt`. */
  val distributionDirectory: Path,
)

/**
 * Takes from Bazel each plugin of [pluginLayouts] that has a distribution in the plugin set JSON file for [os] and [arch].
 * The build scripts build the other plugins.
 */
internal fun partitionPluginsByBuildingMethod(
  pluginLayouts: Collection<PluginLayout>,
  os: OsFamily?,
  arch: JvmArchitecture?,
  buildContext: BuildContext,
): PluginsSplitByBuildingMethod {
  if (!buildContext.options.buildPluginsByBazel) return PluginsSplitByBuildingMethod(pluginLayouts, emptyList())
  val pluginSet = loadPluginSetDistributionsJson(buildContext.options)
  val pluginsToBuildByScripts = ArrayList<PluginLayout>()
  val pluginsToBuildByBazel = ArrayList<PluginBuiltByBazelDescriptor>()
  for (layout in pluginLayouts) {
    val distributionDirectory = pluginSet.findDistributionDirectory(layout.mainModule, os, arch)
    if (distributionDirectory != null) {
      pluginsToBuildByBazel.add(PluginBuiltByBazelDescriptor(layout.mainModule, distributionDirectory))
    }
    else {
      pluginsToBuildByScripts.add(layout)
    }
  }
  return PluginsSplitByBuildingMethod(pluginsToBuildByScripts, pluginsToBuildByBazel)
}

internal fun buildPluginsByBazel(
  plugins: List<PluginBuiltByBazelDescriptor>,
  os: OsFamily?,
  arch: JvmArchitecture?,
  targetDir: Path,
  descriptorCacheContainer: DescriptorCacheContainer,
  searchableOptionSet: SearchableOptionSetDescriptor?,
  buildContext: BuildContext,
  pluginBuilt: ((PluginBuildResult, layout: PluginLayout?, pluginDirOrFile: Path) -> List<DistributionFileEntry>)?
): List<PluginBuildResult> {
  if (plugins.isEmpty()) return emptyList()

  val buildResults = spanBuilder("copy plugins built by Bazel")
    .setAttribute(AttributeKey.stringArrayKey("plugins"), plugins.map { it.mainModule })
    .use {
      plugins.mapConcurrent { plugin ->
        if (!plugin.distributionDirectory.exists()) {
          buildContext.messages.logErrorAndThrow("Cannot copy the plugin distribution for '${plugin.mainModule}' because '${plugin.distributionDirectory}' does not exist")
        }
        val pluginDirectories = plugin.distributionDirectory.listDirectoryEntries().filter { it.isDirectory() }
        val pluginDirectory = pluginDirectories.singleOrNull()
                              ?: error("Cannot copy the plugin distribution for '${plugin.mainModule}' because '${plugin.distributionDirectory}' " +
                                       "must contain one directory, but it contains ${pluginDirectories.map { it.name }}")
        val pluginTargetDir = targetDir.resolve(pluginDirectory.name)
        // the plugin directory of a distribution from `ij_plugin_set_for_platforms` is a symlink, and `copyDir` does not follow it
        copyDir(pluginDirectory.toRealPath(), pluginTargetDir)
        val packedModulesPath = plugin.distributionDirectory.resolve(IJ_PLUGIN_PACKED_MODULES_FILE_NAME)
        if (!packedModulesPath.exists()) {
          buildContext.messages.logErrorAndThrow("Cannot build '${plugin.mainModule}' because '${packedModulesPath}' does not exist")
        }
        val distributionFileEntries = readPackedModules(packedModulesPath, plugin.mainModule, pluginTargetDir, buildContext.outputProvider)
        val fileAttributesPath = plugin.distributionDirectory.resolve(IJ_PLUGIN_FILE_ATTRIBUTES_FILE_NAME)
        if (!fileAttributesPath.exists()) {
          buildContext.messages.logErrorAndThrow("Cannot build '${plugin.mainModule}' because '${fileAttributesPath}' does not exist")
        }
        val fileModes = readIjPluginFileModes(fileAttributesPath)
        applyIjPluginFileModes(pluginTargetDir, fileModes)
        if (searchableOptionSet != null) {
          // `ij_plugin` never packs searchable options: the index is produced by running the IDE assembled from
          // index-free plugin distributions, so it can only be added to the distribution afterwards
          spanBuilder("inject searchable options")
            .setAttribute("plugin", plugin.mainModule)
            .use {
              val pluginId = getPluginId(plugin.mainModule, buildContext)
              val injections = computeSearchableOptionsInjections(
                distributionFileEntries = distributionFileEntries,
                mainModule = plugin.mainModule,
                pluginId = pluginId,
                searchableOptionSet = searchableOptionSet,
              )
              injectSearchableOptionsWithDistInstaller(
                tool = NativeBinaryDownloader.getDistTool("dist-installer"),
                injections = injections,
              )
            }
        }
        storeXmlDescriptorsInCache(descriptorCacheContainer.forPlugin(pluginTargetDir), plugin.mainModule, distributionFileEntries)
        val pluginBuildResult = PluginBuildResult(plugin.mainModule, pluginTargetDir, os, arch, distributionFileEntries, fileModes)
        if (pluginBuilt != null) {
          val additionalEntries = pluginBuilt(pluginBuildResult, null, pluginTargetDir)
          pluginBuildResult.copy(distribution = distributionFileEntries + additionalEntries)
        }
        else {
          pluginBuildResult
        }
      }
  }
  return buildResults
}


/**
 * Maps the searchable options index to the JARs of a plugin distribution built by the `ij_plugin` rule, following the same
 * rules as [org.jetbrains.intellij.build.impl.JarPackager.addSearchableOptionSources] does for plugins built in-process:
 * options of the main module are stored under the plugin ID, options of a content module under the module name.
 *
 * Modules without searchable options are the common case, so a missing key is not an error.
 */
internal fun computeSearchableOptionsInjections(
  distributionFileEntries: List<DistributionFileEntry>,
  mainModule: String,
  pluginId: String,
  searchableOptionSet: SearchableOptionSetDescriptor,
): List<SearchableOptionsInjection> {
  val entriesByJar = LinkedHashMap<Path, MutableList<SearchableOptionsEntry>>()
  for (entry in distributionFileEntries) {
    if (entry !is ModuleOutputEntry) {
      continue
    }
    val sources = if (entry.reason == null && entry.owner.moduleName == mainModule) {
      searchableOptionSet.createSourceByPlugin(pluginId)
    }
    else {
      searchableOptionSet.createSourceByModule(entry.owner.moduleName)
    }
    for (source in sources) {
      entriesByJar.computeIfAbsent(entry.path) { ArrayList() }.add(SearchableOptionsEntry(source.relativePath, source.file))
    }
  }
  return entriesByJar.map { SearchableOptionsInjection(it.key, it.value) }
}

internal fun getPluginId(mainModule: String, buildContext: BuildContext): String {
  val module = buildContext.outputProvider.findRequiredModule(mainModule)
  return (buildContext as BuildContextImpl).jarPackagerDependencyHelper.getPluginIdByModule(module)
}

/**
 * Stores content of plugin and module descriptors in the cache so [org.jetbrains.intellij.build.classPath.generatePluginClassPath] and `fetchPluginDescriptorDataForHeader` can
 * find them there.
 */
private fun storeXmlDescriptorsInCache(
  descriptorCacheContainer: ScopedCachedDescriptorContainer, mainModule: String, entries: Collection<DistributionFileEntry>
) {
  //todo optimize this either by exporting files as separate outputs from the rule or by migrating usages to use a different way to get the necessary information
  entries.asSequence().filterIsInstance<ModuleOutputEntry>().forEach { entry ->
    if (entry.owner.moduleName == mainModule) {
      val pluginXmlContent = readEntryFromZip(entry.path, PLUGIN_XML_RELATIVE_PATH) ?: error("Cannot find $PLUGIN_XML_RELATIVE_PATH in ${entry.path}")
      descriptorCacheContainer.put(PLUGIN_XML_RELATIVE_PATH, pluginXmlContent)
    }
    if (entry.reason == generateInclusionReasonForContentModule(mainModule)) {
      val moduleDescriptorPath = "${entry.owner.moduleName}.xml"
      val moduleDescriptorContent = readEntryFromZip(entry.path, moduleDescriptorPath)
      if (moduleDescriptorContent != null) {
        descriptorCacheContainer.put(moduleDescriptorPath, moduleDescriptorContent)
      }
    }
  }
}