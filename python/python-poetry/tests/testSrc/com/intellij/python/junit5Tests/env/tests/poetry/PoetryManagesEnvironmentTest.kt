// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.env.tests.poetry

import com.intellij.idea.TestFor
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.python.community.impl.poetry.backend.PoetryPyTool
import com.intellij.python.junit5Tests.framework.pyProjectFixture
import com.intellij.python.sdk.backend.evolution.ListedEnvironments
import com.intellij.python.sdk.backend.evolution.managedEnvironmentOf
import com.intellij.python.sdk.common.PyEnvRef
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.sdk.add.v2.toFileSystem
import com.jetbrains.python.sdk.poetry.POETRY_IN_PROJECT_ENV_REF
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * [PY-94984](https://youtrack.jetbrains.com/issue/PY-94984): Select existing gives the `.venv` of a project to poetry when
 * the project has a `poetry.lock`, however the `.venv` was made, as poetry uses it then. A `pyvenv.cfg` marker of another
 * tool wins.
 */
@Subsystems.Interpreters
@Components.Poetry
@Layers.Functional
@TestApplication
@TestFor(issues = ["PY-94984"])
internal class PoetryManagesEnvironmentTest {
  private val pyProject by projectFixture().pyProjectFixture(tempPathFixture(prefix = "poetry-manages"))

  @Test
  fun `a locked project gives its venv to poetry`(): Unit = timeoutRunBlocking {
    writeLock()
    val binary = venv("virtualenv = 20.0.0")

    val managed = checkNotNull(managedEnvironmentOf(pyProject, binary, binary.toFileSystem(), ::noListings)) { "Poetry must claim the .venv" }
    assertThat(managed.tool.fusId).isEqualTo(PoetryPyTool.getInstance().fusId)
    assertThat(managed.envRef).isEqualTo(PyEnvRef(POETRY_IN_PROJECT_ENV_REF))
  }

  @Test
  fun `a venv without a poetry lock stays pip's`(): Unit = timeoutRunBlocking {
    val binary = venv("virtualenv = 20.0.0")

    assertThat(managedEnvironmentOf(pyProject, binary, binary.toFileSystem(), ::noListings)).isNull()
  }

  @Test
  fun `a venv that the venv module made goes to poetry in a locked project`(): Unit = timeoutRunBlocking {
    writeLock()
    val binary = venv("include-system-site-packages = false")

    assertThat(managedEnvironmentOf(pyProject, binary, binary.toFileSystem(), ::noListings)?.tool?.fusId)
      .isEqualTo(PoetryPyTool.getInstance().fusId)
  }

  @Test
  fun `a uv venv is uv's also with a poetry lock`(): Unit = timeoutRunBlocking {
    writeLock()
    val binary = venv("uv = 0.9.0")

    assertThat(managedEnvironmentOf(pyProject, binary, binary.toFileSystem(), ::noListings)?.tool?.fusId).isNotEqualTo(PoetryPyTool.getInstance().fusId)
  }

  private suspend fun writeLock() {
    val lock = pyProject.baseDir.resolve("poetry.lock")
    withContext(Dispatchers.IO) {
      lock.writeText("")
      LocalFileSystem.getInstance().refreshAndFindFileByNioFile(lock)
    }
  }

  /** The `.venv` of the project, whose `pyvenv.cfg` holds [line], and its Python binary. */
  private suspend fun venv(line: String): Path = withContext(Dispatchers.IO) {
    val root = pyProject.baseDir.resolve(".venv")
    root.createDirectories().resolve("pyvenv.cfg").writeText("home = /usr/bin\nversion = 3.12.4\n$line\n")
    // The layout of this OS: `Scripts` on Windows, `bin` elsewhere.
    val binary = if (SystemInfo.isWindows) root.resolve("Scripts").resolve("python.exe") else root.resolve("bin").resolve("python")
    binary.apply { parent.createDirectories(); writeText("") }
  }

  /** The file rule of poetry decides alone here, so no tool lists anything. */
  private fun noListings(): ListedEnvironments = ListedEnvironments(emptyMap())
}
