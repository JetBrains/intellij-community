// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:OptIn(AwaitCancellationAndInvoke::class)

package com.intellij.platform.projectView.frontend.actions

import com.intellij.openapi.application.UI
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.ex.EditorEventMulticasterEx
import com.intellij.openapi.editor.ex.FocusChangeListener
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowId
import com.intellij.openapi.wm.ex.ToolWindowManagerListener
import com.intellij.platform.projectView.frontend.pane.id
import com.intellij.platform.projectView.frontend.window.PROJECT_VIEW_PANE_KEY
import com.intellij.platform.projectView.frontend.window.ProjectViewToolWindowServiceImpl
import com.intellij.platform.projectView.pane.ProjectViewPaneId
import com.intellij.ui.content.ContentManagerEvent
import com.intellij.ui.content.ContentManagerListener
import com.intellij.util.AwaitCancellationAndInvoke
import com.intellij.util.asDisposable
import com.intellij.util.awaitCancellationAndInvoke
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.awt.event.FocusEvent

@Service(Service.Level.PROJECT)
internal class SplitProjectViewAutoscrollFromSource(
  private val project: Project,
) {
  companion object {
    fun getInstance(project: Project): SplitProjectViewAutoscrollFromSource = project.service()
  }

  suspend fun manage(toolWindow: ToolWindow) {
    coroutineScope {
      val selectInService = SelectInSplitProjectViewImpl.getInstance(project)
      val toolWindowService = ProjectViewToolWindowServiceImpl.getInstance(project)

      // Call it when the event happens, not later: see SelectTaskQueue.trigger.
      fun schedule(trigger: AutoSelectTrigger) {
        LOG.debug { "Scheduling Select Opened File for $trigger" }
        selectInService.autoSelectOpenedFile(trigger)
      }

      launch(CoroutineName("Always select opened file on/off")) {
        var previous: PaneOptionValue? = null
        toolWindowService.getActionSupport().getPaneActionStateFlow().map { (paneId, actionState) ->
          PaneOptionValue(paneId, actionState?.isAutoscrollFromSourceEnabled == true)
        }.distinctUntilChanged().collect { current ->
          // The first value counts as "turned on", so that the selection follows the opened file from the start.
          // A change of the pane is a PaneChanged trigger.
          val isTurnedOn = current.isOn && previous.let { it == null || it.paneId == current.paneId && !it.isOn }
          previous = current
          if (isTurnedOn) {
            schedule(OptionTurnedOn(current.paneId))
          }
        }
      }
      launch(CoroutineName("Selected editor")) {
        FileEditorManagerEx.getInstanceEx(project).selectedEditorFlow.collect { fileEditor ->
          if (fileEditor != null) {
            schedule(SelectedEditorChanged(fileEditor))
          }
        }
      }
      launch(Dispatchers.UI + CoroutineName("Selected pane")) {
        // Do not collect ProjectViewToolWindowServiceImpl.currentPaneFlow here.
        // A select task can change the pane and end before the collector sees the change.
        // Then the trigger comes to SelectTaskQueue after the end of the task, and the queue does not drop it.
        // This listener sends the trigger in the same EDT event as the change.
        // It reads the pane from the event, because the content manager can call it before the listener of the service.
        val contentManager = toolWindow.contentManager
        val listener = object : ContentManagerListener {
          override fun selectionChanged(event: ContentManagerEvent) {
            when (event.operation) {
              ContentManagerEvent.ContentOperation.add -> {
                val pane = event.content.getUserData(PROJECT_VIEW_PANE_KEY)
                if (pane != null) {
                  schedule(PaneChanged(pane.id))
                }
              }
              ContentManagerEvent.ContentOperation.remove, ContentManagerEvent.ContentOperation.undefined, null -> {}
            }
          }
        }
        contentManager.addContentManagerListener(listener)
        awaitCancellationAndInvoke {
          contentManager.removeContentManagerListener(listener)
        }
      }
      launch(CoroutineName("Editor focus")) {
        (EditorFactory.getInstance().eventMulticaster as? EditorEventMulticasterEx?)?.addFocusChangeListener(object : FocusChangeListener {
          override fun focusGained(editor: Editor, event: FocusEvent) {
            schedule(EditorFocused(editor))
          }
        }, asDisposable())
        awaitCancellation()
      }
      launch(CoroutineName("PV show/hide")) {
        project.messageBus.connect(asDisposable())
          .subscribe(ToolWindowManagerListener.TOPIC, object : ToolWindowManagerListener {
            override fun toolWindowShown(toolWindow: ToolWindow) {
              if (toolWindow.id == ToolWindowId.PROJECT_VIEW) {
                schedule(ProjectViewShown)
              }
            }
          }
        )
        awaitCancellation()
      }
    }
  }
}

private data class PaneOptionValue(
  val paneId: ProjectViewPaneId,
  val isOn: Boolean,
)

private val LOG = logger<SplitProjectViewAutoscrollFromSource>()
