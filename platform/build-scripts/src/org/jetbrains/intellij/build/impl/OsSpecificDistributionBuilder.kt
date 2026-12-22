// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import com.intellij.openapi.util.SystemInfoRt
import com.intellij.openapi.util.io.FileUtilRt
import com.intellij.util.text.nullize
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.BuildOptions
import org.jetbrains.intellij.build.JvmArchitecture
import org.jetbrains.intellij.build.LibcImpl
import org.jetbrains.intellij.build.NativeBinaryDownloader
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.dependencies.TeamCityHelper
import org.jetbrains.intellij.build.executeStep
import org.jetbrains.intellij.build.impl.productInfo.PRODUCT_INFO_FILE_NAME
import org.jetbrains.intellij.build.impl.productInfo.decodeProductJson
import org.jetbrains.intellij.build.io.copyFileToDir
import org.jetbrains.intellij.build.io.runProcess
import org.jetbrains.intellij.build.isLanguageServer
import org.jetbrains.intellij.build.telemetry.TraceManager.spanBuilder
import org.jetbrains.intellij.build.telemetry.use
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.PathMatcher
import java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE
import java.util.function.Predicate
import kotlin.io.path.isDirectory
import kotlin.io.path.name

/** Replaces a native bin file and reports where it landed, for [OsSpecificDistributionBuilder.copyNativeBinFiles]. */
internal fun copyNativeBinFileToDir(file: Path, binDir: Path): Path {
  copyFileToDir(file, binDir, overwrite = true)
  return binDir.resolve(file.fileName)
}

/**
 * The executable patterns that the customizer of [os] applies to every product, without the launcher of the product. A
 * pattern is a `java.nio` glob relative to the distribution root. A Windows archive keeps no executable bit, so Windows
 * has no pattern.
 */
@Internal
fun commonExecutableFilePatterns(os: OsFamily): List<String> {
  return when (os) {
    OsFamily.MACOS -> listOf("bin/*.sh", "bin/fsnotifier", "bin/printenv", "bin/restarter", "MacOS/*")
    OsFamily.LINUX -> listOf("bin/*.sh", "bin/fsnotifier", "bin/restarter")
    OsFamily.WINDOWS -> emptyList()
    OsFamily.OHOS -> emptyList()
  }
}

/**
 * The native files of `community/bin` that the `bin` directory of a distribution for [os] and [arch] takes, sorted by
 * name within each directory.
 *
 * [OsSpecificDistributionBuilder.copyNativeBinFiles] copies them. The distribution plan names the same files, so a
 * split distribution places them without build code. [macFileFilter] is `MacDistributionCustomizer.binFilesFilter`.
 * A file whose name starts with a dot is no native file.
 */
@Internal
fun nativeBinFiles(
  communityHome: Path,
  os: OsFamily,
  arch: JvmArchitecture,
  macFileFilter: Predicate<Path> = Predicate { true },
): List<Path> {
  val binDir = communityHome.resolve("bin")
  return when (os) {
    OsFamily.MACOS -> listNativeBinDir(binDir.resolve("mac")).filter { macFileFilter.test(it) }
    OsFamily.LINUX -> listOf(binDir.resolve("linux/${arch.dirName}/fsnotifier"))
    // the architecture directory, then the top-level files of `bin/win`: the other architecture's directory is not ours
    OsFamily.WINDOWS -> listNativeBinDir(binDir.resolve("win/${arch.dirName}")) + listNativeBinDir(binDir.resolve("win"))
    OsFamily.OHOS -> emptyList()
  }
}

private fun listNativeBinDir(dir: Path): List<Path> {
  return Files.newDirectoryStream(dir).use { stream ->
    stream.filter { Files.isRegularFile(it) && !it.fileName.toString().startsWith('.') }.sortedBy { it.fileName.toString() }
  }
}

interface OsSpecificDistributionBuilder {
  companion object {
    @Internal
    fun suffix(arch: JvmArchitecture): String = if (arch == JvmArchitecture.x64) "" else "-${arch.fileSuffix}"
  }

  val targetOs: OsFamily
  val targetLibcImpl: LibcImpl

  fun copyFilesForOsDistribution(targetPath: Path, arch: JvmArchitecture)

  /**
   * Copies into [binDir] the native files a distribution's `bin` directory needs for this OS and [arch]: the ones
   * committed under `community/bin`. A downloaded file is a platform layout declaration instead, see
   * [copyDeclaredOsSpecificFiles].
   *
   * Shared with the dev-mode assembly, which builds its own `bin` rather than going through
   * [copyFilesForOsDistribution]: a dev IDE that lacks these silently loses everything the platform resolves
   * through `PathManager.findBinFile`, starting with the native file watcher.
   *
   * Returns the files it wrote, because a caller that owns the directory's contents has to know what to keep:
   * a dev assembly deletes whatever in `bin` it did not put there itself. A production caller ignores it and
   * gets its permissions from [generateExecutableFilesPatterns] when the distribution is archived instead.
   *
   * The operation must be repeatable: [binDir] may contain files returned by an earlier invocation, and those files
   * must be replaced with the current sources. It must not delete unrelated entries; the caller owns stale-file cleanup.
   */
  fun copyNativeBinFiles(binDir: Path, arch: JvmArchitecture): List<Path>

  /**
   * Copies the files the platform layout declares for this OS and [arch] with `PlatformLayout.withOsSpecificFiles` into
   * [distributionDir], and returns the files it wrote. The same contract as [copyNativeBinFiles]: repeatable, replaces
   * an earlier copy, deletes nothing.
   */
  fun copyDeclaredOsSpecificFiles(distributionDir: Path, arch: JvmArchitecture, platformLayout: PlatformLayout, context: BuildContext): List<Path> {
    return copyDeclaredOsSpecificFiles(
      platformLayout = platformLayout,
      distributionDir = distributionDir,
      os = targetOs,
      arch = arch,
      context = context,
      classicDev = false,
    )
  }

  fun buildArtifacts(osAndArchSpecificDistPath: Path, arch: JvmArchitecture)

  /**
   * Writes `product-info.json` of this OS and [arch] below [targetDir] and returns it. Without [withRuntime], the launch names
   * no Java executable, as in an artifact without the bundled runtime.
   */
  fun writeProductInfoFile(targetDir: Path, arch: JvmArchitecture, withRuntime: Boolean = true): Path

  fun generateExecutableFilesPatterns(includeRuntime: Boolean, arch: JvmArchitecture, libc: LibcImpl): Sequence<String> = emptySequence()

  fun generateExecutableFilesMatchers(includeRuntime: Boolean, arch: JvmArchitecture, libc: LibcImpl = targetLibcImpl): Map<PathMatcher, String> {
    val fileSystem = FileSystems.getDefault()
    return generateExecutableFilesPatterns(includeRuntime, arch, libc)
      .distinct()
      .map(FileUtilRt::toSystemIndependentName)
      .associateBy {
        fileSystem.getPathMatcher("glob:$it")
      }
  }

  /** Checks the executable permissions in [distribution]: a directory, a `.tar.gz`, a `.zip`, or a `.snap`. */
  fun checkExecutablePermissions(distribution: Path, root: String, includeRuntime: Boolean = true, arch: JvmArchitecture, libc: LibcImpl, context: BuildContext) {
    if (!distribution.isDirectory() && "$distribution".endsWith(".snap")) {
      spanBuilder("Permissions check for ${distribution.name}").use {
        val patterns = generateExecutableFilesMatchers(includeRuntime, arch, libc)
        if (patterns.isEmpty()) return@use
        reportExecutablePermissions(distribution, patterns, checkSnap(distribution, root, patterns.keys, context), context)
      }
    }
    else {
      checkFileExecutablePermissions(distribution, root, includeRuntime, arch, libc, context)
    }
  }

  /** The plain twin of [checkExecutablePermissions] for a directory, a `.tar.gz`, or a `.zip`. A `.snap` file goes to the suspend member. */
  fun checkFileExecutablePermissions(distribution: Path, root: String, includeRuntime: Boolean = true, arch: JvmArchitecture, libc: LibcImpl, context: BuildContext) {
    spanBuilder("Permissions check for ${distribution.name}").use {
      val patterns = generateExecutableFilesMatchers(includeRuntime, arch, libc)
      if (patterns.isEmpty()) {
        return@use
      }
      if (distribution.isDirectory()) {
        if (SystemInfoRt.isWindows) {
          return@use
        }
        reportExecutablePermissions(distribution, patterns, checkDirectory(distribution.resolve(root), patterns.keys), context)
      }
      else {
        val report = checkArchiveWithDistInstaller(
          tool = NativeBinaryDownloader.getDistTool(context, "dist-installer"),
          archive = distribution,
          root = root,
          execGlobs = patterns.values,
        )
        reportUnmatchedExecutablePatterns(distribution, report.matchedExecFiles, report.unmatchedPatterns, context)
      }
    }
  }

  /**
   * Validates `product-info.json` and executable permissions of an archive [distribution] in one `dist-installer check-archive` pass.
   */
  fun checkArchiveProductInfoAndExecutablePermissions(
    distribution: Path,
    root: String,
    productInfoPath: String = PRODUCT_INFO_FILE_NAME,
    includeRuntime: Boolean = true,
    arch: JvmArchitecture,
    libc: LibcImpl,
    context: BuildContext,
  ) {
    spanBuilder("Archive validation for ${distribution.name}").use {
      val patterns = generateExecutableFilesMatchers(includeRuntime, arch, libc)
      val report = checkArchiveWithDistInstaller(
        tool = NativeBinaryDownloader.getDistTool(context, "dist-installer"),
        archive = distribution,
        root = root,
        productInfoPath = productInfoPath,
        isLanguageServer = context.isLanguageServer,
        execGlobs = patterns.values,
      )
      val productInfoJson = checkNotNull(report.productInfoJson) {
        "Failed to validate product-info.json: dist-installer check-archive returned no productInfoJson for $distribution"
      }
      decodeProductJson(productInfoJson, context)
      reportUnmatchedExecutablePatterns(distribution, report.matchedExecFiles, report.unmatchedPatterns, context)
    }
  }

  fun writeVmOptions(distBinDir: Path): Path

  /**
   * Writes the vmoptions file of the embedded frontend into [distBinDir], as [copyFilesForOsDistribution] does, and
   * returns it. The result is `null` when the product has no embedded frontend.
   */
  fun writeEmbeddedFrontendVmOptions(distBinDir: Path): Path?

  /**
   * @return .dmg, .tag.gz, .exe or other distribution files built
   */
  fun distributionFilesBuilt(arch: JvmArchitecture): List<Path>

  fun isRuntimeBundled(file: Path): Boolean

  fun createChecksumAndGpgSignFiles(context: BuildContext, buildArtifact: () -> Path): Path {
    val artifactFile = buildArtifact.invoke()

    val checksums = Checksums.compute(artifactFile, Checksums.Algorithm.SHA256, Checksums.Algorithm.SHA512)
    for (algorithm in listOf(Checksums.Algorithm.SHA256, Checksums.Algorithm.SHA512)) {
      val checksumFile = checksums.verifyOrWriteChecksumFile(algorithm)
      context.notifyArtifactBuilt(checksumFile)
      sign(context, checksumFile)
    }

    return artifactFile
  }

  private fun sign(context: BuildContext, hashFile: Path) {
    context.executeStep(spanBuilder("sign checksums").setAttribute("file", "$hashFile"), BuildOptions.CHECKSUM_SIGN_STEP) {
      context.proprietaryBuildTools.signTool.signFilesWithGpg(
        listOf(hashFile), context,
      )
    }
  }
}

/** The directory of the bundled runtime in an IDE home. */
internal const val HOME_RUNTIME_DIR_NAME: String = "jbr"

private fun reportExecutablePermissions(distribution: Path, patterns: Map<PathMatcher, String>, matchedFiles: List<MatchedFile>, context: BuildContext) {
  val notValid = matchedFiles.filterNot { it.isValid }
  check(notValid.isEmpty()) {
    "Missing executable permissions in $distribution for:\n" +
    notValid.joinToString(separator = "\n")
  }
  val unmatchedPatterns = (patterns.keys - matchedFiles.asSequence().flatMap { it.patterns }.toSet()).map { patterns.getValue(it) }
  reportUnmatchedExecutablePatterns(distribution, matchedFiles.map { it.relativePath }, unmatchedPatterns, context)
}

private fun reportUnmatchedExecutablePatterns(
  distribution: Path,
  matchedFiles: List<String>,
  unmatchedPatterns: List<String>,
  context: BuildContext,
) {
  if (unmatchedPatterns.isNotEmpty()) {
    context.messages.warning(matchedFiles.joinToString(prefix = "Matched files ${distribution.name}:\n", separator = "\n"))
    unmatchedPatterns.joinToString(prefix = "Unmatched executable permissions patterns in ${distribution.name}: ").let { message ->
      if (TeamCityHelper.isUnderTeamCity) {
        context.messages.reportBuildProblem(message)
      }
      else {
        context.messages.warning(message)
      }
    }
  }
}

private fun checkDirectory(distribution: Path, patterns: Collection<PathMatcher>): List<MatchedFile> {
  return Files.walk(distribution).use { files ->
    files.filter { !Files.isDirectory(it) }.map { file ->
      val relativePath = distribution.relativize(file)
      val matched = patterns.filter { it.matches(relativePath) }
      if (matched.isEmpty()) null
      else {
        MatchedFile(distribution.relativize(file).toString(), OWNER_EXECUTE in Files.getPosixFilePermissions(file), matched)
      }
    }.toList().filterNotNull()
  }
}

private class MatchedFile(val relativePath: String, val isValid: Boolean, val patterns: Collection<PathMatcher>) {
  override fun toString() = relativePath
}

private fun checkSnap(distribution: Path, root: String, patterns: Collection<PathMatcher>, context: BuildContext): List<MatchedFile> {
  val stdout = ArrayList<String>()
  val extractionRoot = "ROOT"
  runProcess(
    args = listOf("unsquashfs", "-llnumeric", "-dest", extractionRoot, "$distribution"),
    inheritOut = false,
    stdOutConsumer = { s ->
      s.nullize()?.trim()?.let { stdout.add(it) }
    },
    stdErrConsumer = context.messages::warning,
  )

  val matched = mutableListOf<MatchedFile>()
  val extractionPrefix = "$extractionRoot/"

  for (line in stdout) {
    if (line.isEmpty()) continue
    if (line[0] == 'd') continue // directory
    if (line[0] == 'l') continue // symlink
    if (line[0] != '-') continue // regular file
    // `-rw-r--r-- 0/0                    1820 2025-03-11 15:19 ROOT/Install-Linux-tar.txt`
    val i = line.indexOf(extractionPrefix)
    if (i == -1) continue // preamble
    val path = line.substring(i + extractionPrefix.length)
    var entryPath = Path.of(path)
    if (!root.isEmpty()) {
      entryPath = Path.of(root).relativize(entryPath)
    }
    val matchedPatterns = patterns.filter { it.matches(entryPath) }
    if (matchedPatterns.isNotEmpty()) {
      matched.add(MatchedFile(relativePath = path, isValid = line.startsWith("-rwx"), patterns = matchedPatterns))
    }
  }

  return matched
}
