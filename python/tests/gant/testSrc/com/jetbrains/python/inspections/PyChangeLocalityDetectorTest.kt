package com.jetbrains.python.inspections

import com.intellij.openapi.application.readAction
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.psi.PyFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
@Subsystems.Inspections
@Layers.Functional
class PyChangeLocalityDetectorTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture)

  @Test
  fun `test top level function body change`(): Unit = checkChangeScope("""
        def f():
            <selection>x = 1</selection>
    """, null)

  @Test
  fun `test top level function whitespace at the start change`(): Unit = checkChangeScope("""
        <selection>
        </selection>def f():
            x = 1
        
        def bar():
            pass
    """.trimIndent(), """
        
        
        def f():
            x = 1
        
        def bar():
            pass
    """.trimIndent())

  @Test
  fun `test top level function whitespace at the end change`(): Unit = checkChangeScope("""
        def f():
            x = 1<selection>
        
        </selection>def bar():
            pass
    """.trimIndent(), """
        def f():
            x = 1
        
        def bar():
            pass
    """.trimIndent())

  @Test
  fun `test top level class whitespace at the end change`(): Unit = checkChangeScope("""
        class A:
            x = 1<selection>
        
        </selection>def bar():
            pass
    """.trimIndent(), """
        class A:
            x = 1
        
        def bar():
            pass
    """.trimIndent())

  private fun checkChangeScope(text: String, expectedScope: String?) {
    py.fixture.configureByText("main.py", text)

    timeoutRunBlocking {
      readAction {
        val selectionModel = py.fixture.editor.selectionModel
        assertTrue(selectionModel.hasSelection(), "changed item has to be specified in <selection></selection>")

        var element = PsiTreeUtil.findElementOfClassAtRange(
          py.fixture.file,
          selectionModel.selectionStart,
          selectionModel.selectionEnd,
          PsiElement::class.java
        ) ?: error("No PsiElement at selection range")

        val changeLocalityDetector = PyChangeLocalityDetector()

        /**
         * Emulate [com.intellij.codeInsight.daemon.impl.PsiChangeHandler.updateByChange] logic
         * by walking up the tree and calling [com.intellij.codeInsight.daemon.ChangeLocalityDetector.getChangeHighlightingDirtyScopeFor]
         * until non-null is returned
         */
        while (element !is PyFile) {
          val dirtyScope = changeLocalityDetector.getChangeHighlightingDirtyScopeFor(element)
          if (dirtyScope != null) {
            if (expectedScope == null) {
              throw IllegalStateException("scope was calculated when no scope was expected")
            }

            assertEquals(expectedScope.trimIndent(), dirtyScope.text)
            return@readAction
          }
          element = element.parent
        }

        if (expectedScope != null) {
          throw IllegalStateException("scope wasn't calculated")
        }
      }
    }
  }
}
