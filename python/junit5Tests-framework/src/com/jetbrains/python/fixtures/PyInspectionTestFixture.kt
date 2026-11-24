// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("PyInspectionTestFixtures")

package com.jetbrains.python.fixtures

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ex.InspectionProfileImpl
import com.intellij.openapi.module.Module
import com.intellij.psi.PsiFile
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.jetbrains.python.PythonFileType
import com.jetbrains.python.PythonTestUtil
import com.jetbrains.python.inspections.PyInspection
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import java.util.function.Consumer

/**
 * Creates a [PyInspectionTestFixture] on the module of [moduleFixture], which comes from [pyTestModuleFixture].
 *
 * - [inspectionClass] is the inspection under test.
 * - [additionalInspectionClasses] are the other inspections that the checks enable.
 * - [lowerCaseTestFile] starts the test file name with a lower-case letter.
 * - [testCaseDirectory] is the directory of the test data, relative to [testDataPath]. The default is
 *   `inspections/<inspection class name>/`.
 * - [testFileExtension] is the extension of the test file, for example `.pyi`.
 * - [checkProjectFilesNotParsed] lets the multi-file checks assert that no other project file is parsed.
 * - [configureInspection] replaces [PyInspectionTestFixture.configureInspection]. It can call
 *   [PyInspectionTestFixture.enableInspectionsAndCheckHighlighting] for the default behavior.
 *
 * Declare it as an instance property, so that each test gets its own fixture.
 */
@JvmOverloads
@TestOnly
fun pyInspectionFixture(
  moduleFixture: TestFixture<Module>,
  inspectionClass: Class<out PyInspection>,
  additionalInspectionClasses: List<Class<out LocalInspectionTool>> = emptyList(),
  lowerCaseTestFile: Boolean = true,
  testCaseDirectory: String = "inspections/" + inspectionClass.simpleName + "/",
  testDataPath: String = PythonTestUtil.getTestDataPath(),
  testFileExtension: String = ".py",
  checkProjectFilesNotParsed: Boolean = true,
  configureInspection: Consumer<PyInspectionTestFixture>? = null,
): TestFixture<PyInspectionTestFixture> = pyTestFixture("pyInspectionFixture", moduleFixture, testDataPath) { fixture, testMethodName ->
  PyInspectionTestFixture(fixture, testMethodName, inspectionClass, additionalInspectionClasses, lowerCaseTestFile, testCaseDirectory,
                          testFileExtension, checkProjectFilesNotParsed, configureInspection)
}

/**
 * The inspection test helpers on a [PyTestFixture]. Create it with [pyInspectionFixture].
 *
 * The fixture sets `InspectionProfileImpl.INIT_INSPECTIONS` for the test. Each check reports the
 * warnings and the weak warnings, and no information.
 */
@TestOnly
class PyInspectionTestFixture internal constructor(
  fixture: CodeInsightTestFixture,
  testMethodName: String,
  val inspectionClass: Class<out PyInspection>,
  private val additionalInspectionClasses: List<Class<out LocalInspectionTool>>,
  private val lowerCaseTestFile: Boolean,
  /** The directory of the test data of the inspection, relative to the test data path. */
  val testCaseDirectory: String,
  private val testFileExtension: String = ".py",
  private val checkProjectFilesNotParsed: Boolean = true,
  private val configureInspection: Consumer<PyInspectionTestFixture>? = null,
) : PyTestFixture(fixture, testMethodName) {

  val allInspectionClasses: List<Class<out LocalInspectionTool>>
    get() = listOf(inspectionClass) + additionalInspectionClasses

  override fun setUp() {
    InspectionProfileImpl.INIT_INSPECTIONS = true
  }

  override fun tearDown() {
    InspectionProfileImpl.INIT_INSPECTIONS = false
  }

  /** Configures the test file of the test, and checks the highlighting of the inspections. */
  fun doTest() {
    val currentFile = fixture.configureByFile(getTestFilePath())
    configureInspection()
    assertSdkRootsNotParsed(currentFile)
  }

  fun doTestByText(text: String) {
    val currentFile = fixture.configureByText(PythonFileType.INSTANCE, text)
    configureInspection()
    assertSdkRootsNotParsed(currentFile)
  }

  fun doMultiFileTestByText(text: String) {
    val currentFile = fixture.configureByText("a.py", text)
    doMultiFileTestImpl(currentFile, null)
  }

  /** Copies the test directory of the test, and checks the highlighting of its file [filename]. */
  @JvmOverloads
  fun doMultiFileTest(filename: String = "a.py") {
    doMultiFileTestImpl(null, filename)
  }

  private fun doMultiFileTestImpl(file: PsiFile?, filename: String?) {
    var currentFile = file
    fixture.copyDirectoryToProject(getTestDirectoryPath(), "")
    if (filename != null) {
      currentFile = fixture.configureFromTempProjectFile(filename)
    }
    configureInspection()
    if (!currentFile!!.isValid) {
      currentFile = currentFile.manager.findFile(currentFile.virtualFile)
    }
    assertNotNull(currentFile)
    assertTrue(currentFile!!.isValid)
    if (checkProjectFilesNotParsed) {
      assertProjectFilesNotParsed(currentFile)
    }
    assertSdkRootsNotParsed(currentFile)
  }

  /** Enables the inspections and checks the highlighting, or runs the `configureInspection` parameter of the factory. */
  fun configureInspection() {
    val custom = configureInspection
    if (custom != null) {
      custom.accept(this)
    }
    else {
      enableInspectionsAndCheckHighlighting()
    }
  }

  /** Enables [allInspectionClasses] and checks the warnings and the weak warnings. */
  fun enableInspectionsAndCheckHighlighting() {
    fixture.enableInspections(allInspectionClasses)
    fixture.checkHighlighting(true, false, true)
  }

  fun getTestFilePath(): String = testCaseDirectory + getTestName(lowerCaseTestFile) + testFileExtension

  fun getTestDirectoryPath(): String = testCaseDirectory + getTestName(false)
}
