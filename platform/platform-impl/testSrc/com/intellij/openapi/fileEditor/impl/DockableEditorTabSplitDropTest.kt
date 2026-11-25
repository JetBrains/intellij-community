// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.fileEditor.FileEditorManagerKeys
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.fileEditorManagerFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.Dimension
import javax.swing.SwingConstants

/**
 * Tests a tab drop on a side of an editor window, which splits the window.
 *
 * A headless test has no `EditorWindow` in the data context, so the test calls the split step of the drop.
 */
@TestApplication
internal class DockableEditorTabSplitDropTest {
  private val projectFixture = projectFixture(
    openProjectTask = OpenProjectTask {
      beforeInitTasks += { it.putUserData(FileEditorManagerKeys.ALLOW_IN_LIGHT_PROJECT, true) }
    },
    openAfterCreation = true,
  )
  private val managerFixture = projectFixture.fileEditorManagerFixture()

  @Test
  fun `split drop of a pinned tab keeps it pinned`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    assertThat(splitDrop(pinned = true)).isTrue()
  }

  @Test
  fun `split drop of a tab with no pin gives a tab with no pin`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    assertThat(splitDrop(pinned = false)).isFalse()
  }

  /**
   * Opens the tabs `A` and `B`, sets the pin of `B` to [pinned], closes `B` as a drag does, and drops it on the right side of the window.
   *
   * @return the pin of `B` in the new window
   */
  private fun splitDrop(pinned: Boolean): Boolean {
    val manager = managerFixture.get()
    val fileA = LightVirtualFile("A.txt")
    val fileB = LightVirtualFile("B.txt")
    manager.openFile(fileA, true)
    manager.openFile(fileB, true)
    val window = requireNotNull(manager.currentWindow)
    window.setFilePinned(fileB, pinned)
    val content = DockableEditor(img = null, file = fileB, presentation = Presentation("B"), preferredSize = Dimension(),
                                 isPinned = pinned, isSingletonEditorInWindow = false)
    manager.closeFile(fileB)

    splitOnDrop(window, content, SwingConstants.RIGHT)

    val newWindow = manager.windows.single { it !== window }
    assertThat(newWindow.fileList).containsExactly(fileB)
    assertThat(fileB.getUserData(EditorWindow.DRAG_START_PINNED_KEY)).isNull()
    return newWindow.isFilePinned(fileB)
  }
}
