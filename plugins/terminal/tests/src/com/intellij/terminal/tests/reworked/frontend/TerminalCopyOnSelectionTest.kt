package com.intellij.terminal.tests.reworked.frontend

import com.intellij.mock.MockFocusManager
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.editor.impl.DocumentImpl
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.platform.util.coroutines.childScope
import com.intellij.terminal.JBTerminalSystemSettingsProviderBase
import com.intellij.terminal.actions.TerminalPlatformDataKeys
import com.intellij.terminal.frontend.view.impl.TerminalEditorFactory
import com.intellij.terminal.tests.reworked.util.TerminalTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.block.ui.getClipboardText
import org.jetbrains.plugins.terminal.util.terminalProjectScope
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.OS

@TestApplication
internal class TerminalCopyOnSelectionTest {
  private val project get() = projectFixture.get()

  @TestDisposable
  private lateinit var testRootDisposable: Disposable

  @BeforeEach
  fun requireNotLinux() {
    Assumptions.assumeTrue(OS.current() != OS.LINUX, "Can't run this test on Linux because non-headless mode is required to access system selection content")
  }

  @Test
  fun `copy on selection works for single selection and does not clear clipboard when selection becomes empty`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val editor = createTerminalEditor()
    editor.document.setText(
      """
      first
      second
      third
      """.trimIndent()
    )

    // Select "first"
    editor.selectionModel.setSelection(0, 5)
    assertThat(getClipboardText()).isEqualTo("first")

    // Clearing the selection fires a selection change event with an empty selection.
    editor.selectionModel.removeSelection()
    assertThat(getClipboardText()).isEqualTo("first")
  }

  @Test
  fun `copy on selection works for block selection and does not clear clipboard when block selection is cleared`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val editor = createTerminalEditor()
    editor.document.setText(
      """
      first
      second
      third
      """.trimIndent()
    )

    // A vertical (block) selection is copied to the clipboard.
    editor.selectionModel.setBlockSelection(LogicalPosition(0, 1), LogicalPosition(2, 4))
    assertThat(getClipboardText()).isEqualTo("irs\neco\nhir")

    // Clearing the block selection collapses back to a single caret (as a click does) and fires a
    // selection change event with an empty selection. It must not overwrite the clipboard.
    editor.caretModel.removeSecondaryCarets()
    editor.selectionModel.removeSelection(true)
    assertThat(getClipboardText()).isEqualTo("irs\neco\nhir")
  }

  @Test
  fun `copy on selection keeps a line of a block selection that ends before the block`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val editor = createTerminalEditor()
    editor.document.setText(
      """
      # abcdef
      #
      # mnopqr
      """.trimIndent()
    )

    editor.selectionModel.setBlockSelection(LogicalPosition(0, 4), LogicalPosition(2, 7))
    assertThat(getClipboardText()).isEqualTo("cde\n\nopq")
  }

  @Test
  fun `copy on selection keeps a line of a block selection that ends before the block in the alternate buffer editor`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val editor = createTerminalEditor { project, settings, scope ->
      TerminalEditorFactory.createAlternateBufferEditor(project, settings, DocumentImpl("", true), scope)
    }
    editor.document.setText(
      """
      # abcdef
      #
      # mnopqr
      """.trimIndent()
    )

    editor.selectionModel.setBlockSelection(LogicalPosition(0, 4), LogicalPosition(2, 7))
    assertThat(getClipboardText()).isEqualTo("cde\n\nopq")
  }

  @Test
  fun `copy on selection does not change clipboard when escape removes block selection`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val editor = createTerminalEditor()
    editor.document.setText(
      """
      first
      second
      third
      """.trimIndent()
    )
    editor.selectionModel.setBlockSelection(LogicalPosition(0, 1), LogicalPosition(2, 4))
    assertThat(getClipboardText()).isEqualTo("irs\neco\nhir")

    val action = ActionManager.getInstance().getAction("Terminal.Escape")
    val context = SimpleDataContext.builder()
      .add(CommonDataKeys.PROJECT, project)
      .add(TerminalPlatformDataKeys.EDITOR_KEY, editor)
      .build()
    val event = AnActionEvent.createEvent(action, context, null, "", ActionUiKind.NONE, null)
    ActionUtil.updateAction(action, event)
    check(event.presentation.isEnabledAndVisible) { "Setup failed: Terminal.Escape is not enabled" }
    ActionUtil.performAction(action, event)

    assertThat(editor.selectionModel.hasSelection(true)).isFalse()
    assertThat(getClipboardText()).isEqualTo("irs\neco\nhir")
  }

  @Test
  fun `copy on selection works in the alternate buffer editor`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val editor = createTerminalEditor { project, settings, scope ->
      TerminalEditorFactory.createAlternateBufferEditor(project, settings, DocumentImpl("", true), scope)
    }
    editor.document.setText(
      """
      first
      second
      """.trimIndent()
    )

    // Select "second"
    editor.selectionModel.setSelection(6, 12)
    assertThat(getClipboardText()).isEqualTo("second")
  }

  private fun createTerminalEditor(
    createEditor: (Project, JBTerminalSystemSettingsProviderBase, CoroutineScope) -> Editor = TerminalEditorFactory::createOutputEditor,
  ): Editor {
    val scope = terminalProjectScope(project).childScope("TerminalEditor").also {
      Disposer.register(testRootDisposable) { it.cancel() }
    }
    val editor = createEditor(
      project,
      object : JBTerminalSystemSettingsProviderBase() {
        override fun copyOnSelect(): Boolean = true
      },
      scope
    )
    // Copy on selection only works if terminal is the focus owner.
    TerminalTestUtil.replaceKeyboardFocusManager(
      testRootDisposable,
      MockFocusManager(editor.contentComponent)
    )
    return editor
  }

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }
}
