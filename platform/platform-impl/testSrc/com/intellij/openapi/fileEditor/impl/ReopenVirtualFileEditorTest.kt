// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileEditor.FileEditorManagerKeys
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.fileEditorManagerFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import javax.swing.SwingConstants

@TestApplication
internal class ReopenVirtualFileEditorTest {
  private val projectFixture = projectFixture(
    openProjectTask = OpenProjectTask {
      beforeInitTasks += { it.putUserData(FileEditorManagerKeys.ALLOW_IN_LIGHT_PROJECT, true) }
    },
    openAfterCreation = true,
  )
  private val managerFixture = projectFixture.fileEditorManagerFixture()

  private val manager: FileEditorManagerImpl
    get() = managerFixture.get()

  @Test
  fun `the reopen of a file gives its tab a new composite`(): Unit = timeoutRunBlocking {
    val file = LightVirtualFile("same.txt", "text")
    val old = manager.open(EditorOpenRequest(file, EditorTabActivation.SELECT)) as EditorComposite

    val new = withContext(Dispatchers.EDT) {
      reopenVirtualFileEditor(projectFixture.get(), file, file)
      manager.getAllComposites(file).single().also {
        // the editors of a composite appear in a later EDT event, so the reopen did not wait for them
        assertThat(it.isAvailable()).isFalse()
      }
    }

    assertThat(new).isNotSameAs(old)
    assertThat(old.isDisposed()).isTrue()
    new.waitForAvailable()
    assertThat(new.allEditors).isNotEmpty()
  }

  @Test
  fun `the full replacement changes the tab in one EDT event`(): Unit = timeoutRunBlocking {
    val before = LightVirtualFile("before.txt", "text")
    val oldFile = LightVirtualFile("old.txt", "text")
    val after = LightVirtualFile("after.txt", "text")
    val newFile = LightVirtualFile("new.txt", "text")
    manager.open(EditorOpenRequest(before, EditorTabActivation.SELECT))
    val old = manager.open(EditorOpenRequest(oldFile, EditorTabActivation.SELECT)) as EditorComposite
    manager.open(EditorOpenRequest(after, EditorTabActivation.SELECT))

    withContext(Dispatchers.EDT) {
      val window = requireNotNull(manager.currentWindow)
      window.setCurrentCompositeAndSelectTab(old)
      assertThat(window.composites().map { it.file }.toList()).containsExactly(before, oldFile, after)

      reopenVirtualFileEditor(projectFixture.get(), oldFile, newFile, fullReplacement = true)

      // this block has no suspension point, so no paint can show the window without the tab
      assertThat(window.composites().map { it.file }.toList()).containsExactly(before, newFile, after)
      assertThat(window.selectedComposite?.file).isEqualTo(newFile)
      assertThat(old.isDisposed()).isTrue()
    }
  }

  @Test
  fun `the tab of the old file closes after the new file opens with an editor`(): Unit = timeoutRunBlocking {
    val oldFile = LightVirtualFile("old.txt", "text")
    val newFile = LightVirtualFile("new.txt", "text")
    manager.open(EditorOpenRequest(oldFile, EditorTabActivation.SELECT))

    withContext(Dispatchers.EDT) {
      reopenVirtualFileEditor(projectFixture.get(), oldFile, newFile)
      assertThat(manager.openFiles).containsExactlyInAnyOrder(oldFile, newFile)
    }

    waitUntil { withContext(Dispatchers.EDT) { !manager.isFileOpen(oldFile) } }
    withContext(Dispatchers.EDT) {
      assertThat(manager.openFiles).containsExactly(newFile)
      assertThat(manager.getAllComposites(newFile).single().allEditors).isNotEmpty()
    }
  }

  @Test
  fun `the suspending reopen returns after the new tab has its editors`(): Unit = timeoutRunBlocking {
    val file = LightVirtualFile("suspend.txt", "text")
    val old = manager.open(EditorOpenRequest(file, EditorTabActivation.SELECT)) as EditorComposite

    // the call starts on a background thread
    reopenVirtualFileEditorAsync(projectFixture.get(), file, file)

    withContext(Dispatchers.EDT) {
      val new = manager.getAllComposites(file).single()
      assertThat(new).isNotSameAs(old)
      assertThat(new.allEditors).isNotEmpty()
    }
  }

  @Test
  fun `the suspending reopen returns after the tab of the old file closes`(): Unit = timeoutRunBlocking {
    val oldFile = LightVirtualFile("old.txt", "text")
    val newFile = LightVirtualFile("new.txt", "text")
    manager.open(EditorOpenRequest(oldFile, EditorTabActivation.SELECT))

    reopenVirtualFileEditorAsync(projectFixture.get(), oldFile, newFile)

    withContext(Dispatchers.EDT) {
      assertThat(manager.openFiles).containsExactly(newFile)
      assertThat(manager.getAllComposites(newFile).single().allEditors).isNotEmpty()
    }
  }

  @Test
  fun `the reopen in two windows keeps the current window`(): Unit = timeoutRunBlocking {
    val file = LightVirtualFile("split.txt", "text")
    manager.open(EditorOpenRequest(file, EditorTabActivation.SELECT))

    withContext(Dispatchers.EDT) {
      manager.createSplitter(SwingConstants.VERTICAL, requireNotNull(manager.currentWindow))
      val windows = manager.windows.toList()
      assertThat(windows).hasSize(2)
      for (current in windows) {
        val old = manager.getAllComposites(file)
        manager.currentWindow = current

        reopenVirtualFileEditor(projectFixture.get(), file, file)

        assertThat(manager.currentWindow).isSameAs(current)
        assertThat(windows.map { it.selectedComposite }).doesNotContainNull().doesNotContainAnyElementsOf(old)
      }
    }
  }
}
