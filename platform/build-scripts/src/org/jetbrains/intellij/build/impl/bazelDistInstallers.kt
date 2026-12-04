// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import com.intellij.openapi.util.SystemInfoRt
import com.intellij.openapi.util.io.NioFiles
import com.intellij.platform.bazel.runfiles.BazelRunfiles
import com.intellij.platform.buildData.productInfo.ProductInfoLayoutItem
import com.intellij.platform.buildScripts.concurrency.taskScope
import com.intellij.platform.buildScripts.licenses.SoftwareBillOfMaterials
import com.intellij.platform.buildScripts.searchableOptionsInjector.SearchableOptionsEntry
import com.intellij.platform.buildScripts.searchableOptionsInjector.SearchableOptionsInjection
import com.intellij.platform.buildScripts.searchableOptionsInjector.injectSearchableOptions
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.Span
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.BuildOptions
import org.jetbrains.intellij.build.BuiltinModulesFileData
import org.jetbrains.intellij.build.JvmArchitecture
import org.jetbrains.intellij.build.LibcImpl
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.SearchableOptionSetDescriptor
import org.jetbrains.intellij.build.SignNativeFileMode
import org.jetbrains.intellij.build.StagedHomeJar
import org.jetbrains.intellij.build.StagedHomeScrambleRequest
import org.jetbrains.intellij.build.StagedPlugin
import org.jetbrains.intellij.build.StagedPluginScrambleRequest
import org.jetbrains.intellij.build.buildSearchableOptions
import org.jetbrains.intellij.build.dev.LayoutAssetOwner
import org.jetbrains.intellij.build.dev.LayoutAssetSpec
import org.jetbrains.intellij.build.executeStep
import org.jetbrains.intellij.build.getLibraryFileName
import org.jetbrains.intellij.build.getLibraryRoots
import org.jetbrains.intellij.build.impl.plugins.buildBlockMap
import org.jetbrains.intellij.build.impl.plugins.buildKeymapPlugins
import org.jetbrains.intellij.build.impl.plugins.getPluginId
import org.jetbrains.intellij.build.impl.plugins.readPluginVersion
import org.jetbrains.intellij.build.impl.plugins.validatePublishedPlugin
import org.jetbrains.intellij.build.impl.plugins.writeCustomPluginRepositories
import org.jetbrains.intellij.build.impl.productInfo.PRODUCT_INFO_FILE_NAME
import org.jetbrains.intellij.build.impl.productInfo.productInfoJsonWithBuiltinModules
import org.jetbrains.intellij.build.impl.productInfo.writeProductInfoJson
import org.jetbrains.intellij.build.impl.projectStructureMapping.DistributionFileEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.LibraryFileEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.ModuleLibraryFileEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.ModuleOutputEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.ProjectLibraryEntry
import org.jetbrains.intellij.build.impl.sbom.SoftwareBillOfMaterialsImpl
import org.jetbrains.intellij.build.io.ZipEntryProcessorResult
import org.jetbrains.intellij.build.io.readZipFile
import org.jetbrains.intellij.build.io.runProcess
import org.jetbrains.intellij.build.productRunner.createDistributionHomeProductRunner
import org.jetbrains.intellij.build.telemetry.TraceManager.spanBuilder
import org.jetbrains.intellij.build.telemetry.block
import org.jetbrains.intellij.build.telemetry.use
import tools.jackson.jr.ob.JSON
import java.nio.channels.FileChannel
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.HexFormat
import java.util.TreeMap
import java.util.TreeSet
import kotlin.io.path.invariantSeparatorsPathString

/** The system property with the `$(rlocationpath)` of the `dist` tool of the build, see [readBazelDistInstallerInputs]. */
private const val DIST_TOOL_PROPERTY = "intellij.build.bazel.dist.tool"

/** The prefix of the system property with the `$(rlocationpath)` of the export `<name>.dist` of one platform. */
private const val EXPORT_PROPERTY_PREFIX = "intellij.build.bazel.dist.export."

/** The prefix of the system property with the `$(rlocationpath)` of the local launch metadata `<name>_launch.metadata`. */
private const val LAUNCH_PROPERTY_PREFIX = "intellij.build.bazel.dist.launch."

/** The prefix of the system property with the `$(rlocationpath)` of the content of the export of one platform, see [BazelDistContent]. */
private const val CONTENT_PROPERTY_PREFIX = "intellij.build.bazel.dist.content."

/** The system property with the `$(rlocationpath)` of the plugin index of the published plugins. */
private const val PLUGIN_INDEX_PROPERTY = "intellij.build.bazel.dist.plugin.index"

/** The name of the directory of a macOS app that holds the IDE home. */
private const val MAC_HOME_DIR_NAME = "Contents"

/**
 * The Bazel distribution export of one installer platform.
 *
 * [export] is the export directory `<name>.dist`. [layout] is `local-layout.json` of the local launch `<name>_launch` of the
 * same distribution. It holds the modes and the links of the files of the export. [content] is the runtime module repository
 * layout of the export, see [readBazelDistContent].
 */
@ApiStatus.Internal
class BazelDistExport(
  @JvmField val os: OsFamily,
  @JvmField val arch: JvmArchitecture,
  @JvmField val libc: LibcImpl,
  @JvmField val export: Path,
  @JvmField val layout: Path,
  @JvmField val content: Path,
)

/**
 * The inputs of [buildDistributionsFromBazelDist].
 *
 * [distTool] is the `dist` tool of the build. It stages a home and writes the plugin repository. [pluginIndex] is the plugin
 * index of the published plugins, or `null` when the build publishes no plugin. [pluginRoot] holds the packages of the main
 * repository in the runfiles, and the pools of the index below them.
 */
@ApiStatus.Internal
class BazelDistInstallerInputs(
  @JvmField val exports: List<BazelDistExport>,
  @JvmField val distTool: Path,
  @JvmField val pluginIndex: Path?,
  @JvmField val pluginRoot: Path?,
)

/**
 * A file that the installer step fetches at build time and writes into each staged home. The installer step is the only
 * producer of such a file, so the Bazel export does not hold its fresh content.
 */
@ApiStatus.Internal
sealed interface StagedHomeData {
  /** The file [relativePath] of the home with [content]. [relativePath] is relative to the home, with `/` as the separator. */
  class HomeFile(@JvmField val relativePath: String, @JvmField val content: ByteArray) : StagedHomeData

  /** The entry [entryName] of the jar [jarRelativePath] of the home with [content]. The entry replaces an entry of the same name. */
  class JarEntry(@JvmField val jarRelativePath: String, @JvmField val entryName: String, @JvmField val content: ByteArray) : StagedHomeData

  /**
   * The files of [sourceDir] in place of the files of the directory [relativeDir] of the home. Each regular file of that
   * directory takes the bytes of the file of the same name in [sourceDir], which must exist, and keeps its mode. A home
   * without the directory gets nothing, because the set of files differs per platform.
   */
  class DirectoryFiles(@JvmField val relativeDir: String, @JvmField val sourceDir: Path) : StagedHomeData
}

/**
 * The platform token of [os] and [arch] in the names of the Bazel distributions and of the system properties, for example
 * `darwin_aarch64`.
 */
internal fun bazelDistPlatform(os: OsFamily, arch: JvmArchitecture): String {
  val osToken = when (os) {
    OsFamily.LINUX -> "linux"
    OsFamily.MACOS -> "darwin"
    OsFamily.WINDOWS -> "windows"
    OsFamily.OHOS -> "ohos"
  }
  return "${osToken}_${arch.name}"
}

/**
 * Reads the [BazelDistInstallerInputs] from the system properties of a `bazel run` target.
 *
 * Each property holds a `$(rlocationpath)`. An export is optional per platform, and the launch metadata and the content of an
 * export are required. The plugin index is optional.
 */
@ApiStatus.Internal
fun readBazelDistInstallerInputs(): BazelDistInstallerInputs {
  val distTool = BazelRunfiles.resolveRunfilePath(requireNotNull(System.getProperty(DIST_TOOL_PROPERTY)) { "The property $DIST_TOOL_PROPERTY is not set" })
  val exports = SUPPORTED_DISTRIBUTIONS.mapNotNull { (os, arch, libc) ->
    val platform = bazelDistPlatform(os, arch)
    val export = System.getProperty(EXPORT_PROPERTY_PREFIX + platform) ?: return@mapNotNull null
    val launch = requireNotNull(System.getProperty(LAUNCH_PROPERTY_PREFIX + platform)) {
      "The property $EXPORT_PROPERTY_PREFIX$platform is set, and $LAUNCH_PROPERTY_PREFIX$platform is not"
    }
    val content = requireNotNull(System.getProperty(CONTENT_PROPERTY_PREFIX + platform)) {
      "The property $EXPORT_PROPERTY_PREFIX$platform is set, and $CONTENT_PROPERTY_PREFIX$platform is not"
    }
    BazelDistExport(
      os = os,
      arch = arch,
      libc = libc,
      export = BazelRunfiles.resolveRunfilePath(export),
      layout = localLayoutFile(BazelRunfiles.resolveRunfilePath(launch)),
      content = BazelRunfiles.resolveRunfilePath(content),
    )
  }
  val pluginIndexLocation = System.getProperty(PLUGIN_INDEX_PROPERTY)
  val pluginIndex = pluginIndexLocation?.let { BazelRunfiles.resolveRunfilePath(it) }
  return BazelDistInstallerInputs(
    exports = exports,
    distTool = distTool,
    pluginIndex = pluginIndex,
    pluginRoot = pluginIndex?.let { runfilesRepositoryRoot(file = it, rlocationPath = pluginIndexLocation) },
  )
}

/** `local-layout.json` of the launch metadata [metadata]: below `Contents` for macOS, else directly in it. */
private fun localLayoutFile(metadata: Path): Path {
  val macLayout = metadata.resolve(MAC_HOME_DIR_NAME).resolve("local-layout.json")
  return if (Files.isRegularFile(macLayout)) macLayout else metadata.resolve("local-layout.json")
}

/** The repository directory of the runfile [file], whose `$(rlocationpath)` is [rlocationPath], for example `_main`. */
private fun runfilesRepositoryRoot(file: Path, rlocationPath: String): Path {
  var root = file
  repeat(rlocationPath.trim('/').split('/').size - 1) {
    root = checkNotNull(root.parent) { "The runfile $file has no repository directory for $rlocationPath" }
  }
  return root
}

/**
 * One staged home: [dir] is the OS and architecture directory of the build, and [home] is the IDE home in it. [home] is
 * `Contents` of [dir] on macOS, else [dir]. [content] maps each jar of [home] to its modules and libraries.
 */
private class StagedHome(
  @JvmField val export: BazelDistExport,
  @JvmField val dir: Path,
  @JvmField val home: Path,
  @JvmField val content: BazelDistContent,
) {
  val os: OsFamily
    get() = export.os
  val arch: JvmArchitecture
    get() = export.arch

  override fun toString(): String = "${bazelDistPlatform(os, arch)} ($home)"
}

/**
 * Builds the installers of the product from the Bazel distribution exports [inputs]. The exports hold the content, and the
 * build scripts run only the installer steps.
 *
 * The content of each export, its jars with their modules and libraries, comes from Bazel too, see [BazelDistContent].
 *
 * The steps run in this order:
 * 1. the steps of every distribution build, see [prepareDistributionBuild];
 * 2. a staged home for each export in its OS and architecture directory, by `dist stage-home`;
 * 3. the data that the installer step fetches at build time: `bin/brokenPlugins.db` and [additionalHomeData];
 * 4. the provided module list and the searchable options, by a run of the staged home of this host; the built-in modules go
 *    into `product-info.json` of each home, and the index into the jars of each home;
 * 5. scrambling of the home of this host, and a copy of each scrambled jar into the other homes;
 * 6. the published plugins and their repository, by `dist plugin-repository`;
 * 7. the signing of the natives inside the jars, once per jar content, and of the Windows natives outside `bin`;
 * 8. the installers of each home, the software bill of materials, the sources archive and the Maven artifacts.
 *
 * The steps 3-7 change the jars of the homes, so the installers come last. The build of each other product keeps
 * [buildDistributions].
 */
@ApiStatus.Internal
fun buildDistributionsFromBazelDist(
  context: BuildContext,
  inputs: BazelDistInstallerInputs = readBazelDistInstallerInputs(),
  additionalHomeData: (BuildContext) -> List<StagedHomeData> = { emptyList() },
): Unit = block("build distributions from Bazel dist") {
  prepareDistributionBuild(context)

  val homes = stageHomes(inputs, context)
  val hostHome = homes.firstOrNull { it.os == OsFamily.currentOs && it.arch == JvmArchitecture.currentJvmArch }
  val homeData = spanBuilder("fetch the data of the installer step").use {
    listOfNotNull(fetchBrokenPluginsData(context)) + additionalHomeData(context)
  }
  writeStagedHomeData(homes = homes.map { it.home }, data = homeData, tempDir = context.paths.tempDir)

  runStagedHomeProduct(context = context, homes = homes, hostHome = hostHome)

  val platformLayout = context.distributionState().platformLayout
  scrambleStagedHomes(context = context, homes = homes, hostHome = hostHome)
  if (hostHome != null) {
    checkClassFiles(root = hostHome.home, isDistAll = true, context = context)
  }

  signNativesInHomeJars(context = context, homes = homes)

  buildPublishedPlugins(context = context, inputs = inputs, hostHome = hostHome, platformLayout = platformLayout)

  taskScope {
    createMavenArtifactJob(platformLayout, context)
    if (context.productProperties.buildSourcesArchive) {
      fork("build sources archive") {
        context.executeStep(spanBuilder("build sources archive"), BuildOptions.SOURCES_ARCHIVE_STEP) {
          buildSourcesArchive(modules = homes.asSequence().flatMap { it.content.moduleNames() }.distinct(), context = context)
        }
      }
    }
    if (context.productProperties.generateLibraryLicensesTable) {
      publishThirdPartyLibraryTable(homes = homes, context = context)
    }

    val distributions = buildArtifactsFromHomes(context, homes)
    lookForJunkFiles(context = context, paths = homes.map { it.dir })

    fork("generate software bill of materials") {
      context.executeStep(spanBuilder("generate software bill of materials"), SoftwareBillOfMaterials.STEP_ID) {
        generateSoftwareBillOfMaterials(context = context, homes = homes, distributions = distributions)
      }
    }
    join()
  }
}

/**
 * Stages the export of each platform that the build targets into its OS and architecture directory, see
 * [getOsAndArchSpecificDistDirectory]. The directory loses its old content, such as the small files of the plan.
 */
private fun stageHomes(inputs: BazelDistInstallerInputs, context: BuildContext): List<StagedHome> {
  val exports = inputs.exports.filter { context.shouldBuildDistributionForOS(it.os, it.arch) }
  val missing = supportedAndRequestedDistributions(context)
    .filter { (os, arch) -> context.shouldBuildDistributionForOS(os, arch) && exports.none { it.os == os && it.arch == arch } }
  check(missing.isEmpty()) {
    "The build targets ${missing.joinToString { bazelDistPlatform(it.os, it.arch) }}, and no Bazel distribution export is given for it"
  }

  return spanBuilder("stage the homes of the Bazel distribution exports").use {
    taskScope {
      val tasks = exports.map { export ->
        fork("stage ${bazelDistPlatform(export.os, export.arch)}") {
          val dir = getOsAndArchSpecificDistDirectory(osFamily = export.os, arch = export.arch, libc = export.libc, context = context)
          NioFiles.deleteRecursively(dir)
          runProcess(
            args = listOf(
              inputs.distTool.toString(),
              "stage-home",
              "--export=${export.export}",
              "--layout=${export.layout}",
              "--out=$dir",
            ),
            inheritOut = true,
          )
          StagedHome(
            export = export,
            dir = dir,
            home = if (export.os == OsFamily.MACOS) dir.resolve(MAC_HOME_DIR_NAME) else dir,
            content = readBazelDistContent(export.content),
          )
        }
      }
      join { tasks.map { it.get() } }
    }
  }
}

/** The fresh `bin/brokenPlugins.db` of the build number, or `null` when the build skips the step or has no data. */
private fun fetchBrokenPluginsData(context: BuildContext): StagedHomeData? {
  return context.executeStep(spanBuilder("build broken plugin list").setAttribute("buildNumber", context.fullBuildNumber), BuildOptions.BROKEN_PLUGINS_LIST_STEP) {
    buildBrokenPlugins(currentBuildString = context.fullBuildNumber, isInDevelopmentMode = context.options.isInDevelopmentMode, session = context.httpSession)
      ?.let { StagedHomeData.HomeFile(relativePath = "bin/brokenPlugins.db", content = it) }
  }
}

/**
 * Writes [data] into each home of [homes]. A [StagedHomeData.HomeFile] replaces the file of the home, and a
 * [StagedHomeData.JarEntry] replaces the entry of the jar. The jar and the entry must exist.
 */
internal fun writeStagedHomeData(homes: List<Path>, data: List<StagedHomeData>, tempDir: Path) {
  if (data.isEmpty()) {
    return
  }

  spanBuilder("write the data of the installer step").setAttribute("homeCount", homes.size.toLong()).use {
    Files.createDirectories(tempDir)
    val entryFiles = LinkedHashMap<StagedHomeData.JarEntry, Path>()
    try {
      for (item in data) {
        if (item is StagedHomeData.JarEntry) {
          entryFiles.put(item, Files.createTempFile(tempDir, "staged-home-entry", null).also { Files.write(it, item.content) })
        }
      }

      for (home in homes) {
        for (item in data) {
          when (item) {
            is StagedHomeData.HomeFile -> {
              val file = home.resolve(item.relativePath)
              Files.createDirectories(file.parent)
              Files.write(file, item.content)
            }
            is StagedHomeData.DirectoryFiles -> replaceDirectoryFiles(dir = home.resolve(item.relativeDir), sourceDir = item.sourceDir)
            is StagedHomeData.JarEntry -> {
              val jar = home.resolve(item.jarRelativePath)
              check(Files.isRegularFile(jar)) { "The home $home has no jar ${item.jarRelativePath}" }
              check(hasZipEntry(jar, item.entryName)) { "The jar $jar has no entry ${item.entryName}" }
              copyZipReplacing(origin = jar, entries = mapOf(item.entryName to entryFiles.getValue(item)), lastModifiedTimeInSeconds = null)
            }
          }
        }
      }
    }
    finally {
      for (file in entryFiles.values) {
        Files.deleteIfExists(file)
      }
    }
  }
}

private fun replaceDirectoryFiles(dir: Path, sourceDir: Path) {
  if (!Files.isDirectory(dir)) {
    return
  }
  val files = Files.newDirectoryStream(dir).use { stream -> stream.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }.sorted() }
  for (file in files) {
    val source = sourceDir.resolve(file.fileName.toString())
    check(Files.isRegularFile(source)) { "The directory $sourceDir has no file ${file.fileName} for $file" }
    val permissions = if (SystemInfoRt.isUnix) Files.getPosixFilePermissions(file) else null
    Files.copy(source, file, StandardCopyOption.REPLACE_EXISTING)
    if (permissions != null) {
      Files.setPosixFilePermissions(file, permissions)
    }
  }
}

private fun hasZipEntry(zip: Path, entryName: String): Boolean {
  var found = false
  readZipFile(zip) { name, _ ->
    if (name == entryName) {
      found = true
      ZipEntryProcessorResult.STOP
    }
    else {
      ZipEntryProcessorResult.CONTINUE
    }
  }
  return found
}

/**
 * Runs the staged home of this host twice, for the provided module list and for the searchable options, and injects the
 * searchable options into the jars of each home.
 */
private fun runStagedHomeProduct(context: BuildContext, homes: List<StagedHome>, hostHome: StagedHome?) {
  val needsRun = !context.isStepSkipped(BuildOptions.SEARCHABLE_OPTIONS_INDEX_STEP) || !context.isStepSkipped(BuildOptions.PROVIDED_MODULES_LIST_STEP)
  if (!needsRun) {
    return
  }
  checkNotNull(hostHome) {
    "The searchable options and the provided module list run the home of this host " +
    "(${bazelDistPlatform(OsFamily.currentOs, JvmArchitecture.currentJvmArch)}), and the build stages no such home: $homes"
  }

  if (hostHome.os != OsFamily.LINUX || hostHome.arch != JvmArchitecture.x64) {
    Span.current().addEvent(
      "the provided module list runs the home of $hostHome, not linux_x64 as on TeamCity, so its OS and architecture aliases differ from CI"
    )
  }
  val productRunner = createDistributionHomeProductRunner(home = hostHome.home, context = context)
  val (builtinModules, searchableOptionSet) = taskScope {
    val providedModules = fork("provided module list") {
      context.executeStep(spanBuilder("build provided module list"), BuildOptions.PROVIDED_MODULES_LIST_STEP) {
        buildProvidedModuleList(context) { productRunner }
      }
    }
    val searchableOptions = fork("searchable options") {
      buildSearchableOptions(productRunner = productRunner, context = context)
    }
    join { providedModules.get() to searchableOptions.get() }
  }

  builtinModules?.let { modules ->
    writeBuiltinModulesIntoProductInfo(homes = homes.map { it.home to productInfoPath(it.os) }, builtinModules = modules, context = context)
  }

  if (searchableOptionSet == null) {
    return
  }
  spanBuilder("inject searchable options").use {
    val pluginIds = HashMap<String, String>()
    for (home in homes) {
      val jarEntries = computeStagedHomeSearchableOptions(
        content = home.content,
        applicationInfoModule = context.productProperties.applicationInfoModule,
        pluginIdOf = { mainModule -> pluginIds.computeIfAbsent(mainModule) { getPluginId(it, context) } },
        searchableOptionSet = searchableOptionSet,
      )
      injectSearchableOptions(jarEntries.map { (jar, entries) -> SearchableOptionsInjection(jar = home.home.resolve(jar), entries = entries) })
    }
  }
}

/** The path of `product-info.json` relative to the home of [os]: `Resources/product-info.json` on macOS, else the root. */
private fun productInfoPath(os: OsFamily): String = if (os == OsFamily.MACOS) "Resources/$PRODUCT_INFO_FILE_NAME" else PRODUCT_INFO_FILE_NAME

/**
 * Writes the keys of [builtinModules] into `product-info.json` of each home, see [productInfoJsonWithBuiltinModules]. One run
 * gives the keys of all homes, as in the build of the scripts. The trace names each class path entry of `layout` that a home
 * lacks. The production `layout` names such entries too, for example the jar of a module that a scrambled jar holds, so
 * they are no failure.
 */
private fun writeBuiltinModulesIntoProductInfo(homes: List<Pair<Path, String>>, builtinModules: BuiltinModulesFileData, context: BuildContext) {
  spanBuilder("write the built-in modules into product-info.json").use { span ->
    for ((home, productInfoPath) in homes) {
      val file = home.resolve(productInfoPath)
      writeProductInfoJson(targetFile = file, json = productInfoJsonWithBuiltinModules(Files.readString(file), builtinModules), context = context)
      val missing = findMissingLayoutClassPath(home = home, layout = builtinModules.layout)
      if (missing.isNotEmpty()) {
        span.addEvent(
          "the layout of product-info.json names class path entries that the home lacks",
          Attributes.of(AttributeKey.stringKey("home"), home.toString(), AttributeKey.stringArrayKey("entries"), missing),
        )
      }
    }
  }
}

/** The class path entries of [layout] that are no file of [home]. Each entry is relative to [home]. */
internal fun findMissingLayoutClassPath(home: Path, layout: List<ProductInfoLayoutItem>): List<String> {
  return layout.asSequence()
    .flatMap { it.classPath }
    .distinct()
    .filter { !Files.isRegularFile(home.resolve(it)) }
    .sorted()
    .toList()
}

/**
 * The searchable options files of each jar of one staged home, by the jar path relative to the home, in path order.
 *
 * The rules are those of the packer, `JarPackager.addSearchableOptionSources`. The options of the plugin `com.intellij` go
 * into the jar of [applicationInfoModule] of the core plugin of [content]. The options of a bundled plugin go into the jar of
 * its main module, and the options of each other module into the jar of that module. The built-in help plugin gets none.
 */
internal fun computeStagedHomeSearchableOptions(
  content: BazelDistContent,
  applicationInfoModule: String,
  pluginIdOf: (String) -> String,
  searchableOptionSet: SearchableOptionSetDescriptor,
): Map<String, List<SearchableOptionsEntry>> {
  val result = TreeMap<String, LinkedHashMap<String, SearchableOptionsEntry>>()
  fun inject(jar: String, sources: List<SearchableOptionsEntry>) {
    if (sources.isEmpty()) {
      return
    }
    val entries = result.computeIfAbsent(jar) { LinkedHashMap() }
    for (source in sources) {
      entries.putIfAbsent(source.entryName, source)
    }
  }

  for (entry in content.core.entries) {
    if (entry.kind == BazelDistContentEntry.Kind.MODULE && entry.name == applicationInfoModule) {
      inject(entry.path, searchableOptionSet.createSourceByPlugin("com.intellij").map { SearchableOptionsEntry(it.relativePath, it.file) })
    }
  }
  for (plugin in content.bundledPlugins) {
    if (plugin.mainModule == BUILT_IN_HELP_MODULE_NAME) {
      continue
    }
    for (entry in plugin.entries) {
      if (entry.kind != BazelDistContentEntry.Kind.MODULE) {
        continue
      }
      val sources = if (entry.name == plugin.mainModule) {
        searchableOptionSet.createSourceByPlugin(pluginIdOf(plugin.mainModule))
      }
      else {
        searchableOptionSet.createSourceByModule(entry.name)
      }
      inject(entry.path, sources.map { SearchableOptionsEntry(it.relativePath, it.file) })
    }
  }
  return result.mapValuesTo(LinkedHashMap()) { it.value.values.toList() }
}

/**
 * Scrambles the home of this host, and copies each scrambled jar into the other homes. Each scrambled jar must have the same
 * bytes in each home before the run, so one ZKM run gives the bytes of all homes.
 */
private fun scrambleStagedHomes(context: BuildContext, homes: List<StagedHome>, hostHome: StagedHome?) {
  val scrambleTool = context.proprietaryBuildTools.scrambleTool
  if (scrambleTool == null || !context.productProperties.scrambleMainJar || context.isStepSkipped(BuildOptions.SCRAMBLING_STEP)) {
    Span.current().addEvent("skip scrambling of the staged homes")
    return
  }
  checkNotNull(hostHome) { "Scrambling runs on the home of this host, and the build stages no such home: $homes" }

  val jarHashes = hashHomeJars(hostHome.home)
  val bundledPluginLayouts = getPluginLayoutsByJpsModuleNames(modules = context.getBundledPluginModules(), productLayout = context.productProperties.productLayout)
    .associateBy { it.mainModule }
  val stagedPlugins = hostHome.content.bundledPlugins.mapNotNull { plugin ->
    val layout = bundledPluginLayouts.get(plugin.mainModule) ?: return@mapNotNull null
    StagedPlugin(layout = layout, dir = hostHome.home.resolve(PLUGINS_DIRECTORY).resolve(layout.directoryName))
  }
  val changedPaths = scrambleTool.scrambleStagedHome(
    request = StagedHomeScrambleRequest(
      home = hostHome.home,
      platformLayout = context.distributionState().platformLayout,
      bundledPlugins = stagedPlugins,
      jars = hostHome.content.jarModules().map { (path, modules) -> StagedHomeJar(relativePath = path, ownerModules = modules) },
    ),
    context = context,
  )
  Span.current().addEvent("scrambled jars", Attributes.of(AttributeKey.stringArrayKey("paths"), changedPaths))
  copyScrambledJars(source = hostHome.home, sourceHashesBefore = jarHashes, targets = homes.filter { it !== hostHome }.map { it.home }, changedPaths = changedPaths)
}

/**
 * Signs the native binaries inside the jars of [homes], as the build of the scripts signs them while it packs a jar: macOS
 * binaries with [BuildContext.isMacCodeSignEnabled], Windows binaries unless the build skips the Windows signing.
 *
 * Each jar content is signed once, and the signed jar replaces each jar of the same content in every home. So a shared jar
 * has the same signed bytes on each OS, as in the build of the scripts, and the sign service gets each binary once.
 */
private fun signNativesInHomeJars(context: BuildContext, homes: List<StagedHome>) {
  val signMac = context.isMacCodeSignEnabled
  val signWindows = !context.isStepSkipped(BuildOptions.WIN_SIGN_STEP) &&
                    context.proprietaryBuildTools.signTool.signNativeFileMode != SignNativeFileMode.DISABLED
  if (!signMac && !signWindows) {
    Span.current().addEvent("skip the signing of the natives inside the jars: the build signs neither macOS nor Windows binaries")
    return
  }

  spanBuilder("sign the natives inside the jars of the staged homes").use { span ->
    val jars = homes.flatMap { home -> listHomeJars(home.home).map { home.home.resolve(it) } }.filter(::hasNativeBinaryEntry)
    val groups = groupFilesByContent(jars)
    span.setAttribute(AttributeKey.longKey("jarCount"), jars.size.toLong())
    span.setAttribute(AttributeKey.longKey("contentCount"), groups.size.toLong())
    taskScope {
      for (files in groups.values) {
        fork("sign the natives of ${files.first().fileName}") {
          val signed = files.first()
          if (signNativesInJar(jar = signed, signMac = signMac, signWindows = signWindows, context = context)) {
            for (file in files.drop(1)) {
              Files.copy(signed, file, StandardCopyOption.REPLACE_EXISTING)
            }
          }
        }
      }
      join()
    }
  }
}

/** Groups [files] by the SHA-256 of their content, in the order of [files]. */
internal fun groupFilesByContent(files: List<Path>): Map<String, List<Path>> {
  val result = LinkedHashMap<String, MutableList<Path>>()
  for (file in files) {
    result.computeIfAbsent(sha256(file)) { ArrayList() }.add(file)
  }
  return result
}

/** The SHA-256 of each jar below `lib` and `plugins` of [home], by the path relative to [home] with `/` as the separator. */
internal fun hashHomeJars(home: Path): Map<String, String> {
  return listHomeJars(home).associateWithTo(TreeMap()) { sha256(home.resolve(it)) }
}

/** The paths of the jars below `lib` and `plugins` of [home], relative to [home] with `/` as the separator, sorted. */
internal fun listHomeJars(home: Path): List<String> {
  val result = TreeSet<String>()
  for (dirName in listOf(LIB_DIRECTORY, PLUGINS_DIRECTORY)) {
    val dir = home.resolve(dirName)
    if (!Files.isDirectory(dir)) {
      continue
    }
    Files.walkFileTree(dir, object : SimpleFileVisitor<Path>() {
      override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
        if (attrs.isRegularFile && file.fileName.toString().endsWith(".jar")) {
          result.add(home.relativize(file).invariantSeparatorsPathString)
        }
        return FileVisitResult.CONTINUE
      }
    })
  }
  return result.toList()
}

/**
 * Copies each jar of [changedPaths] from the home [source] into each home of [targets].
 *
 * [sourceHashesBefore] holds the SHA-256 of each jar of [source] before the change, see [hashHomeJars]. A jar of a target
 * must have the same SHA-256, else the copy fails: the changed bytes come from other input bytes.
 */
internal fun copyScrambledJars(source: Path, sourceHashesBefore: Map<String, String>, targets: List<Path>, changedPaths: List<String>) {
  for (path in changedPaths) {
    val hashBefore = checkNotNull(sourceHashesBefore.get(path)) { "The changed jar $path is not a jar of $source before the change" }
    for (target in targets) {
      val targetJar = target.resolve(path)
      check(Files.isRegularFile(targetJar)) { "The home $target has no jar $path" }
      check(sha256(targetJar) == hashBefore) {
        "The jar $path of $target differs from the jar of $source before the change, so the changed bytes of $source do not fit it"
      }
    }
  }
  for (path in changedPaths) {
    for (target in targets) {
      Files.copy(source.resolve(path), target.resolve(path), StandardCopyOption.REPLACE_EXISTING)
    }
  }
}

private fun sha256(file: Path): String {
  val digest = MessageDigest.getInstance("SHA-256")
  FileChannel.open(file, StandardOpenOption.READ).use { channel ->
    val buffer = java.nio.ByteBuffer.allocate(1024 * 1024)
    while (channel.read(buffer) >= 0) {
      buffer.flip()
      digest.update(buffer)
      buffer.clear()
    }
  }
  return HexFormat.of().formatHex(digest.digest())
}

/**
 * Writes the zip of each published plugin with `dist plugin-repository`, from the pools of the installer plugin index of
 * [inputs], and lays them out as the build of the scripts does in `buildNonBundledPlugins`.
 *
 * The index has a group of plugins for every platform and one group for all platforms. The tool writes the zips of each
 * group into a directory of its own. A plugin with its own scrambling, such as Python, and with signing a plugin with native
 * binaries, must hold the changed files in its zip. So the build unpacks the zip of each such plugin, changes the unpacked
 * plugin, and the tool writes the zips of the group again with the changed files, see [preparePublishedPluginReplacements].
 * The files of a resource generator that the distribution leaves out go into the zip too, see [generateOmittedPluginResources].
 *
 * Each zip gets the name `<plugin directory>-<plugin version>.zip`. It goes into the auto-uploading directory for a plugin of
 * `build/plugins-autoupload.txt`, else into the custom repository. The keymap plugins, the block maps and the hashes, and
 * the `plugins.xml` files come from the code of the build of the scripts.
 */
private fun buildPublishedPlugins(context: BuildContext, inputs: BazelDistInstallerInputs, hostHome: StagedHome?, platformLayout: PlatformLayout) {
  val index = inputs.pluginIndex ?: return
  context.executeStep(spanBuilder("build published plugins from the Bazel pools"), BuildOptions.NON_BUNDLED_PLUGINS_STEP) {
    if (context.isStepSkipped(BuildOptions.ARCHIVE_PLUGINS)) {
      Span.current().addEvent("skip the plugin archives, because the step '${BuildOptions.ARCHIVE_PLUGINS}' is skipped")
      return@executeStep
    }

    val rows = readPluginIndex(index)
    val stageDir = context.paths.tempDir.resolve("published-plugins")
    NioFiles.deleteRecursively(stageDir)
    NioFiles.deleteRecursively(context.nonBundledPlugins)
    val json = lazy { JSON.std.without(JSON.Feature.USE_FIELDS) }
    val specs = ArrayList<PluginRepositorySpec>()
    // the group of all platforms comes first: a scramble classpath plugin of a published plugin is in it
    val groups = rows.groupBy { it.platform }.toSortedMap()
    for ((platform, groupRows) in groups) {
      val groupDir = stageDir.resolve(platform.ifEmpty { "all" })
      val zipDir = writeGroupZips(
        context = context,
        inputs = inputs,
        rows = groupRows,
        groupDir = groupDir,
        hostHome = hostHome,
        platformLayout = platformLayout,
      )
      for (row in groupRows) {
        specs.add(placePublishedPlugin(zip = zipDir.resolve("${row.directory}.zip"), row = row, json = json, context = context))
      }
    }

    if (!context.isStepSkipped(BuildOptions.KEYMAP_PLUGINS_STEP)) {
      for ((pluginZip, pluginXml) in buildKeymapPlugins(targetDir = context.nonBundledPluginsToBePublished, context = context)) {
        specs.add(PluginRepositorySpec(pluginZip = pluginZip, pluginXml = pluginXml))
      }
    }
    if (context.productProperties.productLayout.prepareCustomPluginRepositoryForPublishedPlugins) {
      writeCustomPluginRepositories(pluginSpecs = specs, context = context)
    }
  }
}

/**
 * Writes the zips of one group of [rows] into a directory below [groupDir] and returns that directory. The zips hold the
 * changes of [preparePublishedPluginReplacements].
 */
private fun writeGroupZips(
  context: BuildContext,
  inputs: BazelDistInstallerInputs,
  rows: List<PluginIndexRow>,
  groupDir: Path,
  hostHome: StagedHome?,
  platformLayout: PlatformLayout,
): Path {
  val groupIndex = groupDir.resolve("plugin-index.tsv")
  Files.createDirectories(groupDir)
  Files.writeString(groupIndex, rows.joinToString(separator = "") { "${it.module}\t${it.directory}\t${it.label}\n" })
  val firstZips = groupDir.resolve("zips")
  runPluginRepository(inputs = inputs, index = groupIndex, out = firstZips, replacements = emptyMap(), additions = emptyMap(), context = context)
  val additions = generateOmittedPluginResources(context = context, rows = rows, generatedDir = groupDir.resolve("generated"))
  val replacements = preparePublishedPluginReplacements(
    context = context,
    rows = rows,
    zipDir = firstZips,
    unpackDir = groupDir.resolve("unpacked"),
    hostHome = hostHome,
    platformLayout = platformLayout,
  )
  if (replacements.isEmpty() && additions.isEmpty()) {
    return firstZips
  }
  val changedZips = groupDir.resolve("changed-zips")
  runPluginRepository(inputs = inputs, index = groupIndex, out = changedZips, replacements = replacements, additions = additions, context = context)
  return changedZips
}

/**
 * Runs the resource generators of each published plugin of [rows] that the distribution leaves out
 * ([LayoutAssetSpec.omitted]), and returns the directory of the generated files by the plugin directory name. The zip of the
 * plugin gets these files in addition to its pool.
 *
 * Such a generator runs in the build of the scripts while it lays out the plugin: the sources jar of the Go plugin, and the
 * pre-built shared index of the JavaScript plugin. Each generator checks its own build step, as in that build.
 */
private fun generateOmittedPluginResources(context: BuildContext, rows: List<PluginIndexRow>, generatedDir: Path): Map<String, Path> {
  val layouts = getPluginLayoutsByJpsModuleNames(modules = rows.map { it.module }, productLayout = context.productProperties.productLayout, toPublish = true)
    .associateBy { it.mainModule }
  val result = LinkedHashMap<String, Path>()
  for (row in rows) {
    val generators = layouts.get(row.module)?.resourceGenerators?.filter { it is LayoutAssetOwner && it.layoutAssetSpec.omitted } ?: continue
    if (generators.isEmpty()) {
      continue
    }
    val dir = generatedDir.resolve(row.directory)
    NioFiles.deleteRecursively(dir)
    Files.createDirectories(dir)
    spanBuilder("generate the omitted resources of a published plugin").setAttribute("plugin", row.module).use {
      for (generator in generators) {
        generator(dir, context)
      }
    }
    if (Files.walk(dir).use { stream -> stream.anyMatch { Files.isRegularFile(it) } }) {
      result.put(row.directory, dir)
    }
  }
  return result
}

/**
 * Moves [zip] of the published plugin of [row] to its place of the build of the scripts, with its block map and hash when
 * the build compresses the zips, validates it as `buildNonBundledPlugins` does, and returns its repository entry.
 */
private fun placePublishedPlugin(zip: Path, row: PluginIndexRow, json: Lazy<JSON>, context: BuildContext): PluginRepositorySpec {
  val pluginXml = readPluginXmlOfPluginZip(zip = zip, directory = row.directory)
  val version = checkNotNull(readPluginVersion(pluginXml)) { "The plugin ${row.module} states no version in $zip" }
  val targetDir = if (context.pluginAutoPublishList.testMainModule(row.module)) context.nonBundledPluginsToBePublished else context.nonBundledPlugins
  val target = targetDir.resolve("${row.directory}-$version.zip")
  Files.createDirectories(targetDir)
  Files.move(zip, target)
  if (context.options.compressZipFiles) {
    buildBlockMap(target, json.value)
  }
  if (!context.isStepSkipped(BuildOptions.VALIDATE_PLUGINS_TO_BE_PUBLISHED)) {
    validatePublishedPlugin(file = target, mainModule = row.module, context = context)
  }
  return PluginRepositorySpec(pluginZip = target, pluginXml = pluginXml)
}

/** The bytes of `META-INF/plugin.xml` of the main jar of the plugin zip [zip]: the jar directly in `<directory>/lib/` that holds it. */
internal fun readPluginXmlOfPluginZip(zip: Path, directory: String): ByteArray {
  val found = ArrayList<ByteArray>()
  readZipFile(zip) { name, dataSupplier ->
    if (name.startsWith("$directory/lib/") && name.endsWith(".jar") && name.count { it == '/' } == 2) {
      val data = dataSupplier()
      val bytes = ByteArray(data.remaining()).also { data.get(it) }
      java.util.zip.ZipInputStream(bytes.inputStream()).use { input ->
        while (true) {
          val entry = input.nextEntry ?: break
          if (entry.name == "META-INF/plugin.xml") {
            found.add(input.readAllBytes())
            break
          }
        }
      }
    }
    ZipEntryProcessorResult.CONTINUE
  }
  check(found.size == 1) { "The plugin zip $zip has ${found.size} main jars with META-INF/plugin.xml in $directory/lib, not one" }
  return found.single()
}

/**
 * One line of the installer plugin index: `<main module>\t<plugin directory>\t<pool label>\t<platform>`. [platform] is
 * empty for a pool of all platforms. A line of three fields is a pool of all platforms.
 */
internal class PluginIndexRow(@JvmField val module: String, @JvmField val directory: String, @JvmField val label: String, @JvmField val platform: String = "")

internal fun readPluginIndex(index: Path): List<PluginIndexRow> {
  return Files.readAllLines(index).filter { it.isNotEmpty() }.map { line ->
    val fields = line.split('\t')
    check(fields.size == 3 || fields.size == 4) { "The line '$line' of the plugin index $index has ${fields.size} fields, not 3 or 4" }
    PluginIndexRow(module = fields[0], directory = fields[1], label = fields[2], platform = fields.getOrElse(3) { "" })
  }
}

/**
 * Unpacks the zips of [zipDir] of each plugin of [rows] that the build changes, changes the unpacked plugin, and returns
 * its directory by the plugin directory name.
 *
 * A plugin with [PluginLayout.pathsToScramble] is scrambled with the scrambled home of this host on the classpath. Then the
 * native binaries of each plugin with one are signed, as the build of the scripts signs the files of a plugin when it
 * packs it. The result is empty when the build neither scrambles nor signs a plugin of [rows].
 */
private fun preparePublishedPluginReplacements(
  context: BuildContext,
  rows: List<PluginIndexRow>,
  zipDir: Path,
  unpackDir: Path,
  hostHome: StagedHome?,
  platformLayout: PlatformLayout,
): Map<String, Path> {
  val productLayout = context.productProperties.productLayout
  val layouts = getPluginLayoutsByJpsModuleNames(modules = rows.map { it.module }, productLayout = productLayout, toPublish = true).associateBy { it.mainModule }
  val scrambleTool = context.proprietaryBuildTools.scrambleTool
  val rowsToScramble = if (scrambleTool == null || context.isStepSkipped(BuildOptions.SCRAMBLING_STEP)) {
    emptyList()
  }
  else {
    rows.filter { layouts.get(it.module)?.pathsToScramble?.isNotEmpty() == true }
  }
  val signMac = context.isMacCodeSignEnabled
  val signWindows = !context.isStepSkipped(BuildOptions.WIN_SIGN_STEP) &&
                    context.proprietaryBuildTools.signTool.signNativeFileMode != SignNativeFileMode.DISABLED
  val rowsToSign = if (signMac || signWindows) rows.filter { hasNativeBinaryInPluginZip(zipDir.resolve("${it.directory}.zip")) } else emptyList()
  if (rowsToScramble.isEmpty() && rowsToSign.isEmpty()) {
    return emptyMap()
  }

  NioFiles.deleteRecursively(unpackDir)
  val unpacked = HashMap<String, Path>()
  fun unpackedPlugin(row: PluginIndexRow): Path = unpacked.computeIfAbsent(row.directory) { directory ->
    unpackZip(zipDir.resolve("$directory.zip"), unpackDir)
    unpackDir.resolve(directory).also { check(Files.isDirectory(it)) { "The zip $directory.zip holds no directory $directory" } }
  }

  val result = LinkedHashMap<String, Path>()
  if (rowsToScramble.isNotEmpty()) {
    checkNotNull(scrambleTool)
    checkNotNull(hostHome) { "A published plugin is scrambled with the home of this host, and the build stages no such home" }
    val bundledLayouts = getPluginLayoutsByJpsModuleNames(modules = context.getBundledPluginModules(), productLayout = productLayout).associateBy { it.mainModule }
    for (row in rowsToScramble) {
      val layout = layouts.getValue(row.module)
      val classpathPlugins = layout.scrambleClasspathPlugins.map { entry ->
        val bundled = bundledLayouts.get(entry.pluginMainModuleName)
        if (bundled != null) {
          StagedPlugin(layout = bundled, dir = hostHome.home.resolve(PLUGINS_DIRECTORY).resolve(bundled.directoryName))
        }
        else {
          val classpathRow = checkNotNull(rows.firstOrNull { it.module == entry.pluginMainModuleName }) {
            "The plugin ${row.module} scrambles with the classpath plugin ${entry.pluginMainModuleName}, which is neither bundled nor published"
          }
          StagedPlugin(layout = layouts.getValue(classpathRow.module), dir = unpackedPlugin(classpathRow))
        }
      }
      val pluginDir = unpackedPlugin(row)
      scrambleTool.scrambleStagedPlugin(
        request = StagedPluginScrambleRequest(
          plugin = StagedPlugin(layout = layout, dir = pluginDir),
          home = hostHome.home,
          classpathPlugins = classpathPlugins,
          platformLayout = platformLayout,
        ),
        context = context,
      )
      result.put(row.directory, pluginDir)
    }
  }
  for (row in rowsToSign) {
    val pluginDir = unpackedPlugin(row)
    if (signNativesInDirectory(dir = pluginDir, signMac = signMac, signWindows = signWindows, context = context)) {
      result.put(row.directory, pluginDir)
    }
  }
  return result
}

/** Returns `true` when the plugin zip [zip] holds a native binary: a file, or an entry of a jar, that [signNativesInJar] signs. */
private fun hasNativeBinaryInPluginZip(zip: Path): Boolean {
  var found = false
  readZipFile(zip) { name, dataSupplier ->
    if (isMacLibrary(name) || name.endsWith(".exe") || name.endsWith(".dll") || (name.endsWith(".jar") && jarBytesHaveNativeEntry(dataSupplier()))) {
      found = true
      ZipEntryProcessorResult.STOP
    }
    else {
      ZipEntryProcessorResult.CONTINUE
    }
  }
  return found
}

private fun jarBytesHaveNativeEntry(data: java.nio.ByteBuffer): Boolean {
  val bytes = ByteArray(data.remaining()).also { data.get(it) }
  java.util.zip.ZipInputStream(bytes.inputStream()).use { input ->
    while (true) {
      val name = input.nextEntry?.name ?: return false
      if (isMacLibrary(name) || name.endsWith(".exe") || name.endsWith(".dll")) {
        return true
      }
    }
  }
}

/** Writes each file of [zip] into [targetDir], at the entry name. */
private fun unpackZip(zip: Path, targetDir: Path) {
  readZipFile(zip) { name, dataSupplier ->
    if (!name.endsWith('/')) {
      val file = targetDir.resolve(name).normalize()
      check(file.startsWith(targetDir)) { "The entry $name of $zip leaves $targetDir" }
      Files.createDirectories(file.parent)
      FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { channel ->
        val data = dataSupplier()
        while (data.hasRemaining()) {
          channel.write(data)
        }
      }
    }
    ZipEntryProcessorResult.CONTINUE
  }
}

private fun runPluginRepository(
  inputs: BazelDistInstallerInputs,
  index: Path,
  out: Path,
  replacements: Map<String, Path>,
  additions: Map<String, Path>,
  context: BuildContext,
) {
  runProcess(
    args = listOf(
      inputs.distTool.toString(),
      "plugin-repository",
      "--index=$index",
      "--root=${checkNotNull(inputs.pluginRoot)}",
      "--build-number=${context.buildNumber}",
      "--out=$out",
    ) + replacements.map { (directory, dir) -> "--replace=$directory=$dir" } + additions.map { (directory, dir) -> "--add=$directory=$dir" },
    inheritOut = true,
  )
}

/**
 * Builds the artifacts of each home, see [OsSpecificDistributionBuilder.buildArtifactsFromHome]. A Windows home first gets
 * the signatures of its natives outside `bin`.
 */
private fun buildArtifactsFromHomes(context: BuildContext, homes: List<StagedHome>): List<DistributionForOsTaskResult> {
  return context.executeStep(spanBuilder("build OS-specific distributions from the staged homes"), BuildOptions.OS_SPECIFIC_DISTRIBUTIONS_STEP) {
    val tasks = homes.mapNotNull { home ->
      val builder = getOsDistributionBuilder(os = home.os, libcImpl = home.export.libc, context = context) ?: return@mapNotNull null
      val stepId = "${home.os.osId} ${home.arch.name}"
      if (context.options.buildStepsToSkip.contains(stepId)) {
        Span.current().addEvent("skip step", Attributes.of(AttributeKey.stringKey("id"), stepId))
        return@mapNotNull null
      }

      fork("$stepId build step") {
        spanBuilder(stepId).use {
          if (home.os == OsFamily.WINDOWS && context.proprietaryBuildTools.signTool.signNativeFileMode != SignNativeFileMode.DISABLED) {
            context.executeStep(spanBuilder("sign windows natives outside bin"), BuildOptions.WIN_SIGN_STEP) {
              signWindowsBinariesOutsideBin(home.home, context)
            }
          }
          builder.buildArtifactsFromHome(home.home, home.arch)
          // the home, not `Contents` of the app on macOS: the software bill of materials names each file relative to it
          DistributionForOsTaskResult(builder = builder, arch = home.arch, libc = home.export.libc, outDir = home.home)
        }
      }
    }
    // `executeStep` joins its task scope, so the step returns the tasks
    tasks
  }?.map { it.get() } ?: emptyList()
}

/**
 * Publishes `license/third-party-libraries.{html,json}` of the first home as the third-party table artifacts of the build.
 * The distribution plan declares these files in each export, and the files are the same in each home.
 */
private fun publishThirdPartyLibraryTable(homes: List<StagedHome>, context: BuildContext) {
  val home = homes.firstOrNull()?.home ?: return
  val artifactNamePrefix = context.productProperties.getBaseArtifactName(context)
  Files.createDirectories(context.paths.artifactDir)
  for (extension in listOf("html", "json")) {
    val artifact = context.paths.artifactDir.resolve("$artifactNamePrefix-third-party-libraries.$extension")
    Files.copy(home.resolve("license/third-party-libraries.$extension"), artifact, StandardCopyOption.REPLACE_EXISTING)
    context.notifyArtifactBuilt(artifact)
  }
}

/**
 * Writes the software bill of materials of each home of [homes] that has a distribution in [distributions], from the jars of
 * the home and their modules and libraries, see [contentFileEntries]. Each home gets its own documents, so each document
 * names the jars of its own home. A build without distributions writes none.
 */
private fun generateSoftwareBillOfMaterials(context: BuildContext, homes: List<StagedHome>, distributions: List<DistributionForOsTaskResult>) {
  if (distributions.isEmpty()) {
    Span.current().addEvent("skip the software bill of materials: the build writes no distribution")
    return
  }
  for (home in homes) {
    val homeDistributions = distributions.filter { it.builder.targetOs == home.os && it.arch == home.arch }
    if (homeDistributions.isEmpty()) {
      continue
    }
    SoftwareBillOfMaterialsImpl(context = context, distributions = homeDistributions, distributionFiles = contentFileEntries(home, context)).generate()
  }
}

/**
 * The entries of the content of [home], in the form that [SoftwareBillOfMaterialsImpl] reads: a [ModuleOutputEntry] for each
 * module of a jar, and a [LibraryFileEntry] for each file of each library of a jar. The path of an entry is the jar in the
 * home. The library file is the file of the library in the project model.
 *
 * A module library entry of the content names the owning module only, so each module-level library of that module gets
 * entries. The bill takes a library only when a module of the home depends on it at run time.
 */
private fun contentFileEntries(home: StagedHome, context: BuildContext): List<DistributionFileEntry> {
  val result = ArrayList<DistributionFileEntry>()
  val seenLibraries = HashSet<Pair<String, String>>()
  for (entry in home.content.plugins.flatMap { it.entries }) {
    val path = home.home.resolve(entry.path)
    val relativeOutputFile = entry.path.substringAfterLast('/')
    when (entry.kind) {
      BazelDistContentEntry.Kind.MODULE -> {
        val owner = ModuleItem(moduleName = entry.name, relativeOutputFile = relativeOutputFile, reason = null)
        result.add(ModuleOutputEntry(path = path, owner = owner, size = 0, hash = 0, relativeOutputFile = relativeOutputFile))
      }
      BazelDistContentEntry.Kind.PROJECT_LIBRARY -> {
        if (!seenLibraries.add(entry.path to entry.name)) {
          continue
        }
        val library = checkNotNull(context.project.libraryCollection.findLibrary(entry.name)) {
          "The project library ${entry.name} of ${entry.path} is not in the project"
        }
        val data = ProjectLibraryData(libraryName = entry.name, reason = null, owner = null)
        for (file in getLibraryRoots(library, context.outputProvider)) {
          result.add(ProjectLibraryEntry(
            path = path,
            data = data,
            libraryFile = file,
            canonicalLibraryPath = null,
            hash = 0,
            size = 0,
            relativeOutputFile = relativeOutputFile,
          ))
        }
      }
      BazelDistContentEntry.Kind.MODULE_LIBRARY -> {
        if (!seenLibraries.add(entry.path to "${entry.name}/")) {
          continue
        }
        val module = context.outputProvider.findRequiredModule(entry.name)
        for (library in module.libraryCollection.libraries) {
          for (file in getLibraryRoots(library, context.outputProvider)) {
            result.add(ModuleLibraryFileEntry(
              path = path,
              moduleName = entry.name,
              libraryName = getLibraryFileName(library),
              libraryFile = file,
              canonicalLibraryPath = null,
              size = 0,
              hash = 0,
              relativeOutputFile = relativeOutputFile,
              owner = null,
            ))
          }
        }
      }
    }
  }
  return result
}
