// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.codeInsight.testIntegration

import com.intellij.idea.TestFor
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFileFactory
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PythonLanguage
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.testing.PyTestFactory
import com.jetbrains.python.testing.PythonTestConfigurationType
import com.jetbrains.python.testing.TestRunnerService
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Layers.Functional
class PyTestCreationModelTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture)

  private val dir: VirtualFile get() = ReadAction.computeBlocking<VirtualFile, RuntimeException> { py.fixture.file.containingDirectory.virtualFile }
  private val dirPath get() = dir.path
  private val service: TestRunnerService get() = TestRunnerService.getInstance(py.fixture.module)
  private val testsFolderName = "tests"

  @BeforeEach
  fun setUp() {
    py.fixture.configureByFile("/create_tests/create_tst.py")
  }

  @Test
  fun testWithUnitTest() {
    service.projectConfiguration = PythonTestConfigurationType.getInstance().unitTestFactory.name
    val modelToTestClass = getModel()!!
    assertEquals("test_create_tst.py", modelToTestClass.fileName)
    assertEquals("TestSpam", modelToTestClass.className)
    assertEquals(dirPath, modelToTestClass.targetDir)
    assertEquals(modelToTestClass.methods, listOf("test_eggs", "test_eggs_and_ham"))

    val modelToTestFunction = getModelForFunc()!!
    assertEquals("test_create_tst.py", modelToTestFunction.fileName)
    assertEquals("Test", modelToTestFunction.className)
    assertEquals(dirPath, modelToTestClass.targetDir)
    assertEquals(modelToTestFunction.methods, listOf("test_test_foo"))

    val modelToTestEmptyClass = getModel("SpamSpamSpamBakedBeans")!!
    assertEquals("test_create_tst.py", modelToTestEmptyClass.fileName)
    assertEquals("TestSpamSpamSpamBakedBeans", modelToTestEmptyClass.className)
    assertEquals(dirPath, modelToTestEmptyClass.targetDir)
    assertEquals(modelToTestEmptyClass.methods, emptyList<String>())
  }

  @Test
  fun testWithPyTest() {
    service.projectConfiguration = PyTestFactory(PythonTestConfigurationType.getInstance()).id
    val modelToTestClass = getModel()!!
    assertEquals("test_create_tst.py", modelToTestClass.fileName)
    assertEquals("", modelToTestClass.className)
    assertEquals(dirPath, modelToTestClass.targetDir)
    assertEquals(modelToTestClass.methods, listOf("test_eggs", "test_eggs_and_ham"))

    assertNull(getModelForFunc(), "test_foo is test from pytest point of view, can't test it")

    val modelToTestEmptyClass = getModel("SpamSpamSpamBakedBeans")!!
    assertEquals("test_create_tst.py", modelToTestEmptyClass.fileName)
    assertEquals("", modelToTestEmptyClass.className)
    assertEquals(dirPath, modelToTestEmptyClass.targetDir)
    assertEquals(modelToTestEmptyClass.methods, listOf("test_spam_spam_spam_baked_beans"))
  }

  @Test
  fun testTestFolderDetected() {
    ApplicationManager.getApplication().invokeAndWait {
      WriteAction.runAndWait<Throwable> {
        VfsTestUtil.createDir(dir, testsFolderName)
      }
    }
    val modelToTestClass = getModel()!!
    assertEquals(dir.findChild(testsFolderName)!!.path, modelToTestClass.targetDir)
  }

  @TestFor(issues = ["PY-92930"])
  @Test
  fun testNoModelForFileWithoutDirectory() {
    timeoutRunBlocking {
      readAction {
        val file = PsiFileFactory.getInstance(py.fixture.project).createFileFromText("light.py", PythonLanguage.getInstance(), """
          class Spam:
              def eggs(self):
                  pass
        """.trimIndent()) as PyFile
        assertNull(PyTestCreationModel.createByElement(file.findTopLevelClass("Spam")!!))
      }
    }
  }

  @AfterEach
  fun tearDown() {
    ApplicationManager.getApplication().invokeAndWait {
      WriteAction.runAndWait<Throwable> {
        dir.findChild(testsFolderName)?.let { VfsTestUtil.deleteFile(it) }
      }
    }
  }

  private fun getModelForFunc() = getModel(null)
  private fun getModel(forClass: String? = "Spam"): PyTestCreationModel? {
    return timeoutRunBlocking {
      readAction {
        val pyFile = py.fixture.file as PyFile
        val element: PsiElement = when {
          forClass != null -> pyFile.findTopLevelClass(forClass)!!
          else -> pyFile.findTopLevelFunction("test_foo")!!
        }
        PyTestCreationModel.createByElement(element)
      }
    }
  }
}
