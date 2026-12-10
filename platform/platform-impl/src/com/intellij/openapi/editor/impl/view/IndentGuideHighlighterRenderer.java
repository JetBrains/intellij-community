// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.impl.EditorImpl;
import com.intellij.openapi.editor.markup.CustomHighlighterRenderer;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import org.jetbrains.annotations.ApiStatus;

import java.awt.Graphics;
import java.awt.Graphics2D;

/**
 * Paints the indent guide of a highlighter of the platform with an {@link IndentGuidePainter}.
 */
@ApiStatus.Internal
public final class IndentGuideHighlighterRenderer implements CustomHighlighterRenderer {
  /**
   * The renderer of the guides of the indent guide pass.
   */
  public static final IndentGuideHighlighterRenderer GUIDE = new IndentGuideHighlighterRenderer(false);

  /**
   * The renderer of the guides that the editor restores from its cache before the first indent guide pass.
   */
  public static final IndentGuideHighlighterRenderer ZOMBIE = new IndentGuideHighlighterRenderer(true);

  private final boolean zombie;

  private IndentGuideHighlighterRenderer(boolean zombie) {
    this.zombie = zombie;
  }

  /**
   * Tells whether the guides of this renderer come from the cache of the editor.
   */
  public boolean isZombie() {
    return zombie;
  }

  @Override
  public void paint(Editor editor, RangeHighlighter highlighter, Graphics g) {
    if (editor instanceof EditorImpl editorImpl) {
      Graphics2D g2d = (Graphics2D)g;
      IndentGuidePainter painter = IndentGuidePainter.create(editorImpl, g2d, IndentGuidePainter.caretGuideRule(editorImpl));
      painter.paint(g2d, highlighter.getStartOffset(), highlighter.getEndOffset(), zombie);
    }
  }
}
