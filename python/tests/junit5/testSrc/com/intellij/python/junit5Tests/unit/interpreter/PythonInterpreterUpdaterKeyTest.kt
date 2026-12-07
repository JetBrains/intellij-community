// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit.interpreter

import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.project.Project
import com.intellij.python.pytools.common.FusId
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.PythonInterpreterKey
import com.intellij.python.sdk.backend.PythonInterpreterSdks
import com.intellij.python.sdk.backend.PythonInterpreterUpdateRequest
import com.intellij.python.sdk.backend.PythonInterpreterUpdateStep
import com.intellij.python.sdk.backend.PythonInterpreterUpdater
import com.intellij.python.sdk.common.PyEnvRef
import com.intellij.python.sdk.common.PyInterpreterRef
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKeyAppLevel
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.jetbrains.python.errorProcessing.PyError
import com.jetbrains.python.sdk.PythonSdkAdditionalData
import com.jetbrains.python.tools.sdkTools.PythonMockSdk
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The updater keys a held SDK by its held key, which is the ref of the library entry. The data of the SDK can give
 * another ref, such as the ref that a newer build gives for the environment of an older entry (PY-94645). A key from
 * the data would match no record, so the facts of the update would go nowhere.
 */
@RegistryKeyAppLevel(key = "python.interpreter.library.entries", value = "true")
@TestApplication
internal class PythonInterpreterUpdaterKeyTest {
  private val projectPath = tempPathFixture(prefix = "project")
  private val projectFixture = projectFixture(projectPath, openAfterCreation = true)
  private val testDisposable by disposableFixture()

  @Test
  fun `a request for a held SDK has the held key`(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    val sdk = PythonMockSdk.create()
    edtWriteAction {
      val modificator = sdk.sdkModificator
      (modificator.sdkAdditionalData as PythonSdkAdditionalData).associatedModulePath = projectPath.get().toString()
      modificator.commitChanges()
    }
    // An env ref that the data of the SDK does not give: the data gives the path of the binary.
    val heldKey = PythonInterpreterKey(projectPath.get(), PyInterpreterRef.native(FusId("pip"), PyEnvRef("older-env-ref")))
    PythonInterpreterSdks.getInstance(project).put(heldKey, sdk)
    val step = KeyRecordingStep()
    // Before the gate, which refuses a key that is not in the snapshot of the project.
    PythonInterpreterUpdateStep.EP_NAME.point.registerExtension(step, LoadingOrder.readOrder("first, before sdkGate"), testDisposable)

    PythonInterpreterUpdater.getInstance(project).request(sdk, PythonInterpreterUpdateRequest(packages = false, background = true))

    assertThat(step.keys).containsExactly(heldKey)
  }

  /** Records the key of each request and refuses it, so no update runs. */
  private class KeyRecordingStep : PythonInterpreterUpdateStep {
    val keys = mutableListOf<PythonInterpreterKey>()

    override fun accepts(project: Project, key: PythonInterpreterKey, request: PythonInterpreterUpdateRequest): Boolean {
      keys += key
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
