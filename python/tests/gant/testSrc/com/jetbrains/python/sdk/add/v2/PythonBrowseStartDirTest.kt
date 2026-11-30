// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk.add.v2

import com.intellij.idea.TestFor
import com.intellij.platform.eel.provider.asNioPath
import com.intellij.platform.eel.provider.localEel
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile

/** The chooser of a Python path opens in the project directory, and falls back to the home directory of the user. */
@TestApplication
@Subsystems.Interpreters
@Layers.Functional
@TestFor(issues = ["PY-89116"])
internal class PythonBrowseStartDirTest {
  private val fileSystem = EelFileSystem(localEel)
  private val home: Path = localEel.userInfo.home.asNioPath()

  @Test
  fun `the chooser opens in the project directory`(@TempDir tempDir: Path) {
    val projectDir = tempDir.resolve("project").createDirectories()

    assertThat(fileSystem.findBrowseStartDir(projectDir)?.toNioPath()).isEqualTo(projectDir)
  }

  @Test
  fun `the chooser opens in the home directory without a project directory`() {
    assertThat(fileSystem.findBrowseStartDir(null)?.toNioPath()).isEqualTo(home)
  }

  @Test
  fun `the chooser opens in the home directory when the project directory is missing`(@TempDir tempDir: Path) {
    assertThat(fileSystem.findBrowseStartDir(tempDir.resolve("missing"))?.toNioPath()).isEqualTo(home)
  }

  @Test
  fun `the chooser opens in the home directory when the path is a file`(@TempDir tempDir: Path) {
    val file = tempDir.resolve("python").createFile()

    assertThat(fileSystem.findBrowseStartDir(file)?.toNioPath()).isEqualTo(home)
  }
}
