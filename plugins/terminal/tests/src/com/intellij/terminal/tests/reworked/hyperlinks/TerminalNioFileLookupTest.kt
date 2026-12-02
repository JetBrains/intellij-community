// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.hyperlinks

import com.intellij.openapi.util.SystemInfo
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.terminal.backend.hyperlinks.filter.TerminalFileKind
import com.intellij.terminal.backend.hyperlinks.filter.TerminalNioFileLookup
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

internal class TerminalNioFileLookupTest {

  @TempDir
  lateinit var tempDir: Path

  private val lookup = TerminalNioFileLookup()

  private fun localPath(file: File): EelPath = EelPath.parse(file.absolutePath, LocalEelDescriptor)

  @Test
  fun `regular file`() {
    val file = Files.createFile(tempDir.resolve("file.txt")).toFile()
    assertThat(lookup.lookup(localPath(file))).isEqualTo(TerminalFileKind.FILE)
  }

  @Test
  fun `existing directory`() {
    val directory = Files.createDirectory(tempDir.resolve("dir")).toFile()
    assertThat(lookup.lookup(localPath(directory))).isEqualTo(TerminalFileKind.DIRECTORY)
  }

  @Test
  fun `missing file`() {
    val missing = File(tempDir.toFile(), "missing.txt")
    assertThat(lookup.lookup(localPath(missing))).isNull()
  }

  @Test
  fun `symbolic link to a directory is followed`() {
    Assumptions.assumeFalse(SystemInfo.isWindows, "symbolic links need privileges on Windows")
    val target = Files.createDirectory(tempDir.resolve("target")).toFile()
    val link = File(tempDir.toFile(), "link")
    Files.createSymbolicLink(link.toPath(), target.toPath())
    assertThat(lookup.lookup(localPath(link))).isEqualTo(TerminalFileKind.DIRECTORY)
  }

  @Test
  fun `symbolic link to a regular file is followed`() {
    Assumptions.assumeFalse(SystemInfo.isWindows, "symbolic links need privileges on Windows")
    val target = Files.createFile(tempDir.resolve("target.txt")).toFile()
    val link = File(tempDir.toFile(), "link.txt")
    Files.createSymbolicLink(link.toPath(), target.toPath())
    assertThat(lookup.lookup(localPath(link))).isEqualTo(TerminalFileKind.FILE)
  }

  @Test
  fun `device is not a regular file`() {
    Assumptions.assumeFalse(SystemInfo.isWindows, "/dev/null is a Unix device")
    val path = EelPath.parse("/dev/null", LocalEelDescriptor)
    assertThat(lookup.lookup(path)).isEqualTo(TerminalFileKind.OTHER)
  }

  @Test
  fun `environment without a NIO file system has no files`() {
    val path = EelPath.parse("/some/file.txt", TestEelDescriptor.POSIX)
    assertThat(lookup.lookup(path)).isNull()
  }
}
