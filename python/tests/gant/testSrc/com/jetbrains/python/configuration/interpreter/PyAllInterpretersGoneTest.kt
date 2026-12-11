// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.configuration.interpreter

import com.intellij.idea.TestFor
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.util.SystemInfo
import com.intellij.python.junit5Tests.framework.env.pythonInterpreterForTests
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.PythonInterpreterRegistry
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKeyAppLevel
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.sdk.PythonSdkAdditionalData
import com.jetbrains.python.sdk.PythonSdkType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.pathString
import kotlin.io.path.writeText

/** All Interpreters offers to remove an interpreter whose environment is not found, when no project uses it. */
@Subsystems.Interpreters
@Layers.Functional
@RegistryKeyAppLevel(key = "python.interpreter.library.entries", value = "true")
@TestApplication
@TestFor(issues = ["PY-94850"])
internal class PyAllInterpretersGoneTest {
  private val projectFixture = projectFixture()
  private val envPath = tempPathFixture(prefix = "env")

  @OptIn(ExperimentalPathApi::class)
  @Test
  fun `an interpreter whose environment is deleted is gone, unless a project uses it`(): Unit = timeoutRunBlocking {
    val venv = envPath.get().resolve(".venv")
    val interpreter = createInterpreter(venv)
    assertThat(goneInterpreters(listOf(row(interpreter, inUse = false)))).isEmpty()

    venv.deleteRecursively()
    val refreshed = PythonInterpreterRegistry.getInstance(projectFixture.get()).allInterpreters(forceRefresh = true)
      .single { it.ownerDir == interpreter.ownerDir && it.ref == interpreter.ref }

    val unused = row(refreshed, inUse = false)
    assertThat(goneInterpreters(listOf(unused, row(refreshed, inUse = true)))).containsExactly(unused)
  }

  private fun row(interpreter: PythonInterpreter, inUse: Boolean) = PyInterpreterRow(interpreter, inUse, owner = "project")

  /** An interpreter of a virtual environment in [venv], which the project owns. */
  private suspend fun createInterpreter(venv: Path): PythonInterpreter {
    val project = projectFixture.get()
    venv.resolve("pyvenv.cfg").also { it.parent.createDirectories() }.writeText("version_info = 3.12.4")
    // The detection of a virtual environment needs its library root.
    venv.resolve("lib").resolve("python3.12").createDirectories()
    val binary = venv.resolve(if (SystemInfo.isWindows) "Scripts" else "bin").createDirectories()
      .resolve(if (SystemInfo.isWindows) "python.exe" else "python")
    binary.writeText("")
    if (!SystemInfo.isWindows) Files.setPosixFilePermissions(binary, PosixFilePermissions.fromString("rwxr-xr-x"))

    val sdk = ProjectJdkTable.getInstance().createSdk("venv", PythonSdkType.getInstance())
    val projectDir = Path.of(checkNotNull(project.basePath))
    edtWriteAction {
      val modificator = sdk.sdkModificator
      modificator.homePath = binary.pathString
      modificator.sdkAdditionalData = PythonSdkAdditionalData(null, projectDir).apply { associatedModulePath = projectDir.pathString }
      modificator.commitChanges()
    }
    return sdk.pythonInterpreterForTests(project)
  }
}
