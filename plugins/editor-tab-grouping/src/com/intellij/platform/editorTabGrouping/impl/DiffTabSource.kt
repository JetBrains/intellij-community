// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.editorTabGrouping.impl

import com.intellij.diff.contents.DiffContent
import com.intellij.diff.contents.DocumentContent
import com.intellij.diff.contents.FileContent
import com.intellij.diff.editor.DiffEditorViewerFileEditor
import com.intellij.diff.impl.DiffEditorViewer
import com.intellij.diff.impl.DiffEditorViewerListener
import com.intellij.diff.impl.DiffRequestProcessor
import com.intellij.diff.requests.ContentDiffRequest
import com.intellij.diff.requests.DiffRequest
import com.intellij.diff.requests.LoadingDiffRequest
import com.intellij.diff.requests.NoDiffRequest
import com.intellij.diff.tools.combined.CombinedBlockId
import com.intellij.diff.tools.combined.CombinedBlockProducer
import com.intellij.diff.tools.combined.CombinedDiffComponentProcessorImpl
import com.intellij.diff.tools.combined.CombinedDiffModel
import com.intellij.diff.tools.combined.CombinedDiffModelListener
import com.intellij.diff.tools.combined.CombinedPathBlockId
import com.intellij.openapi.Disposable
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.toNioPathOrNull
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/** The local files that a diff tab with [editors] shows. It follows the request of a simple diff and the blocks of a combined diff. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun diffTabSources(editors: Flow<List<FileEditor>?>): Flow<TabSource> = editors.flatMapLatest { current ->
  if (current == null) return@flatMapLatest flowOf(TabSource.Loading)
  when (val viewer = current.filterIsInstance<DiffEditorViewerFileEditor>().singleOrNull()?.editorViewer) {
    is DiffRequestProcessor -> viewer.requestChanges().map { viewer.activeRequest.tabSource() }
    is CombinedDiffComponentProcessorImpl -> viewer.model.blockChanges().map { viewer.blocks.tabSource() }
    else -> flowOf(TabSource.Unavailable)
  }
}.distinctUntilChanged()

private fun DiffEditorViewer.requestChanges(): Flow<Unit> = changes { changed, parent ->
  addListener(object : DiffEditorViewerListener {
    override fun onActiveFileChanged() = changed()
  }, parent)
}

private fun CombinedDiffModel.blockChanges(): Flow<Unit> = changes { changed, parent ->
  addListener(object : CombinedDiffModelListener {
    override fun onModelReset() = changed()
    override fun onRequestsLoaded(blockId: CombinedBlockId, request: DiffRequest) = Unit
    override fun onRequestContentsUnloaded(requests: Map<CombinedBlockId, DiffRequest>) = Unit
  }, parent)
}

/** Emits at once and after each change that the listener of [listen] reports. */
private fun changes(listen: (changed: () -> Unit, parent: Disposable) -> Unit): Flow<Unit> = callbackFlow {
  val listenerDisposable = Disposer.newDisposable("Tab source of a diff")
  listen({ trySend(Unit) }, listenerDisposable)
  trySend(Unit)
  awaitClose { Disposer.dispose(listenerDisposable) }
}.conflate()

/**
 * The files of all blocks of a combined diff, not only of the block with the focus. The path of a block needs no load of its contents.
 * A block without a full local path can belong to any project, so it leaves the whole tab without a source.
 * A block of a moved file holds only the path after the move, so the project that the file left does not count.
 */
internal fun List<CombinedBlockProducer>.tabSource(): TabSource {
  val paths = mapTo(LinkedHashSet()) { block ->
    (block.id as? CombinedPathBlockId)?.path?.takeUnless { it.isNonLocal }?.path?.toNioPathOrNull()?.takeIf { it.isAbsolute }
    ?: return TabSource.Unavailable
  }
  return TabSource.Known(paths = paths)
}

@RequiresEdt
internal fun DiffRequest?.tabSource(): TabSource = when (this) {
  is LoadingDiffRequest -> TabSource.Loading
  is NoDiffRequest -> TabSource.Known()
  is ContentDiffRequest -> TabSource.Known(files = contents.mapNotNullTo(LinkedHashSet()) { it.localFile() })
  else -> TabSource.Unavailable
}

/** The highlight file of a content is not its source, so this does not read it. */
private fun DiffContent.localFile(): VirtualFile? = when (this) {
  is FileContent -> file
  is DocumentContent -> FileDocumentManager.getInstance().getFile(document)
  else -> null
}
