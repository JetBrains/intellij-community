// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import com.intellij.util.PathUtilRt
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.intellij.build.SignHomeKinds
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.isDirectory
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

private const val FILE_UNIX_MODE_FLAG = 32768 // 0100000

internal const val executableFileUnixMode: Int = FILE_UNIX_MODE_FLAG or 493 // 0755

/** Returns the unix mode of a zip entry for a regular file with the [permissions] bits, for example `0644`. */
internal fun regularFileUnixMode(permissions: Int): Int = FILE_UNIX_MODE_FLAG or permissions

internal fun assertRelativePathIsCorrectForPackaging(relativeName: String) {
  if (relativeName.isEmpty()) {
    throw IllegalArgumentException("relativeName must not be empty")
  }

  if (relativeName.startsWith('/')) {
    throw IllegalArgumentException("relativeName must not be an absolute path: $relativeName")
  }

  if (relativeName.contains('\\')) {
    throw IllegalArgumentException("relativeName must not contain backslash '\\': $relativeName")
  }

  for (component in relativeName.split('/')) {
    if (!component.all { it.code in 32..127 }) {
      throw IllegalArgumentException("relativeName must contain only ASCII (32 <= c <= 127) chars: $relativeName")
    }

    if (component.endsWith('.')) {
      throw IllegalArgumentException("path component '$component' must not end with dot (.), it fails under Windows: $relativeName")
    }

    if (component.endsWith(' ')) {
      throw IllegalArgumentException("path component '$component' must not end with space, it fails under Windows: $relativeName")
    }

    // Windows is the most restrictive
    if (!PathUtilRt.isValidFileName(component, PathUtilRt.Platform.WINDOWS, true, null)) {
      throw IllegalArgumentException("path component '$component' is not valid for Windows: $relativeName")
    }
  }
}

internal val DEFAULT_DIST_INSTALLER_TIMEOUT: Duration = 30.minutes
internal val NSIS_DIST_INSTALLER_TIMEOUT: Duration = 2.hours

/**
 * Rules of [checkClassFiles] that a caller gives in code, not in rule files: the version rules and the forbidden sub-paths.
 *
 * The form is that of one rule file of `community/build/class-file-rules/`, and `dist-installer check-class-files`
 * documents the keys. A key of [versions] is a path prefix relative to the check root, and its value is the highest Java
 * version of a class file below it. The empty prefix `""` is the default rule. An empty version ignores the classes below
 * the prefix.
 */
@ApiStatus.Internal
@Serializable
class ClassFileRules(
  @JvmField val versions: Map<String, String> = emptyMap(),
  @JvmField val forbiddenSubPaths: List<String> = emptyList(),
  @JvmField val forbiddenSubPathExceptions: List<String> = emptyList(),
) {
  companion object {
    /** Reads one rule file. */
    fun read(file: Path): ClassFileRules = Json.decodeFromString(serializer(), file.readText())
  }
}

/**
 * The failure of [checkClassFiles]. [errors] holds one line per class file problem, and it is empty when the check failed
 * for another reason, such as a rule that matches no class file.
 */
@ApiStatus.Internal
class ClassFileCheckError(message: String, @JvmField val errors: List<String> = emptyList()) : Exception(message)

/**
 * Checks the `.class` files below [root] against [ruleFiles] with `dist-installer check-class-files`. [tool] is the binary
 * of [org.jetbrains.intellij.build.NativeBinaryDownloader.getDistTool].
 *
 * Each rule file must be an absolute path. A build under `bazel run` starts in the runfiles directory, so a relative path
 * names no rule file of the checkout.
 */
@ApiStatus.Internal
fun checkClassFiles(tool: Path, ruleFiles: List<Path>, root: Path) {
  for (file in ruleFiles) {
    if (!file.isAbsolute) {
      throw ClassFileCheckError("the rule file $file is not an absolute path")
    }
  }
  withDistInstallerTempDirectory { directory ->
    runCheck(tool = tool, ruleFiles = ruleFiles, root = root, directory = directory)
  }
}

/**
 * Checks the `.class` files of [root] against [rules] with `dist-installer check-class-files`. [root] is a directory or
 * one jar. A version rule of a jar root applies to the whole jar, so give it only the default rule `""`.
 */
@ApiStatus.Internal
fun checkClassFiles(tool: Path, rules: ClassFileRules, root: Path) {
  withDistInstallerTempDirectory { directory ->
    val ruleFile = directory.resolve("rules.json")
    ruleFile.writeText(Json.encodeToString(ClassFileRules.serializer(), rules))
    val checkRoot = if (root.isDirectory()) {
      root
    }
    else {
      directory.resolve("root").also { Files.copy(root, Files.createDirectory(it).resolve(root.fileName)) }
    }
    runCheck(tool = tool, ruleFiles = listOf(ruleFile), root = checkRoot, directory = directory)
  }
}

private fun runCheck(tool: Path, ruleFiles: List<Path>, root: Path, directory: Path) {
  val arguments = listOf("--dir=$root") + ruleFiles.map { "--rules=$it" }
  val failure = runDistInstaller(tool = tool, command = "check-class-files", arguments = arguments, directory = directory) ?: return
  throw ClassFileCheckError(failure.message, failure.problems)
}

/**
 * Checks [root] and its entries for the junk files `__MACOSX` and `.DS_Store`, in any case, with `dist-installer junk-files`.
 * [tool] is the binary of [org.jetbrains.intellij.build.NativeBinaryDownloader.getDistTool]. The error names each junk file.
 */
@ApiStatus.Internal
fun checkJunkFiles(tool: Path, root: Path) {
  withDistInstallerTempDirectory { directory ->
    val failure = runDistInstaller(tool = tool, command = "junk-files", arguments = listOf("--dir=$root"), directory = directory)
    if (failure != null) {
      throw IllegalStateException(failure.message)
    }
  }
}

/**
 * Signs unsigned macOS binaries inside [library] with `dist-installer sign-native-jar --kinds=mac`.
 * When [overlay] is `true`, [out] receives only the signed entries and an optional [cacheDir] enables disk caching.
 * Otherwise, [out] receives the repacked archive.
 */
@ApiStatus.Internal
fun signNativeJarWithDistInstaller(
  tool: Path,
  library: Path,
  out: Path,
  overlay: Boolean,
  signClient: Path,
  signOptions: Path,
  signCredentials: Path,
  allowUnsigned: Boolean,
  cacheDir: Path? = null,
) {
  require(cacheDir == null || overlay) { "cacheDir is supported only when overlay is true" }
  withDistInstallerTempDirectory { directory ->
    val arguments = buildList {
      add("--library=$library")
      add(if (overlay) "--overlay=$out" else "--out=$out")
      add("--sign-client=$signClient")
      add("--sign-options=$signOptions")
      add("--sign-credentials=$signCredentials")
      add("--kinds=mac")
      if (allowUnsigned) {
        add("--allow-unsigned")
      }
      if (cacheDir != null) {
        add("--cache-dir=$cacheDir")
      }
    }
    runDistInstallerPrimitive(tool = tool, command = "sign-native-jar", arguments = arguments, directory = directory)
  }
}

/**
 * JSON report of `dist-installer sign-home`.
 */
@ApiStatus.Internal
@Serializable
data class SignHomeReport(
  @JvmField val signedLooseFiles: List<String> = emptyList(),
  @JvmField val signedArchiveEntries: List<String> = emptyList(),
  @JvmField val rewrittenArchives: List<String> = emptyList(),
  @JvmField val uniqueCandidates: Int = 0,
  @JvmField val cacheHits: Int = 0,
)

/**
 * Signs unsigned and forced native binaries in place across [directories] with `dist-installer sign-home`.
 */
@ApiStatus.Internal
fun signHomeWithDistInstaller(
  tool: Path,
  directories: List<Path>,
  kinds: SignHomeKinds,
  forcePaths: List<Path> = emptyList(),
  buildDateInSeconds: Long? = null,
  signClient: Path,
  signOptions: Path,
  signCredentials: Path,
  allowUnsigned: Boolean,
  cacheDir: Path? = null,
  timeout: Duration = DEFAULT_DIST_INSTALLER_TIMEOUT,
): SignHomeReport {
  require(directories.isNotEmpty()) { "At least one directory is required" }
  val kindsValue = when (kinds) {
    SignHomeKinds.MAC -> "mac"
    SignHomeKinds.WINDOWS -> "windows"
  }
  return withDistInstallerTempDirectory { directory ->
    val arguments = buildList {
      for (dir in directories) {
        add("--dir=$dir")
      }
      add("--kinds=$kindsValue")
      for (forcePath in forcePaths) {
        add("--force-path=$forcePath")
      }
      if (buildDateInSeconds != null) {
        add("--mtime=$buildDateInSeconds")
      }
      add("--sign-client=$signClient")
      add("--sign-options=$signOptions")
      add("--sign-credentials=$signCredentials")
      if (cacheDir != null) {
        add("--cache-dir=$cacheDir")
      }
      if (allowUnsigned) {
        add("--allow-unsigned")
      }
    }
    runDistInstallerJson(
      tool = tool,
      command = "sign-home",
      arguments = arguments,
      directory = directory,
      serializer = SignHomeReport.serializer(),
      timeout = timeout,
    )
  }
}

/**
 * Packs [directories] under [rootDir] into a deterministic POSIX `.tar.gz` archive at [archive]
 * with `dist-installer tar-gz`.
 */
@ApiStatus.Internal
fun tarGzWithDistInstaller(
  tool: Path,
  archive: Path,
  rootDir: String,
  directories: List<Path>,
  executableGlobs: Collection<String>,
  buildDateInSeconds: Long,
) {
  val normalizedRoot = rootDir.removeSuffix("/")
  withDistInstallerTempDirectory { directory ->
    val arguments = buildList {
      add("--out=$archive")
      add("--root=$normalizedRoot")
      for (dir in directories) {
        add("--dir=$dir")
      }
      for (glob in executableGlobs) {
        add("--exec-glob=$glob")
      }
      add("--mtime=$buildDateInSeconds")
    }
    runDistInstallerPrimitive(tool = tool, command = "tar-gz", arguments = arguments, directory = directory)
  }
}

/**
 * Packs [directories] (optionally under [rootDir]) into a deterministic `.zip` archive at [archive]
 * with `dist-installer zip-dir`.
 */
@ApiStatus.Internal
fun zipDirWithDistInstaller(
  tool: Path,
  archive: Path,
  rootDir: String,
  directories: List<Path>,
  compress: Boolean,
  buildDateInSeconds: Long,
) {
  val normalizedRoot = rootDir.trim('/')
  withDistInstallerTempDirectory { directory ->
    val arguments = buildList {
      add("--out=$archive")
      if (normalizedRoot.isNotEmpty()) {
        add("--root=$normalizedRoot")
      }
      for (dir in directories) {
        add("--dir=$dir")
      }
      if (!compress) {
        add("--store")
      }
      add("--mtime=$buildDateInSeconds")
    }
    runDistInstallerPrimitive(tool = tool, command = "zip-dir", arguments = arguments, directory = directory)
  }
}

/**
 * One entry in the JSON manifest of `dist-installer zip-dir --spec`.
 * Set either [sourceFile] or [symlinkTarget].
 */
@ApiStatus.Internal
@Serializable
data class ZipSpecEntry(
  @JvmField val archiveName: String,
  @JvmField val sourceFile: String? = null,
  @JvmField val symlinkTarget: String? = null,
  @JvmField val unixMode: Int? = null,
)

/**
 * Packs [entries] into a deterministic `.zip` archive at [archive] with `dist-installer zip-dir --spec`.
 * Pass `null` for [compressionLevel] to use the default deflate level (`6`), or `0..9` (`0` stores uncompressed).
 */
@ApiStatus.Internal
fun zipSpecWithDistInstaller(
  tool: Path,
  archive: Path,
  entries: List<ZipSpecEntry>,
  compressionLevel: Int?,
  buildDateInSeconds: Long,
) {
  if (compressionLevel != null) {
    require(compressionLevel in 0..9) { "compressionLevel must be between 0 and 9, got $compressionLevel" }
  }
  withDistInstallerTempDirectory { directory ->
    val specFile = directory.resolve("zip-spec.json")
    specFile.writeText(Json.encodeToString(entries))
    val arguments = buildList {
      add("--out=$archive")
      add("--spec=$specFile")
      when (compressionLevel) {
        null -> {}
        0 -> add("--store")
        else -> add("--compression-level=$compressionLevel")
      }
      add("--mtime=$buildDateInSeconds")
    }
    runDistInstallerPrimitive(tool = tool, command = "zip-dir", arguments = arguments, directory = directory)
  }
}

/**
 * Parameters for building a Windows NSIS `.exe` installer with `dist-installer nsis`.
 */
@ApiStatus.Internal
class NsisInstallerRequest(
  @JvmField val directories: List<Path>,
  @JvmField val nsisDir: Path,
  @JvmField val nsisConfDir: Path,
  @JvmField val communityDir: Path? = null,
  @JvmField val images: List<Path>,
  @JvmField val customNsiFiles: List<Path> = emptyList(),
  @JvmField val manufacturer: String,
  @JvmField val fullName: String,
  @JvmField val majorVersion: String,
  @JvmField val minorVersion: String,
  @JvmField val productVersion: String? = null,
  @JvmField val isEap: Boolean = false,
  @JvmField val buildNumber: String,
  @JvmField val buildDateInSeconds: Long,
  @JvmField val arch: String,
  @JvmField val baseFileName: String,
  @JvmField val productCode: String,
  @JvmField val associateIpr: Boolean = false,
  @JvmField val fileAssociations: List<String> = emptyList(),
  @JvmField val alternativeFullName: String? = null,
  @JvmField val uninstallFeedbackUrl: String? = null,
  @JvmField val installDirName: String? = null,
  @JvmField val systemSelector: String? = null,
  @JvmField val logDir: Path? = null,
  @JvmField val out: Path,
  @JvmField val uninstallerOut: Path? = null,
  @JvmField val uninstallerSignClient: Path? = null,
  @JvmField val uninstallerSignContentType: String? = null,
  @JvmField val uninstallerSignExtensions: Map<String, String> = emptyMap(),
)

/**
 * Builds a Windows NSIS `.exe` installer (and optional standalone `Uninstall.exe`) with `dist-installer nsis`.
 * The output `.exe` is unsigned so the caller can sign it in `WIN_SIGN_STEP`.
 */
@ApiStatus.Internal
fun buildNsisInstallerWithDistInstaller(
  tool: Path,
  request: NsisInstallerRequest,
  timeout: Duration = NSIS_DIST_INSTALLER_TIMEOUT,
) {
  withDistInstallerTempDirectory { directory ->
    val arguments = buildList {
      for (dir in request.directories) {
        add("--dir=$dir")
      }
      add("--nsis-dir=${request.nsisDir}")
      add("--nsis-conf-dir=${request.nsisConfDir}")
      if (request.communityDir != null) {
        add("--community-dir=${request.communityDir}")
      }
      for (image in request.images) {
        add("--image=$image")
      }
      for (customNsi in request.customNsiFiles) {
        add("--custom-nsi=$customNsi")
      }
      add("--manufacturer=${request.manufacturer}")
      add("--full-name=${request.fullName}")
      add("--major-version=${request.majorVersion}")
      add("--minor-version=${request.minorVersion}")
      if (!request.productVersion.isNullOrEmpty()) {
        add("--product-version=${request.productVersion}")
      }
      if (request.isEap) {
        add("--is-eap")
      }
      add("--build-number=${request.buildNumber}")
      add("--mtime=${request.buildDateInSeconds}")
      add("--arch=${request.arch}")
      add("--base-file-name=${request.baseFileName}")
      add("--product-code=${request.productCode}")
      if (request.associateIpr) {
        add("--associate-ipr")
      }
      for (association in request.fileAssociations) {
        add("--file-association=$association")
      }
      if (!request.alternativeFullName.isNullOrEmpty()) {
        add("--alternative-full-name=${request.alternativeFullName}")
      }
      if (!request.uninstallFeedbackUrl.isNullOrEmpty()) {
        add("--uninstall-feedback-url=${request.uninstallFeedbackUrl}")
      }
      if (!request.installDirName.isNullOrEmpty()) {
        add("--install-dir-name=${request.installDirName}")
      }
      if (!request.systemSelector.isNullOrEmpty()) {
        add("--system-selector=${request.systemSelector}")
      }
      if (request.logDir != null) {
        add("--log-dir=${request.logDir}")
      }
      add("--out=${request.out}")
      if (request.uninstallerOut != null) {
        add("--uninstaller-out=${request.uninstallerOut}")
      }
      if (request.uninstallerSignClient != null) {
        add("--uninstaller-sign-client=${request.uninstallerSignClient}")
        if (!request.uninstallerSignContentType.isNullOrEmpty()) {
          add("--content-type=${request.uninstallerSignContentType}")
        }
        for ((key, value) in request.uninstallerSignExtensions) {
          add("--extension=$key=$value")
        }
      }
    }
    runDistInstallerPrimitive(tool = tool, command = "nsis", arguments = arguments, directory = directory, timeout = timeout)
  }
}

/**
 * Verifies that the files embedded in the NSIS [exe] installer are byte-identical to [zip]
 * with `dist-installer check-nsis-zip`.
 */
@ApiStatus.Internal
fun checkNsisZipWithDistInstaller(
  tool: Path,
  exe: Path,
  zip: Path,
) {
  withDistInstallerTempDirectory { directory ->
    runDistInstallerPrimitive(
      tool = tool,
      command = "check-nsis-zip",
      arguments = listOf("--exe=$exe", "--zip=$zip"),
      directory = directory,
    )
  }
}

/**
 * JSON report of `dist-installer check-archive`.
 */
@ApiStatus.Internal
@Serializable
data class CheckArchiveReport(
  @JvmField val entries: Int = 0,
  @JvmField val matchedExecFiles: List<String> = emptyList(),
  @JvmField val unmatchedPatterns: List<String> = emptyList(),
  @JvmField val productInfoJson: String? = null,
)

/**
 * Validates [archive] (`.tar.gz`, `.tgz`, `.zip`, `.sit`, or `.jar`) in one pass with `dist-installer check-archive`.
 */
@ApiStatus.Internal
fun checkArchiveWithDistInstaller(
  tool: Path,
  archive: Path,
  root: String = "",
  productInfoPath: String? = null,
  isLanguageServer: Boolean = false,
  execGlobs: Collection<String> = emptyList(),
): CheckArchiveReport {
  val normalizedRoot = root.trim('/')
  return withDistInstallerTempDirectory { directory ->
    val arguments = buildList {
      add("--archive=$archive")
      if (normalizedRoot.isNotEmpty()) {
        add("--root=$normalizedRoot")
      }
      if (!productInfoPath.isNullOrEmpty()) {
        add("--product-info-path=$productInfoPath")
      }
      if (isLanguageServer) {
        add("--is-language-server")
      }
      for (glob in execGlobs) {
        add("--exec-glob=$glob")
      }
    }
    runDistInstallerJson(
      tool = tool,
      command = "check-archive",
      arguments = arguments,
      directory = directory,
      serializer = CheckArchiveReport.serializer(),
    )
  }
}

/**
 * Extracts a `.zip` or `.sit` [archive] into [out] with `dist-installer unzip`.
 */
@ApiStatus.Internal
fun unzipWithDistInstaller(
  tool: Path,
  archive: Path,
  out: Path,
  stripPrefix: String? = null,
) {
  val normalizedPrefix = stripPrefix?.trim('/')?.takeIf { it.isNotEmpty() }
  withDistInstallerTempDirectory { directory ->
    val arguments = buildList {
      add("--archive=$archive")
      add("--out=$out")
      if (normalizedPrefix != null) {
        add("--strip-prefix=$normalizedPrefix")
      }
    }
    runDistInstallerPrimitive(
      tool = tool,
      command = "unzip",
      arguments = arguments,
      directory = directory,
    )
  }
}

/**
 * Extracts a `.tar.gz` [archive] into [out] with `dist-installer untar`.
 */
@ApiStatus.Internal
fun untarWithDistInstaller(
  tool: Path,
  archive: Path,
  out: Path,
  stripPrefix: String? = null,
  stripComponents: Int? = null,
) {
  val normalizedPrefix = stripPrefix?.trim('/')?.takeIf { it.isNotEmpty() }
  require(normalizedPrefix == null || stripComponents == null) {
    "stripPrefix and stripComponents are mutually exclusive"
  }
  if (stripComponents != null) {
    require(stripComponents >= 0) { "stripComponents must be non-negative, got $stripComponents" }
  }
  withDistInstallerTempDirectory { directory ->
    val arguments = buildList {
      add("--archive=$archive")
      add("--out=$out")
      if (normalizedPrefix != null) {
        add("--strip-prefix=$normalizedPrefix")
      }
      if (stripComponents != null) {
        add("--strip-components=$stripComponents")
      }
    }
    runDistInstallerPrimitive(
      tool = tool,
      command = "untar",
      arguments = arguments,
      directory = directory,
    )
  }
}

/**
 * One platform distribution directory in the JSON specification of `dist-installer cross-platform-zip`.
 */
@ApiStatus.Internal
@Serializable
data class CrossPlatformZipPlatform(
  @JvmField val os: String,
  @JvmField val arch: String,
  @JvmField val dir: String,
)

/**
 * One extra file entry in the JSON specification of `dist-installer cross-platform-zip`.
 * Set either [sourceFile] or [content].
 */
@ApiStatus.Internal
@Serializable
data class CrossPlatformZipExtraFile(
  @JvmField val archiveName: String,
  @JvmField val sourceFile: String? = null,
  @JvmField val content: String? = null,
  @JvmField val unixMode: Int? = null,
  @JvmField val skipIfPresent: Boolean = false,
)

/**
 * JSON specification of `dist-installer cross-platform-zip`.
 */
@ApiStatus.Internal
@Serializable
data class CrossPlatformZipSpec(
  @JvmField val distAllDir: String? = null,
  @JvmField val platforms: List<CrossPlatformZipPlatform>,
  @JvmField val crossPlatformPluginsDir: String? = null,
  @JvmField val crossPlatformPluginDirNames: List<String> = emptyList(),
  @JvmField val extraFiles: List<CrossPlatformZipExtraFile> = emptyList(),
  @JvmField val productInfoJson: String? = null,
  @JvmField val executableName: String,
  @JvmField val executableName64: String? = null,
  @JvmField val productCode: String = "",
  @JvmField val fullProductName: String = "",
  @JvmField val canonicalizeSharedNativeFiles: Boolean = false,
  @JvmField val distExecutableGlobs: List<String> = emptyList(),
  @JvmField val pluginExecutableGlobs: List<String> = emptyList(),
  @JvmField val compressionLevel: Int? = null,
  @JvmField val mtime: Long? = null,
)

/**
 * Builds a deterministic cross-platform portable `.zip` archive at [out] with `dist-installer cross-platform-zip`.
 */
@ApiStatus.Internal
fun crossPlatformZipWithDistInstaller(
  tool: Path,
  spec: CrossPlatformZipSpec,
  out: Path,
) {
  if (spec.compressionLevel != null) {
    require(spec.compressionLevel in 0..9) {
      "compressionLevel must be between 0 and 9, got ${spec.compressionLevel}"
    }
  }
  withDistInstallerTempDirectory { directory ->
    val specFile = directory.resolve("cross-platform-zip-spec.json")
    specFile.writeText(Json.encodeToString(CrossPlatformZipSpec.serializer(), spec))
    runDistInstallerPrimitive(
      tool = tool,
      command = "cross-platform-zip",
      arguments = listOf("--spec=$specFile", "--out=$out"),
      directory = directory,
    )
  }
}

@ApiStatus.Internal
data class SearchableOptionsEntry(val entryName: String, val file: Path)

@ApiStatus.Internal
data class SearchableOptionsInjection(val jar: Path, val entries: List<SearchableOptionsEntry>)

@Serializable
private class SearchableOptionsSpecEntry(
  val name: String,
  val file: String,
)

@Serializable
private class SearchableOptionsSpecItem(
  val jar: String,
  val entries: List<SearchableOptionsSpecEntry>,
)

/**
 * Rewrites each JAR of [injections] in place, adding its searchable options entries and a fresh `__index__`
 * via `dist-installer searchable-options --spec`.
 */
@ApiStatus.Internal
fun injectSearchableOptionsWithDistInstaller(tool: Path, injections: List<SearchableOptionsInjection>) {
  val active = injections.filter { it.entries.isNotEmpty() }
  if (active.isEmpty()) {
    return
  }
  withDistInstallerTempDirectory { directory ->
    val specFile = directory.resolve("searchable-options-spec.json")
    val spec = active.map { injection ->
      SearchableOptionsSpecItem(
        jar = injection.jar.toString(),
        entries = injection.entries.map { entry ->
          SearchableOptionsSpecEntry(name = entry.entryName, file = entry.file.toString())
        },
      )
    }
    specFile.writeText(Json.encodeToString(spec))
    runDistInstallerPrimitive(
      tool = tool,
      command = "searchable-options",
      arguments = listOf("--spec=$specFile"),
      directory = directory,
    )
  }
}

private val reportJson = Json {
  ignoreUnknownKeys = true
}

@Serializable
internal class DistInstallerReport(
  val ok: Boolean,
  val command: String,
  val error: String? = null,
  val problems: List<String> = emptyList(),
)

internal class DistInstallerFailure(
  val message: String,
  val problems: List<String> = emptyList(),
)

internal sealed interface DistInstallerOutcome {
  data object Passed : DistInstallerOutcome
  class Failed(val failure: DistInstallerFailure) : DistInstallerOutcome
}

internal fun runDistInstallerPrimitive(
  tool: Path,
  command: String,
  arguments: List<String>,
  directory: Path,
  timeout: Duration = DEFAULT_DIST_INSTALLER_TIMEOUT,
) {
  val failure = runDistInstaller(tool = tool, command = command, arguments = arguments, directory = directory, timeout = timeout)
  if (failure != null) {
    throw IllegalStateException(failure.message)
  }
}

internal fun <T> runDistInstallerJson(
  tool: Path,
  command: String,
  arguments: List<String>,
  directory: Path,
  serializer: KSerializer<T>,
  timeout: Duration = DEFAULT_DIST_INSTALLER_TIMEOUT,
): T {
  val result = executeDistInstaller(
    tool = tool,
    command = command,
    arguments = arguments,
    directory = directory,
    timeout = timeout,
  )
  val outcome = parseDistInstallerOutcome(
    command = command,
    exitCode = result.exitCode,
    stdout = result.stdout,
    stderr = result.stderr,
  )
  when (outcome) {
    DistInstallerOutcome.Passed -> return reportJson.decodeFromString(serializer, result.stdout.trim())
    is DistInstallerOutcome.Failed -> throw IllegalStateException(outcome.failure.message)
  }
}

private class DistInstallerProcessResult(
  val exitCode: Int,
  val stdout: String,
  val stderr: String,
)

private fun executeDistInstaller(
  tool: Path,
  command: String,
  arguments: List<String>,
  directory: Path,
  timeout: Duration = DEFAULT_DIST_INSTALLER_TIMEOUT,
): DistInstallerProcessResult {
  require(timeout.isPositive()) { "timeout must be positive, got $timeout" }
  val stdoutFile = directory.resolve("stdout.txt")
  val stderrFile = directory.resolve("stderr.txt")
  val commandLine = listOf(tool.toString(), command) + arguments + "--format=json"
  val process = ProcessBuilder(commandLine)
    .redirectOutput(stdoutFile.toFile())
    .redirectError(stderrFile.toFile())
    .start()
  val finished = if (timeout.inWholeMilliseconds > 0) {
    process.waitFor(timeout.inWholeMilliseconds, TimeUnit.MILLISECONDS)
  }
  else {
    process.waitFor(timeout.inWholeNanoseconds, TimeUnit.NANOSECONDS)
  }
  if (!finished) {
    process.descendants().use { descendants ->
      descendants.forEach { it.destroyForcibly() }
    }
    process.destroyForcibly()
    throw IllegalStateException("dist-installer $command did not finish in $timeout: $commandLine")
  }
  return DistInstallerProcessResult(
    exitCode = process.exitValue(),
    stdout = stdoutFile.readText(),
    stderr = stderrFile.readText(),
  )
}

/**
 * Runs one command of `dist-installer` with `--format=json` and returns its failure, or `null` when it passes.
 */
private fun runDistInstaller(
  tool: Path,
  command: String,
  arguments: List<String>,
  directory: Path,
  timeout: Duration = DEFAULT_DIST_INSTALLER_TIMEOUT,
): DistInstallerFailure? {
  val result = try {
    executeDistInstaller(tool = tool, command = command, arguments = arguments, directory = directory, timeout = timeout)
  }
  catch (e: IllegalStateException) {
    return DistInstallerFailure(e.message ?: "dist-installer $command failed")
  }
  val outcome = parseDistInstallerOutcome(
    command = command,
    exitCode = result.exitCode,
    stdout = result.stdout,
    stderr = result.stderr,
  )
  return when (outcome) {
    DistInstallerOutcome.Passed -> null
    is DistInstallerOutcome.Failed -> outcome.failure
  }
}

internal fun parseDistInstallerOutcome(
  command: String,
  exitCode: Int,
  stdout: String,
  stderr: String,
): DistInstallerOutcome {
  val trimmedStdout = stdout.trim()
  val trimmedStderr = stderr.trim()
  if (trimmedStdout.isNotEmpty()) {
    val report = try {
      reportJson.decodeFromString(DistInstallerReport.serializer(), trimmedStdout)
    }
    catch (e: SerializationException) {
      return DistInstallerOutcome.Failed(formatMalformedJsonFailure(command, exitCode, trimmedStdout, trimmedStderr, e))
    }
    catch (e: IllegalArgumentException) {
      return DistInstallerOutcome.Failed(formatMalformedJsonFailure(command, exitCode, trimmedStdout, trimmedStderr, e))
    }
    return if (report.ok && exitCode == 0) {
      DistInstallerOutcome.Passed
    }
    else {
      val message = report.error ?: trimmedStderr.ifEmpty { "dist-installer $command exited with code $exitCode" }
      DistInstallerOutcome.Failed(DistInstallerFailure(message = message, problems = report.problems))
    }
  }
  return if (exitCode == 0) {
    DistInstallerOutcome.Passed
  }
  else {
    DistInstallerOutcome.Failed(
      DistInstallerFailure(message = trimmedStderr.ifEmpty { "dist-installer $command exited with code $exitCode" }),
    )
  }
}

private fun formatMalformedJsonFailure(
  command: String,
  exitCode: Int,
  stdout: String,
  stderr: String,
  decodeError: Exception,
): DistInstallerFailure {
  val message = buildString {
    append("dist-installer ").append(command)
    append(" returned invalid JSON (exit code ").append(exitCode).append(')')
    decodeError.message?.takeIf { it.isNotBlank() }?.let {
      append(": ").append(it)
    }
    append("\nstdout:\n").append(stdout)
    if (stderr.isNotEmpty()) {
      append("\nstderr:\n").append(stderr)
    }
  }
  return DistInstallerFailure(message = message)
}

@OptIn(ExperimentalPathApi::class)
internal inline fun <T> withDistInstallerTempDirectory(task: (Path) -> T): T {
  val directory = Files.createTempDirectory("dist-installer")
  try {
    return task(directory)
  }
  finally {
    directory.deleteRecursively()
  }
}
