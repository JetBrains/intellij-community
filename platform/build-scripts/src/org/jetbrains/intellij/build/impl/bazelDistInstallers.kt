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
import org.jetbrains.intellij.build.impl.plugins.validatePublishedPlugin
import org.jetbrains.intellij.build.impl.productInfo.validateProductJson
import org.jetbrains.intellij.build.impl.sbom.SbomInputs
import org.jetbrains.intellij.build.impl.sbom.checkNtiaConformance
import org.jetbrains.intellij.build.impl.sbom.writeSoftwareBillOfMaterials
import org.jetbrains.intellij.build.io.copyDir
import org.jetbrains.intellij.build.telemetry.TraceManager.spanBuilder
import org.jetbrains.intellij.build.telemetry.block
import org.jetbrains.intellij.build.telemetry.use
import tools.jackson.jr.ob.JSON
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.name

/**
 * The system property with the `$(rlocationpath)` of the manifest of the inputs, see [readBazelDistInstallerInputs] and
 * `ide_installer_inputs` of `community/build/ide_installer_rules.bzl`.
 */
private const val INPUTS_PROPERTY = "intellij.build.bazel.dist.inputs"

/**
 * The Bazel installer outputs of one platform.
 *
 * [content] is the runtime module repository layout, see [readBazelDistContent]. [jarChecksums] is the precomputed
 * SHA-256/SHA-1 table of the jars in [content], written by `dist-installer jar-checksums` directly from
 * `resolved-layout.json`. [libraryMetadata] has the Maven data and the licenses of the libraries of the product, see
 * `library_metadata` of Bazel. [productInfo] and [productInfoWithoutRuntime] are `product-info.json` with and without the
 * bundled runtime. The remaining fields are the pre-built platform archives and runtime checksums produced by Bazel.
 */
@ApiStatus.Internal
class BazelDistExport(
  @JvmField val os: OsFamily,
  @JvmField val arch: JvmArchitecture,
  @JvmField val libc: LibcImpl,
  @JvmField val content: Path,
  @JvmField val productInfo: Path,
  @JvmField val productInfoWithoutRuntime: Path,
  @JvmField val jarChecksums: Path,
  @JvmField val libraryMetadata: Path,
  @JvmField val linuxArchive: Path? = null,
  /** Each snap package by its name, see `ide_linux_snap` of `community/build/ide_linux_snap_rules.bzl`. */
  @JvmField val snaps: Map<String, Path> = emptyMap(),
  @JvmField val windowsZip: Path? = null,
  @JvmField val windowsZipWithoutRuntime: Path? = null,
  @JvmField val windowsExe: Path? = null,
  @JvmField val windowsUninstaller: Path? = null,
  @JvmField val macZip: Path? = null,
  @JvmField val macZipWithoutRuntime: Path? = null,
  @JvmField val macSit: BazelMacSit? = null,
  @JvmField val macSitWithoutRuntime: BazelMacSit? = null,
  @JvmField val runtimeChecksums: Path? = null,
)

/**
 * The macOS archive [file] that Bazel signed, see `ide_mac_sit` of `community/build/ide_mac_archive_rules.bzl`. A signed build
 * gets it in place of the unsigned `.zip`. [notarizationLog] is the log of Apple, or `null` when Bazel did not notarize the archive.
 */
@ApiStatus.Internal
class BazelMacSit(@JvmField val file: Path, @JvmField val notarizationLog: Path?)

/**
 * The inputs of [buildDistributionsFromBazelDist].
 *
 * [crossPlatformZip] is the Bazel-built cross-platform portable `.zip`, or `null` when the product builds none.
 * [publishedPlugins] is the output directory of `ide_published_plugins` of `build/ide_published_plugins.bzl`, or `null` when
 * the build publishes no plugin. [artifacts] is the artifact directory of Bazel, or `null`: the files that the build
 * publishes beside the installers, with their artifact names. [skippedSteps] are the build steps that Bazel left out, see
 * [checkBazelInstallerSelection].
 */
@ApiStatus.Internal
class BazelDistInstallerInputs(
  @JvmField val exports: List<BazelDistExport>,
  @JvmField val crossPlatformZip: Path? = null,
  @JvmField val artifacts: Path? = null,
  @JvmField val publishedPlugins: Path? = null,
  @JvmField val skippedSteps: List<String> = emptyList(),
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
 * Each entry of `exports` names a platform of [SUPPORTED_DISTRIBUTIONS], its content, jar checksums, library metadata, `product-info.json`
 * (with and without runtime), and platform archives. The cross-platform zip, published plugins, and artifact directory are optional.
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
  fun macSit(export: Map<*, *>, suffix: String): BazelMacSit? = optional(export, "macSit$suffix")?.let {
    BazelMacSit(file = resolve(it), notarizationLog = optional(export, "macNotarizationLog$suffix")?.let(resolve))
  }
  val exports = SUPPORTED_DISTRIBUTIONS.mapNotNull { (os, arch, libc) ->
    val platform = bazelDistPlatform(os, arch)
    val export = exportsByPlatform.remove(platform) ?: return@mapNotNull null
    val owner = "The export of $platform"
    BazelDistExport(
      os = os,
      arch = arch,
      libc = libc,
      content = resolve(required(export, "content", owner)),
      jarChecksums = resolve(required(export, "jarChecksums", owner)),
      libraryMetadata = resolve(required(export, "libraryMetadata", owner)),
      productInfo = resolve(required(export, "productInfo", owner)),
      productInfoWithoutRuntime = resolve(required(export, "productInfoWithoutRuntime", owner)),
      linuxArchive = if (os == OsFamily.LINUX) resolve(required(export, "linuxArchive", owner)) else null,
      snaps = (export.get("snaps") as? Map<*, *>).orEmpty().entries.associate { (name, path) -> name as String to resolve(path as String) },
      windowsZip = optional(export, "windowsZip")?.let(resolve),
      windowsZipWithoutRuntime = optional(export, "windowsZipWithoutRuntime")?.let(resolve),
      windowsExe = optional(export, "windowsExe")?.let(resolve),
      windowsUninstaller = optional(export, "windowsUninstaller")?.let(resolve),
      macZip = optional(export, "macZip")?.let(resolve),
      macZipWithoutRuntime = optional(export, "macZipWithoutRuntime")?.let(resolve),
      macSit = macSit(export, suffix = ""),
      macSitWithoutRuntime = macSit(export, suffix = "WithoutRuntime"),
      runtimeChecksums = optional(export, "runtimeChecksums")?.let(resolve),
    )
  }
  check(exportsByPlatform.isEmpty()) { "The platforms ${exportsByPlatform.keys} of $manifest are not supported" }

  return BazelDistInstallerInputs(
    exports = exports,
    crossPlatformZip = optional(root, "crossPlatformZip")?.let(resolve),
    artifacts = optional(root, "artifacts")?.let(resolve),
    publishedPlugins = optional(root, "publishedPlugins")?.let(resolve),
    skippedSteps = (root.get("skippedSteps") as? List<*>).orEmpty().map { it as String },
  )
}

/**
 * One prepared platform input: [virtualHome] is a synthetic path that stands for the home of the distribution, and [content] maps each jar of the platform to its modules and libraries.
 */
private class PreparedExport(
  @JvmField val export: BazelDistExport,
  @JvmField val virtualHome: Path,
  @JvmField val content: BazelDistContent,
) {
  val os: OsFamily
    get() = export.os
  val arch: JvmArchitecture
    get() = export.arch

  override fun toString(): String = bazelDistPlatform(os, arch)
}

/**
 * Publishes the installers of the product from the pre-built Bazel installer inputs [inputs].
 *
 * Bazel builds all platform archives, Windows NSIS installers, cross-platform portable zip, jar checksums, and runs all
 * validations (junk files, class files, native signatures) directly from zero-copy `resolved-layout.json` manifests.
 * It also signs and notarizes the macOS `.sit` archives.
 * This entry point runs only the thin agent publishing steps: macOS `.dmg`, GPG signing and
 * checksums, SBOM emission, optional sources/Maven artifacts, and TeamCity artifact notifications.
 */
@ApiStatus.Internal
fun buildDistributionsFromBazelDist(
  context: BuildContext,
  inputs: BazelDistInstallerInputs = readBazelDistInstallerInputs(),
): Unit = block("build distributions from Bazel dist") {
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
        fork("publish cross-platform distribution") {
          context.executeStep(spanBuilder("publish cross-platform distribution"), BuildOptions.CROSS_PLATFORM_DISTRIBUTION_STEP) {
            val sourceZip = checkNotNull(inputs.crossPlatformZip) {
              "Cross-platform distribution is enabled, and Bazel supplied no crossPlatformZip in the inputs manifest"
            }
            val zipFileName = context.productProperties.getCrossPlatformZipFileName(context.applicationInfo, context.buildNumber)
            val targetFile = context.paths.artifactDir.resolve(zipFileName)
            Files.createDirectories(targetFile.parent)
            Files.copy(sourceZip, targetFile, StandardCopyOption.REPLACE_EXISTING)
            validateProductJson(targetFile, pathInArchive = "", context)
            context.notifyArtifactBuilt(targetFile)
          }
        }
      }
      else {
        Span.current().addEvent("skip publishing cross-platform distribution because some OS/arch-specific distributions were skipped")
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
 * required to publish a cross-platform portable distribution.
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
 * Checks that Bazel prepared [inputs] for the platforms of [isRequested], for the steps that [stepsToSkip] does not name, and with the
 * snap packages [snaps] of each Linux platform.
 *
 * Bazel takes the choice from the flags of `community/build/installer_selection.bzl`, and the build scripts take it from [BuildOptions].
 * Without the check, a build silently makes installers that it does not publish, or publishes installers without a part.
 * A step that only the build scripts skip is no error.
 */
internal fun checkBazelInstallerSelection(
  inputs: BazelDistInstallerInputs,
  isRequested: (OsFamily, JvmArchitecture) -> Boolean,
  stepsToSkip: Set<String>,
  snaps: Set<String>,
) {
  val unrequested = inputs.exports.filterNot { isRequested(it.os, it.arch) }
  check(unrequested.isEmpty()) {
    "Bazel built the installers of ${unrequested.joinToString { bazelDistPlatform(it.os, it.arch) }}, and the build does not publish them. " +
    "Give Bazel the same choice: --@community//build:installer_target_os for '${BuildOptions.TARGET_OS_PROPERTY}', " +
    "and --@community//build:installer_target_arch for '${BuildOptions.TARGET_ARCH_PROPERTY}'"
  }
  val missingSteps = inputs.skippedSteps - stepsToSkip
  check(missingSteps.isEmpty()) {
    "Bazel skipped the steps $missingSteps by --@community//build:installer_skip_steps, and the build scripts run them. " +
    "Name them in '${BuildOptions.BUILD_STEPS_TO_SKIP_PROPERTY}' too"
  }
  for (export in inputs.exports) {
    check(export.os != OsFamily.LINUX || export.snaps.keys == snaps) {
      "Bazel built the snap packages ${export.snaps.keys} of ${bazelDistPlatform(export.os, export.arch)}, and the build publishes $snaps. " +
      "Give Bazel the same choice: --@community//build:installer_snaps for '${BuildOptions.UNIX_SNAPS_PROPERTY}'. " +
      "If the names differ, run the plan generator"
    }
  }
}

/**
 * Loads the runtime content manifest of each platform without staging any `.dist` directory.
 */
private fun prepareExports(inputs: BazelDistInstallerInputs, context: BuildContext): List<PreparedExport> {
  checkBazelInstallerSelection(
    inputs = inputs,
    isRequested = context::shouldBuildDistributionForOS,
    stepsToSkip = context.options.buildStepsToSkip,
    snaps = if (context.options.buildUnixSnaps) context.linuxDistributionCustomizer?.snaps.orEmpty().mapTo(LinkedHashSet()) { it.name } else emptySet(),
  )
  val exports = inputs.exports
  val missing = supportedAndRequestedDistributions(context)
    .filter { (os, arch) -> context.shouldBuildDistributionForOS(os, arch) && exports.none { it.os == os && it.arch == arch } }
  check(missing.isEmpty()) {
    "The build targets ${missing.joinToString { bazelDistPlatform(it.os, it.arch) }}, and no Bazel distribution export is given for it"
  }

  return exports.map { export ->
    PreparedExport(
      export = export,
      virtualHome = Path.of("bazel-dist-home", bazelDistPlatform(export.os, export.arch)),
      content = readBazelDistContent(export.content),
    )
  }
}

/**
 * Copies the artifact directory of Bazel [artifacts] into the artifact directory of the build: the built-in modules of the
 * Bazel run of `listBundledPlugins`, the third-party table, and the artifacts of the ZKM runs of Bazel. The files have their
 * artifact names already, see `ide_installer_declarations` of `community/build/ide_installer_declarations.bzl`. Only the third-party table takes the base
 * artifact name here, because the name can depend on the build.
 */
private fun publishBazelArtifacts(context: BuildContext, artifacts: Path?) {
  if (artifacts == null) {
    Span.current().addEvent("no Bazel artifacts to publish")
    return
  }
  val artifactDir = context.paths.artifactDir
  for (file in copyDir(sourceDir = artifacts, targetDir = artifactDir, overwrite = true)) {
    if (file.parent != artifactDir) {
      continue
    }
    if (file.name.startsWith("third-party-libraries.")) {
      val target = artifactDir.resolve("${context.productProperties.getBaseArtifactName(context)}-${file.name}")
      context.notifyArtifactBuilt(Files.move(file, target, StandardCopyOption.REPLACE_EXISTING))
    }
    else {
      context.notifyArtifactBuilt(file)
    }
  }
}

/**
 * Copies the published plugins of Bazel into [BuildContext.nonBundledPlugins]. Bazel writes them with `dist plugin-repository`
 * from the pools of the installer plugin index, see `ide_published_plugins` of `build/ide_published_plugins.bzl`. The layout is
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
 * Publishes the pre-built Bazel artifacts of each platform and runs agent-bound OS steps (macOS `.dmg`,
 * GPG signing/checksums, repair utility manifests).
 */
private fun buildArtifactsFromExports(context: BuildContext, exports: List<PreparedExport>): List<DistributionForOsTaskResult> {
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
          when (builder) {
            is LinuxDistributionBuilder -> {
              val archive = checkNotNull(prepared.export.linuxArchive) { "The Linux export $prepared has no archive" }
              builder.publishBazelArchive(
                archive = archive,
                productInfo = prepared.export.productInfo,
                arch = prepared.arch,
                snaps = prepared.export.snaps,
              )
            }
            is MacDistributionBuilder -> {
              builder.publishBazelArchives(prepared.export)
            }
            is WindowsDistributionBuilder -> {
              val winZip = checkNotNull(prepared.export.windowsZip) { "The Windows export $prepared has no windowsZip" }
              builder.publishBazelArtifacts(
                productInfo = prepared.export.productInfo,
                productInfoWithoutRuntime = prepared.export.productInfoWithoutRuntime,
                arch = prepared.arch,
                bazelZip = winZip,
                bazelZipWithoutRuntime = prepared.export.windowsZipWithoutRuntime,
                bazelExe = prepared.export.windowsExe,
                bazelUninstaller = prepared.export.windowsUninstaller,
              )
            }
            else -> error("Unsupported OS distribution builder for Bazel dist: ${builder::class.java.name}")
          }
          DistributionForOsTaskResult(builder = builder, arch = prepared.arch, libc = prepared.export.libc, outDir = prepared.virtualHome)
        }
      }
    }
    // `executeStep` joins its task scope, so the step returns the tasks
    tasks
  }?.map { it.get() } ?: emptyList()
}

/**
 * Writes the software bill of materials of each export of [exports] that has a distribution in [distributions].
 * Reads no `.dist` tree, no JPS model and no `bazel-targets.json`.
 */
private fun generateSoftwareBillOfMaterials(context: BuildContext, exports: List<PreparedExport>, distributions: List<DistributionForOsTaskResult>) {
  if (distributions.isEmpty()) {
    Span.current().addEvent("skip the software bill of materials: the build writes no distribution")
    return
  }
  val documents = distributions.flatMap { distribution ->
    val export = exports.single { it.os == distribution.builder.targetOs && it.arch == distribution.arch }.export
    val inputs = SbomInputs(
      libraryMetadata = export.libraryMetadata,
      content = export.content,
      jarChecksums = export.jarChecksums,
      runtimeChecksums = export.runtimeChecksums,
    )
    writeSoftwareBillOfMaterials(distribution = distribution, inputs = inputs, context = context)
  }
  checkNtiaConformance(documents, context)
}
