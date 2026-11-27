// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.console

import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PythonFileType
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.math.max

/**
 * Created by Yuli Fiterman on 9/20/2016.
 */
@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
@Subsystems.PythonConsole
@Layers.Functional
class PyConsoleEnterHandlerTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture)

  private lateinit var editor: Editor
  private lateinit var enterHandler: PyConsoleEnterHandler

  @BeforeEach
  fun setUp() {
    resetEditor()
    enterHandler = PyConsoleEnterHandler()
  }

  private fun resetEditor() {
    py.fixture.configureByText(PythonFileType.INSTANCE, "")
    editor = py.fixture.editor
  }

  private fun pushWithoutTyping(text: String): Boolean {
    // Avoid autocompletion while typing in some cases, to check incomplete statements
    WriteCommandAction.runWriteCommandAction(py.fixture.project, {
      val lineCount = editor.document.lineCount
      val endOffset = editor.document.getLineEndOffset(max(0, lineCount - 1))
      editor.document.insertString(endOffset, text)
    })
    return timeoutRunBlocking { withContext(Dispatchers.EDT) { enterHandler.handleEnterPressed(editor as EditorEx) } }
  }

  private fun push(text: String): Boolean = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      text.forEach { EditorTestUtil.performTypingAction(editor, it) }
      enterHandler.handleEnterPressed(editor as EditorEx)
    }
  }

  @Test
  fun testTripleQuotes() {
    assertFalse(pushWithoutTyping("'''abs"))
  }

  @Test
  fun testSingleQuote() {
    assertTrue(push("'a'"))
    assertTrue(push("a = 'abc'"))
    assertTrue(push("'abc"))
    assertTrue(push("a = 'st"))
  }

  @Test
  fun testSimpleSingleLine() {
    assertTrue(push("a = 1"))
    resetEditor()
    assertFalse(push("for a in range(5):"))
    resetEditor()
    assertFalse(pushWithoutTyping("a = [1,\n2,"))
  }

  @Test
  fun testInputComplete1() {
    assertFalse(push("if 1:"))
    assertFalse(push("\tx=1"))
    assertTrue(push(""))
  }

  @Test
  fun testInputComplete2() {
    assertFalse(push("x = (2+\\"))
    assertTrue(push("3)"))
  }

  @Test
  fun testInputComplete3() {
    push("if 1:")
    assertFalse(push("    x = (2+"))
    assertFalse(push("    y = 3"))
    assertTrue(push(""))
  }

  @Test
  fun testInputComplete4() {
    push("try:")
    push("    a = 5")
    push("except:")
    assertFalse(push("    raise"))
  }

  @Test
  fun testLineContinuation() {
    assertFalse(push("import os, \\"))
    assertTrue(push("sys"))
  }

  @Test
  fun testLineContinuation2() {
    assertTrue(push("1 \\\n\n"))
  }

  @Test
  fun testCellMagicHelp() {
    assertTrue(push("%%cellm?"))
  }

  @Test
  fun testCellMagic() {
    assertFalse(push("%%cellm firstline"))
    assertFalse(push("  line2"))
    assertFalse(push("  line3"))
    assertTrue(push(""))

  }

  @Test
  fun testMultiLineIf() {
    assertFalse(push("if True:"))
    assertFalse(push(""))
    assertFalse(push(""))
    assertFalse(push(""))
    assertFalse(push("\ta = 1"))
    assertTrue(push(""))
  }

  @Test
  fun testTryExcept() {
    assertFalse(push("try:"))
    assertFalse(push(""))
    assertFalse(push(""))
    assertFalse(push("\ta = 1"))
    assertFalse(push(""))
    assertFalse(push(""))
    assertFalse(push("except:"))
    assertFalse(push(""))
    assertFalse(push(""))
    assertFalse(push("\tprint('hi!')"))
    assertTrue(push(""))
  }

  @Test
  fun testBackSlash() {
    assertFalse(push("if True and \\"))
    assertFalse(push("\tTrue:"))
    assertFalse(push("\ta = 1"))
    assertTrue(push(""))
  }

  @Test
  fun testMultipleBackSlash() {
    assertFalse(push("if\\"))
    assertFalse(push("\tTrue\\"))
    assertFalse(push("\t:\\"))
    assertFalse(push(""))
    assertFalse(push("\ta = \\"))
    assertFalse(push("\t1"))
    assertTrue(push(""))
  }

  @Test
  fun testDocstringDouble() {
    assertFalse(pushWithoutTyping("a = \"\"\"test"))
    assertFalse(push("second"))
    assertTrue(push("third\"\"\""))
  }

  @Test
  fun testDocstring() {
    assertFalse(pushWithoutTyping("a = '''test"))
    assertFalse(push("second"))
    assertTrue(push("third'''"))
  }

  @Test
  fun testFunction() {
    assertFalse(push("def foo():"))
    assertFalse(push(""))
    assertFalse(push("\ta = 1"))
    assertFalse(push("\treturn 'hi!'"))
    assertTrue(push(""))
  }

  @AfterEach
  fun tearDown() {
    Disposer.dispose(py.testRootDisposable)
  }
}
