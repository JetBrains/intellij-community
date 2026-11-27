// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.frontend

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ReadConstraint
import com.intellij.openapi.application.constrainedReadAction
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.diagnostic.withLoggingForbiddingInternalCE
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.ex.util.EditorUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import java.util.concurrent.atomic.AtomicLong

private val LOG = logger<PatchEditorUpdates<*, *>>()

/**
 * Runs the last requested update of the decorations of an editor of [document] in three steps.
 * [snapshot] reads the editor on the EDT. [compute] reads the PSI in a background read action with committed documents.
 * [apply] changes the editor on the EDT.
 * A new [request] cancels the running update. An update applies only when the document did not change after [snapshot].
 * Else it requests a new update.
 * The updates stop when [coroutineScope] ends.
 * An exception in an update is logged, and the next request starts a new update.
 */
internal class PatchEditorUpdates<S, R>(
  private val project: Project,
  private val document: Document,
  coroutineScope: CoroutineScope,
  private val snapshot: () -> S,
  private val compute: (S) -> R,
  private val apply: (R) -> Unit,
) {
  private val requests = MutableSharedFlow<Long>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
  private val lastRequest = AtomicLong()
  private val lastDone = MutableStateFlow(0L)

  init {
    coroutineScope.launch {
      requests.collectLatest { id ->
        LOG.withLoggingForbiddingInternalCE {
          update(id)
        }
      }
    }
  }

  private suspend fun update(id: Long) {
    val (stamp, input) = withContext(Dispatchers.EDT) { document.modificationStamp to snapshot() }
    val result = constrainedReadAction(ReadConstraint.withDocumentsCommitted(project)) { compute(input) }
    withContext(Dispatchers.EDT) {
      if (document.modificationStamp == stamp) {
        apply(result)
        lastDone.value = id
      }
      else {
        request()
      }
    }
  }

  /** Requests an update. Several requests before the update starts give one update. */
  fun request() {
    requests.tryEmit(lastRequest.incrementAndGet())
  }

  /** Waits until the editor shows the result of the last request. */
  @TestOnly
  suspend fun awaitUpdates() {
    val id = lastRequest.get()
    lastDone.first { it >= id }
  }

  companion object {
    /**
     * Creates the updates of [editor] and requests the first update. Returns null for an editor without a project.
     * [compute] gets the project and the result of [snapshot].
     * [listen] adds the listeners of the decorations. The listeners stay until the editor is disposed.
     * With [updateOnDocumentChange], each change of the document requests an update.
     */
    @RequiresEdt
    fun <S, R> install(
      editor: EditorEx,
      coroutineScope: CoroutineScope,
      updateOnDocumentChange: Boolean,
      snapshot: () -> S,
      compute: (Project, S) -> R,
      apply: (R) -> Unit,
      listen: (PatchEditorUpdates<S, R>, Disposable) -> Unit = { _, _ -> },
    ): PatchEditorUpdates<S, R>? {
      val project = editor.project ?: return null
      val disposable = Disposer.newDisposable("PatchEditorUpdates")
      EditorUtil.disposeWithEditor(editor, disposable)
      val updates = PatchEditorUpdates(project, editor.document, coroutineScope, snapshot, { compute(project, it) }, apply)
      if (updateOnDocumentChange) {
        editor.document.addDocumentListener(object : DocumentListener {
          override fun documentChanged(event: DocumentEvent) = updates.request()
        }, disposable)
      }
      listen(updates, disposable)
      updates.request()
      return updates
    }
  }
}
