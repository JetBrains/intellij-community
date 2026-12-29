// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceGetOrSet", "ReplacePutWithAssignment")

package org.jetbrains.intellij.build.impl

import com.intellij.platform.buildScripts.concurrency.Subtask
import com.intellij.platform.buildScripts.concurrency.TaskScope
import com.intellij.platform.buildScripts.concurrency.taskScope
import com.intellij.platform.ijent.community.buildConstants.isMultiRoutingFileSystemEnabledForProduct
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.Span
import org.jetbrains.annotations.VisibleForTesting
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.BuildOptions
import org.jetbrains.intellij.build.BuildPaths
import org.jetbrains.intellij.build.DistFile
import org.jetbrains.intellij.build.InMemoryDistFileContent
import org.jetbrains.intellij.build.JvmArchitecture
import org.jetbrains.intellij.build.LibcImpl
import org.jetbrains.intellij.build.LinuxLibcImpl
import org.jetbrains.intellij.build.ModuleOutputProvider
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.PLATFORM_LOADER_JAR
import org.jetbrains.intellij.build.PluginBundlingRestrictions
import org.jetbrains.intellij.build.PluginDistribution
import org.jetbrains.intellij.build.ScrambleTool
import org.jetbrains.intellij.build.SearchableOptionSetDescriptor
import org.jetbrains.intellij.build.buildSearchableOptionsForAllPlugins
import org.jetbrains.intellij.build.classPath.PluginBuildResult
import org.jetbrains.intellij.build.classPath.generateClassPathByLayoutReport
import org.jetbrains.intellij.build.classPath.generateCoreClasspathFromPlugins
import org.jetbrains.intellij.build.dev.collectLayoutsOfPluginsToScramble
import org.jetbrains.intellij.build.fus.createStatisticsRecorderBundledMetadataProviderTask
import org.jetbrains.intellij.build.impl.moduleRepository.generateRuntimeModuleRepositoryForDistribution
import org.jetbrains.intellij.build.impl.plugins.BundledPluginsBuildResult
import org.jetbrains.intellij.build.impl.plugins.buildBundledPluginsForAllPlatforms
import org.jetbrains.intellij.build.impl.plugins.buildNonBundledPlugins
import org.jetbrains.intellij.build.impl.plugins.scrambleAlreadyLaidOutPlugins
import org.jetbrains.intellij.build.impl.plugins.writeBundledPluginInfoAfterScramble
import org.jetbrains.intellij.build.impl.projectStructureMapping.ContentReport
import org.jetbrains.intellij.build.impl.projectStructureMapping.DistributionFileEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.getIncludedModules
import org.jetbrains.intellij.build.io.copyDir
import org.jetbrains.intellij.build.io.copyFileToDir
import org.jetbrains.intellij.build.productLayout.ProductModulesLayout
import org.jetbrains.intellij.build.productLayout.createPluginLayoutSet
import org.jetbrains.intellij.build.telemetry.TraceManager.spanBuilder
import org.jetbrains.intellij.build.telemetry.use
import org.jetbrains.jps.util.JpsPathUtil
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.util.EnumSet
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.listDirectoryEntries

/**
 * Assembles output of modules to platform JARs (in [BuildPaths.distAllDir]/lib directory),
 * bundled plugins' JARs (in [distAll][BuildPaths.distAllDir]/plugins directory) and zip archives with
 * non-bundled plugins (in [artifacts][BuildPaths.artifactDir]/plugins directory).
 */
internal fun buildDistribution(
  context: BuildContext,
  isUpdateFromSources: Boolean = false,
): ContentReport = taskScope {
  val state = context.distributionState()
  val platformLayout = state.platformLayout
  validateModuleStructure(platformLayout, context)
  createBuildBrokenPluginListJob(context)

  // The authoring assets must describe the distribution, so their runner loads the bundled plugins only.
  val productRunner = sharedLazy(context.lifetime, "distribution product runner") {
    context.createProductRunner()
  }
  if (context.productProperties.buildDocAuthoringAssets && !context.isStepSkipped(BuildOptions.DOC_AUTHORING_ASSETS_STEP)) {
    fork("build authoring assets") {
      buildAdditionalAuthoringArtifacts(productRunner.get(), context)
    }
  }

  val contentReport = taskScope {
    // must be completed before plugin building
    // the index also covers the plugins to publish, so it takes one run per conflict-free subset of them
    // the build makes no archive for a skipped step, so the index of those plugins has no consumer
    val pluginsToIndex = if (context.isStepSkipped(BuildOptions.NON_BUNDLED_PLUGINS_STEP) ||
                             !context.productProperties.productLayout.buildSearchableOptionsForPluginsToPublish) {
      emptyList()
    }
    else {
      state.pluginsToPublish
    }
    val searchableOptionSet = buildSearchableOptionsForAllPlugins(context = context, pluginsToPublish = pluginsToIndex)

    val pluginLayouts = getPluginLayoutsByJpsModuleNames(modules = context.getBundledPluginModules(), productLayout = context.productProperties.productLayout)
    val moduleOutputPatcher = ModuleOutputPatcher()

    // Standalone publish zips for co-scramble plugins would be unscrambled; these plugins are bundled-only.
    validateCoScramblePluginsAreNotPublished(state.pluginsToPublish)

    val coScramblePluginLayouts = if (!isUpdateFromSources &&
                                      context.productProperties.scrambleMainJar &&
                                      !context.isStepSkipped(BuildOptions.SCRAMBLING_STEP) &&
                                      context.proprietaryBuildTools.scrambleTool != null) {
      collectCoScramblePluginLayouts(pluginLayouts)
    }
    else {
      emptySet()
    }
    val scopeResult = if (coScramblePluginLayouts.isEmpty()) {
      val buildPlatformJob = fork("build platform lib") {
        spanBuilder("build platform lib").use {
          buildPlatform(
            moduleOutputPatcher = moduleOutputPatcher,
            state = state,
            searchableOptionSet = searchableOptionSet,
            context = context,
            isUpdateFromSources = isUpdateFromSources,
          )
        }
      }

      val buildNonBundledPlugins = fork("build non-bundled plugins") {
        val compressPluginArchive = !isUpdateFromSources && context.options.compressZipFiles
        buildNonBundledPlugins(
          pluginsToPublish = state.pluginsToPublish,
          compressPluginArchive = compressPluginArchive,
          platformEntriesProvider = { buildPlatformJob.await() },
          state = state,
          searchableOptionSet = searchableOptionSet,
          isUpdateFromSources = isUpdateFromSources,
          descriptorCacheContainer = platformLayout.descriptorCacheContainer,
          context = context,
        )
      }

      val bundledPluginsResult = buildBundledPluginsForAllPlatforms(
        state = state,
        pluginLayouts = pluginLayouts,
        isUpdateFromSources = isUpdateFromSources,
        platformEntriesProvider = { buildPlatformJob.await() },
        searchableOptionSetDescriptor = searchableOptionSet,
        descriptorCacheContainer = platformLayout.descriptorCacheContainer,
        context = context,
      )

      val platformItems = buildPlatformJob.await()
      val bundledPluginItems = bundledPluginsResult.descriptors
      context.bootClassPathJarNames = generateCoreClassPath(platformLayout, context, platformItems, bundledPluginItems)

      ContentReport(platform = platformItems, bundledPlugins = bundledPluginItems, nonBundledPlugins = buildNonBundledPlugins.await())
    }
    else {
      val additionalPluginsJob = fork("build additional plugins") {
        copyAdditionalPlugins(pluginDir = context.paths.distAllDir.resolve(PLUGINS_DIRECTORY), context = context)
      }
      // Lay out only co-scramble plugins and their explicit scramble-classpath closure before platform scramble.
      val coScramblePluginLayoutJob = fork("lay out co-scramble plugins") {
        buildBundledPluginsForAllPlatforms(
          state = state,
          pluginLayouts = coScramblePluginLayouts,
          isUpdateFromSources = isUpdateFromSources,
          // never await platform here (would deadlock); per-plugin scramble runs after platform scramble below
          platformEntriesProvider = { emptyList() },
          searchableOptionSetDescriptor = searchableOptionSet,
          descriptorCacheContainer = platformLayout.descriptorCacheContainer,
          context = context,
          layoutOnly = true,
          includeAdditionalPlugins = false,
        )
      }

      val layoutsOfPluginsToScramble = collectLayoutsOfPluginsToScramble(pluginLayouts)
      val coScrambleEntriesJob = fork("collect co-scramble entries") {
        collectCoScrambleEntries(coScramblePluginLayoutJob.await().descriptors, layoutsOfPluginsToScramble = layoutsOfPluginsToScramble)
      }

      val buildPlatformJob = fork("build platform lib") {
        spanBuilder("build platform lib").use {
          buildPlatform(
            moduleOutputPatcher = moduleOutputPatcher,
            state = state,
            searchableOptionSet = searchableOptionSet,
            context = context,
            isUpdateFromSources = isUpdateFromSources,
            coScrambleEntriesProvider = { coScrambleEntriesJob.await() },
            classpathDirsProvider = { collectAllPluginClasspathDirs(coScramblePluginLayoutJob.await().descriptors) },
          )
        }
      }

      val buildNonBundledPlugins = fork("build non-bundled plugins") {
        val compressPluginArchive = !isUpdateFromSources && context.options.compressZipFiles
        buildNonBundledPlugins(
          pluginsToPublish = state.pluginsToPublish,
          compressPluginArchive = compressPluginArchive,
          platformEntriesProvider = { buildPlatformJob.await() },
          state = state,
          searchableOptionSet = searchableOptionSet,
          isUpdateFromSources = isUpdateFromSources,
          descriptorCacheContainer = platformLayout.descriptorCacheContainer,
          context = context,
        )
      }

      val coScramblePluginsResult = coScramblePluginLayoutJob.await()
      val platformItems = buildPlatformJob.await()
      val remainingPluginLayouts = pluginLayouts.asSequence()
        .filter { !coScramblePluginLayouts.contains(it) }
        .toCollection(LinkedHashSet())
      val remainingPluginsResult = buildBundledPluginsForAllPlatforms(
        state = state,
        pluginLayouts = remainingPluginLayouts,
        isUpdateFromSources = false,
        // remaining plugins are laid out after platform scramble; per-plugin scramble runs below
        platformEntriesProvider = { emptyList() },
        searchableOptionSetDescriptor = searchableOptionSet,
        descriptorCacheContainer = platformLayout.descriptorCacheContainer,
        context = context,
        layoutOnly = true,
        includeAdditionalPlugins = false,
      )
      val bundledPluginItems = orderBundledPluginDescriptors(coScramblePluginsResult.descriptors + remainingPluginsResult.descriptors)
      // Per-plugin scramble for non-co-scramble plugins runs after platform scramble.
      scrambleAlreadyLaidOutPlugins(
        descriptors = bundledPluginItems,
        state = state,
        platformEntries = platformItems,
        layoutsOfPluginsToScramble = layoutsOfPluginsToScramble,
        context = context,
      )
      // Write plugin classpath/info now that descriptors reflect the scrambled layout.
      writeBundledPluginInfoAfterScramble(
        state = state,
        isUpdateFromSources = false,
        descriptors = bundledPluginItems,
        additionalPlugins = additionalPluginsJob.await(),
        layoutsOfPluginsToScramble = layoutsOfPluginsToScramble,
        descriptorCacheContainer = platformLayout.descriptorCacheContainer,
        context = context,
      )

      context.bootClassPathJarNames = generateCoreClassPath(platformLayout, context, platformItems, bundledPluginItems)

      ContentReport(platform = platformItems, bundledPlugins = bundledPluginItems, nonBundledPlugins = buildNonBundledPlugins.await())
    }
    join { scopeResult }
  }

  taskScope {
    createBuildThirdPartyLibraryListJob(contentReport.bundled(), context)
    if (context.useModularLoader || context.generateRuntimeModuleRepository) {
      fork("generate runtime module repository") {
        spanBuilder("generate runtime module repository").use {
          generateRuntimeModuleRepositoryForDistribution(contentReport, context, platformLayout)
        }
      }
    }
    join()
  }
  join { contentReport }
}

private fun generateCoreClassPath(
  platformLayout: PlatformLayout,
  context: BuildContext,
  platformDistribution: List<DistributionFileEntry>,
  bundledPluginsDistribution: List<PluginBuildResult>,
): List<String> {
  if (context.useModularLoader) {
    return listOf(PLATFORM_LOADER_JAR)
  }

  val libDir = context.paths.distAllDir.resolve("lib")
  val result = ArrayList<String>()
  generateClassPathByLayoutReport(
    libDir = libDir,
    entries = platformDistribution,
    skipNioFs = isMultiRoutingFileSystemEnabledForProduct(context.productProperties.platformPrefix)
  )
    .mapTo(result) { libDir.relativize(it).toString() }
  val pluginsDir = context.paths.distAllDir.resolve("plugins")
  generateCoreClasspathFromPlugins(platformLayout, bundledPluginsDistribution, context).mapTo(result) { pluginsDir.resolve(it).toString() }
  return result
}

@VisibleForTesting
fun buildPlatform(
  moduleOutputPatcher: ModuleOutputPatcher,
  state: DistributionBuilderState,
  searchableOptionSet: SearchableOptionSetDescriptor?,
  isUpdateFromSources: Boolean,
  context: BuildContext,
  coScrambleEntriesProvider: (() -> List<ScrambleTool.CoScrambleEntry>)? = null,
  classpathDirsProvider: (() -> List<Path>)? = null,
): List<DistributionFileEntry> {
  val distributionFileEntries = buildLib(
    moduleOutputPatcher = moduleOutputPatcher,
    platform = state.platformLayout,
    searchableOptionSetDescriptor = searchableOptionSet,
    context = context,
  )
  if (!isUpdateFromSources && context.productProperties.scrambleMainJar) {
    val tool = context.proprietaryBuildTools.scrambleTool
    if (tool == null) {
      Span.current().addEvent("skip scrambling because `scrambleTool` isn't defined")
    }
    else {
      val coScrambleEntries: List<ScrambleTool.CoScrambleEntry>
      val classpathDirs: List<Path>
      if (context.isStepSkipped(BuildOptions.SCRAMBLING_STEP)) {
        coScrambleEntries = emptyList()
        classpathDirs = emptyList()
      }
      else {
        coScrambleEntries = coScrambleEntriesProvider?.invoke() ?: emptyList()
        classpathDirs = classpathDirsProvider?.invoke() ?: emptyList()
      }
      tool.scramble(
        platformLayout = state.platformLayout,
        platformContent = distributionFileEntries,
        coScrambleEntries = coScrambleEntries,
        classpathDirs = classpathDirs,
        context = context,
      )
    }
  }
  return distributionFileEntries
}

fun collectCoScrambleEntries(plugins: List<PluginBuildResult>, layoutsOfPluginsToScramble: Map<String, PluginLayout>): List<ScrambleTool.CoScrambleEntry> {
  if (plugins.isEmpty()) return emptyList()
  val result = ArrayList<ScrambleTool.CoScrambleEntry>(plugins.size)
  for (plugin in plugins) {
    val layout = layoutsOfPluginsToScramble[plugin.mainModule]
    if (layout == null || !layout.scrambleWithPlatform) continue
    for (jarRelative in layout.pathsToScramble) {
      result.add(
        ScrambleTool.CoScrambleEntry(
          jarFile = plugin.dir.resolve(jarRelative),
          pluginLayout = layout,
          pluginDir = plugin.dir,
        )
      )
    }
  }
  return result
}

fun collectCoScramblePluginLayouts(pluginLayouts: Collection<PluginLayout>): Set<PluginLayout> {
  if (pluginLayouts.none { it.scrambleWithPlatform }) return emptySet()

  val layoutsByMainModule = LinkedHashMap<String, PluginLayout>(pluginLayouts.size)
  for (layout in pluginLayouts) {
    layoutsByMainModule.putIfAbsent(layout.mainModule, layout)
  }

  val result = LinkedHashSet<PluginLayout>()
  val queue = ArrayDeque<PluginLayout>()
  for (layout in pluginLayouts) {
    if (layout.scrambleWithPlatform && result.add(layout)) {
      queue.addLast(layout)
    }
  }

  while (!queue.isEmpty()) {
    val layout = queue.removeFirst()
    for (entry in layout.scrambleClasspathPlugins) {
      val dependency = layoutsByMainModule.get(entry.pluginMainModuleName) ?: error(
        "Plugin '${layout.directoryName}' is configured with scrambleWithPlatform() and references " +
        "scrambleClasspathPlugin('${entry.pluginMainModuleName}'), but that plugin is not bundled in this product"
      )
      if (result.add(dependency)) {
        queue.addLast(dependency)
      }
    }
  }

  return result
}

/**
 * Co-scramble plugins are valid only as bundled plugins. A standalone publish zip is built through
 * the per-plugin path, where [PluginLayout.scrambleWithPlatform] layouts are intentionally rejected.
 */
fun validateCoScramblePluginsAreNotPublished(pluginsToPublish: Collection<PluginLayout>) {
  for (layout in pluginsToPublish) {
    check(!layout.scrambleWithPlatform) {
      "Plugin '${layout.directoryName}' is configured with scrambleWithPlatform() but is also configured to be published. " +
      "Co-scramble plugins are bundled-only."
    }
  }
}

/**
 * Walks every laid-out plugin's `lib/` directory and returns every directory containing jars
 * (e.g. `lib`, `lib/modules`, plugin-specific subdirs like `lib/frontend-split`). Pass to
 * [ScrambleTool.scramble]'s `classpathDirs` so the run can resolve any cross-plugin reference
 * during trim/obfuscate.
 */
fun collectAllPluginClasspathDirs(plugins: List<PluginBuildResult>): List<Path> {
  if (plugins.isEmpty()) return emptyList()
  val result = LinkedHashSet<Path>()
  for (buildResult in plugins) {
    val libDir = buildResult.dir.resolve("lib")
    if (!Files.isDirectory(libDir)) continue
    Files.walk(libDir).use { stream ->
      stream
        .filter { Files.isDirectory(it) }
        .sorted(compareBy<Path> { it.toString() })
        .forEach(result::add)
    }
  }
  return result.toList()
}

private fun orderBundledPluginDescriptors(descriptors: List<PluginBuildResult>): List<PluginBuildResult> {
  if (descriptors.size < 2) return descriptors
  val distributionOrder = HashMap<Pair<OsFamily?, JvmArchitecture?>, Int>(SUPPORTED_DISTRIBUTIONS.size + 1)
  distributionOrder.put(Pair(null, null), 0)
  for ((index, distribution) in SUPPORTED_DISTRIBUTIONS.withIndex()) {
    distributionOrder.put(Pair(distribution.os, distribution.arch), index + 1)
  }
  return descriptors.sortedWith(
    compareBy<PluginBuildResult> { distributionOrder.get(Pair(it.os, it.arch)) ?: Int.MAX_VALUE }
      .thenBy { it.mainModule }
  )
}

@VisibleForTesting
fun testBuildBundledPluginsForAllPlatforms(
  state: DistributionBuilderState,
  pluginLayouts: Set<PluginLayout>,
  platformEntriesProvider: () -> List<DistributionFileEntry>,
  descriptorCacheContainer: DescriptorCacheContainer,
  context: BuildContext,
  includeAdditionalPlugins: Boolean = true,
): List<DistFile> {
  buildBundledPluginsForAllPlatforms(
    state = state,
    context = context,
    platformEntriesProvider = platformEntriesProvider,
    pluginLayouts = pluginLayouts,
    isUpdateFromSources = false,
    searchableOptionSetDescriptor = null,
    descriptorCacheContainer = descriptorCacheContainer,
    includeAdditionalPlugins = includeAdditionalPlugins,
  )
  return context.getDistFiles(os = null, arch = null, libcImpl = null).filter { it.relativePath == PLUGIN_CLASSPATH }
}

/**
 * Lays out the given bundled plugins (no scrambling) so the caller can invoke [buildPlatform] with
 * `coScrambleEntriesProvider` / `classpathDirsProvider` populated from [collectCoScrambleEntries]
 * and [collectAllPluginClasspathDirs].
 */
@VisibleForTesting
fun testLayoutBundledPlugins(
  state: DistributionBuilderState,
  pluginLayouts: Set<PluginLayout>,
  descriptorCacheContainer: DescriptorCacheContainer,
  context: BuildContext,
  includeAdditionalPlugins: Boolean = true,
): BundledPluginsBuildResult {
  return buildBundledPluginsForAllPlatforms(
    state = state,
    pluginLayouts = pluginLayouts,
    isUpdateFromSources = false,
    // never await platform here (would deadlock)
    platformEntriesProvider = { emptyList() },
    searchableOptionSetDescriptor = null,
    descriptorCacheContainer = descriptorCacheContainer,
    context = context,
    layoutOnly = true,
    includeAdditionalPlugins = includeAdditionalPlugins,
  )
}

/**
 * Validates module structure to ensure all module dependencies are included.
 */
fun validateModuleStructure(platform: PlatformLayout, context: BuildContext) {
  if (context.options.validateModuleStructure) {
    ModuleStructureValidator(context = context, allProductModules = platform.includedModules).validate()
  }
}

/** Stays `suspend` because the additional plugin paths come from a suspend member of the product properties. The copy itself blocks on the virtual thread. */
fun copyAdditionalPlugins(pluginDir: Path, context: BuildContext): List<Pair<Path, List<Path>>>? {
  val additionalPluginPaths = context.productProperties.getAdditionalPluginPaths(context)
  if (additionalPluginPaths.isEmpty()) {
    return null
  }

  return spanBuilder("copy additional plugins").use {
    val allEntries = mutableListOf<Pair<Path, List<Path>>>()
    for (sourceDir in additionalPluginPaths) {
      // A planned pack copies no plugin, so it gives the source directory and its jars. The plugin class path reads the
      // descriptor from a jar and states each jar relative to the plugin directory, whose name is the same.
      val targetDir = if (context.options.planOnlyPackaging) {
        sourceDir
      }
      else {
        pluginDir.resolve(sourceDir.fileName).also { copyDir(sourceDir, it) }
      }
      val entries = targetDir.resolve(LIB_DIRECTORY).listDirectoryEntries("*.jar")
      check(entries.isNotEmpty()) {
        "Suspicious additional plugin (no 'lib/*.jar' files): $sourceDir"
      }
      allEntries.add(targetDir to entries)
    }
    allEntries
  }
}

fun nonBundledPluginsStageDir(context: BuildContext): Path {
  return context.paths.tempDir.resolve("non-bundled-plugins-${context.applicationInfo.productCode}")
}

internal const val PLUGINS_DIRECTORY = "plugins"
internal const val LIB_DIRECTORY = "lib"

const val PLUGIN_CLASSPATH: String = "$PLUGINS_DIRECTORY/plugin-classpath.txt"

internal val PLUGIN_LAYOUT_COMPARATOR_BY_MAIN_MODULE: Comparator<PluginLayout> = compareBy { it.mainModule }

@VisibleForTesting
class PluginRepositorySpec(
  @JvmField val pluginZip: Path,
  /**
   * Content of plugin.xml. It is used to read meta-information (e.g., version, name) and dependencies.
   * So, we don't need to use proper (say, after scrambling) content here.
   */
  @JvmField val pluginXml: ByteArray,
)

fun getPluginLayoutsByJpsModuleNames(modules: Collection<String>, productLayout: ProductModulesLayout, toPublish: Boolean = false): MutableSet<PluginLayout> {
  if (modules.isEmpty()) {
    return createPluginLayoutSet(expectedSize = 0)
  }

  val layoutsByMainModule = productLayout.pluginLayouts.value.groupByTo(HashMap()) { it.mainModule }
  val result = createPluginLayoutSet(modules.size)
  for (moduleName in modules) {
    val layouts = layoutsByMainModule.get(moduleName) ?: mutableListOf(PluginLayout.pluginAuto(listOf(moduleName)))
    if (toPublish && layouts.size == 2 && layouts.get(0).bundlingRestrictions != layouts.get(1).bundlingRestrictions) {
      layouts.retainAll { it.bundlingRestrictions == PluginBundlingRestrictions.MARKETPLACE }
    }
    layouts.retainAll { it.bundlingRestrictions.includeInDistribution != PluginDistribution.CROSS_PLATFORM_DIST_ONLY }
    for (layout in layouts) {
      check(result.add(layout)) {
        "Plugin layout for module $moduleName is already added (duplicated module name?)"
      }
    }
  }
  return result
}

/**
 * Collects executable file patterns from bundled plugins for a specific platform distribution.
 * Returns patterns relative to distribution root (e.g., "plugins/plugin-name/bin/script.sh").
 */
internal fun collectPluginExecutablePatterns(
  context: BuildContext,
  os: OsFamily,
  arch: JvmArchitecture,
  libc: LibcImpl,
): Sequence<String> {
  val productLayout = context.productProperties.productLayout
  val bundledPluginLayouts = getPluginLayoutsByJpsModuleNames(
    modules = productLayout.bundledPluginModules,
    productLayout = productLayout
  )

  val platformDistribution = SupportedDistribution(os, arch, libc)
  return bundledPluginLayouts.asSequence()
    .flatMap { plugin ->
      plugin.executableFiles(platformDistribution).asSequence().map { path -> "plugins/${plugin.directoryName}/$path" }
    }
}

private fun basePath(moduleName: String, outputProvider: ModuleOutputProvider): Path {
  return Path.of(JpsPathUtil.urlToPath(outputProvider.findRequiredModule(moduleName).contentRootsList.urls.first()))
}

fun buildLib(
  moduleOutputPatcher: ModuleOutputPatcher,
  platform: PlatformLayout,
  searchableOptionSetDescriptor: SearchableOptionSetDescriptor?,
  context: BuildContext,
): List<DistributionFileEntry> {
  val targetDirectory = context.paths.distAllDir
  val libDirMappings = layoutPlatformDistribution(
    moduleOutputPatcher = moduleOutputPatcher,
    targetDir = targetDirectory,
    platform = platform,
    searchableOptionSet = searchableOptionSetDescriptor,
    copyFiles = true,
    context = context,
  )
  context.proprietaryBuildTools.scrambleTool?.validatePlatformLayout(platform.includedModules, context)
  return libDirMappings
}

internal fun layoutPlatformDistribution(
  moduleOutputPatcher: ModuleOutputPatcher,
  targetDir: Path,
  platform: PlatformLayout,
  searchableOptionSet: SearchableOptionSetDescriptor?,
  copyFiles: Boolean,
  context: BuildContext,
): List<DistributionFileEntry> {
  val selectedModules = platform.includedModules
  val selectedModuleNames = selectedModules.mapTo(HashSet(), ModuleItem::moduleName)
  if (copyFiles) {
    taskScope {
      if (selectedModuleNames.contains("intellij.platform.ide.impl")) {
        createStatisticsRecorderBundledMetadataProviderTask(moduleOutputPatcher, context)
      }
      // The stamped resource is the only application-info source at run time. See ApplicationNamesInfo.loadData.
      val appInfoModuleName = context.productProperties.applicationInfoModule
      if (selectedModuleNames.contains(appInfoModuleName)) fork("write application info resource") {
        spanBuilder("write application info resource").use {
          val appInfoResourcePath = applicationInfoResourcePath(context)
          val outputProvider = context.outputProvider
          checkApplicationInfoResourceOwner(
            platformModules = platform.includedModules.mapTo(LinkedHashSet(), ModuleItem::moduleName),
            applicationInfoModule = appInfoModuleName,
            resourcePath = appInfoResourcePath,
          ) { moduleName ->
            val module = outputProvider.findRequiredModule(moduleName)
            outputProvider.findFileInModuleSources(module = module, relativePath = appInfoResourcePath, onlyProductionSources = true) != null
          }
          val appInfoModule = outputProvider.findRequiredModule(appInfoModuleName)
          outputProvider.readFileContentFromModuleOutput(appInfoModule, appInfoResourcePath)
            ?: error("'$appInfoResourcePath' is not in the output of '$appInfoModuleName'")
          moduleOutputPatcher.patchModuleOutput(
            moduleName = appInfoModuleName,
            path = appInfoResourcePath,
            content = context.appInfoXml,
            overwrite = PatchOverwriteMode.TRUE,
          )
        }
      }
      join()
    }
  }

  return spanBuilder("layout lib")
    .setAttribute("path", targetDir.toString())
    .use {
      layoutDistribution(
        layout = platform,
        platformLayout = platform,
        targetDir = targetDir,
        copyFiles = copyFiles,
        moduleOutputPatcher = moduleOutputPatcher,
        includedModules = selectedModules,
        searchableOptionSet = searchableOptionSet,
        cachedDescriptorWriterProvider = null,
        context = context,
      ).first
    }
}

/** The resource `ApplicationNamesInfo.loadData` reads at run time. [layoutPlatformDistribution] stamps it. */
internal fun applicationInfoResourcePath(context: BuildContext): String {
  return "idea/${context.productProperties.platformPrefix ?: ""}ApplicationInfo.xml"
}

/**
 * Fails when a platform module other than [applicationInfoModule] holds [resourcePath].
 *
 * The IDE reads the first resource in classpath order, so a second owner in `lib/` would replace the stamped
 * application info silently. [holdsResource] answers for one module name. The check asks the platform modules only,
 * so a library jar that holds the resource is not covered.
 */
@VisibleForTesting
fun checkApplicationInfoResourceOwner(
  platformModules: Collection<String>,
  applicationInfoModule: String,
  resourcePath: String,
  holdsResource: (String) -> Boolean,
) {
  val otherOwners = platformModules.filter { it != applicationInfoModule && holdsResource(it) }
  check(otherOwners.isEmpty()) {
    "The resource '$resourcePath' must be in the application-info module '$applicationInfoModule' only, " +
    "but the platform also packs it from: ${otherOwners.joinToString()}"
  }
}

fun getOsAndArchSpecificDistDirectory(osFamily: OsFamily, arch: JvmArchitecture, libc: LibcImpl, context: BuildContext): Path {
  return context.paths.buildOutputDir.resolve(
    "dist.${osFamily.distSuffix}.${arch.name}${
      if (libc == LinuxLibcImpl.MUSL) {
        "-musl"
      }
      else {
        ""
      }
    }"
  )
}

private fun TaskScope.createBuildBrokenPluginListJob(context: BuildContext): Subtask<Unit?> {
  val buildString = context.fullBuildNumber
  return createSkippableJob(
    spanBuilder("build broken plugin list").setAttribute("buildNumber", buildString),
    BuildOptions.BROKEN_PLUGINS_LIST_STEP,
    context,
  ) {
    val data = buildBrokenPlugins(currentBuildString = buildString, isInDevelopmentMode = context.options.isInDevelopmentMode, session = context.httpSession)
    if (data != null) {
      context.addDistFile(DistFile(content = InMemoryDistFileContent(data), relativePath = "bin/brokenPlugins.db"))
    }
  }
}

private fun TaskScope.createBuildThirdPartyLibraryListJob(entries: Sequence<DistributionFileEntry>, context: BuildContext) {
  createSkippableJob(
    spanBuilder("generate table of licenses for used third-party libraries"),
    BuildOptions.THIRD_PARTY_LIBRARIES_LIST_STEP, context
  ) {
    val generator = createLibraryLicensesListGenerator(
      context = context,
      licenseList = context.productProperties.allLibraryLicenses,
      usedModulesNames = getIncludedModules(entries).toHashSet(),
    )
    val distAllDir = context.paths.distAllDir
    Files.createDirectories(distAllDir)

    val htmlFilePath = distAllDir.resolve("license/third-party-libraries.html")
    val jsonFilePath = distAllDir.resolve("license/third-party-libraries.json")

    generator.generateHtml(htmlFilePath)
    generator.generateJson(jsonFilePath)

    if (context.productProperties.generateLibraryLicensesTable) {
      val artifactNamePrefix = context.productProperties.getBaseArtifactName(context)
      val htmlArtifact = context.paths.artifactDir.resolve("$artifactNamePrefix-third-party-libraries.html")
      val jsonArtifact = context.paths.artifactDir.resolve("$artifactNamePrefix-third-party-libraries.json")
      Files.createDirectories(context.paths.artifactDir)
      Files.copy(htmlFilePath, htmlArtifact)
      Files.copy(jsonFilePath, jsonArtifact)
      context.notifyArtifactBuilt(htmlArtifact)
      context.notifyArtifactBuilt(jsonArtifact)
    }
  }
}

internal fun satisfiesBundlingRequirements(plugin: PluginLayout, osFamily: OsFamily?, arch: JvmArchitecture?, context: BuildContext): Boolean {
  return satisfiesBundlingRequirements(plugin, osFamily, arch, context.options.bundledPluginDirectoriesToSkip) { distribution ->
    if (context.options.useReleaseCycleRelatedBundlingRestrictions) {
      val isNightly = context.isNightlyBuild
      val isEap = context.applicationInfo.isEAP
      when (distribution) {
        PluginDistribution.ALL -> true
        PluginDistribution.NOT_FOR_RELEASE -> isNightly || isEap
        PluginDistribution.NOT_FOR_PUBLIC_BUILDS -> isNightly
        PluginDistribution.CROSS_PLATFORM_DIST_ONLY -> false
      }
    }
    else {
      true
    }
  }
}

/**
 * Applies the dev path's bundling rules without release-cycle restrictions or build context access.
 *
 * With [acceptsMarketplace], a marketplace layout serves every platform. The distribution gives such a layout to a
 * plugin that the product publishes, as the old update path builds it.
 */
internal fun satisfiesDevBundlingRequirements(
  plugin: PluginLayout,
  osFamily: OsFamily?,
  arch: JvmArchitecture?,
  bundledPluginDirectoriesToSkip: Collection<String>,
  acceptsMarketplace: Boolean = false,
): Boolean {
  if (acceptsMarketplace && plugin.bundlingRestrictions == PluginBundlingRestrictions.MARKETPLACE) {
    return !bundledPluginDirectoriesToSkip.contains(plugin.directoryName)
  }
  return satisfiesBundlingRequirements(plugin, osFamily, arch, bundledPluginDirectoriesToSkip) { true }
}

private fun satisfiesBundlingRequirements(
  plugin: PluginLayout,
  osFamily: OsFamily?,
  arch: JvmArchitecture?,
  bundledPluginDirectoriesToSkip: Collection<String>,
  releaseCycleAllows: (PluginDistribution) -> Boolean,
): Boolean {
  if (bundledPluginDirectoriesToSkip.contains(plugin.directoryName)) {
    return false
  }

  val bundlingRestrictions = plugin.bundlingRestrictions
  if (bundlingRestrictions == PluginBundlingRestrictions.MARKETPLACE) {
    return false
  }

  if (bundlingRestrictions.includeInDistribution == PluginDistribution.CROSS_PLATFORM_DIST_ONLY) {
    return false
  }

  if (!releaseCycleAllows(bundlingRestrictions.includeInDistribution)) {
    return false
  }

  return when {
    osFamily == null && bundlingRestrictions.supportedOs != OsFamily.ALL -> false
    osFamily != null && (bundlingRestrictions.supportedOs == OsFamily.ALL || !bundlingRestrictions.supportedOs.contains(osFamily)) -> false
    arch == null && bundlingRestrictions.supportedArch != JvmArchitecture.ALL -> false
    else -> arch == null || bundlingRestrictions.supportedArch.contains(arch)
  }
}

internal fun layoutDistribution(
  layout: BaseLayout,
  platformLayout: PlatformLayout,
  targetDir: Path,
  copyFiles: Boolean,
  moduleOutputPatcher: ModuleOutputPatcher,
  includedModules: Collection<ModuleItem>,
  searchableOptionSet: SearchableOptionSetDescriptor?,
  cachedDescriptorWriterProvider: ScopedCachedDescriptorContainer?,
  nativeFilesInPluginDir: Boolean = false,
  pluginNativeFilesTarget: PluginNativeFilesTarget? = null,
  context: BuildContext,
): Pair<List<DistributionFileEntry>, Path> {
  if (copyFiles) {
    taskScope {
      val includedModuleNames = includedModules.mapTo(HashSet(), ModuleItem::moduleName)
      val relevantModuleExcludes = layout.moduleExcludes.filterKeys(includedModuleNames::contains)
      if (relevantModuleExcludes.isNotEmpty()) {
        fork("check module excludes") {
          checkModuleExcludes(
            moduleExcludes = relevantModuleExcludes,
            isPlanOnly = context.options.planOnlyPackaging,
            outputProvider = context.outputProvider,
          )
        }
      }

      Files.createDirectories(targetDir)
      // patchers must be executed _before_ packing, because patchers patch the module output
      val patchers = layout.patchersFor(classicDev = context.options.isDevDistribution)
      if (!patchers.isEmpty()) {
        spanBuilder("execute custom patchers").setAttribute("count", patchers.size.toLong()).use {
          for (patcher in patchers) {
            patcher(moduleOutputPatcher, platformLayout, context)
          }
        }
      }
      join()
    }
  }

  val packMode = when {
    !copyFiles -> JarPackMode.LAYOUT_ONLY
    context.options.planOnlyPackaging -> JarPackMode.PLAN
    else -> JarPackMode.WRITE
  }
  val entries = taskScope {
    val tasks = ArrayList<Subtask<Collection<DistributionFileEntry>>>(2)
    val outputDir = targetDir.resolve(LIB_DIRECTORY)
    // a virtual thread, because the layout computation under `JarPackager.pack` blocks. It reads a module
    // output, a library root and a file attribute.
    tasks.add(fork("pack $outputDir") {
      spanBuilder("pack").setAttribute("outputDir", outputDir.toString()).use {
        JarPackager.packWithMode(
          includedModules = includedModules,
          outputDir = outputDir,
          layout = layout,
          platformLayout = platformLayout,
          moduleOutputPatcher = moduleOutputPatcher,
          searchableOptionSet = searchableOptionSet,
          mode = packMode,
          descriptorCache = cachedDescriptorWriterProvider,
          nativeFilesInPluginDir = nativeFilesInPluginDir,
          pluginNativeFilesTarget = pluginNativeFilesTarget,
          context = context,
        )
      }
    })

    // the resources are copies and generated files, which a planned pack does not write
    if (packMode == JarPackMode.WRITE &&
        !context.options.skipCustomResourceGenerators &&
        (layout.resourcePaths.isNotEmpty() || layout is PluginLayout && !layout.resourceGenerators.isEmpty())) {
      tasks.add(fork("pack additional resources") {
        spanBuilder("pack additional resources").use {
          layoutAdditionalResources(layout, targetDir, context)
          emptyList()
        }
      })
    }

    join { tasks.flatMap { it.get() } }
  }

  return entries to targetDir
}

private fun layoutResourcePaths(layout: BaseLayout, targetDirectory: Path, outputProvider: ModuleOutputProvider) {
  val missing = ArrayList<String>()
  val dropped = ArrayList<String>()
  for (resourceData in layout.resourcePaths) {
    val source = basePath(resourceData.moduleName, outputProvider).resolve(resourceData.resourcePath).normalize()
    if (!Files.exists(source)) {
      // All of them, not just the first: these name checkout paths, and a build assembling from a materialized
      // project tree has to declare every one of them, so discovering them one failed build at a time is a trap.
      missing.add("'${resourceData.resourcePath}' of module '${resourceData.moduleName}' (expected at $source)")
      continue
    }
    val target = targetDirectory.resolve(resourceData.relativeOutputPath).normalize()
    val copied = if (Files.isRegularFile(source)) {
      copyFileToDir(source, target)
      listOf(target.resolve(source.fileName))
    }
    else {
      copyDir(source, target)
    }
    dropped.addAll(dropCheckoutExecutableBits(copied).map { targetDirectory.relativize(it).invariantSeparatorsPathString })
  }

  check(missing.isEmpty()) {
    "Resource paths of layout '$layout' do not exist:\n  " + missing.joinToString(separator = "\n  ")
  }
  if (dropped.isNotEmpty()) {
    Span.current().addEvent("checkout executable bits dropped", Attributes.of(
      AttributeKey.stringKey("layout"), layout.toString(),
      AttributeKey.stringArrayKey("files"), dropped.sorted(),
    ))
  }
}

/**
 * Removes the executable bits of the regular files in [files], which a copy from the checkout wrote, and returns the files
 * that had one.
 *
 * The mode of a checkout file depends on the host: a Windows checkout has none. So a file of the checkout is executable
 * in a distribution only when its layout declares it, see [PluginLayout.PluginLayoutBuilder.withExecutable].
 */
internal fun dropCheckoutExecutableBits(files: List<Path>): List<Path> {
  val dropped = ArrayList<Path>()
  for (file in files) {
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || !Files.getFileStore(file).supportsFileAttributeView("posix")) {
      continue
    }
    val permissions = Files.getPosixFilePermissions(file)
    if (permissions.removeAll(EXECUTE_PERMISSIONS)) {
      Files.setPosixFilePermissions(file, permissions)
      dropped.add(file)
    }
  }
  return dropped
}

private val EXECUTE_PERMISSIONS: Set<PosixFilePermission> =
  EnumSet.of(PosixFilePermission.OWNER_EXECUTE, PosixFilePermission.GROUP_EXECUTE, PosixFilePermission.OTHERS_EXECUTE)

private fun layoutAdditionalResources(layout: BaseLayout, targetDirectory: Path, context: BuildContext) {
  layoutResourcePaths(layout = layout, targetDirectory = targetDirectory, outputProvider = context.outputProvider)
  if (layout !is PluginLayout) {
    return
  }

  val resourceGenerators = layout.resourceGeneratorsFor(classicDev = context.options.isDevDistribution)
  if (!resourceGenerators.isEmpty()) {
    spanBuilder("generate and pack resources").use {
      for (item in resourceGenerators) {
        item(targetDirectory, context)
      }
    }
  }
}

private fun checkModuleExcludes(moduleExcludes: Map<String, List<String>>, isPlanOnly: Boolean, outputProvider: ModuleOutputProvider) {
  for (module in moduleExcludes.keys) {
    val jpsModule = outputProvider.findRequiredModule(module)
    // a plan names the output of a module that is not compiled
    if (isPlanOnly && outputProvider.getPlannedModuleOutputs(jpsModule) != null) {
      continue
    }
    check(outputProvider.getModuleOutputRoots(jpsModule).all(Files::exists)) {
      "There are excludes defined for module '${module}', but the module wasn't compiled;" +
      " most probably it means that '${module}' isn't included in the product distribution," +
      " so it doesn't make sense to define excludes for it."
    }
  }
}
