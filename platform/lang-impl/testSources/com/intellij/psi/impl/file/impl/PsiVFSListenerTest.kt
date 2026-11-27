// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.file.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.module.ModuleType
import com.intellij.openapi.project.RootsChangeRescanningInfo
import com.intellij.openapi.roots.ModuleRootListener
import com.intellij.openapi.roots.ex.ProjectRootManagerEx
import com.intellij.openapi.util.EmptyRunnable
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.workspace.jps.entities.ModuleCustomImlDataEntity
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiTreeChangeEvent
import com.intellij.psi.impl.PsiManagerEx
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.utils.vfs.createDirectory
import com.intellij.testFramework.utils.vfs.createFile
import com.intellij.util.ref.GCWatcher
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.ref.Reference
import kotlin.io.path.Path

@TestApplication
class PsiVFSListenerTest {

  val projectFixture = projectFixture(openAfterCreation = true)

  @Test
  fun testWsmEventGeneratesExactlyOnePsiEvent(@TestDisposable testDisposable: Disposable) = runBlocking {
    val project = projectFixture.get()
    IndexingTestUtil.suspendUntilIndexesAreReady(project)

    val psiListener = PsiEventsTestListener()
    val rootListener = ModuleRootTestListener()

    project.messageBus.connect(testDisposable).subscribe(ModuleRootListener.TOPIC, rootListener)
    PsiManagerEx.getInstanceEx(project).addPsiTreeChangeListener(psiListener, testDisposable)

    val wsm = WorkspaceModel.getInstance(project)
    val module = ModuleEntity("Test", emptyList(), object : EntitySource {})
    wsm.update("add module in test") {
      it.addEntity(module)
    }

    assertEquals("beforeRootsChange\nrootsChanged\n", rootListener.eventsString)
    assertEquals("beforePropertyChange roots\npropertyChanged roots\n", psiListener.eventsString)

    IndexingTestUtil.suspendUntilIndexesAreReady(project) // index just added module (dumb mode may generate psi events)

    val imlData = ModuleCustomImlDataEntity(emptyMap(), object : EntitySource {}) {
      this.module = module
    }
    rootListener.reset()
    psiListener.reset()

    // intention: check PsiVFSListener generates PSI events correctly when WSM event is triggered, but RootsChangeEvent is not
    wsm.update("add custom iml data in test") {
      it.addEntity(imlData)
    }

    assertEquals("", rootListener.eventsString) // check that RootsChangeEvent is indeed not triggered
    assertEquals("beforePropertyChange roots\npropertyChanged roots\n", psiListener.eventsString)
  }

  @Test
  fun testMakeRootsChangeTotalRescanGeneratesExactlyOnePsiEvent(@TestDisposable testDisposable: Disposable) {
    testMakeRootsChangeGeneratesExactlyOnePsiEvent(testDisposable, RootsChangeRescanningInfo.TOTAL_RESCAN)
  }

  @Test
  fun testMakeRootsChangeNoRescanGeneratesExactlyOnePsiEvent(@TestDisposable testDisposable: Disposable) {
    testMakeRootsChangeGeneratesExactlyOnePsiEvent(testDisposable, RootsChangeRescanningInfo.NO_RESCAN_NEEDED)
  }

  private fun testMakeRootsChangeGeneratesExactlyOnePsiEvent(testDisposable: Disposable, changes: RootsChangeRescanningInfo): Unit = runBlocking {
    val project = projectFixture.get()
    IndexingTestUtil.suspendUntilIndexesAreReady(project)

    val psiListener = PsiEventsTestListener()
    val rootListener = ModuleRootTestListener()

    project.messageBus.connect(testDisposable).subscribe(ModuleRootListener.TOPIC, rootListener)
    PsiManagerEx.getInstanceEx(project).addPsiTreeChangeListener(psiListener, testDisposable)

    edtWriteAction {
      ProjectRootManagerEx.getInstanceEx(project).makeRootsChange(EmptyRunnable.getInstance(), changes)
    }

    assertEquals(rootListener.eventsString, "beforeRootsChange\nrootsChanged\n")
    assertEquals(psiListener.eventsString, "beforePropertyChange roots\npropertyChanged roots\n")
  }

  /**
   * Deleting a cached PSI file whose parent directory has no cached `PsiDirectory` must still report an unloaded PSI change.
   */
  @Test
  fun testDeleteCachedFileWithoutCachedParentDirectoryReportsUnloadedPsiChange(@TestDisposable testDisposable: Disposable) = timeoutRunBlocking {
    val project = projectFixture.get()
    val root = readAction { VfsUtil.findFile(Path(project.basePath!!), false)!! }
    PsiTestUtil.addModule(project, ModuleType.EMPTY, "contentModule", root)

    val subDir = edtWriteAction { root.createDirectory("sub") }
    val vFile = edtWriteAction { subDir.createFile("deleted.txt") }
    IndexingTestUtil.suspendUntilIndexesAreReady(project)

    val psiManager = PsiManagerEx.getInstanceEx(project)
    val fileManager = psiManager.fileManagerEx
    val psiFile = readAction { PsiManager.getInstance(project).findFile(vFile)!! }
    ensureDirectoryNotCached(fileManager, subDir)

    readAction {
      assertTrue(fileManager.getCachedPsiFilesInner(vFile).isNotEmpty(), "Precondition: the deleted file must have cached PSI")
      assertNull(fileManager.getCachedDirectory(subDir), "Precondition: the parent directory must not be cached")
    }

    val psiListener = PsiEventsTestListener()
    psiManager.addPsiTreeChangeListener(psiListener, testDisposable)

    edtWriteAction {
      vFile.delete(this)
    }

    assertEquals(
      "beforePropertyChange ${PsiTreeChangeEvent.PROP_UNLOADED_PSI}\npropertyChanged ${PsiTreeChangeEvent.PROP_UNLOADED_PSI}\n",
      psiListener.eventsString,
    )
    readAction {
      assertNull(fileManager.findCachedViewProvider(vFile), "The deleted file must have no cached view provider")
    }
    Reference.reachabilityFence(psiFile)
  }

  /**
   * Deleting a cached PSI file whose parent directory is cached must report `childRemoved` instead of an unloaded PSI change.
   */
  @Test
  fun testDeleteCachedFileWithCachedParentDirectoryReportsChildRemoved(@TestDisposable testDisposable: Disposable) = timeoutRunBlocking {
    val project = projectFixture.get()
    val root = readAction { VfsUtil.findFile(Path(project.basePath!!), false)!! }
    PsiTestUtil.addModule(project, ModuleType.EMPTY, "contentModule", root)

    val subDir = edtWriteAction { root.createDirectory("subWithCachedDir") }
    val vFile = edtWriteAction { subDir.createFile("deleted.txt") }
    IndexingTestUtil.suspendUntilIndexesAreReady(project)

    val psiManager = PsiManagerEx.getInstanceEx(project)
    val psiDir = readAction { PsiManager.getInstance(project).findDirectory(subDir)!! }
    val psiFile = readAction { PsiManager.getInstance(project).findFile(vFile)!! }

    val psiListener = PsiEventsTestListener()
    psiManager.addPsiTreeChangeListener(psiListener, testDisposable)

    edtWriteAction {
      vFile.delete(this)
    }

    assertEquals("beforeChildRemoval\nchildRemoved\n", psiListener.eventsString)
    Reference.reachabilityFence(psiDir)
    Reference.reachabilityFence(psiFile)
  }

  private fun ensureDirectoryNotCached(fileManager: FileManagerEx, dir: VirtualFile) {
    GCWatcher.tracking(runReadActionBlocking { fileManager.getCachedDirectory(dir) }).ensureCollected()
  }
}