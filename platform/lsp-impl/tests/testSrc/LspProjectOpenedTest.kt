// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp

import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.LspClient
import com.intellij.platform.lsp.api.LspClientManagerListener
import com.intellij.platform.lsp.api.LspIntegrationProvider
import com.intellij.platform.lsp.api.LspServerState
import com.intellij.platform.lsp.common.FakeLspClientDescriptor
import com.intellij.platform.lsp.impl.LspClientManagerImpl
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.extensionPointFixture
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.CompletableDeferred
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.minutes

@TestApplication
internal class LspProjectOpenedTest {
  companion object {
    private val tempDirFixture = tempPathFixture()
    private val projectFixture = projectFixture(tempDirFixture, openAfterCreation = true)
    private val project by projectFixture

    @Suppress("unused")
    private val moduleFixture = projectFixture.moduleFixture(tempDirFixture, addPathToSourceRoot = true)
  }

  private val provider by extensionPointFixture(LspIntegrationProvider.EP_NAME) { ProjectOpenedLspProvider() }

  @Test
  fun `a provider that becomes applicable starts its client without an open editor`() = timeoutRunBlocking(2.minutes) {
    val manager = LspClientManagerImpl.getInstanceImpl(project)
    // the registration of the provider by the fixture triggers the start, as a plugin load does
    awaitRunningClient(manager)
    assertEquals(emptyList<VirtualFile>(), provider.openedFiles.toList(), "the start must need no fileOpened call")
    stopClientsAndWait(manager)
  }

  @Test
  fun `the startup path starts the client of the project open hook without an open editor`() = timeoutRunBlocking(2.minutes) {
    val manager = LspClientManagerImpl.getInstanceImpl(project)
    // the registration of the provider starts a first client; stop it, so the test checks the startup path alone
    awaitRunningClient(manager)
    stopClientsAndWait(manager)

    // the test calls the manager function that LspStartupActivity runs, because the startup activities do not run again in a test
    manager.startProjectOpenedClients()
    awaitRunningClient(manager)
    stopClientsAndWait(manager)
  }

  private suspend fun awaitRunningClient(manager: LspClientManagerImpl) {
    val running = CompletableDeferred<Unit>()
    val disposable = Disposer.newDisposable("LspProjectOpenedTest")
    try {
      manager.addListener(object : LspClientManagerListener {
        override fun serverStateChanged(lspClient: LspClient) {
          if (lspClient.state == LspServerState.Running) running.complete(Unit)
        }
      }, disposable, false)
      // the client may be running before the listener registers
      if (manager.getClients(ProjectOpenedLspProvider::class.java).any { it.state == LspServerState.Running }) {
        running.complete(Unit)
      }
      running.await()
    }
    finally {
      Disposer.dispose(disposable)
    }
  }

  private suspend fun stopClientsAndWait(manager: LspClientManagerImpl) {
    val removed = CompletableDeferred<Unit>()
    val disposable = Disposer.newDisposable("LspProjectOpenedTest")
    try {
      manager.addListener(object : LspClientManagerListener {
        override fun clientRemoved(lspClient: LspClient) {
          removed.complete(Unit)
        }
      }, disposable, false)
      manager.stopClients(ProjectOpenedLspProvider::class.java)
      removed.await()
    }
    finally {
      Disposer.dispose(disposable)
    }
  }
}

/** Starts its client at the project open, and records the [fileOpened] calls. */
private class ProjectOpenedLspProvider : LspIntegrationProvider {
  val openedFiles: MutableList<VirtualFile> = CopyOnWriteArrayList()

  override fun projectOpened(project: Project, clientStarter: LspIntegrationProvider.LspClientStarter) {
    clientStarter.ensureClientStarted(FakeLspClientDescriptor(project))
  }

  override fun fileOpened(project: Project, file: VirtualFile, clientStarter: LspIntegrationProvider.LspClientStarter) {
    openedFiles.add(file)
  }
}
