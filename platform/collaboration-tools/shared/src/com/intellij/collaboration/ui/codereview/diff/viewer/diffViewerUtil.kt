// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.collaboration.ui.codereview.diff.viewer

import com.intellij.collaboration.async.withInitial
import com.intellij.collaboration.ui.codereview.diff.DiffLineLocation
import com.intellij.collaboration.ui.codereview.editor.CodeReviewCommentableEditorModel
import com.intellij.collaboration.ui.codereview.editor.CodeReviewEditorGutterControlsRenderer
import com.intellij.collaboration.ui.codereview.editor.CodeReviewEditorModel
import com.intellij.collaboration.ui.codereview.editor.CodeReviewInlayModel
import com.intellij.collaboration.ui.codereview.editor.CodeReviewNavigableEditorViewModel
import com.intellij.collaboration.ui.codereview.editor.RendererFactory
import com.intellij.collaboration.ui.codereview.editor.ReviewInEditorUtil
import com.intellij.collaboration.ui.codereview.editor.renderInlays
import com.intellij.collaboration.util.HashingUtil
import com.intellij.diff.tools.fragmented.UnifiedDiffViewer
import com.intellij.diff.tools.simple.SimpleOnesideDiffViewer
import com.intellij.diff.tools.util.base.DiffViewerBase
import com.intellij.diff.tools.util.base.DiffViewerListener
import com.intellij.diff.tools.util.side.TwosideTextDiffViewer
import com.intellij.diff.util.LineCol
import com.intellij.diff.util.Side
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.EdtImmediate
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.util.component1
import com.intellij.openapi.util.component2
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import javax.swing.JComponent

/**
 * Create editor models for diff editors via [modelFactory] and show inlays and gutter controls
 * Inlays are created via [rendererFactory]
 *
 * @param M editor inlays and controls model
 * @param I inlay model
 */
@ApiStatus.Experimental
suspend fun <M, I> DiffViewerBase.showCodeReview(
  modelFactory: CoroutineScope.(locationToLine: (DiffLineLocation) -> Int?, lineToLocation: (Int) -> DiffLineLocation?) -> M,
  rendererFactory: RendererFactory<I, JComponent>,
): Nothing where I : CodeReviewInlayModel, M : CodeReviewEditorModel<I> {
  showCodeReview { editor, _, locationToLine, lineToLocation, _ ->
    coroutineScope {
      val model = modelFactory(locationToLine, lineToLocation)
      editor.showCodeReview(model, rendererFactory)
    }
  }
}

typealias EditorModelFactory<M> = CoroutineScope.(
  editor: Editor,
  side: Side?,
  locationToLine: (DiffLineLocation) -> Int?,
  lineToLocation: (Int) -> DiffLineLocation?,
  lineToUnified: (Int) -> Pair<Int, Int>,
) -> M

/**
 * Create editor models for diff editors via [modelFactory] and show inlays and gutter controls
 * Inlays are created via [rendererFactory]
 *
 * @param M editor inlays and controls model
 * @param I inlay model
 */
@ApiStatus.Experimental
suspend fun <M, I> DiffViewerBase.showCodeReview(
  modelFactory: EditorModelFactory<M>,
  rendererFactory: RendererFactory<I, JComponent>,
): Nothing where I : CodeReviewInlayModel, M : CodeReviewEditorModel<I> {
  showCodeReview { editor, side, locationToLine, lineToLocation, lineToUnified ->
    coroutineScope {
      val model = modelFactory(editor, side, locationToLine, lineToLocation, lineToUnified)
      editor.showCodeReview(model, rendererFactory)
    }
  }
}

typealias EditorCodeReviewRenderer = suspend (
  editor: EditorEx,
  side: Side?,
  locationToLine: (DiffLineLocation) -> Int?,
  lineToLocation: (Int) -> DiffLineLocation?,
  lineToUnified: (Int) -> Pair<Int, Int>,
) -> Nothing

suspend fun DiffViewerBase.showCodeReview(editorRenderer: EditorCodeReviewRenderer): Nothing {
  val viewer = this
  // an immediate dispatcher so that the renderers are rendered immediately after rediff when possible
  withContext(Dispatchers.EdtImmediate + CoroutineName("Code review diff UI")) {
    supervisorScope {
      val viewerCs = this
      var prevJob: Job? = null
      viewerReadyStateFlowIn(viewerCs).collect {
        prevJob?.cancelAndJoin()
        if (!it) return@collect

        when (viewer) {
          is SimpleOnesideDiffViewer -> {
            prevJob = viewerCs.launch {
              editorRenderer(
                viewer.editor,
                viewer.side,
                { loc -> loc.takeIf { it.first == viewer.side }?.second },
                { lineIdx ->
                  DiffLineLocation(viewer.side, lineIdx).takeUnless {
                    ReviewInEditorUtil.isLastBlankLine(editor.document,
                                                       lineIdx)
                  }
                },
                { line -> if (viewer.side == Side.LEFT) line to -1 else -1 to line }
              )
            }
          }
          is UnifiedDiffViewer -> {
            prevJob = viewerCs.launch {
              editorRenderer(
                viewer.editor,
                null,
                { (side, lineIdx) -> viewer.transferLineToOnesideStrict(side, lineIdx).takeIf { it >= 0 } },
                { lineIdx ->
                  val (indices, side) = viewer.transferLineFromOnesideStrict(lineIdx) ?: return@editorRenderer null
                  val sideLineIdx = side.select(indices).takeIf { it >= 0 } ?: return@editorRenderer null
                  // Check line against the document of original side
                  if (ReviewInEditorUtil.isLastBlankLine(viewer.getDocument(side), sideLineIdx)) return@editorRenderer null
                  side to sideLineIdx
                },
                { line ->
                  val (leftLine, rightLine) = viewer.transferLineFromOneside(line).first
                  leftLine to rightLine
                }
              )
            }
          }
          is TwosideTextDiffViewer -> {
            prevJob = viewerCs.launch {
              launch {
                editorRenderer(
                  viewer.editor1,
                  Side.LEFT,
                  { (side, lineIdx) -> lineIdx.takeIf { side == Side.LEFT } },
                  { lineIdx ->
                    DiffLineLocation(Side.LEFT, lineIdx).takeUnless {
                      ReviewInEditorUtil.isLastBlankLine(editor1.document,
                                                         lineIdx)
                    }
                  },
                  { line -> line to viewer.transferPosition(Side.RIGHT, LineCol(line, 0)).line }
                )
              }
              launch {
                editorRenderer(
                  viewer.editor2,
                  Side.RIGHT,
                  { (side, lineIdx) -> lineIdx.takeIf { side == Side.RIGHT } },
                  { lineIdx ->
                    DiffLineLocation(Side.RIGHT, lineIdx).takeUnless {
                      ReviewInEditorUtil.isLastBlankLine(editor2.document,
                                                         lineIdx)
                    }
                  },
                  { line -> viewer.transferPosition(Side.LEFT, LineCol(line, 0)).line to line }
                )
              }
            }
          }
        }
      }
    }
  }
}

suspend fun <I, M> EditorEx.showCodeReview(model: M, rendererFactory: RendererFactory<I, JComponent>): Nothing
  where I : CodeReviewInlayModel, M : CodeReviewEditorModel<I> {
  val editor = this
  // an immediate dispatcher so that the renderers are rendered immediately after rediff when possible
  withContext(Dispatchers.EdtImmediate + CoroutineName("Code review editor UI")) {
    launch {
      CodeReviewEditorGutterControlsRenderer.render(model, editor)
    }

    launch {
      renderInlays(model.inlays, HashingUtil.mappingStrategy(CodeReviewInlayModel::key)) { rendererFactory(it) }
    }

    putUserData(CodeReviewCommentableEditorModel.KEY, model)
    if (model is CodeReviewNavigableEditorViewModel) {
      putUserData(CodeReviewNavigableEditorViewModel.KEY, model)
    }
    try {
      awaitCancellation()
    }
    finally {
      putUserData(CodeReviewCommentableEditorModel.KEY, null)
      if (model is CodeReviewNavigableEditorViewModel) {
        putUserData(CodeReviewNavigableEditorViewModel.KEY, null)
      }
    }
  }
}

@ApiStatus.Internal
fun <V : DiffViewerBase> V.viewerReadyFlow(): Flow<Boolean> {
  val isViewerGood: V.() -> Boolean = { !hasPendingRediff() }
  return callbackFlow {
    val listener = object : DiffViewerListener() {
      // for now this utility is only used for constant diffs
      // uncomment if diff can actually be changed on rediff
      /*override fun onBeforeRediff() {
      trySend(false)
    }*/

      override fun onAfterRediff() {
        trySend(isViewerGood())
      }
    }
    addListener(listener)
    send(isViewerGood())
    awaitClose {
      removeListener(listener)
    }
  }.withInitial(isViewerGood()).flowOn(Dispatchers.EDT).distinctUntilChanged()
}

// not viewerReadyFlow to avoid a redispatch
@RequiresEdt
private fun <V : DiffViewerBase> V.viewerReadyStateFlowIn(cs: CoroutineScope): StateFlow<Boolean> {
  val isViewerGood: V.() -> Boolean = { !hasPendingRediff() }
  val state = MutableStateFlow(isViewerGood())
  val listener = object : DiffViewerListener() {
    // for now this utility is only used for constant diffs
    // uncomment if diff can actually be changed on rediff
    /*override fun onBeforeRediff() {
    state.value = false
  }*/

    override fun onAfterRediff() {
      state.value = isViewerGood()
    }
  }
  addListener(listener)
  cs.launch(Dispatchers.EDT, CoroutineStart.UNDISPATCHED) {
    try {
      awaitCancellation()
    }
    finally {
      removeListener(listener)
    }
  }
  return state.asStateFlow()
}
