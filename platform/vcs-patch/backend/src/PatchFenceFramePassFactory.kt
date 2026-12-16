// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.backend

import com.intellij.codeHighlighting.EditorBoundHighlightingPass
import com.intellij.codeHighlighting.Pass
import com.intellij.codeHighlighting.TextEditorHighlightingPass
import com.intellij.codeHighlighting.TextEditorHighlightingPassFactory
import com.intellij.codeHighlighting.TextEditorHighlightingPassFactoryRegistrar
import com.intellij.codeHighlighting.TextEditorHighlightingPassRegistrar
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ex.MarkupModelEx
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vcs.changes.patch.PatchFileType
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.platform.vcs.patch.lang.psi.PatchHunk
import com.intellij.platform.vcs.patch.shared.highlighting.fence.PatchFenceFrameRenderer
import com.intellij.platform.vcs.patch.shared.highlighting.fence.endsWithEmptyLine
import com.intellij.platform.vcs.patch.shared.highlighting.fence.hunkLines
import com.intellij.platform.vcs.patch.shared.highlighting.fence.lineLeaves
import com.intellij.platform.vcs.patch.shared.highlighting.fence.rowRuns
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil

private val FRAME_HIGHLIGHTERS = Key.create<List<RangeHighlighter>>("patch.fence.frame.highlighters")

/**
 * Frames the lines of each hunk of a patch that is injected into another file, such as a patch in a Markdown code fence.
 * The hunk header line stays above the frame. A hunk without a header line, such as a hunk of a chat answer, is framed from its first line.
 * Each hunk gets two highlighters: the fill of [PatchFenceFrameRenderer.FILL] and the outline of [PatchFenceFrameRenderer.OUTLINE].
 * Each run of added, removed or changed lines gets a highlighter of its row renderer, see [PatchFenceFrameRenderer.rowKind].
 * The hunk ranges come from the [PatchHunk] elements of the injected file, so the frame follows the hunks of the PSI.
 *
 * The pass reads only the injected documents that the daemon has already made. It runs after the main pass, which makes them.
 * It is in a backend module, because a split-mode frontend has no injected files.
 * A split-mode frontend paints the highlighters with the renderer of [PatchFenceFrameRenderer.findByAttributeId].
 */
internal class PatchFenceFramePassFactory : TextEditorHighlightingPassFactoryRegistrar, TextEditorHighlightingPassFactory, DumbAware {
  override fun registerHighlightingPassFactory(registrar: TextEditorHighlightingPassRegistrar, project: Project) {
    registrar.registerTextEditorHighlightingPass(this, TextEditorHighlightingPassRegistrar.Anchor.AFTER, Pass.UPDATE_ALL, false, false)
  }

  override fun createHighlightingPass(file: PsiFile, editor: Editor): TextEditorHighlightingPass? {
    if (file.language == PatchFileType.INSTANCE.language) return null
    return FramePass(editor, file)
  }

  private class FramePass(editor: Editor, file: PsiFile) : EditorBoundHighlightingPass(editor, file, false), DumbAware {
    private var ranges = emptyList<Pair<PatchFenceFrameRenderer, TextRange>>()

    override fun doCollectInformation(progress: ProgressIndicator) {
      val documentManager = PsiDocumentManager.getInstance(myProject)
      ranges = InjectedLanguageManager.getInstance(myProject).getCachedInjectedDocumentsInRange(myFile, myFile.textRange).flatMap { window ->
        progress.checkCanceled()
        val injected = documentManager.getCachedPsiFile(window)?.takeIf { it.language == PatchFileType.INSTANCE.language }
        PsiTreeUtil.findChildrenOfType(injected, PatchHunk::class.java).flatMap { hunk ->
          val hasHeader = hunk.firstChild?.node?.elementType == PatchTokenTypes.HUNK_HEADER
          val frame = hunkLines(hunk.textRange, window.immutableCharSequence, hasHeader, endsWithEmptyLine(hunk))?.let(window::injectedToHost)
          val frames = if (frame == null) emptyList() else listOf(PatchFenceFrameRenderer.FILL to frame, PatchFenceFrameRenderer.OUTLINE to frame)
          frames + rowRuns(lineLeaves(hunk), window.immutableCharSequence).map { (renderer, range) -> renderer to window.injectedToHost(range) }
        }
      }
    }

    override fun doApplyInformationToEditor() {
      val markupModel = myEditor.markupModel as MarkupModelEx
      val missing = ranges.toMutableSet()
      val highlighters = ArrayList<RangeHighlighter>()
      for (highlighter in myEditor.getUserData(FRAME_HIGHLIGHTERS).orEmpty()) {
        if (highlighter.isValid && missing.remove(highlighter.customRenderer to highlighter.textRange)) {
          highlighters.add(highlighter)
        }
        else {
          markupModel.removeHighlighter(highlighter)
        }
      }
      missing.mapTo(highlighters) { (renderer, range) ->
        markupModel.addRangeHighlighterAndChangeAttributes(
          renderer.highlighterKey, range.startOffset, range.endOffset, HighlighterLayer.ADDITIONAL_SYNTAX + 1,
          HighlighterTargetArea.EXACT_RANGE, false,
        ) { it.customRenderer = renderer }
      }
      myEditor.putUserData(FRAME_HIGHLIGHTERS, highlighters)
    }
  }
}
