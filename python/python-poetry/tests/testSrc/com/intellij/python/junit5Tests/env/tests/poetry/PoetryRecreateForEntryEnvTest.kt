// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.env.tests.poetry

import com.intellij.python.pyproject.model.api.ModuleSdkState
import com.intellij.python.pyproject.model.api.SdkForModuleConfigInstruction
import com.intellij.python.pyproject.model.api.getModuleSdkState
import com.intellij.python.pyproject.model.evolution.setPythonInterpreter
import com.intellij.python.sdk.backend.PythonInterpreterKey
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.writeInterpreterEntryForTests
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.allure.Layers
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.python.community.impl.poetry.backend.PoetryPyTool
import com.intellij.python.community.impl.poetry.common.POETRY_TOOL_ID
import com.intellij.python.junit5Tests.framework.entryKeyOf
import com.intellij.python.junit5Tests.framework.env.PyEnvTestCase
import com.intellij.python.junit5Tests.framework.env.PythonBinaryPath
import com.intellij.python.junit5Tests.framework.env.RequiresPoetry
import com.intellij.python.junit5Tests.framework.pyProjectFixture
import com.intellij.python.junit5Tests.framework.recreateEnvironmentFor
import com.intellij.python.pyproject.PY_PROJECT_TOML
import com.intellij.python.sdk.backend.removeTestInterpreterFromOpenProjects
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.jetbrains.python.PythonBinary
import com.jetbrains.python.project.name
import com.jetbrains.python.sdk.configuration.CreateInterpreterInfo
import com.jetbrains.python.sdk.configuration.CreateSdkInfoWithTool
import com.jetbrains.python.sdk.configuration.createInterpreter
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.pathString
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The poetry configurator makes the gone in-project environment of an entry in the `.venv` of the project. */
@Subsystems.Interpreters
@Components.Poetry
@Layers.Functional
@PyEnvTestCase
@RequiresPoetry
internal class PoetryRecreateForEntryEnvTest {
  private val modulePathFixture = tempPathFixture(prefix = "poetry-recreate")
  private val pyProject by projectFixture().pyProjectFixture(modulePathFixture)

  @Test
  // The parameter makes the env extension create the environment, which sets the path of poetry.
  fun `a gone in-project poetry environment is made again in the project`(@PythonBinaryPath python: PythonBinary): Unit = timeoutRunBlocking(5.minutes) {
    writeToml()
    val key = entryKeyOf(pyProject, PoetryPyTool.getInstance().fusId, "in-project")

    val interpreter = recreateEnvironmentFor(POETRY_TOOL_ID, pyProject, key)
    try {
      assertNamedByEntry(interpreter, key)
      assertThat(pyProject.baseDir.resolve(".venv")).isDirectory()
    }
    finally {
      removeTestInterpreterFromOpenProjects(interpreter)
    }
  }

  /**
   * [PY-94541](https://youtrack.jetbrains.com/issue/PY-94541): a copy of a project keeps the entry and the record of the
   * original, but poetry names its cache environment by a hash of the project path, so it knows no environment for the
   * new directory. The module offers to make the environment again, and the offer gives the interpreter of the entry.
   * Nothing makes the environment without the user.
   */
  @Test
  // The parameter makes the env extension create the environment, which sets the path of poetry.
  fun `a copied project offers to make its poetry cache environment again`(@PythonBinaryPath python: PythonBinary): Unit = timeoutRunBlocking(5.minutes) {
    writeToml()
    // The cache environments of this project go to a folder of the test, not to the cache of poetry on this machine.
    val envsDir = pyProject.baseDir.resolve(".poetry-envs")
    withContext(Dispatchers.IO) {
      pyProject.baseDir.resolve("poetry.toml").writeText("""
        [virtualenvs]
        in-project = false
        path = "${envsDir.invariantSeparatorsPathString}"
      """.trimIndent())
    }
    val version = pythonVersionOf(python)
    val key = entryKeyOf(pyProject, PoetryPyTool.getInstance().fusId, "py$version")
    val originalEnv = pyProject.baseDir.resolveSibling("original-envs").resolve("original-0kKO1pLb-py$version")
    pyProject.residesOnModule.writeInterpreterEntryForTests(key, "Python $version.0", listOf(originalEnv.toString()))

    val offer = recreateOfferOf(pyProject.getModuleSdkState(fresh = true))
    assertThat(offer.toolId).isEqualTo(POETRY_TOOL_ID)
    val creator = offer.createSdkInfo
    check(creator is CreateInterpreterInfo.WillCreateEnv) { "A gone environment is made, so the offer writes files, got $creator" }
    assertThat(envsDir).describedAs("the offer makes nothing until the user takes it").doesNotExist()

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

  private suspend fun writeToml() {
    val toml = pyProject.baseDir.resolve(PY_PROJECT_TOML)
    withContext(Dispatchers.IO) {
      toml.writeText("""
        [tool.poetry]
        name = "recreate"
        version = "0.1.0"
        description = ""
        authors = []
        package-mode = false

        [tool.poetry.dependencies]
        python = ">=3.8"
      """.trimIndent())
      LocalFileSystem.getInstance().refreshAndFindFileByNioFile(toml)
    }
  }

  /** The `major.minor` version of [python], as the name of a poetry cache environment holds it. */
  private suspend fun pythonVersionOf(python: PythonBinary): String = withContext(Dispatchers.IO) {
    val process = ProcessBuilder(python.pathString, "-c", "import sys; print('%d.%d' % sys.version_info[:2])").start()
    val output = process.inputStream.bufferedReader().readText().trim()
    check(process.waitFor() == 0 && output.isNotEmpty()) { "$python gave no version" }
    output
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
