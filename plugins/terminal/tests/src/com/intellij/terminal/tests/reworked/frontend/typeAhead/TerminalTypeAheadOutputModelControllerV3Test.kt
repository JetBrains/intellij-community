// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.frontend.typeAhead

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.platform.util.coroutines.childScope
import com.intellij.terminal.frontend.view.typeahead.v3.AlternateBufferTypeAheadHandler
import com.intellij.terminal.frontend.view.typeahead.v3.PrimaryBufferTypeAheadHandler
import com.intellij.terminal.frontend.view.typeahead.v3.TerminalTypeAheadBufferHandler
import com.intellij.terminal.frontend.view.typeahead.v3.TerminalTypeAheadOutputModelControllerV3
import com.intellij.terminal.tests.reworked.util.TerminalTestUtil
import com.intellij.terminal.tests.reworked.util.outputPattern
import com.intellij.terminal.tests.reworked.util.toContentEvent
import com.intellij.terminal.tests.reworked.util.toPattern
import com.intellij.terminal.tests.reworked.util.updateContent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import org.jetbrains.plugins.terminal.session.impl.TerminalContentUpdatedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalCursorPositionChangedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalOutputModelState
import org.jetbrains.plugins.terminal.view.TerminalContentChangeEvent
import org.jetbrains.plugins.terminal.view.TerminalOutputModelListener
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

@TestApplication
internal class TerminalTypeAheadOutputModelControllerV3Test {
  @TestDisposable
  private lateinit var disposable: Disposable

  @Test
  fun `hide predictions until real output confirms the epoch`(): Unit = doTest {
    // Typing queues the complete states "a" and "ab". Their epoch is tentative, so both predictions stay hidden.
    type("a", "b")
    // Confirm that no predictions are applied to the model
    assertOutput("<cursor>")

    // The unchanged real state keeps both predictions pending and hidden.
    output("<cursor>")
    assertOutput("<cursor>")

    // Real output confirms "a" and makes the epoch trusted. The controller displays "ab", but "b" is still unconfirmed.
    output("a<cursor>")
    assertOutput("ab<cursor>")

    // Real output now confirms "ab" and empties the queue. The epoch stays trusted.
    output("ab<cursor>")

    // The trusted epoch allows the new "abc" prediction to appear immediately.
    type("c")
    assertOutput("abc<cursor>")

    // Flushing restores the last real state, "ab", and discards the unconfirmed "c".
    flush()
    assertOutput("ab<cursor>")
  }

  @Test
  fun `confirm several mixed edits with one output event`(): Unit = doTest {
    type("ab")
    backspace()
    type("c")
    assertOutput("<cursor>")

    output("ac<cursor>")
    type("d")
    assertOutput("acd<cursor>")
    flush()
    assertOutput("ac<cursor>")
  }

  @Test
  fun `confirm the first matching state when edits repeat`(): Unit = doTest {
    type("a", "b")
    backspace()
    output("a<cursor>")
    assertOutput("a<cursor>")

    output("ab<cursor>")
    assertOutput("a<cursor>")
    flush()
    assertOutput("ab<cursor>")
  }

  @Test
  fun `a backspace can establish trust`(): Unit = doTest(initial = "abc<cursor>") {
    backspace()
    assertOutput("abc<cursor>")
    output("ab<cursor>")
    backspace()
    assertOutput("a<cursor>")
    type("X")
    assertOutput("aX<cursor>")
  }

  @Test
  fun `empty input leaves pending predictions and trust unchanged`(): Unit = doTest {
    type("", "a", "")
    assertOutput("<cursor>")
    output("a<cursor>")
    type("", "b", "")
    assertOutput("ab<cursor>")
  }

  @Test
  fun `flush restores the latest confirmed state and removes trust`(): Unit = doTest {
    typeAndConfirm("a")
    type("b", "c")
    output("ab<cursor>")
    assertOutput("abc<cursor>")

    flush()
    assertOutput("ab<cursor>")
    flush()
    assertOutput("ab<cursor>")
    type("X", "Y")
    assertOutput("ab<cursor>")
    output("abX<cursor>")
    assertOutput("abXY<cursor>")
  }

  @Test
  fun `flush clears hidden predictions without changing real output`(): Unit = doTest(initial = "prompt <cursor>") {
    type("a", "b")
    flush()
    assertOutput("prompt <cursor>")

    type("c", "d")
    output("prompt c<cursor>")
    assertOutput("prompt cd<cursor>")
  }

  @Test
  fun `a content mismatch replaces the overlay and starts a tentative epoch`(): Unit = doTest {
    typeAndConfirm("a")
    type("b", "c")
    output("aX<cursor>")
    assertOutput("aX<cursor>")

    type("Y", "Z")
    assertOutput("aX<cursor>")
    output("aXY<cursor>")
    assertOutput("aXYZ<cursor>")
  }

  @Test
  fun `a cursor mismatch restores real text before moving the cursor`(): Unit = doTest {
    typeAndConfirm("ab")
    type("c")
    cursor(0, 1)
    assertOutput("a<cursor>b")

    type("X", "Y")
    assertOutput("a<cursor>b")
    output("aX<cursor>b")
    assertOutput("aXY<cursor>b")
  }

  @Test
  fun `unchanged content and cursor events keep the overlay pending`(): Unit = doTest {
    typeAndConfirm("a")
    type("b")
    output("a<cursor>")
    assertOutput("ab<cursor>")
    cursor(0, 1)
    assertOutput("ab<cursor>")
    flush()
    assertOutput("a<cursor>")
  }

  @Test
  fun `a cursor event can confirm a backspace over a space`(): Unit = doTest(initial = "a <cursor>") {
    backspace()
    assertOutput("a <cursor>")
    cursor(0, 1)
    assertOutput("a<cursor> ")
    type("X")
    assertOutput("aX<cursor>")
  }

  @Test
  fun `a cursor event confirms a prefix and reveals the remaining prediction`(): Unit = doTest(initial = "a  <cursor>") {
    backspace()
    backspace()
    cursor(0, 2)
    assertOutput("a<cursor>")
    flush()
    assertOutput("a <cursor> ")
  }

  @ParameterizedTest
  @ValueSource(strings = ["\t", "\u001b", "x\ny"])
  fun `unsupported input preserves the overlay until a flush`(input: String): Unit = doTest {
    typeAndConfirm("a")
    type("b", input, "c")
    backspace()
    assertOutput("ab<cursor>")

    flush()
    assertOutput("a<cursor>")
    type("X")
    output("aX<cursor>")
    type("Y")
    assertOutput("aXY<cursor>")
  }

  @Test
  fun `backspace at the left boundary suspends prediction until a flush`(): Unit = doTest {
    backspace()
    type("a")
    assertOutput("<cursor>")
    flush()
    typeAndConfirm("b")
    type("c")
    assertOutput("bc<cursor>")
  }

  @Test
  fun `primary typing replaces an unaccepted suffix`(): Unit = doTest(initial = "ab<cursor>TAIL") {
    type("X")
    assertOutput("ab<cursor>TAIL")
    output("abX<cursor>AIL")
    type("Y")
    assertOutput("abXY<cursor>IL")
    flush()
    assertOutput("abX<cursor>AIL")
  }

  @Test
  fun `primary backspace confirmation ignores erased trailing cells`(): Unit = doTest {
    typeAndConfirm("abc")
    backspace()
    assertOutput("ab<cursor>")
    output("ab<cursor>   ")
    type("X")
    assertOutput("abX<cursor>")
  }

  @Test
  fun `primary confirmation retains spaces before the cursor`(): Unit = doTest {
    typeAndConfirm("a")
    type(" ", " ")
    output("a <cursor>")
    assertOutput("a  <cursor>")
    flush()
    assertOutput("a <cursor>")
  }

  @Test
  fun `flush restores trailing spaces with their styles and hyperlinks`(): Unit = doTest(
    initial = "top\n<s1>a</s1><cursor><s2> </s2><a href='https://tail.test'> </a>\nbottom",
  ) {
    type("b")
    output("top\n<s1>ab</s1><cursor><s2> </s2><a href='https://tail.test'> </a>\nbottom")
    val real = snapshot()
    type("X")
    assertOutput("top\n<s1>ab</s1><s2>X</s2><cursor>\nbottom")
    flush()
    assertEquals(real, snapshot())
  }

  @Test
  fun `unrelated output updates neighboring lines while a prediction stays visible`(): Unit = doTest(
    initial = "header\n<cursor>\nfooter",
  ) {
    type("a")
    output("header\na<cursor>\nfooter")
    type("b")
    output("HEADER\na<cursor>\nFOOTER")
    assertOutput("HEADER\nab<cursor>\nFOOTER")
    flush()
    assertOutput("HEADER\na<cursor>\nFOOTER")
  }

  @Test
  fun `an update below the tracked line keeps the overlay and real cursor separate`(): Unit = doTest {
    typeAndConfirm("a")
    type("b")
    output(outputPattern("later output").toContentEvent(startLine = 1).copy(cursorLogicalLineIndex = 0, cursorColumnIndex = 1))
    assertOutput("ab<cursor>\nlater output")
    flush()
    assertOutput("a<cursor>\nlater output")
  }

  @Test
  fun `removing the tracked line discards its pending predictions`(): Unit = doTest(initial = "header\n<cursor>") {
    type("a")
    output("header\na<cursor>")
    type("b")
    output("replacement<cursor>")
    assertOutput("replacement<cursor>")
    type("X")
    assertOutput("replacement<cursor>")
    flush()
    assertOutput("replacement<cursor>")
  }

  @Test
  fun `Enter suspends input until confirmation and starts a tentative line`(): Unit = doTest {
    typeAndConfirm("cmd")
    type("\n", "ignored")
    backspace()
    assertOutput("cmd\n<cursor>")

    output("cmd\nprompt <cursor>")
    type("a", "b")
    assertOutput("cmd\nprompt <cursor>")
    output("cmd\nprompt a<cursor>")
    assertOutput("cmd\nprompt ab<cursor>")
  }

  @Test
  fun `Enter stays hidden until its epoch is confirmed`(): Unit = doTest {
    type("cmd", "\n")
    assertOutput("<cursor>")
    output("cmd<cursor>")
    assertOutput("cmd\n<cursor>")
    output("cmd\nprompt <cursor>")
    type("a")
    assertOutput("cmd\nprompt <cursor>")
  }

  @ParameterizedTest
  @ValueSource(strings = ["", "\nnext"])
  fun `flushing Enter restores the original line boundary`(suffix: String): Unit = doTest(initial = "<cursor>$suffix") {
    type("a")
    output("a<cursor>$suffix")
    val real = snapshot()
    type("\n")
    assertOutput("a\n<cursor>${suffix.removePrefix("\n")}")
    flush()
    assertEquals(real, snapshot())
  }

  @Test
  fun `Enter confirmation accepts erased spaces on the completed line`(): Unit = doTest {
    typeAndConfirm("ab")
    type("\n")
    output("ab   \nprompt <cursor>")
    type("X")
    output("ab   \nprompt X<cursor>")
    type("Y")
    assertOutput("ab   \nprompt XY<cursor>")
  }

  @Test
  fun `output below the tracked line can confirm Enter`(): Unit = doTest {
    typeAndConfirm("cmd")
    type("\n")
    output("result\nprompt <cursor>", startLine = 1)
    assertOutput("cmd\nresult\nprompt <cursor>")
    type("a")
    output("prompt a<cursor>", startLine = 2)
    type("b")
    assertOutput("cmd\nresult\nprompt ab<cursor>")
  }

  @Test
  fun `a cursor event can confirm Enter`(): Unit = doTest {
    typeAndConfirm("a")
    type("\n")
    cursor(1, 0)
    assertOutput("a\n<cursor>")
    type("b")
    assertOutput("a\n<cursor>")
    output("b<cursor>", startLine = 1)
    type("c")
    assertOutput("a\nbc<cursor>")
  }

  @Test
  fun `alternate confirmation accepts omitted trailing cells`(): Unit = doTest(handler = AlternateBufferTypeAheadHandler { 4 }) {
    type("a", "b")
    assertOutput("<cursor>")
    output("a<cursor>")
    assertOutput("ab<cursor>  ")
    output("ab<cursor>")
    backspace()
    assertOutput("a<cursor>   ")
    output("a<cursor>")
    type("X")
    assertOutput("aX<cursor>  ")
  }

  @Test
  fun `alternate suffix overflow does not suspend local edits`(): Unit = doTest(
    initial = "a<cursor>bcd",
    handler = AlternateBufferTypeAheadHandler { 4 },
  ) {
    type("X")
    output("aX<cursor>bc")
    type("Y")
    assertOutput("aXY<cursor>b")
    backspace()
    assertOutput("aX<cursor>b ")
  }

  @Test
  fun `alternate cursor overflow keeps the current row and suspends prediction`(): Unit = doTest(
    handler = AlternateBufferTypeAheadHandler { 4 },
  ) {
    typeAndConfirm("ab")
    type("XYZ")
    assertOutput("abXY<cursor>")
    type("Q")
    backspace()
    assertOutput("abXY<cursor>")
    flush()
    assertOutput("ab<cursor>")
  }

  @Test
  fun `alternate Enter preserves the overlay until a flush`(): Unit = doTest(handler = AlternateBufferTypeAheadHandler { 4 }) {
    typeAndConfirm("a")
    type("b", "\n", "c")
    backspace()
    assertOutput("ab<cursor>  ")
    flush()
    assertOutput("a<cursor>")
    type("X")
    output("aX<cursor>")
    type("Y")
    assertOutput("aXY<cursor> ")
  }

  @Test
  fun `leaving the alternate row restores real content before moving the cursor`(): Unit = doTest(
    initial = "<cursor>\nnext",
    handler = AlternateBufferTypeAheadHandler { 4 },
  ) {
    type("a")
    output("a<cursor>\nnext")
    type("b")
    cursor(1, 2)
    assertOutput("a\nne<cursor>xt")
    type("X")
    assertOutput("a\nne<cursor>xt")
  }

  @Test
  fun `flush uses the new alternate width for the next region`() {
    var width = 6
    doTest(handler = AlternateBufferTypeAheadHandler { width }) {
      typeAndConfirm("ab")
      type("c")
      assertOutput("abc<cursor>   ")
      width = 4
      flush()
      assertOutput("ab<cursor>")
      type("X")
      output("abX<cursor>")
      type("YZ")
      assertOutput("abXY<cursor>")
    }
  }

  @Test
  fun `two controllers keep their predictions and trust separate`(): Unit = doTest {
    val alternate = createController(scope, "<cursor>", AlternateBufferTypeAheadHandler { 4 })
    type("a", "b")
    output("a<cursor>")
    alternate.type("X", "Y")
    alternate.assertOutput("<cursor>")
    alternate.output("X<cursor>")
    alternate.assertOutput("XY<cursor>  ")
    assertOutput("ab<cursor>")

    flush()
    assertOutput("a<cursor>")
    alternate.assertOutput("XY<cursor>  ")
    type("c")
    assertOutput("a<cursor>")
    alternate.flush()
    alternate.assertOutput("X<cursor>")
  }

  @Test
  fun `predicted model changes carry the typeahead flag`(): Unit = doTest {
    typeAndConfirm("a")
    val flags = mutableListOf<Boolean>()
    onContentChanged { flags.add(it.isTypeAhead) }
    type("b")
    output("ab<cursor>")
    type("c")
    flush()
    assertEquals(listOf(true, false, true, false), flags)
    assertOutput("ab<cursor>")
  }

  @Test
  fun `timeout restores the latest real state and removes trust`(): Unit = doTest {
    typeAndConfirm("a")
    type("b", "c")
    output("ab<cursor>")
    assertOutput("abc<cursor>")
    val restored = CompletableDeferred<Unit>()
    onContentChanged { if (!it.isTypeAhead) restored.complete(Unit) }

    restored.await()
    assertOutput("ab<cursor>")
    type("X")
    assertOutput("ab<cursor>")
    output("abX<cursor>")
    type("Y")
    assertOutput("abXY<cursor>")
  }

  @Test
  fun `disabled monolith prediction still applies real output`(): Unit = doTest(enableInMonolith = false) {
    type("a")
    assertOutput("<cursor>")
    output("abc<cursor>")
    backspace()
    type("X")
    assertOutput("abc<cursor>")
    cursor(0, 1)
    assertOutput("a<cursor>bc")
    flush()
    assertOutput("a<cursor>bc")
  }

  private fun doTest(
    initial: String = "<cursor>",
    handler: TerminalTypeAheadBufferHandler = PrimaryBufferTypeAheadHandler(),
    enableInMonolith: Boolean = true,
    block: suspend ControllerFixture.() -> Unit,
  ): Unit = timeoutRunBlocking {
    val scope = childScope("Typeahead V3 controller test")
    try {
      createController(scope, initial, handler, enableInMonolith).block()
    }
    finally {
      scope.coroutineContext.job.cancelAndJoin()
    }
  }

  private suspend fun createController(
    scope: CoroutineScope,
    initial: String,
    handler: TerminalTypeAheadBufferHandler,
    enableInMonolith: Boolean = true,
  ): ControllerFixture {
    val model = TerminalTestUtil.createOutputModel()
    withContext(Dispatchers.EDT) {
      model.updateContent(0, outputPattern(initial))
    }
    val controller = TerminalTypeAheadOutputModelControllerV3(projectFixture.get(), model, scope, handler, enableInMonolith)
    return ControllerFixture(controller, scope)
  }

  private inner class ControllerFixture(
    private val controller: TerminalTypeAheadOutputModelControllerV3,
    val scope: CoroutineScope,
  ) {
    suspend fun type(vararg text: String) {
      withContext(Dispatchers.EDT) {
        text.forEach(controller::type)
      }
    }

    suspend fun backspace() {
      withContext(Dispatchers.EDT) { controller.backspace() }
    }

    suspend fun output(pattern: String, startLine: Long = 0) {
      output(outputPattern(pattern).toContentEvent(startLine))
    }

    suspend fun output(event: TerminalContentUpdatedEvent) {
      withContext(Dispatchers.EDT) { controller.updateContent(event) }
    }

    suspend fun cursor(line: Long, column: Int) {
      withContext(Dispatchers.EDT) { controller.updateCursorPosition(TerminalCursorPositionChangedEvent(line, column)) }
    }

    suspend fun flush() {
      withContext(Dispatchers.EDT) { controller.applyPendingUpdates() }
    }

    suspend fun assertOutput(pattern: String) {
      val actual = withContext(Dispatchers.EDT) { controller.model.toPattern() }
      assertEquals(outputPattern(pattern), actual)
    }

    suspend fun snapshot(): TerminalOutputModelState = withContext(Dispatchers.EDT) { controller.model.dumpState() }

    suspend fun typeAndConfirm(text: String) {
      type(text)
      output("$text<cursor>")
      assertOutput("$text<cursor>")
    }

    suspend fun onContentChanged(listener: (TerminalContentChangeEvent) -> Unit) {
      withContext(Dispatchers.EDT) {
        controller.model.addListener(disposable, object : TerminalOutputModelListener {
          override fun afterContentChanged(event: TerminalContentChangeEvent) {
            listener(event)
          }
        })
      }
    }
  }

  companion object {
    private val projectFixture = projectFixture()
  }
}
