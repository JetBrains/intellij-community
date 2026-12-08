// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.coverage

import com.intellij.coverage.view.registerCoverageToolWindow
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.coverage.CoverageIntegrationFixture.Companion.SIMPLE_IJ_REPORT_PATH
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Path

@TestApplication
class CoverageSuitesTest {
  companion object {
    private val projectFixture = coverageProjectFixture()
  }

  private val coverage by coverageIntegrationFixture(projectFixture)
  private val project get() = projectFixture.get()

  @Test
  fun `test external suite adding`() {
    coverage.assertNoSuites()
    val path = SIMPLE_IJ_REPORT_PATH
    val runner = CoverageRunner.getInstance(IDEACoverageRunner::class.java)
    val suite = coverage.manager.addExternalCoverageSuite(Path.of(path), runner)

    coverage.manager.suites.run {
      Assertions.assertEquals(1, size)
      Assertions.assertSame(suite, this[0])
    }

    coverage.manager.unregisterCoverageSuite(suite)
    coverage.assertNoSuites()
  }

  @Test
  fun `test external suite stores absolute path`() {
    coverage.assertNoSuites()
    val path = Path.of("relative-report.ic")
    val runner = CoverageRunner.getInstance(IDEACoverageRunner::class.java)
    val suite = coverage.manager.addExternalCoverageSuite(path, runner)

    Assertions.assertEquals(path.toAbsolutePath().toString(), suite.coverageDataFileName)

    coverage.manager.unregisterCoverageSuite(suite)
    coverage.assertNoSuites()
  }

  @Test
  fun `test coverage is closed when a suite is deleted`(): Unit = runBlocking {
    coverage.assertNoSuites()

    val ijSuite = coverage.loadIJSuite().suites[0]
    registerSuite(ijSuite)

    coverage.manager.suites.run {
      Assertions.assertEquals(1, size)
      Assertions.assertTrue(ijSuite in this)
    }

    val bundle = CoverageSuitesBundle(ijSuite)

    coverage.openSuiteAndWait(bundle)
    Assertions.assertSame(bundle, coverage.manager.currentSuitesBundle)

    coverage.manager.unregisterCoverageSuite(ijSuite)

    coverage.assertNoSuites()
  }

  @Test
  fun `test coverage reopen if one of the suites is deleted`(): Unit = runBlocking {
    coverage.assertNoSuites()
    val ijSuite = coverage.loadIJSuite().suites[0]
    val jacocoSuite = coverage.loadJaCoCoSuite().suites[0]

    registerSuite(ijSuite)
    registerSuite(jacocoSuite)

    coverage.manager.suites.run {
      Assertions.assertEquals(2, size)
      Assertions.assertTrue(ijSuite in this)
      Assertions.assertTrue(jacocoSuite in this)
    }

    val bundle = CoverageSuitesBundle(arrayOf(ijSuite, jacocoSuite))

    coverage.openSuiteAndWait(bundle)
    Assertions.assertSame(bundle, coverage.manager.currentSuitesBundle)

    coverage.waitSuiteProcessing {
      coverage.manager.unregisterCoverageSuite(jacocoSuite)
    }

    Assertions.assertEquals(1, coverage.manager.suites.size)
    coverage.manager.currentSuitesBundle.also { currentBundle ->
      Assertions.assertNotSame(bundle, currentBundle)
      Assertions.assertEquals(1, currentBundle.suites.size)
      Assertions.assertSame(ijSuite, currentBundle.suites[0])
      coverage.closeSuite(currentBundle)
    }

    Assertions.assertNull(coverage.manager.currentSuitesBundle)
    Assertions.assertEquals(1, coverage.manager.suites.size)
    coverage.manager.unregisterCoverageSuite(ijSuite)
    coverage.assertNoSuites()
  }

  @Test
  fun `test suite removal with deletion asks for approval from user`() {
    coverage.assertNoSuites()
    val suite = coverage.loadIJSuiteCopy().suites[0]
    val file = File(suite.coverageDataFileName)

    registerSuite(suite)
    Assertions.assertTrue(file.exists())

    try {
      coverage.manager.removeCoverageSuite(suite)
      Assertions.fail("Should ask for approval, which was supposed to lead to RuntimeException")
    }
    catch (e: RuntimeException) {
      Assertions.assertTrue(e.message!!.contains(file.absolutePath))
    }
    coverage.manager.unregisterCoverageSuite(suite)
    coverage.assertNoSuites()
  }

  @Test
  fun `test suite is not opened if the report file does not exist`() {
    coverage.assertNoSuites()
    val suite = coverage.loadIJSuiteCopy()
    val file = File(suite.suites[0].coverageDataFileName)
    Assertions.assertTrue(file.exists())
    file.delete()

    coverage.manager.chooseSuitesBundle(suite)
    coverage.assertNoSuites()
  }

  @Test
  fun `test opening several suites`(): Unit = runBlocking {
    registerCoverageToolWindow(project)
    coverage.assertNoSuites()
    val ijSuite = coverage.loadIJSuite()
    val xmlSuite = coverage.loadXMLSuite()

    coverage.openSuiteAndWait(ijSuite)
    coverage.openSuiteAndWait(xmlSuite)

    Assertions.assertSame(xmlSuite, coverage.manager.currentSuitesBundle)
    coverage.manager.activeSuites().also { activeSuites ->
      Assertions.assertEquals(2, activeSuites.count())
      Assertions.assertTrue(ijSuite in activeSuites)
      Assertions.assertTrue(xmlSuite in activeSuites)
    }

    coverage.closeSuite(xmlSuite)

    Assertions.assertSame(ijSuite, coverage.manager.currentSuitesBundle)
    coverage.manager.activeSuites().also { activeSuites ->
      Assertions.assertEquals(1, activeSuites.count())
      Assertions.assertTrue(ijSuite in activeSuites)
    }

    coverage.closeSuite(ijSuite)
    coverage.assertNoSuites()
  }

  @Test
  fun `test hide coverage action closes all suites`(): Unit = runBlocking {
    coverage.assertNoSuites()
    val ijSuite = coverage.loadIJSuite()
    val xmlSuite = coverage.loadXMLSuite()

    val hideAction = ActionUtil.getAction("HideCoverage")!!
    val dataContext = SimpleDataContext.getProjectContext(project)

    run {
      val actionEvent = AnActionEvent.createFromDataContext(ActionPlaces.MAIN_TOOLBAR, null, dataContext)
      hideAction.update(actionEvent)
      Assertions.assertFalse(actionEvent.presentation.isEnabled)
    }

    coverage.openSuiteAndWait(ijSuite)
    coverage.openSuiteAndWait(xmlSuite)

    run {
      val actionEvent = AnActionEvent.createFromDataContext(ActionPlaces.MAIN_TOOLBAR, null, dataContext)
      hideAction.update(actionEvent)
      Assertions.assertTrue(actionEvent.presentation.isEnabled)
      hideAction.actionPerformed(actionEvent)
    }

    coverage.assertNoSuites()
  }

  @Test
  fun `test remote suite implementation`() {
    // Some coverage implementations load a coverage report from net,
    // so they use non-standard file provider implementation:
    val remoteProvider = object : CoverageFileProvider {
      override fun getCoverageDataFilePath() = null
      override fun ensureFileExists() = true
      override fun isValid() = true
    }

    val suite = object : BaseCoverageSuite("", project, null, DefaultCoverageFileProvider(""), 0) {
      override fun getCoverageEngine() = TODO()
      override fun getCoverageDataFileProvider(): CoverageFileProvider = remoteProvider
    }

    Assertions.assertEquals("", suite.coverageDataFileName)
  }

  private fun registerSuite(suite: CoverageSuite) {
    // Use 'presentableName' parameter to avoid report file deletion
    coverage.manager.addCoverageSuite(suite, suite.presentableName)
  }

}