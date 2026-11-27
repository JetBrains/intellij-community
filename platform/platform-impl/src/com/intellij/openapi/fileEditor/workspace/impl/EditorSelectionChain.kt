// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.featureStatistics.fusCollectors.FileEditorCollector
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.writeIntentReadAction
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.diagnostic.getOrLogException
import com.intellij.openapi.fileEditor.ex.FileEditorProviderManager
import com.intellij.openapi.fileEditor.history.EditorHistoryManager
import com.intellij.openapi.fileEditor.impl.FileEditorProviderManagerImpl
import com.intellij.platform.util.coroutines.flow.zipWithNext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext

private val LOG = fileLogger()

/**
 * Calls [publish] in the EDT with write intent for each change of the selected editor in [selectionFlow].
 * Before [publish], the old editor gets `deselectNotify` and the new editor gets `selectNotify`.
 * The editor of a disposed project gets no call.
 */
internal suspend fun collectEditorSelectionChanges(
  selectionFlow: Flow<SelectionState?>,
  publish: (oldState: SelectionState?, newState: SelectionState?) -> Unit,
) {
  // not using collectLatest() to ensure that the listeners miss no selection update
  selectionFlow
    .zipWithNext { oldState, newState ->
      val oldEditorWithProvider = oldState?.fileEditorProvider
      val newEditorWithProvider = newState?.fileEditorProvider
      if (oldEditorWithProvider == newEditorWithProvider) {
        return@zipWithNext
      }

      // make sure we preload it out of EDT
      for (project in setOfNotNull(oldState?.composite?.project, newState?.composite?.project)) {
        if (!project.isDisposed) {
          EditorHistoryManager.preloadHistory(project)
        }
      }
      val providerManager = serviceAsync<FileEditorProviderManager>() as FileEditorProviderManagerImpl

      // expected in EDT
      withContext(Dispatchers.EDT) {
        runCatching {
          if (oldState != null && !oldState.composite.project.isDisposed) {
            oldState.fileEditorProvider.fileEditor.deselectNotify()
          }
          val newEditor = newEditorWithProvider?.fileEditor
          if (newState != null && newEditor != null && !newState.composite.project.isDisposed) {
            writeIntentReadAction {
              newEditor.selectNotify()
            }
            FileEditorCollector.logAlternativeFileEditorSelected(project = newState.composite.project, file = newState.composite.file, editor = newEditor)
            providerManager.providerSelected(newState.composite)
          }
          writeIntentReadAction {
            publish(oldState, newState)
          }
        }.getOrLogException(LOG)
      }
    }
    .collect()
}

/** The selection event of a change from [oldState] to [newState], with the composite of each side. */
internal fun workspaceSelectionEvent(oldState: SelectionState?, newState: SelectionState?): EditorTabSelectionEvent {
  return EditorTabSelectionEvent(
    oldComposite = oldState?.composite,
    oldEditorWithProvider = oldState?.fileEditorProvider,
    newComposite = newState?.composite,
    newEditorWithProvider = newState?.fileEditorProvider,
  )
}
