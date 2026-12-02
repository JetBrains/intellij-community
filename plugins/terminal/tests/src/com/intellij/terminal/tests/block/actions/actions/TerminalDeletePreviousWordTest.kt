// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.block.actions.actions

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.removeUserData
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.terminal.tests.block.util.TestTerminalPromptModel
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.plugins.terminal.block.prompt.TerminalPromptModel
import org.jetbrains.plugins.terminal.block.util.TerminalDataContextUtils.IS_PROMPT_EDITOR_KEY
import org.jetbrains.plugins.terminal.util.ShellType
import org.junit.jupiter.api.Test

@TestApplication
internal class TerminalDeletePreviousWordTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  @TestDisposable
  private lateinit var testRootDisposable: Disposable

  @Test
  fun `delete word and stop at dash`() {
    doTest("cmd -s --longOpt<caret>", "cmd -s --<caret>")
  }

  @Test
  fun `delete word and stop at space`() {
    doTest("git commit<caret>", "git <caret>")
  }

  @Test
  fun `delete word and stop at slash`() {
    doTest("cd dir1/dir2<caret>", "cd dir1/<caret>")
  }

  @Test
  fun `delete word and stop on line break`() {
    val before = """cd dir/\
                   |otherDir<caret>""".trimMargin()
    val after = """cd dir/\
                  |<caret>""".trimMargin()
    doTest(before, after)
  }

  @Test
  fun `delete delimiters and word after them`() {
    doTest("ls -la //<caret>", "ls -<caret>")
  }

  @Test
  fun `delete part of the word`() {
    doTest("git comm<caret>it file", "git <caret>it file")
  }

  @Test
  fun `delete whole line`() {
    doTest("someLongCommandWithoutDelimiters<caret>", "<caret>")
  }

  @Test
  fun `delete nothing`() {
    doTest("<caret>cmd", "<caret>cmd")
  }

  @Test
  fun `delete word until the start of the prompt text`() {
    doTest("someCommand<caret>", "<caret>", promptText = "prompt")
  }

  private var promptText: String = ""

  private fun doTest(commandBefore: String, commandAfter: String, promptText: String = ""): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      // Remember the prompt text to later use it for the prompt initialization
      this@TerminalDeletePreviousWordTest.promptText = promptText

      // Extension of the file is the same as the default extension of TerminalPromptFileType
      configureFromFileText("promptFile.prompt", promptText + commandBefore)

      val editor = myFixture.editor
      CommandProcessor.getInstance().executeCommand(myFixture.project, {
        EditorTestUtil.executeAction(editor, "Terminal.DeletePreviousWord", true)
      }, "", null, editor.document)
      myFixture.checkResult(promptText + commandAfter)
    }
  }

  /**
   * Creates the file without the caret marker, opens it with [createSaveAndOpenFile], and puts the caret.
   */
  private fun configureFromFileText(relativePath: String, fileTextWithCaret: String) {
    val caretOffset = fileTextWithCaret.indexOf(EditorTestUtil.CARET_TAG)
    val fileText = fileTextWithCaret.replace(EditorTestUtil.CARET_TAG, "")
    val editor = createSaveAndOpenFile(relativePath, fileText)
    editor.caretModel.moveToOffset(caretOffset)
  }

  /**
   * We have to put some values into the editor after its creation but before PSI parsing.
   */
  private fun createSaveAndOpenFile(relativePath: String, fileText: String): Editor {
    val file = myFixture.tempDirFixture.createFile(relativePath, fileText)
    myFixture.openFileInEditor(file)
    val editor = myFixture.editor

    val promptModel = TestTerminalPromptModel(editor as EditorEx, promptText)
    Disposer.register(testRootDisposable, promptModel)
    // Used in terminal actions
    editor.putUserData(TerminalPromptModel.KEY, promptModel)
    editor.putUserData(IS_PROMPT_EDITOR_KEY, true)

    val virtualFile = FileDocumentManager.getInstance().getFile(editor.document)!!
    // Used in TerminalPromptFileViewProvider
    virtualFile.putUserData(TerminalPromptModel.KEY, promptModel)
    Disposer.register(testRootDisposable) {
      virtualFile.removeUserData(TerminalPromptModel.KEY)
    }
    virtualFile.putUserData(ShellType.KEY, ShellType.ZSH)  // The shell type doesn't matter for this test
    return editor
  }
}
