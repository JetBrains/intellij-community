// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.syntax

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.platform.vcs.patch.shared.highlighting.PatchColorSettingsPage
import com.intellij.platform.vcs.patch.shared.highlighting.PatchHighlighterColors
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.psi.TokenType
import com.intellij.psi.tree.IElementType
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val KEYWORD = "JAVA_KEYWORD"

@TestApplication
class PatchSyntaxHighlighterTest {
  private val javaPatch = "--- a/A.java\n+++ b/A.java\n@@ -1,2 +1,2 @@\n class A {\n-int b;\n+int c;\n"

  @Test
  fun hunkCodeTakesLanguageKeysWithoutLineBackground() {
    val tokens = keyedTokens(javaPatch)
    assertEquals(listOf(KEYWORD), keysAt(tokens, javaPatch, "class"))
    assertEquals(listOf(KEYWORD), keysAt(tokens, javaPatch, "int b"))
    assertEquals(listOf(KEYWORD), keysAt(tokens, javaPatch, "int c"))
    assertEquals(emptyList<String>(), keysAt(tokens, javaPatch, "-int b"))
    assertEquals(emptyList<String>(), keysAt(tokens, javaPatch, "\n", javaPatch.indexOf("int c;") + 6))
    assertEquals(listOf(PatchHighlighterColors.HUNK_HEADER.externalName), keysAt(tokens, javaPatch, "@@"))
  }

  @Test
  fun tokensCoverTheText() {
    val lexer = PatchSyntaxHighlighter().highlightingLexer
    lexer.start(javaPatch)
    var offset = 0
    while (lexer.tokenType != null) {
      assertEquals(offset, lexer.tokenStart)
      offset = lexer.tokenEnd
      lexer.advance()
    }
    assertEquals(javaPatch.length, offset)
  }

  @Test
  fun restartWithInnerStateKeepsTheFileName() {
    val lexer = PatchSyntaxHighlighter().highlightingLexer
    lexer.start(javaPatch)
    var innerState = -1
    while (lexer.tokenType != null && innerState == -1) {
      if (lexer.tokenStart > 0) innerState = lexer.state
      lexer.advance()
    }
    val start = javaPatch.indexOf("+int c")
    lexer.start(javaPatch, start, javaPatch.length, innerState)
    assertEquals(start, lexer.tokenStart)
    val tokens = buildList {
      while (lexer.tokenType != null) {
        add(KeyedToken(lexer.tokenStart, lexer.tokenEnd, PatchSyntaxHighlighter().getTokenHighlights(lexer.tokenType!!).map { it.externalName }))
        lexer.advance()
      }
    }
    assertEquals(listOf(KEYWORD), keysAt(tokens, javaPatch, "int c"))
  }

  @Test
  fun restartWithInnerStateLexesNoSection() {
    val lexer = PatchSyntaxHighlighter().highlightingLexer as PatchHighlightingLexer
    lexer.start(javaPatch)
    lexer.advance()
    val innerState = lexer.state
    val lexedSections = lexer.lexedSections
    lexer.start(javaPatch, javaPatch.indexOf("+int c"), javaPatch.length, innerState)
    assertEquals(lexedSections, lexer.lexedSections)
  }

  @Test
  fun editOfOneHunkLexesOneSection() {
    val text = "--- a/A.java\n+++ b/A.java\n@@ -1 +1 @@\n-int a;\n+int b;\n@@ -9 +9 @@\n-int c;\n+int d;\n"
    val lexer = PatchSyntaxHighlighter().highlightingLexer as PatchHighlightingLexer
    lexer.start(text)
    val lexedSections = lexer.lexedSections
    val edited = text.replace("int d", "int e")
    lexer.start(edited)
    assertEquals(lexedSections + 1, lexer.lexedSections)
    val tokens = buildList {
      while (lexer.tokenType != null) {
        add(KeyedToken(lexer.tokenStart, lexer.tokenEnd, PatchSyntaxHighlighter().getTokenHighlights(lexer.tokenType!!).map { it.externalName }))
        lexer.advance()
      }
    }
    assertEquals(listOf(KEYWORD), keysAt(tokens, edited, "int e"))
    assertEquals(listOf(KEYWORD), keysAt(tokens, edited, "int a"))
  }

  @Test
  fun styledTokenTypesAreNotRegistered() {
    val lexer = PatchSyntaxHighlighter().highlightingLexer
    lexer.start(javaPatch)
    val styled = buildList {
      while (lexer.tokenType != null) {
        (lexer.tokenType as? PatchStyledTokenType)?.let { add(it) }
        lexer.advance()
      }
    }
    assertTrue(styled.isNotEmpty())
    assertTrue(styled.all { it.index < 0 })
  }

  @Test
  fun colorSettingsPreviewColorsHunkCode() {
    val scheme = EditorColorsManager.getInstance().globalScheme
    val highlighter = runReadActionBlocking { PatchColorSettingsPage().createEditorHighlighter(scheme) }
    highlighter.setText(javaPatch)
    val iterator = highlighter.createIterator(javaPatch.indexOf("int c"))
    assertEquals(listOf(KEYWORD), iterator.textAttributesKeys.map { it.externalName })
  }

  /** The preview highlighter gives no line background, so the demo text marks each kind of hunk line. */
  @Test
  fun colorSettingsDemoMarksEachHunkLineKind() {
    val tagged = PatchColorSettingsPage().additionalHighlightingTagToDescriptorMap.values
    val lineKeys = listOf(PatchHighlighterColors.CONTEXT_LINE, PatchHighlighterColors.ADDED_LINE, PatchHighlighterColors.REMOVED_LINE,
                          PatchHighlighterColors.CHANGED_LINE)
    assertTrue(tagged.containsAll(lineKeys))
  }

  @Test
  fun tokenHighlights() {
    val expected = mapOf<IElementType, List<TextAttributesKey>>(
      PatchTokenTypes.COMMAND to listOf(PatchHighlighterColors.COMMAND),
      PatchTokenTypes.FILE_HEADER to listOf(PatchHighlighterColors.FILE_HEADER),
      PatchTokenTypes.INDEX_LINE to listOf(PatchHighlighterColors.FILE_HEADER),
      PatchTokenTypes.HUNK_HEADER to listOf(PatchHighlighterColors.HUNK_HEADER),
      PatchTokenTypes.FIELD_NAME to listOf(PatchHighlighterColors.FIELD_NAME),
      PatchTokenTypes.FILE_PATH to listOf(PatchHighlighterColors.FILE_PATH),
      PatchTokenTypes.NO_NEWLINE_MARKER to listOf(PatchHighlighterColors.NO_NEWLINE_MARKER),
      PatchTokenTypes.ADDED_LINE to emptyList(),
      PatchTokenTypes.REMOVED_LINE to emptyList(),
      PatchTokenTypes.CHANGED_LINE to emptyList(),
      PatchTokenTypes.CONTEXT_LINE to emptyList(),
      PatchTokenTypes.TEXT to emptyList(),
      TokenType.WHITE_SPACE to emptyList(),
    )
    val highlighter = PatchSyntaxHighlighter()
    val actual = expected.keys.associateWith { highlighter.getTokenHighlights(it).toList() }
    assertEquals(expected, actual)
  }

  @Test
  fun prefaceFieldNames() {
    val text = "From 3b18e51 Mon Sep 17 00:00:00 2001\nFrom: A <a@b.c>\nDate: Mon, 1 Jan 2026\nSubject: [PATCH] Fix\n---\nIndex: A.java\nIDEA additional info:\nSubsystem: CharsetEP\n<+>UTF-8\nSubjects: none\n"
    assertEquals(listOf(
      PatchTokenTypes.TEXT to "From 3b18e51 Mon Sep 17 00:00:00 2001",
      PatchTokenTypes.FIELD_NAME to "From:",
      PatchTokenTypes.TEXT to " A <a@b.c>",
      PatchTokenTypes.FIELD_NAME to "Date:",
      PatchTokenTypes.TEXT to " Mon, 1 Jan 2026",
      PatchTokenTypes.FIELD_NAME to "Subject:",
      PatchTokenTypes.TEXT to " [PATCH] Fix",
      PatchTokenTypes.TEXT to "---",
      PatchTokenTypes.FIELD_NAME to "Index:",
      PatchTokenTypes.INDEX_LINE to " ",
      PatchTokenTypes.FILE_PATH to "A.java",
      PatchTokenTypes.FIELD_NAME to "IDEA additional info:",
      PatchTokenTypes.FIELD_NAME to "Subsystem:",
      PatchTokenTypes.TEXT to " CharsetEP",
      PatchTokenTypes.FIELD_NAME to "<+>",
      PatchTokenTypes.TEXT to "UTF-8",
      PatchTokenTypes.TEXT to "Subjects: none",
    ), tokens(text))
  }

  @Test
  fun pathsOfAllPathLines() {
    val text = "Subject: [PATCH] Fix\n---\n a.txt | 2 +-\n .../b.txt | 1 +\n 2 files changed\n\n" +
               "diff --git a/a.txt \"b/a b.txt\"\n--- a/a.txt\t2026-01-01\n+++ /dev/null\n@@ -1 +0,0 @@\n-a\n"
    assertEquals(listOf(
      PatchTokenTypes.FIELD_NAME to "Subject:",
      PatchTokenTypes.TEXT to " [PATCH] Fix",
      PatchTokenTypes.TEXT to "---",
      PatchTokenTypes.TEXT to " ",
      PatchTokenTypes.FILE_PATH to "a.txt",
      PatchTokenTypes.TEXT to " | 2 +-",
      PatchTokenTypes.TEXT to " .../",
      PatchTokenTypes.FILE_PATH to "b.txt",
      PatchTokenTypes.TEXT to " | 1 +",
      PatchTokenTypes.TEXT to " 2 files changed",
      PatchTokenTypes.COMMAND to "diff --git a/",
      PatchTokenTypes.FILE_PATH to "a.txt",
      PatchTokenTypes.COMMAND to " \"b/",
      PatchTokenTypes.FILE_PATH to "a b.txt",
      PatchTokenTypes.COMMAND to "\"",
      PatchTokenTypes.FILE_HEADER to "--- a/",
      PatchTokenTypes.FILE_PATH to "a.txt",
      PatchTokenTypes.FILE_HEADER to "\t2026-01-01",
      PatchTokenTypes.FILE_HEADER to "+++ /dev/null",
      PatchTokenTypes.HUNK_HEADER to "@@ -1 +0,0 @@",
      PatchTokenTypes.REMOVED_LINE to "-",
    ), tokens(text).filter { it.first !is PatchStyledTokenType })
  }

  @Test
  fun pathIsNoRestartPoint() {
    val lexer = PatchSyntaxHighlighter().highlightingLexer
    lexer.start("--- a/A.java\tdate\n")
    val states = buildList {
      while (lexer.tokenType != null) {
        add(lexer.state)
        lexer.advance()
      }
    }
    assertEquals(4, states.size)
    assertNotEquals(states[0], states[1])
    assertEquals(states[1], states[2])
  }

  private fun tokens(text: String): List<Pair<IElementType?, String>> {
    val lexer = PatchSyntaxHighlighter().highlightingLexer
    lexer.start(text)
    return buildList {
      while (lexer.tokenType != null) {
        if (lexer.tokenType != TokenType.WHITE_SPACE) add(lexer.tokenType to text.substring(lexer.tokenStart, lexer.tokenEnd))
        lexer.advance()
      }
    }
  }

  private data class KeyedToken(val start: Int, val end: Int, val keys: List<String>)

  private fun keyedTokens(text: String): List<KeyedToken> {
    val highlighter = PatchSyntaxHighlighter()
    val lexer = highlighter.highlightingLexer
    lexer.start(text)
    return buildList {
      while (lexer.tokenType != null) {
        add(KeyedToken(lexer.tokenStart, lexer.tokenEnd, highlighter.getTokenHighlights(lexer.tokenType!!).map { it.externalName }))
        lexer.advance()
      }
    }
  }

  private fun keysAt(tokens: List<KeyedToken>, text: String, substring: String, offset: Int = text.indexOf(substring)): List<String> {
    assertTrue(offset >= 0, substring)
    return tokens.first { offset >= it.start && offset < it.end }.keys
  }

  @Test
  fun fieldValueIsNoRestartPoint() {
    val lexer = PatchSyntaxHighlighter().highlightingLexer
    lexer.start("Index: A.java\n")
    val nameState = lexer.state
    lexer.advance()
    assertEquals(PatchTokenTypes.INDEX_LINE, lexer.tokenType)
    assertNotEquals(nameState, lexer.state)
  }

  @Test
  fun colorSettingsPageListsEachKeyOnce() {
    val descriptors = PatchColorSettingsPage().attributeDescriptors
    val keys = listOf(
      PatchHighlighterColors.FIELD_NAME,
      PatchHighlighterColors.COMMAND,
      PatchHighlighterColors.FILE_HEADER,
      PatchHighlighterColors.FILE_PATH,
      PatchHighlighterColors.HUNK_HEADER,
      PatchHighlighterColors.NO_NEWLINE_MARKER,
      PatchHighlighterColors.ADDED_LINE,
      PatchHighlighterColors.REMOVED_LINE,
      PatchHighlighterColors.CHANGED_LINE,
      PatchHighlighterColors.CONTEXT_LINE,
    )
    assertEquals(keys, descriptors.map { it.key })
    assertEquals(descriptors.size, descriptors.map { it.displayName }.filter { it.isNotBlank() }.toSet().size)
  }
}
