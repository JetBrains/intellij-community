// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.frontend

import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.platform.vcs.patch.lang.psi.PatchFileSection
import com.intellij.psi.PsiDocumentManager
import com.intellij.ui.JBColor
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.concurrency.annotations.RequiresReadLock
import kotlinx.coroutines.CoroutineScope
import java.awt.Graphics2D
import java.awt.geom.Rectangle2D

/**
 * Shows a separator line above each [PatchFileSection] that has text before it, so one file stands apart from the next.
 * The separator is a block inlay at the start of the section. A collapsed fold region of the section does not hide it.
 *
 * The separators update in a background read action after each change of the document, by [PatchEditorUpdates].
 * A separator stays while its offset stays.
 */
internal object PatchFileSeparators {
  private val INLAYS: Key<List<Inlay<*>>> = Key.create("patch.file.separators")

  /** Shows the separators in [editor] until [coroutineScope] ends. Returns the updates of the separators. */
  @RequiresEdt
  fun install(editor: EditorEx, coroutineScope: CoroutineScope): PatchEditorUpdates<*, *>? =
    PatchEditorUpdates.install(
      editor = editor,
      coroutineScope = coroutineScope,
      updateOnDocumentChange = true,
      snapshot = {},
      compute = { project, _ -> sectionOffsets(project, editor) },
      apply = { update(editor, it) }
    )

  /** Returns the start offset of each file section that has text before it. */
  @RequiresReadLock
  @RequiresBackgroundThread
  private fun sectionOffsets(project: Project, editor: EditorEx): List<Int> {
    val file = PsiDocumentManager.getInstance(project).getPsiFile(editor.document) ?: return emptyList()
    return file.node.getChildren(null)
      .filter { it.elementType == PatchTokenTypes.FILE_SECTION && it.startOffset > 0 }
      .map { it.startOffset }
  }

  @RequiresEdt
  private fun update(editor: EditorEx, offsets: List<Int>) {
    if (editor.isDisposed) return
    val old = editor.getUserData(INLAYS).orEmpty()
    if (old.size == offsets.size && old.zip(offsets).all { (inlay, offset) -> inlay.isValid && inlay.offset == offset }) return
    old.forEach { Disposer.dispose(it) }
    val inlays = offsets.mapNotNull { editor.inlayModel.addBlockElement(it, false, true, 0, SeparatorRenderer) }
    editor.putUserData(INLAYS, inlays.ifEmpty { null })
  }

  /** Paints a line across the editor in the middle of a half line. */
  internal object SeparatorRenderer : EditorCustomElementRenderer {
    override fun calcWidthInPixels(inlay: Inlay<*>): Int = 1

    override fun calcHeightInPixels(inlay: Inlay<*>): Int = inlay.editor.lineHeight / 2

    override fun paint(inlay: Inlay<*>, g: Graphics2D, targetRegion: Rectangle2D, textAttributes: TextAttributes) {
      val editor = inlay.editor
      g.color = editor.colorsScheme.getColor(EditorColors.TEARLINE_COLOR) ?: JBColor.border()
      val thickness = JBUIScale.scale(1f)
      val y = targetRegion.y + (targetRegion.height - thickness) / 2
      val endX = maxOf(editor.contentComponent.width.toDouble(), targetRegion.maxX)
      g.fill(Rectangle2D.Double(targetRegion.x, y, endX - targetRegion.x, thickness.toDouble()))
    }
  }
}
