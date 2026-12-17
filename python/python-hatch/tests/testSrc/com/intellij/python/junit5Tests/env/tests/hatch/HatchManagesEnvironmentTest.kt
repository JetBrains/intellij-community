// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.env.tests.hatch

import com.intellij.idea.TestFor
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.platform.eel.provider.localEel
import com.intellij.python.hatch.HatchPyTool
import com.intellij.python.junit5Tests.framework.pyProjectFixture
import com.intellij.python.sdk.backend.evolution.PyEvoEnvironmentProvider
import com.intellij.python.sdk.common.PyEnvRef
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.sdk.add.v2.toFileSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * [PY-94984](https://youtrack.jetbrains.com/issue/PY-94984): Select existing gives an environment to Hatch when a file of the
 * project names its directory as the `path` of a Hatch environment. A project that does not configure Hatch keeps its
 * environments for pip, and runs no hatch.
 */
@Subsystems.Interpreters
@Components.Hatch
@Layers.Functional
@TestApplication
@TestFor(issues = ["PY-94984"])
internal class HatchManagesEnvironmentTest {
  private val pyProjectFixture = projectFixture().pyProjectFixture(tempPathFixture(prefix = "hatch-manages"))

  @Test
  fun `an environment at the path of a Hatch environment in pyproject toml is Hatch's`(): Unit = timeoutRunBlocking {
    writeProjectFile("pyproject.toml", """
      [project]
      name = "manages"
      version = "0.1.0"

      [tool.hatch.envs.test]
      path = ".hatch/test"
    """.trimIndent())

    assertThat(hatchEnvRefOf(venvAt(".hatch/test"))).isEqualTo(PyEnvRef("test"))
    assertThat(hatchEnvRefOf(venvAt(".venv"))).describedAs("no Hatch environment names this directory").isNull()
  }

  @Test
  fun `an environment at the path of a Hatch environment in hatch toml is Hatch's`(): Unit = timeoutRunBlocking {
    writeProjectFile("hatch.toml", """
      [envs.dev]
      path = "envs/dev"
    """.trimIndent())

    assertThat(hatchEnvRefOf(venvAt("envs/dev"))).isEqualTo(PyEnvRef("dev"))
  }

  @Test
  fun `a project that does not configure Hatch keeps its environments for pip`(): Unit = timeoutRunBlocking {
    writeProjectFile("pyproject.toml", """
      [project]
      name = "manages"
      version = "0.1.0"
    """.trimIndent())

    assertThat(hatchEnvRefOf(venvAt(".hatch/test"))).isNull()
  }

  @Test
  fun `a Hatch config whose environments are no tables claims nothing`(): Unit = timeoutRunBlocking {
    writeProjectFile("pyproject.toml", """
      [project]
      name = "manages"
      version = "0.1.0"

      [tool.hatch.envs]
      default = 1
    """.trimIndent())
    writeProjectFile("hatch.toml", """
      envs = "x"
    """.trimIndent())

    assertThat(hatchEnvRefOf(venvAt(".hatch/default"))).isNull()
  }

  /** The ref under which Hatch claims the environment of [pythonBinary], or `null` when it does not claim it. */
  private suspend fun hatchEnvRefOf(pythonBinary: Path): PyEnvRef? {
    val hatch = PyEvoEnvironmentProvider.EP_NAME.extensionList.single { it.tool.fusId == HatchPyTool.getInstance().fusId }
    return hatch.managedEnvRefOf(pyProjectFixture.get(), pythonBinary, localEel.toFileSystem())
  }

  /** The Python binary of an environment at [relativeDir] of the project. */
  private suspend fun venvAt(relativeDir: String): Path = withContext(Dispatchers.IO) {
    val home = pyProjectFixture.get().baseDir.resolve(relativeDir)
    home.resolve("pyvenv.cfg").also { it.parent.createDirectories() }.writeText("version = 3.12.4\n")
    // The layout of this OS: `Scripts` on Windows, `bin` elsewhere.
    val binary = if (SystemInfo.isWindows) home.resolve("Scripts").resolve("python.exe") else home.resolve("bin").resolve("python")
    binary.apply { parent.createDirectories(); writeText("") }
  }

  private suspend fun writeProjectFile(name: String, text: String) {
    withContext(Dispatchers.IO) {
      val file = pyProjectFixture.get().baseDir.resolve(name)
      file.writeText(text)
      LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file)
    }
  }
}
