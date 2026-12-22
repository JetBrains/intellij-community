// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit.pytools

import com.intellij.openapi.vfs.VirtualFile
import com.intellij.python.pytools.frontend.ui.configuration.findChooserStartFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile

/**
 * The folder icon of `Settings | Python | Tools | External Tools` and `| Package Managers` opens the file chooser at the
 * row's current path, not at the project directory. [findChooserStartFile] picks the file that the chooser preselects.
 */
@TestApplication
internal class PyToolChooserStartFileTest {
  private val tempDir = tempPathFixture()

  @Test
  fun `an existing executable is preselected itself`() {
    val executable = tempDir.get().resolve("Scripts").createDirectories().resolve("uv.exe").createFile()

    assertEquals(executable.toRealPath(), findChooserStartFile(executable.toString())?.realPath())
  }

  @Test
  fun `a deleted executable preselects its nearest existing parent`() {
    val scripts = tempDir.get().resolve("Scripts").createDirectories()

    assertEquals(scripts.toRealPath(), findChooserStartFile(scripts.resolve("gone").resolve("uv.exe").toString())?.realPath())
  }

  @Test
  fun `no path preselects nothing`() {
    assertNull(findChooserStartFile(null))
    assertNull(findChooserStartFile(""))
    assertNull(findChooserStartFile("   "))
  }

  @Test
  fun `a path of which only the root exists preselects nothing`() {
    val root = tempDir.get().root

    assertNull(findChooserStartFile(root.resolve("no-such-dir-of-a-pytools-test").resolve("uv.exe").toString()))
  }

  private fun VirtualFile.realPath(): Path = toNioPath().toRealPath()
}
