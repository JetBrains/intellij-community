// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.changes.patch.tool

import com.intellij.diff.util.Side
import com.intellij.openapi.application.EDT
import com.intellij.openapi.diff.impl.patch.PatchReader
import com.intellij.openapi.diff.impl.patch.TextFilePatch
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.highlighter.EditorHighlighter
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.vcs.changes.patch.tool.PatchViewerHighlighters.createSideBySideViewerHighlighter
import com.intellij.openapi.vcs.changes.patch.tool.PatchViewerHighlighters.createUnifiedViewerHighlighter
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.Piece
import com.intellij.platform.vcs.patch.shared.highlighting.viewer.PatchViewerHighlighter
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.Color

private const val KEYWORD = "JAVA_KEYWORD"
private const val BLOCK_COMMENT = "JAVA_BLOCK_COMMENT"

/** The first hunk ends in an open comment on both sides; the second hunk starts with code on both sides. */
private const val TWO_HUNK_PATCH = """
  --- a/A.java
  +++ b/A.java
  @@ -1,3 +1,3 @@
   int a;
  -int b;
  -/* x
  +int c;
  +/* y
  @@ -10,2 +10,2 @@
  -int d;
  +int e;
   int f;
""".trimIndent()

@TestApplication
class PatchViewerHighlighterTest {
  @Test
  fun deletedLineOnBeforeSide() {
    val (text, pieces) = unifiedPieces(javaPatch(" int a;", "-int b;", "+int c;"))
    assertThat(keysAt(pieces, text, "int b")).containsExactly(KEYWORD)
  }

  @Test
  fun insertedLineOnAfterSide() {
    val (text, pieces) = unifiedPieces(javaPatch(" int a;", "-int b;", "+int c;"))
    assertThat(keysAt(pieces, text, "int c")).containsExactly(KEYWORD)
    val keyword = EditorColorsManager.getInstance().globalScheme.getAttributes(TextAttributesKey.find(KEYWORD))
    assertThat(pieceAt(pieces, text, "int c").attributes.backgroundColor).isEqualTo(keyword.backgroundColor)
  }

  @Test
  fun colorSchemeChangeRemapsThePieces() {
    onEdt {
      val (text, highlighter) = unifiedHighlighter(javaPatch(" int a;", "-int b;", "+int c;"), this)
      highlighter.setText(text)
      highlighter.awaitHighlighting()
      val scheme = EditorColorsManager.getInstance().globalScheme.clone() as EditorColorsScheme
      val keyword = TextAttributes().apply { foregroundColor = Color(1, 2, 3) }
      scheme.setAttributes(TextAttributesKey.find(KEYWORD), keyword)
      highlighter.setColorScheme(scheme)
      val pieces = pieces(highlighter, text)
      assertThat(keysAt(pieces, text, "int c")).containsExactly(KEYWORD)
      assertThat(pieceAt(pieces, text, "int c").attributes.foregroundColor).isEqualTo(keyword.foregroundColor)
    }
  }

  @Test
  fun contextLineTakesAfterSide() {
    val (text, pieces) = unifiedPieces(javaPatch(" int a;", "-int b;", "+int c; /* y", " */ int d;"))
    assertThat(keysAt(pieces, text, "*/ int d")).containsExactly(BLOCK_COMMENT)
    assertThat(keysAt(pieces, text, "int d")).containsExactly(KEYWORD)
    assertThat(keysAt(pieces, text, "int b")).containsExactly(KEYWORD)
  }

  @Test
  fun removedCommentDoesNotLeakIntoInsertedLines() {
    val (text, pieces) = unifiedPieces(javaPatch(" int a;", "-/* x", "+int c;", "-y */", " int d;"))
    assertThat(keysAt(pieces, text, "/* x")).containsExactly(BLOCK_COMMENT)
    assertThat(keysAt(pieces, text, "y */")).containsExactly(BLOCK_COMMENT)
    assertThat(keysAt(pieces, text, "int c")).containsExactly(KEYWORD)
    assertThat(keysAt(pieces, text, "int d")).containsExactly(KEYWORD)
  }

  @Test
  fun separatorResetsLexerState() {
    val patchText = """
      --- a/A.java
      +++ b/A.java
      @@ -1,2 +1,1 @@
       int a;
      -/* x
      @@ -10,2 +9,2 @@
      -int d;
      +int e;
       int f;
    """.trimIndent()
    val (text, pieces) = unifiedPieces(patchText)
    assertThat(keysAt(pieces, text, "/* x")).containsExactly(BLOCK_COMMENT)
    assertThat(keysAt(pieces, text, "int d")).containsExactly(KEYWORD)
    assertThat(keysAt(pieces, text, "int e")).containsExactly(KEYWORD)
    val separator = text.indexOf("/* x\n") + "/* x\n".length
    assertThat(text[separator]).isEqualTo('\n')
    assertThat(pieceAt(pieces, text, "\n", separator).keys).isEmpty()
  }

  @Test
  fun noKeysForUnknownFileType() {
    for (name in listOf("a.txt", "README")) {
      val patchText = "--- a/$name\n+++ b/$name\n@@ -1,2 +1,2 @@\n int a;\n-int b;\n+int c;"
      val (_, pieces) = unifiedPieces(patchText)
      assertThat(pieces).describedAs(name).allSatisfy { assertThat(it.keys).isEmpty() }
    }
  }

  @Test
  fun fileNameFromAfterName() {
    val patchText = "--- /dev/null\n+++ b/New.java\n@@ -0,0 +1,1 @@\n+int c;"
    assertThat(PatchViewerHighlighter.viewerFileName(patch(patchText), Side.RIGHT)).isEqualTo("New.java")
    val (text, pieces) = unifiedPieces(patchText)
    assertThat(keysAt(pieces, text, "int c")).containsExactly(KEYWORD)
  }

  @Test
  fun fileNameFromBeforeName() {
    val patchText = "--- a/Old.java\n+++ /dev/null\n@@ -1,1 +0,0 @@\n-int b;"
    assertThat(PatchViewerHighlighter.viewerFileName(patch(patchText), Side.RIGHT)).isEqualTo("Old.java")
    val (text, pieces) = unifiedPieces(patchText)
    assertThat(keysAt(pieces, text, "int b")).containsExactly(KEYWORD)
  }

  @Test
  fun pieceHasNoPatchKey() {
    val (_, pieces) = unifiedPieces(javaPatch(" int a;", "-/* x", "+int c;", "-y */", " int d;"))
    assertThat(pieces.flatMap { it.keys }).isNotEmpty.noneMatch { it.startsWith("PATCH_") }
  }

  @Test
  fun sideBySideBeforeEditor() {
    val (text, pieces) = sideBySidePieces(Side.LEFT)
    assertThat(keysAt(pieces, text, "int b")).containsExactly(KEYWORD)
    assertThat(keysAt(pieces, text, "/* x")).containsExactly(BLOCK_COMMENT)
    assertThat(keysAt(pieces, text, "int d")).containsExactly(KEYWORD)
    assertThat(keysAt(pieces, text, "int f")).containsExactly(KEYWORD)
    assertThat(text).doesNotContain("int c", "int e")
    assertThat(pieceAt(pieces, text, "\n", separatorOffset(text, "/* x\n")).keys).isEmpty()
  }

  @Test
  fun sideBySideAfterEditor() {
    val (text, pieces) = sideBySidePieces(Side.RIGHT)
    assertThat(keysAt(pieces, text, "int c")).containsExactly(KEYWORD)
    assertThat(keysAt(pieces, text, "/* y")).containsExactly(BLOCK_COMMENT)
    assertThat(keysAt(pieces, text, "int e")).containsExactly(KEYWORD)
    assertThat(keysAt(pieces, text, "int f")).containsExactly(KEYWORD)
    assertThat(text).doesNotContain("int b", "int d")
    assertThat(pieceAt(pieces, text, "\n", separatorOffset(text, "/* y\n")).keys).isEmpty()
  }

  @Test
  fun setTextLexesInBackground() {
    onEdt {
      val (text, highlighter) = unifiedHighlighter(javaPatch(" int a;", "-int b;", "+int c;"), this)
      highlighter.setText(text)
      assertThat(pieces(highlighter, text)).singleElement().satisfies({ assertThat(it.keys).isEmpty() })
      highlighter.awaitHighlighting()
      assertThat(keysAt(pieces(highlighter, text), text, "int c")).containsExactly(KEYWORD)
    }
  }

  @Test
  fun newTextCancelsRunningHighlighting() {
    onEdt {
      val (oldText, highlighter) = unifiedHighlighter(TWO_HUNK_PATCH, this)
      val (newText, _) = unifiedHighlighter(javaPatch("-int b;", "+int c;"), this)
      assertThat(oldText.length).isGreaterThan(newText.length)
      highlighter.setText(oldText)
      highlighter.setText(newText)
      highlighter.awaitHighlighting()
      val pieces = pieces(highlighter, newText)
      assertThat(keysAt(pieces, newText, "int b")).containsExactly(KEYWORD)
      assertThat(keysAt(pieces, newText, "int c")).containsExactly(KEYWORD)
    }
  }

  private fun separatorOffset(text: String, lineBefore: String): Int {
    val separator = text.indexOf(lineBefore) + lineBefore.length
    assertThat(text[separator]).isEqualTo('\n')
    return separator
  }

  private fun sideBySidePieces(side: Side): Pair<String, List<Piece>> = onEdt {
    val patch = patch(TWO_HUNK_PATCH)
    val state = SideBySidePatchChangeBuilder().build(patch.hunks)
    val scheme = EditorColorsManager.getInstance().globalScheme
    val highlighter = createSideBySideViewerHighlighter(null, scheme, patch, state, side, this)
    val text = side.select(state.patchContent1, state.patchContent2).toString()
    highlighter.setText(text)
    highlighter.awaitHighlighting()
    text to pieces(highlighter, text)
  }

  private fun <T> onEdt(action: suspend CoroutineScope.() -> T): T = timeoutRunBlocking {
    withContext(Dispatchers.EDT) { action() }
  }

  private fun javaPatch(vararg lines: String): String =
    "--- a/A.java\n+++ b/A.java\n@@ -1,3 +1,3 @@\n" + lines.joinToString("\n")

  private data class Piece(val start: Int, val end: Int, val attributes: TextAttributes, val keys: List<String>)

  private fun patch(patchText: String): TextFilePatch = PatchReader(patchText).readTextPatches().single()

  private fun unifiedPieces(patchText: String): Pair<String, List<Piece>> = onEdt {
    val (text, highlighter) = unifiedHighlighter(patchText, this)
    highlighter.setText(text)
    highlighter.awaitHighlighting()
    text to pieces(highlighter, text)
  }

  private fun unifiedHighlighter(patchText: String, cs: CoroutineScope): Pair<String, PatchViewerHighlighter> {
    val patch = patch(patchText)
    val state = PatchChangeBuilder().build(patch.hunks)
    val scheme = EditorColorsManager.getInstance().globalScheme
    return state.patchContent.toString() to createUnifiedViewerHighlighter(null, scheme, patch, state, cs)
  }

  private fun pieces(highlighter: EditorHighlighter, text: String): List<Piece> {
    val iterator = highlighter.createIterator(0)
    val pieces = buildList {
      while (!iterator.atEnd()) {
        add(Piece(iterator.start, iterator.end, iterator.textAttributes, iterator.textAttributesKeys.map(TextAttributesKey::getExternalName)))
        iterator.advance()
      }
    }
    assertThat(pieces).isNotEmpty
    assertThat(pieces.first().start).isEqualTo(0)
    assertThat(pieces.last().end).isEqualTo(text.length)
    for ((left, right) in pieces.zipWithNext()) {
      assertThat(right.start).describedAs("the piece after ${left.start}").isEqualTo(left.end)
    }
    return pieces
  }

  private fun pieceAt(pieces: List<Piece>, text: String, substring: String, offset: Int = text.indexOf(substring)): Piece {
    assertThat(offset).describedAs(substring).isNotNegative()
    return pieces.first { offset >= it.start && offset < it.end }
  }

  private fun keysAt(pieces: List<Piece>, text: String, substring: String): List<String> = pieceAt(pieces, text, substring).keys
}
