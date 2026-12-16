// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import com.intellij.openapi.util.io.NioFiles
import com.intellij.platform.bazel.runfiles.BazelRunfiles
import com.intellij.platform.buildScripts.concurrency.taskScope
import com.intellij.platform.buildScripts.licenses.SoftwareBillOfMaterials
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.Span
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.BuildOptions
import org.jetbrains.intellij.build.JvmArchitecture
import org.jetbrains.intellij.build.LibcImpl
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.PLUGIN_XML_RELATIVE_PATH
import org.jetbrains.intellij.build.PluginBundlingRestrictions
import org.jetbrains.intellij.build.SignNativeFileMode
import org.jetbrains.intellij.build.dev.LayoutAssetOwner
import org.jetbrains.intellij.build.dev.LayoutAssetSpec
import org.jetbrains.intellij.build.executeStep
import org.jetbrains.intellij.build.getLibraryFileName
import org.jetbrains.intellij.build.getLibraryRoots
import org.jetbrains.intellij.build.impl.plugins.buildHelpPlugin as buildHelpPluginZip
import org.jetbrains.intellij.build.impl.plugins.validatePublishedPlugin
import org.jetbrains.intellij.build.impl.projectStructureMapping.DistributionFileEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.LibraryFileEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.ModuleLibraryFileEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.ModuleOutputEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.ProjectLibraryEntry
import org.jetbrains.intellij.build.impl.sbom.SoftwareBillOfMaterialsImpl
import org.jetbrains.intellij.build.io.RawZipEntry
import org.jetbrains.intellij.build.io.ZipEntryProcessorResult
import org.jetbrains.intellij.build.io.copyDir
import org.jetbrains.intellij.build.io.readZipFile
import org.jetbrains.intellij.build.io.readZipFileRaw
import org.jetbrains.intellij.build.io.runProcess
import org.jetbrains.intellij.build.telemetry.TraceManager.spanBuilder
import org.jetbrains.intellij.build.telemetry.block
import org.jetbrains.intellij.build.telemetry.use
import org.jetbrains.jps.model.library.JpsLibrary
import tools.jackson.jr.ob.JSON
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.HexFormat
import java.util.TreeMap
import java.util.TreeSet
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import kotlin.io.path.invariantSeparatorsPathString

/**
 * The system property with the `$(rlocationpath)` of the manifest of the inputs, see [readBazelDistInstallerInputs] and
 * `ide_installer_inputs` of `build/ide_installers.bzl`.
 */
private const val INPUTS_PROPERTY = "intellij.build.bazel.dist.inputs"

/** The name of the directory of a macOS app that holds the IDE home. */
private const val MAC_HOME_DIR_NAME = "Contents"

/**
 * The Bazel distribution export of one installer platform.
 *
 * [export] is the export directory `<name>.dist`. [layout] is `local-layout.json` of the local launch `<name>_launch` of the
 * same distribution. It holds the modes and the links of the files of the export. [content] is the runtime module repository
 * layout of the export, see [readBazelDistContent]. [productInfoWithoutRuntime] is `product-info.json` of the export without
 * the bundled runtime, which the product files action writes. [linuxArchive] is the `.tar.gz` of a Linux export, which Bazel
 * writes, or `null` for another OS.
 */
@ApiStatus.Internal
class BazelDistExport(
  @JvmField val os: OsFamily,
  @JvmField val arch: JvmArchitecture,
  @JvmField val libc: LibcImpl,
  @JvmField val export: Path,
  @JvmField val layout: Path,
  @JvmField val content: Path,
  @JvmField val productInfoWithoutRuntime: Path,
  @JvmField val linuxArchive: Path? = null,
)

/**
 * The inputs of [buildDistributionsFromBazelDist].
 *
 * [distTool] is the `dist` tool of the build. It stages a home and writes the published plugins again with the signed files.
 * [publishedPlugins] is the output directory of `ide_published_plugins` of `build/ide_installers.bzl`, or `null` when
 * the build publishes no plugin. [pluginIndex] is the plugin index of the published plugins, and [pluginRoot] holds the
 * packages of the main repository in the runfiles, with the pools of the index below them. [artifacts] is the artifact
 * directory of Bazel, or `null`: the files that the build publishes beside the installers, with their artifact names.
 * [pluginCompatibleBuildRange] is the range of a published plugin whose pool states none, `EXACT` or
 * `NEWER_WITH_SAME_BASELINE`, as Bazel wrote [publishedPlugins] with it.
 */
@ApiStatus.Internal
class BazelDistInstallerInputs(
  @JvmField val exports: List<BazelDistExport>,
  @JvmField val distTool: Path,
  @JvmField val pluginIndex: Path?,
  @JvmField val pluginRoot: Path?,
  @JvmField val artifacts: Path? = null,
  @JvmField val publishedPlugins: Path? = null,
  @JvmField val pluginBundles: Path? = null,
  @JvmField val pluginCompatibleBuildRange: String? = null,
)

/**
 * The platform token of [os] and [arch] in the names of the Bazel distributions and in the inputs manifest, for example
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
 * Reads the [BazelDistInstallerInputs] from the manifest of the system property [INPUTS_PROPERTY] of a `bazel run` target.
 * The property and each value of the manifest hold a `$(rlocationpath)`.
 */
@ApiStatus.Internal
fun readBazelDistInstallerInputs(): BazelDistInstallerInputs {
  val manifest = requireNotNull(System.getProperty(INPUTS_PROPERTY)) { "The property $INPUTS_PROPERTY is not set" }
  return readBazelDistInstallerInputs(manifest = BazelRunfiles.resolveRunfilePath(manifest), resolve = BazelRunfiles::resolveRunfilePath)
}

/**
 * Reads the [BazelDistInstallerInputs] from the inputs manifest [manifest] that `ide_installer_inputs` writes. [resolve] gives
 * the file of a `$(rlocationpath)`.
 *
 * Each entry of `exports` names a platform of [SUPPORTED_DISTRIBUTIONS], its export, launch metadata, content and
 * `product-info.json` without the runtime, and for Linux its archive. The published plugins, the plugin index, the plugin bundles and the artifact directory are optional,
 * and the published plugins need the plugin index.
 */
internal fun readBazelDistInstallerInputs(manifest: Path, resolve: (String) -> Path): BazelDistInstallerInputs {
  val root = JSON.std.mapFrom(Files.readString(manifest))
  fun optional(map: Map<*, *>, key: String): String? = map.get(key)?.let { it as? String ?: error("The value of '$key' of $manifest is not a string") }
  fun required(map: Map<*, *>, key: String, owner: String): String = checkNotNull(optional(map, key)) { "$owner of $manifest has no '$key'" }

  val exportsByPlatform = LinkedHashMap<String, Map<*, *>>()
  for (export in (root.get("exports") as? List<*>).orEmpty()) {
    export as Map<*, *>
    val platform = required(export, "platform", "An export")
    check(exportsByPlatform.put(platform, export) == null) { "The platform $platform has two exports in $manifest" }
  }
  val exports = SUPPORTED_DISTRIBUTIONS.mapNotNull { (os, arch, libc) ->
    val platform = bazelDistPlatform(os, arch)
    val export = exportsByPlatform.remove(platform) ?: return@mapNotNull null
    val owner = "The export of $platform"
    BazelDistExport(
      os = os,
      arch = arch,
      libc = libc,
      export = resolve(required(export, "export", owner)),
      layout = localLayoutFile(resolve(required(export, "launch", owner))),
      content = resolve(required(export, "content", owner)),
      productInfoWithoutRuntime = resolve(required(export, "productInfoWithoutRuntime", owner)),
      linuxArchive = if (os == OsFamily.LINUX) resolve(required(export, "linuxArchive", owner)) else null,
    )
  }
  check(exportsByPlatform.isEmpty()) { "The platforms ${exportsByPlatform.keys} of $manifest are not supported" }

  val pluginIndexLocation = optional(root, "pluginIndex")
  val pluginIndex = pluginIndexLocation?.let(resolve)
  val publishedPlugins = optional(root, "publishedPlugins")?.let(resolve)
  check(publishedPlugins == null || pluginIndex != null) { "$manifest names the published plugins, and no plugin index" }
  return BazelDistInstallerInputs(
    exports = exports,
    distTool = resolve(required(root, "distTool", "The manifest")),
    pluginIndex = pluginIndex,
    pluginRoot = pluginIndex?.let { runfilesRepositoryRoot(file = it, rlocationPath = checkNotNull(pluginIndexLocation)) },
    artifacts = optional(root, "artifacts")?.let(resolve),
    publishedPlugins = publishedPlugins,
    pluginBundles = optional(root, "pluginBundles")?.let(resolve),
    pluginCompatibleBuildRange = optional(root, "pluginCompatibleBuildRange"),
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
 * 2. a staged home for each export in its OS and architecture directory, by `dist stage-home`; the export holds the final
 *    bytes, also `bin/brokenPlugins.db` and the IJent executables that a CI build gives to Bazel;
 * 3. the files of the artifact directory of Bazel, such as the built-in modules and the ZKM logs, see [publishBazelArtifacts];
 * 4. the published plugins of Bazel, signed, see [buildPublishedPlugins];
 * 5. the signing of the natives inside the jars, once per jar content, and of the Windows natives outside `bin`;
 * 6. the installers of each macOS and Windows home, the Linux archive of Bazel with its signed checksums, the software bill
 *    of materials, the sources archive and the Maven artifacts.
 *
 * The step 5 changes the jars of the macOS and Windows homes, so their installers come last. The Linux archive holds the jars
 * of the export, see [LinuxDistributionBuilder.publishBazelArchive]. Bazel checks each export for junk files. The
 * build of each other product keeps [buildDistributions].
 *
 * An export keeps every file of the runtime, so the product must exclude no runtime path.
 */
@ApiStatus.Internal
fun buildDistributionsFromBazelDist(
  context: BuildContext,
  inputs: BazelDistInstallerInputs = readBazelDistInstallerInputs(),
): Unit = block("build distributions from Bazel dist") {
  check(context.productProperties.excludedRuntimePaths.isEmpty()) {
    "A Bazel distribution export keeps every runtime file, and the product excludes ${context.productProperties.excludedRuntimePaths}"
  }
  prepareDistributionBuild(context)

  val homes = stageHomes(inputs, context)

  publishBazelArtifacts(context = context, artifacts = inputs.artifacts)

  val platformLayout = context.distributionState().platformLayout

  signNativesInHomeJars(context = context, homes = homes)

  buildPublishedPlugins(context = context, inputs = inputs)

  taskScope {
    createMavenArtifactJob(platformLayout, context)
    if (context.productProperties.buildSourcesArchive) {
      fork("build sources archive") {
        context.executeStep(spanBuilder("build sources archive"), BuildOptions.SOURCES_ARCHIVE_STEP) {
          buildSourcesArchive(modules = homes.asSequence().flatMap { it.content.moduleNames() }.distinct(), context = context)
        }
      }
    }

    val distributions = buildArtifactsFromHomes(context, homes)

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

/**
 * Copies the artifact directory of Bazel [artifacts] into the artifact directory of the build: the built-in modules of the
 * Bazel run of `listBundledPlugins`, the third-party table, and the artifacts of the ZKM runs of Bazel. The files have their
 * artifact names already, see `ide_installer_targets` of `build/ide_installers.bzl`.
 */
private fun publishBazelArtifacts(context: BuildContext, artifacts: Path?) {
  if (artifacts == null) {
    Span.current().addEvent("no Bazel artifacts to publish")
    return
  }
  val artifactDir = context.paths.artifactDir
  for (file in copyDir(sourceDir = artifacts, targetDir = artifactDir, overwrite = true)) {
    if (file.parent == artifactDir) {
      context.notifyArtifactBuilt(file)
    }
  }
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

private fun sha256(file: Path): String {
  val digest = MessageDigest.getInstance("SHA-256")
  FileChannel.open(file, StandardOpenOption.READ).use { channel ->
    val buffer = ByteBuffer.allocate(1024 * 1024)
    while (channel.read(buffer) >= 0) {
      buffer.flip()
      digest.update(buffer)
      buffer.clear()
    }
  }
  return HexFormat.of().formatHex(digest.digest())
}

/**
 * Copies the published plugins of Bazel into [BuildContext.nonBundledPlugins]. Bazel writes them with `dist plugin-repository`
 * from the pools of the installer plugin index, see `ide_published_plugins` of `build/ide_installers.bzl`. The layout is
 * the one of `buildNonBundledPlugins`: `<plugin directory>-<version>.zip` of each pool, the zips of
 * `build/plugins-autoupload.txt` in [BuildContext.nonBundledPluginsToBePublished], a block map and a hash beside each zip,
 * the keymap plugins, and `plugins.xml` of both directories. The layout always has the keymap plugins and the block maps,
 * also when the build skips the step `keymap_plugins` or does not compress the zips.
 *
 * With signing, a plugin with native binaries must hold the signed files in its zip. So the build unpacks the zip of each such
 * plugin, signs the unpacked plugin, and the tool writes the layout again with the changed files, see
 * [preparePublishedPluginReplacements]. The files of a resource generator that the distribution leaves out go into the zip too,
 * see [generateOmittedPluginResources]. A plugin that ZKM scrambles has its scrambled jars in its pool already, see
 * `build/ide_zkm.bzl`. The built-in help plugin has no pool: the build writes its zip, and the tool lists it as an extra
 * plugin, see [buildPublishedHelpPlugin].
 */
private fun buildPublishedPlugins(context: BuildContext, inputs: BazelDistInstallerInputs) {
  val published = inputs.publishedPlugins ?: return
  context.executeStep(spanBuilder("build published plugins from the Bazel pools"), BuildOptions.NON_BUNDLED_PLUGINS_STEP) {
    if (context.isStepSkipped(BuildOptions.ARCHIVE_PLUGINS)) {
      Span.current().addEvent("skip the plugin archives, because the step '${BuildOptions.ARCHIVE_PLUGINS}' is skipped")
      return@executeStep
    }

    val stageDir = context.paths.tempDir.resolve("published-plugins")
    NioFiles.deleteRecursively(stageDir)
    val bazelLayout = PublishedPluginLayout(dir = published.resolve("repository"), zips = readPublishedPluginManifest(published.resolve("plugins.tsv")))
    val additions = generateOmittedPluginResources(context = context, zips = bazelLayout.zips, generatedDir = stageDir.resolve("generated"))
    val replacements = preparePublishedPluginReplacements(context = context, layout = bazelLayout, unpackDir = stageDir.resolve("unpacked"))
    val extras = buildPublishedHelpPlugin(context = context, stageDir = stageDir.resolve("help"))

    NioFiles.deleteRecursively(context.nonBundledPlugins)
    Files.createDirectories(context.nonBundledPlugins.parent)
    val layout = if (replacements.isEmpty() && additions.isEmpty() && extras.isEmpty()) {
      copyDir(sourceDir = bazelLayout.dir, targetDir = context.nonBundledPlugins)
      bazelLayout
    }
    else {
      val index = checkNotNull(inputs.pluginIndex) { "The published plugins of Bazel need the plugin index for the signed files" }
      val changed = runPluginRepository(
        context = context,
        inputs = inputs,
        index = index,
        out = stageDir.resolve("changed"),
        replacements = replacements,
        additions = additions,
        extras = extras,
      )
      Files.move(changed.dir, context.nonBundledPlugins)
      changed
    }
    if (!context.isStepSkipped(BuildOptions.VALIDATE_PLUGINS_TO_BE_PUBLISHED)) {
      for (zip in layout.zips) {
        validatePublishedPlugin(file = context.nonBundledPlugins.resolve(zip.path), mainModule = zip.module, context = context)
      }
    }
  }
}

/**
 * Builds the built-in help plugin of the product as `buildNonBundledPlugins` does, and returns its zip by its path in the
 * layout of the published plugins: `auto-uploading/<directory>.zip`, as the build scripts publish it to the auto-upload
 * directory. `dist plugin-repository` copies the zip there and lists it in both `plugins.xml` files. The map is empty when
 * the checkout has no help resources, which a TeamCity build extracts into `help/plugin-resources`, see
 * [org.jetbrains.intellij.build.impl.buildHelpPlugin]. The plugin gets no searchable options, as in the export.
 */
private fun buildPublishedHelpPlugin(context: BuildContext, stageDir: Path): Map<String, Path> {
  val (layout, pluginXml) = buildHelpPlugin(pluginVersion = context.pluginBuildNumber, context = context) ?: return emptyMap()
  val state = context.distributionState()
  val descriptorCacheContainer = state.platformLayout.descriptorCacheContainer
  val zipDir = stageDir.resolve("zip")
  NioFiles.deleteRecursively(stageDir)
  descriptorCacheContainer.forPlugin(zipDir.resolve(layout.directoryName)).put(PLUGIN_XML_RELATIVE_PATH, pluginXml.encodeToByteArray())
  val spec = buildHelpPluginZip(
    helpPluginLayout = layout,
    pluginXml = pluginXml,
    pluginsToPublishDir = stageDir.resolve("plugin"),
    targetDir = zipDir,
    state = state,
    descriptorCacheContainer = descriptorCacheContainer,
    searchableOptionSetDescriptor = null,
    context = context,
  )
  return mapOf("auto-uploading/${spec.pluginZip.fileName}" to spec.pluginZip)
}

/**
 * The layout of the published plugins that `dist plugin-repository` writes into [dir]. [zips] names the zip of each line of
 * the installer plugin index, in index order.
 */
internal class PublishedPluginLayout(@JvmField val dir: Path, @JvmField val zips: List<PublishedPluginZip>)

/**
 * One line of the manifest of a [PublishedPluginLayout]: `<main module>\t<plugin directory>\t<platform>\t<zip>`. [platform]
 * is empty for a pool of all platforms. [path] is the zip relative to the layout, with `/` as the separator.
 */
internal class PublishedPluginZip(@JvmField val module: String, @JvmField val directory: String, @JvmField val platform: String, @JvmField val path: String)

internal fun readPublishedPluginManifest(manifest: Path): List<PublishedPluginZip> {
  return Files.readAllLines(manifest).filter { it.isNotEmpty() }.map { line ->
    val fields = line.split('\t')
    check(fields.size == 4) { "The line '$line' of the manifest $manifest has ${fields.size} fields, not 4" }
    PublishedPluginZip(module = fields[0], directory = fields[1], platform = fields[2], path = fields[3])
  }
}

/**
 * Runs the resource generators of each published plugin of [zips] that the distribution leaves out
 * ([LayoutAssetSpec.omitted]), and returns the directory of the generated files by the zip. The zip of the plugin gets these
 * files in addition to its pool.
 *
 * Such a generator runs in the build of the scripts while it lays out the plugin, such as the pre-built shared index of the
 * JavaScript plugin. Each generator checks its own build step, as in that build. The generators of a zip are the ones of
 * the layout of its platform, see [publishedPluginLayout].
 */
private fun generateOmittedPluginResources(context: BuildContext, zips: List<PublishedPluginZip>, generatedDir: Path): Map<String, Path> {
  val layouts = getPluginLayoutsByJpsModuleNames(modules = zips.map { it.module }.distinct(), productLayout = context.productProperties.productLayout, toPublish = true)
    .groupBy { it.mainModule }
  val result = LinkedHashMap<String, Path>()
  for (zip in zips) {
    val generators = publishedPluginLayout(layouts.get(zip.module) ?: continue, zip)
      ?.resourceGenerators
      ?.filter { it is LayoutAssetOwner && it.layoutAssetSpec.omitted }
    if (generators.isNullOrEmpty()) {
      continue
    }
    val dir = generatedDir.resolve(zip.path)
    NioFiles.deleteRecursively(dir)
    Files.createDirectories(dir)
    spanBuilder("generate the omitted resources of a published plugin").setAttribute("plugin", zip.module).use {
      for (generator in generators) {
        generator(dir, context)
      }
    }
    if (Files.walk(dir).use { stream -> stream.anyMatch { Files.isRegularFile(it) } }) {
      result.put(zip.path, dir)
    }
  }
  return result
}

/**
 * The layout of [layouts] that [zip] publishes, or `null` when no layout serves it. A plugin with one layout publishes it.
 * A zip of one platform takes the one layout whose restrictions admit that platform. A zip of all platforms takes the
 * marketplace layout. Each per-platform layout of a plugin has the same main module, so the main module alone does not
 * select a layout.
 */
internal fun publishedPluginLayout(layouts: List<PluginLayout>, zip: PublishedPluginZip): PluginLayout? {
  layouts.singleOrNull()?.let { return it }
  if (zip.platform.isEmpty()) {
    return layouts.singleOrNull { it.bundlingRestrictions == PluginBundlingRestrictions.MARKETPLACE }
  }
  val distribution = SUPPORTED_DISTRIBUTIONS.firstOrNull { bazelDistPlatform(it.os, it.arch) == zip.platform }
                     ?: error("The zip ${zip.path} has the unknown platform ${zip.platform}")
  val admitting = layouts.filter {
    it.bundlingRestrictions.supportedOs.contains(distribution.os) && it.bundlingRestrictions.supportedArch.contains(distribution.arch)
  }
  return admitting.singleOrNull() ?: error("The zip ${zip.path} of ${zip.module} has ${admitting.size} layouts for ${zip.platform}, and it needs one")
}

/**
 * Unpacks each zip of [layout] with native binaries, signs the unpacked plugin, as the build of the scripts signs the files
 * of a plugin when it packs it, and returns its directory by the zip. The result is empty when the build signs no zip.
 */
private fun preparePublishedPluginReplacements(context: BuildContext, layout: PublishedPluginLayout, unpackDir: Path): Map<String, Path> {
  val signMac = context.isMacCodeSignEnabled
  val signWindows = !context.isStepSkipped(BuildOptions.WIN_SIGN_STEP) &&
                    context.proprietaryBuildTools.signTool.signNativeFileMode != SignNativeFileMode.DISABLED
  val zipsToSign = if (signMac || signWindows) layout.zips.filter { hasNativeBinaryInPluginZip(layout.dir.resolve(it.path)) } else emptyList()
  if (zipsToSign.isEmpty()) {
    return emptyMap()
  }

  NioFiles.deleteRecursively(unpackDir)
  val result = LinkedHashMap<String, Path>()
  for (zip in zipsToSign) {
    val zipDir = unpackDir.resolve(zip.path)
    unpackZip(layout.dir.resolve(zip.path), zipDir)
    val pluginDir = zipDir.resolve(zip.directory)
    check(Files.isDirectory(pluginDir)) { "The zip ${zip.path} holds no directory ${zip.directory}" }
    if (signNativesInDirectory(dir = pluginDir, signMac = signMac, signWindows = signWindows, context = context)) {
      result.put(zip.path, pluginDir)
    }
  }
  return result
}

/** Returns `true` when the plugin zip [zip] holds a native binary: a file, or an entry of a jar, that [signNativesInJar] signs. */
private fun hasNativeBinaryInPluginZip(zip: Path): Boolean {
  var found = false
  readZipFileRaw(zip) { entry ->
    if (!found && (isNativeBinaryName(entry.name) || (entry.name.endsWith(".jar") && jarHasNativeEntry(entry)))) {
      found = true
    }
  }
  return found
}

private fun isNativeBinaryName(name: String): Boolean = isMacLibrary(name) || name.endsWith(".exe") || name.endsWith(".dll")

/**
 * Reads the entry names of the jar [entry] as a stream over the bytes that the plugin zip stores. A plugin zip can hold a
 * jar of hundreds of MiB, so the jar is never copied or inflated into memory as a whole.
 */
private fun jarHasNativeEntry(entry: RawZipEntry): Boolean {
  val stored: InputStream = ByteBufferInputStream(entry.rawData())
  val jarBytes = when (entry.method) {
    ZipEntry.STORED -> stored
    ZipEntry.DEFLATED -> InflaterInputStream(stored, Inflater(true))
    else -> error("The jar ${entry.name} has the unsupported compression method ${entry.method}")
  }
  ZipInputStream(jarBytes).use { input ->
    while (true) {
      val name = input.nextEntry?.name ?: return false
      if (isNativeBinaryName(name)) {
        return true
      }
    }
  }
}

/** An input stream over the remaining bytes of [buffer], without a copy. */
private class ByteBufferInputStream(private val buffer: ByteBuffer) : InputStream() {
  override fun read(): Int = if (buffer.hasRemaining()) buffer.get().toInt() and 0xff else -1

  override fun read(b: ByteArray, off: Int, len: Int): Int {
    if (len == 0) {
      return 0
    }
    if (!buffer.hasRemaining()) {
      return -1
    }
    val count = minOf(len, buffer.remaining())
    buffer.get(b, off, count)
    return count
  }

  override fun available(): Int = buffer.remaining()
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

/**
 * Writes the layout of the published plugins into [out] with `dist plugin-repository`, as Bazel writes it, see
 * `ide_published_plugins` of `build/ide_installers.bzl`. The zip of each key of [replacements] takes its files from the
 * directory, and the zip of each key of [additions] also holds the files of the directory.
 */
private fun runPluginRepository(
  context: BuildContext,
  inputs: BazelDistInstallerInputs,
  index: Path,
  out: Path,
  replacements: Map<String, Path> = emptyMap(),
  additions: Map<String, Path> = emptyMap(),
  extras: Map<String, Path> = emptyMap(),
): PublishedPluginLayout {
  val buildNumber = Files.writeString(Files.createDirectories(out.parent).resolve("${out.fileName}.build-number.txt"), context.buildNumber)
  val manifest = out.resolveSibling("${out.fileName}.tsv")
  val bundleArgs = inputs.pluginBundles?.let { listOf("--bundles=$it", "--bundle-assets=${context.paths.projectHome}") }.orEmpty()
  runProcess(
    args = listOf(
      inputs.distTool.toString(),
      "plugin-repository",
      "--index=$index",
      "--root=${checkNotNull(inputs.pluginRoot)}",
      "--build-number=$buildNumber",
      "--compatible-build-range=${checkNotNull(inputs.pluginCompatibleBuildRange) { "The published plugins of Bazel need their compatible build range" }}",
      "--product-code=${context.applicationInfo.productCode}",
      "--autoupload=${context.paths.projectHome.resolve("build/plugins-autoupload.txt")}",
      "--keymaps=${context.paths.communityHomeDir.resolve("platform/platform-resources/src/keymaps")}",
      "--out=$out",
      "--manifest=$manifest",
    ) + bundleArgs + replacements.map { (zip, dir) -> "--replace=$zip=$dir" } + additions.map { (zip, dir) -> "--add=$zip=$dir" } +
           extras.map { (path, zip) -> "--extra-plugin=$path=$zip" },
    inheritOut = true,
  )
  return PublishedPluginLayout(dir = out, zips = readPublishedPluginManifest(manifest))
}

/**
 * Builds the artifacts of each home, see [OsSpecificDistributionBuilder.buildArtifactsFromHome]. A Windows and a macOS home
 * first get the signatures of their Windows natives outside `bin`, see [signWindowsBinariesOutsideBin]. A Linux home
 * publishes the archive of Bazel, see [LinuxDistributionBuilder.publishBazelArchive], so only the signing of Bazel reaches
 * its files.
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
          if (home.os != OsFamily.LINUX && context.proprietaryBuildTools.signTool.signNativeFileMode != SignNativeFileMode.DISABLED) {
            context.executeStep(spanBuilder("sign windows natives outside bin"), BuildOptions.WIN_SIGN_STEP) {
              signWindowsBinariesOutsideBin(home.home, context)
            }
          }
          if (builder is LinuxDistributionBuilder) {
            val archive = checkNotNull(home.export.linuxArchive) { "The Linux export $home has no archive" }
            builder.publishBazelArchive(archive = archive, home = home.home, arch = home.arch)
          }
          else {
            builder.buildArtifactsFromHome(home = home.home, arch = home.arch, productInfoWithoutRuntime = home.export.productInfoWithoutRuntime)
          }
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
 * A library entry of the content names the file name of its library file, so each entry gives the one library file that
 * the jar holds, as `JarPackager` reports it. A module library entry names the owning module only, and the file name
 * picks the library of that module. The bill takes a library only when a module of the home depends on it at run time.
 */
private fun contentFileEntries(home: StagedHome, context: BuildContext): List<DistributionFileEntry> {
  val result = ArrayList<DistributionFileEntry>()
  val seenFiles = HashSet<List<String?>>()
  for (entry in home.content.plugins.flatMap { it.entries }) {
    val path = home.home.resolve(entry.path)
    val relativeOutputFile = entry.path.substringAfterLast('/')
    if (entry.kind != BazelDistContentEntry.Kind.MODULE && !seenFiles.add(listOf(entry.path, entry.kind.id, entry.name, entry.libraryFile))) {
      continue
    }
    when (entry.kind) {
      BazelDistContentEntry.Kind.MODULE -> {
        val owner = ModuleItem(moduleName = entry.name, relativeOutputFile = relativeOutputFile, reason = null)
        result.add(ModuleOutputEntry(path = path, owner = owner, size = 0, hash = 0, relativeOutputFile = relativeOutputFile))
      }
      BazelDistContentEntry.Kind.PROJECT_LIBRARY -> {
        val library = checkNotNull(context.project.libraryCollection.findLibrary(entry.name)) {
          "The project library ${entry.name} of ${entry.path} is not in the project"
        }
        val data = ProjectLibraryData(libraryName = entry.name, reason = null, owner = null)
        for (file in libraryFiles(library, entry, context)) {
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
        val module = context.outputProvider.findRequiredModule(entry.name)
        val libraries = if (entry.libraryFile == null) {
          module.libraryCollection.libraries
        }
        else {
          val library = module.libraryCollection.libraries.firstOrNull { library ->
            getLibraryRoots(library, context.outputProvider).any { it.fileName.toString() == entry.libraryFile }
          }
          listOf(checkNotNull(library) {
            "No module library of ${entry.name} has the file ${entry.libraryFile} that ${entry.path} holds"
          })
        }
        for (library in libraries) {
          for (file in libraryFiles(library, entry, context)) {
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

/**
 * The files of [library] that the jar of [entry] holds: the file that [BazelDistContentEntry.libraryFile] names, or every
 * file of the library when the entry names none.
 */
private fun libraryFiles(library: JpsLibrary, entry: BazelDistContentEntry, context: BuildContext): List<Path> {
  val roots = getLibraryRoots(library, context.outputProvider)
  val name = entry.libraryFile ?: return roots
  return listOf(checkNotNull(roots.firstOrNull { it.fileName.toString() == name }) {
    "The library ${getLibraryFileName(library)} of ${entry.path} has no file $name"
  })
}
