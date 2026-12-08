// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("RAW_RUN_BLOCKING")

package com.intellij.coverage.view

import com.intellij.coverage.CoverageIntegrationFixture
import com.intellij.coverage.CoverageLineMarkerRenderer
import com.intellij.coverage.CoverageSuitesBundle
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PluginPathManager
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.util.io.FileUtil
import com.intellij.platform.testFramework.core.FileComparisonFailedError
import com.intellij.rt.coverage.data.ClassData
import com.intellij.rt.coverage.data.LineCoverage
import com.intellij.rt.coverage.data.LineData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import java.io.File
import java.nio.file.Path

/**
 * The test data project of the condition hint tests. Open it with [com.intellij.coverage.coverageProjectFixture].
 * The reports and the expected outputs of [assertHints] are in this directory.
 */
@JvmField
val CONDITIONS_PROJECT_DIR: Path = Path.of(PluginPathManager.getPluginHomePath("coverage"), "testData", "conditions")

/**
 * Opens the class [className] of the [CONDITIONS_PROJECT_DIR] project and compares the condition hints of each covered line
 * with the expected output file.
 * When the expected output file does not exist, the call writes it and fails.
 *
 * @param ij `true` loads the IntelliJ report, `false` loads the JaCoCo report.
 */
@TestOnly
fun CoverageIntegrationFixture.assertHints(className: String, ij: Boolean = true): Unit = runBlocking {
  assertNoSuites()
  val editor = openEditor(className)
  val suite = loadSuite(ij)
  try {
    val coverageData = suite.coverageData ?: error("Failed to load ProjectData from suite ${suite.presentableName}")
    val classData = coverageData.getClassData(className) ?: error("ClassData not found: $className\nAvailable classes: ${coverageData.classes.keys.toSortedSet()}")

    val actual = buildString {
      for (line in 1..editor.document.lineCount) {
        val hint = getLineHint(line, editor, classData, suite) ?: continue
        val status = classData.getLineData(line).stringStatus
        appendLine("Line ${line} coverage: $status\n$hint")
      }
    }

    val expectedFile = CONDITIONS_PROJECT_DIR.resolve("outputs/${if (ij) "ij" else "jacoco"}/$className.txt").toFile()
    assertEqualsFile(expectedFile, actual)
  }
  finally {
    withContext(Dispatchers.EDT) { EditorFactory.getInstance().releaseEditor(editor) }
    closeSuite(suite)
  }
  assertNoSuites()
}

private suspend fun CoverageIntegrationFixture.openEditor(className: String): EditorImpl {
  openClass(project, className)
  return findEditor(project, className)
}

private fun CoverageIntegrationFixture.loadSuite(ij: Boolean) =
  if (ij) loadIJSuite(path = CONDITIONS_PROJECT_DIR.resolve("conditions\$All_in_conditions.ic").toString(), includeFilters = emptyArray())
  else loadJaCoCoSuite(path = CONDITIONS_PROJECT_DIR.resolve("conditions\$All_in_conditions.exec").toString(), includeFilters = emptyArray())

private suspend fun getLineHint(line: Int, editor: EditorImpl, classData: ClassData, suite: CoverageSuitesBundle): String? {
  val lineData = classData.getLineData(line) ?: return null
  if (lineData.status.toByte() == LineCoverage.NONE) return null
  return readAction { CoverageLineMarkerRenderer.getReport(lineData, line - 1, editor, suite) }
}

private fun assertEqualsFile(expectedFile: File, actual: String) {
  if (!expectedFile.exists()) {
    expectedFile.parentFile.mkdirs()
    expectedFile.writeText(actual)
    throw AssertionError("File ${expectedFile} not found. Created new file with actual content")
  }

  val content = FileUtil.loadFile(expectedFile, true)
  if (content != actual) {
    throw FileComparisonFailedError("File content differs", content, actual, expectedFilePath = expectedFile.absolutePath)
  }
}

private val LineData.stringStatus
  get() = when (status.toByte()) {
    LineCoverage.NONE -> "NONE"
    LineCoverage.PARTIAL -> "PARTIAL"
    LineCoverage.FULL -> "FULL"
    else -> error("Unexpected status")
  }
