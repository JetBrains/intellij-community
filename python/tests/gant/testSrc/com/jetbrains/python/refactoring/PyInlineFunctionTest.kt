// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.refactoring

import com.intellij.codeInsight.TargetElementUtil
import com.intellij.idea.TestFor
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.refactoring.util.CommonRefactoringUtil
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PythonTestUtil
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.psi.PyElement
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.pyi.PyiFile
import com.jetbrains.python.pyi.PyiUtil
import com.jetbrains.python.refactoring.inline.PyInlineFunctionHandler
import com.jetbrains.python.refactoring.inline.PyInlineFunctionProcessor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import java.io.IOException

/**
 * @author Aleksei.Kniazev
 */
@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/refactoring/inlineFunction")
@Subsystems.Refactoring
@Layers.Functional
class PyInlineFunctionTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/refactoring/inlineFunction")

  private fun doTest(inlineThis: Boolean = true, remove: Boolean = false, readOnlyFile: String? = null) {
    val testName = py.getTestName(true)
    runInlineProcessor(testName, inlineThis, remove, readOnlyFile)
    py.fixture.checkResultByFile("$testName/main.after.py")
  }

  private fun runInlineProcessor(testName: String, inlineThis: Boolean, remove: Boolean, readOnlyFile: String?) {
    py.fixture.copyDirectoryToProject(testName, "")
    py.fixture.configureByFile("main.py")
    val readOnlyVFile = readOnlyFile?.let { py.fixture.findFileInTempDir(it) ?: error("File $it is not found") }
    readOnlyVFile?.let { setWritable(it, false) }
    try {
      timeoutRunBlocking {
        withContext(Dispatchers.EDT) {
          var element = TargetElementUtil.findTargetElement(py.fixture.editor, TargetElementUtil.getInstance().referenceSearchFlags)
          if (element!!.containingFile is PyiFile) element = PyiUtil.getOriginalElement(element as PyElement)
          val reference = TargetElementUtil.findReference(py.fixture.editor)
          assertTrue(element is PyFunction)
          PyInlineFunctionProcessor(py.fixture.project, py.fixture.editor, element as PyFunction, reference, inlineThis, remove).run()
        }
      }
    }
    finally {
      readOnlyVFile?.let { setWritable(it, true) }
    }
  }

  private fun setWritable(file: VirtualFile, writable: Boolean) {
    WriteAction.runAndWait<IOException> { file.isWritable = writable }
  }

  private fun doTestError(expectedError: String, isReferenceError: Boolean = false) {
    py.fixture.configureByFile("${py.getTestName(true)}.py")
    val element = timeoutRunBlocking { readAction { TargetElementUtil.findTargetElement(py.fixture.editor, TargetElementUtil.getInstance().referenceSearchFlags) } }
    try {
      timeoutRunBlocking {
        withContext(Dispatchers.EDT) {
          if (isReferenceError) {
            val reference = TargetElementUtil.findReference(py.fixture.editor)
            PyInlineFunctionProcessor(py.fixture.project, py.fixture. editor, element as PyFunction, reference, myInlineThisOnly = true, removeDeclaration = false).run()
          }
          else {
            PyInlineFunctionHandler.Helper.getInstance().inlineElement(py.fixture.project, py.fixture.editor, element)
          }
        }
      }
      fail("Expected error: $expectedError, but got none")
    }
    catch (e: CommonRefactoringUtil.RefactoringErrorHintException) {
      assertEquals(expectedError, e.message)
    }
  }

  // PY-36803
  @Test
  fun testAlreadyImported(): Unit = doTest()

  // PY-36803
  @Test
  fun testNameClashWithImport(): Unit = doTest()

  @Test
  fun testSimple(): Unit = doTest()
  @Test
  fun testNameClash(): Unit = doTest()
  @Test
  fun testLocalFunctionUse(): Unit = doTest()
  @Test
  fun testLocalClassUse(): Unit = doTest()
  @Test
  fun testCallAsDefaultValue(): Unit = doTest()
  @Test
  fun testArgumentExtraction(): Unit = doTest()
  @Test
  fun testMultipleReturns(): Unit = doTest()
  @Test
  fun testImporting(): Unit = doTest()
  @Test
  fun testImportAs(): Unit = doTest()
  @Test
  fun testMethodInsideClass(): Unit = doTest()
  @Test
  fun testMethodOutsideClass(): Unit = doTest()
  @Test
  fun testNoReturnsAsExpressionStatement(): Unit = doTest()
  @Test
  fun testNoReturnsAsCallExpression(): Unit = doTest()
  @Test
  fun testInlineAll(): Unit = doTest(inlineThis = false)
  @Test
  fun testRemoving(): Unit = doTest(inlineThis = false, remove = true)
  @Test
  fun testRemoveTypingOverrides(): Unit = doTest(inlineThis = false, remove = true)
  @Test
  fun testDefaultValues(): Unit = doTest()
  @Test
  fun testPositionalOnlyArgs(): Unit = doTest()
  @Test
  fun testKeywordOnlyArgs(): Unit = doTest()
  @Test
  fun testNestedCalls(): Unit = doTest(inlineThis = false, remove = true)
  @Test
  fun testCallFromStaticMethod(): Unit = doTest()
  @Test
  fun testCallFromClassMethod(): Unit = doTest()
  @Test
  fun testCallThroughClassName(): Unit = doTest()
  @Test
  fun testComplexQualifier(): Unit = doTest()
  @Test
  fun testRedundantQualifier(): Unit = doTest()
  @Test
  fun testFunctionWithLambda(): Unit = doTest()
  @Test
  fun testRefInDunderAll(): Unit = doTest(inlineThis = false, remove = true)
  @Test
  fun testRemovingDocstring(): Unit = doTest()
  @Test
  fun testRemovingTypeComment(): Unit = doTest()
  @Test
  fun testRemovingDocstringAndTypeComment(): Unit = doTest()
  @Test
  fun testRemovingDocstringOfEmptyFunction(): Unit = doTest()
  @Test
  fun testKeepingComments(): Unit = doTest()
  @Test
  fun testInvocationOnImport(): Unit = doTest(inlineThis = false, remove = true)
  @Test
  fun testImportedLocally(): Unit = doTest(inlineThis = false, remove = true)
  @Test
  fun testSelfUsageDetection(): Unit = doTest(inlineThis = false, remove = true)
  @Test
  fun testIgnoreSolePassStatement(): Unit = doTest()
  @Test
  fun testInlineDocstringOnlyFunction(): Unit = doTest()
  @Test
  fun testTurnDocstringOnlyFunctionIntoPass(): Unit = doTest()
  @Test
  fun testOptimizeImportsAtDeclarationSite() {
    doTest(inlineThis = false, remove = true)
    val testName = py.getTestName(true)
    py.fixture.checkResultByFile("src.py", "$testName/src.after.py",true)
  }
  @Test
  fun testRemoveFunctionWithStub() {
    doTest(inlineThis = false, remove = true)
    val testName = py.getTestName(true)
    py.fixture.checkResultByFile("main.pyi", "$testName/main.after.pyi",true)
  }
  @Test
  fun testGenerator(): Unit = doTestError("Cannot inline generators")
  @Test
  fun testAsyncFunction()  {
    py.runWithLanguageLevel(LanguageLevel.PYTHON37) {
      doTestError("Cannot inline async functions")
    }
  }
  @Test
  fun testInvocationOnDeclaration() {
    py.fixture.configureByFile("${py.getTestName(true)}.py")
    assertNull(timeoutRunBlocking { readAction { PyInlineFunctionHandler.Helper.findReference(py.fixture.editor) } },
               "Calling inline function on declaration should not return a reference, but did."
    )
  }
  @Test
  fun testConstructor(): Unit = doTestError("Cannot inline constructor calls")
  @Test
  fun testBuiltin(): Unit = doTestError("Cannot inline builtin functions")
  @Test
  fun testSpecialMethod(): Unit = doTestError("Cannot inline special methods")
  @Test
  fun testDecorator(): Unit = doTestError("Cannot inline functions with decorators")
  @Test
  fun testRecursive(): Unit = doTestError("Cannot inline functions that reference themselves")
  @Test
  fun testStar(): Unit = doTestError("Cannot inline functions with * arguments")
  @Test
  fun testOverrides(): Unit = doTestError("Cannot inline methods that override other methods")
  @Test
  fun testOverridden(): Unit = doTestError("Cannot inline overridden methods")
  @Test
  fun testNested(): Unit = doTestError("Cannot inline functions with another function declaration")
  @Test
  fun testInterruptedFlow(): Unit = doTestError("Cannot inline functions that interrupt control flow")
  @Test
  fun testFunctionFromBinaryStub() {
    py.runWithAdditionalFileInSkeletonDir("sys.py", "def exit():\n  pass") {
      doTestError("Cannot inline a function from the binary module")
    }
  }
  @Test
  fun testUsedAsDecorator(): Unit = doTestError("The function foo is used as a decorator and cannot be inlined. The function definition will not be removed", isReferenceError = true)
  @Test
  fun testUsedAsReference(): Unit = doTestError("The function foo is used as a reference and cannot be inlined. The function definition will not be removed", isReferenceError = true)
  @Test
  fun testUsesArgumentUnpacking(): Unit = doTestError("The function foo uses argument unpacking and cannot be inlined. The function definition will not be removed", isReferenceError = true)
  @Test
  fun testNestedIfElseIndentation(): Unit = doTest()

  @TestFor(issues = ["PY-81983"])
  @Test
  fun testParameterReassigned(): Unit = doTest()

  @TestFor(issues = ["PY-81983"])
  @Test
  fun testParameterReassignedInNestedScope(): Unit = doTest()

  @TestFor(issues = ["PY-81983"])
  @Test
  fun testParameterReassignedNameClash(): Unit = doTest()

  @TestFor(issues = ["PY-81983"])
  @Test
  fun testParameterAugmentedAssignment(): Unit = doTest()

  @TestFor(issues = ["PY-81983"])
  @Test
  fun testParameterDeleted(): Unit = doTest()

  @TestFor(issues = ["PY-89262"])
  @Test
  fun testReadOnlyLibraryFunctionInlineThis(): Unit = doTest(readOnlyFile = "lib.py")

  @TestFor(issues = ["PY-89262"])
  @Test
  fun testReadOnlyLibraryFunctionKeepDeclaration(): Unit = doTest(inlineThis = false, readOnlyFile = "lib.py")

  @TestFor(issues = ["PY-89262"])
  @Test
  fun testReadOnlyLibraryFunctionRemoveDeclaration() {
    val testName = py.getTestName(true)
    assertThatThrownBy({
      runInlineProcessor(testName, inlineThis = false, remove = true, readOnlyFile = "lib.py")
    }).isInstanceOf(RuntimeException::class.java).hasMessageContaining("lib.py is read-only")
    py.fixture.checkResultByFile("$testName/main.py")
  }
}