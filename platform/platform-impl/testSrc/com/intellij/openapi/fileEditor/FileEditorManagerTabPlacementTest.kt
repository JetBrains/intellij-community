// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.ide.ui.UISettings
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.EditorsSplitters
import com.intellij.openapi.fileEditor.impl.FileEditorOpenOptions
import com.intellij.openapi.fileEditor.impl.editorTabKey
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFilePreCloseCheck
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.event.InputEvent
import java.awt.event.MouseEvent

@TestApplication
@Suppress("DEPRECATION")
class FileEditorManagerTabPlacementTest : FileEditorManagerTestBase() {
  @Test
  fun testTabOrder(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    openFiles(getXMLText(fooPinned = false))
    assertOpenFiles("1.txt", "foo.xml", "2.txt", "3.txt")

    manager.closeAllFiles()
    openFiles(getXMLText())
    // regardless of pin, we open files in the same order as it was closed
    assertOpenFiles("1.txt", "foo.xml", "2.txt", "3.txt")
  }

  @Test
  fun testTabLimit(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    UISettings.getInstance().state.editorTabLimit = 2
    openFiles(getXMLText())
    // note that foo.xml is pinned
    assertOpenFiles("foo.xml", "3.txt")
  }

  /**
   * IDEA-309704 Files are closed if tabs exceed the limit
   */
  @Test
  fun testTabLimit2(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    manager.closeAllFiles()
    UISettings.getInstance().state.editorTabLimit = 3
    openSourceFiles("1.txt", "2.txt", "3.txt", "foo.xml")
    assertOpenFiles("2.txt", "3.txt", "foo.xml")
  }

  @Test
  fun testTabLimitWithJupyterNotebooks(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    openSourceFile("test.ipynb")
    manager.closeAllFiles()
    openSourceFile("1.txt")
    UISettings.getInstance().state.editorTabLimit = 1
    openSourceFile("test.ipynb")
    assertOpenFiles("test.ipynb")
  }

  @Test
  fun testSingleTabLimit(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    UISettings.getInstance().state.editorTabLimit = 1
    openFiles(getXMLText(fooPinned = false))
    assertOpenFiles("3.txt")

    manager.closeAllFiles()

    openFiles(getXMLText())
    // note that foo.xml is pinned
    assertOpenFiles("foo.xml")
    manager.openFile(getSourceFile("3.txt"), null, FileEditorOpenOptions().withRequestFocus())
    // the limit is still 1, but a pinned flag prevents closing the tab, and the actual tab number may exceed the limit
    assertOpenFiles("foo.xml", "3.txt")

    manager.closeAllFiles()

    openSourceFiles("3.txt", "foo.xml")
    assertOpenFiles("foo.xml")
    callTrimToSize()
    assertOpenFiles("foo.xml")
  }

  @Test
  fun testReuseNotModifiedTabs(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val uiSettings = UISettings.getInstance().state
    uiSettings.editorTabLimit = 2
    uiSettings.reuseNotModifiedTabs = false

    openSourceFiles("3.txt", "foo.xml")
    assertOpenFiles("3.txt", "foo.xml")
    uiSettings.editorTabLimit = 1
    callTrimToSize()
    assertOpenFiles("foo.xml")
    uiSettings.editorTabLimit = 2

    manager.closeAllFiles()

    uiSettings.reuseNotModifiedTabs = true
    openSourceFile("3.txt")
    assertOpenFiles("3.txt")
    openSourceFile("foo.xml")
    assertOpenFiles("foo.xml")
  }

  private fun callTrimToSize() {
    for (each: EditorsSplitters in manager.getAllSplitters()) {
      each.trimToSize()
    }
  }

  @Test
  fun testTabObjectIsTheKey(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    openSourceFiles("1.txt", "2.txt")
    val tabs = currentWindow().tabbedPane.editorTabs.tabs
    assertThat(tabs).hasSize(2)
    for (tab in tabs) {
      assertThat(tab.`object`).isInstanceOf(EditorTabKey::class.java)
      assertThat((tab.`object` as EditorTabKey).project).isSameAs(project)
    }

    val tabOfFirst = tabs.first { it.editorTabKey?.composite?.file == getSourceFile("1.txt") }
    (tabOfFirst.`object` as EditorTabKey).close()

    assertOpenFiles("2.txt")
  }

  @Test
  fun testShiftClickOnTabRunsPreCloseCheck(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = openSourceFile("1.txt")
    val window = currentWindow()
    var checkedFile: VirtualFile? = null
    registerPreCloseCheck(object : VirtualFilePreCloseCheck {
      override fun canCloseFile(file: VirtualFile): Boolean {
        checkedFile = file
        return false
      }
    })

    releaseCloseClickOnTab(window, file, InputEvent.SHIFT_DOWN_MASK)

    assertThat(checkedFile).isEqualTo(file)
    assertOpenFiles("1.txt")
  }

  @Test
  fun testAltShiftClickOnTabRunsBatchPreCloseCheck(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    openSourceFiles("1.txt", "2.txt", "3.txt")
    val window = currentWindow()
    var singleChecks = 0
    var batchFiles: List<VirtualFile> = emptyList()
    registerPreCloseCheck(object : VirtualFilePreCloseCheck {
      override fun canCloseFile(file: VirtualFile): Boolean {
        singleChecks++
        return true
      }

      override fun canCloseFiles(files: Collection<VirtualFile>): Boolean {
        batchFiles = files.toList()
        return false
      }
    })

    releaseCloseClickOnTab(window, getSourceFile("1.txt"), InputEvent.SHIFT_DOWN_MASK or InputEvent.ALT_DOWN_MASK)

    assertThat(singleChecks).isZero()
    assertThat(batchFiles.map { it.name }).containsExactlyInAnyOrder("2.txt", "3.txt")
    assertOpenFiles("1.txt", "2.txt", "3.txt")
  }

  private fun releaseCloseClickOnTab(window: EditorWindow, file: VirtualFile, modifiers: Int) {
    val editorTabs = window.tabbedPane.editorTabs
    editorTabs.setBounds(0, 0, 1000, 500)
    editorTabs.doLayout()
    val label = editorTabs.getTabLabel(editorTabs.tabs.first { it.editorTabKey?.composite?.file == file })!!
    val event = MouseEvent(label, MouseEvent.MOUSE_RELEASED, System.currentTimeMillis(), modifiers,
                           label.width / 2, label.height / 2, 1, false, MouseEvent.BUTTON1)
    label.dispatchEvent(event)
  }
}
