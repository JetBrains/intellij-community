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
import com.intellij.coverage.analysis.PackageAnnotator
import com.intellij.coverage.analysis.PackageAnnotator.ClassCoverageInfo
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiPackage
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.toolWindow.ToolWindowHeadlessManagerImpl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Label
import org.objectweb.asm.Opcodes
import java.nio.file.Files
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

  @Test
  @Timeout(value = TIMEOUT_MS, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  fun `test class without declaration has a row in its package`() = runBlocking {
    // The Compose compiler generates such a class for the lambdas of a file.
    writeClassFile("foo/ComposableSingletons\$FooClassKt", "FooClass.java")
    CoverageViewManager.getInstance(project).stateBean.isShowOnlyModified = false
    val bundle = coverage.loadIJSuite()
    coverage.openSuiteAndWait(bundle)

    val structure = requireNotNull(JavaCoverageAnnotator.getInstance(project).structure)
    val treeStructure = CoverageViewTreeStructure(project, bundle)
    val packageNode = treeStructure.getChildElements(treeStructure.rootElement).filterIsInstance<JavaCoverageNode>()
      .single { it.qualifiedName == "foo" }
    val rows = treeStructure.getChildElements(packageNode).filterIsInstance<JavaCoverageNode>().associateBy { it.qualifiedName }
    Assertions.assertEquals(structure.getChildrenInfo("foo").map { it.id }.toSet(), rows.keys,
                            "Each class that the total of the package counts must have a row")

    val row = rows.getValue("foo.ComposableSingletons")
    val viewExtension = bundle.coverageEngine.createCoverageViewExtension(project, bundle)
    fun total(node: JavaCoverageNode, column: Int): Int =
      requireNotNull(viewExtension.getPercentage(column, node)).substringAfter('/').removeSuffix(")").toInt()
    for (column in 1..3) {
      Assertions.assertEquals(total(packageNode, column), rows.values.sumOf { total(it, column) },
                              "The total of the package in column $column must be the sum of its rows")
    }
    Assertions.assertEquals(listOf("0% (0/1)", "0% (0/1)", "0% (0/1)"), (1..3).map { viewExtension.getPercentage(it, row) })
    readAction {
      row.update()
      Assertions.assertEquals("ComposableSingletons", row.presentation.presentableText)
      Assertions.assertTrue(row.canNavigate())
      Assertions.assertEquals("FooClass.java", (row.value as PsiElement).containingFile.name)
      Assertions.assertEquals("foo", (viewExtension.getParentElement(row.value as PsiElement) as PsiPackage).qualifiedName)
    }
  }

  @Test
  fun `test classes without declaration of one source file have different rows`() {
    val sourceFile = requireNotNull(VirtualFileManager.getInstance().refreshAndFindFileByNioPath(
      coverage.projectDir.resolve("src/foo/FooClass.java")))
    val annotator = JavaCoverageAnnotator(project)
    val collector = JavaCoverageAnnotator.JavaCoverageInfoCollector(annotator)
    for (className in listOf("foo.FooClass", "foo.First", "foo.Second")) {
      collector.addClass(className, ClassCoverageInfo().apply { totalClassCount = 1 }, sourceFile)
    }
    val bundle = coverage.loadIJSuite()
    val structure = CoverageClassStructure(project, annotator, bundle)
    try {
      Assertions.assertInstanceOf(PsiClass::class.java, structure.getPsiElement("foo.FooClass"))
      val nodes = listOf("foo.First", "foo.Second").map { className ->
        val element = structure.getPsiElement(className)
        Assertions.assertNotNull(element, "$className has coverage and a source file, so it must have an element")
        JavaCoverageNode(project, element!!, bundle, className)
      }
      Assertions.assertEquals(listOf("foo.First", "foo.Second"), nodes.map { it.qualifiedName })
      // the tree model identifies a row by the equality of its node
      Assertions.assertNotEquals(nodes[0], nodes[1])
      Assertions.assertEquals(nodes[0], JavaCoverageNode(project, structure.getPsiElement("foo.First")!!, bundle, "foo.First"))
      // the view sorts a class without declaration as a class
      val declared = JavaCoverageNode(project, structure.getPsiElement("foo.FooClass")!!, bundle, "foo.FooClass")
      Assertions.assertEquals(declared.weight, nodes[0].weight)
    }
    finally {
      Disposer.dispose(structure)
    }
  }

  @Test
  @Timeout(value = TIMEOUT_MS, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  fun `test class without lines does not change the totals of its row`() = runBlocking {
    // The Kotlin compiler generates such a class for a lambda of an inline function.
    // The SMAP of the class maps all its lines to the class of the function.
    val smap = "SMAP\nLibrary.kt\nKotlin\n*S Kotlin\n*F\n+ 1 Library.kt\nlib/LibraryKt\n*L\n1#1,10:1\n*E\n"
    writeClassFile("foo/FooClass\$inlined\$1", "Library.kt", smap)
    CoverageViewManager.getInstance(project).stateBean.isShowOnlyModified = false
    val bundle = coverage.loadIJSuite()
    coverage.openSuiteAndWait(bundle)

    val treeStructure = CoverageViewTreeStructure(project, bundle)
    val packageNode = treeStructure.getChildElements(treeStructure.rootElement).filterIsInstance<JavaCoverageNode>()
      .single { it.qualifiedName == "foo" }
    val row = treeStructure.getChildElements(packageNode).filterIsInstance<JavaCoverageNode>()
      .single { it.qualifiedName == "foo.FooClass" }
    val viewExtension = bundle.coverageEngine.createCoverageViewExtension(project, bundle)
    val classInfo = PackageAnnotator.getSummaryInfo(bundle.coverageData?.getClassData("foo.FooClass"))
    Assertions.assertEquals(JavaCoverageAnnotator.getClassCoveredPercentage(classInfo), viewExtension.getPercentage(1, row))
    Assertions.assertEquals(JavaCoverageAnnotator.getMethodCoveredPercentage(classInfo), viewExtension.getPercentage(2, row))
  }

  /**
   * Writes a class with one method to the production output of the project. The class names [sourceFileName] as its source file.
   */
  private fun writeClassFile(internalName: String, sourceFileName: String, smap: String? = null) {
    val writer = ClassWriter(0)
    writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, internalName, null, "java/lang/Object", null)
    writer.visitSource(sourceFileName, smap)
    val method = writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "run", "()V", null, null)
    method.visitCode()
    val start = Label()
    method.visitLabel(start)
    method.visitLineNumber(1, start)
    method.visitInsn(Opcodes.RETURN)
    method.visitMaxs(0, 0)
    method.visitEnd()
    writer.visitEnd()
    Files.write(coverage.projectDir.resolve("out/production/simple/$internalName.class"), writer.toByteArray())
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
