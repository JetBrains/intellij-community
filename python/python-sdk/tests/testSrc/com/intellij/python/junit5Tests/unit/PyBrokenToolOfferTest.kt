// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit

import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.project.Project
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.python.junit5Tests.framework.pyModuleFixture
import com.intellij.python.junit5Tests.framework.pyProjectFixture
import com.intellij.python.pytools.backend.PyTool
import com.intellij.python.pytools.backend.PyToolProbeCache
import com.intellij.python.pytools.backend.setCustomExecutablePath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.extensionPointFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.jetbrains.python.PythonBinary
import com.jetbrains.python.PythonInfo
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.packaging.PyPackageName
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.sdk.configuration.CreateInterpreterInfo
import com.jetbrains.python.sdk.configuration.PyProjectSdkConfigurationExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeText

/** A tool that is installed and does not start gives no offer to make an environment, which would always fail. */
@DisabledOnOs(OS.WINDOWS, disabledReason = "The tool is a shell script")
@TestApplication
internal class PyBrokenToolOfferTest {
  private val projectPath = tempPathFixture(prefix = "project")
  private val projectFixture: TestFixture<Project> = projectFixture(projectPath)
  private val module = projectFixture.pyModuleFixture(projectPath, addPathToSourceRoot = true)
  private val pyProject by module.pyProjectFixture()

  @TempDir
  private lateinit var toolDir: Path

  private val testTool = object : PyTool {
    override val packageName: PyPackageName = PyPackageName.from("broken-offer-test-tool")
  }

  private val newEnv = CreateInterpreterInfo.WillCreateEnv("make an environment") { PyResult.localizedError("not used") }
  private val existingEnv = CreateInterpreterInfo.ExistingEnv(PythonInfo(LanguageLevel.PYTHON312), "use it") { PyResult.localizedError("not used") }

  @Volatile
  private var offer: CreateInterpreterInfo = newEnv

  private val configurator by extensionPointFixture(PyProjectSdkConfigurationExtension.EP_NAME) {
    object : PyProjectSdkConfigurationExtension {
      override val tool: PyTool = testTool
      override val potentialDependencyFiles: Set<String> = emptySet()
      override suspend fun checkEnvironmentAndPrepareSdkCreator(pyProject: PyProject, venvs: List<PythonBinary>): CreateInterpreterInfo = offer
    }
  }

  /** Stands for the plain venv, which any project can get. Its extension comes after [configurator]. */
  private val fallback by extensionPointFixture(PyProjectSdkConfigurationExtension.EP_NAME, LoadingOrder.LAST) {
    object : PyProjectSdkConfigurationExtension {
      override val tool: PyTool = object : PyTool {
        override val packageName: PyPackageName = PyPackageName.from("fallback-test-tool")
      }
      override val potentialDependencyFiles: Set<String> = emptySet()
      override suspend fun checkEnvironmentAndPrepareSdkCreator(pyProject: PyProject, venvs: List<PythonBinary>): CreateInterpreterInfo =
        CreateInterpreterInfo.WillCreateEnv("make another environment") { PyResult.localizedError("not used") }
    }
  }

  @BeforeEach
  fun registerConfigurator() {
    // The first access registers it.
    configurator
  }

  @AfterEach
  fun forgetTool() {
    testTool.setCustomExecutablePath(LocalEelDescriptor, null)
    PyToolProbeCache.getInstance().invalidate(LocalEelDescriptor)
  }

  @Test
  fun `a broken tool gives its settings and the cause`(): Unit = timeoutRunBlocking {
    installTool("echo Traceback >&2; echo 'No Python at Python311' >&2; exit 103")

    val broken = offered()

    assertThat(broken).isInstanceOf(CreateInterpreterInfo.BrokenTool::class.java)
    assertThat((broken as CreateInterpreterInfo.BrokenTool).reason)
      .isEqualTo("broken-offer-test-tool does not start: No Python at Python311")
  }

  @Test
  fun `a broken tool keeps the place of its offer`(): Unit = timeoutRunBlocking {
    fallback
    installTool("exit 103")

    val offers = PyProjectSdkConfigurationExtension.findAllSorted(pyProject, emptyList())
      .filter { it.configurator === configurator || it.configurator === fallback }

    assertThat(offers.map { it.configurator }).containsExactly(configurator, fallback)
    assertThat(offers.first().createSdkInfo).isInstanceOf(CreateInterpreterInfo.BrokenTool::class.java)
  }

  @Test
  fun `a tool that works keeps its offer`(): Unit = timeoutRunBlocking {
    installTool("echo broken-offer-test-tool 1.0")

    assertThat(offered()).isSameAs(newEnv)
  }

  @Test
  fun `an existing environment needs no tool`(): Unit = timeoutRunBlocking {
    installTool("exit 103")
    offer = existingEnv

    assertThat(offered()).isSameAs(existingEnv)
  }

  @Test
  fun `a tool that does not answer keeps its offer`(): Unit = timeoutRunBlocking {
    installTool("exec sleep 6")

    assertThat(offered()).isSameAs(newEnv)
  }

  private suspend fun offered(): CreateInterpreterInfo =
    PyProjectSdkConfigurationExtension.findAllSorted(pyProject, emptyList()).single { it.configurator === configurator }.createSdkInfo

  private fun installTool(body: String) {
    val executable = toolDir.resolve("tool")
    executable.writeText("#!/bin/sh\n$body\n")
    check(executable.toFile().setExecutable(true)) { "Cannot make $executable executable" }
    testTool.setCustomExecutablePath(LocalEelDescriptor, executable)
  }
}
