// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.testing

import com.intellij.idea.TestFor
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.RunAll
import com.intellij.testFramework.common.timeoutRunBlocking
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyNamedParameter
import com.jetbrains.python.psi.types.TypeEvalContext
import com.jetbrains.python.testing.pyTestFixtures.isFixture
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.time.Duration.Companion.seconds

/**
 * The fixture resolution walks up the parent directories to find `conftest.py`.
 * These tests check that the walk ends for a file in each content root of a module.
 */
@Subsystems.TestRunner
@Components.Pytest
@Layers.Functional
@TestFor(issues = ["PY-81952"])
class PyTestFixtureContentRootTest : PyCodeInsightTestCase() {
  private var previousFactory: PyAbstractTestFactory<*>? = null
  private var extraRoot: VirtualFile? = null

  @BeforeEach
  fun selectPyTestRunner() {
    val runnerService = TestRunnerService.getInstance(myFixture.module)
    previousFactory = runnerService.selectedFactory
    runnerService.selectedFactory = PythonTestConfigurationType.getInstance().pyTestFactory
  }

  @AfterEach
  fun restoreProject() {
    RunAll.runAll(
      {
        extraRoot?.let { root ->
          PsiTestUtil.removeContentEntry(myFixture.module, root)
          WriteAction.runAndWait<RuntimeException> { root.delete(this) }
        }
      },
      { previousFactory?.let { TestRunnerService.getInstance(myFixture.module).selectedFactory = it } },
    )
  }

  @Test
  fun resolvesFixtureUnderBaseDir() {
    myFixture.addFileToProject("conftest.py", FIXTURE_SOURCE)
    val inside = myFixture.addFileToProject("tests/test_inside.py", TEST_SOURCE) as PyFile
    timeoutRunBlocking(timeout = 60.seconds) {
      readAction {
        assertTrue(parameterNamed(inside).isFixture(TypeEvalContext.codeAnalysis(inside.project, inside)))
      }
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun resolvesOnlyFixturesFromAncestorsInSecondContentRoot(hasConftest: Boolean) {
    val conftest = myFixture.addFileToProject("conftest.py", FIXTURE_SOURCE)
    val outside = addFileToSecondContentRoot(conftest.virtualFile.parent)
    if (hasConftest) {
      WriteAction.runAndWait<RuntimeException> {
        val file = requireNotNull(extraRoot).createChildData(this, "conftest.py")
        VfsUtil.saveText(file, FIXTURE_SOURCE)
      }
    }
    timeoutRunBlocking(timeout = 60.seconds) {
      readAction {
        val resolved = parameterNamed(outside).isFixture(TypeEvalContext.codeAnalysis(outside.project, outside))
        if (hasConftest) {
          assertTrue(resolved, "The fixture in the second content root must resolve")
        }
        else {
          assertFalse(resolved, "The fixture in the sibling content root must not resolve")
        }
      }
    }
  }

  /**
   * Puts `extra-root/pkg/test_outside.py` in a directory beside [sourceRoot].
   * Registers `extra-root` as a second content root of the module until [restoreProject].
   */
  private fun addFileToSecondContentRoot(sourceRoot: VirtualFile): PyFile {
    val beside = requireNotNull(sourceRoot.parent) { "the source root ${sourceRoot.path} has no parent directory" }
    val extraRoot = WriteAction.computeAndWait<VirtualFile, RuntimeException> {
      VfsUtil.createDirectoryIfMissing(beside, "extra-root")
    }
    this.extraRoot = extraRoot
    assertFalse(VfsUtil.isAncestor(sourceRoot, extraRoot, false), "The second content root is under the source root")
    PsiTestUtil.addContentRoot(myFixture.module, extraRoot)
    val created = WriteAction.computeAndWait<VirtualFile, RuntimeException> {
      val file = VfsUtil.createDirectoryIfMissing(extraRoot, "pkg").createChildData(this, "test_outside.py")
      VfsUtil.saveText(file, TEST_SOURCE)
      file
    }
    return ReadAction.compute<PyFile, RuntimeException> {
      PsiManager.getInstance(myFixture.project).findFile(created) as PyFile
    }
  }

  private fun parameterNamed(file: PyFile): PyNamedParameter =
    PsiTreeUtil.findChildrenOfType(file, PyNamedParameter::class.java).single { it.name == FIXTURE_NAME }

  companion object {
    private const val FIXTURE_NAME = "idx"
    private val FIXTURE_SOURCE = """
      import pytest


      @pytest.fixture
      def $FIXTURE_NAME():
          return 42
      """.trimIndent()
    private val TEST_SOURCE = """
      def test_something($FIXTURE_NAME):
          assert $FIXTURE_NAME == 42
      """.trimIndent()
  }
}
