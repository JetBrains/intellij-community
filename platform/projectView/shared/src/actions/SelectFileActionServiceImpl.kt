// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.projectView.actions

import com.intellij.ide.SelectInContext
import com.intellij.ide.SelectInManager
import com.intellij.ide.SelectInTarget
import com.intellij.ide.actions.SelectInContextImpl
import com.intellij.ide.impl.ProjectViewSelectInGroupTarget
import com.intellij.ide.projectView.ProjectView
import com.intellij.ide.projectView.actions.SelectFileActionService
import com.intellij.ide.projectView.impl.ProjectViewImpl
import com.intellij.ide.projectView.impl.isProjectViewSplit
import com.intellij.idea.ActionsBundle
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.actionSystem.PlatformDataKeys.TOOL_WINDOW
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.keymap.KeymapUtil.getFirstKeyboardShortcutText
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.wm.ToolWindowId.PROJECT_VIEW
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.ui.ComponentUtil

private const val SELECT_CONTEXT_FILE = "SelectInProjectView"
private const val SELECT_OPENED_FILE = "SelectOpenedFileInProjectView"

internal class SelectFileActionServiceImpl : SelectFileActionService {
  override fun actionPerformed(event: AnActionEvent) {
    when (getActionId(event)) {
      SELECT_CONTEXT_FILE -> getSelector(event)?.run { target.selectIn(context, true) }
      SELECT_OPENED_FILE ->
        if (Registry.`is`("ide.selectIn.works.as.revealIn.when.project.view.focused")) {
          ActionManager.getInstance().getAction("RevealIn")?.actionPerformed(event)
        } else {
          if (shouldUseLastFocusedEditor(event)) {
            getView(event)?.selectOpenedFileUsingLastFocusedEditor()
          }
          else {
            getView(event)?.selectOpenedFile()
          }
        }
    }
  }

  private fun shouldUseLastFocusedEditor(event: AnActionEvent): Boolean {
    // When the action is invoked by clicking the button in the tool window title,
    // it's tricky to figure out which file to select:
    // - If the project view is docked to the IDE frame, it feels more natural that the active editor
    //   in the same frame is used;
    // - but if a detached editor was just active, and the IDE frame became focused
    //   by the same mouse click that invoked this action, then it feels more natural
    //   that that detached editor should be used instead;
    // - if, on the other hand, the project view is windowed or floating, then
    //   it always makes sense to use the last focused editor.
    if (event.place != ActionPlaces.TOOLWINDOW_TITLE) return false // All of this makes sense only for the tool window button click.
    val projectFrame = WindowManagerEx.getInstanceEx().getFrame(event.project)
    val projectViewFrame = ComponentUtil.getWindow(event.dataContext.getData(PlatformDataKeys.CONTEXT_COMPONENT))
    val docked = projectFrame != null && projectFrame == projectViewFrame
    if (!docked) {
      LOG.debug("Forcing use of the last focused editor because the project view is detached")
      return true
    }
    val wasJustActivated = projectFrame.wasJustActivatedByClick
    if (wasJustActivated) {
      LOG.debug("Forcing use of the last focused editor because the IDE frame was activated " +
                "by pressing the Select Opened File button")
      return true
    }
    return false
  }

  override fun update(event: AnActionEvent) {
    val id = getActionId(event)
    event.presentation.text = ActionsBundle.actionText(id)
    event.presentation.description = ActionsBundle.actionDescription(id)
    LOG.debug { "SelectFileAction#update $id" }
    when (id) {
      SELECT_CONTEXT_FILE -> {
        event.presentation.isEnabledAndVisible = getSelector(event)?.run { target.canSelect(context) } == true
      }
      SELECT_OPENED_FILE -> {
        val view = getView(event)
        event.presentation.isEnabled = event.getData(PlatformDataKeys.LAST_ACTIVE_FILE_EDITOR) != null
        event.presentation.isVisible = view?.isSelectOpenedFileEnabled == true
        LOG.debug { "SelectFileAction#update isVisible=${event.presentation.isVisible}" }
        event.project?.let { project ->
          if (event.presentation.isVisible && getFirstKeyboardShortcutText(id).isEmpty()) {
            val shortcut = getFirstKeyboardShortcutText("SelectIn")
            if (shortcut.isNotEmpty()) {
              val index = 1 + SelectInManager.getInstance(project).targetList.indexOfFirst { it is ProjectViewSelectInGroupTarget }
              if (index >= 1) event.presentation.text = "${event.presentation.text} ($shortcut, $index)"
            }
          }
        }
      }
    }
  }

  private data class Selector(val target: SelectInTarget, val context: SelectInContext)

  private fun getSelector(event: AnActionEvent): Selector? {
    val target = SelectInManager.findSelectInTarget(PROJECT_VIEW, event.project) ?: return null
    val context = SelectInContextImpl.createContext(event) ?: return null
    return Selector(target, context)
  }

  /**
   * The Project View that shows the button. In the classic view, the project of the event can be a frame guest, which has
   * no Project View: the Project View of its frame owner shows its files.
   */
  private fun getView(event: AnActionEvent): View? {
    return if (isProjectViewSplit()) {
      event.project
        ?.let { project -> SelectInSplitProjectView.getInstance(project) }
        ?.let { impl -> SplitView(impl) }
    }
    else {
      // do not force init of ProjectView from action update
      IdeFrameGuests.frameOwnerOf(event)
        ?.let { project -> ProjectView.getInstanceIfCreated(project) as? ProjectViewImpl }
        ?.let { impl -> LegacyView(impl) }
    }
  }

  private fun getActionId(event: AnActionEvent) =
    when (event.getData(TOOL_WINDOW)?.id) {
      PROJECT_VIEW -> SELECT_OPENED_FILE
      else -> SELECT_CONTEXT_FILE
    }
}

private sealed interface View {
  val isSelectOpenedFileEnabled: Boolean
  fun selectOpenedFileUsingLastFocusedEditor()
  fun selectOpenedFile()
}

private class LegacyView(private val impl: ProjectViewImpl) : View {
  override val isSelectOpenedFileEnabled: Boolean
    get() = impl.isSelectOpenedFileEnabled

  override fun selectOpenedFileUsingLastFocusedEditor() {
    impl.selectOpenedFileUsingLastFocusedEditor()
  }

  override fun selectOpenedFile() {
    impl.selectOpenedFile()
  }
}

private class SplitView(private val impl: SelectInSplitProjectView): View {
  override val isSelectOpenedFileEnabled: Boolean
    get() = impl.isSelectOpenedFileEnabled()

  override fun selectOpenedFileUsingLastFocusedEditor() {
    impl.selectOpenedFile(EditorChoice.LAST_FOCUSED_ONLY)
  }

  override fun selectOpenedFile() {
    impl.selectOpenedFile(EditorChoice.ALL_SELECTED)
  }
}

private val LOG = logger<SelectFileActionServiceImpl>()
