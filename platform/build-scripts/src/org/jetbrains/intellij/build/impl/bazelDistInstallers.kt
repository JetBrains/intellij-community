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
import org.jetbrains.intellij.build.ModuleOutputProvider
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.executeStep
import org.jetbrains.intellij.build.getLibraryFileName
import org.jetbrains.intellij.build.getLibraryRoots
import org.jetbrains.intellij.build.impl.plugins.validatePublishedPlugin
import org.jetbrains.intellij.build.impl.productInfo.validateProductJson
import org.jetbrains.intellij.build.impl.projectStructureMapping.DistributionFileEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.LibraryFileEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.ModuleLibraryFileEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.ModuleOutputEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.ProjectLibraryEntry
import org.jetbrains.intellij.build.impl.sbom.SoftwareBillOfMaterialsImpl
import org.jetbrains.intellij.build.io.copyDir
import org.jetbrains.intellij.build.telemetry.TraceManager.spanBuilder
import org.jetbrains.intellij.build.telemetry.block
import org.jetbrains.intellij.build.telemetry.use
import org.jetbrains.jps.model.JpsProject
import org.jetbrains.jps.model.java.JpsJavaClasspathKind
import org.jetbrains.jps.model.java.JpsJavaExtensionService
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

/**
 * The Bazel installer outputs of one platform.
 *
 * [content] is the runtime module repository layout, see [readBazelDistContent]. [jarChecksums] is the precomputed
 * SHA-256/SHA-1 table of the jars in [content], written by `dist-installer jar-checksums` directly from
 * `resolved-layout.json`. [productInfo] and [productInfoWithoutRuntime] are `product-info.json` with and without the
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
 * [crossPlatformZip] is the Bazel-built cross-platform portable `.zip`, or `null` when the product builds none.
 * [publishedPlugins] is the output directory of `ide_published_plugins` of `build/ide_installers.bzl`, or `null` when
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
 * Each entry of `exports` names a platform of [SUPPORTED_DISTRIBUTIONS], its content, jar checksums, `product-info.json`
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
      productInfo = resolve(required(export, "productInfo", owner)),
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
    crossPlatformZip = optional(root, "crossPlatformZip")?.let(resolve),
    artifacts = optional(root, "artifacts")?.let(resolve),
    publishedPlugins = optional(root, "publishedPlugins")?.let(resolve),
    skippedSteps = (root.get("skippedSteps") as? List<*>).orEmpty().map { it as String },
  )
}

/**
 * One prepared platform input: [virtualHome] is a synthetic path used to key jar entries in [SoftwareBillOfMaterialsImpl],
 * and [content] maps each jar of the platform to its modules and libraries.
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
 * This entry point runs only the thin agent publishing steps: macOS `.dmg`/notarization, Linux Snap, GPG signing and
 * checksums, SBOM emission, optional sources/Maven artifacts, and TeamCity artifact notifications.
 */
@ApiStatus.Internal
fun buildDistributionsFromBazelDist(
  context: BuildContext,
  inputs: BazelDistInstallerInputs = readBazelDistInstallerInputs(),
): Unit = block("build distributions from Bazel dist") {
  check(context.productProperties.excludedRuntimePaths.isEmpty()) {
    "A Bazel distribution keeps every runtime file, and the product excludes ${context.productProperties.excludedRuntimePaths}"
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
 * Checks that Bazel prepared [inputs] for the platforms of [isRequested] and for the steps that [stepsToSkip] does not name.
 *
 * Bazel takes the choice from the flags of `build/installer_selection.bzl`, and the build scripts take it from [BuildOptions].
 * Without the check, a build silently makes installers that it does not publish, or publishes installers without a part.
 * A step that only the build scripts skip is no error.
 */
internal fun checkBazelInstallerSelection(
  inputs: BazelDistInstallerInputs,
  isRequested: (OsFamily, JvmArchitecture) -> Boolean,
  stepsToSkip: Set<String>,
) {
  val unrequested = inputs.exports.filterNot { isRequested(it.os, it.arch) }
  check(unrequested.isEmpty()) {
    "Bazel built the installers of ${unrequested.joinToString { bazelDistPlatform(it.os, it.arch) }}, and the build does not publish them. " +
    "Give Bazel the same choice: --//build:installer_target_os for '${BuildOptions.TARGET_OS_PROPERTY}', " +
    "and --//build:installer_target_arch for '${BuildOptions.TARGET_ARCH_PROPERTY}'"
  }
  val missingSteps = inputs.skippedSteps - stepsToSkip
  check(missingSteps.isEmpty()) {
    "Bazel skipped the steps $missingSteps by --//build:installer_skip_steps, and the build scripts run them. " +
    "Name them in '${BuildOptions.BUILD_STEPS_TO_SKIP_PROPERTY}' too"
  }
}

/**
 * Loads the runtime content manifest of each platform without staging any `.dist` directory.
 */
private fun prepareExports(inputs: BazelDistInstallerInputs, context: BuildContext): List<PreparedExport> {
  checkBazelInstallerSelection(inputs = inputs, isRequested = context::shouldBuildDistributionForOS, stepsToSkip = context.options.buildStepsToSkip)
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
 * Publishes the pre-built Bazel artifacts of each platform and runs agent-bound OS steps (macOS `.dmg`/notarization,
 * Linux Snap, GPG signing/checksums, repair utility manifests).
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
              builder.publishBazelArchive(archive = archive, productInfo = prepared.export.productInfo, arch = prepared.arch)
            }
            is MacDistributionBuilder -> {
              builder.publishBazelZip(
                bazelMacZip = prepared.export.macZip,
                bazelMacZipWithoutRuntime = prepared.export.macZipWithoutRuntime,
                productInfo = prepared.export.productInfo,
                productInfoWithoutRuntime = prepared.export.productInfoWithoutRuntime,
                arch = prepared.arch,
              )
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
 * Writes the software bill of materials of each export of [exports] that has a distribution in [distributions], using
 * Bazel-precomputed jar checksums (`jar-checksums.json`) and runtime archive checksums (`archive-checksums.json`).
 * Reads no `.dist` tree and loads no `bazel-targets.json`.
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
    val jarChecksums = readJarChecksums(prepared.export.jarChecksums)
    SoftwareBillOfMaterialsImpl(
      context = context,
      distributions = exportDistributions,
      distributionFiles = contentFileEntries(prepared, context),
      runtimeArchiveChecksums = runtimeArchiveChecksums,
      precomputedJarChecksums = jarChecksums,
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
 * Reads the precomputed jar SHA-256 and SHA-1 checksums written by `dist-installer jar-checksums` (`jar-checksums.json`).
 */
internal fun readJarChecksums(file: Path): Map<String, SoftwareBillOfMaterialsImpl.JarChecksums> {
  val root = JSON.std.mapFrom(Files.readString(file))
  val version = (root["version"] as? Number)?.toInt()
  check(version == 1) { "Unsupported jar checksums version '$version' in $file" }
  val jars = root["jars"] as? Map<*, *> ?: error("The 'jars' field of $file is missing or not an object")
  val result = LinkedHashMap<String, SoftwareBillOfMaterialsImpl.JarChecksums>(jars.size)
  for ((rawPath, rawEntry) in jars) {
    val jarPath = rawPath as? String ?: error("Non-string jar path '$rawPath' in $file")
    val entry = rawEntry as? Map<*, *> ?: error("Invalid checksum entry for '$jarPath' in $file")
    val sha256 = (entry["sha256"] as? String)?.lowercase() ?: error("Missing 'sha256' for '$jarPath' in $file")
    val sha1 = (entry["sha1"] as? String)?.lowercase() ?: error("Missing 'sha1' for '$jarPath' in $file")
    check(sha256.length == 64 && sha256.all { it in '0'..'9' || it in 'a'..'f' }) {
      "Invalid SHA-256 '$sha256' for '$jarPath' in $file"
    }
    check(sha1.length == 40 && sha1.all { it in '0'..'9' || it in 'a'..'f' }) {
      "Invalid SHA-1 '$sha1' for '$jarPath' in $file"
    }
    result[jarPath] = SoftwareBillOfMaterialsImpl.JarChecksums(sha256sum = sha256, sha1sum = sha1)
  }
  return result
}

private class ResolvedJpsLibrary(
  @JvmField val kind: BazelDistContentEntry.Kind,
  @JvmField val ownerName: String,
  @JvmField val library: JpsLibrary,
  @JvmField val file: Path,
)

private fun normalizeLibraryLookupKey(name: String): String {
  val sb = StringBuilder(name.length)
  for (ch in name) {
    sb.append(if (ch.isLetterOrDigit()) ch.lowercaseChar() else '-')
  }
  return sb.toString()
}

/**
 * The entries of the content of [prepared], in the form that [SoftwareBillOfMaterialsImpl] reads: a [ModuleOutputEntry] for
 * each module of a jar, and a [LibraryFileEntry] for each library file of a jar.
 *
 * Resolves library entries directly against the JPS production runtime libraries of the included modules without loading
 * `bazel-targets.json` or inspecting `.dist` directories on disk.
 */
private fun contentFileEntries(prepared: PreparedExport, context: BuildContext): List<DistributionFileEntry> {
  return resolveContentFileEntries(
    content = prepared.content,
    virtualHome = prepared.virtualHome,
    project = context.project,
    outputProvider = context.outputProvider,
  )
}

internal fun resolveContentFileEntries(
  content: BazelDistContent,
  virtualHome: Path,
  project: JpsProject,
  outputProvider: ModuleOutputProvider,
): List<DistributionFileEntry> {
  val result = ArrayList<DistributionFileEntry>()
  val seenFiles = HashSet<List<String?>>()
  val entries = content.plugins.flatMap { it.entries }.toList()
  val jarModules = entries.filter { it.kind == BazelDistContentEntry.Kind.MODULE }.groupBy({ it.path }, { it.name })
  val usedModuleNames = entries.asSequence()
    .filter { it.kind == BazelDistContentEntry.Kind.MODULE || it.kind == BazelDistContentEntry.Kind.MODULE_LIBRARY }
    .mapTo(HashSet()) { it.name }

  val projectLibraryList = project.libraryCollection.libraries.sortedBy { it.name }
  val projectLibrariesSet = projectLibraryList.toHashSet()
  val projectLibrariesByExactName = projectLibraryList.associateBy { it.name }
  val projectLibrariesByNormalizedName = HashMap<String, MutableList<JpsLibrary>>()
  for (library in projectLibraryList) {
    projectLibrariesByNormalizedName.computeIfAbsent(normalizeLibraryLookupKey(library.name)) { ArrayList() }.add(library)
  }

  val rootsCache = HashMap<JpsLibrary, List<Path>>()
  fun rootsOf(library: JpsLibrary): List<Path> = rootsCache.computeIfAbsent(library) { getLibraryRoots(it, outputProvider) }

  val byFileName = HashMap<String, MutableList<ResolvedJpsLibrary>>()
  val indexedKeys = HashSet<Pair<JpsLibrary, String?>>()
  fun indexLibrary(library: JpsLibrary, ownerModuleName: String?) {
    if (!indexedKeys.add(library to ownerModuleName)) {
      return
    }
    val kind = if (ownerModuleName == null) BazelDistContentEntry.Kind.PROJECT_LIBRARY else BazelDistContentEntry.Kind.MODULE_LIBRARY
    val ownerName = ownerModuleName ?: library.name
    for (root in rootsOf(library)) {
      byFileName.computeIfAbsent(root.fileName.toString()) { ArrayList() }
        .add(ResolvedJpsLibrary(kind = kind, ownerName = ownerName, library = library, file = root))
    }
  }

  for (library in projectLibraryList) {
    indexLibrary(library, null)
  }

  val modulesByName = project.modules.associateBy { it.name }
  val moduleOwnLibraries = HashMap<String, List<JpsLibrary>>()
  val moduleRuntimeLibraries = HashMap<String, List<JpsLibrary>>()
  for (moduleName in usedModuleNames.sorted()) {
    val module = modulesByName[moduleName] ?: continue
    val ownLibs = module.libraryCollection.libraries.sortedBy { it.name }
    moduleOwnLibraries[moduleName] = ownLibs
    for (library in ownLibs) {
      indexLibrary(library, moduleName)
    }
    val runtimeLibs = JpsJavaExtensionService.dependencies(module)
      .includedIn(JpsJavaClasspathKind.PRODUCTION_RUNTIME)
      .libraries
      .sortedBy { it.name }
    moduleRuntimeLibraries[moduleName] = runtimeLibs
    for (library in runtimeLibs) {
      val ownerModule = if (library in projectLibrariesSet) null else moduleName
      indexLibrary(library, ownerModule)
    }
  }

  for (list in byFileName.values) {
    list.sortWith(compareBy<ResolvedJpsLibrary>({ it.kind.id }, { it.ownerName }, { it.library.name }))
  }

  fun findProjectLibrariesByName(entryName: String): List<JpsLibrary> {
    val stripped = entryName.removePrefix("lib.")
    projectLibrariesByExactName[entryName]?.let { return listOf(it) }
    projectLibrariesByExactName[stripped]?.let { return listOf(it) }
    return projectLibrariesByNormalizedName[normalizeLibraryLookupKey(stripped)].orEmpty()
  }

  fun resolveEntry(entry: BazelDistContentEntry): List<ResolvedJpsLibrary> {
    val fileName = entry.libraryFile
    when (entry.kind) {
      BazelDistContentEntry.Kind.PROJECT_LIBRARY -> {
        val byName = findProjectLibrariesByName(entry.name)
        if (byName.isNotEmpty()) {
          if (fileName == null) {
            return byName.flatMap { lib ->
              rootsOf(lib).map { root ->
                ResolvedJpsLibrary(BazelDistContentEntry.Kind.PROJECT_LIBRARY, lib.name, lib, root)
              }
            }
          }
          val matchedByFile = byName.flatMap { lib ->
            rootsOf(lib).filter { it.fileName.toString() == fileName }.map { root ->
              ResolvedJpsLibrary(BazelDistContentEntry.Kind.PROJECT_LIBRARY, lib.name, lib, root)
            }
          }
          if (matchedByFile.isNotEmpty()) {
            return listOf(matchedByFile.first())
          }
        }
        if (fileName != null) {
          val candidates = byFileName[fileName].orEmpty()
          val picked = candidates.firstOrNull { it.kind == BazelDistContentEntry.Kind.PROJECT_LIBRARY }
            ?: candidates.firstOrNull()
          if (picked != null) {
            return listOf(picked)
          }
        }
        if (byName.isNotEmpty() && fileName == null) {
          return emptyList()
        }
        error("Cannot resolve project library '${entry.name}' (file='$fileName', label='${entry.label}') of '${entry.path}' in JPS project")
      }
      BazelDistContentEntry.Kind.MODULE_LIBRARY -> {
        val ownLibs = moduleOwnLibraries[entry.name].orEmpty()
        val runtimeLibs = moduleRuntimeLibraries[entry.name].orEmpty()
        if (fileName == null) {
          if (ownLibs.isNotEmpty()) {
            return ownLibs.flatMap { lib ->
              rootsOf(lib).map { root ->
                ResolvedJpsLibrary(BazelDistContentEntry.Kind.MODULE_LIBRARY, entry.name, lib, root)
              }
            }
          }
          if (modulesByName[entry.name] != null) {
            return emptyList()
          }
          error("Cannot resolve module library of module '${entry.name}' (file='null', label='${entry.label}') of '${entry.path}' in JPS project")
        }
        for (lib in ownLibs) {
          val root = rootsOf(lib).firstOrNull { it.fileName.toString() == fileName }
          if (root != null) {
            return listOf(ResolvedJpsLibrary(BazelDistContentEntry.Kind.MODULE_LIBRARY, entry.name, lib, root))
          }
        }
        for (lib in runtimeLibs) {
          val root = rootsOf(lib).firstOrNull { it.fileName.toString() == fileName }
          if (root != null) {
            val isProject = lib in projectLibrariesSet
            val kind = if (isProject) BazelDistContentEntry.Kind.PROJECT_LIBRARY else BazelDistContentEntry.Kind.MODULE_LIBRARY
            val ownerName = if (isProject) lib.name else entry.name
            return listOf(ResolvedJpsLibrary(kind, ownerName, lib, root))
          }
        }
        val candidates = byFileName[fileName].orEmpty()
        val modulesInJar = jarModules[entry.path].orEmpty()
        val picked = candidates.firstOrNull { it.kind == BazelDistContentEntry.Kind.MODULE_LIBRARY && it.ownerName == entry.name }
          ?: candidates.firstOrNull { it.kind == BazelDistContentEntry.Kind.MODULE_LIBRARY && it.ownerName in modulesInJar }
          ?: candidates.firstOrNull { it.kind == BazelDistContentEntry.Kind.PROJECT_LIBRARY }
          ?: candidates.firstOrNull()
        if (picked != null) {
          return listOf(picked)
        }
        error("Cannot resolve module library of module '${entry.name}' (file='$fileName', label='${entry.label}') of '${entry.path}' in JPS project")
      }
      BazelDistContentEntry.Kind.MODULE -> error("unreachable")
    }
  }

  for (entry in entries) {
    val path = virtualHome.resolve(entry.path)
    val relativeOutputFile = entry.path.substringAfterLast('/')
    if (entry.kind == BazelDistContentEntry.Kind.MODULE) {
      val owner = ModuleItem(moduleName = entry.name, relativeOutputFile = relativeOutputFile, reason = null)
      result.add(ModuleOutputEntry(path = path, owner = owner, size = 0, hash = 0, relativeOutputFile = relativeOutputFile))
      continue
    }

    for (resolved in resolveEntry(entry)) {
      if (!seenFiles.add(listOf(entry.path, resolved.kind.id, resolved.ownerName, resolved.file.fileName.toString()))) {
        continue
      }
      when (resolved.kind) {
        BazelDistContentEntry.Kind.PROJECT_LIBRARY -> {
          val data = ProjectLibraryData(libraryName = resolved.ownerName, reason = null, owner = null)
          result.add(ProjectLibraryEntry(
            path = path,
            data = data,
            libraryFile = resolved.file,
            canonicalLibraryPath = null,
            hash = 0,
            size = 0,
            relativeOutputFile = relativeOutputFile,
          ))
        }
        BazelDistContentEntry.Kind.MODULE_LIBRARY -> {
          result.add(ModuleLibraryFileEntry(
            path = path,
            moduleName = resolved.ownerName,
            libraryName = getLibraryFileName(resolved.library),
            libraryFile = resolved.file,
            canonicalLibraryPath = null,
            size = 0,
            hash = 0,
            relativeOutputFile = relativeOutputFile,
            owner = null,
          ))
        }
        BazelDistContentEntry.Kind.MODULE -> error("unreachable")
      }
    }
  }
  return result
}
