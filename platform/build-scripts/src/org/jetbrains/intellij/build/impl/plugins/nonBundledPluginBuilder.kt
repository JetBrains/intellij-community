// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("TestOnlyProblems")

package org.jetbrains.intellij.build.impl.plugins

import com.intellij.openapi.util.SystemInfoRt
import com.intellij.openapi.util.io.NioFiles
import com.intellij.platform.buildScripts.concurrency.TaskScope
import com.intellij.util.xml.dom.readXmlAsModel
import com.jetbrains.plugin.structure.base.plugin.PluginCreationFail
import com.jetbrains.plugin.structure.base.plugin.PluginCreationSuccess
import com.jetbrains.plugin.structure.intellij.plugin.IdePluginManager
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.Span
import kotlinx.serialization.Serializable
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.BuildOptions
import org.jetbrains.intellij.build.JvmArchitecture
import org.jetbrains.intellij.build.NativeBinaryDownloader
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.PLUGIN_XML_RELATIVE_PATH
import org.jetbrains.intellij.build.PluginBundlingRestrictions
import org.jetbrains.intellij.build.SearchableOptionSetDescriptor
import org.jetbrains.intellij.build.classPath.PluginBuildResult
import org.jetbrains.intellij.build.executeStep
import org.jetbrains.intellij.build.getUnprocessedPluginXmlContent
import org.jetbrains.intellij.build.impl.BUILT_IN_HELP_MODULE_NAME
import org.jetbrains.intellij.build.impl.DescriptorCacheContainer
import org.jetbrains.intellij.build.impl.DistributionBuilderState
import org.jetbrains.intellij.build.impl.PLUGIN_LAYOUT_COMPARATOR_BY_MAIN_MODULE
import org.jetbrains.intellij.build.impl.PluginLayout
import org.jetbrains.intellij.build.impl.PluginRepositorySpec
import org.jetbrains.intellij.build.impl.SUPPORTED_DISTRIBUTIONS
import org.jetbrains.intellij.build.impl.ZipSpecEntry
import org.jetbrains.intellij.build.impl.assertRelativePathIsCorrectForPackaging
import org.jetbrains.intellij.build.impl.buildHelpPlugin
import org.jetbrains.intellij.build.impl.buildPublishedPlatformVariantResources
import org.jetbrains.intellij.build.impl.executableFileUnixMode
import org.jetbrains.intellij.build.impl.generatePluginRepositoryMetaFile
import org.jetbrains.intellij.build.impl.handleCustomPlatformSpecificAssets
import org.jetbrains.intellij.build.impl.nonBundledPluginsStageDir
import org.jetbrains.intellij.build.impl.projectStructureMapping.DistributionFileEntry
import org.jetbrains.intellij.build.impl.regularFileUnixMode
import org.jetbrains.intellij.build.impl.runDistInstallerJson
import org.jetbrains.intellij.build.impl.runDistInstallerPrimitive
import org.jetbrains.intellij.build.impl.validateCoScramblePluginsAreNotPublished
import org.jetbrains.intellij.build.impl.withDistInstallerTempDirectory
import org.jetbrains.intellij.build.impl.zipSpecWithDistInstaller
import org.jetbrains.intellij.build.io.ZipArchiver
import org.jetbrains.intellij.build.io.archiveDir
import org.jetbrains.intellij.build.io.writeNewZipWithoutIndex
import org.jetbrains.intellij.build.telemetry.TraceManager.spanBuilder
import org.jetbrains.intellij.build.telemetry.use
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.name

internal fun buildNonBundledPlugins(
  pluginsToPublish: Set<PluginLayout>,
  compressPluginArchive: Boolean,
  platformEntriesProvider: (() -> List<DistributionFileEntry>)?,
  state: DistributionBuilderState,
  searchableOptionSet: SearchableOptionSetDescriptor?,
  isUpdateFromSources: Boolean,
  descriptorCacheContainer: DescriptorCacheContainer,
  context: BuildContext,
): List<PluginBuildResult> {
  return context.executeStep(spanBuilder("build non-bundled plugins").setAttribute("count", state.pluginsToPublish.size.toLong()), BuildOptions.NON_BUNDLED_PLUGINS_STEP) {
    buildNonBundledPlugins(
      tasks = this,
      pluginsToPublish = pluginsToPublish,
      compressPluginArchive = compressPluginArchive,
      platformEntriesProvider = platformEntriesProvider,
      state = state,
      searchableOptionSet = searchableOptionSet,
      isUpdateFromSources = isUpdateFromSources,
      descriptorCacheContainer = descriptorCacheContainer,
      context = context,
    )
  } ?: emptyList()
}

private fun buildNonBundledPlugins(
  tasks: TaskScope,
  pluginsToPublish: Set<PluginLayout>,
  compressPluginArchive: Boolean,
  platformEntriesProvider: (() -> List<DistributionFileEntry>)?,
  state: DistributionBuilderState,
  searchableOptionSet: SearchableOptionSetDescriptor?,
  isUpdateFromSources: Boolean,
  descriptorCacheContainer: DescriptorCacheContainer,
  context: BuildContext,
): List<PluginBuildResult> {
  if (pluginsToPublish.isEmpty()) {
    return emptyList()
  }
  validateCoScramblePluginsAreNotPublished(pluginsToPublish)

  val isPlanOnly = context.options.planOnlyPackaging
  // A planned pack archives no plugin, and only the repository of archived plugins reads the keymap plugins.
  val buildKeymapPluginsTask = if (isPlanOnly || context.options.buildStepsToSkip.contains(BuildOptions.KEYMAP_PLUGINS_STEP)) {
    null
  }
  else {
    tasks.fork("build keymap plugins") {
      buildKeymapPlugins(targetDir = context.nonBundledPluginsToBePublished, context = context)
    }
  }

  val stageDir = nonBundledPluginsStageDir(context)
  NioFiles.deleteRecursively(stageDir)

  // buildPlugins pluginBuilt listener is called concurrently
  val pluginSpecs = ConcurrentLinkedQueue<PluginRepositorySpec>()
  val archivesForBlockMap = ConcurrentLinkedQueue<Path>()
  val isPluginArchiveEnabled = !context.isStepSkipped(BuildOptions.ARCHIVE_PLUGINS)
  val prepareCustomPluginRepository = context.productProperties.productLayout.prepareCustomPluginRepositoryForPublishedPlugins && isPluginArchiveEnabled
  val isPluginValidationEnabled = !isUpdateFromSources && !context.isStepSkipped(BuildOptions.VALIDATE_PLUGINS_TO_BE_PUBLISHED)
  val distInstallerTool = lazy { NativeBinaryDownloader.getDistTool(context, "dist-installer") }
  val pluginDirs = getOsSpecificNonBundledPluginsDirs(context)
  val mappings = pluginDirs.mapNotNull { (os, arch, targetDir) ->
    if (os != null && arch != null && !context.shouldBuildDistributionForOS(os, arch)) {
      return@mapNotNull null
    }

    val filteredPlugins = pluginsToPublish.filter {
      satisfiesOsArchRestrictions(plugin = it, osFamily = os, arch = arch)
    }.sortedWith(PLUGIN_LAYOUT_COMPARATOR_BY_MAIN_MODULE)

    Span.current().addEvent("build non-bundled plugins")
      .setAttribute("os", os?.osId ?: "all")
      .setAttribute("arch", arch?.name ?: "all")
      .setAttribute("count", filteredPlugins.size.toLong())
      .setAttribute("outDir", targetDir.toString())

    if (filteredPlugins.isEmpty()) {
      return@mapNotNull null
    }

    buildPlugins(
      plugins = filteredPlugins,
      os = os,
      arch = arch,
      targetDir = targetDir,
      state = state,
      platformEntriesProvider = platformEntriesProvider,
      searchableOptionSet = searchableOptionSet,
      descriptorCacheContainer = descriptorCacheContainer,
      nativeFilesInPluginDir = true,
      context = context,
    ) { pluginBuildResult, layout, pluginDirOrFile ->
      val pluginXml = checkNotNull(descriptorCacheContainer.forPlugin(pluginDirOrFile).getCachedFileData(PLUGIN_XML_RELATIVE_PATH)) {
        "Patched plugin descriptor is not found for module ${pluginBuildResult.mainModule} in '$pluginDirOrFile'"
      }
      val pluginVersion = if (pluginBuildResult.mainModule == BUILT_IN_HELP_MODULE_NAME) {
        context.buildNumber
      }
      else if (layout != null) {
        val outputProvider = context.outputProvider
        val pluginModule = outputProvider.findRequiredModule(pluginBuildResult.mainModule)
        var cachedPluginXml: String? = null
        val pluginXmlSupplier: () -> String = {
          cachedPluginXml ?: getUnprocessedPluginXmlContent(pluginModule, outputProvider)
            .decodeToString()
            .also { cachedPluginXml = it }
        }
        layout.versionEvaluator.evaluate(
          pluginXmlSupplier = pluginXmlSupplier,
          context = context,
        ).pluginVersion
      }
      else {
        //this is used only for plugins built by Bazel; a Bazel rule should be used to produce zip archives for them instead, see IJPL-256345
        readPluginVersion(pluginXml) ?: error("Cannot read the plugin version for ${pluginBuildResult.dir}")
      }

      val targetDirectory = if (context.pluginAutoPublishList.test(pluginBuildResult)) {
        context.nonBundledPluginsToBePublished
      }
      else {
        context.nonBundledPlugins
      }
      val pluginDirectoryName = layout?.directoryName ?: pluginBuildResult.dir.name
      val destFile = targetDirectory.resolve("$pluginDirectoryName-$pluginVersion.zip")
      pluginSpecs.add(PluginRepositorySpec(destFile, pluginXml))

      if (layout != null && os != null && arch != null && !isPlanOnly) {
        buildPublishedPlatformVariantResources(plugin = layout, os = os, arch = arch, pluginDir = pluginDirOrFile, context = context)
      }

      val entries = if (layout != null) {
        handleCustomPlatformSpecificAssets(
          layout = layout,
          targetPlatform = null,
          context = context,
          pluginDir = pluginDirOrFile,
          classicDev = context.options.isDevDistribution,
          runCustomAssetShimTasks = false,
          write = !isPlanOnly,
        )
      }
      else {
        emptyList()
      }

      if (isPluginArchiveEnabled) {
        archivePlugin(
          optimizedZip = (layout == null || !layout.enableSymlinksAndExecutableResources && layout.executableDeclarations.isEmpty()) &&
                         pluginBuildResult.fileModes.isEmpty(),
          executables = layout?.executableDeclarations?.map { it.path }.orEmpty(),
          fileModes = pluginBuildResult.fileModes,
          source = pluginDirOrFile,
          target = destFile,
          compress = compressPluginArchive,
          context = context,
        )
        if (compressPluginArchive) {
          archivesForBlockMap.add(destFile)
        }

        if (isPluginValidationEnabled) {
          validatePublishedPlugin(file = destFile, mainModule = pluginBuildResult.mainModule, context = context)
        }
      }

      entries
    }
  }.flatten()

  if (archivesForBlockMap.isNotEmpty()) {
    val files = archivesForBlockMap.sorted()
    spanBuilder("build plugin blockmaps").setAttribute("count", files.size.toLong()).use {
      buildBlockMaps(files = files, tool = distInstallerTool.value)
    }
  }

  // only the repository of archived plugins reads the help plugin too
  val helpPluginSpec = if (isPlanOnly) {
    null
  }
  else {
    buildHelpPlugin(
      pluginVersion = context.pluginBuildNumber,
      targetDir = context.nonBundledPluginsToBePublished,
      context = context,
    )
  }
  if (helpPluginSpec != null) {
    val helpDirectoryName = helpPluginSpec.pluginZip.fileName.toString().removeSuffix(".zip")
    descriptorCacheContainer.forPlugin(context.nonBundledPluginsToBePublished.resolve(helpDirectoryName))
      .put(PLUGIN_XML_RELATIVE_PATH, helpPluginSpec.pluginXml)
    pluginSpecs.add(helpPluginSpec)
  }

  buildKeymapPluginsTask?.let {
    for ((pluginZip, pluginXml) in it.await()) {
      pluginSpecs.add(PluginRepositorySpec(pluginZip = pluginZip, pluginXml = pluginXml))
    }
  }

  if (prepareCustomPluginRepository) {
    tasks.fork("generate plugin repository meta files") {
      writeCustomPluginRepositories(pluginSpecs = pluginSpecs, context = context)
    }
  }

  return mappings
}

/**
 * Writes `plugins.xml` of the custom plugin repository: one in [BuildContext.nonBundledPlugins] for every plugin of
 * [pluginSpecs], and one in [BuildContext.nonBundledPluginsToBePublished] for the plugins whose zip is in that directory.
 * The main index also includes the product's plugin bundles.
 */
internal fun writeCustomPluginRepositories(pluginSpecs: Collection<PluginRepositorySpec>, context: BuildContext) {
  val list = pluginSpecs.sortedBy { it.pluginZip }
  val bundles = context.productProperties.productLayout.pluginBundlesToPublish.value
  val tool = if (list.isNotEmpty() || bundles.isNotEmpty()) NativeBinaryDownloader.getDistTool(context, "dist-installer") else null
  if (list.isNotEmpty() || bundles.isNotEmpty()) {
    generatePluginRepositoryMetaFile(
      pluginSpecs = list,
      targetDir = context.nonBundledPlugins,
      buildNumber = context.buildNumber,
      bundleSpecs = bundles,
      tool = tool!!,
    )
  }

  val pluginsToBePublished = list.filter { it.pluginZip.startsWith(context.nonBundledPluginsToBePublished) }
  if (pluginsToBePublished.isNotEmpty()) {
    generatePluginRepositoryMetaFile(
      pluginSpecs = pluginsToBePublished,
      targetDir = context.nonBundledPluginsToBePublished,
      buildNumber = context.buildNumber,
      tool = tool!!,
    )
  }
}

internal fun readPluginVersion(pluginXml: ByteArray): String? {
  return readXmlAsModel(pluginXml).getChild("version")?.content
}

private fun getOsSpecificNonBundledPluginsDirs(context: BuildContext): List<Triple<OsFamily?, JvmArchitecture?, Path>> {
  val stageDir = nonBundledPluginsStageDir(context)
  val supportedWithNullArch = buildList {
    addAll(SUPPORTED_DISTRIBUTIONS.map { it.os to it.arch })

    // Add each unique OS with null architecture
    SUPPORTED_DISTRIBUTIONS.map { it.os }.toSet().forEach { os ->
      add(os to null)
    }

    // Add platform-independent (all OS and architectures)
    add(null to null)
  }
  return supportedWithNullArch.map {
    val os = it.first
    val arch = it.second
    if (os == null && arch == null) {
      Triple(null, null, stageDir)
    }
    else {
      val archName = arch?.name ?: "all"
      val path = stageDir.resolve("dist.${os!!.distSuffix}.$archName")
      Triple(os, arch, path)
    }
  }.sortedBy { it.first }
}

private fun satisfiesOsArchRestrictions(plugin: PluginLayout, osFamily: OsFamily?, arch: JvmArchitecture?): Boolean {
  val supportedOs = plugin.bundlingRestrictions.supportedOs
  val supportedArch = plugin.bundlingRestrictions.supportedArch
  return when {
    osFamily == null && arch == null && plugin.bundlingRestrictions == PluginBundlingRestrictions.MARKETPLACE -> true
    osFamily == null && supportedOs != OsFamily.ALL -> false
    osFamily != null && (supportedOs == OsFamily.ALL || !supportedOs.contains(osFamily)) -> false
    arch == null && supportedArch != JvmArchitecture.ALL -> false
    else -> arch == null || supportedArch.contains(arch) && supportedArch.size == 1
  }
}

private fun archivePlugin(
  source: Path,
  target: Path,
  compress: Boolean,
  optimizedZip: Boolean,
  executables: List<String>,
  fileModes: Map<String, Int>,
  context: BuildContext,
) {
  spanBuilder("archive plugin")
    .setAttribute("input", source.toString())
    .setAttribute("outputFile", target.toString())
    .setAttribute("optimizedZip", optimizedZip)
    .use {
      archivePlugin(
        optimized = optimizedZip,
        target = target,
        compress = compress,
        source = source,
        executables = executables,
        fileModes = fileModes,
        context = context,
      )
    }
}

/**
 * A file gets the mode from [fileModes] when it has an entry there. [fileModes] comes from the `ij_plugin` Bazel rule.
 * When [fileModes] is not empty, the disk is not read, because Bazel writes each output file with the mode `0555`.
 */
private fun archivePlugin(
  optimized: Boolean,
  target: Path,
  compress: Boolean,
  source: Path,
  executables: List<String>,
  fileModes: Map<String, Int>,
  context: BuildContext,
) {
  if (optimized) {
    writeNewZipWithoutIndex(target, compress) { zipCreator ->
      val archiver = ZipArchiver()
      if (Files.isDirectory(source)) {
        archiver.setRootDir(source, source.fileName.toString())
        archiveDir(startDir = source, addFile = { archiver.addFile(it, zipCreator) })
      }
      else {
        archiver.setRootDir(source.parent)
        archiver.addFile(source, zipCreator)
      }
    }
  }
  else {
    val fileSystem = FileSystems.getDefault()
    val matchers = executables.map { fileSystem.getPathMatcher("glob:$it") }
    val entries = collectPluginZipEntries(
      startDir = source,
      prefix = "${source.fileName}/",
      fileModes = fileModes,
      matchers = matchers,
    )
    Files.createDirectories(target.parent)
    zipSpecWithDistInstaller(
      tool = NativeBinaryDownloader.getDistTool(context, "dist-installer"),
      archive = target,
      entries = entries,
      compressionLevel = if (context.options.compressZipFiles) null else 0,
      buildDateInSeconds = context.options.buildDateInSeconds,
    )
  }
}

private fun collectPluginZipEntries(
  startDir: Path,
  prefix: String,
  fileModes: Map<String, Int>,
  matchers: List<java.nio.file.PathMatcher>,
): List<ZipSpecEntry> {
  val entries = ArrayList<ZipSpecEntry>()
  val seenNames = HashSet<String>()
  val dirCandidates = ArrayDeque<Path>()
  dirCandidates.add(startDir)
  val tempList = ArrayList<Path>()
  while (true) {
    val dir = dirCandidates.pollFirst() ?: break
    tempList.clear()
    val dirStream = try {
      Files.newDirectoryStream(dir)
    }
    catch (_: NoSuchFileException) {
      continue
    }
    dirStream.use { tempList.addAll(it) }
    tempList.sort()
    for (file in tempList) {
      val attributes = Files.readAttributes(file, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
      if (attributes.isDirectory) {
        dirCandidates.add(file)
      }
      else {
        val relativePathString = startDir.relativize(file).toString().replace('\\', '/')
        val archiveName = prefix + relativePathString
        assertRelativePathIsCorrectForPackaging(archiveName)
        check(seenNames.add(archiveName)) { "File $archiveName already exists" }
        if (attributes.isSymbolicLink) {
          val unixMode = if (SystemInfoRt.isUnix) {
            Files.readAttributes(file, "unix:mode", LinkOption.NOFOLLOW_LINKS)["mode"] as Int
          }
          else {
            null
          }
          val linkTarget = Files.readSymbolicLink(file).let {
            if (it.isAbsolute) prefix + startDir.relativize(it).toString().replace('\\', '/') else it.toString()
          }
          entries.add(ZipSpecEntry(archiveName = archiveName, symlinkTarget = linkTarget, unixMode = unixMode))
        }
        else {
          assert(attributes.isRegularFile)
          val fileMode = fileModes[relativePathString]
          val unixMode = when {
            fileMode != null -> regularFileUnixMode(fileMode)
            (fileModes.isEmpty() && SystemInfoRt.isUnix && Files.isExecutable(file)) ||
            matchers.any { it.matches(Path.of(relativePathString)) } -> executableFileUnixMode
            else -> null
          }
          entries.add(ZipSpecEntry(archiveName = archiveName, sourceFile = file.toString(), unixMode = unixMode))
        }
      }
    }
  }
  return entries
}

@Serializable
private class KeymapPluginReportEntry(
  @JvmField val zip: String,
  @JvmField val pluginXml: String,
)

@Serializable
private class KeymapPluginsReport(
  @JvmField val plugins: List<KeymapPluginReportEntry>,
)

/** Builds the zips of the keymap plugins into [targetDir], and gives the descriptor of each zip. */
@ApiStatus.Internal
fun buildKeymapPlugins(targetDir: Path, context: BuildContext): List<Pair<Path, ByteArray>> {
  val keymapDir = context.paths.communityHomeDir.resolve("platform/platform-resources/src/keymaps")
  return spanBuilder("build keymap plugins").use {
    buildKeymapPlugins(
      tool = NativeBinaryDownloader.getDistTool(context, "dist-installer"),
      keymapDir = keymapDir,
      buildNumber = context.buildNumber,
      targetDir = targetDir,
    )
  }
}

internal fun buildKeymapPlugins(
  tool: Path,
  keymapDir: Path,
  buildNumber: String,
  targetDir: Path,
): List<Pair<Path, ByteArray>> {
  Files.createDirectories(targetDir)
  val report = withDistInstallerTempDirectory { directory ->
    runDistInstallerJson(
      tool = tool,
      command = "keymap-plugins",
      arguments = listOf(
        "--keymaps=$keymapDir",
        "--build-number=$buildNumber",
        "--out=$targetDir",
      ),
      directory = directory,
      serializer = KeymapPluginsReport.serializer(),
    )
  }
  return report.plugins.map { Path.of(it.zip) to it.pluginXml.encodeToByteArray() }
}

/**
 * Builds blockmap and hash files for [files] using `dist-installer blockmap` in command-line-bounded batches.
 */
internal fun buildBlockMaps(files: Collection<Path>, tool: Path) {
  val chunks = chunkBlockMapArguments(files.toList())
  if (chunks.isEmpty()) {
    return
  }
  withDistInstallerTempDirectory { directory ->
    for (arguments in chunks) {
      runDistInstallerPrimitive(
        tool = tool,
        command = "blockmap",
        arguments = arguments,
        directory = directory,
      )
    }
  }
}

internal fun chunkBlockMapArguments(files: List<Path>, maxCommandLineLength: Int = 24_000): List<List<String>> {
  if (files.isEmpty()) {
    return emptyList()
  }
  val chunks = ArrayList<List<String>>()
  var current = ArrayList<String>()
  var currentLength = 0
  for (file in files) {
    val argument = "--file=$file"
    val addedLength = argument.length + 1
    if (current.isNotEmpty() && currentLength + addedLength > maxCommandLineLength) {
      chunks.add(current)
      current = ArrayList()
      currentLength = 0
    }
    current.add(argument)
    currentLength += addedLength
  }
  if (current.isNotEmpty()) {
    chunks.add(current)
  }
  return chunks
}

/**
 * Validates the archive [file] of the published plugin of [mainModule] with the plugin structure checks and
 * [org.jetbrains.intellij.build.ProductProperties.validatePlugin], and reports each problem as a build problem. The Air
 * plugin is not validated. A missing archive is skipped.
 */
internal fun validatePublishedPlugin(file: Path, mainModule: String, context: BuildContext) {
  if (mainModule == "intellij.air.plugin") {
    return
  }
  spanBuilder("plugin validation").use { span ->
    if (Files.notExists(file)) {
      span.addEvent("doesn't exist, skipped", Attributes.of(AttributeKey.stringKey("path"), file.invariantSeparatorsPathString))
    }
    else {
      validatePlugin(file = file, span = span, context = context)
    }
  }
}

private fun validatePlugin(file: Path, span: Span, context: BuildContext) {
  val pluginManager = IdePluginManager.createManager()
  val result = pluginManager.createPlugin(pluginFile = file, validateDescriptor = true)
  // todo fix AddStatisticsEventLogListenerTemporary
  val id = when (result) {
    is PluginCreationSuccess -> result.plugin.pluginId
    is PluginCreationFail -> (pluginManager.createPlugin(pluginFile = file, validateDescriptor = false) as? PluginCreationSuccess)?.plugin?.pluginId
  }
  for (problem in context.productProperties.validatePlugin(id, result)) {
    val problemType = problem::class.java.simpleName
    span.addEvent(
      "plugin validation failed", Attributes.of(
        AttributeKey.stringKey("id"), "$id",
        AttributeKey.stringKey("path"), "$file",
        AttributeKey.stringKey("problemType"), problemType,
      )
    )
    context.messages.reportBuildProblem(
      description = "${id ?: file}, $problemType: $problem",
      identity = "${id ?: file}$problemType"
    )
  }
}
