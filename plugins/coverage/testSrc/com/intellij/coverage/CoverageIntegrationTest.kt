// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.coverage

import com.intellij.codeEditor.printing.ExportToHTMLSettings
import com.intellij.coverage.CoverageIntegrationFixture.Companion.DEFAULT_FILTER
import com.intellij.coverage.CoverageIntegrationFixture.Companion.SIMPLE_JACOCO_REPORT_PATH
import com.intellij.coverage.analysis.AnalysisUtils
import com.intellij.coverage.analysis.CoverageInfoCollector
import com.intellij.coverage.analysis.CoverageSourceResolver
import com.intellij.coverage.analysis.JavaCoverageAnnotator
import com.intellij.coverage.analysis.JavaCoverageSummaryBuilder
import com.intellij.coverage.analysis.PackageEntry
import com.intellij.coverage.analysis.PackageAnnotator
import com.intellij.coverage.analysis.PackageAnnotator.ClassCoverageInfo
import com.intellij.coverage.analysis.PackageAnnotator.PackageCoverageInfo
import com.intellij.coverage.analysis.PackageAnnotator.SummaryCoverageInfo
import com.intellij.coverage.analysis.collectOutputRoots
import com.intellij.coverage.xml.XMLReportAnnotator
import com.intellij.idea.ExcludeFromTestDiscovery
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.CompilerModuleExtension
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.rt.coverage.data.LineCoverage
import com.intellij.rt.coverage.data.LineData
import com.intellij.rt.coverage.data.ProjectData
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.concurrency.ThreadingAssertions
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

@TestApplication
@ExcludeFromTestDiscovery
class CoverageIntegrationTest {
  companion object {
    private val projectFixture = coverageProjectFixture()
  }

  private val coverage by coverageIntegrationFixture(projectFixture)
  private val project get() = projectFixture.get()

  @Test
  fun `test ij statistics`(): Unit = runBlocking { actualAnnotatorTest(coverage.loadIJSuite()) }

  @Test
  fun `test jacoco statistics`(): Unit = runBlocking { actualAnnotatorTest(coverage.loadJaCoCoSuite()) }

  @Test
  fun `test xml statistics`(): Unit = runBlocking { actualAnnotatorTest(coverage.loadXMLSuite()) }

  @Test
  fun testIJSuite() = assertHits(coverage.loadIJSuite())

  @Test
  fun testXMLSuite() {
    val bundle = coverage.loadXMLSuite()
    val consumer = PackageAnnotationConsumer()
    XMLReportAnnotator.getInstance(project).annotate(bundle, coverage.manager, consumer)
    assertEquals(FULL_REPORT, consumer.collectInfo())
    assertEquals(3, consumer.myDirectoryCoverage.size)
    assertEquals(3, consumer.myClassSourceFiles.size)
  }

  @Test
  fun testSingleClassFilter() {
    assertSingleClassFilter(coverage.loadIJSuite(arrayOf("foo.bar.BarClass")), 1)
  }

  @Test
  fun testJaCoCoSingleClassFilter() {
    assertSingleClassFilter(coverage.loadJaCoCoSuite(arrayOf("foo.bar.BarClass")), 3)
  }

  @Test
  fun `test output roots group class filters by package`() = runBlocking {
    val module = ModuleManager.getInstance(project).findModuleByName("simple") ?: error("Module 'simple' is not found")
    val bundle = coverage.loadIJSuite(arrayOf("foo.FooClass", "foo.bar.BarClass", "foo.bar.UncoveredClass"))

    val requests = collectOutputRoots(bundle, project)

    assertTrue(requests.isNotEmpty())
    assertTrue(requests.all { it.module == module })
    val expectedPackages = listOf(
      PackageEntry("foo", listOf("FooClass")),
      PackageEntry("foo.bar", listOf("BarClass", "UncoveredClass")),
    )
    assertTrue(requests.all { it.packages == expectedPackages })
  }

  @Test
  fun `test output roots remove packages covered by parent package`() = runBlocking {
    val parentSuite = coverage.loadIJSuite(arrayOf("foo.*")).suites[0]
    val childSuite = coverage.loadIJSuite(arrayOf("foo.bar.*")).suites[0]

    val requests = collectOutputRoots(CoverageSuitesBundle(arrayOf(parentSuite, childSuite)), project)

    assertTrue(requests.isNotEmpty())
    assertTrue(requests.all { it.packages == listOf(PackageEntry("foo", null)) })
  }

  @Test
  fun `test output roots include class filters outside package filters`() = runBlocking {
    val packageSuite = coverage.loadIJSuite(arrayOf("foo.bar.*")).suites[0]
    val classSuite = coverage.loadIJSuite(arrayOf("foo.FooClass")).suites[0]

    val requests = collectOutputRoots(CoverageSuitesBundle(arrayOf(packageSuite, classSuite)), project)

    val expectedPackages = listOf(
      PackageEntry("foo.bar", null),
      PackageEntry("foo", listOf("FooClass")),
    )
    assertTrue(requests.isNotEmpty())
    assertTrue(requests.all { it.packages == expectedPackages })
  }

  private fun assertSingleClassFilter(bundle: CoverageSuitesBundle, expectedDirectoryCount: Int) = runBlocking {
    val projectData = bundle.coverageData!!
    projectData.getClassData("foo.bar.BarClass")!!

    val consumer = PackageAnnotationConsumer()
    JavaCoverageSummaryBuilder.build(bundle, project, consumer)
    assertEquals("""
      Classes: 
      foo.bar.BarClass: TC=1 CC=1 TM=4 CM=2 TL=4 CL=2 TB=0 CB=0 
      Packages: 
      : TC=1 CC=1 TM=4 CM=2 TL=4 CL=2 TB=0 CB=0 
      foo: TC=1 CC=1 TM=4 CM=2 TL=4 CL=2 TB=0 CB=0 
      foo.bar: TC=1 CC=1 TM=4 CM=2 TL=4 CL=2 TB=0 CB=0 
      Flatten packages: 
      foo.bar: TC=1 CC=1 TM=4 CM=2 TL=4 CL=2 TB=0 CB=0 
      
    """.trimIndent(), consumer.collectInfo())
    assertEquals(expectedDirectoryCount, consumer.myDirectoryCoverage.size)
    assertEquals("BarClass.java", consumer.myClassSourceFiles["foo.bar.BarClass"]?.name)
  }

  @Test
  fun testJaCoCoProjectData() {
    val bundle = coverage.loadJaCoCoSuite()
    val classData = bundle.coverageData!!.getClassData("foo.FooClass")
    assertEquals("FooClass.java", classData.source)
    // getStatus() never returns full coverage; it can only distinguish between none and partial
    assertEquals(LineCoverage.PARTIAL.toInt(), classData.getStatus("method1()I"))
  }

  @Test
  fun `test jacoco loads the requested report file`() {
    val reportFile = Path.of(SIMPLE_JACOCO_REPORT_PATH)
    val missingStoredReport = Path.of("$SIMPLE_JACOCO_REPORT_PATH.missing")
    assertFalse(Files.exists(missingStoredReport))

    val runner = JaCoCoCoverageRunner()
    val engine = CoverageEngine.EP_NAME.findExtensionOrFail(JavaCoverageEngine::class.java)
    val suite = JavaCoverageSuite(
      "suite with a missing stored report",
      DefaultCoverageFileProvider(missingStoredReport),
      DEFAULT_FILTER,
      null,
      -1,
      false,
      true,
      true,
      runner,
      engine,
      project,
    )

    val result = runner.loadCoverageData(reportFile, suite, DummyCoverageLoadErrorReporter())

    assertTrue(result is SuccessCoverageLoadingResult)
    assertNotNull(result.projectData?.getClassData("foo.FooClass"))
  }

  @Test
  fun testJaCoCo() = assertHits(coverage.loadJaCoCoSuite())

  @Test
  fun `test ij coverage reads classes from jar output roots`() = assertHitsWithJarOutputRoots { coverage.loadIJSuite() }

  @Test
  fun `test ij coverage reads classes from jar filesystem roots`() = assertHitsWithJarFileSystemRoots { coverage.loadIJSuite() }

  @Test
  fun `test jacoco reads classes from jar output roots`() = assertHitsWithJarOutputRoots { coverage.loadJaCoCoSuite() }

  @Test
  fun `test jacoco reads classes from jar filesystem roots`() = assertHitsWithJarFileSystemRoots { coverage.loadJaCoCoSuite() }

  @Test
  fun `test corresponding output paths use jar filesystem roots`() = withJarFileSystemOutputRoot { module ->
    val sourceFile = runBlocking {
      readAction {
        JavaPsiFacade.getInstance(project).findClass("foo.FooClass", GlobalSearchScope.projectScope(project))!!.containingFile
      }
    }
    val engine = CoverageEngine.EP_NAME.findExtensionOrFail(JavaCoverageEngine::class.java)

    val outputPaths = engine.getCorrespondingOutputPaths(sourceFile, module, coverage.loadIJSuite())

    assertTrue(outputPaths.any { it.fileName.toString() == "FooClass.class" })
  }

  @Test
  fun testJaCoCoWithoutUnloaded() = runBlocking {
    val bundle = coverage.loadJaCoCoSuite()
    val consumer = PackageAnnotationConsumer()
    JavaCoverageSummaryBuilder.build(bundle, project, consumer)
    assertEquals(FULL_REPORT, consumer.collectInfo())
    assertEquals(3, consumer.myDirectoryCoverage.size)
  }

  @Test
  fun `test source lookup uses file name before class lookup`() = runBlocking {
    val module = ModuleManager.getInstance(project).findModuleByName("simple") ?: error("Module 'simple' is not found")
    val bundle = coverage.loadIJSuite()
    val searchScope = GlobalSearchScope.moduleScope(module).intersectWith(bundle.getSearchScope(project))
    val sourceFile = CoverageSourceResolver.findFile(project, searchScope, "foo.MissingClass", "FooClass.java")
    assertEquals("FooClass.java", sourceFile?.name)
  }

  @Test
  fun `test project data source lookup uses class data file name`() = runBlocking {
    val bundle = coverage.loadJaCoCoSuite()
    val classData = bundle.coverageData!!.getOrCreateClassData("foo.MissingClass")
    val lineData = LineData(1, "missing()V")
    lineData.setStatus(LineCoverage.FULL)
    lineData.setHits(1)
    lineData.fillArrays()
    classData.setSource("FooClass.java")
    classData.registerMethodSignature(lineData)
    classData.setLines(arrayOf(lineData))

    val consumer = PackageAnnotationConsumer()
    JavaCoverageSummaryBuilder.build(bundle, project, consumer)

    assertEquals("FooClass.java", consumer.myClassSourceFiles["foo.MissingClass"]?.name)
  }

  @Test
  fun `test source file name is read from class file`() {
    val module = ModuleManager.getInstance(project).findModuleByName("simple") ?: error("Module 'simple' is not found")
    val outputUrl = CompilerModuleExtension.getInstance(module)?.compilerOutputUrl ?: error("Module output URL is not configured")
    val classFile = Path.of(VfsUtilCore.urlToPath(outputUrl)).resolve("foo/FooClass.class")
    val annotator = PackageAnnotator(ProjectData())
    val sourceFileName = annotator.getSourceFileName("foo.FooClass") { AnalysisUtils.loadClassBytes(classFile) }
    assertEquals("FooClass.java", sourceFileName)
  }

  @Test
  fun testMergeIjWithJaCoCo() {
    val ijSuite = coverage.loadIJSuite().suites[0]
    val jacocoSuite = coverage.loadJaCoCoSuite().suites[0]

    val bundle = CoverageSuitesBundle(arrayOf(ijSuite, jacocoSuite))
    // When reading Jacoco report, we cannot distinguish jump and switches, so all branches are stored as switches.
    // While in IJ coverage we store jumps and switches separately.
    // Because of this, we cannot implement stable merge of IJ and jacoco reports
    assertHits(bundle, ignoreBranches = true)
  }

  @Test
  fun testHTMLReport() {
    assertHTMLReportGenerated(coverage.loadIJSuite(), IDEACoverageRunner())
  }

  @Test
  fun testJaCoCoHTMLReport() {
    assertHTMLReportGenerated(coverage.loadJaCoCoSuite(), JaCoCoCoverageRunner())
  }

  @Test
  fun `test combined JaCoCo HTML report`() {
    val fooSuite = coverage.loadJaCoCoSuite(arrayOf("foo.FooClass")).suites.single()
    val barSuite = coverage.loadJaCoCoSuite(arrayOf("foo.bar.BarClass")).suites.single()
    val bundle = CoverageSuitesBundle(arrayOf(fooSuite, barSuite))

    assertHTMLReportGenerated(bundle, JaCoCoCoverageRunner(), listOf("FooClass", "BarClass"))
  }

  private fun assertHTMLReportGenerated(
    bundle: CoverageSuitesBundle,
    runner: JavaCoverageRunner,
    expectedClassNames: List<String> = listOf("FooClass"),
  ) {
    val settings = ExportToHTMLSettings.getInstance(project)
    val originalOutputDirectory = settings.OUTPUT_DIRECTORY
    val htmlDir = Files.createTempDirectory("html").toFile()
    try {
      settings.OUTPUT_DIRECTORY = htmlDir.absolutePath
      runner.generateReport(bundle, project)
      assertTrue(htmlDir.exists())
      assertTrue(File(htmlDir, "index.html").exists())
      for (className in expectedClassNames) {
        assertTrue(
          htmlDir.walkTopDown().filter { it.isFile }.any { it.readText().contains(className) },
          "Class $className is missing from the report",
        )
      }
    }
    finally {
      settings.OUTPUT_DIRECTORY = originalOutputDirectory
      htmlDir.deleteRecursively()
    }
  }

  @Test
  @Timeout(value = 30_000, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  fun `test sub coverage`(): Unit = timeoutRunBlocking {
    ThreadingAssertions.assertBackgroundThread()

    val suite = coverage.loadIJSuite()
    coverage.openSuiteAndWait(suite)

    coverage.waitSuiteProcessing {
      coverage.manager.selectSubCoverage(suite, listOf("foo.bar.BarTest,testMethod3"))
    }
    run {
      val consumer = PackageAnnotationConsumer()
      JavaCoverageSummaryBuilder.build(suite, project, consumer)
      assertEquals("""
        Classes: 
        foo.FooClass: TC=1 CC=0 TM=3 CM=0 TL=3 CL=0 TB=2 CB=0 
        foo.bar.BarClass: TC=1 CC=1 TM=4 CM=2 TL=4 CL=2 TB=0 CB=0 
        foo.bar.UncoveredClass: TC=1 CC=0 TM=5 CM=0 TL=5 CL=0 TB=0 CB=0 
        Packages: 
        : TC=3 CC=1 TM=12 CM=2 TL=12 CL=2 TB=2 CB=0 
        foo: TC=3 CC=1 TM=12 CM=2 TL=12 CL=2 TB=2 CB=0 
        foo.bar: TC=2 CC=1 TM=9 CM=2 TL=9 CL=2 TB=0 CB=0 
        Flatten packages: 
        foo: TC=1 CC=0 TM=3 CM=0 TL=3 CL=0 TB=2 CB=0 
        foo.bar: TC=2 CC=1 TM=9 CM=2 TL=9 CL=2 TB=0 CB=0 

      """.trimIndent(), consumer.collectInfo())
      assertEquals(2, consumer.myDirectoryCoverage.size)
    }

    val fooTestSummary = """
        Classes: 
        foo.FooClass: TC=1 CC=1 TM=3 CM=2 TL=3 CL=2 TB=2 CB=0 
        foo.bar.BarClass: TC=1 CC=0 TM=4 CM=0 TL=4 CL=0 TB=0 CB=0 
        foo.bar.UncoveredClass: TC=1 CC=0 TM=5 CM=0 TL=5 CL=0 TB=0 CB=0 
        Packages: 
        : TC=3 CC=1 TM=12 CM=2 TL=12 CL=2 TB=2 CB=0 
        foo: TC=3 CC=1 TM=12 CM=2 TL=12 CL=2 TB=2 CB=0 
        foo.bar: TC=2 CC=0 TM=9 CM=0 TL=9 CL=0 TB=0 CB=0 
        Flatten packages: 
        foo: TC=1 CC=1 TM=3 CM=2 TL=3 CL=2 TB=2 CB=0 
        foo.bar: TC=2 CC=0 TM=9 CM=0 TL=9 CL=0 TB=0 CB=0 

      """.trimIndent()
    coverage.waitSuiteProcessing {
      coverage.manager.selectSubCoverage(suite, listOf("foo.FooTest,testMethod1"))
    }
    run {
      val consumer = PackageAnnotationConsumer()
      JavaCoverageSummaryBuilder.build(suite, project, consumer)
      assertEquals(fooTestSummary, consumer.collectInfo())
      assertEquals(2, consumer.myDirectoryCoverage.size)
    }

    coverage.waitSuiteProcessing {
      coverage.manager.selectSubCoverage(suite, listOf("foo.FooTest,testMethod2"))
    }
    run {
      val consumer = PackageAnnotationConsumer()
      JavaCoverageSummaryBuilder.build(suite, project, consumer)
      assertEquals(fooTestSummary, consumer.collectInfo())
      assertEquals(2, consumer.myDirectoryCoverage.size)
    }

    assertTrue(coverage.manager.isSubCoverageActive)
    runSuiteActionOnEdtAndWait(suite) {
      coverage.manager.restoreMergedCoverage(suite)
    }
    assertFalse(coverage.manager.isSubCoverageActive)
    assertHits(suite)
    coverage.closeSuite(suite)
  }

  @Test
  fun `test restoreCoverageData method causes reload`() {
    val bundle = coverage.loadIJSuite()
    val suite = bundle.suites[0] as BaseCoverageSuite
    assertNull(suite.coverageData)
    assertNotNull(suite.getCoverageData(null))
    assertNotNull(suite.coverageData)

    suite.restoreCoverageData()
    assertNotNull(suite.coverageData)
  }

  @Test
  @Timeout(value = 30_000, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  fun `test jacoco suite replacement on EDT`(): Unit = timeoutRunBlocking {
    val original = coverage.loadJaCoCoSuite()
    coverage.openSuiteAndWait(original)
    val replacement = coverage.loadJaCoCoSuite()

    chooseSuiteOnEdtAndWait(replacement)

    assertSame(replacement, coverage.manager.currentSuitesBundle)
    assertHits(replacement)
    coverage.closeSuite(replacement)
  }

  @Test
  @Timeout(value = 30_000, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  fun `test suite replacement resets coverage per test`(): Unit = timeoutRunBlocking {
    val original = coverage.loadIJSuite()
    coverage.openSuiteAndWait(original)
    coverage.waitSuiteProcessing {
      coverage.manager.selectSubCoverage(original, listOf("foo.bar.BarTest,testMethod3"))
    }
    assertTrue(coverage.manager.isSubCoverageActive)
    val replacement = coverage.loadJaCoCoSuite()

    chooseSuiteOnEdtAndWait(replacement)

    assertFalse(coverage.manager.isSubCoverageActive)
    assertHits(replacement)
    coverage.closeSuite(replacement)
  }

  private suspend fun chooseSuiteOnEdtAndWait(suite: CoverageSuitesBundle) {
    runSuiteActionOnEdtAndWait(suite) {
      coverage.manager.chooseSuitesBundle(suite)
    }
  }

  private suspend fun runSuiteActionOnEdtAndWait(suite: CoverageSuitesBundle, action: () -> Unit) {
    val completion = CompletableDeferred<Unit>()
    val disposable = Disposer.newDisposable()
    try {
      coverage.manager.addSuiteListener(object : CoverageSuiteListener {
        override fun coverageDataCalculated(bundle: CoverageSuitesBundle) {
          if (bundle === suite) completion.complete(Unit)
        }

        override fun coverageDataCalculationFailed(bundle: CoverageSuitesBundle) {
          if (bundle === suite) completion.completeExceptionally(AssertionError("Coverage calculation failed"))
        }
      }, disposable)
      withContext(Dispatchers.EDT) {
        action()
      }
      completion.await()
      coverage.awaitGutterAnnotations()
    }
    finally {
      Disposer.dispose(disposable)
    }
  }

  @Test
  fun `test xml and ij suites are independent`(): Unit = runBlocking {
    val xmlSuite = coverage.loadXMLSuite()
    val ijSuite = coverage.loadIJSuite()

    assertAnnotator(xmlSuite, false)
    assertAnnotator(ijSuite, false)

    coverage.openSuiteAndWait(xmlSuite)
    assertAnnotator(xmlSuite, true)
    assertAnnotator(ijSuite, false)

    coverage.openSuiteAndWait(ijSuite)
    assertAnnotator(xmlSuite, true)
    assertAnnotator(ijSuite, true)

    coverage.closeSuite(ijSuite)
    assertAnnotator(xmlSuite, true)
    assertAnnotator(ijSuite, false)

    coverage.closeSuite(xmlSuite)
    assertAnnotator(xmlSuite, false)
    assertAnnotator(ijSuite, false)
  }

  private suspend fun actualAnnotatorTest(bundle: CoverageSuitesBundle) {
    coverage.openSuiteAndWait(bundle)
    assertAnnotator(bundle, true)
    coverage.closeSuite(bundle)
  }

  private suspend fun assertAnnotator(bundle: CoverageSuitesBundle, loaded: Boolean) {
    val annotator = bundle.getAnnotator(project)
    val classes = listOf("foo.FooClass", "foo.bar.UncoveredClass", "foo.bar.BarClass")
    for (clazz in classes) {
      readAction {
        val psiClass = JavaPsiFacade.getInstance(project).findClass(clazz, GlobalSearchScope.projectScope(project))
        val psiDir = psiClass!!.containingFile!!.containingDirectory
        val info = annotator.getDirCoverageInformationString(psiDir, bundle, coverage.manager)
        assertEquals(loaded, info != null)
        assertEquals(loaded, (annotator as JavaCoverageAnnotator).getClassSourceFile(clazz) != null)
      }
    }
  }

  private fun assertHits(suite: CoverageSuitesBundle, ignoreBranches: Boolean = false) = runBlocking {
    val annotator = TestJavaCoverageAnnotator(project)
    annotator.collectSummaryInfo(suite)
    val expected = if (ignoreBranches) FULL_REPORT_WITHOUT_BRANCHES else FULL_REPORT
    assertEquals(expected, annotator.collectInfo(ignoreBranches))
  }

  private fun assertHitsWithJarOutputRoots(loadSuite: () -> CoverageSuitesBundle) {
    val module = ModuleManager.getInstance(project).findModuleByName("simple") ?: error("Module 'simple' is not found")
    val originalOutputUrl = CompilerModuleExtension.getInstance(module)?.compilerOutputUrl ?: error("Module output URL is not configured")
    val originalOutputPath = Path.of(VfsUtilCore.urlToPath(originalOutputUrl))
    val jarOutput = Files.createTempFile("coverage-output", ".jar")
    try {
      createJarFromDirectory(originalOutputPath, jarOutput)
      PsiTestUtil.setCompilerOutputPath(module, VfsUtilCore.pathToUrl(jarOutput.toString()), false)
      assertHits(loadSuite())
    }
    finally {
      PsiTestUtil.setCompilerOutputPath(module, originalOutputUrl, false)
      Files.deleteIfExists(jarOutput)
    }
  }

  private fun assertHitsWithJarFileSystemRoots(loadSuite: () -> CoverageSuitesBundle) {
    withJarFileSystemOutputRoot { assertHits(loadSuite()) }
  }

  private fun withJarFileSystemOutputRoot(action: (Module) -> Unit) {
    val module = ModuleManager.getInstance(project).findModuleByName("simple") ?: error("Module 'simple' is not found")
    val originalOutputUrl = CompilerModuleExtension.getInstance(module)?.compilerOutputUrl ?: error("Module output URL is not configured")
    val originalOutputPath = Path.of(VfsUtilCore.urlToPath(originalOutputUrl))
    val jarOutput = Files.createTempFile("coverage-output", ".jar")
    try {
      createJarFromDirectory(originalOutputPath, jarOutput)
      val jarRootUrl = "jar://" + jarOutput.toString().replace('\\', '/') + "!/"
      PsiTestUtil.setCompilerOutputPath(module, jarRootUrl, false)
      action(module)
    }
    finally {
      PsiTestUtil.setCompilerOutputPath(module, originalOutputUrl, false)
      Files.deleteIfExists(jarOutput)
    }
  }


  private fun createJarFromDirectory(sourceDir: Path, targetJar: Path) {
    JarOutputStream(Files.newOutputStream(targetJar)).use { output ->
      Files.walk(sourceDir).use { paths ->
        paths
          .filter { Files.isRegularFile(it) }
          .forEach { file ->
            val relativePath = sourceDir.relativize(file).toString().replace('\\', '/')
            output.putNextEntry(JarEntry(relativePath))
            Files.copy(file, output)
            output.closeEntry()
          }
      }
    }
  }

}

private class TestJavaCoverageAnnotator(project: Project) : JavaCoverageAnnotator(project) {
  suspend fun collectSummaryInfo(suite: CoverageSuitesBundle) {
    val collector = JavaCoverageInfoCollector(this)
    JavaCoverageSummaryBuilder.build(suite, project, collector)
  }

  fun collectInfo(ignoreBranches: Boolean = false) = buildString {
    fun Map<String, SummaryCoverageInfo>.collectInfo() = toSortedMap().forEach { (fqn, summary) ->
      appendLine("$fqn: ${summary.collectToString(ignoreBranches)}")
    }

    appendLine("Classes: ")
    classesCoverage.collectInfo()
    appendLine("Packages: ")
    collectPackages(false, listOf("", "foo", "foo.bar"), ignoreBranches)
    appendLine("Flatten packages: ")
    collectPackages(true, listOf("foo", "foo.bar"), ignoreBranches)
  }

  private fun StringBuilder.collectPackages(flattenPackages: Boolean, packageNames: List<String>, ignoreBranches: Boolean) {
    for (packageName in packageNames) {
      val info = getPackageCoverageInfo(packageName, flattenPackages) ?: continue
      appendLine("$packageName: ${info.collectToString(ignoreBranches)}")
    }
  }
}

private class PackageAnnotationConsumer : CoverageInfoCollector {
  val myDirectoryCoverage: MutableMap<VirtualFile, PackageCoverageInfo> = HashMap()
  val myPackageCoverage: MutableMap<String, PackageCoverageInfo> = HashMap()
  val myFlatPackageCoverage: MutableMap<String, PackageCoverageInfo> = HashMap()
  val myClassCoverageInfo: MutableMap<String, ClassCoverageInfo> = ConcurrentHashMap()
  val myClassSourceFiles: MutableMap<String, VirtualFile> = ConcurrentHashMap()

  override fun addSourceDirectory(virtualFile: VirtualFile, packageCoverageInfo: PackageCoverageInfo) {
    myDirectoryCoverage[virtualFile] = packageCoverageInfo
  }

  override fun addPackage(packageQualifiedName: String, packageCoverageInfo: PackageCoverageInfo, flatten: Boolean) {
    (if (flatten) myFlatPackageCoverage else myPackageCoverage)[packageQualifiedName] = packageCoverageInfo
  }

  override fun addClass(classQualifiedName: String, classCoverageInfo: ClassCoverageInfo, sourceFile: VirtualFile?) {
    myClassCoverageInfo[classQualifiedName] = classCoverageInfo
    if (sourceFile != null) {
      myClassSourceFiles[classQualifiedName] = sourceFile
    }
  }

  fun collectInfo(ignoreBranches: Boolean = false) = buildString {
    fun Map<String, SummaryCoverageInfo>.collectInfo() = toSortedMap().forEach { (fqn, summary) ->
      appendLine("$fqn: ${summary.collectToString(ignoreBranches)}")
    }

    appendLine("Classes: ")
    myClassCoverageInfo.collectInfo()
    appendLine("Packages: ")
    myPackageCoverage.collectInfo()
    appendLine("Flatten packages: ")
    myFlatPackageCoverage.collectInfo()
  }
}

private fun SummaryCoverageInfo.collectToString(ignoreBranches: Boolean) = buildString {
  append("TC=$totalClassCount ")
  append("CC=$coveredClassCount ")
  append("TM=$totalMethodCount ")
  append("CM=$coveredMethodCount ")
  append("TL=$totalLineCount ")
  append("CL=${getCoveredLineCount()} ")
  if (!ignoreBranches) {
    append("TB=$totalBranchCount ")
    append("CB=$coveredBranchCount ")
  }
}

private val FULL_REPORT_WITHOUT_BRANCHES = """
  Classes: 
  foo.FooClass: TC=1 CC=1 TM=3 CM=3 TL=3 CL=3 
  foo.bar.BarClass: TC=1 CC=1 TM=4 CM=2 TL=4 CL=2 
  foo.bar.UncoveredClass: TC=1 CC=0 TM=5 CM=0 TL=5 CL=0 
  Packages: 
  : TC=3 CC=2 TM=12 CM=5 TL=12 CL=5 
  foo: TC=3 CC=2 TM=12 CM=5 TL=12 CL=5 
  foo.bar: TC=2 CC=1 TM=9 CM=2 TL=9 CL=2 
  Flatten packages: 
  foo: TC=1 CC=1 TM=3 CM=3 TL=3 CL=3 
  foo.bar: TC=2 CC=1 TM=9 CM=2 TL=9 CL=2 

""".trimIndent()

private val FULL_REPORT = """
  Classes: 
  foo.FooClass: TC=1 CC=1 TM=3 CM=3 TL=3 CL=3 TB=2 CB=1 
  foo.bar.BarClass: TC=1 CC=1 TM=4 CM=2 TL=4 CL=2 TB=0 CB=0 
  foo.bar.UncoveredClass: TC=1 CC=0 TM=5 CM=0 TL=5 CL=0 TB=0 CB=0 
  Packages: 
  : TC=3 CC=2 TM=12 CM=5 TL=12 CL=5 TB=2 CB=1 
  foo: TC=3 CC=2 TM=12 CM=5 TL=12 CL=5 TB=2 CB=1 
  foo.bar: TC=2 CC=1 TM=9 CM=2 TL=9 CL=2 TB=0 CB=0 
  Flatten packages: 
  foo: TC=1 CC=1 TM=3 CM=3 TL=3 CL=3 TB=2 CB=1 
  foo.bar: TC=2 CC=1 TM=9 CM=2 TL=9 CL=2 TB=0 CB=0 

""".trimIndent()
