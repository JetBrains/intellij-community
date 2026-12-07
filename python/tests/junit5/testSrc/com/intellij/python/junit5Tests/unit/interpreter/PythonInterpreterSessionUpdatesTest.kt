// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit.interpreter

import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.project.Project
import com.intellij.python.junit5Tests.framework.pyProjectFixture
import com.intellij.python.pyproject.model.evolution.setPythonInterpreter
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.PythonInterpreterKey
import com.intellij.python.sdk.backend.key
import com.intellij.python.sdk.backend.PythonInterpreterRegistry
import com.intellij.python.sdk.backend.PythonInterpreterUpdateRequest
import com.intellij.python.sdk.backend.PythonInterpreterUpdateStep
import com.intellij.python.sdk.backend.addMockPythonInterpreter
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKeyAppLevel
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.errorProcessing.PyError
import com.jetbrains.python.sdk.PythonInterpreterSessionUpdates
import com.jetbrains.python.tools.sdkTools.PythonMockSdk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import org.junit.jupiter.api.Test

/**
 * An interpreter that a later snapshot brings gets an update too, not only the interpreters of the first snapshot. The
 * first snapshot does not wait for the JPS model, and a record copied with the project keeps the facts of the original
 * until an update reads them again (PY-94643).
 */
@RegistryKeyAppLevel(key = "python.interpreter.library.entries", value = "true")
@TestApplication
@Subsystems.Interpreters
@Layers.Functional
internal class PythonInterpreterSessionUpdatesTest {
  private val projectFixture = projectFixture()
  private val pyProjectFixture = projectFixture.pyProjectFixture()
  private val testDisposable by disposableFixture()

  @Test
  fun `an interpreter of a later snapshot gets an update`(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    val pyProject = pyProjectFixture.get()
    val step = KeyRecordingStep()
    // Before the gate, which can refuse a request.
    PythonInterpreterUpdateStep.EP_NAME.point.registerExtension(step, LoadingOrder.readOrder("first, before sdkGate"), testDisposable)
    PythonInterpreterSessionUpdates.getInstance(project).start()

    val registry = PythonInterpreterRegistry.getInstance(project)
    val interpreter = registry.addMockPythonInterpreter(pyProject, PythonMockSdk.create())
    try {
      pyProject.setPythonInterpreter(interpreter)

      step.keys.first { interpreter.key in it }
    }
    finally {
      pyProject.setPythonInterpreter(null)
      registry.remove(interpreter)
    }
  }

  /** Records the key of each request and refuses it, so no update runs. */
  private class KeyRecordingStep : PythonInterpreterUpdateStep {
    val keys = MutableStateFlow<Set<PythonInterpreterKey>>(emptySet())

    override fun accepts(project: Project, key: PythonInterpreterKey, request: PythonInterpreterUpdateRequest): Boolean {
      keys.update { it + key }
      return false
    }

    override suspend fun update(
      project: Project,
      interpreter: PythonInterpreter,
      request: PythonInterpreterUpdateRequest,
      failure: (PyError) -> Unit,
    ): Boolean = true
  }
}
