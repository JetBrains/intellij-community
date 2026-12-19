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
import org.jetbrains.intellij.build.BuiltinModulesFileData
import org.jetbrains.intellij.build.JvmArchitecture
import org.jetbrains.intellij.build.LibcImpl
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.executeStep
import org.jetbrains.intellij.build.getLibraryFileName
import org.jetbrains.intellij.build.getLibraryRoots
import org.jetbrains.intellij.build.impl.plugins.validatePublishedPlugin
import org.jetbrains.intellij.build.impl.projectStructureMapping.DistributionFileEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.LibraryFileEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.ModuleLibraryFileEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.ModuleOutputEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.ProjectLibraryEntry
import org.jetbrains.intellij.build.impl.sbom.SoftwareBillOfMaterialsImpl
import org.jetbrains.intellij.build.io.copyDir
import org.jetbrains.intellij.build.io.runProcess
import org.jetbrains.intellij.build.telemetry.TraceManager.spanBuilder
import org.jetbrains.intellij.build.telemetry.block
import org.jetbrains.intellij.build.telemetry.use
import org.jetbrains.jps.model.library.JpsLibrary
import tools.jackson.jr.ob.JSON
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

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
  @JvmField val windowsZip: Path? = null,
  @JvmField val windowsZipWithoutRuntime: Path? = null,
  @JvmField val windowsExe: Path? = null,
  @JvmField val windowsUninstaller: Path? = null,
  @JvmField val macZip: Path? = null,
  @JvmField val macZipWithoutRuntime: Path? = null,
  @JvmField val runtimeChecksums: Path? = null,
)

/**
 * The inputs of [buildDistributionsFromBazelDist].
 *
 * [distTool] is the `dist` tool of the build, which stages a home.
 * [publishedPlugins] is the output directory of `ide_published_plugins` of `build/ide_installers.bzl`, or `null` when
 * the build publishes no plugin. [artifacts] is the artifact directory of Bazel, or `null`: the files that the build
 * publishes beside the installers, with their artifact names.
 */
@ApiStatus.Internal
class BazelDistInstallerInputs(
  @JvmField val exports: List<BazelDistExport>,
  @JvmField val distTool: Path,
  @JvmField val artifacts: Path? = null,
  @JvmField val publishedPlugins: Path? = null,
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
 * `product-info.json` without the runtime, and for Linux its archive. The published plugins and the artifact directory are optional.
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
      windowsZip = optional(export, "windowsZip")?.let(resolve),
      windowsZipWithoutRuntime = optional(export, "windowsZipWithoutRuntime")?.let(resolve),
      windowsExe = optional(export, "windowsExe")?.let(resolve),
      windowsUninstaller = optional(export, "windowsUninstaller")?.let(resolve),
      macZip = optional(export, "macZip")?.let(resolve),
      macZipWithoutRuntime = optional(export, "macZipWithoutRuntime")?.let(resolve),
      runtimeChecksums = optional(export, "runtimeChecksums")?.let(resolve),
    )
  }
  check(exportsByPlatform.isEmpty()) { "The platforms ${exportsByPlatform.keys} of $manifest are not supported" }

  return BazelDistInstallerInputs(
    exports = exports,
    distTool = resolve(required(root, "distTool", "The manifest")),
    artifacts = optional(root, "artifacts")?.let(resolve),
    publishedPlugins = optional(root, "publishedPlugins")?.let(resolve),
  )
}

/** `local-layout.json` of the launch metadata [metadata]: below `Contents` for macOS, else directly in it. */
private fun localLayoutFile(metadata: Path): Path {
  val macLayout = metadata.resolve(MAC_HOME_DIR_NAME).resolve("local-layout.json")
  return if (Files.isRegularFile(macLayout)) macLayout else metadata.resolve("local-layout.json")
}

/**
 * The IDE home directory inside [export]: `Contents` on macOS, or [BazelDistExport.export] itself elsewhere.
 */
internal fun bazelExportHome(export: BazelDistExport): Path {
  return if (export.os == OsFamily.MACOS) export.export.resolve(MAC_HOME_DIR_NAME) else export.export
}

/**
 * Whether [export] still requires a writable staged home on disk before OS artifact assembly.
 * Linux `.tar.gz`, macOS `.mac.zip`, and Windows `.win.zip` + `.exe` (plus any required without-runtime zips)
 * need no staging when provided by Bazel.
 */
internal fun needsStagedHome(
  export: BazelDistExport,
  skipWindowsExeInstaller: Boolean = false,
  needMacWithoutRuntime: Boolean = false,
  needWindowsWithoutRuntime: Boolean = false,
): Boolean {
  return when (export.os) {
    OsFamily.LINUX -> false
    OsFamily.MACOS -> export.macZip == null || (needMacWithoutRuntime && export.macZipWithoutRuntime == null)
    OsFamily.WINDOWS -> export.windowsZip == null ||
                        (!skipWindowsExeInstaller && export.windowsExe == null) ||
                        (needWindowsWithoutRuntime && export.windowsZipWithoutRuntime == null)
    else -> true
  }
}

/**
 * Copies [export] into [targetDir] using hard links where possible, skipping Bazel dev-only root metadata files
 * (`core-classpath.txt`, `fingerprint.txt`) so integrity manifests match the packaged installer contents.
 */
internal fun copyExportWithoutDevMetadata(export: Path, targetDir: Path) {
  val skippedRootFiles = setOf("core-classpath.txt", "fingerprint.txt")
  Files.walk(export).use { stream ->
    for (source in stream) {
      if (source == export) continue
      val relative = export.relativize(source)
      if (relative.nameCount == 1 && relative.toString() in skippedRootFiles) {
        continue
      }
      val destination = targetDir.resolve(relative)
      when {
        Files.isSymbolicLink(source) -> {
          Files.createDirectories(destination.parent)
          Files.createSymbolicLink(destination, Files.readSymbolicLink(source))
        }
        Files.isDirectory(source) -> {
          Files.createDirectories(destination)
        }
        else -> {
          Files.createDirectories(destination.parent)
          try {
            Files.createLink(destination, source)
          }
          catch (_: Exception) {
            Files.copy(source, destination, StandardCopyOption.COPY_ATTRIBUTES)
          }
        }
      }
    }
  }
}

/**
 * One prepared export: [exportHome] is the IDE home directly inside the Bazel export (used for Linux publishing and SBOM
 * checksums), [stagedHome] is the writable staged home when [needsStagedHome] is true, and [content] maps each jar of the
 * export to its modules and libraries.
 */
private class PreparedExport(
  @JvmField val export: BazelDistExport,
  @JvmField val exportHome: Path,
  @JvmField val stagedHome: Path?,
  @JvmField val content: BazelDistContent,
) {
  val os: OsFamily
    get() = export.os
  val arch: JvmArchitecture
    get() = export.arch

  override fun toString(): String = "${bazelDistPlatform(os, arch)} (${stagedHome ?: exportHome})"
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
 * 5. the installers of each macOS and Windows home, the Linux archive of Bazel with its signed checksums, the software bill
 *    of materials, the sources archive and the Maven artifacts.
 *
 * Bazel signs every native file (inside jars and loose files) and validates signatures and junk files on each export. The
 * Linux archive holds the jars of the export, see [LinuxDistributionBuilder.publishBazelArchive]. The build of each other
 * product keeps [buildDistributions].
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

  val exports = prepareExports(inputs, context)

  publishBazelArtifacts(context = context, artifacts = inputs.artifacts)

  buildPublishedPlugins(context = context, inputs = inputs)

  taskScope {
    createMavenArtifactJob(platformLayout = { context.distributionState().platformLayout }, context = context)
    if (context.productProperties.buildSourcesArchive) {
      fork("build sources archive") {
        context.executeStep(spanBuilder("build sources archive"), BuildOptions.SOURCES_ARCHIVE_STEP) {
          buildSourcesArchive(modules = exports.asSequence().flatMap { it.content.moduleNames() }.distinct(), context = context)
        }
      }
    }

    val distributions = buildArtifactsFromExports(context, exports)

    if (context.productProperties.buildCrossPlatformDistribution) {
      if (hasAllSupportedDistributions(distributions)) {
        fork("build cross-platform distribution") {
          context.executeStep(spanBuilder("build cross-platform distribution"), BuildOptions.CROSS_PLATFORM_DISTRIBUTION_STEP) {
            val bootClassPathJarNames = exports.firstOrNull()?.export?.productInfoWithoutRuntime
              ?.let(::readBootClassPathJarNames)
              ?.takeIf { it.isNotEmpty() }
              ?: context.bootClassPathJarNames
            buildCrossPlatformZip(
              distResults = distributions,
              context = context,
              builtinModules = readBazelBuiltinModules(context),
              bootClassPathJarNames = bootClassPathJarNames,
            )
          }
        }
      }
      else {
        Span.current().addEvent("skip building cross-platform distribution because some OS/arch-specific distributions were skipped")
      }
    }

    fork("generate software bill of materials") {
      context.executeStep(spanBuilder("generate software bill of materials"), SoftwareBillOfMaterials.STEP_ID) {
        generateSoftwareBillOfMaterials(context = context, exports = exports, distributions = distributions)
      }
    }
    join()
  }
}

/**
 * Checks whether [distributions] contains every OS/arch/libc entry of [SUPPORTED_DISTRIBUTIONS],
 * required to assemble a cross-platform portable distribution.
 */
internal fun hasAllSupportedDistributions(distributions: List<DistributionForOsTaskResult>): Boolean {
  return SUPPORTED_DISTRIBUTIONS.all { (os, arch, libc) ->
    distributions.any { it.builder.targetOs == os && it.arch == arch && it.libc == libc }
  }
}

/**
 * Reads the prebuilt `<productCode>-builtinModules.json` that [publishBazelArtifacts] copied into the artifact directory,
 * avoiding a headless IDE launch during Bazel dist installer builds.
 */
internal fun readBazelBuiltinModules(context: BuildContext): BuiltinModulesFileData? {
  if (context.isStepSkipped(BuildOptions.PROVIDED_MODULES_LIST_STEP)) {
    return null
  }
  val file = context.paths.artifactDir.resolve("${context.applicationInfo.productCode}-builtinModules.json")
  return if (Files.isRegularFile(file)) readBuiltinModulesFile(file) else null
}

/**
 * Reads `bootClassPathJarNames` from the first launch entry of a Bazel-rendered `product-info.json`.
 */
internal fun readBootClassPathJarNames(productInfoFile: Path): List<String> {
  val root = JSON.std.mapFrom(Files.readString(productInfoFile))
  val launch = root["launch"] as? List<*> ?: return emptyList()
  val firstLaunch = launch.firstOrNull() as? Map<*, *> ?: return emptyList()
  val jars = firstLaunch["bootClassPathJarNames"] as? List<*> ?: return emptyList()
  return jars.filterIsInstance<String>()
}

/**
 * Prepares each requested export: loads its runtime content manifest and stages a writable home only for platforms where
 * [needsStagedHome] is true (skipping Linux, whose `.tar.gz` is already built by Bazel).
 */
private fun prepareExports(inputs: BazelDistInstallerInputs, context: BuildContext): List<PreparedExport> {
  val exports = inputs.exports.filter { context.shouldBuildDistributionForOS(it.os, it.arch) }
  val missing = supportedAndRequestedDistributions(context)
    .filter { (os, arch) -> context.shouldBuildDistributionForOS(os, arch) && exports.none { it.os == os && it.arch == arch } }
  check(missing.isEmpty()) {
    "The build targets ${missing.joinToString { bazelDistPlatform(it.os, it.arch) }}, and no Bazel distribution export is given for it"
  }

  val skipWindowsExeInstaller = context.isStepSkipped(BuildOptions.WINDOWS_EXE_INSTALLER_STEP)
  val needMacWithoutRuntime = context.macDistributionCustomizer?.buildArtifactWithoutRuntime == true
  val needWindowsWithoutRuntime = !context.isStepSkipped(BuildOptions.WINDOWS_ZIP_STEP) &&
                                  context.windowsDistributionCustomizer?.buildZipArchiveWithoutBundledJre == true
  return spanBuilder("stage the homes of the Bazel distribution exports").use {
    taskScope {
      val tasks = exports.map { export ->
        fork("prepare ${bazelDistPlatform(export.os, export.arch)}") {
          val stagedHome = if (needsStagedHome(
              export = export,
              skipWindowsExeInstaller = skipWindowsExeInstaller,
              needMacWithoutRuntime = needMacWithoutRuntime,
              needWindowsWithoutRuntime = needWindowsWithoutRuntime,
            )
          ) {
            val dir = getOsAndArchSpecificDistDirectory(osFamily = export.os, arch = export.arch, libc = export.libc, context = context)
            NioFiles.deleteRecursively(dir)
            runProcess(
              args = listOf(
                inputs.distTool.toString(),
                "--export=${export.export}",
                "--layout=${export.layout}",
                "--out=$dir",
              ),
              inheritOut = true,
            )
            if (export.os == OsFamily.MACOS) dir.resolve(MAC_HOME_DIR_NAME) else dir
          }
          else {
            null
          }
          PreparedExport(
            export = export,
            exportHome = bazelExportHome(export),
            stagedHome = stagedHome,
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
 * Copies the published plugins of Bazel into [BuildContext.nonBundledPlugins]. Bazel writes them with `dist plugin-repository`
 * from the pools of the installer plugin index, see `ide_published_plugins` of `build/ide_installers.bzl`. The layout is
 * the one of `buildNonBundledPlugins`: `<plugin directory>-<version>.zip` of each pool, the zips of
 * `build/plugins-autoupload.txt` in [BuildContext.nonBundledPluginsToBePublished], a block map and a hash beside each zip,
 * the keymap plugins, the optional offline help plugin, and `plugins.xml` of both directories.
 */
private fun buildPublishedPlugins(context: BuildContext, inputs: BazelDistInstallerInputs) {
  val published = inputs.publishedPlugins ?: return
  context.executeStep(spanBuilder("copy published plugins from Bazel"), BuildOptions.NON_BUNDLED_PLUGINS_STEP) {
    if (context.isStepSkipped(BuildOptions.ARCHIVE_PLUGINS)) {
      Span.current().addEvent("skip the plugin archives, because the step '${BuildOptions.ARCHIVE_PLUGINS}' is skipped")
      return@executeStep
    }

    val sourceDir = published.resolve("repository")
    check(Files.isDirectory(sourceDir)) { "The published plugins repository $sourceDir does not exist" }
    val manifest = published.resolve("plugins.tsv")
    check(Files.isRegularFile(manifest)) { "The published plugins manifest $manifest does not exist" }
    val zips = readPublishedPluginManifest(manifest)

    NioFiles.deleteRecursively(context.nonBundledPlugins)
    Files.createDirectories(context.nonBundledPlugins.parent)
    copyDir(sourceDir = sourceDir, targetDir = context.nonBundledPlugins)

    val resolvedZips = resolvePublishedPluginZips(repositoryDir = context.nonBundledPlugins, zips = zips)
    if (!context.isStepSkipped(BuildOptions.VALIDATE_PLUGINS_TO_BE_PUBLISHED)) {
      spanBuilder("validate published plugins").setAttribute("count", resolvedZips.size.toLong()).use {
        taskScope {
          for ((zip, file) in resolvedZips) {
            fork("validate published plugin ${zip.module}") {
              validatePublishedPlugin(file = file, mainModule = zip.module, context = context)
            }
          }
          join()
        }
      }
    }
  }
}

/**
 * One line of `plugins.tsv` written by `dist plugin-repository`: `<main module>\t<plugin directory>\t<platform>\t<zip>`.
 * [platform] is empty for a pool of all platforms. [path] is the zip relative to the repository, with `/` as the separator.
 */
internal class PublishedPluginZip(@JvmField val module: String, @JvmField val directory: String, @JvmField val platform: String, @JvmField val path: String)

internal fun readPublishedPluginManifest(manifest: Path): List<PublishedPluginZip> {
  return Files.readAllLines(manifest).filter { it.isNotEmpty() }.map { line ->
    val fields = line.split('\t')
    check(fields.size == 4) { "The line '$line' of the manifest $manifest has ${fields.size} fields, not 4" }
    val module = fields[0]
    val directory = fields[1]
    val path = fields[3]
    check(module.isNotBlank()) { "The line '$line' of the manifest $manifest has an empty module" }
    check(directory.isNotBlank()) { "The line '$line' of the manifest $manifest has an empty plugin directory" }
    check(path.isNotBlank()) { "The line '$line' of the manifest $manifest has an empty zip path" }
    PublishedPluginZip(module = module, directory = directory, platform = fields[2], path = path)
  }
}

/**
 * Verifies that [repositoryDir] holds both `plugins.xml` indexes and that each entry of [zips] resolves safely inside
 * [repositoryDir] to a unique, non-empty zip file.
 */
internal fun resolvePublishedPluginZips(repositoryDir: Path, zips: List<PublishedPluginZip>): List<Pair<PublishedPluginZip, Path>> {
  check(Files.isDirectory(repositoryDir)) { "The published plugins repository $repositoryDir does not exist" }
  val root = repositoryDir.toAbsolutePath().normalize()
  val realRoot = root.toRealPath()
  for (indexPath in listOf("plugins.xml", "auto-uploading/plugins.xml")) {
    check(Files.isRegularFile(root.resolve(indexPath))) { "The published plugins repository $repositoryDir has no $indexPath" }
  }
  val seenPaths = HashSet<String>(zips.size)
  return zips.map { zip ->
    val path = zip.path
    check(!path.startsWith('/') && !path.endsWith('/') && !path.contains('\\') && !path.contains('\u0000')) {
      "The published plugin zip path '$path' of ${zip.module} is not a clean relative slash path"
    }
    check(path.endsWith(".zip")) { "The published plugin path '$path' of ${zip.module} is not a .zip file" }
    val segments = path.split('/')
    check(segments.none { it.isEmpty() || it == "." || it == ".." }) {
      "The published plugin zip path '$path' of ${zip.module} must not traverse directories"
    }
    val relative = Path.of(path)
    check(!relative.isAbsolute) { "The published plugin zip path '$path' of ${zip.module} must be relative" }
    val resolved = root.resolve(relative).normalize()
    check(resolved.startsWith(root) && resolved != root) {
      "The published plugin zip path '$path' of ${zip.module} escapes $repositoryDir"
    }
    check(seenPaths.add(path)) { "The published plugins manifest lists '$path' more than once" }
    check(Files.isRegularFile(resolved)) { "The published plugin zip '$path' of ${zip.module} does not exist in $repositoryDir" }
    val realResolved = resolved.toRealPath()
    check(realResolved.startsWith(realRoot) && realResolved != realRoot) {
      "The published plugin zip '$path' of ${zip.module} resolves outside $repositoryDir"
    }
    check(Files.size(resolved) > 0L) { "The published plugin zip '$path' of ${zip.module} is empty" }
    zip to resolved
  }
}

/**
 * Builds the artifacts of each export, see [OsSpecificDistributionBuilder.buildArtifactsFromHome]. Bazel already signed all
 * native binaries (inside jars and loose files). A Linux export publishes the archive of Bazel directly without staging a
 * home, see [LinuxDistributionBuilder.publishBazelArchive].
 */
private fun buildArtifactsFromExports(context: BuildContext, exports: List<PreparedExport>): List<DistributionForOsTaskResult> {
  val skipWindowsExeInstaller = context.isStepSkipped(BuildOptions.WINDOWS_EXE_INSTALLER_STEP)
  return context.executeStep(spanBuilder("build OS-specific distributions from the Bazel exports"), BuildOptions.OS_SPECIFIC_DISTRIBUTIONS_STEP) {
    val tasks = exports.mapNotNull { prepared ->
      val builder = getOsDistributionBuilder(os = prepared.os, libcImpl = prepared.export.libc, context = context) ?: return@mapNotNull null
      val stepId = "${prepared.os.osId} ${prepared.arch.name}"
      if (context.options.buildStepsToSkip.contains(stepId)) {
        Span.current().addEvent("skip step", Attributes.of(AttributeKey.stringKey("id"), stepId))
        return@mapNotNull null
      }

      fork("$stepId build step") {
        spanBuilder(stepId).use {
          when {
            builder is LinuxDistributionBuilder -> {
              val archive = checkNotNull(prepared.export.linuxArchive) { "The Linux export $prepared has no archive" }
              builder.publishBazelArchive(archive = archive, export = prepared.exportHome, arch = prepared.arch)
            }
            builder is MacDistributionBuilder && prepared.export.macZip != null -> {
              builder.publishBazelZip(
                bazelMacZip = prepared.export.macZip,
                bazelMacZipWithoutRuntime = prepared.export.macZipWithoutRuntime,
                export = prepared.exportHome,
                stagedHome = prepared.stagedHome,
                arch = prepared.arch,
                productInfoWithoutRuntime = prepared.export.productInfoWithoutRuntime,
              )
            }
            builder is WindowsDistributionBuilder &&
            prepared.export.windowsZip != null &&
            (skipWindowsExeInstaller || prepared.export.windowsExe != null) -> {
              builder.publishBazelArtifacts(
                export = prepared.exportHome,
                stagedHome = prepared.stagedHome,
                arch = prepared.arch,
                productInfoWithoutRuntime = prepared.export.productInfoWithoutRuntime,
                bazelZip = prepared.export.windowsZip,
                bazelZipWithoutRuntime = prepared.export.windowsZipWithoutRuntime,
                bazelExe = prepared.export.windowsExe,
                bazelUninstaller = prepared.export.windowsUninstaller,
              )
            }
            builder is WindowsDistributionBuilder -> {
              val stagedHome = checkNotNull(prepared.stagedHome) { "The export $prepared has no staged home" }
              builder.buildArtifactsFromHome(
                home = stagedHome,
                arch = prepared.arch,
                productInfoWithoutRuntime = prepared.export.productInfoWithoutRuntime,
                bazelZip = prepared.export.windowsZip,
                bazelZipWithoutRuntime = prepared.export.windowsZipWithoutRuntime,
              )
            }
            else -> {
              val stagedHome = checkNotNull(prepared.stagedHome) { "The export $prepared has no staged home" }
              builder.buildArtifactsFromHome(home = stagedHome, arch = prepared.arch, productInfoWithoutRuntime = prepared.export.productInfoWithoutRuntime)
            }
          }
          // the Bazel export home directly, decoupled from staged homes: SBOM reads jar checksums relative to it
          DistributionForOsTaskResult(builder = builder, arch = prepared.arch, libc = prepared.export.libc, outDir = prepared.exportHome)
        }
      }
    }
    // `executeStep` joins its task scope, so the step returns the tasks
    tasks
  }?.map { it.get() } ?: emptyList()
}

/**
 * Writes the software bill of materials of each export of [exports] that has a distribution in [distributions], from the jars
 * of the Bazel export home and their modules and libraries, see [contentFileEntries]. Each export gets its own documents,
 * independent of staged homes. A build without distributions writes none.
 */
private fun generateSoftwareBillOfMaterials(context: BuildContext, exports: List<PreparedExport>, distributions: List<DistributionForOsTaskResult>) {
  if (distributions.isEmpty()) {
    Span.current().addEvent("skip the software bill of materials: the build writes no distribution")
    return
  }
  for (prepared in exports) {
    val exportDistributions = distributions.filter { it.builder.targetOs == prepared.os && it.arch == prepared.arch }
    if (exportDistributions.isEmpty()) {
      continue
    }
    val runtimeArchiveChecksums = prepared.export.runtimeChecksums?.let { file ->
      val checksums = readRuntimeArchiveChecksums(file)
      mapOf(checksums.archiveName to checksums)
    } ?: emptyMap()
    SoftwareBillOfMaterialsImpl(
      context = context,
      distributions = exportDistributions,
      distributionFiles = contentFileEntries(prepared, context),
      runtimeArchiveChecksums = runtimeArchiveChecksums,
    ).generate()
  }
}

/**
 * Reads the precomputed checksums of the bundled JBR archive written by `extracted_download_repo` (`archive-checksums.json`).
 */
internal fun readRuntimeArchiveChecksums(file: Path): SoftwareBillOfMaterialsImpl.RuntimeArchiveChecksums {
  val root = JSON.std.mapFrom(Files.readString(file))
  fun required(key: String): String {
    val value = root.get(key) as? String ?: error("The value of '$key' of $file is not a string")
    check(value.isNotBlank()) { "The value of '$key' of $file is blank" }
    return value
  }
  val archiveName = required("archiveName")
  val sha256 = required("sha256").lowercase()
  val sha1 = required("sha1").lowercase()
  check(sha256.length == 64 && sha256.all { it in '0'..'9' || it in 'a'..'f' }) {
    "Invalid SHA-256 '$sha256' in $file"
  }
  check(sha1.length == 40 && sha1.all { it in '0'..'9' || it in 'a'..'f' }) {
    "Invalid SHA-1 '$sha1' in $file"
  }
  return SoftwareBillOfMaterialsImpl.RuntimeArchiveChecksums(
    archiveName = archiveName,
    sha256sum = sha256,
    sha1sum = sha1,
  )
}

/**
 * The entries of the content of [prepared], in the form that [SoftwareBillOfMaterialsImpl] reads: a [ModuleOutputEntry] for
 * each module of a jar, and a [LibraryFileEntry] for each file of each library of a jar. The path of an entry is the jar in
 * [PreparedExport.exportHome]. The library file is the file of the library in the project model.
 *
 * A library entry of the content names the file name of its library file, so each entry gives the one library file that
 * the jar holds, as `JarPackager` reports it. A module library entry names the owning module only, and the file name
 * picks the library of that module. The bill takes a library only when a module of the home depends on it at run time.
 */
private fun contentFileEntries(prepared: PreparedExport, context: BuildContext): List<DistributionFileEntry> {
  val result = ArrayList<DistributionFileEntry>()
  val seenFiles = HashSet<List<String?>>()
  val entries = prepared.content.plugins.flatMap { it.entries }
  val jarModules = entries.filter { it.kind == BazelDistContentEntry.Kind.MODULE }.groupBy({ it.path }, { it.name })
  val libraries by lazy { JpsLibraryIndex(BazelTargetsInfo.loadBazelTargetsJson(context.paths.projectHome)) }
  for (layoutEntry in entries) {
    val label = layoutEntry.label
    val entry = if (layoutEntry.kind == BazelDistContentEntry.Kind.MODULE || label == null) {
      layoutEntry
    }
    else {
      libraries.jpsEntry(layoutEntry, label, jarModules.get(layoutEntry.path) ?: emptyList())
    }
    val path = prepared.exportHome.resolve(entry.path)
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
 * Maps the Bazel label of a library container to its library in the project model, through `bazel-targets.json`.
 *
 * The runtime module repository names a library by its label, and its entry kind says only whether the library folds into a
 * module. The bill of materials names the library of the project model, as the JPS build does.
 */
internal class JpsLibraryIndex(targets: BazelTargetsInfo.TargetsFile) {
  private class JpsLibrary(@JvmField val kind: BazelDistContentEntry.Kind, @JvmField val name: String)

  private val byLabel = HashMap<String, JpsLibrary>()
  private val byJarLabel = HashMap<String, MutableList<JpsLibrary>>()

  init {
    // Sorted, so two libraries with one label resolve the same way on every run.
    for ((name, library) in targets.projectLibraries.toSortedMap()) {
      add(JpsLibrary(BazelDistContentEntry.Kind.PROJECT_LIBRARY, name), library)
    }
    for ((moduleName, module) in targets.modules.toSortedMap()) {
      for (library in module.moduleLibraries.values) {
        add(JpsLibrary(BazelDistContentEntry.Kind.MODULE_LIBRARY, moduleName), library)
      }
    }
  }

  private fun add(library: JpsLibrary, description: BazelTargetsInfo.LibraryDescription) {
    byLabel.put(description.target, library)
    for (jarLabel in description.jarTargets) {
      byJarLabel.computeIfAbsent(jarLabel) { ArrayList() }.add(library)
    }
  }

  /**
   * The entry with the kind and the name of the library of [label]: its container, or else its jar. A jar that several libraries
   * hold resolves to the module library of one of [jarModules], the modules of the jar, as the JPS build packs a module library
   * with its module.
   */
  fun jpsEntry(entry: BazelDistContentEntry, label: String, jarModules: List<String>): BazelDistContentEntry {
    val library = byLabel.get(label) ?: run {
      val candidates = checkNotNull(byJarLabel.get(label)) { "The library $label of ${entry.path} is not in bazel-targets.json" }
      candidates.singleOrNull()
      ?: candidates.filter { it.kind == BazelDistContentEntry.Kind.MODULE_LIBRARY && it.name in jarModules }.distinctBy { it.name }.singleOrNull()
      ?: error("The jar $label of ${entry.path} belongs to ${candidates.size} libraries of bazel-targets.json, and no one module library of its jar")
    }
    return BazelDistContentEntry(kind = library.kind, name = library.name, path = entry.path, libraryFile = entry.libraryFile, label = label)
  }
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
