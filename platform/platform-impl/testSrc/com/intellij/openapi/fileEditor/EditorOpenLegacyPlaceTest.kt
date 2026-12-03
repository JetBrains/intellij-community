// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import javax.swing.SwingConstants

/**
 * The window of an open through the old blocking API. The old API takes the place from the current input event.
 * The test names no open request, so it also runs on a tree where the manager reads the input event itself.
 */
@TestApplication
class EditorOpenLegacyPlaceTest : FileEditorManagerTestBase() {
  enum class LegacyOpen { FILE, FILE_WITH_FOCUS, FILE_WITH_SEARCH, EDITOR, TEXT_EDITOR, NAVIGATE }

  @ParameterizedTest
  @EnumSource(LegacyOpen::class)
  fun `an old blocking open reads the right split gesture`(api: LegacyOpen): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val openFile = openSourceFile("1.txt")
      val window = currentWindow()
      val file = getSourceFile("2.txt")

      dispatchOpenInRightSplitGesture(disposable) { open(api, file) }

      assertThat(window.fileList).containsExactly(openFile)
      val rightWindow = manager.windows.single { it !== window }
      assertThat(rightWindow.fileList).containsExactly(file)
    }

  @ParameterizedTest
  @EnumSource(LegacyOpen::class)
  fun `an old blocking open with no gesture uses the current window`(api: LegacyOpen): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val openFile = openSourceFile("1.txt")
      val window = currentWindow()
      val file = getSourceFile("2.txt")

      open(api, file)

      assertThat(manager.windows).containsExactly(window)
      assertThat(window.fileList).containsExactly(openFile, file)
    }

  /** The search for an open tab adds the other splitters to the search. A window of the same splitters wins without it. */
  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun `an old blocking open shows the tab of the other window of the same splitters`(searchForOpen: Boolean): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val (file, first, second) = openTwoWindows()

      manager.openFile(file, true, searchForOpen)

      assertThat(second.fileList).doesNotContain(file)
      assertThat(first.fileList).containsExactly(file)
      assertThat(manager.currentWindow).isSameAs(first)
    }

  private fun open(api: LegacyOpen, file: VirtualFile) {
    when (api) {
      LegacyOpen.FILE -> manager.openFile(file)
      LegacyOpen.FILE_WITH_FOCUS -> manager.openFile(file, true)
      LegacyOpen.FILE_WITH_SEARCH -> manager.openFile(file, true, true)
      LegacyOpen.EDITOR -> manager.openEditor(OpenFileDescriptor(project, file), true)
      LegacyOpen.TEXT_EDITOR -> manager.openTextEditor(OpenFileDescriptor(project, file), true)
      LegacyOpen.NAVIGATE -> OpenFileDescriptor(project, file).navigate(true)
    }
  }

  /** Two windows. The first window shows only 1.txt. The second window shows only 2.txt and is the current window. */
  private fun openTwoWindows(): TwoWindows {
    val file = openSourceFile("1.txt")
    val first = currentWindow()
    manager.createSplitter(SwingConstants.VERTICAL, first)
    val second = assertThatNotNull(manager.getNextWindow(first))
    manager.currentWindow = second
    openSourceFile("2.txt")
    manager.closeFile(file, second)
    assertThat(currentWindow()).isSameAs(second)
    assertThat(first.fileList).containsExactly(file)
    assertThat(second.fileList).doesNotContain(file)
    return TwoWindows(file, first, second)
  }

  private data class TwoWindows(val file: VirtualFile, val first: EditorWindow, val second: EditorWindow)
}
