// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.parsing

import com.intellij.idea.TestFor
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runUndoTransparentWriteAction
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Tests that incremental reparse does not leave a structurally incorrect PSI tree
 * when a cascading error (e.g., a broken string literal) reshuffles statement list
 * boundaries and is then fixed.
 *
 * @see com.jetbrains.python.psi.PyStatementListElementType.isReparseable
 */
@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
@Subsystems.Parsing
@Layers.Functional
class PythonStaleErrorsReparseTest {
  private val py by pyTestFixture(moduleFixture)

  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
    private const val REGISTRY_KEY = "python.statement.lists.incremental.reparse"
  }

  /**
   * Insert `"` before a condition containing a string literal.
   * The quote opens a string that eats code until the next `"`,
   * cascading errors across nesting levels.
   */
  @Test
  fun testInsertQuoteBeforeConditionWithStringLiteral(): Unit = doInsertAndRemoveCharTest(
    source = """
      class C:
          def m(self):
              if x == "value" and y:
                  return 1
              return 0
          def other(self):
              return 2
    """,
    anchor = "        if ",
    charToInsert = "\""
  )

  /** Same pattern in deeper nesting: class -> method -> elif -> if. */
  @Test
  fun testInsertQuoteInDeeplyNestedCondition(): Unit = doInsertAndRemoveCharTest(
    source = """
      class C:
          def m(self, t):
              if t is None:
                  pass
              elif isinstance(t, str):
                  if t == "Annotated" and len(t) > 0:
                      return t
                  else:
                      return None
              return t
          def other(self):
              return 0
    """,
    anchor = "            if t == ",
    charToInsert = "\""
  )

  /**
   * Delete the opening quote of a string — turns `"START"` into `START"`
   * (bare name + unterminated string), then restore it.
   */
  @Test
  fun testDeleteOpeningQuoteOfStringLiteral(): Unit = withIncrementalReparse {
    py.fixture.configureByText("test.py", """
      class C:
          def m(self):
              marker = "START"
              return marker
          def other(self):
              return 0
    """)
    val document = commitAndGetDocument()
    assertNoErrors("Initial")

    timeoutRunBlocking { withContext(Dispatchers.EDT) { runUndoTransparentWriteAction { document.deleteString(document.text.indexOf("\"START\""), document.text.indexOf("\"START\"") + 1) } } }
    commit()
    assertHasErrors("After break")

    timeoutRunBlocking { withContext(Dispatchers.EDT) { runUndoTransparentWriteAction { document.insertString(document.text.indexOf("START\""), "\"") } } }
    commit()
    assertNoErrors("After fix")
  }

  /** Insert a colon that turns a statement into a block header, reshuffling statement lists. */
  @Test
  fun testInsertColonCreatesPhantomBlock(): Unit = doInsertAndRemoveCharTest(
    source = """
      class C:
          def m(self):
              x = compute()
              y = x + 1
              return y
          def other(self):
              return 0
    """,
    anchor = "        x = compute()",
    charToInsert = ":"
  )

  /** Break a function signature by inserting a quote, then fix it. */
  @Test
  fun testBreakFunctionSignature(): Unit = doInsertAndRemoveCharTest(
    source = """
      class C:
          def process(self, data):
              result = data.strip()
              return result
          def validate(self):
              return True
    """,
    anchor = "    def process(self",
    charToInsert = "\""
  )

  /** Move Line Down on a tab-indented line must not report a phantom indentation error. */
  @TestFor(issues = ["PY-75099"])
  @Test
  fun testMoveLineDownWithTabIndents(): Unit = doMoveLineTest(
    source = "def test_move_line():\n\t<caret>print(\"A\")\n\tprint(\"B\")\n",
    action = IdeActions.ACTION_MOVE_LINE_DOWN_ACTION
  )

  /** Move Line Up, the other direction reported in the issue. */
  @TestFor(issues = ["PY-75099"])
  @Test
  fun testMoveLineUpWithTabIndents(): Unit = doMoveLineTest(
    source = "def test_move_line():\n\tprint(\"A\")\n\t<caret>print(\"B\")\n",
    action = IdeActions.ACTION_MOVE_LINE_UP_ACTION
  )

  /** the moved line sits strictly inside a nested tab-indented block. */
  @TestFor(issues = ["PY-75099"])
  @Test
  fun testMoveLineDownInNestedTabIndentedBlock(): Unit = doMoveLineTest(
    source = "def f(x):\n\tif x:\n\t\t<caret>print(\"A\")\n\t\tprint(\"B\")\n\t\treturn 1\n\treturn 0\n",
    action = IdeActions.ACTION_MOVE_LINE_DOWN_ACTION
  )

  /** Same nested scenario with space indents, to keep the tab-only cause from regressing silently. */
  @TestFor(issues = ["PY-75099"])
  @Test
  fun testMoveLineDownInNestedSpaceIndentedBlock(): Unit = doMoveLineTest(
    source = "def f(x):\n    if x:\n        <caret>print(\"A\")\n        print(\"B\")\n        return 1\n    return 0\n",
    action = IdeActions.ACTION_MOVE_LINE_DOWN_ACTION
  )

  /** Comment out the only statement of a method, so that its body holds only comments. */
  @TestFor(issues = ["PY-78251"])
  @Test
  fun testCommentOutOnlyStatementOfMethod(): Unit = doInsertAndRemoveCharTest(
    source = """
      class C:
          def m(self):
              # TODO
              pass
          def other(self):
              return 2
    """,
    anchor = "# TODO\n        ",
    charToInsert = "# "
  )

  private fun doMoveLineTest(source: String, action: String) = withIncrementalReparse {
    py.fixture.configureByText("test.py", source)
    commitAndGetDocument()
    assertNoErrors("Initial")

    py.fixture.performEditorAction(action)
    commit()
    assertNoErrors("After $action")
  }

  private fun doInsertAndRemoveCharTest(source: String, anchor: String, charToInsert: String) =
    withIncrementalReparse {
      py.fixture.configureByText("test.py", source)
      val document = commitAndGetDocument()
      assertNoErrors("Initial")

      timeoutRunBlocking {
        withContext(Dispatchers.EDT) {
          runUndoTransparentWriteAction {
            val pos = document.text.indexOf(anchor)
            assertTrue(pos >= 0, "Could not find: $anchor")
            document.insertString(pos + anchor.length, charToInsert)
          }
        }
      }
      commit()
      assertHasErrors("After break")

      timeoutRunBlocking {
        withContext(Dispatchers.EDT) {
          runUndoTransparentWriteAction {
            val pos = document.text.indexOf(anchor + charToInsert)
            assertTrue(pos >= 0, "Could not find broken anchor")
            document.deleteString(pos + anchor.length, pos + anchor.length + charToInsert.length)
          }
        }
      }
      commit()
      assertNoErrors("After fix")
    }

  private fun withIncrementalReparse(action: () -> Unit) {
    val original = Registry.`is`(REGISTRY_KEY)
    try {
      Registry.get(REGISTRY_KEY).setValue(true)
      action()
    }
    finally {
      Registry.get(REGISTRY_KEY).setValue(original)
    }
  }

  private fun commitAndGetDocument() = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      PsiDocumentManager.getInstance(py.fixture.project).let { psiDocumentManager ->
        psiDocumentManager.getDocument(py.fixture.file)!!
          .also { psiDocumentManager.commitDocument(it) }
      }
    }
  }

  private fun commit() = timeoutRunBlocking { withContext(Dispatchers.EDT) { PsiDocumentManager.getInstance(py.fixture.project).commitAllDocuments() } }

  private fun assertNoErrors(phase: String): Unit = timeoutRunBlocking {
    readAction {
      val error = PsiTreeUtil.findChildOfType(py.fixture.file, PsiErrorElement::class.java)
      assertNull(error,
                 "$phase: PSI should have no errors" +
                 (error?.let { "; found: ${it.errorDescription} at ${it.textOffset}" } ?: ""))
    }
  }

  private fun assertHasErrors(phase: String): Unit = timeoutRunBlocking {
    readAction {
      assertNotNull(PsiTreeUtil.findChildOfType(py.fixture.file, PsiErrorElement::class.java),
                    "$phase: PSI should have errors")
    }
  }
}
