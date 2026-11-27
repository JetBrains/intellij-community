// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python

import com.intellij.openapi.application.readAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.TextRange
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.codeInsight.typing.PyTypeShed
import com.jetbrains.python.debugger.PyLineBreakpointType
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
@Subsystems.Debugger
@Layers.Functional
class PyLineBreakpointTypeTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture)

  // PY-16932
  @Test
  fun testPutAtPythonStub() {
    val pythonFile = PyTypeShed.directory!!.findFileByRelativePath("stdlib/@python2/__builtin__.pyi")
    val line = 47

    timeoutRunBlocking {
      readAction {
        val document = FileDocumentManager.getInstance().getDocument(pythonFile!!)
        val range = TextRange.create(document!!.getLineStartOffset(line), document.getLineEndOffset(line))
        assertEquals("_T = TypeVar(\"_T\")", document.getText(range))

        assertFalse(PyLineBreakpointType().canPutAt(pythonFile, line, py.fixture.project))
      }
    }
  }

  @Test
  fun testCorrect() {
    val pythonFile = py.fixture.configureByText(PythonFileType.INSTANCE, "def foo():\n" +
                                                                        "    print(1)").virtualFile
    val line = 1

    timeoutRunBlocking {
      readAction {
        val document = FileDocumentManager.getInstance().getDocument(pythonFile!!)
        val range = TextRange.create(document!!.getLineStartOffset(line), document.getLineEndOffset(line))
        assertEquals("    print(1)", document.getText(range))

        assertTrue(PyLineBreakpointType().canPutAt(pythonFile, line, py.fixture.project))
      }
    }
  }

  // PY-52080
  @Test
  fun testNonlocalStatement() {
    assertThat(canPutAt("""
      def baz():
          foo = 0
          def bar():
              nonlocal foo  # comment
              foo += 1
    """, line = 3)).isFalse()
  }

  // PY-52080
  @Test
  fun testGlobalStatement() {
    assertThat(canPutAt("""
      def bar():
          global foo
          foo = 1
    """, line = 1)).isFalse()
  }

  // PY-52080
  @Test
  fun testNonlocalStatementWithCodeOnSameLine() {
    assertThat(canPutAt("""
      def baz():
          foo = 0
          def bar():
              nonlocal foo; foo += 1
    """, line = 3)).isTrue()
  }

  private fun canPutAt(text: String, line: Int): Boolean {
    val file = py.fixture.configureByText(PythonFileType.INSTANCE, text.trimIndent()).virtualFile
    return timeoutRunBlocking { readAction { PyLineBreakpointType().canPutAt(file, line, py.fixture.project) } }
  }
}
