// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build

import kotlinx.collections.immutable.PersistentMap
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * Implement this interface and pass the implementation to [ProprietaryBuildTools] constructor to sign the product's files.
 */
interface SignTool {
  companion object {
    const val LIB_VERSION_OPTION_NAME: String = "libVersion"
  }

  /**
   * Describes address and credentials of the macOS machine which should be used to sign and build DMG images.
   * When `null`, only SIT archives will be built.
   */
  val macOsCodesignIdentity: MacOsCodesignIdentity?

  val signNativeFileMode: SignNativeFileMode

  fun signFiles(files: List<Path>, context: BuildContext?, options: PersistentMap<String, String>)

  fun signFilesWithGpg(files: List<Path>, context: BuildContext)

  /**
   * Returns `null` if failed to download and error is not fatal.
   */
  fun getPresignedLibraryFile(path: String, libName: String, libVersion: String, context: BuildContext): Path?

  fun commandLineClient(context: BuildContext, os: OsFamily, arch: JvmArchitecture): Path?

  /**
   * Signs unsigned macOS native binaries inside [library] and writes an overlay archive with the signed entries to [out].
   */
  fun signNativeJar(library: Path, out: Path, context: BuildContext) {
    throw UnsupportedOperationException("${this::class.java.name} does not support signNativeJar")
  }

  /**
   * Signs the application inside the macOS [archive] and writes the signed archive to [out]. [options] are the options of the signing service.
   */
  fun signMacArchive(archive: Path, out: Path, options: PersistentMap<String, String>, context: BuildContext) {
    Files.copy(archive, out, StandardCopyOption.REPLACE_EXISTING)
    signFiles(files = listOf(out), context = context, options = options)
  }

  /**
   * Signs unsigned and forced native binaries in place across [directories].
   */
  fun signHome(
    directories: List<Path>,
    kinds: SignHomeKinds,
    forcePaths: List<Path> = emptyList(),
    context: BuildContext,
  ) {
    throw UnsupportedOperationException("${this::class.java.name} does not support signHome")
  }
}

enum class SignHomeKinds {
  MAC, WINDOWS
}

enum class SignNativeFileMode {
  PREPARE, ENABLED, DISABLED
}
