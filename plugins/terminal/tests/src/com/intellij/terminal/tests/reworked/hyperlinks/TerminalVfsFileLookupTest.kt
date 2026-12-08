// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.hyperlinks

import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VFileProperty
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.eel.provider.asEelPath
import com.intellij.platform.testFramework.junit5.eel.params.api.EelHolder
import com.intellij.terminal.backend.hyperlinks.filter.TerminalFileKind
import com.intellij.terminal.backend.hyperlinks.filter.TerminalVfsFileLookup
import com.intellij.terminal.tests.eel.TerminalTestApplicationWithEel
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.nio.file.Files
import java.nio.file.Path

@TerminalTestApplicationWithEel
@ParameterizedClass
internal class TerminalVfsFileLookupTest(private val eelHolder: EelHolder) {

  private val tempDir: Path by tempPathFixture()

  @Test
  fun `regular file`() {
    val file = Files.createFile(tempDir.resolve("file.txt"))
    val localFileSystem = LocalFileSystem.getInstance()
    assertThat(localFileSystem.refreshAndFindFileByNioFile(file)).isNotNull()
    val eelPath = file.asEelPath()
    assertThat(eelPath.descriptor).isEqualTo(eelHolder.eel.descriptor)
    assertThat(TerminalVfsFileLookup(localFileSystem).lookup(eelPath)).isEqualTo(TerminalFileKind.FILE)
  }

  @Test
  fun `existing directory`() {
    val directory = Files.createDirectory(tempDir.resolve("dir"))
    val localFileSystem = LocalFileSystem.getInstance()
    assertThat(localFileSystem.refreshAndFindFileByNioFile(directory)).isNotNull()
    assertThat(TerminalVfsFileLookup(localFileSystem).lookup(directory.asEelPath())).isEqualTo(TerminalFileKind.DIRECTORY)
  }

  @Test
  fun `special file`() {
    val fifo = tempDir.resolve("fifo")
    val fileSystem: LocalFileSystem = mock()
    val virtualFile: VirtualFile = mock()
    whenever(virtualFile.isValid).thenReturn(true)
    whenever(virtualFile.isDirectory).thenReturn(false)
    whenever(virtualFile.`is`(VFileProperty.SPECIAL)).thenReturn(true)
    whenever(fileSystem.findFileByPathIfCached(fifo.toString())).thenReturn(virtualFile)
    assertThat(TerminalVfsFileLookup(fileSystem).lookup(fifo.asEelPath())).isEqualTo(TerminalFileKind.OTHER)
  }

  @Test
  fun `file not in the cache`() {
    val uncached = Files.createFile(tempDir.resolve("uncached.txt"))
    val missing = tempDir.resolve("missing.txt")
    val lookup = TerminalVfsFileLookup(LocalFileSystem.getInstance())
    assertThat(lookup.lookup(uncached.asEelPath())).isNull()
    assertThat(lookup.lookup(missing.asEelPath())).isNull()
  }
}
