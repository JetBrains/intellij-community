// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.EditorTabPlace
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager
import com.intellij.openapi.fileEditor.workspace.inputEventTabPlace
import com.intellij.openapi.options.advanced.AdvancedSettings
import com.intellij.openapi.options.advanced.AdvancedSettingsImpl
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.swing.JRootPane
import javax.swing.SwingConstants

/**
 * The window that an [EditorOpenRequest] opens its tab in, for each [EditorTabPlace] and for each form of the open.
 * The manager takes the place only from the request. It does not read the input event.
 */
@TestApplication
class EditorOpenPlaceTest : FileEditorManagerTestBase() {
  enum class OpenForm { OPEN, OPEN_NO_WAIT, OPEN_BLOCKING, OPEN_BLOCKING_NO_WAIT }

  @Test
  fun `background opens update the actions of the selected tab once for the whole row`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val selected = openSourceFile("1.txt")
      val window = currentWindow()
      val tabs = window.tabbedPane.editorTabs
      val root = if (tabs.rootPane == null) JRootPane().apply { contentPane.add(window.owner) } else null
      try {
        val updated = CompletableDeferred<Unit>()
        val sizes = mutableListOf<Int>()
        val action = object : DumbAwareAction() {
          override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
          override fun actionPerformed(e: AnActionEvent) {}
          override fun update(e: AnActionEvent) {
            sizes.add(tabs.tabCount)
            if (tabs.tabCount == 3) updated.complete(Unit)
          }
        }
        tabs.getTabAt(0).setTabLabelActions(DefaultActionGroup(action), ActionPlaces.EDITOR_TAB)
        tabs.updateTabActions(true)
        assertThat(sizes).contains(1)
        sizes.clear()
        val before = getSourceFile("2.txt")
        val after = getSourceFile("3.txt")
        manager.openBlocking(EditorOpenRequest(before, EditorTabActivation.BACKGROUND, window.tabPlace(0), waitForAvailability = false))
        manager.openBlocking(EditorOpenRequest(after, EditorTabActivation.BACKGROUND, window.tabPlace(2), waitForAvailability = false))
        assertThat(sizes).isEmpty()
        assertThat(window.selectedFile).isEqualTo(selected)
        assertThat(window.fileList).containsExactly(before, selected, after)
        updated.await()
        assertThat(sizes).containsExactly(3)
      }
      finally {
        root?.contentPane?.remove(window.owner)
      }
    }

  @ParameterizedTest
  @EnumSource(OpenForm::class)
  fun `the default place ignores the input event`(form: OpenForm): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val openFile = openSourceFile("1.txt")
      val window = currentWindow()
      val file = getSourceFile("2.txt")

      openInRightSplitGesture(form) { EditorOpenRequest(file, EditorTabActivation.SELECT) }

      assertThat(manager.windows).containsExactly(window)
      assertThat(window.fileList).containsExactly(openFile, file)
    }

  @ParameterizedTest
  @EnumSource(OpenForm::class)
  fun `the place of the input event is the right split`(form: OpenForm): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val openFile = openSourceFile("1.txt")
      val window = currentWindow()
      val file = getSourceFile("2.txt")

      openInRightSplitGesture(form) { EditorOpenRequest(file, EditorTabActivation.SELECT, inputEventTabPlace()) }

      assertThat(window.fileList).containsExactly(openFile)
      val rightWindow = manager.windows.single { it !== window }
      assertThat(rightWindow.fileList).containsExactly(file)
    }

  @Test
  fun `the input event names a place only on the EDT`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    assertThat(inputEventTabPlace()).isEqualTo(EditorTabPlace.Default)
    dispatchOpenInRightSplitGesture(disposable) {
      assertThat(inputEventTabPlace()).isEqualTo(EditorTabPlace.RightSplit)
      val placeOffEdt = CompletableFuture.supplyAsync { inputEventTabPlace() }.get(10, TimeUnit.SECONDS)
      assertThat(placeOffEdt).isEqualTo(EditorTabPlace.Default)
    }
  }

  @ParameterizedTest
  @EnumSource(OpenForm::class)
  fun `the place of a window wins over an open tab`(form: OpenForm): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val (file, first, second) = openTwoWindows()

      open(form, EditorOpenRequest(file, EditorTabActivation.SELECT, second.tabPlace(), reuseOpen = true))

      assertThat(second.fileList).contains(file)
      assertThat(first.fileList).containsExactly(file)
      assertThat(manager.currentWindow).isSameAs(second)
    }

  @ParameterizedTest
  @EnumSource(OpenForm::class)
  fun `the place of a window puts only a new tab at its index`(form: OpenForm): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val first = openSourceFile("1.txt")
      val second = openSourceFile("2.txt")
      val window = currentWindow()
      val file = getSourceFile("3.txt")

      open(form, EditorOpenRequest(file, EditorTabActivation.SELECT, window.tabPlace(0)))
      assertThat(window.fileList).containsExactly(file, first, second)

      // the tab of 2.txt is open, so it keeps its index
      open(form, EditorOpenRequest(second, EditorTabActivation.SELECT, window.tabPlace(0)))
      assertThat(window.fileList).containsExactly(file, first, second)
      assertThat(window.selectedFile).isEqualTo(second)
    }

  @ParameterizedTest
  @EnumSource(OpenForm::class)
  fun `the place of a disposed window is the default place`(form: OpenForm): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val (openFile, first, second) = openTwoWindows()
      val place = second.tabPlace(0)
      manager.closeFile(getSourceFile("2.txt"), second)
      assertThat(second.isDisposed).isTrue()
      val file = getSourceFile("3.txt")

      open(form, EditorOpenRequest(file, EditorTabActivation.SELECT, place))

      assertThat(manager.windows).containsExactly(first)
      // the index goes with the disposed window
      assertThat(first.fileList).containsExactly(openFile, file)
    }

  /** `reuseOpen` adds the other splitters to the search. A window of the same splitters wins without it. */
  @ParameterizedTest
  @EnumSource(OpenForm::class)
  fun `the default place shows the tab of the other window of the same splitters`(form: OpenForm): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val (file, first, second) = openTwoWindows()

      for (reuseOpen in listOf(false, true)) {
        manager.currentWindow = second
        open(form, EditorOpenRequest(file, EditorTabActivation.SELECT, reuseOpen = reuseOpen))

        assertThat(second.fileList).describedAs("reuseOpen=$reuseOpen").doesNotContain(file)
        assertThat(first.fileList).describedAs("reuseOpen=$reuseOpen").containsExactly(file)
        assertThat(manager.currentWindow).describedAs("reuseOpen=$reuseOpen").isSameAs(first)
      }
    }

  @ParameterizedTest
  @EnumSource(OpenForm::class)
  fun `the default place is the current window when the inactive splitter setting is off`(form: OpenForm): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      (AdvancedSettings.getInstance() as AdvancedSettingsImpl)
        .setSetting(FileEditorManagerImpl.EDITOR_OPEN_INACTIVE_SPLITTER, false, disposable)
      val (file, first, second) = openTwoWindows()

      open(form, EditorOpenRequest(file, EditorTabActivation.SELECT, reuseOpen = true))

      assertThat(second.fileList).contains(file)
      assertThat(first.fileList).containsExactly(file)
      assertThat(manager.currentWindow).isSameAs(second)
    }

  @ParameterizedTest
  @EnumSource(OpenForm::class)
  fun `the right split place with no tab is the default place`(form: OpenForm): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val file = getSourceFile("1.txt")

      open(form, EditorOpenRequest(file, EditorTabActivation.SELECT, EditorTabPlace.RightSplit))

      assertThat(manager.windows).hasSize(1)
      assertThat(currentWindow().fileList).containsExactly(file)
    }

  @ParameterizedTest
  @EnumSource(OpenForm::class)
  fun `the right split place splits one time and then uses the window on the right`(form: OpenForm): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val openFile = openSourceFile("1.txt")
      val left = currentWindow()
      val file = getSourceFile("2.txt")
      val nextFile = getSourceFile("3.txt")

      open(form, EditorOpenRequest(file, EditorTabActivation.SELECT, EditorTabPlace.RightSplit))
      val right = manager.windows.single { it !== left }
      assertThat(left.fileList).containsExactly(openFile)
      assertThat(right.fileList).containsExactly(file)

      manager.currentWindow = left
      open(form, EditorOpenRequest(nextFile, EditorTabActivation.SELECT, EditorTabPlace.RightSplit))
      assertThat(manager.windows).containsExactlyInAnyOrder(left, right)
      assertThat(left.fileList).containsExactly(openFile)
      assertThat(right.fileList).containsExactlyInAnyOrder(file, nextFile)

      // the right window has the tab of 2.txt, so the open selects it
      manager.currentWindow = left
      open(form, EditorOpenRequest(file, EditorTabActivation.SELECT, EditorTabPlace.RightSplit))
      assertThat(manager.windows).containsExactlyInAnyOrder(left, right)
      assertThat(left.fileList).containsExactly(openFile)
      assertThat(right.selectedFile).isEqualTo(file)
    }

  @ParameterizedTest
  @EnumSource(OpenForm::class)
  fun `the new window place opens a dock window and reuses its tab with reuseOpen`(form: OpenForm): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val openFile = openSourceFile("1.txt")
      val main = currentWindow()
      val file = getSourceFile("2.txt")
      val place = EditorTabPlace.NewWindow(singleEditor = false)
      try {
        val composite = open(form, EditorOpenRequest(file, EditorTabActivation.SELECT, place))
        val dockWindow = dockWindows().single()
        assertThat(dockWindow.fileList).containsExactly(file)
        assertThat(main.fileList).containsExactly(openFile)

        val reused = open(
          form,
          EditorOpenRequest(
            file, EditorTabActivation.SELECT, place, reuseOpen = true
          )
        )
        assertThat(reused).isSameAs(composite)
        assertThat(dockWindows()).containsExactly(dockWindow)

        // the default place finds the tab of the dock window with reuseOpen
        open(form, EditorOpenRequest(file, EditorTabActivation.SELECT, reuseOpen = true))
        assertThat(dockWindows()).containsExactly(dockWindow)
        assertThat(main.fileList).containsExactly(openFile)
      }
      finally {
        closeEachTab(file)
      }
    }

  @ParameterizedTest
  @EnumSource(OpenForm::class)
  fun `the new window place does not reuse a tab of the main window`(form: OpenForm): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val file = openSourceFile("1.txt")
      val main = currentWindow()
      try {
        open(
          form,
          EditorOpenRequest(
            file,
            EditorTabActivation.SELECT,
            EditorTabPlace.NewWindow(singleEditor = false),
            reuseOpen = true
          )
        )

        assertThat(dockWindows().single().fileList).containsExactly(file)
        assertThat(main.fileList).containsExactly(file)
      }
      finally {
        closeEachTab(file)
      }
    }

  @Test
  fun `a reuse open reuses the tab of a dock window and keeps one history entry`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      openSourceFile("1.txt")
      val file = getSourceFile("2.txt")
      val place = EditorTabPlace.NewWindow(singleEditor = false)
      try {
        val composite = manager.openBlocking(EditorOpenRequest(file, EditorTabActivation.SELECT, place))
        val dockWindow = dockWindows().single()
        val reopened = manager.openBlocking(EditorOpenRequest(file, EditorTabActivation.SELECT, place, reuseOpen = true))

        assertThat(reopened).isSameAs(composite)
        assertThat(dockWindows()).containsExactly(dockWindow)
        val history = WorkspaceFileEditorManager.getInstance(project).getTabSelectionHistory()
        assertThat(history.first()).isEqualTo(dockWindow to composite)
        assertThat(history.filter { it.second === composite }).hasSize(1)
      }
      finally {
        closeEachTab(file)
      }
    }

  private fun dockWindows(): List<EditorWindow> = manager.windows.filter { it.owner !== manager.mainSplitters }

  /** Closes the tab of [file] in each window. The hooks of the test close only the tabs of the active splitters. */
  private fun closeEachTab(file: VirtualFile) {
    for (window in manager.windows.filter { it.isFileOpen(file) }) {
      manager.closeFile(file, window)
    }
  }

  private suspend fun open(form: OpenForm, request: EditorOpenRequest): FileEditorComposite {
    val composite = when (form) {
      OpenForm.OPEN -> manager.open(request)
      OpenForm.OPEN_NO_WAIT -> manager.open(request.copy(waitForAvailability = false))
      OpenForm.OPEN_BLOCKING -> manager.openBlocking(request)
      OpenForm.OPEN_BLOCKING_NO_WAIT -> manager.openBlocking(
        request.copy(
          waitForAvailability = false
        )
      )
    }
    // an open with no wait returns before the editors, and the test leaves no open in work
    (composite as? EditorComposite)?.waitForAvailable()
    return composite
  }

  /** Starts the open inside the "Open in Right Split" gesture. [request] runs while the gesture is the current input event. */
  private suspend fun openInRightSplitGesture(form: OpenForm, request: () -> EditorOpenRequest): FileEditorComposite = coroutineScope {
    lateinit var opening: Deferred<FileEditorComposite>
    dispatchOpenInRightSplitGesture(disposable) {
      opening = async(start = CoroutineStart.UNDISPATCHED) { open(form, request()) }
    }
    opening.await()
  }

  /** Two windows. The first window shows only 1.txt. The second window shows only 2.txt and is the current window. */
  private fun openTwoWindows(): TwoWindows {
    val file = openSourceFile("1.txt")
    val first = currentWindow()
    manager.createSplitter(SwingConstants.VERTICAL, first)
    val second = assertThatNotNull(manager.getNextWindow(first))
    manager.openBlocking(EditorOpenRequest(getSourceFile("2.txt"), EditorTabActivation.FOCUS, second.tabPlace()))
    manager.closeFile(file, second)
    assertThat(currentWindow()).isSameAs(second)
    assertThat(first.fileList).containsExactly(file)
    assertThat(second.fileList).doesNotContain(file)
    return TwoWindows(file, first, second)
  }

  private data class TwoWindows(val file: VirtualFile, val first: EditorWindow, val second: EditorWindow)
}
