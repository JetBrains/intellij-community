// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.coverage.actions

import com.intellij.coverage.CoverageIntegrationFixture.Companion.SIMPLE_JACOCO_REPORT_PATH
import com.intellij.coverage.coverageIntegrationFixture
import com.intellij.coverage.coverageProjectFixture
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val TIMEOUT_MS = 20_000L

@TestApplication
class JaCoCoCoverageFileTypeTest {
  companion object {
    private val projectFixture = coverageProjectFixture()
  }

  private val coverage by coverageIntegrationFixture(projectFixture)
  private val project get() = projectFixture.get()

  @Test
  @Timeout(value = TIMEOUT_MS, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  fun `test opening jacoco exec report imports suite and closes file editor`(): Unit = runBlocking {
    coverage.assertNoSuites()
    val reportFile = StandardFileSystems.local().refreshAndFindFileByPath(File(SIMPLE_JACOCO_REPORT_PATH).absolutePath)!!
    val fileEditorManager = FileEditorManager.getInstance(project)

    withContext(Dispatchers.EDT) {
      coverage.waitSuiteProcessing {
        OpenFileDescriptor(project, reportFile).navigate(true)
      }
    }

    val activeBundles = coverage.manager.activeSuites()
    Assertions.assertEquals(1, activeBundles.size)
    val importedSuite = activeBundles.single().suites.single()
    Assertions.assertTrue(FileUtil.pathsEqual(importedSuite.coverageDataFileName, reportFile.path))

    withTimeout(5.seconds) {
      while (withContext(Dispatchers.EDT) { fileEditorManager.isFileOpen(reportFile) }) {
        delay(100.milliseconds)
      }
    }

    coverage.closeSuite(activeBundles.single())
    coverage.manager.unregisterCoverageSuite(importedSuite)
    coverage.assertNoSuites()
  }
}
