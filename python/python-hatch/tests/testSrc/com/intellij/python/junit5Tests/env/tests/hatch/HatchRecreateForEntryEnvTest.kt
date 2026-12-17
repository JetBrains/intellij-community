// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.env.tests.hatch

import com.intellij.python.pyproject.model.api.ModuleSdkState
import com.intellij.python.pyproject.model.api.SdkForModuleConfigInstruction
import com.intellij.python.pyproject.model.api.getModuleSdkState
import com.intellij.python.pyproject.model.evolution.setPythonInterpreter
import com.intellij.python.sdk.backend.PythonInterpreterKey
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.PythonInterpreterRegistry
import com.intellij.python.sdk.backend.evolution.ListedEnvironments
import com.intellij.python.sdk.backend.evolution.managedEnvironmentOf
import com.intellij.python.sdk.backend.writeInterpreterEntryForTests
import com.intellij.python.sdk.common.PyEnvRef
import com.intellij.python.sdk.common.PyInterpreterRef
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.allure.Layers
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.python.hatch.HatchPyTool
import com.intellij.python.junit5Tests.framework.entryKeyOf
import com.intellij.python.junit5Tests.framework.env.PyEnvTestCase
import com.intellij.python.junit5Tests.framework.env.PythonBinaryPath
import com.intellij.python.junit5Tests.framework.pyProjectFixture
import com.intellij.python.junit5Tests.framework.recreateEnvironmentFor
import com.intellij.python.pyproject.PY_PROJECT_TOML
import com.intellij.python.sdk.backend.removeTestInterpreterFromOpenProjects
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.jetbrains.python.PythonBinary
import com.jetbrains.python.project.name
import com.jetbrains.python.project.project
import com.jetbrains.python.sdk.add.v2.toFileSystem
import com.jetbrains.python.sdk.configuration.CreateInterpreterInfo
import com.jetbrains.python.sdk.configuration.CreateSdkInfoWithTool
import com.jetbrains.python.sdk.configuration.createInterpreter
import com.jetbrains.python.venvReader.VirtualEnvReader
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The hatch configurator makes the gone environment of an entry by its name. The project places that environment in
 * itself with the `path` option, so the test leaves nothing in the data directory of hatch.
 */
@Subsystems.Interpreters
@Components.Hatch
@Layers.Functional
@PyEnvTestCase
internal class HatchRecreateForEntryEnvTest {
  private val modulePathFixture = tempPathFixture(prefix = "hatch-recreate")
  private val pyProject by projectFixture().pyProjectFixture(modulePathFixture)

  @Test
  fun `a gone hatch environment is made again by its name`(@PythonBinaryPath python: PythonBinary): Unit = timeoutRunBlocking(5.minutes) {
    withHatchOf(python) {
      writeToml("test")
      val key = entryKeyOf(pyProject, HatchPyTool.getInstance().fusId, "test")

      val interpreter = recreateEnvironmentFor(HatchPyTool.getInstance(), pyProject, key)
      try {
        assertNamedByEntry(interpreter, key)
        assertThat(pyProject.baseDir.resolve(".hatch").resolve("test")).isDirectory()
      }
      finally {
        removeTestInterpreterFromOpenProjects(interpreter)
      }
    }
  }

  /**
   * [PY-94984](https://youtrack.jetbrains.com/issue/PY-94984): Select existing gives a created Hatch environment to Hatch,
   * under the name of the environment, and Hatch builds the interpreter from that name.
   */
  @Test
  fun `a created hatch environment is claimed by hatch under its name`(@PythonBinaryPath python: PythonBinary): Unit = timeoutRunBlocking(5.minutes) {
    withHatchOf(python) {
      writeToml("test")
      val key = entryKeyOf(pyProject, HatchPyTool.getInstance().fusId, "test")
      removeTestInterpreterFromOpenProjects(recreateEnvironmentFor(HatchPyTool.getInstance(), pyProject, key))
      val binary = checkNotNull(VirtualEnvReader().findPythonInPythonRoot(pyProject.baseDir.resolve(".hatch").resolve("test")))

      val managed = checkNotNull(managedEnvironmentOf(pyProject, binary, binary.toFileSystem()) { ListedEnvironments(emptyMap()) }) { "Hatch must claim the environment" }
      assertThat(managed.tool.fusId).isEqualTo(HatchPyTool.getInstance().fusId)
      assertThat(managed.envRef).isEqualTo(PyEnvRef("test"))

      val interpreter = PythonInterpreterRegistry.getInstance(pyProject.project)
        .build(pyProject, PyInterpreterRef.native(managed.tool.fusId, managed.envRef)).orThrow()
      try {
        assertNamedByEntry(interpreter, key)
      }
      finally {
        removeTestInterpreterFromOpenProjects(interpreter)
      }
    }
  }

  /**
   * [PY-94541](https://youtrack.jetbrains.com/issue/PY-94541): a copy of a project keeps the entry and the record of the
   * original, but hatch knows no environment for the new directory. The module offers to make the environment again,
   * and the offer gives the interpreter of the entry. Nothing makes the environment without the user.
   */
  @Test
  fun `a copied project offers to make its hatch environment again`(@PythonBinaryPath python: PythonBinary): Unit = timeoutRunBlocking(5.minutes) {
    withHatchOf(python) {
      writeToml("default")
      val key = entryKeyOf(pyProject, HatchPyTool.getInstance().fusId, "default")
      val originalDir = pyProject.baseDir.resolveSibling("original")
      pyProject.residesOnModule.writeInterpreterEntryForTests(key, "Python 3.14.0", listOf(originalDir.resolve("src").toString()))

      val offer = recreateOfferOf(pyProject.getModuleSdkState(fresh = true))
      assertThat(offer.configurator.tool).isEqualTo(HatchPyTool.getInstance())
      val creator = offer.createSdkInfo
      check(creator is CreateInterpreterInfo.WillCreateEnv) { "A gone environment is made, so the offer writes files, got $creator" }
      assertThat(pyProject.baseDir.resolve(".hatch").resolve("default"))
        .describedAs("the offer makes nothing until the user takes it")
        .doesNotExist()

      // What the widget does with the offer: it makes the environment, and sets the interpreter that comes out.
      val interpreter = creator.createInterpreter(pyProject.name).orThrow()
      try {
        assertNamedByEntry(interpreter, key)
        pyProject.setPythonInterpreter(interpreter).orThrow()
        assertThat(pyProject.getModuleSdkState(fresh = true)).isInstanceOf(ModuleSdkState.HasSdk::class.java)
      }
      finally {
        removeTestInterpreterFromOpenProjects(interpreter)
      }
    }
  }

  /** Writes a hatch project whose environment [envName] is in the project, so the test leaves nothing in the data directory of hatch. */
  private suspend fun writeToml(envName: String) {
    val toml = pyProject.baseDir.resolve(PY_PROJECT_TOML)
    withContext(Dispatchers.IO) {
      toml.writeText("""
        [project]
        name = "recreate"
        version = "0.1.0"

        [tool.hatch.envs.$envName]
        path = ".hatch/$envName"
      """.trimIndent())
      LocalFileSystem.getInstance().refreshAndFindFileByNioFile(toml)
    }
  }

  private fun recreateOfferOf(state: ModuleSdkState): CreateSdkInfoWithTool {
    check(state is ModuleSdkState.Unavailable) { "The environment of the copy is not there, so the entry is unavailable, got $state" }
    val instruction = state.sdkConfigInstruction
    check(instruction is SdkForModuleConfigInstruction.CreateSdkInfoWrapper) { "The module must offer to make the environment again, got $instruction" }
    return instruction.createSdkInfoWithTool
  }

  /** The interpreter that comes out keeps the key that the entry names, so the pick does not rewrite the entry. */
  private fun assertNamedByEntry(interpreter: PythonInterpreter, key: PythonInterpreterKey) {
    assertThat(interpreter.ref)
      .describedAs("the environment is made where the entry names it, so its interpreter has the ref of the entry")
      .isEqualTo(key.ref)
    assertThat(interpreter.ownerDir).isEqualTo(key.ownerDir)
  }
}
