// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.openapi.Disposable
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.nio.file.Files
import java.nio.file.Path

/**
 * The UNC path of the local [path] through the administrative share of its drive, such as `\\localhost\C$\dir`.
 * The test is skipped when the share is not available, for example on an agent without administrative shares.
 */
internal fun localhostUncPath(path: Path): Path {
  val text = path.toAbsolutePath().toString()
  assumeTrue(text.length > 2 && text[1] == ':', "A path on a drive: $text")
  val unc = Path.of("\\\\localhost\\${text[0]}$" + text.substring(2))
  assumeTrue(Files.exists(unc), "The administrative share is available: $unc")
  return unc
}

/**
 * The virtual file of the local [file] through the administrative share, as a file on a network share.
 * The tests allow the access to the share until [disposable] is disposed. Call the function outside of a read action.
 */
internal fun localhostUncFile(file: VirtualFile, disposable: Disposable): VirtualFile {
  val unc = localhostUncPath(file.toNioPath())
  VfsRootAccess.allowRootAccess(disposable, unc.toString())
  return LocalFileSystem.getInstance().refreshAndFindFileByNioFile(unc)!!
}
