// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.progress.util

import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.util.concurrency.Semaphore
import kotlinx.coroutines.CompletableDeferred
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import com.intellij.openapi.util.use as disposable_use

class ProgressWindowTest : ProgressWindowTestCase<ProgressWindowTest.TestProgressWindow>() {
  override fun TestProgressWindow.use(block: () -> Unit): Unit = disposable_use { block() }
  override fun createProcess(): TestProgressWindow = TestProgressWindow(project)
  override suspend fun runProcessOnEdt(process: TestProgressWindow, block: () -> Unit) {
    ProgressManager.getInstance().runProcess(block, process)
  }

  override suspend fun createAndRunProcessOffEdt(deferredProcess: CompletableDeferred<TestProgressWindow>, mayComplete: Semaphore) {
    val progressWindow = createProcess().also { deferredProcess.complete(it) }
    ProgressManager.getInstance().runProcess({ mayComplete.waitFor(TIMEOUT_MS) }, progressWindow)
  }

  override fun showDialog(process: TestProgressWindow) {
    process.showDialog()
  }

  override fun assertUninitialized(process: TestProgressWindow) {
    assertNull(process.exposedDialog, "Unexpected dialog instance")
  }

  override fun assertInitialized(process: TestProgressWindow) {
    assertNotNull(process.exposedDialog, "Dialog instance expected")
  }

  class TestProgressWindow internal constructor(project: Project) : ProgressWindow(true, project) {
    val exposedDialog: ProgressDialog?
      get() = super.getDialog()

    public override fun showDialog(): Unit = super.showDialog()
  }
}