// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.highlighting;

import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import com.intellij.openapi.util.Pair;
import com.intellij.psi.PsiFile;
import com.intellij.psi.impl.source.tree.injected.InjectedLanguageEditorUtil;
import com.intellij.util.Alarm;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class BraceHighlightingHandlerTestUtil {
  /**
   * @return a text from passed editor with highlighted braces wrapped in {@code <brace></brace>} tags. And {@link <caret>} marker
   */
  public static String getEditorTextWithHighlightedBraces(@NotNull Editor editor, @NotNull PsiFile psiFile) {
    Editor hostEditor = InjectedLanguageEditorUtil.getTopLevelEditor(editor);
    List<Pair<Integer, String>> markers = new ArrayList<>();
    Alarm alarm = psiFile.getProject().getService(BackgroundHighlighter.class).alarm;
    new BraceHighlightingHandler(psiFile.getProject(), editor, alarm, psiFile).updateBraces(true);
    RangeHighlighter[] highlighters = editor.getMarkupModel().getAllHighlighters();
    for (RangeHighlighter highlighter : highlighters) {
      if (highlighter.getLayer() == BraceHighlightingHandler.LAYER) {
        markers.add(Pair.create(highlighter.getStartOffset(), "<brace>"));
        markers.add(Pair.create(highlighter.getEndOffset(), "</brace>"));
      }
    }

    hostEditor.getCaretModel().getAllCarets().forEach(it -> markers.add(Pair.create(it.getOffset(), "<caret>")));

    StringBuilder result = new StringBuilder(hostEditor.getDocument().getCharsSequence());
    markers.stream()
      .sorted(Comparator.<Pair<Integer, String>>comparingInt(it -> it.first).reversed()
                .thenComparingInt(it -> markerOrder(it.second)))
      .forEach(it -> result.insert(it.first, it.second));
    return result.toString();
  }

  private static int markerOrder(@NotNull String marker) {
    return switch (marker) {
      case "<brace>" -> 0;
      case "</brace>" -> 1;
      case "<caret>" -> 2;
      default -> throw new IllegalArgumentException("Unknown marker: " + marker);
    };
  }
}
