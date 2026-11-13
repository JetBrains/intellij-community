// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.projectView.frontend.actions

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindowId
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.platform.projectView.actions.ProjectViewActionSupport
import com.intellij.platform.projectView.frontend.window.ProjectViewToolWindowServiceImpl
import com.intellij.platform.projectView.pane.ProjectViewPaneId
import com.intellij.platform.projectView.settings.ProjectViewPaneOptionDTO
import com.intellij.platform.projectView.settings.ProjectViewPaneSettingsStateDTO
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.ui.UIUtil
import javax.swing.SwingUtilities

/**
 * An event that makes Always Select Opened File select the opened file.
 *
 * The selection starts later than the event.
 * Before the selection, [isStillWanted] checks that the selection is still necessary.
 */
internal sealed interface AutoSelectTrigger {
  /**
   * Returns `true` while the cause of the event is still true.
   */
  @RequiresEdt
  fun isStillValid(project: Project): Boolean
}

/**
 * An editor got the focus.
 * The trigger is valid while the editor has the focus and belongs to a file editor of the project.
 */
internal data class EditorFocused(val editor: Editor) : AutoSelectTrigger {
  override fun isStillValid(project: Project): Boolean {
    if (editor.isDisposed || !UIUtil.isFocusAncestor(editor.component)) return false
    return FileEditorManager.getInstance(project).allEditors.any { fileEditor ->
      SwingUtilities.isDescendingFrom(editor.component, fileEditor.component)
    }
  }
}

/**
 * The selected file editor changed.
 * The trigger is valid while the file editor is still selected and the current pane does not have the focus.
 */
internal data class SelectedEditorChanged(val fileEditor: FileEditor) : AutoSelectTrigger {
  override fun isStillValid(project: Project): Boolean {
    if (FileEditorManagerEx.getInstanceEx(project).selectedEditorFlow.value != fileEditor) return false
    val currentPane = ProjectViewToolWindowServiceImpl.getInstance(project).currentPaneFlow.value ?: return true
    return !UIUtil.isFocusAncestor(currentPane.component)
  }
}

/**
 * The current pane changed.
 * The trigger is valid while the pane is still the current pane.
 */
internal data class PaneChanged(val paneId: ProjectViewPaneId) : AutoSelectTrigger {
  override fun isStillValid(project: Project): Boolean = currentPaneId(project) == paneId
}

/**
 * The Project View became visible.
 * The trigger is valid while the Project View is visible.
 */
internal data object ProjectViewShown : AutoSelectTrigger {
  override fun isStillValid(project: Project): Boolean {
    return ToolWindowManager.getInstance(project).getToolWindow(ToolWindowId.PROJECT_VIEW)?.isVisible == true
  }
}

/**
 * Always Select Opened File became on while the current pane stayed the same.
 * The trigger is valid while the pane is still the current pane.
 * A change of the current pane is a [PaneChanged] trigger.
 */
internal data class OptionTurnedOn(val paneId: ProjectViewPaneId) : AutoSelectTrigger {
  override fun isStillValid(project: Project): Boolean = currentPaneId(project) == paneId
}

/**
 * Returns `true` if Always Select Opened File is on and the cause of the trigger is still true.
 */
@RequiresEdt
internal fun AutoSelectTrigger.isStillWanted(project: Project): Boolean {
  return ProjectViewActionSupport.getInstance(project).getActionState()?.isAutoscrollFromSourceEnabled == true &&
         isStillValid(project)
}

internal val ProjectViewPaneSettingsStateDTO.isAutoscrollFromSourceEnabled: Boolean
  get() = optionStates[ProjectViewPaneOptionDTO.AUTOSCROLL_FROM_SOURCE]?.isSelected == true

private fun currentPaneId(project: Project): ProjectViewPaneId? {
  return ProjectViewToolWindowServiceImpl.getInstance(project).currentPaneDescriptor?.id
}
