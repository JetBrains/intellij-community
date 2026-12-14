// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.editor

import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.highlighter.EditorHighlighter
import com.intellij.platform.vcs.patch.shared.highlighting.PatchHighlighterColors
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.HunkLineKind
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
class PatchHunkBackgroundTest {
  private val text = "--- a/notes.txt\n+++ b/notes.txt\n@@ -1,2 +1,2 @@\n first\n-second\n+third\n"

  @Test
  fun highlighterGivesLineBackgroundsByDefault() {
    val highlighter = PatchEditorHighlighter(null, EditorColorsManager.getInstance().globalScheme)
    highlighter.setText(text)
    assertThat(highlighter.hasLineBackgrounds).isTrue()
    assertThat(keysAt(highlighter, "+third")).contains(PatchHighlighterColors.ADDED_LINE.externalName)
    assertThat(keysAt(highlighter, " first")).contains(PatchHighlighterColors.CONTEXT_LINE.externalName)
  }

  @Test
  fun switchedOffHighlighterKeepsLineTokenTypes() {
    val highlighter = PatchEditorHighlighter(null, EditorColorsManager.getInstance().globalScheme)
    highlighter.setText(text)
    highlighter.setLineBackgrounds(false)
    assertNoLineBackgrounds(highlighter)
  }

  @Test
  fun switchOfLineBackgroundsLexesNoSection() {
    val highlighter = PatchEditorHighlighter(null, EditorColorsManager.getInstance().globalScheme)
    highlighter.setText(text)
    val lexed = highlighter.lexedSections
    val pieces = highlighter.piecesIn(0, text.length)
    highlighter.setLineBackgrounds(false)
    assertThat(highlighter.lexedSections).isEqualTo(lexed)
    assertNoLineBackgrounds(highlighter)
    highlighter.setLineBackgrounds(true)
    assertThat(highlighter.lexedSections).isEqualTo(lexed)
    assertThat(highlighter.piecesIn(0, text.length)).containsExactlyElementsOf(pieces)
    assertThat(keysAt(highlighter, "+third")).contains(PatchHighlighterColors.ADDED_LINE.externalName)
  }

  @Test
  fun highlighterOfAnEditorWithTheRendererGivesNoLineBackgrounds() {
    runInEdtAndWait {
      val editor = EditorFactory.getInstance().createEditor(EditorFactory.getInstance().createDocument(text)) as EditorEx
      try {
        PatchHunkBackground.install(editor)
        val highlighter = PatchEditorHighlighter(null, editor.colorsScheme)
        editor.highlighter = highlighter
        assertThat(editor.markupModel.allHighlighters.map { it.customRenderer }).contains(PatchHunkBackground)
        assertNoLineBackgrounds(highlighter)
      }
      finally {
        EditorFactory.getInstance().releaseEditor(editor)
      }
    }
  }

  @Test
  fun hunkLineKindComesFromTheHunkBodies() {
    val text = "--- a/notes.txt\n+++ b/notes.txt\n@@ -1,2 +1,2 @@\n first\n-second\n+third\n\\ No newline at end of file\nnot a hunk\n"
    val highlighter = PatchEditorHighlighter(null, EditorColorsManager.getInstance().globalScheme)
    highlighter.setText(text)
    val kinds = text.lines().dropLast(1).runningFold(0) { start, line -> start + line.length + 1 }.dropLast(1)
      .map { highlighter.hunkLineKindAt(it) }
    assertThat(kinds).containsExactly(
      null, null, null, HunkLineKind.CONTEXT, HunkLineKind.REMOVED, HunkLineKind.ADDED, HunkLineKind.CONTEXT, null,
    )
    assertThat(highlighter.hunkLineKindAt(text.length)).isNull()
  }

  private fun assertNoLineBackgrounds(highlighter: PatchEditorHighlighter) {
    assertThat(highlighter.hasLineBackgrounds).isFalse()
    val lineKeys = listOf(PatchHighlighterColors.ADDED_LINE, PatchHighlighterColors.REMOVED_LINE, PatchHighlighterColors.CONTEXT_LINE)
      .map { it.externalName }
    for (line in listOf(" first", "-second", "+third")) {
      assertThat(keysAt(highlighter, line)).describedAs(line).doesNotContainAnyElementsOf(lineKeys)
    }
    assertThat(tokenTypeAt(highlighter, " first")).isEqualTo(PatchTokenTypes.CONTEXT_LINE)
    assertThat(tokenTypeAt(highlighter, "-second")).isEqualTo(PatchTokenTypes.REMOVED_LINE)
    assertThat(tokenTypeAt(highlighter, "+third")).isEqualTo(PatchTokenTypes.ADDED_LINE)
  }

  private fun keysAt(highlighter: EditorHighlighter, line: String): List<String> =
    highlighter.createIterator(text.indexOf(line)).textAttributesKeys.map { it.externalName }

  private fun tokenTypeAt(highlighter: EditorHighlighter, line: String) = highlighter.createIterator(text.indexOf(line)).tokenType
}
