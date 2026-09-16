// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.file.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.backgroundWriteAction
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.impl.FilePropertyPusher
import com.intellij.openapi.roots.impl.PushedFilePropertiesUpdater
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.FilePropertyKey
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.PsiTreeChangeAdapter
import com.intellij.psi.PsiTreeChangeEvent
import com.intellij.psi.impl.AnyPsiChangeListenerBackgroundable
import com.intellij.psi.impl.PsiManagerEx
import com.intellij.psi.impl.PsiManagerImpl
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.util.ui.EDT
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * `PsiVFSListener` subscribes to [com.intellij.openapi.vfs.VirtualFileManager.VFS_CHANGES_BG], so it generates the PSI events on a
 * background thread. `PsiManagerImpl.fireEvent` still transfers a legacy `PsiTreeChangeListener` to the EDT, one event at a time.
 */
@TestApplication
class PsiVFSListenerBackgroundTest {
  private companion object {
    val projectFixture = projectFixture(openAfterCreation = true)
    val moduleFixture = projectFixture.moduleFixture()
    val sourceRootFixture = moduleFixture.sourceRootFixture()
  }

  /**
   * Counts only the events about [fileNames]. An unrelated event, for example one from the end of dumb mode, must not change the
   * counters, because the test asserts the exact thread of every counted event.
   */
  private class Recorder(private val fileNames: Set<String>) : PsiTreeChangeAdapter() {
    val invoked: AtomicInteger = AtomicInteger()
    val onEdt: AtomicInteger = AtomicInteger()

    private fun isMine(event: PsiTreeChangeEvent): Boolean {
      val elements = listOf(event.element, event.child, event.oldChild, event.newChild)
      return elements.any { it is PsiFileSystemItem && it.name in fileNames }
    }

    private fun record(event: PsiTreeChangeEvent) {
      if (!isMine(event)) {
        return
      }
      invoked.incrementAndGet()
      if (EDT.isCurrentThreadEdt()) {
        onEdt.incrementAndGet()
      }
    }

    override fun beforeChildAddition(event: PsiTreeChangeEvent): Unit = record(event)
    override fun childAdded(event: PsiTreeChangeEvent): Unit = record(event)
    override fun beforePropertyChange(event: PsiTreeChangeEvent): Unit = record(event)
    override fun propertyChanged(event: PsiTreeChangeEvent): Unit = record(event)
    override fun beforeChildRemoval(event: PsiTreeChangeEvent): Unit = record(event)
    override fun childRemoved(event: PsiTreeChangeEvent): Unit = record(event)
  }

  /**
   * `PsiVFSListener.fileCreated` fires a child event only when `FileManagerImpl` already holds the [PsiDirectory] of the parent. Without
   * this call it reports an unloaded-PSI change instead, and no event names the new file.
   */
  private suspend fun primeDirectory(psiManager: PsiManagerEx): VirtualFile = readAction {
    val root = sourceRootFixture.get().virtualFile
    checkNotNull(psiManager.findDirectory(root)) { "no PsiDirectory for ${root.path}" }
    root
  }

  /** Creates, renames, and deletes a file under the source root. Each step fires the PSI events of one VFS batch. */
  private fun changeFiles(root: VirtualFile, baseName: String) {
    val file = root.createChildData(this, "$baseName.txt")
    file.rename(this, "${baseName}Renamed.txt")
    file.delete(this)
  }

  @Test
  fun `psi events for VFS changes reach backgroundable listeners off EDT`(@TestDisposable testDisposable: Disposable) {
    timeoutRunBlocking {
      val project = projectFixture.get()
      IndexingTestUtil.suspendUntilIndexesAreReady(project)

      val psiManager = PsiManagerEx.getInstanceEx(project)
      val names = setOf("Background.txt", "BackgroundRenamed.txt")
      val legacy = Recorder(names)
      val backgroundable = Recorder(names)
      psiManager.addPsiTreeChangeListener(legacy, testDisposable)
      psiManager.addPsiTreeChangeListenerBackgroundable(backgroundable, testDisposable)

      val root = primeDirectory(psiManager)
      withContext(Dispatchers.Default) {
        backgroundWriteAction { changeFiles(root, "Background") }
      }
      DumbService.getInstance(project).waitForSmartMode()

      assertTrue(legacy.invoked.get() > 0, "the legacy listener got no PSI event")
      assertEquals(legacy.invoked.get(), legacy.onEdt.get(), "the legacy listener must run on the EDT only")

      assertTrue(backgroundable.invoked.get() > 0, "the backgroundable listener got no PSI event")
      assertEquals(0, backgroundable.onEdt.get(),
                   "the backgroundable listener must not run on the EDT: ${backgroundable.onEdt.get()} of ${backgroundable.invoked.get()}")
    }
  }

  /** Counts the physical changes, and the ones on the EDT. It fits both any-PSI-change topics. */
  private class AnyPsiChangeRecorder : AnyPsiChangeListenerBackgroundable {
    val invoked: AtomicInteger = AtomicInteger()
    val onEdt: AtomicInteger = AtomicInteger()

    private fun record(isPhysical: Boolean) {
      if (!isPhysical) {
        return
      }
      invoked.incrementAndGet()
      if (EDT.isCurrentThreadEdt()) {
        onEdt.incrementAndGet()
      }
    }

    override fun beforePsiChanged(isPhysical: Boolean): Unit = record(isPhysical)
    override fun afterPsiChanged(isPhysical: Boolean): Unit = record(isPhysical)
  }

  @Test
  fun `any PSI change for VFS changes reaches a legacy subscriber on the EDT only and a backgroundable one in place`(@TestDisposable testDisposable: Disposable) {
    timeoutRunBlocking {
      val project = projectFixture.get()
      IndexingTestUtil.suspendUntilIndexesAreReady(project)

      val psiManager = PsiManagerEx.getInstanceEx(project)
      val legacy = AnyPsiChangeRecorder()
      val backgroundable = AnyPsiChangeRecorder()
      val connection = project.messageBus.connect(testDisposable)
      connection.subscribe(PsiManagerImpl.ANY_PSI_CHANGE_TOPIC, legacy)
      connection.subscribe(AnyPsiChangeListenerBackgroundable.TOPIC, backgroundable)

      val root = primeDirectory(psiManager)
      withContext(Dispatchers.Default) {
        backgroundWriteAction { changeFiles(root, "AnyChange") }
      }
      DumbService.getInstance(project).waitForSmartMode()

      assertTrue(legacy.invoked.get() > 0, "the legacy subscriber got no physical PSI change")
      assertEquals(legacy.invoked.get(), legacy.onEdt.get(), "the legacy subscriber must run on the EDT only")

      assertTrue(backgroundable.invoked.get() > 0, "the backgroundable subscriber got no physical PSI change")
      // an unrelated change, for example one from the end of dumb mode, can come from the EDT, so a strict zero is not possible here
      assertTrue(backgroundable.onEdt.get() < backgroundable.invoked.get(),
                 "the backgroundable subscriber must run in place, off the EDT: ${backgroundable.onEdt.get()} of ${backgroundable.invoked.get()}")
    }
  }

  /** Reports a changed property for each move of [fileName], as a language level pusher does for a move to another root. */
  private class ReloadingPusher(private val fileName: String) : FilePropertyPusher<String> {
    override fun getFilePropertyKey(): FilePropertyKey<String> = error("not used: getImmediateValue is never null")
    override fun pushDirectoriesOnly(): Boolean = false
    override fun getDefaultValue(): String = ""
    override fun getImmediateValue(module: Module): String = "value"
    override fun getImmediateValue(project: Project, file: VirtualFile?): String = "value"
    override fun acceptsFile(file: VirtualFile, project: Project): Boolean = file.name == fileName
    override fun acceptsDirectory(file: VirtualFile, project: Project): Boolean = false

    override fun persistAttribute(project: Project, fileOrDir: VirtualFile, value: String) {
      PushedFilePropertiesUpdater.getInstance(project).filePropertiesChanged(fileOrDir) { true }
    }
  }

  @Test
  fun `a property push on a file move reloads the PSI inside the background write action`(@TestDisposable testDisposable: Disposable) {
    timeoutRunBlocking {
      val project = projectFixture.get()
      IndexingTestUtil.suspendUntilIndexesAreReady(project)

      val psiManager = PsiManagerEx.getInstanceEx(project)
      val root = primeDirectory(psiManager)
      val (file, target) = edtWriteAction {
        val source = root.createChildDirectory(this, "pushSource")
        source.createChildData(this, "Pushed.txt") to root.createChildDirectory(this, "pushTarget")
      }
      val psiFile = readAction { checkNotNull(psiManager.findFile(file)) { "no PsiFile for ${file.path}" } }
      FilePropertyPusher.EP_NAME.point.registerExtension(ReloadingPusher("Pushed.txt"), testDisposable)

      val validAfterMove = withContext(Dispatchers.Default) {
        backgroundWriteAction {
          file.move(this, target)
          psiFile.isValid
        }
      }
      DumbService.getInstance(project).waitForSmartMode()

      assertFalse(validAfterMove, "the push must reload the PSI before the write action ends")
    }
  }

  @Test
  fun `psi events for VFS changes in an EDT write action reach both listener kinds`(@TestDisposable testDisposable: Disposable) {
    timeoutRunBlocking {
      val project = projectFixture.get()
      IndexingTestUtil.suspendUntilIndexesAreReady(project)

      val psiManager = PsiManagerEx.getInstanceEx(project)
      val names = setOf("Edt.txt", "EdtRenamed.txt")
      val legacy = Recorder(names)
      val backgroundable = Recorder(names)
      psiManager.addPsiTreeChangeListener(legacy, testDisposable)
      psiManager.addPsiTreeChangeListenerBackgroundable(backgroundable, testDisposable)

      val root = primeDirectory(psiManager)
      edtWriteAction { changeFiles(root, "Edt") }
      DumbService.getInstance(project).waitForSmartMode()

      assertTrue(legacy.invoked.get() > 0, "the legacy listener got no PSI event")
      assertEquals(legacy.invoked.get(), legacy.onEdt.get(), "the legacy listener must run on the EDT only")
      // the thread of the backgroundable listener is the platform's contract, not this listener's, so do not assert it
      assertTrue(backgroundable.invoked.get() > 0, "the backgroundable listener got no PSI event")
    }
  }
}
