package com.intellij.terminal.frontend.toolwindow.impl

import com.intellij.openapi.fileEditor.FileEditorManagerKeys
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.inputEventTabPlace
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.impl.content.ToolWindowInEditorSupport
import com.intellij.terminal.frontend.editor.TerminalViewVirtualFile
import com.intellij.terminal.frontend.toolwindow.TerminalToolWindowTab
import com.intellij.terminal.frontend.toolwindow.getTerminalTab
import com.intellij.ui.content.Content

internal class TerminalInEditorSupport : ToolWindowInEditorSupport {
  override fun canOpenInEditor(project: Project, content: Content): Boolean {
    return content.getTerminalTab() != null || content.getPendingTerminalTab() != null
  }

  override fun openInEditor(content: Content, targetWindow: EditorWindow) {
    content.buildPendingTerminalTab(targetWindow.manager.project)
    val terminalTab = content.getTerminalTab() ?: return
    openReworkedTerminalInEditor(terminalTab, targetWindow)
  }

  private fun openReworkedTerminalInEditor(
    tab: TerminalToolWindowTab,
    editorWindow: EditorWindow,
  ) {
    val file = TerminalViewVirtualFile(tab)

    file.putUserData(FileEditorManagerKeys.CLOSING_TO_REOPEN, true)
    try {
      val manager = editorWindow.manager
      val place = editorWindow.takeIf { !it.isDisposed }?.tabPlace() ?: inputEventTabPlace()
      manager.openFileBlocking(EditorOpenRequest(file, EditorTabActivation.FOCUS, place))
    }
    finally {
      file.putUserData(FileEditorManagerKeys.CLOSING_TO_REOPEN, null)
    }
  }
}