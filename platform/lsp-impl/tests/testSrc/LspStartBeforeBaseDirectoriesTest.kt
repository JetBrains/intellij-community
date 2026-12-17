// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.idea.TestFor
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.components.service
import com.intellij.openapi.project.BaseProjectDirectories.Companion.getBaseDirectories
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.project.impl.ProjectRootPersistentStateComponent
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.platform.lsp.api.LspClient
import com.intellij.platform.lsp.api.LspClientDescriptor
import com.intellij.platform.lsp.api.LspClientManagerListener
import com.intellij.platform.lsp.api.LspIntegrationProvider
import com.intellij.platform.lsp.api.LspServerState
import com.intellij.platform.lsp.common.FakeLspClientDescriptor
import com.intellij.platform.lsp.impl.LspClientManagerImpl
import com.intellij.platform.lsp.impl.awaitProjectRootsRestored
import com.intellij.platform.lsp.impl.documentSync.LspOpenedFilesService
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.extensionPointFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.nio.file.Files
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/**
 * A test saves [rootDir] as a project root of a project that is not open yet, as a previous session would, and makes its calls.
 * Then [openProject] registers the saved root (`ProjectRootsSynchronizer.doRegister`), as on a reopen whose editors are restored
 * before that. Each test has its own project: the client manager reads the saved roots when it is created.
 */
@TestApplication
@TestFor(issues = ["IJPL-260428"])
internal class LspStartBeforeBaseDirectoriesTest {
  private val projectDirFixture = tempPathFixture()
  private val projectDir by projectDirFixture
  private val project by projectFixture(projectDirFixture)
  private val rootDir by tempPathFixture()

  @Nested
  inner class ProjectOpened {
    private val provider by extensionPointFixture(LspIntegrationProvider.EP_NAME) { DescriptorRecordingLspProvider(onProjectOpen = true) }

    @Test
    fun `the startup calls the project open hook once the saved project root is back`() = timeoutRunBlocking(2.minutes) {
      assertOneClientWithSavedRoot { manager -> manager.startProjectOpenedClients() }
    }

    @Test
    fun `startClientsIfNeeded calls the project open hook once the saved project root is back`() = timeoutRunBlocking(2.minutes) {
      assertOneClientWithSavedRoot { manager -> manager.startClientsIfNeeded(provider.javaClass) }
    }

    @Test
    fun `a project without saved roots starts its clients without base directories`() = timeoutRunBlocking(2.minutes) {
      openProject()
      val manager = LspClientManagerImpl.getInstanceImpl(project)
      assertEquals(emptySet<VirtualFile>(), project.getBaseDirectories())

      manager.startClientsIfNeeded(provider.javaClass)
      waitUntil("a client must start") { manager.getClients(provider.javaClass).any { it.state == LspServerState.Running } }

      assertEquals(listOf(emptyList<VirtualFile>()), manager.getClients(provider.javaClass).map { it.descriptor.roots.toList() })
      stopClientsAndWait(manager, provider.javaClass)
    }

    private suspend fun assertOneClientWithSavedRoot(start: (LspClientManagerImpl) -> Unit) {
      val root = saveProjectRoot()
      val manager = LspClientManagerImpl.getInstanceImpl(project)

      start(manager)
      openProject()
      waitUntil("a client must start") { manager.getClients(provider.javaClass).any { it.state == LspServerState.Running } }

      assertEquals(setOf(listOf(root)), provider.descriptors.value.mapTo(HashSet()) { it.roots.toList() })
      assertEquals(listOf(listOf(root)), manager.getClients(provider.javaClass).map { it.descriptor.roots.toList() })
      stopClientsAndWait(manager, provider.javaClass)
    }
  }

  @Nested
  inner class FileOpened {
    private val provider by extensionPointFixture(LspIntegrationProvider.EP_NAME) { DescriptorRecordingLspProvider(onProjectOpen = false) }

    @Test
    fun `a file reported before the saved project root is back gets one client with it`() = timeoutRunBlocking(2.minutes) {
      val root = saveProjectRoot()
      val restored = createFile("restored.txt")
      val openedLater = createFile("openedLater.txt")
      val manager = LspClientManagerImpl.getInstanceImpl(project)
      val openedFiles = LspOpenedFilesService.getInstance(project)

      // LspFileEditorManagerListener reports the editors restored on a reopen this way
      openedFiles.processOpenedFiles(listOf(restored))
      withContext(Dispatchers.EDT) { NonBlockingReadActionImpl.waitForAsyncTaskCompletion() }
      assertEquals(emptyList<LspClientDescriptor>(), provider.descriptors.value, "fileOpened must wait for the saved project root")

      openProject()
      waitUntil("a client must start") { manager.getClients(provider.javaClass).any { it.state == LspServerState.Running } }
      openedFiles.processOpenedFiles(listOf(openedLater))
      withContext(Dispatchers.EDT) { NonBlockingReadActionImpl.waitForAsyncTaskCompletion() }

      assertEquals(setOf(listOf(root)), provider.descriptors.value.mapTo(HashSet()) { it.roots.toList() })
      assertEquals(listOf(listOf(root)), manager.getClients(provider.javaClass).map { it.descriptor.roots.toList() })
      stopClientsAndWait(manager, provider.javaClass)
    }

    private suspend fun createFile(name: String): VirtualFile = withContext(Dispatchers.IO) {
      val file = Files.writeString(rootDir.resolve(name), name)
      VirtualFileManager.getInstance().refreshAndFindFileByNioPath(file)!!
    }
  }

  @Test
  fun `the wait for a saved project root that does not come back ends at the timeout`() = timeoutRunBlocking(2.minutes) {
    saveProjectRoot()

    assertFalse(awaitProjectRootsRestored(project, 100.milliseconds))
  }

  /** Saves [rootDir] as a project root, as a previous session of the project would, and returns its directory. */
  private suspend fun saveProjectRoot(): VirtualFile {
    assertNull(LspClientManagerImpl.getInstanceIfCreated(project), "the client manager must read the saved roots after the test saves one")
    assertEquals(emptySet<VirtualFile>(), project.getBaseDirectories())
    val root = withContext(Dispatchers.IO) { VirtualFileManager.getInstance().refreshAndFindFileByNioPath(rootDir)!! }
    project.service<ProjectRootPersistentStateComponent>().addProjectRoot(VfsUtilCore.pathToUrl(rootDir.toString()))
    return root
  }

  private suspend fun openProject() {
    val options = OpenProjectTask.build().prepareForTests(asNewProject = true).withProject(project)
    ProjectManagerEx.getInstanceEx().openProjectAsync(projectDir, options)
  }

  private suspend fun stopClientsAndWait(manager: LspClientManagerImpl, providerClass: Class<out LspIntegrationProvider>) {
    val removed = CompletableDeferred<Unit>()
    val disposable = Disposer.newDisposable("LspStartBeforeBaseDirectoriesTest")
    try {
      manager.addListener(object : LspClientManagerListener {
        override fun clientRemoved(lspClient: LspClient) {
          removed.complete(Unit)
        }
      }, disposable, false)
      manager.stopClients(providerClass)
      removed.await()
    }
    finally {
      Disposer.dispose(disposable)
    }
  }
}

/** Starts its client at the project open when [onProjectOpen], otherwise for each opened file, and records the descriptors it passes. */
private class DescriptorRecordingLspProvider(private val onProjectOpen: Boolean) : LspIntegrationProvider {
  val descriptors = MutableStateFlow<List<LspClientDescriptor>>(emptyList())

  override fun projectOpened(project: Project, clientStarter: LspIntegrationProvider.LspClientStarter) {
    if (onProjectOpen) startClient(project, clientStarter)
  }

  override fun fileOpened(project: Project, file: VirtualFile, clientStarter: LspIntegrationProvider.LspClientStarter) {
    if (!onProjectOpen) startClient(project, clientStarter)
  }

  private fun startClient(project: Project, clientStarter: LspIntegrationProvider.LspClientStarter) {
    val descriptor = FakeLspClientDescriptor(project)
    descriptors.update { it + descriptor }
    clientStarter.ensureClientStarted(descriptor)
  }
}
