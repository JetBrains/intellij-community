// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build

import org.jetbrains.intellij.build.dependencies.BuildDependenciesCommunityRoot
import org.jetbrains.intellij.build.dependencies.BuildDependenciesConstants.INTELLIJ_DEPENDENCIES_URL
import org.jetbrains.intellij.build.dependencies.BuildDependenciesDownloader
import org.jetbrains.intellij.build.dependencies.DependenciesProperties
import org.jetbrains.intellij.build.dependencies.TerminalLibGhosttyVtDownloader
import org.jetbrains.intellij.build.dependencies.archiveCacheKey
import org.jetbrains.intellij.build.dependencies.extractToCacheLocation
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.writeText

object NativeBinaryDownloader {
  private const val GROUP_ID = "org.jetbrains.intellij.deps"
  private const val PACKAGING = "tar.gz"
  private const val LICENSE_FILE_NAME = "xplat-launcher-third-party-licenses.html"

  /**
   * Attempts to locate a local debug build of the launcher when in the development mode
   * and [org.jetbrains.intellij.build.BuildOptions.useLocalLauncher] is set to `true`.
   *
   * Otherwise, downloads and unpacks the launcher tarball.
   *
   * Returns a tuple of paths `(executable, license, extra-file?)` for the given platform.
   * The `extra-file` is specific to the platform – e.g., a Windows console executable.
   */
  fun getLauncher(context: BuildContext, os: OsFamily, arch: JvmArchitecture): Triple<Path, Path, Path?> {
    if (context.options.isInDevelopmentMode && context.options.useLocalLauncher) {
      val localLauncher = findLocalLauncher(context, os)
      if (localLauncher != null) return localLauncher
    }

    val (archiveFile, unpackedDir) = downloadAndUnpack(context, "launcherBuild", "launcher")
    val executableFile = findFile(archiveFile, unpackedDir, binName(os, arch, "xplat-launcher"))
    val licenseFile = findFile(archiveFile, unpackedDir, "license/${LICENSE_FILE_NAME}")
    val extraFile = when (os) {
      OsFamily.WINDOWS -> unpackedDir.resolve(binName(os, arch, "xplat-launcher-win-con"))
      else -> null
    }?.takeIf { it.isRegularFile() }
    return Triple(executableFile, licenseFile, extraFile)
  }

  private fun findLocalLauncher(context: BuildContext, os: OsFamily): Triple<Path, Path, Path?>? {
    val targetDir = context.paths.communityHomeDirRoot.communityRoot.resolve("native/XPlatLauncher/target/debug")
    if (targetDir.isDirectory()) {
      val executableFile = targetDir.resolve(os.binaryName("xplat-launcher"))
      if (executableFile.isRegularFile()) {
        val licenseFile = targetDir.resolve(LICENSE_FILE_NAME)
        if (!licenseFile.exists()) {
          licenseFile.writeText("(cross-platform launcher license file stub)", options = arrayOf(StandardOpenOption.CREATE_NEW))
        }
        val extraFile = targetDir.resolve(os.binaryName("xplat-launcher-win-con")).takeIf { it.isRegularFile() }
        return Triple(executableFile, licenseFile, extraFile)
      }
    }

    return null
  }

  /** Downloads and unpacks the restart helper tarball and returns a path to an executable for the given platform. */
  fun getRestarter(context: BuildContext, os: OsFamily, arch: JvmArchitecture): Path {
    val (archiveFile, unpackedDir) = downloadAndUnpack(context, "restarterBuild", "restarter")
    return findFile(archiveFile, unpackedDir, restarterArchivePath(os, arch))
  }

  /** The path of the restart helper inside its archive, `<os>-<arch>/restarter[.exe]`, at the archive root. */
  fun restarterArchivePath(os: OsFamily, arch: JvmArchitecture): String = binName(os, arch, "restarter")

  /** Downloads the file watcher archive and returns the library for [os] and [arch]. */
  fun getFileWatcher(context: BuildContext, os: OsFamily, arch: JvmArchitecture): Path {
    val (archiveFile, unpackedDir) = downloadAndUnpack(context, "fsnotifierBuild", "fsnotifier")
    return findFile(archiveFile, unpackedDir, fileWatcherArchivePath(os, arch))
  }

  /** The file watcher path inside its archive, `<os>-<arch>/<library>`. */
  fun fileWatcherArchivePath(os: OsFamily, arch: JvmArchitecture): String = libName(os, arch, "fsnotifier")

  /** Downloads and unpacks the WebP tarball and returns a path to a library for the given platform. */
  fun getLibWebp(context: BuildContext, os: OsFamily, arch: JvmArchitecture): Path {
    val (archiveFile, unpackedDir) = downloadAndUnpack(context, "libwebpVersion", "libwebp")
    return findFile(archiveFile, unpackedDir, libName(os, arch, "webp_jni"))
  }

  /** Downloads and unpacks the libghostty-vt archive and returns a path to a library for the given platform. */
  fun getLibGhosttyVt(context: BuildContext, os: OsFamily, arch: JvmArchitecture): Path {
    val unpackedDir = TerminalLibGhosttyVtDownloader.getOrDownloadLibRoot(context.paths.communityHomeDirRoot, context.httpSession)
    // match `LibGhosttyVtLocator.libraryPath` with lowercase directory names
    val relativePath = "${os.osName.lowercase()}-${arch.archName.lowercase()}/${os.libraryName("ghostty-vt")}"
    val file = unpackedDir.resolve(relativePath)
    check(file.isRegularFile()) { "Library '${relativePath}' not found in '${unpackedDir}'" }
    return file
  }

  /** Downloads and unpacks the dist-tools archive of `distToolsBuild` and returns the [baseName] binary for the host, such as `dist-installer`. */
  fun getDistTool(context: BuildContext, baseName: String): Path {
    return getDistTool(context.paths.communityHomeDirRoot, baseName, context.dependenciesProperties, context.httpSession)
  }

  /** [getDistTool] of the checkout [BuildPaths.COMMUNITY_ROOT] for a caller without a [BuildContext], such as a test. */
  fun getDistTool(baseName: String): Path {
    val communityRoot = BuildPaths.COMMUNITY_ROOT
    return getDistTool(communityRoot, baseName, DependenciesProperties(communityRoot), httpSession = null)
  }

  private fun getDistTool(
    communityRoot: BuildDependenciesCommunityRoot,
    baseName: String,
    dependenciesProperties: DependenciesProperties,
    httpSession: BuildHttpSession?,
  ): Path {
    val (archiveFile, unpackedDir) = downloadAndUnpack(communityRoot, dependenciesProperties.property("distToolsBuild"), "dist-tools", httpSession)
    return findFile(archiveFile, unpackedDir, binName(OsFamily.currentOs, JvmArchitecture.currentJvmArch, baseName))
  }

  private fun downloadAndUnpack(context: BuildContext, propertyName: String, artifactId: String): Pair<Path, Path> {
    return downloadAndUnpack(context.paths.communityHomeDirRoot, context.dependenciesProperties.property(propertyName), artifactId, context.httpSession)
  }

  private fun downloadAndUnpack(
    communityRoot: BuildDependenciesCommunityRoot,
    version: String,
    artifactId: String,
    httpSession: BuildHttpSession?,
  ): Pair<Path, Path> {
    val uri = BuildDependenciesDownloader.getUriForMavenArtifact(INTELLIJ_DEPENDENCIES_URL, GROUP_ID, artifactId, version, PACKAGING)
    (val file, val sha256) = resolveFileForReading(uri.toString(), communityRoot, httpSession)
    val unpackedDir = extractToCacheLocation(file, communityRoot, archiveCacheKey(file, sha256), options = emptyArray())
    return file to unpackedDir
  }

  private fun binName(os: OsFamily, arch: JvmArchitecture, baseName: String): String = "${os.osName}-${arch.archName}/${os.binaryName(baseName)}"

  private fun libName(os: OsFamily, arch: JvmArchitecture, baseName: String): String = "${os.osName}-${arch.archName}/${os.libraryName(baseName)}"

  private fun findFile(archiveFile: Path, unpackedDir: Path, relativePath: String): Path {
    val file = unpackedDir.resolve(relativePath)
    check(file.isRegularFile()) { "Executable '${relativePath}' not found in '${archiveFile.fileName}'" }
    return file
  }
}
