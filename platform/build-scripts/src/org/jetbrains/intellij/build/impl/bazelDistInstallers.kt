// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import com.intellij.openapi.util.io.NioFiles
import com.intellij.platform.bazel.runfiles.BazelRunfiles
import com.intellij.platform.buildScripts.concurrency.taskScope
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
import org.jetbrains.intellij.build.impl.plugins.reportPublishedPluginProblems
import org.jetbrains.intellij.build.impl.productInfo.validateProductJson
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
 * [content] is the runtime module repository layout, see [readBazelDistContent]. [productInfo] and [productInfoWithoutRuntime]
 * are `product-info.json` with and without the bundled runtime. The remaining fields are the installers of the platform.
 */
@ApiStatus.Internal
class BazelDistExport(
  @JvmField val os: OsFamily,
  @JvmField val arch: JvmArchitecture,
  @JvmField val libc: LibcImpl,
  @JvmField val content: Path,
  @JvmField val productInfo: Path,
  @JvmField val productInfoWithoutRuntime: Path,
  @JvmField val linuxArchive: BazelInstaller? = null,
  /** Each snap package by its name, see `ide_linux_snap` of `community/build/ide_linux_snap_rules.bzl`. */
  @JvmField val snaps: Map<String, BazelInstaller> = emptyMap(),
  @JvmField val windowsZip: BazelInstaller? = null,
  @JvmField val windowsZipWithoutRuntime: BazelInstaller? = null,
  @JvmField val windowsExe: BazelInstaller? = null,
  @JvmField val windowsUninstaller: Path? = null,
  @JvmField val macArchive: BazelMacArchive? = null,
  @JvmField val macArchiveWithoutRuntime: BazelMacArchive? = null,
)

/**
 * An installer of Bazel with the files that the build publishes beside it, see `published_file` of
 * `community/build/ide_published_file_rules.bzl`.
 *
 * [checksums] is the JSON file with the published name. [sha256] and [sha512] are ready for the publication.
 * [sha256Signature] and [sha512Signature] are their GPG signatures, or `null` when Bazel signed none. [sbom] is the
 * software bill of materials, or `null` when Bazel wrote none.
 */
@ApiStatus.Internal
class BazelInstaller(
  @JvmField val file: Path,
  @JvmField val checksums: Path,
  @JvmField val sha256: Path,
  @JvmField val sha512: Path,
  @JvmField val sbom: Path?,
  @JvmField val sha256Signature: Path? = null,
  @JvmField val sha512Signature: Path? = null,
)

/** Checks that Bazel gives [installer] the name of [target]. */
internal fun checkBazelInstallerName(installer: BazelInstaller, target: Path) {
  val name = JSON.std.mapFrom(Files.readString(installer.checksums)).get("archiveName")
  check(name == target.name) {
    "Bazel names the installer ${installer.file} '$name', and the build scripts name it '${target.name}'. " +
    "Bazel takes the name from the plan of the product and from the flags --ide_build_number, --ide_eap and " +
    "--@community//build:installer_checked. Give both the same choice, and run the plan generator"
  }
}

/**
 * A macOS archive of Bazel: the signed `.sit` of `ide_mac_sit` of `community/build/ide_mac_archive_rules.bzl`, or the unsigned `.zip`.
 *
 * [notarySubmission] is the `submit` output of `notary-client`, or `null` when Bazel did not send the archive to Apple. [dmgSbom] is the directory of `dmg_sbom` of
 * `community/build/ide_published_file_rules.bzl`, or `null` when the build has no software bill of materials or no `.dmg`.
 */
@ApiStatus.Internal
class BazelMacArchive(@JvmField val installer: BazelInstaller, @JvmField val notarySubmission: Path?, @JvmField val dmgSbom: Path?) {
  val isSigned: Boolean
    get() = installer.file.name.endsWith(".sit")
}

/**
 * The inputs of [buildDistributionsFromBazelDist].
 *
 * [crossPlatformZip] is the Bazel-built cross-platform portable `.zip`, or `null` when the product builds none.
 * [publishedPlugins] is the output directory of `ide_published_plugins` of `build/ide_published_plugins.bzl`, or `null` when
 * the build publishes no plugin. [publishedPluginProblems] is the output of `published_plugin_problems`, or `null` when Bazel
 * did not validate the plugins. [artifacts] is the artifact directory of Bazel, or `null`: the files that the build
 * publishes beside the installers, with their artifact names. [skippedSteps] are the build steps that Bazel left out, see
 * [checkBazelInstallerSelection]. [notaryClient] is the `notary-client` for Linux, or `null` when Bazel sent no archive to Apple.
 */
@ApiStatus.Internal
class BazelDistInstallerInputs(
  @JvmField val exports: List<BazelDistExport>,
  @JvmField val crossPlatformZip: Path? = null,
  @JvmField val artifacts: Path? = null,
  @JvmField val publishedPlugins: Path? = null,
  @JvmField val publishedPluginProblems: Path? = null,
  @JvmField val skippedSteps: List<String> = emptyList(),
  @JvmField val notaryClient: Path? = null,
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
 * Each entry of `exports` names a platform of [SUPPORTED_DISTRIBUTIONS], its content, `product-info.json` (with and without
 * runtime), and its installers. The cross-platform zip, published plugins, and artifact directory are optional.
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
  fun readInstaller(entry: Map<*, *>, owner: String): BazelInstaller = BazelInstaller(
    file = resolve(required(entry, "file", owner)),
    checksums = resolve(required(entry, "checksums", owner)),
    sha256 = resolve(required(entry, "sha256", owner)),
    sha512 = resolve(required(entry, "sha512", owner)),
    sbom = optional(entry, "sbom")?.let(resolve),
    sha256Signature = optional(entry, "sha256Signature")?.let(resolve),
    sha512Signature = optional(entry, "sha512Signature")?.let(resolve),
  )
  fun installer(export: Map<*, *>, key: String): BazelInstaller? = (export.get(key) as Map<*, *>?)?.let { readInstaller(it, "The installer '$key'") }
  fun macArchive(export: Map<*, *>, suffix: String): BazelMacArchive? = installer(export, "macArchive$suffix")?.let {
    BazelMacArchive(
      installer = it,
      notarySubmission = optional(export, "macNotarizationSubmission$suffix")?.let(resolve),
      dmgSbom = optional(export, "macDmgSbom$suffix")?.let(resolve),
    )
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
      productInfo = resolve(required(export, "productInfo", owner)),
      productInfoWithoutRuntime = resolve(required(export, "productInfoWithoutRuntime", owner)),
      linuxArchive = installer(export, "linuxArchive").also {
        check(os != OsFamily.LINUX || it != null) { "$owner of $manifest has no 'linuxArchive'" }
      },
      snaps = (export.get("snaps") as? Map<*, *>).orEmpty().entries.associate { (name, entry) ->
        name as String to readInstaller(entry as Map<*, *>, "The snap '$name'")
      },
      windowsZip = installer(export, "windowsZip"),
      windowsZipWithoutRuntime = installer(export, "windowsZipWithoutRuntime"),
      windowsExe = installer(export, "windowsExe"),
      windowsUninstaller = optional(export, "windowsUninstaller")?.let(resolve),
      macArchive = macArchive(export, suffix = ""),
      macArchiveWithoutRuntime = macArchive(export, suffix = "WithoutRuntime"),
    )
  }
  check(exportsByPlatform.isEmpty()) { "The platforms ${exportsByPlatform.keys} of $manifest are not supported" }

  return BazelDistInstallerInputs(
    exports = exports,
    crossPlatformZip = optional(root, "crossPlatformZip")?.let(resolve),
    artifacts = optional(root, "artifacts")?.let(resolve),
    publishedPlugins = optional(root, "publishedPlugins")?.let(resolve),
    publishedPluginProblems = optional(root, "publishedPluginProblems")?.let(resolve),
    skippedSteps = (root.get("skippedSteps") as? List<*>).orEmpty().map { it as String },
    notaryClient = optional(root, "notaryClient")?.let(resolve),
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
 * Bazel builds all platform archives, Windows NSIS installers and the cross-platform portable zip, and runs all validations
 * (junk files, class files, native signatures) directly from zero-copy `resolved-layout.json` manifests. It also signs and
 * notarizes the macOS `.sit` archives, and writes the checksums and the software bill of materials of each installer.
 * Bazel signs the checksums with GPG too.
 * This entry point checks the names and runs only the thin agent publishing steps: macOS `.dmg`, the
 * Maven artifacts of a product with `mavenArtifacts`, and TeamCity artifact notifications. Bazel writes the Maven artifacts
 * of a product with `maven_artifacts_attrs` in its `ide_installer_targets`.
 */
@ApiStatus.Internal
fun buildDistributionsFromBazelDist(
  context: BuildContext,
  inputs: BazelDistInstallerInputs = readBazelDistInstallerInputs(),
): Unit = block("build distributions from Bazel dist") {
  prepareDistributionBuild(context)

  val exports = prepareExports(inputs, context)

  publishBazelArtifacts(context = context, artifacts = inputs.artifacts)
  // The build that waits for Apple has no checkout, so it takes the tool from the artifacts.
  inputs.notaryClient?.let { publishForNotarizationBuild(file = it, name = "notary-client", context) }

  buildPublishedPlugins(context = context, inputs = inputs)

  taskScope {
    createMavenArtifactJob(platformLayout = { context.distributionState().platformLayout }, context = context)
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
            linkOrCopy(sourceZip, targetFile)
            validateProductJson(targetFile, pathInArchive = "", context)
            context.notifyArtifactBuilt(targetFile)
          }
        }
      }
      else {
        Span.current().addEvent("skip publishing cross-platform distribution because some OS/arch-specific distributions were skipped")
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
 * artifact name here.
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
    publishPluginRepository(sourceDir = sourceDir, targetDir = context.nonBundledPlugins)

    resolvePublishedPluginZips(repositoryDir = context.nonBundledPlugins, zips = zips)
    if (!context.isStepSkipped(BuildOptions.VALIDATE_PLUGINS_TO_BE_PUBLISHED)) {
      val problems = checkNotNull(inputs.publishedPluginProblems) {
        "Bazel did not validate the published plugins. Name the step '${BuildOptions.VALIDATE_PLUGINS_TO_BE_PUBLISHED}' " +
        "in '${BuildOptions.BUILD_STEPS_TO_SKIP_PROPERTY}' too"
      }
      reportPublishedPluginProblems(file = problems, messages = context.messages)
    }
  }
}

/**
 * Puts the plugin repository [sourceDir] of Bazel at [targetDir]. The archives are links, because they have gigabytes. So no
 * later step can write to an archive in place. The other files are copies.
 */
internal fun publishPluginRepository(sourceDir: Path, targetDir: Path) {
  // the runfiles hold a symbolic link to the directory
  val root = sourceDir.toRealPath()
  val isArchive = { file: Path -> file.name.endsWith(".zip") }
  copyDir(sourceDir = root, targetDir = targetDir, fileFilter = { !isArchive(it) })
  Files.walk(root).use { files ->
    for (file in files.filter { isArchive(it) && Files.isRegularFile(it) }) {
      linkOrCopy(file, targetDir.resolve(root.relativize(file)))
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
 * Publishes the pre-built Bazel artifacts of each platform and builds the macOS `.dmg` on an agent.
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
              builder.publishBazelArtifacts(prepared.export)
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
