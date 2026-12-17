// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build

import kotlinx.collections.immutable.PersistentMap
import java.nio.file.Path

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
   * Signs unsigned macOS native binaries inside [archive] in place.
   * Returns `true` when this tool handled the archive, or `false` to fall back to [signFiles].
   */
  fun signNativeArchive(archive: Path, context: BuildContext): Boolean = false

  /**
   * Signs unsigned macOS native binaries inside [library] and writes signed entries to [overlay].
   * Returns `true` when this tool handled the library, or `false` to fall back to [signFiles].
   */
  fun signNativeLibraryOverlay(library: Path, overlay: Path, context: BuildContext): Boolean = false
}

enum class SignNativeFileMode {
  PREPARE, ENABLED, DISABLED
}
