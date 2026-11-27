// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerKeys
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.fileEditorManagerFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import javax.swing.SwingConstants

@TestApplication
internal class EditorWindowCloseTabsTest {
  @TestDisposable
  private lateinit var disposable: Disposable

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
  fun `USER runs one check and a refused file keeps its tab`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val refused = LightVirtualFile("refused.txt")
    val closed = LightVirtualFile("closed.txt")
    val refusedComposite = openTab(refused)
    val closedComposite = openTab(closed)
    val window = requireNotNull(manager.currentWindow)
    val checks = registerCheck { it != refused }
    val beforeClosed = mutableListOf<VirtualFile>()
    projectFixture.get().messageBus.connect(disposable).subscribe(FileEditorManagerListener.Before.FILE_EDITOR_MANAGER, object : FileEditorManagerListener.Before {
      override fun beforeFileClosed(source: FileEditorManager, file: VirtualFile) {
        beforeClosed.add(file)
      }
    })

    assertThat(window.closeTabs(listOf(refusedComposite, closedComposite), EditorClosePurpose.USER)).isFalse()

    assertThat(window.getComposite(refused)).isSameAs(refusedComposite)
    assertThat(window.isFileOpen(closed)).isFalse()
    assertThat(beforeClosed).containsExactly(closed)
    assertThat(checks.count).isEqualTo(1)
  }

  @Test
  fun `PROGRAM and UNAVAILABLE run no check`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val checks = registerCheck { false }
    for (purpose in listOf(EditorClosePurpose.PROGRAM, EditorClosePurpose.UNAVAILABLE)) {
      val file = LightVirtualFile("${purpose.name}.txt")
      val composite = openTab(file)
      val window = requireNotNull(manager.currentWindow)

      assertThat(window.closeTabs(listOf(composite), purpose)).isTrue()
      assertThat(window.isFileOpen(file)).isFalse()
    }
    assertThat(checks.count).isZero()
  }

  @Test
  fun `an empty window leaves its splitter unless keepEmptyWindow is set`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = LightVirtualFile("split.txt")
    val (window, otherWindow) = openInTwoWindows(file)

    assertThat(otherWindow.closeTabs(listOf(requireNotNull(otherWindow.getComposite(file))), EditorClosePurpose.PROGRAM, keepEmptyWindow = true)).isTrue()
    assertThat(otherWindow.tabCount).isZero()
    assertThat(manager.windows.toList()).contains(otherWindow)

    assertThat(window.closeTabs(listOf(requireNotNull(window.getComposite(file))), EditorClosePurpose.PROGRAM)).isTrue()
    assertThat(manager.windows.toList()).doesNotContain(window)
  }

  @Test
  fun `a composite of another window is not closed`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = LightVirtualFile("other.txt")
    val (window, otherWindow) = openInTwoWindows(file)
    val otherComposite = requireNotNull(otherWindow.getComposite(file))

    assertThat(window.closeTabs(listOf(otherComposite), EditorClosePurpose.PROGRAM)).isTrue()

    assertThat(window.isFileOpen(file)).isTrue()
    assertThat(otherWindow.getComposite(file)).isSameAs(otherComposite)
  }

  @Test
  fun `closableTabs gives the tabs that each check lets close`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val first = openTab(LightVirtualFile("first.txt"))
    val second = openTab(LightVirtualFile("second.txt"))
    val third = openTab(LightVirtualFile("third.txt"))
    registerCheck { it != first.file }
    registerCheck { it != second.file }

    assertThat(EditorWindow.closableTabs(listOf(first, second, third))).containsExactly(third)
    assertThat(EditorWindow.closableTabs(emptyList())).isEmpty()
  }

  @Test
  fun `close by tabs runs the check for USER only`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = LightVirtualFile("checked.txt")
    val composite = openTab(file)
    val window = requireNotNull(manager.currentWindow)
    registerCheck { false }

    assertThat(window.closeTabs(listOf(composite), EditorClosePurpose.USER)).isFalse()
    assertThat(window.isFileOpen(file)).isTrue()

    assertThat(window.closeTabs(listOf(composite), EditorClosePurpose.PROGRAM)).isTrue()
    assertThat(window.isFileOpen(file)).isFalse()
  }

  @Test
  fun `REOPEN sets the flag during the close`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = LightVirtualFile("reopened.txt")
    val composite = openTab(file)
    val window = requireNotNull(manager.currentWindow)
    val flags = mutableListOf<Boolean?>()
    projectFixture.get().messageBus.connect(disposable).subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun fileClosed(source: FileEditorManager, closedFile: VirtualFile) {
        flags.add(closedFile.getUserData(FileEditorManagerKeys.CLOSING_TO_REOPEN))
      }
    })

    assertThat(window.closeTabs(listOf(composite), EditorClosePurpose.REOPEN)).isTrue()

    assertThat(flags).containsExactly(true)
    assertThat(file.getUserData(FileEditorManagerKeys.CLOSING_TO_REOPEN)).isNull()
  }

  @Test
  @Suppress("DEPRECATION")
  fun `closeAllExcept keeps the given file and the pinned tabs`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val kept = openTab(LightVirtualFile("kept.txt"))
    val pinned = openTab(LightVirtualFile("pinned.txt"))
    openTab(LightVirtualFile("closed.txt"))
    val window = requireNotNull(manager.currentWindow)
    window.setFilePinned(pinned, true)
    val checks = registerCheck { false }

    window.closeAllExcept(kept.file)

    assertThat(window.composites().toList()).containsExactlyInAnyOrder(kept, pinned)
    assertThat(checks.count).isZero()
  }

  @Test
  @Suppress("DEPRECATION")
  fun `closeAllExcept with no file keeps only the pinned tabs`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val pinned = openTab(LightVirtualFile("pinned.txt"))
    openTab(LightVirtualFile("closed.txt"))
    val window = requireNotNull(manager.currentWindow)
    window.setFilePinned(pinned, true)

    window.closeAllExcept(null)

    assertThat(window.composites().toList()).containsExactly(pinned)
  }

  private fun openTab(file: VirtualFile): EditorComposite {
    manager.openFile(file, true)
    return requireNotNull(manager.currentWindow?.getComposite(file))
  }

  private fun openInTwoWindows(file: VirtualFile): Pair<EditorWindow, EditorWindow> {
    openTab(file)
    val window = requireNotNull(manager.currentWindow)
    manager.createSplitter(SwingConstants.VERTICAL, window)
    val otherWindow = manager.windows.single { it !== window }
    assertThat(otherWindow.isFileOpen(file)).isTrue()
    return window to otherWindow
  }

  private fun registerCheck(canClose: (VirtualFile) -> Boolean): CountingPreCloseCheck {
    val check = CountingPreCloseCheck(canClose)
    EditorTabPreCloseCheck.EP_NAME.point.registerExtension(check, disposable)
    return check
  }
}
