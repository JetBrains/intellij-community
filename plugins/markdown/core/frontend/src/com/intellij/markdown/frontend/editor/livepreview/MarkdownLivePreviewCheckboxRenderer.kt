// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.markdown.frontend.editor.livepreview

import com.intellij.openapi.command.WriteCommandAction.writeCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseEventArea
import com.intellij.openapi.editor.event.EditorMouseListener
import com.intellij.openapi.editor.event.EditorMouseMotionListener
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.markup.CustomHighlighterRenderer
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.util.ui.LafIconLookup
import org.intellij.plugins.markdown.MarkdownBundle
import org.intellij.plugins.markdown.editor.livepreview.MarkdownLivePreviewSpec
import org.intellij.plugins.markdown.editor.livepreview.MarkdownLivePreviewUtils
import org.intellij.plugins.markdown.editor.livepreview.toTextRange
import org.jetbrains.annotations.ApiStatus
import java.awt.Cursor
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Point
import java.awt.Rectangle
import javax.swing.SwingUtilities
import kotlin.math.roundToInt

/** Hides the glyphs of each task marker that no caret touches and paints a checkbox over them. The marker keeps its width. */
internal class MarkdownLivePreviewCheckboxRenderer(private val project: Project, private val editor: EditorEx) : MarkdownLivePreviewElementRenderer {
  private val hiddenMarkers = MarkdownLivePreviewHiddenGlyphs(editor)
  private var pressed: RangeHighlighter? = null

  init {
    editor.addEditorMouseListener(object : EditorMouseListener {
      override fun mousePressed(event: EditorMouseEvent) {
        pressed = null
        val mouse = event.mouseEvent
        if (event.isConsumed || !SwingUtilities.isLeftMouseButton(mouse)) return
        val checkbox = event.checkbox() ?: return
        pressed = checkbox
        event.consume()
      }

      override fun mouseReleased(event: EditorMouseEvent) {
        val target = pressed ?: return
        pressed = null
        event.consume()
        val checkbox = event.checkbox() ?: return
        if (target === checkbox) toggle(checkbox)
      }

      override fun mouseExited(event: EditorMouseEvent) {
        editor.setCustomCursor(this@MarkdownLivePreviewCheckboxRenderer, null)
      }
    }, this)
    editor.addEditorMouseMotionListener(object : EditorMouseMotionListener {
      override fun mouseMoved(event: EditorMouseEvent) {
        editor.setCustomCursor(this@MarkdownLivePreviewCheckboxRenderer, cursorOver(event.checkbox()))
      }
    }, this)
    editor.addPropertyChangeListener({ event ->
      if (event.propertyName == EditorEx.PROP_FONT_SIZE || event.propertyName == EditorEx.PROP_FONT_SIZE_2D) refreshCursor()
    }, this)
  }

  override fun presentation(spec: MarkdownLivePreviewSpec): List<MarkdownLivePreviewFold> = emptyList()

  private fun EditorMouseEvent.checkbox(): RangeHighlighter? =
    if (area == EditorMouseEventArea.EDITING_AREA) checkboxAt(mouseEvent.point) else null

  private fun checkboxAt(point: Point): RangeHighlighter? {
    val offset = editor.logicalPositionToOffset(editor.xyToLogicalPosition(point))
    val candidates = ArrayList<RangeHighlighter>()
    editor.markupModel.processRangeHighlightersOverlappingWith(offset, offset) {
      if (it.customRenderer === MarkdownLivePreviewCheckboxPainter) candidates.add(it)
      true
    }
    return candidates.firstOrNull { checkboxBounds(editor, it)?.contains(point) == true }
  }

  override fun documentChanged() = Unit

  private fun refreshCursor() {
    val component = editor.contentComponent
    if (!component.isShowing) return
    val point = component.mousePosition ?: return
    editor.setCustomCursor(this, cursorOver(checkboxAt(point)))
  }

  private fun cursorOver(checkbox: RangeHighlighter?): Cursor? =
    if (checkbox != null && MarkdownLivePreviewCheckboxPainter.isEnabled(editor)) Cursor.getPredefinedCursor(Cursor.HAND_CURSOR) else null

  override fun reconcile(presentation: MarkdownLivePreviewPresentation?) {
    val carets = editor.caretModel.allCarets
    val checkboxes = LinkedHashMap<TextRange, CustomHighlighterRenderer?>()
    for (element in presentation?.elements.orEmpty()) {
      val spec = element.spec as? MarkdownLivePreviewSpec.TaskCheckbox ?: continue
      if (!touches(carets, spec.range)) checkboxes[spec.range.toTextRange()] = MarkdownLivePreviewCheckboxPainter
    }
    hiddenMarkers.update(checkboxes)
    if (pressed?.isValid != true) pressed = null
    refreshCursor()
  }

  private fun toggle(checkbox: RangeHighlighter) {
    if (!MarkdownLivePreviewCheckboxPainter.isEnabled(editor)) return
    writeCommandAction(project).withName(MarkdownBundle.message("markdown.live.preview.toggle.task")).run<Throwable> {
      if (!checkbox.isValid || checkbox.endOffset - checkbox.startOffset < 3) return@run
      val document = editor.document
      val text = document.charsSequence
      val stateOffset = checkbox.endOffset - 2
      if (!MarkdownLivePreviewUtils.isCheckbox(text, stateOffset - 1)) return@run
      document.replaceString(stateOffset, stateOffset + 1, if (text[stateOffset] == ' ') "x" else " ")
    }
  }

  override fun dispose() {
    hiddenMarkers.dispose()
    pressed = null
    if (!editor.isDisposed) editor.setCustomCursor(this, null)
  }
}

/** Paints a checkbox from the current document marker at the start of a hidden task marker. */
@ApiStatus.Internal
object MarkdownLivePreviewCheckboxPainter : CustomHighlighterRenderer {
  internal fun isEnabled(editor: Editor): Boolean = !editor.isViewer && editor.document.isWritable

  override fun paint(editor: Editor, highlighter: RangeHighlighter, graphics: Graphics) {
    if (editor.isDisposed || !highlighter.isValid) return
    val bounds = checkboxBounds(editor, highlighter) ?: return
    val checked = editor.document.charsSequence.getOrNull(highlighter.endOffset - 2)?.lowercaseChar() == 'x'
    val icon = LafIconLookup.getIcon("checkBox", selected = checked, enabled = isEnabled(editor))
    val scale = minOf(bounds.width.toDouble() / icon.iconWidth, bounds.height.toDouble() / icon.iconHeight)
    val child = graphics.create() as? Graphics2D ?: return
    try {
      child.translate(
        bounds.x + (bounds.width - icon.iconWidth * scale) / 2,
        bounds.y + (bounds.height - icon.iconHeight * scale) / 2,
      )
      child.scale(scale, scale)
      icon.paintIcon(editor.contentComponent, child, 0, 0)
    }
    finally {
      child.dispose()
    }
  }
}

private fun checkboxBounds(editor: Editor, highlighter: RangeHighlighter): Rectangle? {
  if (editor.foldingModel.isOffsetCollapsed(highlighter.startOffset)) return null
  val start = editor.offsetToXY(highlighter.startOffset, true, false)
  val size = (editor.lineHeight * CHECKBOX_LINE_HEIGHT_RATIO).roundToInt().coerceAtLeast(1)
  return Rectangle(start.x, start.y, size, editor.lineHeight)
}

private const val CHECKBOX_LINE_HEIGHT_RATIO = 0.75f
