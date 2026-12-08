// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.coverage

import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.rt.coverage.data.LineCoverage
import com.intellij.rt.coverage.instrumentation.InstrumentationOptions
import com.intellij.rt.coverage.util.CoverageReport
import com.intellij.rt.coverage.util.ProjectDataLoader
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import java.io.File

@TestApplication
class ExternalCoverageTest {
  companion object {
    private val projectFixture = coverageProjectFixture()
  }

  private val coverage by coverageIntegrationFixture(projectFixture)
  private val project get() = projectFixture.get()

  @Test
  fun `test watching externally added coverage`(): Unit = runBlocking {
    coverage.assertNoSuites()
    val ijSuite = coverage.loadIJSuiteCopy()
    val ijSuiteFile = File(ijSuite.suites[0].coverageDataFileProvider.coverageDataFilePath)

    coverage.openSuiteAndWait(ijSuite)
    ExternalCoverageWatchManager.getInstance(project).addRootsToWatch(ijSuite.suites.toList())

    for (status in listOf(LineCoverage.FULL, LineCoverage.NONE)) {
      coverage.waitSuiteProcessing {
        // modify coverage data and overwrite existing
        val projectData = ProjectDataLoader.load(ijSuiteFile)
        val classData = projectData.getClassData("foo.bar.BarClass")
        val lineData = classData.getLineData(9)
        lineData.hits = if (status == LineCoverage.FULL) 1 else 0
        lineData.setStatus(status)
        CoverageReport.save(projectData, InstrumentationOptions.Builder().setDataFile(ijSuiteFile).build())

        // does not work without force refreshing
        VirtualFileManager.getInstance().asyncRefresh()
      }

      Assertions.assertSame(ijSuite, coverage.manager.currentSuitesBundle)
      val projectData = ijSuite.coverageData!!
      val classData = projectData.getClassData("foo.bar.BarClass")
      val lineData = classData.getLineData(9)
      Assertions.assertEquals(status, lineData.status.toByte())
    }

    coverage.closeSuite(ijSuite)
    coverage.assertNoSuites()
  }
}
