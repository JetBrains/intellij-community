// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.coverage

import com.intellij.compiler.JavacUtil
import com.intellij.coverage.CoverageIntegrationFixture.Companion.SIMPLE_JACOCO_REPORT_PATH
import com.intellij.coverage.analysis.JavaCoverageAnnotator
import com.intellij.coverage.view.CoverageViewManager
import com.intellij.coverage.view.CoverageViewTreeStructure
import com.intellij.coverage.view.JavaCoverageNode
import com.intellij.execution.RunManager
import com.intellij.execution.application.ApplicationConfiguration
import com.intellij.execution.application.ApplicationConfigurationType
import com.intellij.execution.configurations.RunConfigurationBase
import com.intellij.execution.configurations.coverage.CoverageEnabledConfiguration
import com.intellij.execution.configurations.coverage.JavaCoverageEnabledConfiguration
import com.intellij.execution.impl.RunManagerImpl
import com.intellij.ide.util.treeView.AbstractTreeNode
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PluginPathManager
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.impl.JavaAwareProjectJdkTableImpl
import com.intellij.openapi.roots.CompilerModuleExtension
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.rt.coverage.data.LineCoverage
import com.intellij.testFramework.ExecutionTestUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.utils.io.deleteRecursively
import com.intellij.ui.classFilter.ClassFilter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.jdom.Element
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.milliseconds


@TestApplication
class CoverageRunConfigTest {
  companion object {
    private val projectFixture = coverageProjectFixture(Path.of(PluginPathManager.getPluginHomePath("coverage"), "testData/integration"))
  }

  private val coverage by coverageIntegrationFixture(projectFixture)
  private val project get() = projectFixture.get()

  @TestDisposable
  lateinit var testRootDisposable: Disposable

  @Test
  fun `test coverage run config creation`() {
    val runManager = RunManager.getInstance(project)
    val runConfig = runManager.findConfigurationByName("foo in integration")?.configuration as RunConfigurationBase<*>
    val coverageConfig = CoverageEnabledConfiguration.getOrCreate(runConfig)
    coverageConfig as JavaCoverageEnabledConfiguration

    Assertions.assertFalse(coverageConfig.isTrackTestFolders)
    Assertions.assertTrue(coverageConfig.coverageRunner is JaCoCoCoverageRunner)
    val includeConfigPattens = coverageConfig.patterns!!
    Assertions.assertEquals(1, includeConfigPattens.size)
    Assertions.assertEquals("foo.*", includeConfigPattens[0])
    Assertions.assertTrue(coverageConfig.excludePatterns.isNullOrEmpty())
    Assertions.assertNull(coverageConfig.currentCoverageSuite)

    val suite = JavaCoverageEngine.getInstance().createCoverageSuite(coverageConfig)
    suite as JavaCoverageSuite

    Assertions.assertTrue(suite.isBranchCoverage)
    Assertions.assertFalse(suite.isCoverageByTestEnabled)
    Assertions.assertFalse(suite.isCoverageByTestApplicable)
    Assertions.assertFalse(suite.isTrackTestFolders)
    Assertions.assertTrue(suite.runner is JaCoCoCoverageRunner)
    Assertions.assertTrue(suite.coverageEngine is JavaCoverageEngine)
    val includePattens = suite.includeFilters!!
    Assertions.assertNotSame(includeConfigPattens, includePattens)
    Assertions.assertEquals(1, includeConfigPattens.size)
    Assertions.assertEquals("foo.*", includeConfigPattens[0])
    Assertions.assertTrue(suite.excludePatterns.isNullOrEmpty())
  }

  @Test
  fun `test run with jacoco matches native HTML coverage counters`() =
    doTestRunWithCoverage(requireNotNull(CoverageRunner.getInstance(JaCoCoCoverageRunner::class.java)))

  @Test
  fun `test run with jacoco matches native HTML for partial branches`() =
    doTestRunWithCoverage(requireNotNull(CoverageRunner.getInstance(JaCoCoCoverageRunner::class.java)), includeApplication = true)

  @Test
  fun `test run with intellij coverage creates report and aggregated coverage tree stats`() =
    doTestRunWithCoverage(requireNotNull(CoverageRunner.getInstance(IDEACoverageRunner::class.java)))

  @Test
  fun `test explicit intellij coverage runner is persisted`() {
    val runManager = RunManager.getInstance(project)
    val runConfig = runManager.findConfigurationByName("foo in integration")?.configuration as RunConfigurationBase<*>
    val coverageConfig = CoverageEnabledConfiguration.getOrCreate(runConfig) as JavaCoverageEnabledConfiguration

    val defaultElement = Element("extension")
    coverageConfig.writeExternal(defaultElement)
    Assertions.assertNull(defaultElement.getAttributeValue("runner"))

    val ideaRunner = requireNotNull(CoverageRunner.getInstance(IDEACoverageRunner::class.java))
    coverageConfig.coverageRunner = ideaRunner
    val ideaElement = Element("extension")
    coverageConfig.writeExternal(ideaElement)
    Assertions.assertEquals(ideaRunner.id, ideaElement.getAttributeValue("runner"))

    val restored = JavaCoverageEnabledConfiguration(runConfig)
    restored.readExternal(ideaElement)
    Assertions.assertSame(ideaRunner, restored.coverageRunner)
  }

  @Test
  fun `test coverage runner is resolved on demand`() {
    CoverageDataManager.getInstance(project)
    val runManager = RunManager.getInstance(project) as RunManagerImpl
    val factory = ApplicationConfigurationType.getInstance().configurationFactories[0]
    val template = runManager.getConfigurationTemplate(factory).configuration as RunConfigurationBase<*>
    val configuration = ApplicationConfiguration("coverage runner removal", project)
    runManager.addConfiguration(runManager.createConfiguration(configuration, factory))

    val runner = TestCoverageRunner()
    val runnerDisposable = Disposer.newDisposable(testRootDisposable)
    CoverageRunner.EP_NAME.point.registerExtension(runner, runnerDisposable)
    val templateCoverage = CoverageEnabledConfiguration.getOrCreate(template).apply { coverageRunner = runner }
    val configurationCoverage = CoverageEnabledConfiguration.getOrCreate(configuration).apply { coverageRunner = runner }
    Assertions.assertSame(runner, templateCoverage.coverageRunner)
    Assertions.assertSame(runner, configurationCoverage.coverageRunner)
    configurationCoverage.coverageRunner = null
    Assertions.assertNull(configurationCoverage.coverageRunner)
    configurationCoverage.coverageRunner = runner

    Disposer.dispose(runnerDisposable)

    Assertions.assertSame(templateCoverage, CoverageEnabledConfiguration.getOrNull(template))
    Assertions.assertNull(templateCoverage.coverageRunner)
    Assertions.assertNull(CoverageEnabledConfiguration.getOrNull(configuration))
    Assertions.assertNull(configurationCoverage.coverageRunner)
    Assertions.assertSame(template, runManager.getConfigurationTemplate(factory).configuration)

    val reloadedRunner = TestCoverageRunner()
    CoverageRunner.EP_NAME.point.registerExtension(reloadedRunner, testRootDisposable)
    Assertions.assertSame(reloadedRunner, templateCoverage.coverageRunner)
    Assertions.assertSame(reloadedRunner, configurationCoverage.coverageRunner)
  }

  @Test
  fun `test suite without runner uses jacoco`() {
    val element = Element("suite")
      .setAttribute("FILE_PATH", SIMPLE_JACOCO_REPORT_PATH)
      .setAttribute("MODIFIED", "0")
    val suite = JavaCoverageSuite(JavaCoverageEngine.getInstance())

    suite.readExternal(element)

    Assertions.assertTrue(suite.runner is JaCoCoCoverageRunner)
  }

  @Test
  fun `test one-shot coverage overrides do not change persisted options`() {
    val runConfig = RunManager.getInstance(project).findConfigurationByName("foo in integration")?.configuration as RunConfigurationBase<*>
    val optionsProvider = JavaCoverageOptionsProvider.getInstance(project)
    val jacocoRunner = CoverageRunner.getInstance(JaCoCoCoverageRunner::class.java)
    val ideaRunner = CoverageRunner.getInstance(IDEACoverageRunner::class.java)
    val persistedRunner = optionsProvider.coverageRunner
    val persistedBranchCoverage = optionsProvider.branchCoverage
    val persistedTestTracking = optionsProvider.testTracking
    val persistedTestModulesCoverage = optionsProvider.testModulesCoverage

    try {
      optionsProvider.coverageRunner = jacocoRunner
      optionsProvider.branchCoverage = true
      optionsProvider.testTracking = true
      optionsProvider.testModulesCoverage = false
      val effectiveRunConfig = runConfig.clone() as RunConfigurationBase<*>
      val effectiveCoverageConfig = CoverageEnabledConfiguration.getOrCreate(effectiveRunConfig)
      JavaCoverageEngine.setTemporaryOverrides(effectiveRunConfig, ideaRunner, false, false, true)
      val overriddenSuite = JavaCoverageEngine.getInstance().createCoverageSuite(effectiveCoverageConfig)
      val persistedSuite = JavaCoverageEngine.getInstance().createCoverageSuite(CoverageEnabledConfiguration.getOrCreate(runConfig))

      Assertions.assertTrue(overriddenSuite?.runner is IDEACoverageRunner)
      Assertions.assertFalse(overriddenSuite!!.isBranchCoverage)
      Assertions.assertFalse(overriddenSuite.isCoverageByTestEnabled)
      Assertions.assertTrue(overriddenSuite.isTrackTestFolders)
      Assertions.assertTrue(persistedSuite?.runner is JaCoCoCoverageRunner)
      Assertions.assertTrue(persistedSuite!!.isBranchCoverage)
      Assertions.assertFalse(persistedSuite.isTrackTestFolders)
      Assertions.assertTrue(optionsProvider.coverageRunner is JaCoCoCoverageRunner)
      Assertions.assertTrue(optionsProvider.branchCoverage)
      Assertions.assertTrue(optionsProvider.testTracking)
      Assertions.assertFalse(optionsProvider.testModulesCoverage)
    }
    finally {
      optionsProvider.coverageRunner = persistedRunner
      optionsProvider.branchCoverage = persistedBranchCoverage
      optionsProvider.testTracking = persistedTestTracking
      optionsProvider.testModulesCoverage = persistedTestModulesCoverage
    }
  }

  @Test
  fun `test explicit coverage report path is used only for the configured run`() {
    val runConfig = RunManager.getInstance(project).findConfigurationByName("foo in integration")?.configuration as RunConfigurationBase<*>
    val persistedCoverageConfig = CoverageEnabledConfiguration.getOrCreate(runConfig)
    val originalPath = persistedCoverageConfig.coverageFilePath
    val mcpReportPath = Path.of(requireNotNull(project.basePath), "mcp-coverage.ic")
    val effectiveRunConfig = runConfig.clone() as RunConfigurationBase<*>
    val effectiveCoverageConfig = JavaCoverageEnabledConfiguration(effectiveRunConfig)
    effectiveRunConfig.putCopyableUserData(CoverageEnabledConfiguration.COVERAGE_KEY, effectiveCoverageConfig)
    effectiveCoverageConfig.coverageRunner = persistedCoverageConfig.coverageRunner
    effectiveCoverageConfig.setCoverageFilePathOverride(mcpReportPath.toString())

    val suite = JavaCoverageEngine.getInstance().createCoverageSuite(effectiveCoverageConfig)

    Assertions.assertEquals(mcpReportPath.toString(), suite?.coverageDataFileName)
    Assertions.assertEquals(originalPath, persistedCoverageConfig.coverageFilePath)

    effectiveCoverageConfig.setCoverageFilePathOverride(null)
    val pathBeforeRename = effectiveCoverageConfig.coverageFilePath
    effectiveRunConfig.name = "renamed coverage configuration"
    effectiveCoverageConfig.coverageRunner = effectiveCoverageConfig.coverageRunner

    Assertions.assertNotEquals(pathBeforeRename, effectiveCoverageConfig.coverageFilePath)
  }

  @Test
  fun `test MCP coverage processing leaves active suite unchanged when option is ask`() = runBlocking {
    val runModule = requireNotNull(ModuleManager.getInstance(project).findModuleByName("integration"))
    val runConfig = ApplicationConfiguration("MCP coverage integration test", project).apply {
      setModule(runModule)
      mainClassName = "foo.CoverageApp"
      alternativeJrePath = requireNotNull(JavaAwareProjectJdkTableImpl.getInstanceEx().internalJdk.homePath)
      isAlternativeJrePathEnabled = true
    }
    val coverageConfig = CoverageEnabledConfiguration.getOrCreate(runConfig) as JavaCoverageEnabledConfiguration
    val runner = requireNotNull(CoverageRunner.getInstance(IDEACoverageRunner::class.java))
    coverageConfig.coverageRunner = runner
    JavaCoverageEngine.setTemporaryOverrides(runConfig, runner, true, false, false)
    val isolatedAnnotator = JavaCoverageAnnotator(project)
    CoverageDataManager.setSuppressedPresentation(runConfig, isolatedAnnotator)
    val options = CoverageOptionsProvider.getInstance(project)
    val previousOption = options.optionToReplace
    val activeBundle = coverage.loadIJSuite()
    coverage.openSuiteAndWait(activeBundle)
    val activeAnnotator = JavaCoverageAnnotator.getInstance(project)
    val activeClassCoverage = activeAnnotator.classesCoverage.toMap()
    val completed = CompletableDeferred<CoverageSuitesBundle>()
    coverage.manager.addSuiteListener(object : CoverageSuiteListener {
      override fun coverageDataCalculated(bundle: CoverageSuitesBundle) {
        completed.complete(bundle)
      }
    }, testRootDisposable)
    try {
      options.setOptionsToReplace(CoverageOptionsProvider.ASK_ON_NEW_SUITE)
      withContext(Dispatchers.EDT) {
          ExecutionTestUtil.executeConfigurationAndWait(runConfig, CoverageExecutor.EXECUTOR_ID)
      }
      val completedBundle = withTimeout(10_000.milliseconds) { completed.await() }

      Assertions.assertSame(activeBundle, coverage.manager.currentSuitesBundle)
      Assertions.assertNull(CoverageViewManager.getInstance(project).getView(completedBundle))
      Assertions.assertSame(isolatedAnnotator, completedBundle.getAnnotator(project))
      Assertions.assertEquals(activeClassCoverage, activeAnnotator.classesCoverage)
      Assertions.assertTrue(isolatedAnnotator.classesCoverage.isNotEmpty())
      Assertions.assertFalse(completedBundle.shouldActivateToolWindow())
      Assertions.assertEquals(CoverageOptionsProvider.ASK_ON_NEW_SUITE, options.optionToReplace)
    }
    finally {
      Disposer.dispose(isolatedAnnotator)
      coverageConfig.currentCoverageSuite?.let(coverage.manager::removeCoverageSuite)
      coverage.closeSuite(activeBundle)
      options.setOptionsToReplace(previousOption)
    }
  }

  private fun doTestRunWithCoverage(coverageRunner: CoverageRunner, includeApplication: Boolean = false): Unit = runBlocking {
    val projectDir = requireNotNull(VirtualFileManager.getInstance().refreshAndFindFileByNioPath(coverage.projectDir))
    VfsUtil.markDirtyAndRefresh(false, true, true, projectDir)
    IndexingTestUtil.waitUntilIndexesAreReady(project)

    val runModule = requireNotNull(ModuleManager.getInstance(project).findModuleByName("integration"))
    val coverageOptions = JavaCoverageOptionsProvider.getInstance(project)
    val previousRunner = coverageOptions.coverageRunner
    val coverageViewState = CoverageViewManager.getInstance(project).stateBean
    val previousFlattenPackages = coverageViewState.isFlattenPackages
    val previousHideFullyCovered = coverageViewState.isHideFullyCovered
    val previousShowOnlyModified = coverageViewState.isShowOnlyModified
    val originalOutputUrl = requireNotNull(CompilerModuleExtension.getInstance(runModule)?.compilerOutputUrl)
    val outputDir = Files.createTempDirectory("coverage-compiled-fixture")
    var reportPath: Path? = null
    var suite: JavaCoverageSuite? = null
    try {
      compileFixture(outputDir)
      PsiTestUtil.setCompilerOutputPath(runModule, VfsUtilCore.pathToUrl(outputDir.toString()), false)
      coverageViewState.isFlattenPackages = false
      coverageViewState.isHideFullyCovered = false
      coverageViewState.isShowOnlyModified = false
      val runConfig = ApplicationConfiguration("${coverageRunner.presentableName} integration test", project).apply {
        setModule(runModule)
        mainClassName = "foo.CoverageApp"
        alternativeJrePath = requireNotNull(JavaAwareProjectJdkTableImpl.getInstanceEx().internalJdk.homePath)
        isAlternativeJrePathEnabled = true
      }
      val coverageConfig = CoverageEnabledConfiguration.getOrCreate(runConfig) as JavaCoverageEnabledConfiguration
      coverageOptions.coverageRunner = coverageRunner
      coverageConfig.coverageRunner = coverageRunner
      Assertions.assertSame(coverageRunner, coverageOptions.coverageRunner)
      Assertions.assertSame(coverageRunner, coverageConfig.coverageRunner)
      val classNames = buildList {
        add("foo.FooClass")
        add("foo.bar.UncoveredClass")
        if (includeApplication) add("foo.CoverageApp")
      }
      coverageConfig.coveragePatterns = classNames.map { ClassFilter(it) }.toTypedArray()
      val coverageReport = Path.of(requireNotNull(coverageConfig.coverageFilePath))
      reportPath = coverageReport
      Files.deleteIfExists(coverageReport)

      coverage.waitSuiteProcessing {
        runBlocking(Dispatchers.EDT) {
            ExecutionTestUtil.executeConfigurationAndWait(runConfig, CoverageExecutor.EXECUTOR_ID)
        }
      }

      suite = coverageConfig.currentCoverageSuite as JavaCoverageSuite
      Assertions.assertSame(coverageRunner, suite.runner)
      Assertions.assertTrue(Files.isRegularFile(coverageReport))
      Assertions.assertTrue(Files.size(coverageReport) > 0, "The ${coverageRunner.presentableName} report must not be empty")
      Assertions.assertTrue(coverage.manager.currentSuitesBundle.contains(suite))

      val classData = requireNotNull(suite.coverageData?.getClassData("foo.FooClass"))
      Assertions.assertEquals(LineCoverage.FULL.toInt(), classData.getLineData(5).status)

      val bundle = requireNotNull(coverage.manager.currentSuitesBundle)
      if (coverageRunner is JaCoCoCoverageRunner) {
        assertJaCoCoHtmlCoverage(project, runModule, bundle, classNames)
      }
      if (includeApplication) {
        val info = requireNotNull(JavaCoverageAnnotator.getInstance(project).classesCoverage["foo.CoverageApp"])
        Assertions.assertEquals(2, info.totalBranchCount)
        Assertions.assertEquals(1, info.coveredBranchCount)
        return@runBlocking
      }
      val treeStructure = CoverageViewTreeStructure(project, bundle)
      val rootNode = treeStructure.rootElement as AbstractTreeNode<*>
      val packageNode = treeStructure.getChildElements(rootNode).single() as JavaCoverageNode
      val packageChildren = treeStructure.getChildElements(packageNode).filterIsInstance<JavaCoverageNode>()
        .associateBy { it.qualifiedName }
      val classNode = requireNotNull(packageChildren["foo.FooClass"]) {
        "foo.FooClass is missing from coverage tree; available nodes: ${packageChildren.keys}"
      }
      val subPackageNode = requireNotNull(packageChildren["foo.bar"]) {
        "foo.bar is missing from coverage tree; available nodes: ${packageChildren.keys}; " +
        "report classes: ${suite.coverageData?.classesCollection?.map { it.name }}"
      }
      val uncoveredClassNode = treeStructure.getChildElements(subPackageNode).single() as JavaCoverageNode
      Assertions.assertEquals("foo", packageNode.qualifiedName)
      Assertions.assertEquals("foo.bar.UncoveredClass", uncoveredClassNode.qualifiedName)

      val viewExtension = bundle.coverageEngine.createCoverageViewExtension(project, bundle)
      fun assertStats(node: AbstractTreeNode<*>, vararg expected: String) {
        expected.forEachIndexed { index, value ->
          Assertions.assertEquals(value, viewExtension.getPercentage(index + 1, node))
        }
      }
      assertStats(rootNode, "50% (1/2)", "40% (2/5)", "40% (2/5)", "0% (0/4)")
      assertStats(packageNode, "50% (1/2)", "40% (2/5)", "40% (2/5)", "0% (0/4)")
      assertStats(classNode, "100% (1/1)", "66% (2/3)", "66% (2/3)", "0% (0/2)")
      assertStats(subPackageNode, "0% (0/1)", "0% (0/2)", "0% (0/2)", "0% (0/2)")
      assertStats(uncoveredClassNode, "0% (0/1)", "0% (0/2)", "0% (0/2)", "0% (0/2)")
    }
    finally {
      suite?.let(coverage.manager::removeCoverageSuite)
      reportPath?.let(Files::deleteIfExists)
      coverageOptions.coverageRunner = previousRunner
      coverageViewState.isFlattenPackages = previousFlattenPackages
      coverageViewState.isHideFullyCovered = previousHideFullyCovered
      coverageViewState.isShowOnlyModified = previousShowOnlyModified
      PsiTestUtil.setCompilerOutputPath(runModule, originalOutputUrl, false)
      outputDir.deleteRecursively()
    }
  }

  @Test
  fun `test another applicable engine replaces the cached configuration`() {
    val runner = TestCoverageRunner()
    CoverageRunner.EP_NAME.point.registerExtension(runner, testRootDisposable)
    val runConfig = ApplicationConfiguration("coverage engine switch", project)

    // JavaCoverageEngine applies to every ApplicationConfiguration, so it wins while the test engine stays off.
    Assertions.assertTrue(CoverageEnabledConfiguration.getOrCreate(runConfig) is JavaCoverageEnabledConfiguration)

    val engine = SwitchableCoverageEngine(runner)
    CoverageEngine.EP_NAME.point.registerExtension(engine, LoadingOrder.FIRST, testRootDisposable)
    engine.isApplicable = true
    val switched = CoverageEnabledConfiguration.getOrCreate(runConfig)

    Assertions.assertTrue(switched is SwitchableCoverageEnabledConfiguration)
    Assertions.assertSame(switched, CoverageEnabledConfiguration.getOrNull(runConfig))
    Assertions.assertSame(runConfig, switched.configuration)

    engine.isApplicable = false
    val switchedBack = CoverageEnabledConfiguration.getOrCreate(runConfig)

    Assertions.assertTrue(switchedBack is JavaCoverageEnabledConfiguration)
    Assertions.assertSame(switchedBack, CoverageEnabledConfiguration.getOrNull(runConfig))
  }

  private fun compileFixture(outputDir: Path) {
    val compiler = JavacUtil.getJavac()
    val sourceRoot = coverage.projectDir.resolve("src")
    val compilerOutput = ByteArrayOutputStream()
    val exitCode = compiler.run(
      null, compilerOutput, compilerOutput, "-g", "--release", "17", "-d", outputDir.toString(),
      sourceRoot.resolve("foo/CoverageApp.java").toString(),
      sourceRoot.resolve("foo/FooClass.java").toString(),
      sourceRoot.resolve("foo/bar/UncoveredClass.java").toString(),
    )
    Assertions.assertEquals(0, exitCode, compilerOutput.toString(Charsets.UTF_8))
  }

  private class TestCoverageRunner : CoverageRunner() {
    override fun getPresentableName() = "Test"

    override fun getId() = "test"

    override fun getDataFileExtension() = "test"

    override fun acceptsCoverageEngine(engine: CoverageEngine) = true
  }

  private class SwitchableCoverageEngine(private val runner: CoverageRunner) : CoverageEngine() {
    var isApplicable: Boolean = false

    override fun getPresentableText() = "Switchable"

    override fun isApplicableTo(conf: RunConfigurationBase<*>) = isApplicable

    override fun createCoverageEnabledConfiguration(conf: RunConfigurationBase<*>): CoverageEnabledConfiguration =
      SwitchableCoverageEnabledConfiguration(conf, runner)

    override fun createEmptyCoverageSuite(coverageRunner: CoverageRunner): CoverageSuite? = null

    override fun getCoverageAnnotator(project: Project): CoverageAnnotator = throw UnsupportedOperationException()
  }

  private class SwitchableCoverageEnabledConfiguration(conf: RunConfigurationBase<*>, runner: CoverageRunner) :
    CoverageEnabledConfiguration(conf, runner)
}
