// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.macro

import com.intellij.openapi.application.ReadAction
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class EditorMacroTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val myFixture by codeInsightModuleFixture(projectFixture)

  @Test
  fun testSelectionPositionMacros() {
    myFixture.configureByText("test.txt", "      first line    \n" +
                                                      "      <selection>second line</selection>     ")
    val editor = myFixture.editor
    val start = ReadAction.computeBlocking<_, Exception> { editor.offsetToLogicalPosition(editor.selectionModel.selectionStart) }
    assertEquals((start.line + 1).toString(), expand(SelectionStartLineMacro()))
    assertEquals((start.column + 1).toString(), expand(SelectionStartColumnMacro()))

    val end = ReadAction.computeBlocking<_, Exception> { editor.offsetToLogicalPosition(editor.selectionModel.selectionEnd) }
    assertEquals((end.line + 1).toString(), expand(SelectionEndLineMacro()))
    assertEquals((end.column + 1).toString(), expand(SelectionEndColumnMacro()))
  }

  private fun expand(macro: EditorMacro) = runBlocking(Dispatchers.IO) {
    ReadAction.compute<String?, Exception> { macro.expandTestAccessor(myFixture.editor) }
  }
}