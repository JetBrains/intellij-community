// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.frontend

import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.impl.InputMethodInlayRenderer
import com.intellij.platform.util.coroutines.childScope
import com.intellij.terminal.frontend.view.impl.cursorOffsetFlow
import com.intellij.terminal.tests.reworked.util.TerminalTestUtil
import com.intellij.testFramework.assertInstanceOf
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.plugins.terminal.JBTerminalSystemSettingsProvider
import org.jetbrains.plugins.terminal.block.output.TerminalOutputEditorInputMethodSupport
import org.jetbrains.plugins.terminal.block.ui.TerminalUiUtils
import org.jetbrains.plugins.terminal.view.impl.MutableTerminalOutputModelImpl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.awt.AWTEvent
import java.awt.event.InputMethodEvent
import java.awt.font.TextHitInfo
import java.text.AttributedString
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@TestApplication
internal class TerminalInputMethodSupportTest {
  private val project get() = projectFixture.get()

  private lateinit var editor: EditorEx
  private lateinit var echoer: InputTextEchoer

  private suspend fun init(coroutineScope: CoroutineScope) = withContext(Dispatchers.EDT) {
    val model = TerminalTestUtil.createOutputModel(TerminalUiUtils.getDefaultMaxOutputLength())
    editor = createEditor(model.document)
    echoer = InputTextEchoer(model, coroutineScope)
    TerminalOutputEditorInputMethodSupport(
      editor,
      coroutineScope,
      getCaretPosition = {
        val offset = (model.cursorOffset - model.startOffset).toInt()
        editor.offsetToLogicalPosition(offset)
      },
      cursorOffsetFlow = model.cursorOffsetFlow.map { (it - model.startOffset).toInt() },
      sendInputString = echoer::echo,
    )
  }

  private fun createEditor(document: Document): EditorEx {
    return TerminalUiUtils.createOutputEditor(document, project, JBTerminalSystemSettingsProvider(), false)
  }

  @Test
  fun `should handle repeated input of Korean characters`(): Unit = timeoutRunBlockingInBackground {
    for (i in 1..100) {
      val expectedDocumentText = "쇼ㅛ".repeat(i - 1) + "쇼"
      dispatchEventsAndAssert(
        listOfNotNull(
          // composed text from the previous step is converted to committed text
          if (i > 1) inputMethodTextChangedEvent("ㅛ", "") else null,
          inputMethodTextChangedEvent("", "ㅅ"),
          inputMethodTextChangedEvent("", "쇼"),
          inputMethodTextChangedEvent("쇼", ""),
          inputMethodTextChangedEvent("", "ㅛ")
        ),
        expectedDocumentText = expectedDocumentText,
        expectedComposedText = "ㅛ",
        expectedComposedTextInlayOffset = expectedDocumentText.length,
      )
    }
  }

  private suspend fun dispatchEventsAndAssert(
    events: List<AWTEvent>,
    expectedDocumentText: String,
    expectedComposedText: String,
    expectedComposedTextInlayOffset: Int,
  ) {
    withContext(Dispatchers.EDT) {
      for (event in events) {
        editor.contentComponent.dispatchEvent(event)
      }
    }
    echoer.await()
    // check on the next EDT tick to let `TerminalOutputEditorInputMethodSupport` process the cursor position changes
    withContext(Dispatchers.EDT) {
      assertEquals(expectedDocumentText, editor.document.text)
      val allInlays = editor.inlayModel.getInlineElementsInRange(0, editor.document.textLength)
      assertEquals(1, allInlays.size)
      val inlay = allInlays.first()
      assertEquals(expectedComposedTextInlayOffset, inlay.offset)
      val renderer = assertInstanceOf<InputMethodInlayRenderer>(inlay.renderer)
      assertEquals(expectedComposedText, renderer.text)
    }
  }

  private fun inputMethodTextChangedEvent(committedText: String, composedText: String): InputMethodEvent {
    return InputMethodEvent(
      editor.contentComponent,
      InputMethodEvent.INPUT_METHOD_TEXT_CHANGED,
      AttributedString(committedText + composedText).iterator,
      committedText.length,
      TextHitInfo.afterOffset(0),
      null
    )
  }

  private fun <T> timeoutRunBlockingInBackground(action: suspend CoroutineScope.() -> T) {
    timeoutRunBlocking(timeout = 30.seconds, context = Dispatchers.Default) {
      val coroutineScope = childScope("CoroutineScope for ${TerminalInputMethodSupportTest::class.java.name}")
      try {
        init(coroutineScope)
        action()
        coroutineScope.cancel() // stop collecting the cursor position flow by `TerminalOutputEditorInputMethodSupport`
      }
      finally {
        if (::editor.isInitialized) {
          withContext(Dispatchers.EDT) {
            EditorFactory.getInstance().releaseEditor(editor)
          }
        }
      }
    }
  }

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }
}

private class InputTextEchoer(val outputModel: MutableTerminalOutputModelImpl, val coroutineScope: CoroutineScope) {

  private val lineBuffer: StringBuilder = StringBuilder()
  private val jobs: MutableList<Job> = CopyOnWriteArrayList()

  @RequiresEdt
  fun echo(textChunk: String) {
    check(!textChunk.contains('\n'))
    lineBuffer.append(textChunk)
    val line = lineBuffer.toString()
    val job = coroutineScope.launch(Dispatchers.EDT) {
      delay(10.milliseconds) // emulate delay of the round-trip
      outputModel.updateContent(0, line, emptyList())
      delay(10.milliseconds)
      outputModel.updateCursorPosition(0, line.length)
    }
    jobs.add(job)
  }

  suspend fun await() {
    for (job in jobs) {
      job.join()
      jobs.remove(job)
    }
  }
}
