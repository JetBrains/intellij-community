// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.coverage.view

import com.intellij.coverage.CoverageEditorAnnotatorImpl
import com.intellij.coverage.coverageIntegrationFixture
import com.intellij.coverage.coverageProjectFixture
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.writeIntentReadAction
import com.intellij.openapi.editor.colors.CodeInsightColors
import com.intellij.openapi.editor.markup.FillingLineMarkerRenderer
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.rt.coverage.data.LineCoverage
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.concurrency.ThreadingAssertions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.util.concurrent.TimeUnit

private const val TIMEOUT_MS = 20_000L
private val CLASSES = listOf("foo.bar.BarClass", "foo.bar.UncoveredClass", "foo.FooClass")

@TestApplication
class CoverageGutterTest {
  companion object {
    private val projectFixture = coverageProjectFixture()
  }

  private val coverage by coverageIntegrationFixture(projectFixture)
  private val project get() = projectFixture.get()

  @Test
  @Timeout(value = TIMEOUT_MS, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  fun `test gutter annotations for opened files`(): Unit = runBlocking {
    ThreadingAssertions.assertBackgroundThread()
    openFiles()

    val suite = coverage.loadIJSuite()
    coverage.openSuiteAndWait(suite)

    assertCoveredFiles()
    coverage.closeSuite(suite)
    assertNoCoverage()
  }

  @Test
  @Timeout(value = TIMEOUT_MS, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  fun `test gutter annotations for closing files`(): Unit = runBlocking {
    ThreadingAssertions.assertBackgroundThread()
    openFiles()

    val suite = coverage.loadIJSuite()
    coverage.openSuiteAndWait(suite)
    assertCoveredFiles()
    val highlighters = CLASSES.map { getHighlighters(it)!! }
    closeFiles()
    coverage.awaitGutterAnnotations()
    withContext(Dispatchers.EDT) {
      for (hs in highlighters) {
        for (highlighter in hs) {
          assertFalse(highlighter.isValid)
        }
      }
    }
    coverage.closeSuite(suite)
    openFiles()
    assertNoCoverage()
  }

  @Test
  @Timeout(value = TIMEOUT_MS, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  fun `test gutter annotations for opening files`(): Unit = runBlocking {
    ThreadingAssertions.assertBackgroundThread()

    val suite = coverage.loadIJSuite()
    coverage.openSuiteAndWait(suite)

    openFiles()

    assertCoveredFiles()
    coverage.closeSuite(suite)
    assertNoCoverage()
  }

  @Test
  @Timeout(value = TIMEOUT_MS, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  fun `test gutter annotations for xml suite`(): Unit = runBlocking {
    ThreadingAssertions.assertBackgroundThread()
    openFiles()

    val suite = coverage.loadXMLSuite()
    coverage.openSuiteAndWait(suite)

    assertGutterHighlightLines("foo.bar.BarClass",
                               mapOf(3 to LineCoverage.FULL, 5 to LineCoverage.FULL, 9 to LineCoverage.NONE, 13 to LineCoverage.NONE))
    assertGutterHighlightLines("foo.bar.UncoveredClass",
                               mapOf(3 to LineCoverage.NONE, 5 to LineCoverage.NONE, 8 to LineCoverage.NONE, 11 to LineCoverage.NONE,
                                     14 to LineCoverage.NONE))
    assertGutterHighlightLines("foo.FooClass", mapOf(3 to LineCoverage.FULL, 5 to LineCoverage.FULL, 9 to LineCoverage.PARTIAL))
    coverage.closeSuite(suite)
    assertNoCoverage()
  }

  @Test
  @Timeout(value = TIMEOUT_MS, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  fun `test gutter sub coverage`(): Unit = runBlocking {
    ThreadingAssertions.assertBackgroundThread()
    openFiles()

    val suite = coverage.loadIJSuite()
    coverage.openSuiteAndWait(suite)

    coverage.waitSuiteProcessing {
      coverage.manager.selectSubCoverage(suite, listOf("foo.bar.BarTest,testMethod3"))
    }
    assertGutterHighlightLines("foo.bar.BarClass",
                               mapOf(3 to LineCoverage.FULL, 5 to LineCoverage.FULL, 9 to LineCoverage.NONE, 13 to LineCoverage.NONE))
    assertGutterHighlightLines("foo.bar.UncoveredClass", mapOf())
    assertGutterHighlightLines("foo.FooClass", mapOf())

    coverage.waitSuiteProcessing {
      coverage.manager.selectSubCoverage(suite, listOf("foo.FooTest,testMethod1"))
    }
    assertGutterHighlightLines("foo.bar.BarClass", mapOf())
    assertGutterHighlightLines("foo.bar.UncoveredClass", mapOf())
    assertGutterHighlightLines("foo.FooClass", mapOf(3 to LineCoverage.FULL, 5 to LineCoverage.FULL, 9 to LineCoverage.NONE))

    coverage.waitSuiteProcessing {
      coverage.manager.selectSubCoverage(suite, listOf("foo.FooTest,testMethod2"))
    }
    assertGutterHighlightLines("foo.bar.BarClass", mapOf())
    assertGutterHighlightLines("foo.bar.UncoveredClass", mapOf())
    assertGutterHighlightLines("foo.FooClass", mapOf(3 to LineCoverage.FULL, 5 to LineCoverage.NONE, 9 to LineCoverage.FULL))

    coverage.closeSuite(suite)
    assertNoCoverage()
  }

  private suspend fun assertNoCoverage() {
    for (className in CLASSES) {
      assertGutterHighlightLines(className, null)
    }
  }

  private suspend fun assertCoveredFiles() {
    assertGutterHighlightLines("foo.bar.BarClass",
                               mapOf(3 to LineCoverage.FULL, 5 to LineCoverage.FULL, 9 to LineCoverage.NONE, 13 to LineCoverage.NONE))
    assertGutterHighlightLines("foo.bar.UncoveredClass",
                               mapOf(3 to LineCoverage.NONE, 5 to LineCoverage.NONE, 8 to LineCoverage.NONE,
                                     11 to LineCoverage.NONE, 14 to LineCoverage.NONE))
    assertGutterHighlightLines("foo.FooClass", mapOf(3 to LineCoverage.FULL, 5 to LineCoverage.FULL, 9 to LineCoverage.PARTIAL))
  }

  private suspend fun openFiles() {
    for (className in CLASSES) {
      openClass(project, className)
    }
    coverage.awaitGutterAnnotations()
  }

  private suspend fun closeFiles() {
    for (className in CLASSES) {
      closeEditor(project, className)
    }
  }

  private suspend fun assertGutterHighlightLines(className: String, expected: Map<Int, Byte>?) {
    val highlighters = getHighlighters(className)
    val lines = highlighters?.associate { it.document.getLineNumber(it.startOffset) + 1 to getCoverage(it) }
    Assertions.assertEquals(expected, lines)
  }

  private suspend fun getHighlighters(className: String): List<RangeHighlighter>? = withContext(Dispatchers.EDT) {
    findEditor(project, className).getUserData(CoverageEditorAnnotatorImpl.COVERAGE_HIGHLIGHTERS)
  }

  private fun getCoverage(it: RangeHighlighter) = when ((it.lineMarkerRenderer as FillingLineMarkerRenderer).getTextAttributesKey()) {
    CodeInsightColors.LINE_FULL_COVERAGE -> LineCoverage.FULL
    CodeInsightColors.LINE_PARTIAL_COVERAGE -> LineCoverage.PARTIAL
    CodeInsightColors.LINE_NONE_COVERAGE -> LineCoverage.NONE
    else -> error("Unexpected gutter highlighting")
  }


}

internal suspend fun closeEditor(project: Project, className: String) {
  val psiClass = getPsiClass(project, className)
  withContext(Dispatchers.EDT) {
    writeIntentReadAction {
      FileEditorManager.getInstance(project).closeFile(psiClass.containingFile.virtualFile)
    }
  }
}
