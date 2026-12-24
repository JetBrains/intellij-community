// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.env.tests.uv

import com.intellij.python.community.execService.Args
import com.intellij.python.community.execService.ExecService
import com.intellij.python.community.execService.asBinToExec
import com.intellij.python.community.execService.execGetStdout
import com.intellij.python.junit5Tests.framework.entryKeyOf
import com.intellij.python.junit5Tests.framework.env.PyEnvTestCase
import com.intellij.python.junit5Tests.framework.env.PythonBinaryPath
import com.intellij.python.junit5Tests.framework.env.RequiresUv
import com.intellij.python.junit5Tests.framework.pyProjectFixture
import com.intellij.python.pyproject.PY_PROJECT_TOML
import com.intellij.python.sdk.backend.PIP_MANAGER
import com.intellij.python.sdk.backend.removeTestInterpreterFromOpenProjects
import com.intellij.python.uv.backend.UvPyTool
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.jetbrains.python.PythonBinary
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.getOrThrow
import com.jetbrains.python.sdk.configuration.CreateInterpreterInfo
import com.jetbrains.python.sdk.configuration.PyProjectSdkConfigurationExtension
import com.jetbrains.python.sdk.configuration.createInterpreter
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.io.path.createFile
import kotlin.io.path.pathString
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes

/** What the uv setup does with a `.venv` that is already there and that uv did not make. */
@Subsystems.Interpreters
@Components.Uv
@Layers.Functional
@PyEnvTestCase
@RequiresUv
internal class UvExistingVenvTest {
  private val modulePathFixture = tempPathFixture(prefix = "uv-existing-venv")
  private val pyProject by projectFixture().pyProjectFixture(modulePathFixture)

  @Test
  fun `the uv setup uses a venv that python made`(@PythonBinaryPath python: PythonBinary): Unit = timeoutRunBlocking(5.minutes) {
    val marker = makeProjectWithVenv(python)

    val uvOption = PyProjectSdkConfigurationExtension.findAllSorted(pyProject).single { it.configurator.tool == UvPyTool.getInstance() }
    val info = uvOption.createSdkInfo
    check(info is CreateInterpreterInfo.WillCreateEnv) { "uv did not make the environment, so uv does not claim it, got $info" }
    val interpreter = info.createInterpreter(pyProject.name).orThrow()
    try {
      assertThat(interpreter.ref).isEqualTo(entryKeyOf(pyProject, UvPyTool.getInstance().fusId, ".venv").ref)
      assertThat(marker).describedAs("the setup keeps the content of the environment").exists()
    }
    finally {
      removeTestInterpreterFromOpenProjects(interpreter)
    }
  }

  @Test
  fun `a venv that python made is offered as a plain venv first`(@PythonBinaryPath python: PythonBinary): Unit =
    timeoutRunBlocking(5.minutes) {
      makeProjectWithVenv(python)

      val tools = PyProjectSdkConfigurationExtension.findAllSorted(pyProject).map { it.configurator.tool.fusId }

      assertThat(tools).startsWith(PIP_MANAGER).contains(UvPyTool.getInstance().fusId)
    }

  /** Makes a project with a `.venv` of `python -m venv`, and returns a file in that `.venv`. */
  private suspend fun makeProjectWithVenv(python: PythonBinary): Path {
    pyProject.baseDir.resolve(PY_PROJECT_TOML).writeText("[project]\nname = \"existing-venv\"\nversion = \"0.1.0\"\n")
    val venv = pyProject.baseDir.resolve(".venv")
    ExecService().execGetStdout(python.asBinToExec(), Args("-m", "venv", "--without-pip", venv.pathString)).getOrThrow()
    return venv.resolve("marker.txt").createFile()
  }
}
