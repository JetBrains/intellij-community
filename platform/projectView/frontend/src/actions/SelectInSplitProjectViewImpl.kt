// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.projectView.frontend.actions

import com.intellij.ide.CompositeSelectInTarget
import com.intellij.ide.SelectInContext
import com.intellij.ide.SelectInManager
import com.intellij.ide.SelectInTarget
import com.intellij.openapi.application.EDT
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindowId
import com.intellij.platform.projectView.actions.EditorChoice
import com.intellij.platform.projectView.actions.ProjectViewActionSupport
import com.intellij.platform.projectView.actions.SelectInSplitProjectView
import com.intellij.platform.projectView.frontend.impl.TreeBasedFrontendProjectViewPane
import com.intellij.platform.projectView.frontend.pane.FrontendProjectViewPaneAggregator
import com.intellij.platform.projectView.pane.ProjectViewNodePath
import com.intellij.platform.projectView.pane.ProjectViewPaneId
import com.intellij.platform.projectView.pane.SelectInRequestDTO
import com.intellij.platform.projectView.pane.serialize
import com.intellij.platform.projectView.window.ProjectViewToolWindowService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.NonNls
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal class SelectInSplitProjectViewImpl(private val project: Project, coroutineScope: CoroutineScope) : SelectInSplitProjectView {
  companion object {
    fun getInstance(project: Project): SelectInSplitProjectViewImpl =
      SelectInSplitProjectView.getInstance(project) as SelectInSplitProjectViewImpl
  }

  private val queue = SelectTaskQueue(coroutineScope, debounceDelay = 100.milliseconds) { triggers ->
    AutoSelectOpenedFileTask(project, triggers)
  }

  override fun isSelectOpenedFileEnabled(): Boolean {
    val actionState = ProjectViewActionSupport.getInstance(project).getActionState() ?: return true
    return !actionState.isAutoscrollFromSourceEnabled || actionState.forceSelectOpenedFileEnabled
  }

  override fun selectOpenedFile(editorChoice: EditorChoice) {
    queue.submitExplicit(SelectOpenedFileTask(project, editorChoice))
  }

  override fun selectIn(context: SelectInContext, target: SelectInTarget, requestFocus: Boolean) {
    submitSelectIn(context, target, requestFocus)
  }

  override suspend fun selectInAndWait(
    context: SelectInContext,
    target: SelectInTarget,
    requestFocus: Boolean,
  ) {
    submitSelectIn(context, target, requestFocus).join()
  }

  private fun submitSelectIn(context: SelectInContext, target: SelectInTarget, requestFocus: Boolean): Job {
    return queue.submitExplicit(SelectInTask(context, target, requestFocus))
  }

  /**
   * Selects a node that the backend sends to the [pane], for example, for a Select In request from the backend.
   */
  fun selectNode(pane: TreeBasedFrontendProjectViewPane, nodePath: ProjectViewNodePath, requestFocus: Boolean) {
    queue.submitExplicit(SelectNodeTask(pane, nodePath, requestFocus))
  }

  /**
   * Schedules Always Select Opened File for the [trigger].
   * See [SelectTaskQueue.trigger] for when to call it.
   */
  fun autoSelectOpenedFile(trigger: AutoSelectTrigger) {
    queue.trigger(trigger)
  }
}

private data class SelectOpenedFileTask(
  private val project: Project,
  private val editorChoice: EditorChoice,
) : SelectTask {
  override suspend fun select() {
    selectOpenedFile(project, editorChoice, invokedManually = true, isStillWanted = { true })
  }
}

private data class AutoSelectOpenedFileTask(
  private val project: Project,
  private val triggers: Set<AutoSelectTrigger>,
) : SelectTask {
  override suspend fun select() {
    val wantedTriggers = withContext(Dispatchers.EDT) {
      triggers.filter { it.isStillWanted(project) }
    }
    if (wantedTriggers.isEmpty()) {
      LOG.debug { "Not selecting the opened file, because no trigger is still wanted: $triggers" }
      return
    }
    selectOpenedFile(project, EditorChoice.ALL_SELECTED, invokedManually = false, isStillWanted = {
      wantedTriggers.any { it.isStillWanted(project) }
    })
  }
}

private data class SelectInTask(
  private val context: SelectInContext,
  private val target: SelectInTarget,
  private val requestFocus: Boolean,
) : SelectTask {
  override suspend fun select() {
    if (target !is SplitProjectViewSelectInTarget) {
      LOG.error("Target is not supported: $target")
      return
    }
    val project = context.project
    val nodePath = withTimeoutOrNull(15.seconds) {
      target.findNodeForSelectIn(context)
    }
    LOG.debug { "Found the node to select: $nodePath" }
    if (nodePath != null) {
      selectNodePath(project, nodePath, requestFocus = requestFocus, invokedManually = true)
    }
  }
}

/**
 * Finds the node of the [context] in the first pane of this target that contains it.
 * The current pane goes first if this target holds it.
 */
internal suspend fun SplitProjectViewSelectInTarget.findNodeForSelectIn(context: SelectInContext): ProjectViewNodePath? {
  val project = context.project
  val aggregator = FrontendProjectViewPaneAggregator.getInstance(project)
  val contextDTO = context.serialize()
  return currentPaneFirst(project, paneIds).firstNotNullOfOrNull { paneId ->
    LOG.debug { "Looking for the node to select for $context in $paneId" }
    aggregator.findNodeForSelectIn(SelectInRequestDTO(paneId = paneId, contextDTO = contextDTO, context = context))
  }
}

private fun currentPaneFirst(project: Project, paneIds: List<ProjectViewPaneId>): List<ProjectViewPaneId> {
  val currentPaneId = ProjectViewToolWindowService.getInstance(project).currentPaneDescriptor?.id
  if (currentPaneId == null || currentPaneId !in paneIds) return paneIds
  return listOf(currentPaneId) + paneIds.filter { it != currentPaneId }
}

private data class SelectNodeTask(
  private val pane: TreeBasedFrontendProjectViewPane,
  private val nodePath: ProjectViewNodePath,
  private val requestFocus: Boolean,
) : SelectTask {
  override suspend fun select() {
    // The node can fail to arrive, for example, if the pane is removed.
    withTimeoutOrNull(5.seconds) {
      LOG.debug { "Selecting the node $nodePath, requestFocus = $requestFocus" }
      pane.selectNode(nodePath, requestFocus)
      LOG.debug { "Selected the node $nodePath" }
    }
  }
}

/**
 * Selects the node of the opened file in the current pane.
 *
 * Just before the selection, calls [isStillWanted] on the EDT, because the search for the node can take a long time.
 */
private suspend fun selectOpenedFile(
  project: Project,
  editorChoice: EditorChoice,
  invokedManually: Boolean,
  isStillWanted: () -> Boolean,
) {
  val paneDescriptor = ProjectViewToolWindowService.getInstance(project).currentPaneDescriptor ?: return
  val aggregator = FrontendProjectViewPaneAggregator.getInstance(project)
  withContext(Dispatchers.EDT) { // "thanks" to a ton of legacy API (like FileEditor.isValid), we need both EDT and read action here
    val fileEditors = fileEditors(project, editorChoice)
    for (fileEditor in fileEditors) {
      // TODO generic FileEditor support, not just text editors
      if (fileEditor !is TextEditor || !fileEditor.isValid) {
        LOG.debug { "Skipping the editor $fileEditor, isValid = ${fileEditor.isValid}" }
        continue
      }
      val editor = fileEditor.editor
      if (editor.isDisposed) {
        LOG.debug { "Skipping the editor $editor because it's disposed" }
        continue
      }
      val nodePath = withTimeoutOrNull(15.seconds) {
        LOG.debug { "Looking for the node to select for $fileEditor" }
        aggregator.findNodeForOpenedFile(paneDescriptor, editorChoice, invokedManually)
      }
      LOG.debug { "Found the node to select: $nodePath" }
      if (nodePath != null) {
        if (isStillWanted()) {
          selectNodePath(project, nodePath, requestFocus = invokedManually, invokedManually = invokedManually)
        }
        else {
          LOG.debug { "Not selecting the node $nodePath, because the selection is no longer wanted" }
        }
        break
      }
    }
  }
}

private fun fileEditors(project: Project, editorChoice: EditorChoice): Collection<FileEditor> {
  val fileEditorManager = FileEditorManager.getInstance(project)
  return when (editorChoice) {
    EditorChoice.ALL_SELECTED -> listOf(fileEditorManager.selectedEditor) + fileEditorManager.selectedEditors
    EditorChoice.LAST_FOCUSED_ONLY -> listOf(fileEditorManager.selectedEditor)
  }.filterNotNull()
}

private suspend fun selectNodePath(
  project: Project,
  nodePath: ProjectViewNodePath,
  requestFocus: Boolean,
  invokedManually: Boolean,
) {
  // The nodes should be already loaded at this moment.
  // But due to the world being completely async, they might take a few instants to actually arrive to the tree.
  // Or it might not even arrive at all, for example, if it was removed at a very unlucky moment.
  withTimeoutOrNull(5.seconds) {
    if (invokedManually) { // if invoked automatically with Always Select Opened File, we must not show the TW if it's hidden
      LOG.debug { "${if (requestFocus) "Activating" else "Showing"} the Project View tool window" }
      ProjectViewToolWindowService.getInstance(project).show(requestFocus = requestFocus)
    }
    LOG.debug { "Selecting the node $nodePath" }
    ProjectViewToolWindowService.getInstance(project).selectNode(nodePath)
    LOG.debug { "Selected the node $nodePath" }
  }
}

/** A Select In target of the split Project View. */
@ApiStatus.Internal
sealed interface SplitProjectViewSelectInTarget : SelectInTarget {
  /** The panes that this target selects in, in the order of the search. */
  val paneIds: List<ProjectViewPaneId>

  override fun selectIn(context: SelectInContext, requestFocus: Boolean) {
    LOG.debug { "Select in $minorViewId: $context, requestFocus=$requestFocus" }
    SelectInSplitProjectView.getInstance(context.project).selectIn(context, this, requestFocus)
  }

  override fun getToolWindowId(): @NonNls String = ToolWindowId.PROJECT_VIEW
}

/** Selects in one pane. */
@ApiStatus.Internal
class SplitProjectViewPaneSelectInTarget(
  val paneId: ProjectViewPaneId,
  private val presentableName: @Nls String,
  private val weight: Float,
) : SplitProjectViewSelectInTarget {
  override val paneIds: List<ProjectViewPaneId> = listOf(paneId)

  /** See [FrontendProjectViewPaneAggregator.canSelect]. */
  override fun canSelect(context: SelectInContext): Boolean {
    return FrontendProjectViewPaneAggregator.getInstance(context.project).canSelect(paneId, context)
  }

  override fun getMinorViewId(): @NonNls String = paneId.idString

  override fun getWeight(): Float = weight

  // This is actually a part of the SelectInTarget API (sic!).
  override fun toString(): @Nls String = presentableName
}

/**
 * Holds the targets of one group, and selects in the panes of these targets.
 *
 * The Select In popup shows the [subTargets] as the children of this target.
 */
@ApiStatus.Internal
class SplitProjectViewSelectInGroupTarget(
  private val id: @NonNls String,
  private val presentableName: @Nls String,
  private val weight: Float,
  private val subTargets: List<SplitProjectViewPaneSelectInTarget>,
) : SplitProjectViewSelectInTarget, CompositeSelectInTarget {
  override val paneIds: List<ProjectViewPaneId> =
    subTargets.sortedWith(SelectInManager.SelectInTargetComparator.INSTANCE).map { it.paneId }.distinct()

  override fun getSubTargets(context: SelectInContext): Collection<SelectInTarget> = subTargets

  override fun canSelect(context: SelectInContext): Boolean = subTargets.any { it.canSelect(context) }

  // Not null, or the Select In popup shows the icon of the tool window for this target.
  override fun getMinorViewId(): @NonNls String = id

  override fun getWeight(): Float = weight

  override fun toString(): @Nls String = presentableName
}

private val LOG = logger<SelectInSplitProjectViewImpl>()
