// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.coverage

import com.intellij.coverage.xml.XMLReportEngine
import com.intellij.coverage.xml.XMLReportRunner
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PluginPathManager
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.history.EditorHistoryManager
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.util.Disposer
import com.intellij.pom.java.LanguageLevel
import com.intellij.project.stateStore
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.util.io.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * Opens a copy of the test data project in [projectDir] and sets the mock JDK 17 as the JDK of each module.
 * The project gets the language level 1.6, as in `JavaProjectTestCase`.
 * Declare it in a companion object, so that the tests of a class share the project.
 * Declare it as an instance property when the tests of a class change the project and need a new one.
 */
@TestOnly
fun coverageProjectFixture(projectDir: Path = CoverageIntegrationFixture.SIMPLE_PROJECT_DIR): TestFixture<Project> {
  val projectFixture = projectFixture(blueprintResourcePath = projectDir)
  return testFixture("coverageProjectFixture") {
    val project = projectFixture.init()
    val jdk = IdeaTestUtil.getMockJdk17()
    // the JDK goes out of the JDK table when the project closes
    edtWriteAction { ProjectJdkTable.getInstance().addJdk(jdk, project) }
    for (module in ModuleManager.getInstance(project).modules) {
      ModuleRootModificationUtil.setModuleSdk(module, jdk)
    }
    IdeaTestUtil.setProjectLanguageLevel(project, LanguageLevel.JDK_1_6)
    IndexingTestUtil.suspendUntilIndexesAreReady(project)
    initialized(project) {}
  }
}

/**
 * Gives the coverage helpers of a test on the project of [projectFixture].
 * After each test, the fixture closes the opened suites, unregisters the suites, closes the editors and clears the editor history.
 * Thus, a project that the tests of a class share starts each test without suites.
 */
@TestOnly
fun coverageIntegrationFixture(projectFixture: TestFixture<Project>): TestFixture<CoverageIntegrationFixture> {
  val tempDirFixture = tempPathFixture()
  return testFixture("coverageIntegrationFixture") {
    val project = projectFixture.init()
    val tempDir = tempDirFixture.init()
    val fixture = CoverageIntegrationFixture(project, tempDir)
    initialized(fixture) {
      fixture.closeAllSuites()
    }
  }
}

/**
 * The coverage helpers of a test. Create it with [coverageIntegrationFixture].
 */
@TestOnly
class CoverageIntegrationFixture internal constructor(val project: Project, private val tempDir: Path) {
  val manager: CoverageDataManagerImpl get() = CoverageDataManager.getInstance(project) as CoverageDataManagerImpl

  /**
   * The directory of the opened project. It is a copy of the test data project.
   */
  val projectDir: Path get() = project.stateStore.projectBasePath

  @JvmOverloads
  fun loadIJSuite(includeFilters: Array<String>? = DEFAULT_FILTER, path: String = SIMPLE_IJ_REPORT_PATH): CoverageSuitesBundle =
    loadCoverageSuite(JavaCoverageEngine::class.java, IDEACoverageRunner::class.java, path, includeFilters)

  @JvmOverloads
  fun loadJaCoCoSuite(includeFilters: Array<String>? = DEFAULT_FILTER, path: String = SIMPLE_JACOCO_REPORT_PATH): CoverageSuitesBundle =
    loadCoverageSuite(JavaCoverageEngine::class.java, JaCoCoCoverageRunner::class.java, path, includeFilters)

  @JvmOverloads
  fun loadXMLSuite(includeFilters: Array<String>? = null, path: String = SIMPLE_XML_REPORT_PATH): CoverageSuitesBundle =
    loadCoverageSuite(XMLReportEngine::class.java, XMLReportRunner::class.java, path, includeFilters)

  suspend fun closeSuite(bundle: CoverageSuitesBundle) {
    manager.closeSuitesBundle(bundle)
    awaitGutterAnnotations()
  }

  suspend fun openSuiteAndWait(bundle: CoverageSuitesBundle): Unit = waitSuiteProcessing {
    manager.chooseSuitesBundle(bundle)
  }

  suspend fun waitSuiteProcessing(action: () -> Unit) {
    var dataCollected = false
    val disposable = Disposer.newDisposable()
    manager.addSuiteListener(object : CoverageSuiteListener {
      override fun coverageDataCalculated(bundle: CoverageSuitesBundle) {
        dataCollected = true
      }
    }, disposable)
    action()

    withTimeout(10_000) {
      // wait until data collected
      while (!dataCollected) delay(1)
      awaitGutterAnnotations()
    }
    Disposer.dispose(disposable)
  }

  suspend fun awaitGutterAnnotations(): Any? = CoverageDataAnnotationsManager.getInstance(project).allRequestsCompletion.await()

  private fun createCoverageFileProvider(coverageDataPath: String) =
    DefaultCoverageFileProvider(Path.of(coverageDataPath))

  private fun loadCoverageSuite(
    coverageEngineClass: Class<out CoverageEngine>, coverageRunnerClass: Class<out CoverageRunner>,
    coverageDataPath: String, includeFilters: Array<String>?,
  ): CoverageSuitesBundle {
    val runner = CoverageRunner.getInstance(coverageRunnerClass)
    val fileProvider: CoverageFileProvider = createCoverageFileProvider(coverageDataPath)
    assertTrue(File(fileProvider.coverageDataFilePath).exists())
    val engine = CoverageEngine.EP_NAME.findExtensionOrFail(coverageEngineClass)
    val suite = if (engine is JavaCoverageEngine) {
      engine.createSuite(runner, coverageDataPath, fileProvider, includeFilters, null, -1, true, true, false, project)
    }
    else {
      engine.createCoverageSuite(coverageDataPath, project, runner, fileProvider, -1)
    }
    return CoverageSuitesBundle(suite)
  }

  /**
   * Loads a copy of the IntelliJ report in the temporary directory of the test.
   */
  fun loadIJSuiteCopy(): CoverageSuitesBundle {
    val ijSuiteFile = Files.createTempFile(tempDir, "coverage", ".ic").toFile().apply {
      val originalIJSuite = File(createCoverageFileProvider(SIMPLE_IJ_REPORT_PATH).coverageDataFilePath)
      originalIJSuite.copyTo(this, overwrite = true)
    }

    return loadIJSuite(path = ijSuiteFile.absolutePath)
  }

  fun assertNoSuites() {
    assertNull(manager.currentSuitesBundle)
    assertEquals(0, manager.suites.size)
  }

  internal suspend fun closeAllSuites() {
    for (bundle in manager.activeSuites().toList()) {
      manager.closeSuitesBundle(bundle)
    }
    for (suite in manager.suites) {
      manager.unregisterCoverageSuite(suite)
    }
    awaitGutterAnnotations()
    withContext(Dispatchers.EDT) {
      FileEditorManagerEx.getInstanceEx(project).closeAllFiles()
      // the history keeps a file pointer to each file that a test opens
      project.serviceIfCreated<EditorHistoryManager>()?.removeAllFiles()
    }
  }

  companion object {
    private val testDataPath: String = PluginPathManager.getPluginHomePath("coverage") + "/testData"

    /**
     * The test data project of most coverage tests. [SIMPLE_IJ_REPORT_PATH] and the other reports belong to it.
     */
    @JvmField
    val SIMPLE_PROJECT_DIR: Path = Path.of(testDataPath, "simple")

    @JvmField
    val SIMPLE_IJ_REPORT_PATH: String = SIMPLE_PROJECT_DIR.resolve("simple\$foo_in_simple.ic").toString()

    @JvmField
    val SIMPLE_FULL_IJ_REPORT_PATH: String = SIMPLE_PROJECT_DIR.resolve("simple\$All_in_simple.ic").toString()

    @JvmField
    val SIMPLE_XML_REPORT_PATH: String = SIMPLE_PROJECT_DIR.resolve("simple\$foo_in_simple.xml").toString()

    @JvmField
    val SIMPLE_JACOCO_REPORT_PATH: String = SIMPLE_PROJECT_DIR.resolve("simple\$foo_in_simple.exec").toString()

    @JvmField
    val DEFAULT_FILTER: Array<String> = arrayOf("foo.*")
  }
}
