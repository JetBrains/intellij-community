package com.intellij.terminal.tests.reworked.frontend

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.terminal.actions.TerminalPlatformDataKeys
import org.assertj.core.api.Assertions.assertThat

/**
 * Runs the terminal action [actionId] on [editor] as a shortcut does. The action must be enabled and visible after its update.
 */
internal fun performTerminalAction(project: Project, editor: Editor, actionId: String) {
  val action = ActionManager.getInstance().getAction(actionId) ?: error("Unknown action: $actionId")
  val context = SimpleDataContext.builder()
    .add(CommonDataKeys.PROJECT, project)
    .add(TerminalPlatformDataKeys.EDITOR_KEY, editor)
    .build()
  val event = AnActionEvent.createEvent(action, context, null, "", ActionUiKind.NONE, null)
  ActionUtil.updateAction(action, event)
  assertThat(event.presentation.isEnabledAndVisible)
    .describedAs("$actionId is not enabled and visible")
    .isTrue()
  ActionUtil.performAction(action, event)
}
