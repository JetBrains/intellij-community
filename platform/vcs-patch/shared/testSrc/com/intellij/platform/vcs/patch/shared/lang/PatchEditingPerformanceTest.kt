// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.lang

import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.platform.vcs.patch.shared.highlighting.PatchHighlighterColors
import com.intellij.platform.vcs.patch.shared.highlighting.editor.PatchEditorHighlighter
import com.intellij.platform.vcs.patch.lang.lexer.PatchLexer
import com.intellij.platform.vcs.patch.lang.psi.PatchFile
import com.intellij.openapi.vfs.limits.FileSizeLimit
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.PerformanceUnitTest
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.StressTestApplication
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.tools.ide.metrics.benchmark.Benchmark
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import java.awt.Color
import java.awt.Font
import java.lang.reflect.Method
import kotlin.time.Duration.Companion.minutes

/**
 * Measures the editing of a large patch: a `git format-patch` mail of about 2.3 MB that reformats many files.
 * The mail stays below the IntelliSense size limit, because a larger file gets no Patch PSI.
 * Most hunks have some hundred lines, and some hunks have thousands of lines, as in a reformat of a large file.
 * The edits are in the middle line of the middle large hunk.
 */
@StressTestApplication
@TestApplication
@PerformanceUnitTest
class PatchEditingPerformanceTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)
  private lateinit var testMethod: Method

  @BeforeEach
  fun rememberTestMethod(testInfo: TestInfo) {
    testMethod = testInfo.testMethod.get()
  }

  /** Each char replaces only the line leaf, so this measures the editor highlighter update and the leaf reparse. */
  @Test
  fun testTypingInHunkLine() = onEdt {
    configure()
    val document = myFixture.editor.document
    benchmark {
      for (char in "x".repeat(10)) {
        myFixture.type(char)
        PsiDocumentManager.getInstance(myFixture.project).commitDocument(document)
      }
    }.setup {
      moveCaretToEditLine()
    }.warmupIterations(1).start(testMethod, name())
  }

  /**
   * Types in an added line of a Java hunk of [LANGUAGE_HUNK_LINES] lines, in a patch below the IntelliSense size limit.
   * So the editor highlighter lexes the code of the hunk with the Java highlighter at each char.
   */
  @Test
  fun testTypingInLargeLanguageHunk() = onEdt {
    myFixture.configureByText("language.patch", languagePatchText())
    assertInstanceOf(PatchFile::class.java, myFixture.file)
    val document = myFixture.editor.document
    val keyword = document.charsSequence.indexOf(LANGUAGE_EDIT_TEXT)
    val keys = (myFixture.editor as EditorEx).highlighter.createIterator(keyword).textAttributesKeys.map { it.externalName }
    check(keys.any { it.startsWith("JAVA_") }) { "no Java key at the edit line: $keys" }
    benchmark {
      for (char in "x".repeat(10)) {
        myFixture.type(char)
        PsiDocumentManager.getInstance(myFixture.project).commitDocument(document)
      }
    }.setup {
      myFixture.editor.caretModel.moveToOffset(document.charsSequence.indexOf(LANGUAGE_EDIT_TEXT) + LANGUAGE_EDIT_CARET)
    }.warmupIterations(1).start(testMethod, name())
  }

  /**
   * The text after the new line break starts with a char that no hunk line starts with.
   * So the hunk and its file section end there, and the file reparses.
   */
  @Test
  fun testEnterInHunkLine() = onEdt {
    val text = configure()
    val document = myFixture.editor.document
    benchmark {
      myFixture.type('\n')
      PsiDocumentManager.getInstance(myFixture.project).commitDocument(document)
    }.setup {
      WriteCommandAction.runWriteCommandAction(myFixture.project) { document.setText(text) }
      PsiDocumentManager.getInstance(myFixture.project).commitDocument(document)
      moveCaretToEditLine()
    }.warmupIterations(1).start(testMethod, name())
  }

  /** Measures the daemon passes after one typed char, also the sticky lines pass that asks for each line. */
  @Test
  fun testHighlightingAfterTyping() = onEdt {
    configure()
    myFixture.doHighlighting()
    moveCaretToEditLine()
    benchmark {
      myFixture.doHighlighting()
    }.setup {
      myFixture.type('x')
      PsiDocumentManager.getInstance(myFixture.project).commitDocument(myFixture.editor.document)
    }.warmupIterations(1).start(testMethod, name())
  }

  /**
   * Lexes the text of the document, as a reparse of the whole file does.
   * After the edits, the text is an `ImmutableText` of many nodes, as in an edited editor.
   */
  @Test
  fun testLexingDocumentText() = onEdt {
    configure()
    val text = editedDocumentText()
    benchmark {
      val lexer = PatchLexer()
      lexer.start(text, 0, text.length, 0)
      while (lexer.tokenType != null) lexer.advance()
    }.warmupIterations(1).start(testMethod, name())
  }

  /** Builds the editor highlighter of the edited document text, as the open of the file does. */
  @Test
  fun testEditorHighlighterOfDocumentText() = onEdt {
    configure()
    val text = editedDocumentText()
    val scheme = EditorColorsManager.getInstance().globalScheme
    benchmark {
      PatchEditorHighlighter(myFixture.project, scheme).setText(text)
    }.warmupIterations(1).start(testMethod, name())
  }

  /**
   * Builds the editor highlighter of a patch below the IntelliSense size limit, as the open of the file does.
   * So the walk lexes the code of each hunk with the Java highlighter.
   * The patch has more file names than the cache of the language highlighters keeps.
   */
  @Test
  fun testEditorHighlighterOfLanguagePatch() = onEdt {
    val text = languagePatchText()
    val scheme = EditorColorsManager.getInstance().globalScheme
    benchmark {
      PatchEditorHighlighter(myFixture.project, scheme).setText(text)
    }.warmupIterations(1).start(testMethod, name())
  }

  /** Changes the color scheme of the editor highlighter of a patch below the IntelliSense size limit, and back. */
  @Test
  fun testColorSchemeChange() = onEdt {
    val text = languagePatchText()
    val scheme = EditorColorsManager.getInstance().globalScheme
    val other = scheme.clone() as EditorColorsScheme
    other.setAttributes(PatchHighlighterColors.ADDED_LINE, TextAttributes(null, Color.CYAN, null, null, Font.PLAIN))
    val highlighter = PatchEditorHighlighter(myFixture.project, scheme)
    highlighter.setText(text)
    benchmark {
      highlighter.setColorScheme(other)
      highlighter.setColorScheme(scheme)
    }.warmupIterations(1).start(testMethod, name())
  }

  /** Iterates over all tokens of the editor highlighter of a patch below the IntelliSense size limit, as the painting does. */
  @Test
  fun testIteratingHighlighter() = onEdt {
    val text = languagePatchText()
    val highlighter = PatchEditorHighlighter(myFixture.project, EditorColorsManager.getInstance().globalScheme)
    highlighter.setText(text)
    benchmark {
      val iterator = highlighter.createIterator(0)
      var count = 0
      while (!iterator.atEnd()) {
        if (iterator.textAttributes !== null && iterator.end > iterator.start) count++
        iterator.advance()
      }
      check(count > 0)
    }.warmupIterations(1).start(testMethod, name())
  }

  private fun configure(): String {
    val text = largePatchText()
    check(text.length <= FileSizeLimit.getDefaultIntellisenseLimit()) { "the patch of ${text.length} chars gets no Patch PSI" }
    myFixture.configureByText("big.patch", text)
    assertInstanceOf(PatchFile::class.java, myFixture.file)
    return text
  }

  /** Inserts a char into each tenth line of the document and returns the document text. */
  private fun editedDocumentText(): CharSequence {
    val document = myFixture.editor.document
    WriteCommandAction.runWriteCommandAction(myFixture.project) {
      for (line in document.lineCount - 1 downTo 0 step 10) {
        document.insertString(document.getLineEndOffset(line), "x")
      }
    }
    return document.immutableCharSequence
  }

  /**
   * Places the caret before [EDIT_LINE_TEXT] in the middle line of the middle large hunk. A line break there ends the hunk.
   * The chars that an attempt types stay before the caret.
   */
  private fun moveCaretToEditLine() {
    val offset = myFixture.editor.document.charsSequence.indexOf(EDIT_LINE_TEXT)
    check(offset >= 0) { "no '$EDIT_LINE_TEXT'" }
    myFixture.editor.caretModel.moveToOffset(offset)
  }

  private fun benchmark(action: () -> Unit) = Benchmark.newBenchmark(name(), action)

  private fun name(): String = testMethod.name.removePrefix("test")

  private fun onEdt(action: () -> Unit) {
    timeoutRunBlocking(timeout = 10.minutes) {
      withContext(Dispatchers.EDT) { action() }
    }
  }
}

private const val FILES = 150
private const val LARGE_HUNK_EVERY = 15
private const val LINES = 80
private const val LARGE_HUNK_LINES = 1000
private const val EDIT_FILE = LARGE_HUNK_EVERY * (FILES / LARGE_HUNK_EVERY / 2)
private const val EDIT_LINE_TEXT = "val edited = 1"

/**
 * A mail of [FILES] Kotlin files with a diffstat. Each file has one hunk that reindents [LINES] lines.
 * Each [LARGE_HUNK_EVERY]th file reindents [LARGE_HUNK_LINES] lines instead.
 */
private fun largePatchText(): String = buildString {
  append("From 0123456789abcdef0123456789abcdef01234567 Mon Sep 17 00:00:00 2001\n")
  append("From: A U Thor <author@example.com>\nDate: Wed, 26 Aug 2026 18:09:48 +0200\nSubject: [PATCH] Reformat\n\n---\n")
  for (file in 0 until FILES) append(" src/pkg/File$file.kt | ${2 * linesOf(file)} +-\n")
  append(" $FILES files changed\n\n")
  for (file in 0 until FILES) {
    val lines = linesOf(file)
    append("diff --git a/src/pkg/File$file.kt b/src/pkg/File$file.kt\n")
    append("index 0123456..789abcd 100644\n--- a/src/pkg/File$file.kt\n+++ b/src/pkg/File$file.kt\n")
    append("@@ -1,${lines + 1} +1,${lines + 1} @@\n package pkg\n")
    for (line in 0 until lines) append("-    val value$line = compute($line, \"text of the line $line\")\n")
    for (line in 0 until lines) {
      if (file == EDIT_FILE && line == lines / 2) append("+  ").append(EDIT_LINE_TEXT).append('\n')
      else append("+  val value$line = compute($line, \"text of the line $line\")\n")
    }
  }
  append("-- \n2.50.0\n")
}

private const val LANGUAGE_FILES = 100
private const val LANGUAGE_HUNK_LINES = 5000
private const val LANGUAGE_EDIT_TEXT = "int edited = 1;"
private const val LANGUAGE_EDIT_CARET = 5

/**
 * A patch of [LANGUAGE_FILES] Java files of about 1.3 MB, below the IntelliSense size limit.
 * Each file has one hunk that reindents [LINES] lines. The middle file reindents [LANGUAGE_HUNK_LINES] lines instead.
 */
private fun languagePatchText(): String = buildString {
  for (file in 0 until LANGUAGE_FILES) {
    val lines = if (file == LANGUAGE_FILES / 2) LANGUAGE_HUNK_LINES else LINES
    val path = "src/pkg/File$file.java"
    append("diff --git a/$path b/$path\n--- a/$path\n+++ b/$path\n")
    append("@@ -1,${lines + 1} +1,${lines + 1} @@\n class File$file {\n")
    for (line in 0 until lines) append("-  int v$line = compute($line, \"text of the line $line\");\n")
    for (line in 0 until lines) {
      if (file == LANGUAGE_FILES / 2 && line == lines / 2) append("+    ").append(LANGUAGE_EDIT_TEXT).append('\n')
      else append("+    int v$line = compute($line, \"text of the line $line\");\n")
    }
  }
}

private fun linesOf(file: Int): Int = if (file % LARGE_HUNK_EVERY == 0) LARGE_HUNK_LINES else LINES
