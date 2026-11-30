// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit

import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.allure.Layers
import com.intellij.python.pytools.common.FusId
import com.intellij.python.sdk.backend.PySdkBundle
import com.intellij.python.sdk.backend.PythonInterpreterKey
import com.intellij.python.sdk.backend.PythonInterpreterRecords
import com.intellij.python.sdk.backend.asUnavailableItem
import com.intellij.python.sdk.common.PyEnvRef
import com.intellij.python.sdk.common.PyInterpreterRef
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The row of an interpreter that an interpreter library entry names while it is unavailable: it is named like the
 * interpreter, flagged `[invalid]`, and its reason names the environment and its manager. An env ref is a path for some
 * managers and a name for others, so the row reads it as neither. The reason says that the environment is gone only
 * when the record holds what a resolve writes, so a fresh checkout does not report a loss (PY-94472).
 */
@Subsystems.Interpreters
@Layers.Functional
@TestApplication
class PyUnavailableInterpreterItemTest {
  private val projectPath = tempPathFixture(prefix = "project")
  private val project = projectFixture(projectPath)

  @Test
  fun `the row names the environment and its manager`() {
    val item = key().asUnavailableItem(project.get())

    assertThat(item.ref).isEqualTo(key().ref)
    assertThat(item.name).isEqualTo("test")
    assertThat(item.description).isEqualTo("test")
    assertThat(item.problem?.marker).isEqualTo(PySdkBundle.message("python.sdk.problem.invalid"))
  }

  @Test
  fun `an environment that never resolved here is not on this machine`() {
    // The record that `ensureRecord` writes for an entry of a fresh checkout: no version and no `sys.path`.
    putRecord(version = null)

    val item = key().asUnavailableItem(project.get())

    assertThat(item.problem?.reason)
      .describedAs("nothing was resolved here, so nothing is gone")
      .isEqualTo(PySdkBundle.message("python.sdk.problem.environment.missing", "test", "hatch"))
  }

  @Test
  fun `an entry with no record is not on this machine`() {
    val item = key().asUnavailableItem(project.get())

    assertThat(item.problem?.reason)
      .describedAs("a key with no record was never resolved here either")
      .isEqualTo(PySdkBundle.message("python.sdk.problem.environment.missing", "test", "hatch"))
  }

  @Test
  fun `an environment that resolved before is gone`() {
    putRecord(version = "3.12.1")

    val item = key().asUnavailableItem(project.get())

    assertThat(item.problem?.reason)
      .describedAs("the record holds the version that a resolve wrote, so the environment was here")
      .isEqualTo(PySdkBundle.message("python.sdk.problem.environment.gone", "test", "hatch"))
  }

  private fun key(): PythonInterpreterKey =
    PythonInterpreterKey(projectPath.get(), PyInterpreterRef(PyInterpreterRef.Mode.Native, FusId("hatch"), PyEnvRef("test")))

  private fun putRecord(version: String?) {
    val key = key()
    PythonInterpreterRecords.getInstance(project.get()).put(key, PythonInterpreterRecords.StoredInterpreter().apply {
      ownerDir = "."
      ref = key.ref.toString()
      uuid = "00000000-0000-0000-0000-000000000000"
      this.version = version
    })
  }
}
