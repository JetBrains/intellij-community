// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl;

import com.intellij.diff.util.DiffDrawUtil;
import com.intellij.diff.util.DiffUtil;
import com.intellij.diff.util.TextDiffType;
import com.intellij.openapi.diff.DiffColors;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.colors.EditorColors;
import com.intellij.openapi.editor.colors.EditorColorsScheme;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.testFramework.junit5.RunInEdt;
import com.intellij.testFramework.junit5.TestApplication;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * In a diff editor, line numbers keep {@link EditorColors#LINE_NUMBERS_COLOR} on the normal gutter background.
 * Only lines where a diff block fills the gutter use {@link EditorColors#DIFF_LINE_NUMBERS_COLOR}
 * (UX-3901 Line numbers in diff with new UI are not visible, IJPL-100517 Line numbers in diff with new UI are not visible).
 */
@RunInEdt
@TestApplication
public class DiffLineNumbersColorTest {
  private static final Color LINE_COLOR = new Color(0xAEB3C2);
  private static final Color DIFF_COLOR = new Color(0, 0, 0, 0x4C);

  // lines 0..5
  private static final String TEXT = "a\nb\nc\nd\ne\nf";

  @Test
  public void diffEditorUsesDiffColorOnlyOnFilledLines() {
    withEditor(true, editor -> {
      DiffDrawUtil.createHighlighter(editor, 1, 3, TextDiffType.MODIFIED, false); // lines 1 and 2
      DiffDrawUtil.createHighlighter(editor, 4, 4, TextDiffType.INSERTED, false); // empty range before line 4
      EditorGutterComponentImpl gutter = (EditorGutterComponentImpl)editor.getGutterComponentEx();

      assertEquals(LINE_COLOR, gutter.getLineNumberColor(0), "unchanged line before the block");
      assertEquals(new Color(0x8897A9), gutter.getLineNumberColor(1), "first line of the modified block");
      assertEquals(new Color(0x8897A9), gutter.getLineNumberColor(2), "last line of the modified block");
      assertEquals(LINE_COLOR, gutter.getLineNumberColor(3), "unchanged line after the block");
      assertEquals(LINE_COLOR, gutter.getLineNumberColor(4), "line after an empty-range insertion");
      assertEquals(LINE_COLOR, gutter.getLineNumberColor(5), "unchanged last line");
    });
  }

  @Test
  public void nonDiffEditorKeepsLineNumbersColor() {
    withEditor(false, editor -> {
      DiffDrawUtil.createHighlighter(editor, 1, 3, TextDiffType.MODIFIED, false);
      EditorGutterComponentImpl gutter = (EditorGutterComponentImpl)editor.getGutterComponentEx();

      assertEquals(LINE_COLOR, gutter.getLineNumberColor(0), "unchanged line");
      assertEquals(LINE_COLOR, gutter.getLineNumberColor(1), "line with the same diff highlighter");
    });
  }

  @Test
  public void ignoredGutterUsesItsOwnBackground() {
    withEditor(true, editor -> {
      DiffDrawUtil.createHighlighter(editor, 1, 2, TextDiffType.MODIFIED,
                                     DiffDrawUtil.PaintMode.DEFAULT, DiffDrawUtil.PaintMode.IGNORED);
      var gutter = (EditorGutterComponentImpl)editor.getGutterComponentEx();
      assertEquals(new Color(0x9DA7B3), gutter.getLineNumberColor(1));
    });
  }

  @Test
  public void unfilledGutterKeepsNormalColor() {
    withEditor(true, editor -> {
      DiffDrawUtil.createHighlighter(editor, 1, 2, TextDiffType.MODIFIED,
                                     DiffDrawUtil.PaintMode.DEFAULT, DiffDrawUtil.PaintMode.RESOLVED);
      var gutter = (EditorGutterComponentImpl)editor.getGutterComponentEx();
      assertEquals(LINE_COLOR, gutter.getLineNumberColor(1));
    });
  }

  @Test
  public void darkDiffColorIsBlendedBeforeDrawing() {
    withEditor(true, editor -> {
      var scheme = editor.getColorsScheme();
      scheme.setColor(EditorColors.DIFF_LINE_NUMBERS_COLOR, new Color(255, 255, 255, 0x3B));
      scheme.setAttributes(DiffColors.DIFF_MODIFIED, new TextAttributes(null, new Color(0x375570), null, null, 0));
      DiffDrawUtil.createHighlighter(editor, 1, 2, TextDiffType.MODIFIED, false);
      var gutter = (EditorGutterComponentImpl)editor.getGutterComponentEx();
      assertEquals(new Color(0x657C91), gutter.getLineNumberColor(1));
    });
  }

  @Test
  public void opaqueDiffColorIsPreserved() {
    withEditor(true, editor -> {
      var solidColor = new Color(0x123456);
      editor.getColorsScheme().setColor(EditorColors.DIFF_LINE_NUMBERS_COLOR, solidColor);
      DiffDrawUtil.createHighlighter(editor, 1, 2, TextDiffType.MODIFIED, false);
      var gutter = (EditorGutterComponentImpl)editor.getGutterComponentEx();
      assertEquals(solidColor, gutter.getLineNumberColor(1));
    });
  }

  private static void withEditor(boolean diff, Consumer<EditorEx> test) {
    EditorFactory factory = EditorFactory.getInstance();
    Document document = factory.createDocument(TEXT);
    EditorEx editor = diff ? DiffUtil.createEditor(document, null, false, false) : (EditorEx)factory.createEditor(document);
    try {
      EditorColorsScheme scheme = editor.getColorsScheme();
      scheme.setAttributes(DiffColors.DIFF_MODIFIED,
                           new TextAttributes(new Color(0xE0EFFF), new Color(0xC2D8F2), null, null, 0));
      scheme.setColor(EditorColors.LINE_NUMBERS_COLOR, LINE_COLOR);
      scheme.setColor(EditorColors.DIFF_LINE_NUMBERS_COLOR, DIFF_COLOR);
      test.accept(editor);
    }
    finally {
      factory.releaseEditor(editor);
    }
  }
}
