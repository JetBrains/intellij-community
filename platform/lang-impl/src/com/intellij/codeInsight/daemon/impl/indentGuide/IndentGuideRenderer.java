// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.daemon.impl.indentGuide;

import com.intellij.openapi.editor.CaretModel;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.VisualPosition;
import com.intellij.openapi.editor.impl.EditorImpl;
import com.intellij.openapi.editor.impl.view.IndentGuideHighlighterRenderer;
import com.intellij.openapi.editor.impl.view.IndentGuidePainter;
import com.intellij.openapi.editor.markup.CustomHighlighterRenderer;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.awt.Graphics;
import java.awt.Graphics2D;

/**
 * Paints the indent guide of a highlighter. The guides of the platform use {@link IndentGuideHighlighterRenderer}.
 * <p>
 * {@link #paint(Editor, RangeHighlighter, Graphics)} paints the whole guide. It does not call
 * {@link #paint(Editor, VisualPosition, VisualPosition, int, int, Document, Graphics)}. So a subclass that paints a guide in
 * parts overrides the first method and calls the second one for each part. A subclass can change the caret guide with
 * {@link #isSelected}.
 */
public class IndentGuideRenderer implements CustomHighlighterRenderer {
  @Override
  public void paint(@NotNull Editor editor, @NotNull RangeHighlighter highlighter, @NotNull Graphics g) {
    IndentGuidePainter painter = createPainter(editor, g);
    if (painter != null) {
      painter.paint((Graphics2D)g, highlighter.getStartOffset(), highlighter.getEndOffset(), false);
    }
  }

  /**
   * Paints a part of a guide, from {@code lineStartPosition} down to the visual line of {@code lineEndPosition}.
   * {@code startOffset} is the first character of the opening line of the guide, and {@code endOffset} is the end of the
   * guide range. A subclass uses it to paint a guide in parts that skip the text, as in RIDER-58398 and IDEA-263469.
   */
  protected void paint(
    @NotNull Editor editor,
    @NotNull VisualPosition lineStartPosition,
    @NotNull VisualPosition lineEndPosition,
    int startOffset,
    int endOffset,
    @NotNull Document doc,
    @NotNull Graphics g
  ) {
    IndentGuidePainter painter = createPainter(editor, g);
    if (painter != null) {
      painter.paintPart((Graphics2D)g, lineStartPosition, lineEndPosition.line, startOffset, endOffset);
    }
  }

  /**
   * Tells whether a guide is the caret guide. {@code off} is the first character of the opening line, {@code endOffset} is
   * the end of the guide range, and {@code indentColumn} is the visual column of the guide.
   */
  protected boolean isSelected(@NotNull Editor editor, int endOffset, int off, int indentColumn) {
    return isCaretOnGuide(editor, endOffset, off, indentColumn) && editor.getIndentsModel().getCaretIndentGuide() != null;
  }

  protected static boolean isCaretOnGuide(@NotNull Editor editor, int endOffset, int off, int indentColumn) {
    CaretModel caretModel = editor.getCaretModel();
    if (caretModel.getLogicalPosition().column != indentColumn) {
      return false;
    }
    int caretOffset = caretModel.getOffset();
    return caretOffset >= off && caretOffset < endOffset;
  }

  private @Nullable IndentGuidePainter createPainter(Editor editor, Graphics g) {
    if (!(editor instanceof EditorImpl editorImpl)) {
      return null;
    }
    IndentGuidePainter.CaretGuideRule caretGuideRule =
      (indentOffset, endOffset, guideColumn) -> isSelected(editor, endOffset, indentOffset, guideColumn);
    return IndentGuidePainter.create(editorImpl, (Graphics2D)g, caretGuideRule);
  }
}
