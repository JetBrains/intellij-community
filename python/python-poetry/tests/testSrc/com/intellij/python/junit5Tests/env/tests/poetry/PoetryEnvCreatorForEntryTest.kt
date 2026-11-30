// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.env.tests.poetry

import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.allure.Layers
import com.intellij.python.community.impl.poetry.backend.PoetryPyTool
import com.intellij.python.community.impl.poetry.backend.PyPoetryBundle
import com.intellij.python.community.impl.poetry.common.POETRY_TOOL_ID
import com.intellij.python.junit5Tests.framework.entryKeyOf
import com.intellij.python.junit5Tests.framework.pyModuleFixture
import com.intellij.python.junit5Tests.framework.pyProjectFixture
import com.intellij.python.junit5Tests.framework.recreateIntentionOf
import com.intellij.python.pytools.common.FusId
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKeyAppLevel
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.openapi.vfs.VfsUtil
import com.jetbrains.python.poetry.sdk.configuration.PoetryEnvTarget
import com.jetbrains.python.poetry.sdk.configuration.poetryRecreateIntention
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import kotlin.io.path.writeText

/**
 * Which gone environments of an interpreter library entry the poetry configurator makes again, see
 * `PyProjectSdkConfigurationExtension.prepareSdkCreatorFor`. The creator is asked for, never called, so no tool runs.
 *
 * The text also says whether a Python gets installed, which depends on the Pythons of the machine. So a case here
 * accepts both texts of its target, and the cases of `poetryRecreateIntention` below check the choice itself.
 */
@Subsystems.Interpreters
@Components.Poetry
@Layers.Functional
@RegistryKeyAppLevel(key = "python.interpreter.library.entries", value = "true")
@TestApplication
internal class PoetryEnvCreatorForEntryTest {
  private val projectPath = tempPathFixture(prefix = "project")
  private val projectFixture = projectFixture(projectPath, openAfterCreation = true)
  private val module = projectFixture.pyModuleFixture(projectPath, addPathToSourceRoot = true)
  private val pyProject = module.pyProjectFixture()

  private val poetry: FusId get() = PoetryPyTool.getInstance().fusId

  @Test
  fun `poetry makes the in-project environment`(): Unit = timeoutRunBlocking {
    assertThat(intentionOf(poetry, "in-project")).isIn(textsOf(PoetryEnvTarget(inProject = true, pythonVersion = null)))
  }

  @Test
  fun `poetry makes the cache environment of a Python version`(): Unit = timeoutRunBlocking {
    assertThat(intentionOf(poetry, "py3.13")).isIn(textsOf(PoetryEnvTarget(inProject = false, pythonVersion = "3.13")))
  }

  @Test
  fun `the version of the entry stays when the project admits it`(): Unit = timeoutRunBlocking {
    writePyProjectToml(python = ">=3.12")

    assertThat(intentionOf(poetry, "py3.13")).isIn(textsOf(PoetryEnvTarget(inProject = false, pythonVersion = "3.13")))
  }

  @Test
  fun `a version that the project no longer admits is dropped`(): Unit = timeoutRunBlocking {
    // The project raised its requirement after the entry was written (PY-94498).
    writePyProjectToml(python = ">=3.14")

    assertThat(intentionOf(poetry, "py3.13"))
      .describedAs("the environment is made on a Python that the project admits, so the banner names no excluded version")
      .isIn(textsOf(PoetryEnvTarget(inProject = false, pythonVersion = null)))
  }

  @Test
  fun `the text says when a Python gets installed`() {
    val target = PoetryEnvTarget(inProject = false, pythonVersion = "3.13")

    assertThat(poetryRecreateIntention(target, installsPython = true))
      .describedAs("the machine has no Python 3.13, so the creation installs it, and the user reads that first")
      .isEqualTo(PyPoetryBundle.message("sdk.recreate.poetry.cache.environment.install", "3.13"))
    assertThat(poetryRecreateIntention(target, installsPython = false))
      .isEqualTo(PyPoetryBundle.message("sdk.recreate.poetry.cache.environment", "3.13"))
    assertThat(poetryRecreateIntention(PoetryEnvTarget(inProject = false, pythonVersion = null), installsPython = true))
      .isEqualTo(PyPoetryBundle.message("sdk.recreate.poetry.cache.environment.any.version.install"))
    assertThat(poetryRecreateIntention(PoetryEnvTarget(inProject = true, pythonVersion = null), installsPython = true))
      .isEqualTo(PyPoetryBundle.message("sdk.recreate.poetry.in.project.environment.install"))
  }

  @Test
  fun `poetry does not make an environment named by a path`(): Unit = timeoutRunBlocking {
    assertThat(intentionOf(poetry, "envs/other")).isNull()
  }

  /** The two texts of [target]: with and without the install of a Python. */
  private fun textsOf(target: PoetryEnvTarget): List<String> =
    listOf(poetryRecreateIntention(target, installsPython = false), poetryRecreateIntention(target, installsPython = true))

  /** Writes a poetry `pyproject.toml` whose Python requirement is [python], with the file in the VFS. */
  private suspend fun writePyProjectToml(python: String) {
    val file = projectPath.get().resolve("pyproject.toml")
    withContext(Dispatchers.IO) {
      file.writeText("[tool.poetry]\nname = \"p\"\nversion = \"0.1.0\"\n\n[tool.poetry.dependencies]\npython = \"$python\"\n")
      VfsUtil.findFile(file, true)
    } ?: error("No $file in VFS")
  }

  private suspend fun intentionOf(manager: FusId, envRef: String): String? =
    recreateIntentionOf(POETRY_TOOL_ID, pyProject.get(), entryKeyOf(pyProject.get(), manager, envRef))
}
