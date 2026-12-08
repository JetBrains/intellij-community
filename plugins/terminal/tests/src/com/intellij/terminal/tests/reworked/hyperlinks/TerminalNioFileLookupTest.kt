// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.hyperlinks

import com.intellij.platform.eel.EelPlatform
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.provider.asEelPath
import com.intellij.platform.testFramework.junit5.eel.params.api.EelHolder
import com.intellij.terminal.backend.hyperlinks.filter.TerminalFileKind
import com.intellij.terminal.backend.hyperlinks.filter.TerminalNioFileLookup
import com.intellij.terminal.tests.eel.TerminalTestApplicationWithEel
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import java.nio.file.Files
import java.nio.file.Path

@TerminalTestApplicationWithEel
@ParameterizedClass
internal class TerminalNioFileLookupTest(private val eelHolder: EelHolder) {

  private val tempDir: Path by tempPathFixture()

  private val lookup = TerminalNioFileLookup()

  @Test
  fun `regular file`() {
    val file = Files.createFile(tempDir.resolve("file.txt"))
    assertThat(lookup.lookup(file.asEelPath())).isEqualTo(TerminalFileKind.FILE)
  }

  @Test
  fun `existing directory`() {
    val directory = Files.createDirectory(tempDir.resolve("dir"))
    assertThat(lookup.lookup(directory.asEelPath())).isEqualTo(TerminalFileKind.DIRECTORY)
  }

  @Test
  fun `missing file`() {
    val missing = tempDir.resolve("missing.txt")
    assertThat(lookup.lookup(missing.asEelPath())).isNull()
  }

  @Test
  fun `symbolic link to a directory is followed`() {
    when (eelHolder.eel.platform) {
      is EelPlatform.Posix -> Unit
      is EelPlatform.Windows -> Assumptions.abort("Symbolic links need privileges on Windows")
    }
    val target = Files.createDirectory(tempDir.resolve("target"))
    val link = tempDir.resolve("link")
    Files.createSymbolicLink(link, target)
    assertThat(lookup.lookup(link.asEelPath())).isEqualTo(TerminalFileKind.DIRECTORY)
  }

  @Test
  fun `symbolic link to a regular file is followed`() {
    when (eelHolder.eel.platform) {
      is EelPlatform.Posix -> Unit
      is EelPlatform.Windows -> Assumptions.abort("Symbolic links need privileges on Windows")
    }
    val target = Files.createFile(tempDir.resolve("target.txt"))
    val link = tempDir.resolve("link.txt")
    Files.createSymbolicLink(link, target)
    assertThat(lookup.lookup(link.asEelPath())).isEqualTo(TerminalFileKind.FILE)
  }

  @Test
  fun `device is not a regular file`() {
    when (eelHolder.eel.platform) {
      is EelPlatform.Posix -> Unit
      is EelPlatform.Windows -> Assumptions.abort("/dev/null is a POSIX device")
    }
    val path = EelPath.parse("/dev/null", eelHolder.eel.descriptor)
    assertThat(lookup.lookup(path)).isEqualTo(TerminalFileKind.OTHER)
  }

  @Test
  fun `environment without a NIO file system has no files`() {
    val path = EelPath.parse("/some/file.txt", TestEelDescriptor.POSIX)
    assertThat(lookup.lookup(path)).isNull()
  }
}
