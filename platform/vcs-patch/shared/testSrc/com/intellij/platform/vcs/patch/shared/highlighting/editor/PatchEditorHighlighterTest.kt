// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.editor

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.highlighter.EditorHighlighter
import com.intellij.openapi.editor.highlighter.EditorHighlighterFactory
import com.intellij.openapi.editor.impl.DocumentImpl
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.platform.vcs.patch.shared.highlighting.PatchHighlighterColors
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.Piece
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.awt.Color
import java.awt.Font

private const val KEYWORD = "JAVA_KEYWORD"
private const val BLOCK_COMMENT = "JAVA_BLOCK_COMMENT"

@TestApplication
class PatchEditorHighlighterTest {
  private val added = PatchHighlighterColors.ADDED_LINE.externalName
  private val removed = PatchHighlighterColors.REMOVED_LINE.externalName
  private val changed = PatchHighlighterColors.CHANGED_LINE.externalName
  private val context = PatchHighlighterColors.CONTEXT_LINE.externalName

  @Test
  fun structureLines() {
    val text = """
      diff --git a/A.java b/A.java
      --- a/A.java
      +++ b/A.java
      @@ -1,2 +1,2 @@ class A
       int a;
      -int b;
      +int c;
      \ No newline at end of file
    """.trimIndent()
    val pieces = pieces(text)
    assertThat(keysAt(pieces, text, "diff --git")).containsExactly(PatchHighlighterColors.COMMAND.externalName)
    assertThat(keysAt(pieces, text, "--- a")).containsExactly(PatchHighlighterColors.FILE_HEADER.externalName)
    assertThat(keysAt(pieces, text, "+++ b")).containsExactly(PatchHighlighterColors.FILE_HEADER.externalName)
    val path = PatchHighlighterColors.FILE_PATH.externalName
    assertThat(keysAt(pieces, text, "A.java b/")).containsExactly(path)
    assertThat(keysAt(pieces, text, "A.java\n---")).containsExactly(path)
    assertThat(keysAt(pieces, text, "A.java\n+++")).containsExactly(path)
    assertThat(keysAt(pieces, text, "A.java\n@@")).containsExactly(path)
    assertThat(keysAt(pieces, text, "a/A.java\n+++")).containsExactly(PatchHighlighterColors.FILE_HEADER.externalName)
    assertThat(keysAt(pieces, text, "b/A.java\n@@")).containsExactly(PatchHighlighterColors.FILE_HEADER.externalName)
    assertThat(pieceAt(pieces, text, "A.java\n@@").end).isEqualTo(text.indexOf("\n@@"))
    assertThat(keysAt(pieces, text, "@@ -1")).containsExactly(PatchHighlighterColors.HUNK_HEADER.externalName)
    assertThat(keysAt(pieces, text, "class A")).containsExactly(PatchHighlighterColors.HUNK_HEADER.externalName)
    assertThat(keysAt(pieces, text, "\\ No")).containsExactly(PatchHighlighterColors.NO_NEWLINE_MARKER.externalName)
    val gaps = pieces.filter { text.substring(it.start, it.end).isBlank() && '\n' in text.substring(it.start, it.end) }
    assertThat(gaps).isNotEmpty.allSatisfy { assertThat(it.keys).isEmpty() }
  }

  @Test
  fun hunkLinesTakeNoLineKeys() {
    val text = javaPatch(" int a;", "-int b;", "+int c;", "", " int d;", "+int e;")
    val pieces = pieces(text)
    assertThat(pieces.flatMap { it.keys }).doesNotContainAnyElementsOf(listOf(added, removed, changed, context))
    assertThat(pieceAt(pieces, text, "\n", text.indexOf("int b;") + 6).keys).isEmpty()
    assertThat(pieceAt(pieces, text, "\n", text.indexOf("int c;") + 6).keys).isEmpty()
  }

  @Test
  fun prefaceFieldNames() {
    val text = """
      Subject: [PATCH] Fix
      ---
      Index: A.java
      IDEA additional info:
      Subsystem: CharsetEP
      <+>UTF-8
      ===================================================================
      --- a/A.java
      +++ b/A.java
      @@ -1 +1 @@
      +int c;
    """.trimIndent()
    val pieces = pieces(text)
    val fieldName = PatchHighlighterColors.FIELD_NAME.externalName
    assertThat(keysAt(pieces, text, "Subject:")).containsExactly(fieldName)
    assertThat(pieceAt(pieces, text, "Subject:").end).isEqualTo(text.indexOf(" [PATCH]"))
    assertThat(keysAt(pieces, text, " [PATCH]")).isEmpty()
    assertThat(keysAt(pieces, text, "Index:")).containsExactly(fieldName)
    assertThat(keysAt(pieces, text, " A.java")).containsExactly(PatchHighlighterColors.FILE_HEADER.externalName)
    assertThat(keysAt(pieces, text, "A.java\nIDEA")).containsExactly(PatchHighlighterColors.FILE_PATH.externalName)
    assertThat(keysAt(pieces, text, "IDEA additional info:")).containsExactly(fieldName)
    assertThat(keysAt(pieces, text, "Subsystem:")).containsExactly(fieldName)
    assertThat(keysAt(pieces, text, " CharsetEP")).isEmpty()
    assertThat(keysAt(pieces, text, "<+>")).containsExactly(fieldName)
    assertThat(keysAt(pieces, text, "UTF-8")).isEmpty()
  }

  @Test
  fun javaTokensOnBothSides() {
    val text = javaPatch(" int a;", "-int b;", "+int c;")
    val pieces = pieces(text)
    assertThat(keysAt(pieces, text, "int c")).containsExactly(KEYWORD)
    assertThat(keysAt(pieces, text, "int b")).containsExactly(KEYWORD)
    assertThat(keysAt(pieces, text, "int a")).containsExactly(KEYWORD)
    assertThat(keysAt(pieces, text, "+int c")).isEmpty()
    assertThat(keysAt(pieces, text, " int a")).isEmpty()
  }

  @Test
  fun removedLinesLexedOnBeforeSide() {
    val text = javaPatch(" int a;", "-/* x", "+int c;", "-y */", " int d;")
    val pieces = pieces(text)
    assertThat(keysAt(pieces, text, "int c")).containsExactly(KEYWORD)
    assertThat(keysAt(pieces, text, "/* x")).containsExactly(BLOCK_COMMENT)
    assertThat(keysAt(pieces, text, "y */")).containsExactly(BLOCK_COMMENT)
    assertThat(keysAt(pieces, text, "int d")).containsExactly(KEYWORD)
  }

  @Test
  fun contextLineTakesAfterSide() {
    val text = javaPatch(" int a;", "-int b;", "+int c; /* y", " */ int d;")
    val pieces = pieces(text)
    assertThat(keysAt(pieces, text, "*/ int d")).containsExactly(BLOCK_COMMENT)
    assertThat(keysAt(pieces, text, "int d")).containsExactly(KEYWORD)
    assertThat(keysAt(pieces, text, "int b")).containsExactly(KEYWORD)
  }

  @Test
  fun fileTypeFromHeaders() {
    val text = """
      --- a/A.java
      +++ b/A.java
      @@ -0,0 +1 @@
      +int c;
      --- a/notes.txt
      +++ b/notes.txt
      @@ -0,0 +1 @@
      +int x;
      --- /dev/null
      +++ b/New.java
      @@ -0,0 +1 @@
      +int n;
      --- a/Old.java
      +++ /dev/null
      @@ -1 +0,0 @@
      -int o;
    """.trimIndent()
    val pieces = pieces(text)
    assertThat(keysAt(pieces, text, "int c")).containsExactly(KEYWORD)
    assertThat(keysAt(pieces, text, "int x")).isEmpty()
    assertThat(keysAt(pieces, text, "int n")).containsExactly(KEYWORD)
    assertThat(keysAt(pieces, text, "int o")).containsExactly(KEYWORD)
  }

  @Test
  fun fileTypeFromQuotedCommandPath() {
    val text = """
      diff --git "a/my file.java" "b/my file.java"
      @@ -1 +1 @@
      +int c;
    """.trimIndent()
    assertThat(keysAt(pieces(text), text, "int c")).containsExactly(KEYWORD)
  }

  @Test
  fun contextFormatPatch() {
    val text = """
      *** a/A.java
      --- b/A.java
      ***************
      *** 1,2 ****
        int a;
      ! int b;
      --- 1,2 ----
        int a;
      ! int c;
    """.trimIndent()
    val pieces = pieces(text)
    assertThat(keysAt(pieces, text, "int b")).containsExactly(KEYWORD)
    assertThat(keysAt(pieces, text, "int c")).containsExactly(KEYWORD)
    assertThat(keysAt(pieces, text, "! int b")).isEmpty()
    assertThat(keysAt(pieces, text, "int a")).containsExactly(KEYWORD)
  }

  @Test
  fun crLfLineBreaks() {
    val text = javaPatch(" int a;", "+int c;", "-int b;").replace("\n", "\r\n") + "\r\n"
    val pieces = pieces(text)
    val keyword = pieceAt(pieces, text, "int c")
    assertThat(keyword.keys).containsExactly(KEYWORD)
    assertThat(keyword.end).isEqualTo(text.indexOf("int c") + 3)
    val semicolon = pieceAt(pieces, text, "; ", text.indexOf("int c") + 5)
    assertThat(semicolon.end).isEqualTo(text.indexOf('\r', text.indexOf("int c")))
    for (piece in pieces.filter { text[it.start] == '\r' }) {
      assertThat(text.substring(piece.start, piece.end)).matches("[\r\n]+")
    }
    val addedBreak = pieceAt(pieces, text, "\r\n-int b")
    assertThat(text.substring(addedBreak.start, addedBreak.end)).isEqualTo("\r\n")
    assertThat(addedBreak.keys).isEmpty()
    assertThat(pieceAt(pieces, text, "\r\n+int c").keys).isEmpty()
  }

  @Test
  fun editRelexesTouchedHunkOnly() {
    val text = javaPatch(" int a;", "-int b;", "+int c;") + "\n@@ -10,2 +10,2 @@\n int d;\n-int e;\n+int f;\n"
    val document = DocumentImpl(text)
    val highlighter = highlighter(text) as PatchEditorHighlighter
    document.addDocumentListener(highlighter)
    highlighter.setText(document.immutableCharSequence)
    val lexedBefore = highlighter.lexedSections
    runInEdtAndWait {
      WriteCommandAction.runWriteCommandAction(null) { document.insertString(text.indexOf("int f") + 4, "x") }
    }
    val newText = document.text
    assertThat(newText).contains("int xf;")
    assertThat(pieces(highlighter, newText)).isEqualTo(pieces(newText))
    assertThat(highlighter.lexedSections - lexedBefore).isEqualTo(1)
  }

  @Test
  fun structurePiecesShareAttributes() {
    val text = javaPatch(" int a;", "-int b;", "+int c;")
    val highlighter = highlighter(text)
    highlighter.setText(text)
    val headers = buildList {
      val iterator = highlighter.createIterator(0)
      while (!iterator.atEnd()) {
        if (iterator.tokenType == PatchTokenTypes.FILE_HEADER) add(iterator.textAttributes to iterator.textAttributesKeys)
        iterator.advance()
      }
    }
    assertThat(headers).hasSize(2)
    assertThat(headers[1].first).isSameAs(headers[0].first)
    assertThat(headers[1].second).isSameAs(headers[0].second)
  }

  @Test
  fun colorSchemeChangeRemapsWithoutLex() {
    val text = javaPatch(" int a;", "-int b;", "+int c;")
    val highlighter = highlighter(text) as PatchEditorHighlighter
    highlighter.setText(text)
    val lexedBefore = highlighter.lexedSides
    val scheme = EditorColorsManager.getInstance().globalScheme.clone() as EditorColorsScheme
    scheme.setAttributes(TextAttributesKey.find(KEYWORD), TextAttributes(Color.MAGENTA, null, null, null, Font.BOLD))
    highlighter.setColorScheme(scheme)
    assertThat(highlighter.lexedSides).isEqualTo(lexedBefore)
    val fresh = PatchEditorHighlighter(null, scheme)
    fresh.setText(text)
    val pieces = pieces(highlighter, text)
    val expected = pieces(fresh, text)
    assertThat(pieces).hasSameSizeAs(expected)
    for ((index, piece) in pieces.withIndex()) assertThat(piece).describedAs(text.substring(piece.start, piece.end)).isEqualTo(expected[index])
    assertThat(pieceAt(pieces, text, "int c").attributes.foregroundColor).isEqualTo(Color.MAGENTA)
  }

  /** An edit of the structure gives the pieces of a new highlighter. */
  @Test
  fun structureEditsGiveSameTokensAsNewHighlighter() {
    val text = "diff --git a/A.java b/A.java\n" + javaPatch(" int a;", "-int b = 1;", "+int c = 2;", " int e;") + "\n"
    val document = DocumentImpl(text)
    val highlighter = newHighlighter()
    document.addDocumentListener(highlighter)
    highlighter.setText(document.immutableCharSequence)
    val edits = listOf(
      "int c" to "x",
      " int a;" to "\n",
      "--- a/" to "\n",
      "@@ -1" to "@@ -1,2 +1,2 @@\n int z;\n",
      "diff" to "Subject: x\n\n",
    )
    for ((marker, insert) in edits) {
      edit { document.insertString(document.text.indexOf(marker), insert) }
      val fresh = newHighlighter().apply { setText(document.text) }
      assertThat(pieces(highlighter, document.text)).describedAs("after '$insert' at '$marker'").isEqualTo(pieces(fresh, document.text))
    }
  }

  /** The language highlighter lexes only near the change of the last side, and the result equals a new highlighter. */
  @Test
  fun keystrokesGiveSameTokensAsNewHighlighter() {
    val text = javaPatch(" int a;", "-int b = 1;", "+int c = 2;", "+String d = \"x\";", " int e;")
    val (document, highlighter) = listening(text)
    val edits = listOf(
      "int c" to "x",
      "int c" to "/* ",
      "String d" to "*/ ",
      "int b" to "long ",
      "int b" to "\"",
    )
    for ((marker, insert) in edits) {
      edit { document.insertString(document.text.indexOf(marker), insert) }
      val fresh = highlighter(document.text)
      fresh.setText(document.text)
      assertThat(pieces(highlighter, document.text)).describedAs("after '$insert' at '$marker'").isEqualTo(pieces(fresh, document.text))
    }
  }

  @Test
  fun setTextWithSameTextKeepsPieces() {
    val text = "--- a/A.java\n+++ b/A.java\n@@ -1,2 +1,2 @@\n int a;\n-int b;\n+int c;\n"
    val highlighter = highlighter(text) as PatchEditorHighlighter
    highlighter.setText(text)
    val before = highlighter.piecesIn(0, text.length)
    highlighter.setText(StringBuilder(text))
    val after = highlighter.piecesIn(0, text.length)
    assertThat(after).hasSameSizeAs(before)
    for (index in before.indices) assertThat(after[index]).isSameAs(before[index])
  }

  @Test
  fun cancelledSetTextKeepsOldPieces() {
    val text = "--- a/A.java\n+++ b/A.java\n@@ -1,2 +1,2 @@\n int a;\n-int b;\n+int c;\n"
    val highlighter = highlighter(text) as PatchEditorHighlighter
    highlighter.setText(text)
    val before = highlighter.piecesIn(0, text.length)
    val bigText = "--- a/A.txt\n+++ b/A.txt\n@@ -1,3000 +1,3000 @@\n" + "+x\n".repeat(3000)
    val indicator = EmptyProgressIndicator()
    assertThrows<ProcessCanceledException> {
      ProgressManager.getInstance().runProcess({
        indicator.cancel()
        highlighter.setText(bigText)
      }, indicator)
    }
    highlighter.setText(text)
    val after = highlighter.piecesIn(0, text.length)
    assertThat(after).hasSameSizeAs(before)
    for (index in before.indices) assertThat(after[index]).isSameAs(before[index])
  }

  @Test
  fun memoHoldsNoBodyText() {
    val hunk = " int a;\n-int b;\n+int c;\n"
    val text = "--- a/A.java\n+++ b/A.java\n@@ -1,2 +1,2 @@\n$hunk@@ -10,2 +10,2 @@\n$hunk"
    val highlighter = highlighter(text) as PatchEditorHighlighter
    highlighter.setText(text)
    assertThat(highlighter.lexedSections).isEqualTo(1)
    val newText = text.substring(0, text.lastIndexOf("int c")) + "int d;\n"
    highlighter.setText(newText)
    assertThat(highlighter.lexedSections).isEqualTo(2)
    assertThat(pieces(highlighter, newText)).isEqualTo(pieces(newText))
  }

  @Test
  fun editAfterConvergenceReusesTailPieces() {
    val text = javaPatch(" int a;", "-int b;", "+int c;") +
               "\n@@ -10,2 +10,2 @@\n int d;\n-int e;\n+int f;\n@@ -20,2 +20,2 @@\n int g;\n-int h;\n+int i;\n"
    val (document, highlighter) = listening(text)
    val tailBefore = highlighter.piecesIn(text.indexOf("@@ -20"), text.length)
    val lexedBefore = highlighter.lexedSections
    edit { document.insertString(text.indexOf("int c") + 4, "x") }
    val newText = document.text
    assertThat(newText).contains("int xc;")
    assertSamePieces(highlighter.piecesIn(newText.indexOf("@@ -20"), newText.length), tailBefore)
    assertThat(highlighter.lexedSections - lexedBefore).isEqualTo(1)
    assertThat(pieces(highlighter, newText)).isEqualTo(pieces(newText))
  }

  @Test
  fun editThatOpensAHunk() {
    val text = "--- a/A.java\n+++ b/A.java\nint x;\n int a;\n-int b;\n@@ -10,2 +10,2 @@\n int d;\n-int e;\n+int f;\n"
    val (document, highlighter) = listening(text)
    assertThat(keysAt(pieces(highlighter, text), text, "int a")).isEmpty()
    val bodyBefore = highlighter.piecesIn(text.indexOf("\n int d"), text.length)
    val lexedBefore = highlighter.lexedSections
    edit { document.insertString(text.indexOf("int x"), "@@ ") }
    val newText = document.text
    val newPieces = pieces(highlighter, newText)
    assertThat(keysAt(newPieces, newText, "@@ int x")).containsExactly(PatchHighlighterColors.HUNK_HEADER.externalName)
    assertThat(keysAt(newPieces, newText, "int a")).containsExactly(KEYWORD)
    assertThat(keysAt(newPieces, newText, "int b")).containsExactly(KEYWORD)
    assertSamePieces(highlighter.piecesIn(newText.indexOf("\n int d"), newText.length), bodyBefore)
    assertThat(highlighter.lexedSections - lexedBefore).isEqualTo(1)
    assertThat(newPieces).isEqualTo(pieces(newText))
  }

  @Test
  fun editThatRenamesTheFile() {
    val text = "--- a/notes.txt\n+++ b/notes.txt\n@@ -1,2 +1,2 @@\n int a;\n-int b;\n+int c;\n@@ -10,1 +10,1 @@\n-int d;\n+int e;\n" +
               "--- a/B.java\n+++ b/B.java\n@@ -1,1 +1,1 @@\n-int f;\n+int g;\n"
    val (document, highlighter) = listening(text)
    assertThat(keysAt(pieces(highlighter, text), text, "int c")).isEmpty()
    val otherFileBefore = highlighter.piecesIn(text.lastIndexOf("@@ "), text.length)
    val lexedBefore = highlighter.lexedSections
    val extension = text.indexOf("txt", text.indexOf("+++ "))
    edit { document.replaceString(extension, extension + 3, "java") }
    val newText = document.text
    val newPieces = pieces(highlighter, newText)
    assertThat(keysAt(newPieces, newText, "int c")).containsExactly(KEYWORD)
    assertThat(keysAt(newPieces, newText, "int e")).containsExactly(KEYWORD)
    assertSamePieces(highlighter.piecesIn(newText.lastIndexOf("@@ "), newText.length), otherFileBefore)
    assertThat(highlighter.lexedSections - lexedBefore).isEqualTo(2)
    assertThat(newPieces).isEqualTo(pieces(newText))
  }

  @Test
  fun keystrokeVisitsFewOldSegments() {
    val text = "--- a/A.java\n+++ b/A.java\n" + (0 until 1000).joinToString("") { "@@ -$it,1 +$it,1 @@\n-int b$it;\n+int a$it;\n" }
    val (document, highlighter) = listening(text)
    val visitedBefore = highlighter.visitedOldSegments
    val lexedBefore = highlighter.lexedSections
    edit { document.insertString(text.indexOf("int a0;") + 4, "x") }
    val newText = document.text
    assertThat(newText).contains("int xa0;")
    assertThat(highlighter.visitedOldSegments - visitedBefore).isLessThanOrEqualTo(4)
    assertThat(highlighter.lexedSections - lexedBefore).isEqualTo(1)
    assertThat(pieces(highlighter, newText)).isEqualTo(pieces(newText))
  }

  @Test
  fun renameOfDirectoryReusesBodies() {
    val text = "--- a/x/A.java\n+++ b/x/A.java\n" + (0 until 3).joinToString("") { "@@ -$it,1 +$it,1 @@\n-int b$it;\n+int a$it;\n" }
    val (document, highlighter) = listening(text)
    val lexedBefore = highlighter.lexedSections
    val directory = text.indexOf("b/x/") + 2
    edit { document.replaceString(directory, directory + 1, "yy") }
    val newText = document.text
    assertThat(newText).contains("+++ b/yy/A.java")
    assertThat(highlighter.lexedSections - lexedBefore).isEqualTo(0)
    assertThat(pieces(highlighter, newText)).isEqualTo(pieces(newText))
  }

  @Test
  fun pasteOfHunkLexesItOnce() {
    val hunk = "@@ -1,1 +1,1 @@\n-int b;\n+int a;\n"
    val text = "--- a/A.java\n+++ b/A.java\n$hunk@@ -10,1 +10,1 @@\n-int d;\n+int c;\n"
    val (document, highlighter) = listening(text)
    val lexedBefore = highlighter.lexedSections
    edit { document.insertString(text.length, hunk) }
    val newText = document.text
    assertThat(newText).endsWith("+int c;\n$hunk")
    assertThat(highlighter.lexedSections - lexedBefore).isEqualTo(1)
    assertThat(pieces(highlighter, newText)).isEqualTo(pieces(newText))
  }

  @Test
  fun keystrokeInAddedLineLexesOnlyAfterSide() {
    assertSidesLexedByKeystroke(" int a;\n-int b;\n+int c;\n", "int c", 1)
  }

  @Test
  fun keystrokeInRemovedLineLexesOnlyBeforeSide() {
    assertSidesLexedByKeystroke(" int a;\n-int b;\n+int c;\n", "int b", 1)
  }

  @Test
  fun keystrokeInContextLineLexesBothSides() {
    assertSidesLexedByKeystroke(" int a;\n-int b;\n+int c;\n", "int a", 2)
  }

  @Test
  fun secondKeystrokeReusesSideOfFirst() {
    val text = "--- a/A.java\n+++ b/A.java\n@@ -1,2 +1,2 @@\n int a;\n-int b;\n+int c;\n"
    val (document, highlighter) = listening(text)
    edit { document.insertString(text.indexOf("int c") + 4, "x") }
    val lexedBefore = highlighter.lexedSides
    edit { document.insertString(document.text.indexOf("int xc") + 4, "y") }
    val newText = document.text
    assertThat(newText).contains("int yxc;")
    assertThat(highlighter.lexedSides - lexedBefore).isEqualTo(1)
    assertThat(pieces(highlighter, newText)).isEqualTo(pieces(newText))
  }

  private fun assertSidesLexedByKeystroke(body: String, line: String, expectedSides: Int) {
    val text = "--- a/A.java\n+++ b/A.java\n@@ -1,2 +1,2 @@\n$body"
    val (document, highlighter) = listening(text)
    val lexedBefore = highlighter.lexedSides
    edit { document.insertString(text.indexOf(line) + 4, "x") }
    val newText = document.text
    assertThat(highlighter.lexedSides - lexedBefore).isEqualTo(expectedSides)
    assertThat(pieces(highlighter, newText)).isEqualTo(pieces(newText))
  }

  @Test
  fun hunkWithoutHeaderAfterFileHeaders() {
    val text = "--- a/A.java\n+++ b/A.java\n int a;\n-int b;\n+int c;\n"
    val (document, highlighter) = listening(text)
    val pieces = pieces(highlighter, text)
    assertThat(keysAt(pieces, text, "+++ b")).containsExactly(PatchHighlighterColors.FILE_HEADER.externalName)
    assertThat(keysAt(pieces, text, "int a")).containsExactly(KEYWORD)
    assertThat(keysAt(pieces, text, "int b")).containsExactly(KEYWORD)
    assertThat(keysAt(pieces, text, "int c")).containsExactly(KEYWORD)
    edit { document.insertString(text.indexOf("int c") + 4, "x") }
    val newText = document.text
    assertThat(keysAt(pieces(highlighter, newText), newText, "int xc")).containsExactly(KEYWORD)
    assertThat(pieces(highlighter, newText)).isEqualTo(pieces(newText))
  }

  @Test
  fun hunkAfterBareHunkHeader() {
    val text = "--- a/A.java\n+++ b/A.java\n@@\n int a;\n-int b;\n+int c;\n"
    val pieces = pieces(text)
    assertThat(keysAt(pieces, text, "@@")).containsExactly(PatchHighlighterColors.HUNK_HEADER.externalName)
    assertThat(keysAt(pieces, text, "int a")).containsExactly(KEYWORD)
    assertThat(keysAt(pieces, text, "int b")).containsExactly(KEYWORD)
    assertThat(keysAt(pieces, text, "int c")).containsExactly(KEYWORD)
  }

  /** Returns a document of [text] and a highlighter that listens to it, after [EditorHighlighter.setText]. */
  private fun listening(text: String): Pair<DocumentImpl, PatchEditorHighlighter> {
    val document = DocumentImpl(text)
    val highlighter = highlighter(text) as PatchEditorHighlighter
    document.addDocumentListener(highlighter)
    highlighter.setText(document.immutableCharSequence)
    return document to highlighter
  }

  private fun newHighlighter(): PatchEditorHighlighter =
    PatchEditorHighlighter(null, EditorColorsManager.getInstance().globalScheme)

  private fun edit(action: () -> Unit) {
    runInEdtAndWait { WriteCommandAction.runWriteCommandAction(null, action) }
  }

  private fun assertSamePieces(actual: List<Any>, expected: List<Any>) {
    assertThat(expected).isNotEmpty
    assertThat(actual).hasSameSizeAs(expected)
    for ((index, piece) in actual.withIndex()) {
      assertThat(piece).describedAs("the piece $index").isSameAs(expected[index])
    }
  }

  private fun javaPatch(vararg lines: String): String =
    "--- a/A.java\n+++ b/A.java\n@@ -1,3 +1,3 @@\n" + lines.joinToString("\n")

  private data class Piece(val start: Int, val end: Int, val attributes: TextAttributes, val keys: List<String>)

  private fun highlighter(text: String): EditorHighlighter = runReadActionBlocking {
    EditorHighlighterFactory.getInstance().createEditorHighlighter(null, LightVirtualFile("a.patch", text))
  }

  private fun pieces(text: String): List<Piece> {
    val highlighter = highlighter(text)
    highlighter.setText(text)
    return pieces(highlighter, text)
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
