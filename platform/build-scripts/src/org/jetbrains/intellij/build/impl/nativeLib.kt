// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceGetOrSet", "ReplaceJavaStaticMethodWithKotlinAnalog")

package org.jetbrains.intellij.build.impl

import com.intellij.platform.buildScripts.concurrency.TaskScope
import com.intellij.platform.buildScripts.concurrency.taskScope
import com.intellij.util.PathUtilRt
import com.intellij.util.lang.ZipFile
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.plus
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.BuildOptions
import org.jetbrains.intellij.build.DistFile
import org.jetbrains.intellij.build.JvmArchitecture
import org.jetbrains.intellij.build.LocalDistFileContent
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.PluginBundlingRestrictions
import org.jetbrains.intellij.build.PluginDistribution
import org.jetbrains.intellij.build.SignNativeFileMode
import org.jetbrains.intellij.build.SignTool
import org.jetbrains.intellij.build.ZipSource
import org.jetbrains.intellij.build.impl.NativeFileArchitecture.AARCH_64
import org.jetbrains.intellij.build.impl.NativeFileArchitecture.UNIVERSAL
import org.jetbrains.intellij.build.impl.NativeFileArchitecture.X_64
import org.jetbrains.intellij.build.io.W_CREATE_NEW
import org.jetbrains.intellij.build.isWindows
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.util.EnumSet
import java.util.TreeMap
import kotlin.io.path.name

/**
 * Set of native files that shouldn't be signed.
 */
@Suppress("SpellCheckingInspection")
private val nonSignFiles = java.util.Set.of(
  // Native file used by skiko (Compose backend) for Windows.
  // It cannot be signed.
  "icudtl.dat"
)

/**
 * The libraries whose native files are never presigned. Their macOS and Windows files go to the distribution unsigned.
 * The OS-specific builders sign them in the OS-specific directory, as the `ij_plugin` Bazel rule gives them unsigned too.
 * So the files must be in the OS-specific directory. Thus, only a plugin with a [PluginNativeFilesTarget] can contain such a library.
 */
private val NATIVE_LIBS_SIGNED_IN_DISTRIBUTION = java.util.Set.of(
  "jna",
  "pty4j",
  "native", // sqlite-native
  "skiko-awt-runtime-all",
)

@VisibleForTesting
object OsFamilyDetector {
  private val macosRegex = "(darwin|mac|macos|osx)".toRegex(RegexOption.IGNORE_CASE)
  private val windowsRegex = "(windows|win32-|win)".toRegex(RegexOption.IGNORE_CASE)
  private val linuxRegex = "linux".toRegex(RegexOption.IGNORE_CASE)

  private val regex =
    "(^|-|/)((?<macos>(darwin|mac|macos)[-/])|(?<win>win32-|(win|windows)[-/])|(?<android>Linux-(Android|Musl)/)|(?<linux>linux[-/]))".toRegex(RegexOption.IGNORE_CASE)


  fun detectOsFamily(path: String): Pair<OsFamily, String>? {
    if (!path.contains("/")) { // support for dirless natives like skiko
      return when {
        macosRegex.containsMatchIn(path) -> OsFamily.MACOS to ""
        windowsRegex.containsMatchIn(path) -> OsFamily.WINDOWS to ""
        linuxRegex.containsMatchIn(path) -> if (path.contains("musl")) null else OsFamily.LINUX to ""
        path == "icudtl.dat" -> OsFamily.WINDOWS to ""
        else -> null
      }
    }

    val result = regex.find(path) ?: return null
    return result.groups["macos"]?.run { OsFamily.MACOS to path.extractPrefix(range) }
           ?: result.groups["win"]?.run { OsFamily.WINDOWS to path.extractPrefix(range) }
           ?: result.groups["linux"]?.run { OsFamily.LINUX to path.extractPrefix(range) }
  }

  private fun String.extractPrefix(range: IntRange): String {
    return subSequence(startIndex = 0, endIndex = range.first).toString()
  }
}

class NativeFilesMatcher(paths: List<String>, private val targetOs: Iterable<OsFamily>?, private val targetArch: JvmArchitecture?) {
  private val iterator = paths.iterator()
  var commonPathPrefix: CharSequence? = null

  fun findNext(): Match? {
    while (iterator.hasNext()) {
      val pathWithPrefix = iterator.next()
      val (osFamily, newPrefix) = OsFamilyDetector.detectOsFamily(pathWithPrefix) ?: continue

      if (commonPathPrefix != null) {
        assert(commonPathPrefix == newPrefix) {
          "All native runtimes should have common path prefix. Failed to match $pathWithPrefix to $this"
        }
      }

      val prefix = commonPathPrefix ?: newPrefix.also { commonPathPrefix = it }

      if (targetOs != null && !targetOs.contains(osFamily)) {
        continue
      }

      val path = pathWithPrefix.substring(prefix.length)
      val nativeFileArchitecture = determineArch(os = osFamily, path = path) ?: continue
      if (targetArch != null && !nativeFileArchitecture.compatibleWithTarget(targetArch)) {
        continue
      }

      return Match(pathWithPrefix = pathWithPrefix, path = path, osFamily = osFamily, arch = nativeFileArchitecture.jvmArch)
    }
    return null
  }

  data class Match(
    @JvmField val pathWithPrefix: String,
    @JvmField val path: String,
    @JvmField val osFamily: OsFamily,
    @JvmField val arch: JvmArchitecture?,
  ) {
    override fun toString(): String = "$pathWithPrefix, path=$path, os=$osFamily, arch=$arch"
  }

  companion object {
    fun isCompatibleWithTargetPlatform(name: String, os: PersistentList<OsFamily>, arch: JvmArchitecture?): Boolean {
      val fileOs = OsFamilyDetector.detectOsFamily(name)?.first ?: error("Cannot determine '$name' native file OS Family")
      val fileArch = determineArch(fileOs, name) ?: error("Cannot determine '$name' native file architecture")
      return os.contains(fileOs) && (arch == null || fileArch.compatibleWithTarget(arch))
    }
  }
}

private val posixExecutableFileAttribute = PosixFilePermissions.asFileAttribute(
  EnumSet.of(
    PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE,
    PosixFilePermission.GROUP_READ, PosixFilePermission.GROUP_EXECUTE,
    PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_EXECUTE
  )
)

/**
 * Forks one task per source archive into the group of the caller.
 *
 * The native files of a library go to `<libDirPrefix>/<dir>/`, where `<dir>` is the value of
 * `ProductProperties.presignedNativeLibs` for the library. [libDirPrefix] is relative to the distribution root.
 * For a plugin, it is `plugins/<plugin directory>/lib`, so the tree is next to the jar that owns it.
 * For platform content, it is `lib`.
 *
 * When [pluginLibDir] is set, some files go to `<pluginLibDir>/<dir>/` and the distribution gets no file for them:
 * - With [pluginTarget], the files of its platforms go there.
 * - Without it, only a library that keeps the files of all platforms goes there.
 *   A non-bundled plugin sets [pluginLibDir] to its `lib` directory, because its archive holds only that plugin directory.
 *   The archive serves all platforms. The files of another library go to the distribution, as for a bundled plugin.
 */
internal fun TaskScope.packNativePresignedFiles(
  nativeFiles: Map<ZipSource, List<String>>,
  libDirPrefix: String,
  pluginLibDir: Path?,
  pluginTarget: PluginNativeFilesTarget?,
  dryRun: Boolean,
  context: BuildContext,
) {
  for ((source, paths) in nativeFiles) {
    val sourceFile = source.file
    fork("pack native presigned file $sourceFile") {
      unpackNativeLibraries(
        sourceFile = sourceFile,
        paths = paths,
        libDirPrefix = libDirPrefix,
        pluginLibDir = pluginLibDir,
        pluginTarget = pluginTarget,
        dryRun = dryRun,
        context = context,
      )
    }
  }
}

/**
 * The platforms whose native files a plugin keeps in its own directory. A `null` [os] or [arch] means all of them.
 *
 * An OS-specific plugin layout has its own directory for each platform, so the native files of that platform go there.
 * Several layouts of one plugin then do not register the same files in the distribution.
 * A [PluginDistribution.CROSS_PLATFORM_DIST_ONLY] layout keeps the files of all platforms.
 */
@ApiStatus.Internal
class PluginNativeFilesTarget(@JvmField val os: List<OsFamily>?, @JvmField val arch: JvmArchitecture?) {
  companion object {
    /** Returns the target of [layout], built for [os] and [arch], or `null` if the native files go to the distribution. */
    internal fun of(layout: PluginLayout, os: OsFamily?, arch: JvmArchitecture?): PluginNativeFilesTarget? {
      val restrictions = layout.bundlingRestrictions
      return when {
        restrictions == PluginBundlingRestrictions.MARKETPLACE -> null
        restrictions.includeInDistribution == PluginDistribution.CROSS_PLATFORM_DIST_ONLY -> PluginNativeFilesTarget(os = null, arch = null)
        restrictions.supportedOs != OsFamily.ALL || restrictions.supportedArch != JvmArchitecture.ALL -> PluginNativeFilesTarget(
          os = os?.let { listOf(it) } ?: restrictions.supportedOs,
          arch = arch ?: restrictions.supportedArch.singleOrNull(),
        )
        else -> null
      }
    }
  }
}

private fun unpackNativeLibraries(
  sourceFile: Path,
  paths: List<String>,
  libDirPrefix: String,
  pluginLibDir: Path?,
  pluginTarget: PluginNativeFilesTarget?,
  dryRun: Boolean,
  context: BuildContext,
) {
  val signTool = context.proprietaryBuildTools.signTool
  val unsignedFiles = TreeMap<OsFamily, MutableList<Path>>()

  // Assumes that 'sourceFile' is in maven-like format: $name-$version$packaging (e.g. '.jar')
  // For now this is true for both Bazel and JPS-based builds
  val libName = getLibNameBySourceFile(sourceFile)
  val sourceFileName = sourceFile.name
  check(sourceFileName.startsWith("$libName-")) { "Unexpected source file name (should start with '$libName-'): $sourceFileName" }
  val libVersion = sourceFileName.removePrefix("$libName-").substringBeforeLast('.')
  val libDirName = context.productProperties.presignedNativeLibs.getOrDefault(libName, libName)
  val libDir = "$libDirPrefix/$libDirName"
  val isSignedInDistribution = libName in NATIVE_LIBS_SIGNED_IN_DISTRIBUTION

  // we need to keep async-profiler agents for all platforms to support remote target profiling,
  // as a suitable agent is copied to a remote machine
  val allPlatformsRequired = libName == "async-profiler"
  val targetPluginLibDir = pluginLibDir.takeIf { allPlatformsRequired || pluginTarget != null }
  val targetOs: Collection<OsFamily>?
  val targetArch: JvmArchitecture?
  if (targetPluginLibDir != null) {
    targetOs = if (allPlatformsRequired) null else pluginTarget!!.os
    targetArch = if (allPlatformsRequired) null else pluginTarget!!.arch
  }
  else if (!allPlatformsRequired && signTool.signNativeFileMode != SignNativeFileMode.PREPARE) {
    targetOs = context.options.targetOs
    targetArch = context.options.targetArch
  }
  else {
    if (context.options.targetOs.isNotEmpty()) {
      targetOs = context.options.targetOs
      targetArch = context.options.targetArch
    }
    else {
      targetOs = null
      targetArch = null
    }
  }

  val nativeFileMatcher = NativeFilesMatcher(paths, targetOs, targetArch)
  ZipFile.load(sourceFile).use { zipFile ->
    val tempDir = context.paths.tempDir.resolve(libName)
    Files.createDirectories(tempDir)
    while (true) {
      val match = nativeFileMatcher.findNext() ?: break
      val pathWithPackage = match.pathWithPrefix
      val path = match.path
      val fileName = path.substring(path.lastIndexOf('/') + 1)
      val os = match.osFamily
      val arch = match.arch

      val isPresigned = os != OsFamily.LINUX && fileName !in nonSignFiles && !isSignedInDistribution
      var file: Path? = if (!isPresigned || signTool.signNativeFileMode != SignNativeFileMode.ENABLED) {
        null
      }
      else {
        val presignedFile = signTool.getPresignedLibraryFile(path = path, libName = libName, libVersion = libVersion, context = context)
        presignedFile ?: error("Presigned file is not found. Path='$path', libName='$libName', libVersion='$libVersion'")
      }

      // add an executable flag for native packaged files without an extension on POSIX OS (as it can be executed directly, opposite to lib)
      val isExecutable = os != OsFamily.WINDOWS && !PathUtilRt.getFileName(path).contains('.')
      val relativePath = nativeLibraryRelativePath(libName = libName, arch = arch, fileName = fileName, path = path)
      val pluginFile = targetPluginLibDir?.resolve(libDirName)?.resolve(relativePath)
      if (file == null) {
        @Suppress("UNNECESSARY_NOT_NULL_ASSERTION")
        file = pluginFile ?: tempDir.resolve(path)!!
        if (!dryRun) {
          extractFileToDisk(file = file, zipFile = zipFile, pathWithPackage = pathWithPackage, isExecutable = isExecutable)
        }

        if (isPresigned) {
          unsignedFiles.computeIfAbsent(os) { mutableListOf() }.add(file)
        }
      }
      else if (pluginFile != null && !dryRun) {
        Files.createDirectories(pluginFile.parent)
        Files.copy(file, pluginFile)
        if (isExecutable && !isWindows) {
          Files.setPosixFilePermissions(pluginFile, posixExecutableFileAttribute.value())
        }
      }

      if (pluginFile == null) {
        context.addDistFile(
          DistFile(
            content = LocalDistFileContent(file = file, isExecutable = isExecutable),
            relativePath = "$libDir/$relativePath",
            os = os.takeUnless { allPlatformsRequired },
            arch = arch.takeUnless { allPlatformsRequired },
          )
        )
      }
    }
  }

  // a dry run extracts no file, so it has nothing to sign
  if (!dryRun && signTool.signNativeFileMode == SignNativeFileMode.PREPARE) {
    val versionOption = mapOf(SignTool.LIB_VERSION_OPTION_NAME to libVersion)
    taskScope {
      fork("signing macOS binaries") {
        unsignedFiles.get(OsFamily.MACOS)?.let {
          signMacBinaries(files = it, context = context, additionalOptions = versionOption, checkPermissions = false)
        }
      }
      fork("signing Windows binaries") {
        unsignedFiles.get(OsFamily.WINDOWS)?.let {
          @Suppress("SpellCheckingInspection")
          context.signFiles(
            it, BuildOptions.WIN_SIGN_OPTIONS + versionOption + persistentMapOf(
              "contentType" to "application/x-exe",
              "jsign_replace" to "true"
            )
          )
        }
      }
      join()
    }
  }
}

private fun extractFileToDisk(file: Path, zipFile: ZipFile, pathWithPackage: String, isExecutable: Boolean) {
  Files.createDirectories(file.parent)
  when {
    // add an executable flag for native packaged files without an extension on POSIX OS (as it can be executed directly, opposite to lib)
    isExecutable && !isWindows -> FileChannel.open(file, W_CREATE_NEW, posixExecutableFileAttribute)
    else -> FileChannel.open(file, W_CREATE_NEW)
  }.use { channel ->
    val byteBuffer = zipFile.getByteBuffer(pathWithPackage)!!
    try {
      while (byteBuffer.hasRemaining()) {
        channel.write(byteBuffer)
      }
    }
    finally {
      zipFile.releaseBuffer(byteBuffer)
    }
  }
}

/**
 * Represent CPU architecture for which native code was built.
 */
private enum class NativeFileArchitecture(@JvmField val jvmArch: JvmArchitecture?) {
  X_64(JvmArchitecture.x64),
  AARCH_64(JvmArchitecture.aarch64),

  // universal native file can be used by any platform
  UNIVERSAL(null);

  fun compatibleWithTarget(targetArch: JvmArchitecture?): Boolean {
    return targetArch == null || this == UNIVERSAL || targetArch == jvmArch
  }
}

@Suppress("SpellCheckingInspection")
private fun determineArch(os: OsFamily, path: CharSequence): NativeFileArchitecture? {
  // detect architecture from subfolders e.g. "linux-aarch64/libsqliteij.so"
  if (!path.contains("/")) {
    return when {
      path.contains("x64") || path.contains("x86_64") || path.contains("win64") -> X_64
      path.contains("aarch64") || path.contains("arm64") -> AARCH_64
      path == "icudtl.dat" -> UNIVERSAL
      else -> null
    }
  }

  val osAndArch = path.indexOf('/').takeIf { it != -1 }?.let { path.subSequence(0, it) } ?: return null
  return when {
    osAndArch.endsWith("-aarch64") || path.contains("/aarch64/") || osAndArch.contains("arm64") -> AARCH_64
    path.contains("x86-64") || path.contains("x86_64") || osAndArch.contains("x64") -> X_64
    os == OsFamily.MACOS && path.count { it == '/' } == 1 -> UNIVERSAL
    !osAndArch.contains('-') && path.count { it == '/' } == 1 -> X_64
    else -> null
  }
}

// each library has own implementation of handling path property
internal fun nativeLibraryRelativePath(libName: String, arch: JvmArchitecture?, fileName: String, path: String): String {
  when (libName) {
    "async-profiler" -> {
      return if (arch == null) fileName else "${arch.dirName}/$fileName"
    }
    "skiko-awt-runtime-all" -> {
      return fileName
    }
    else -> {
      return if (libName == "jna") "${arch!!.dirName}/$fileName" else path
    }
  }
}

/** The Maven artifact name of a library file: the dash-separated parts of the file name before the first part with a dot. */
@ApiStatus.Internal
fun getLibNameBySourceFile(sourceFile: Path): String {
  val fileName = sourceFile.fileName.toString()
  return fileName.split('-').takeWhile { !it.contains('.') }.joinToString(separator = "-")
}
