// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.coverage.view

import com.intellij.coverage.CoverageIntegrationFixture
import com.intellij.coverage.CoverageRunner
import com.intellij.coverage.CoverageSuitesBundle
import com.intellij.coverage.DefaultCoverageFileProvider
import com.intellij.coverage.IDEACoverageRunner
import com.intellij.coverage.JavaCoverageEngine
import com.intellij.coverage.coverageIntegrationFixture
import com.intellij.coverage.coverageProjectFixture
import com.intellij.coverage.analysis.JavaCoverageAnnotator
import com.intellij.coverage.analysis.PackageAnnotator.ClassCoverageInfo
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.toolWindow.ToolWindowHeadlessManagerImpl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.nio.file.Path
import java.util.concurrent.TimeUnit

private const val TIMEOUT_MS = 20_000L

@TestApplication
class CoverageViewTest {
  private val projectFixture = coverageProjectFixture()
  private val coverage by coverageIntegrationFixture(projectFixture)
  private val project get() = projectFixture.get()

  @Test
  @Timeout(value = TIMEOUT_MS, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  fun `test coverage toolwindow exists`() = runBlocking {
    val bundle = coverage.loadIJSuite()

    assertToolWindowDoesNotExist()
    coverage.openSuiteAndWait(bundle)
    assertToolWindowExists()
    Assertions.assertNotNull(findCoverageView(bundle))

    coverage.closeSuite(bundle)
    assertToolWindowExists()
    Assertions.assertNull(findCoverageView(bundle))
  }

  @Test
  @Timeout(value = TIMEOUT_MS, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  fun `test several suites`() = runBlocking {
    val ijSuite = coverage.loadIJSuite()
    val xmlSuite = coverage.loadXMLSuite()

    assertToolWindowDoesNotExist()
    coverage.openSuiteAndWait(ijSuite)
    assertToolWindowExists()
    Assertions.assertNotNull(findCoverageView(ijSuite))

    coverage.openSuiteAndWait(xmlSuite)
    assertToolWindowExists()
    Assertions.assertNotNull(findCoverageView(ijSuite))
    Assertions.assertNotNull(findCoverageView(xmlSuite))


    coverage.closeSuite(ijSuite)
    assertToolWindowExists()
    Assertions.assertNull(findCoverageView(ijSuite))
    Assertions.assertNotNull(findCoverageView(xmlSuite))

    coverage.closeSuite(xmlSuite)
    assertToolWindowExists()
    Assertions.assertNull(findCoverageView(ijSuite))
    Assertions.assertNull(findCoverageView(xmlSuite))
  }

  @Test
  @Timeout(value = TIMEOUT_MS, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  fun `test suite closed while its view is being created leaves no view`() = runBlocking {
    // The view listener asks the engine for a view extension after it checks that the bundle is active,
    // and before it creates the view. The engine closes the bundle at that point, the first time only.
    val engine = object : JavaCoverageEngine() {
      private var closed = false

      override fun createCoverageViewExtension(project: Project, suiteBundle: CoverageSuitesBundle): CoverageViewExtension {
        if (!closed) {
          closed = true
          coverage.manager.closeSuitesBundle(suiteBundle)
        }
        return super.createCoverageViewExtension(project, suiteBundle)
      }
    }
    val path = CoverageIntegrationFixture.SIMPLE_IJ_REPORT_PATH
    val runner = CoverageRunner.getInstance(IDEACoverageRunner::class.java)
    val suite = engine.createSuite(runner, path, DefaultCoverageFileProvider(Path.of(path)), CoverageIntegrationFixture.DEFAULT_FILTER,
                                   null, -1, true, true, false, project)
    val bundle = CoverageSuitesBundle(suite)

    coverage.openSuiteAndWait(bundle)
    // closeView disposes the view in a later EDT event
    withContext(Dispatchers.EDT) {}

    Assertions.assertNull(findCoverageView(bundle))
    Assertions.assertNull(coverage.manager.currentSuitesBundle)
  }

  @Test
  @Timeout(value = TIMEOUT_MS, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  fun `test call to service does not create tool window`() {
    assertToolWindowDoesNotExist()
    val manager = CoverageViewManager.getInstance(project)
    assertToolWindowDoesNotExist()
    manager.openedSuite
    assertToolWindowDoesNotExist()
  }

  @Test
  fun `test classes without source do not create empty packages`() {
    val annotator = JavaCoverageAnnotator(project)
    val coverageInfo = ClassCoverageInfo().apply { totalClassCount = 1 }
    JavaCoverageAnnotator.JavaCoverageInfoCollector(annotator).addClass("missing.package.MissingClass", coverageInfo, null)
    val structure = CoverageClassStructure(project, annotator, coverage.loadIJSuite())
    try {
      Assertions.assertTrue(structure.getChildrenInfo(CoverageClassStructure.ROOT_ID).isEmpty())
    }
    finally {
      Disposer.dispose(structure)
    }
  }

  private fun findCoverageView(bundle: CoverageSuitesBundle): CoverageView? = CoverageViewManager.getInstance(project).getView(bundle)
  private fun getCoverageToolWindow() = ToolWindowManager.getInstance(project).getToolWindow(CoverageViewManager.TOOLWINDOW_ID)
  private fun assertToolWindowExists() = Assertions.assertNotNull(getCoverageToolWindow())
  private fun assertToolWindowDoesNotExist() = Assertions.assertNull(getCoverageToolWindow())
}

internal fun registerCoverageToolWindow(project: Project) {
  val toolWindowManager = ToolWindowManager.getInstance(project) as ToolWindowHeadlessManagerImpl
  toolWindowManager.doRegisterToolWindow(CoverageViewManager.TOOLWINDOW_ID)
}
