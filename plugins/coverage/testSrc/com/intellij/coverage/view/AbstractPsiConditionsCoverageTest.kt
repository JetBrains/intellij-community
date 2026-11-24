// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.coverage.view

import com.intellij.coverage.CoverageIntegrationBaseTest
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
import java.io.File
import java.nio.file.Path
import java.nio.file.Paths

abstract class AbstractPsiConditionsCoverageTest : CoverageIntegrationBaseTest() {

  override fun getProjectDirOrFile(isDirectoryBasedProject: Boolean): Path =
    Paths.get(PluginPathManager.getPluginHomePath("coverage") + "/testData/conditions")

  protected fun assertHints(className: String, ij: Boolean = true): Unit = runBlocking {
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

      val expectedFile = projectDirOrFile.resolve("outputs/${if (ij) "ij" else "jacoco"}/$className.txt").toFile()
      assertEqualsFile(expectedFile, actual)
    }
    finally {
      withContext(Dispatchers.EDT) { EditorFactory.getInstance().releaseEditor(editor) }
      closeSuite(suite)
    }
    assertNoSuites()
  }

  private suspend fun openEditor(className: String): EditorImpl {
    openClass(myProject, className)
    return findEditor(myProject, className)
  }

  private fun loadSuite(ij: Boolean) =
    if (ij) loadIJSuite(path = projectDirOrFile.resolve("conditions\$All_in_conditions.ic").toString(), includeFilters = emptyArray())
    else loadJaCoCoSuite(path = projectDirOrFile.resolve("conditions\$All_in_conditions.exec").toString(), includeFilters = emptyArray())

  private suspend fun getLineHint(line: Int, editor: EditorImpl, classData: ClassData, suite: CoverageSuitesBundle): String? {
    val lineData = classData.getLineData(line) ?: return null
    if (lineData.status.toByte() == LineCoverage.NONE) return null
    return readAction { CoverageLineMarkerRenderer.getReport(lineData, line - 1, editor, suite) }
  }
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
