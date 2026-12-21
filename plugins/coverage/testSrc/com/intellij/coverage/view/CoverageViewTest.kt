// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.coverage.view

import com.intellij.coverage.CoverageIntegrationFixture
import com.intellij.coverage.CoverageRunner
import com.intellij.coverage.CoverageSuiteListener
import com.intellij.coverage.CoverageSuitesBundle
import com.intellij.coverage.DefaultCoverageFileProvider
import com.intellij.coverage.IDEACoverageRunner
import com.intellij.coverage.JavaCoverageEngine
import com.intellij.coverage.coverageIntegrationFixture
import com.intellij.coverage.coverageProjectFixture
import com.intellij.coverage.analysis.JavaCoverageAnnotator
import com.intellij.coverage.analysis.PackageAnnotator.ClassCoverageInfo
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.colors.impl.EditorColorsManagerImpl
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.replaceService
import com.intellij.toolWindow.ToolWindowHeadlessManagerImpl
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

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

  @Test
  @Timeout(value = TIMEOUT_MS, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  fun `test color scheme change does not reopen collapsed tool window`() = runBlocking {
    val disposable = Disposer.newDisposable()
    val trackingToolWindowManager = TrackingToolWindowManager(project)
    project.replaceService(ToolWindowManager::class.java, trackingToolWindowManager, disposable)
    val toolWindow = trackingToolWindowManager.doRegisterToolWindow(CoverageViewManager.TOOLWINDOW_ID) as TrackingMockToolWindow

    val bundle = coverage.loadIJSuite()
    val colorsManager = EditorColorsManager.getInstance() as EditorColorsManagerImpl
    val originalScheme = colorsManager.globalScheme
    val switchedScheme = (originalScheme.clone() as EditorColorsScheme).apply {
      name = "CoverageViewTestSwitchedScheme"
    }
    colorsManager.addColorScheme(switchedScheme)
    try {
      coverage.openSuiteAndWait(bundle)
      withContext(Dispatchers.EDT) {
        UIUtil.dispatchAllInvocationEvents()
      }

      Assertions.assertTrue(toolWindow.isVisible)
      Assertions.assertEquals(1, toolWindow.activateCount)
      val initialView = findCoverageView(bundle)
      Assertions.assertNotNull(initialView)

      withContext(Dispatchers.EDT) {
        toolWindow.hide(null)
      }
      Assertions.assertFalse(toolWindow.isVisible)

      val suiteReloaded = AtomicBoolean(false)
      val reloadFinished = CompletableDeferred<Unit>()
      coverage.manager.addSuiteListener(object : CoverageSuiteListener {
        override fun beforeSuiteChosen() {
          suiteReloaded.set(true)
        }

        override fun coverageDataCalculated(suitesBundle: CoverageSuitesBundle) {
          reloadFinished.complete(Unit)
        }
      }, disposable)

      withContext(Dispatchers.EDT) {
        colorsManager.setCurrentSchemeOnLafChange(switchedScheme)
        UIUtil.dispatchAllInvocationEvents()
      }
      if (suiteReloaded.get()) {
        withTimeout(10_000) {
          reloadFinished.await()
        }
      }
      coverage.awaitGutterAnnotations()
      withContext(Dispatchers.EDT) {
        UIUtil.dispatchAllInvocationEvents()
      }

      Assertions.assertFalse(toolWindow.isVisible, "Collapsed coverage tool window should stay hidden on color scheme change")
      Assertions.assertEquals(1, toolWindow.activateCount)
      Assertions.assertSame(initialView, findCoverageView(bundle))
    }
    finally {
      withContext(Dispatchers.EDT) {
        colorsManager.setCurrentSchemeOnLafChange(originalScheme)
        colorsManager.schemeManager.removeScheme(switchedScheme)
        UIUtil.dispatchAllInvocationEvents()
      }
      coverage.closeSuite(bundle)
      Disposer.dispose(disposable)
    }
  }

  private fun findCoverageView(bundle: CoverageSuitesBundle): CoverageView? = CoverageViewManager.getInstance(project).getView(bundle)
  private fun getCoverageToolWindow() = ToolWindowManager.getInstance(project).getToolWindow(CoverageViewManager.TOOLWINDOW_ID)
  private fun assertToolWindowExists() = Assertions.assertNotNull(getCoverageToolWindow())
  private fun assertToolWindowDoesNotExist() = Assertions.assertNull(getCoverageToolWindow())
}

private class TrackingToolWindowManager(private val project: Project) : ToolWindowHeadlessManagerImpl(project) {
  private val registeredToolWindows = HashMap<String, TrackingMockToolWindow>()

  override fun doRegisterToolWindow(id: String): ToolWindow {
    return TrackingMockToolWindow(project).also { registeredToolWindows[id] = it }
  }

  override fun getToolWindow(id: String?): ToolWindow? = registeredToolWindows[id] ?: super.getToolWindow(id)
}

private class TrackingMockToolWindow(project: Project) : ToolWindowHeadlessManagerImpl.MockToolWindow(project) {
  private var visible = false
  var activateCount = 0
    private set

  override fun isVisible(): Boolean = visible

  override fun show(runnable: Runnable?) {
    visible = true
    runnable?.run()
  }

  override fun hide(runnable: Runnable?) {
    visible = false
    runnable?.run()
  }

  override fun activate(runnable: Runnable?, autoFocusContents: Boolean, forced: Boolean) {
    visible = true
    activateCount++
    super.activate(runnable, autoFocusContents, forced)
  }
}

internal fun registerCoverageToolWindow(project: Project) {
  val toolWindowManager = ToolWindowManager.getInstance(project) as ToolWindowHeadlessManagerImpl
  toolWindowManager.doRegisterToolWindow(CoverageViewManager.TOOLWINDOW_ID)
}
