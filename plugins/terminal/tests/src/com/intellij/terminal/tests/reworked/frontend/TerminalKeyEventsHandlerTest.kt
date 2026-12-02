package com.intellij.terminal.tests.reworked.frontend

import com.intellij.ide.IdeEventQueue
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.util.coroutines.childScope
import com.intellij.terminal.frontend.view.TerminalKeyEvent
import com.intellij.terminal.frontend.view.TerminalKeyEventsListener
import com.intellij.terminal.frontend.view.impl.TerminalEditorFactory
import com.intellij.terminal.frontend.view.impl.TerminalInput
import com.intellij.terminal.frontend.view.impl.TerminalKeyEncodingManager
import com.intellij.terminal.frontend.view.impl.TerminalKeyEventsHandlerImpl
import com.intellij.terminal.frontend.view.impl.TerminalOutputScrollingModel
import com.intellij.terminal.frontend.view.impl.createTerminalKeyEventDispatcherForTests
import com.intellij.terminal.frontend.view.typeahead.TerminalTypeAhead
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.JBTerminalSystemSettingsProvider
import org.jetbrains.plugins.terminal.block.reworked.TerminalSessionModelImpl
import org.jetbrains.plugins.terminal.session.impl.TerminalInputEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalOutputEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalSession
import org.jetbrains.plugins.terminal.session.impl.TerminalWriteBytesEvent
import org.jetbrains.plugins.terminal.session.impl.dto.KeyEventProcessingResultDto
import org.jetbrains.plugins.terminal.util.terminalProjectScope
import org.jetbrains.plugins.terminal.view.TerminalOffset
import org.jetbrains.plugins.terminal.view.impl.MutableTerminalOutputModelImpl
import org.junit.jupiter.api.Test
import java.awt.Component
import java.awt.event.KeyEvent
import java.nio.charset.StandardCharsets
import kotlin.time.Duration.Companion.seconds

@TestApplication
internal class TerminalKeyEventsHandlerTest {
  private val project get() = projectFixture.get()

  @TestDisposable
  private lateinit var testRootDisposable: Disposable

  @Test
  fun `keyTyped handled string result sends string and updates typeAhead`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      createFixture().use { fixture ->
        fixture.outputModel.updateContent(0, "abc", emptyList())
        fixture.outputModel.updateCursorPosition(0, 2)
        val event = typedKeyEvent(fixture.editor.contentComponent, 'x')
        fixture.session.enqueueResult(KeyEventProcessingResultDto.StringResult("x", shouldScrollToBottom = false))

        fixture.handler.keyTyped(event)

        assertThat(event.isConsumed).isTrue()
        assertThat(fixture.session.processedEvents).containsExactly(event)
        assertThat(awaitWrittenString(fixture.session)).isEqualTo("x")
        assertThat(fixture.typeAhead!!.typedStrings).containsExactly("x")
        assertThat(fixture.afterKeyEvents.map { it.awtEvent }).containsExactly(event)
        assertThat(fixture.afterKeyEvents.map { it.cursorOffset }).containsOnly(TerminalOffset.of(2))
      }
    }

  // String and byte processing results.

  @Test
  fun `keyPressed handled string result sends string without updating typeAhead`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      createFixture().use { fixture ->
        val event = pressedKeyEvent(fixture.editor.contentComponent, KeyEvent.VK_LEFT, KeyEvent.CHAR_UNDEFINED)
        fixture.session.enqueueResult(KeyEventProcessingResultDto.StringResult("\u001B[D", shouldScrollToBottom = false))

        fixture.handler.keyPressed(event)

        assertThat(event.isConsumed).isTrue()
        assertThat(fixture.session.processedEvents).containsExactly(event)
        assertThat(awaitWrittenString(fixture.session)).isEqualTo("\u001B[D")
        assertThat(fixture.typeAhead!!.typedStrings).isEmpty()
      }
    }

  @Test
  fun `keyTyped handled bytes result sends exact bytes without updating typeAhead`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      createFixture().use { fixture ->
        val bytes = byteArrayOf('x'.code.toByte())
        val event = typedKeyEvent(fixture.editor.contentComponent, 'x')
        fixture.session.enqueueResult(KeyEventProcessingResultDto.BytesResult(bytes, shouldScrollToBottom = false))

        fixture.handler.keyTyped(event)

        assertThat(event.isConsumed).isTrue()
        assertThat(awaitWrittenBytes(fixture.session)).containsExactly('x'.code.toByte())
        assertThat(fixture.typeAhead!!.typedStrings).isEmpty()
      }
    }

  @Test
  fun `handled result scrolls terminal output to cursor`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      val scrollingModel = RecordingScrollingModel()
      createFixture(scrollingModel = scrollingModel).use { fixture ->
        val event = typedKeyEvent(fixture.editor.contentComponent, 'x')
        fixture.session.enqueueResult(KeyEventProcessingResultDto.StringResult("x", shouldScrollToBottom = true))

        fixture.handler.keyTyped(event)

        assertThat(scrollingModel.scrollRequests).containsExactly(true)
      }
    }

  // A handled pressed event owns the following typed event.

  @Test
  fun `handled keyPressed suppresses following keyTyped event`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      createFixture().use { fixture ->
        val pressed = pressedKeyEvent(fixture.editor.contentComponent, KeyEvent.VK_A, 'a')
        val typed = typedKeyEvent(fixture.editor.contentComponent, 'b')
        fixture.session.enqueueResult(KeyEventProcessingResultDto.StringResult("a", shouldScrollToBottom = false))

        fixture.handler.keyPressed(pressed)
        fixture.handler.keyTyped(typed)

        assertThat(pressed.isConsumed).isTrue()
        assertThat(typed.isConsumed).isTrue()
        assertThat(fixture.session.processedEvents).containsExactly(pressed)
        assertThat(awaitWrittenString(fixture.session)).isEqualTo("a")
        assertThat(fixture.afterKeyEvents.map { it.awtEvent }).containsExactly(pressed)
      }
    }

  @Test
  fun `unhandled keyPressed does not suppress following keyTyped event`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      createFixture().use { fixture ->
        val pressed = pressedKeyEvent(fixture.editor.contentComponent, KeyEvent.VK_A, 'a')
        val typed = typedKeyEvent(fixture.editor.contentComponent, 'b')
        fixture.session.enqueueResult(KeyEventProcessingResultDto.Unhandled)
        fixture.session.enqueueResult(KeyEventProcessingResultDto.StringResult("b", shouldScrollToBottom = false))

        fixture.handler.keyPressed(pressed)
        fixture.handler.keyTyped(typed)

        assertThat(pressed.isConsumed).isFalse()
        assertThat(typed.isConsumed).isTrue()
        assertThat(fixture.session.processedEvents).containsExactly(pressed, typed)
        assertThat(awaitWrittenString(fixture.session)).isEqualTo("b")
        assertThat(fixture.afterKeyEvents.map { it.awtEvent }).containsExactly(pressed, typed)
      }
    }

  @Test
  fun `handled keyReleased sends bytes and consumes the event, without the listeners and the type-ahead`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      createFixture().use { fixture ->
        val released = releasedKeyEvent(fixture.editor.contentComponent, KeyEvent.VK_A, 'a')
        fixture.session.enqueueResult(KeyEventProcessingResultDto.BytesResult("\u001B[97;1:3u".toByteArray(), shouldScrollToBottom = false))

        fixture.handler.keyReleased(released)

        assertThat(released.isConsumed).isTrue()
        assertThat(fixture.session.processedEvents).containsExactly(released)
        assertThat(awaitWrittenString(fixture.session)).isEqualTo("\u001B[97;1:3u")
        assertThat(fixture.typeAhead!!.typedStrings).isEmpty()
        assertThat(fixture.afterKeyEvents).isEmpty()
      }
    }

  @Test
  fun `unhandled keyReleased is left to the IDE`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      createFixture().use { fixture ->
        val released = releasedKeyEvent(fixture.editor.contentComponent, KeyEvent.VK_UP, KeyEvent.CHAR_UNDEFINED)

        fixture.handler.keyReleased(released)

        assertThat(released.isConsumed).isFalse()
        assertThat(fixture.session.processedEvents).containsExactly(released)
        assertThat(fixture.afterKeyEvents).isEmpty()
      }
    }

  @Test
  fun `buffered keyReleased is replayed in order and keeps the keyTyped pairing`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      createFixture(completeSessionImmediately = false).use { fixture ->
        val component = fixture.editor.contentComponent
        val pressedA = pressedKeyEvent(component, KeyEvent.VK_A, 'a')
        val typedA = typedKeyEvent(component, 'a')
        val releasedA = releasedKeyEvent(component, KeyEvent.VK_A, 'a')
        val pressedB = pressedKeyEvent(component, KeyEvent.VK_B, 'b')
        val typedB = typedKeyEvent(component, 'b')
        fixture.session.enqueueResult(KeyEventProcessingResultDto.StringResult("a", shouldScrollToBottom = false)) // pressedA: suppresses typedA
        fixture.session.enqueueResult(KeyEventProcessingResultDto.Unhandled) // releasedA
        fixture.session.enqueueResult(KeyEventProcessingResultDto.Unhandled) // pressedB: typedB goes through
        fixture.session.enqueueResult(KeyEventProcessingResultDto.StringResult("b", shouldScrollToBottom = false)) // typedB

        fixture.handler.keyPressed(pressedA)
        fixture.handler.keyTyped(typedA)
        fixture.handler.keyReleased(releasedA)
        fixture.handler.keyPressed(pressedB)
        fixture.handler.keyTyped(typedB)
        fixture.activateSession()

        assertThat(fixture.session.processedEvents).containsExactly(pressedA, releasedA, pressedB, typedB)
        assertThat(awaitWrittenString(fixture.session)).isEqualTo("a")
        assertThat(awaitWrittenString(fixture.session)).isEqualTo("b")
      }
    }

  // Special pressed keys update type-ahead in addition to sending terminal input.

  @Test
  fun `unmodified backspace updates typeAhead`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      createFixture().use { fixture ->
        val event = pressedKeyEvent(fixture.editor.contentComponent, KeyEvent.VK_BACK_SPACE, '\b')
        fixture.session.enqueueResult(KeyEventProcessingResultDto.BytesResult(byteArrayOf(0x7F), shouldScrollToBottom = false))

        fixture.handler.keyPressed(event)

        assertThat(awaitWrittenBytes(fixture.session)).containsExactly(0x7F)
        assertThat(fixture.typeAhead!!.backspaceCalls).isEqualTo(1)
      }
    }

  @Test
  fun `modified backspace does not update typeAhead`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      createFixture().use { fixture ->
        val event = pressedKeyEvent(fixture.editor.contentComponent, KeyEvent.VK_BACK_SPACE, '\b', KeyEvent.CTRL_DOWN_MASK)
        fixture.session.enqueueResult(KeyEventProcessingResultDto.BytesResult(byteArrayOf(0x08), shouldScrollToBottom = false))

        fixture.handler.keyPressed(event)

        assertThat(awaitWrittenBytes(fixture.session)).containsExactly(0x08)
        assertThat(fixture.typeAhead!!.backspaceCalls).isZero()
      }
    }

  @Test
  fun `enter updates typeAhead with newline`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      createFixture().use { fixture ->
        val event = pressedKeyEvent(fixture.editor.contentComponent, KeyEvent.VK_ENTER, '\n')
        fixture.session.enqueueResult(KeyEventProcessingResultDto.StringResult("\r", shouldScrollToBottom = false))

        fixture.handler.keyPressed(event)

        assertThat(awaitWrittenString(fixture.session)).isEqualTo("\r")
        assertThat(fixture.typeAhead!!.typedStrings).containsExactly("\n")
      }
    }

  // Events received before the terminal session is available are replayed in order.

  @Test
  fun `keyTyped before session is ready is buffered and sent after session activation`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      createFixture(completeSessionImmediately = false).use { fixture ->
        val event = typedKeyEvent(fixture.editor.contentComponent, 'x')

        fixture.handler.keyTyped(event)

        assertThat(event.isConsumed).isTrue()
        assertThat(fixture.session.processedEvents).isEmpty()
        assertThat(fixture.session.inputEvents.tryReceive().getOrNull()).isNull()

        fixture.session.enqueueResult(KeyEventProcessingResultDto.StringResult("x", shouldScrollToBottom = false))
        fixture.activateSession()

        assertThat(awaitWrittenString(fixture.session)).isEqualTo("x")
        assertThat(fixture.session.processedEvents).containsExactly(event)
        assertThat(fixture.typeAhead!!.typedStrings).containsExactly("x")
      }
    }

  @Test
  fun `buffered handled keyPressed suppresses buffered keyTyped`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      createFixture(completeSessionImmediately = false).use { fixture ->
        val pressed = pressedKeyEvent(fixture.editor.contentComponent, KeyEvent.VK_A, 'a')
        val typed = typedKeyEvent(fixture.editor.contentComponent, 'b')

        fixture.handler.keyPressed(pressed)
        fixture.handler.keyTyped(typed)
        fixture.session.enqueueResult(KeyEventProcessingResultDto.StringResult("a", shouldScrollToBottom = false))
        fixture.activateSession()

        assertThat(pressed.isConsumed).isTrue()
        assertThat(typed.isConsumed).isTrue()
        assertThat(awaitWrittenString(fixture.session)).isEqualTo("a")
        assertThat(fixture.session.processedEvents).containsExactly(pressed)
      }
    }

  @Test
  fun `buffered keyTyped events are replayed in order`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      createFixture(completeSessionImmediately = false).use { fixture ->
        val first = typedKeyEvent(fixture.editor.contentComponent, 'a')
        val second = typedKeyEvent(fixture.editor.contentComponent, 'b')

        fixture.handler.keyTyped(first)
        fixture.handler.keyTyped(second)
        fixture.session.enqueueResult(KeyEventProcessingResultDto.StringResult("a", shouldScrollToBottom = false))
        fixture.session.enqueueResult(KeyEventProcessingResultDto.StringResult("b", shouldScrollToBottom = false))
        fixture.activateSession()

        assertThat(awaitWrittenString(fixture.session)).isEqualTo("a")
        assertThat(awaitWrittenString(fixture.session)).isEqualTo("b")
        assertThat(fixture.session.processedEvents).containsExactly(first, second)
        assertThat(fixture.typeAhead!!.typedStrings).containsExactly("a", "b")
        assertThat(fixture.afterKeyEvents.map { it.awtEvent }).containsExactly(first, second)
      }
    }

  @Test
  fun `buffered unhandled keyPressed does not suppress buffered keyTyped`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      createFixture(completeSessionImmediately = false).use { fixture ->
        val pressed = pressedKeyEvent(fixture.editor.contentComponent, KeyEvent.VK_A, 'a')
        val typed = typedKeyEvent(fixture.editor.contentComponent, 'a')

        fixture.handler.keyPressed(pressed)
        fixture.handler.keyTyped(typed)
        fixture.session.enqueueResult(KeyEventProcessingResultDto.Unhandled)
        fixture.session.enqueueResult(KeyEventProcessingResultDto.StringResult("a", shouldScrollToBottom = false))
        fixture.activateSession()

        assertThat(awaitWrittenString(fixture.session)).isEqualTo("a")
        assertThat(fixture.session.processedEvents).containsExactly(pressed, typed)
        assertThat(pressed.isConsumed).isTrue()
        assertThat(typed.isConsumed).isTrue()
      }
    }

  // Listeners can reserve an event before it reaches the terminal session.

  @Test
  fun `listener can handle keyTyped before it reaches session`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      var interceptedEvent: KeyEvent? = null
      val listener = object : TerminalKeyEventsListener {
        override fun beforeKeyEvent(event: TerminalKeyEvent): Boolean {
          interceptedEvent = event.awtEvent
          return true
        }
      }
      createFixture().use { fixture ->
        fixture.addListener(listener)
        val event = typedKeyEvent(fixture.editor.contentComponent, 'x')

        fixture.handler.keyTyped(event)

        assertThat(event.isConsumed).isTrue()
        assertThat(interceptedEvent).isSameAs(event)
        assertThat(fixture.session.processedEvents).isEmpty()
        assertThat(fixture.session.inputEvents.tryReceive().getOrNull()).isNull()
        assertThat(fixture.afterKeyEvents.map { it.awtEvent }).containsExactly(event)
      }
    }

  @Test
  fun `key events listener is called before and after terminal handling`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      val calls = mutableListOf<String>()
      val listener = object : TerminalKeyEventsListener {
        override fun beforeKeyEvent(event: TerminalKeyEvent): Boolean {
          calls += "before"
          return false
        }

        override fun afterKeyEvent(event: TerminalKeyEvent) {
          calls += "after"
        }
      }
      createFixture().use { fixture ->
        fixture.addListener(listener)
        val event = typedKeyEvent(fixture.editor.contentComponent, 'x')
        fixture.session.enqueueResult(KeyEventProcessingResultDto.StringResult("x", shouldScrollToBottom = false))

        fixture.handler.keyTyped(event)

        assertThat(calls).containsExactly("before", "after")
        assertThat(fixture.typeAhead!!.typedStrings).containsExactly("x")
      }
    }

  // Optional collaborators must not be required to send terminal input.

  @Test
  fun `keyTyped sends string when typeAhead is absent`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      createFixture(withTypeAhead = false).use { fixture ->
        val event = typedKeyEvent(fixture.editor.contentComponent, 'x')
        fixture.session.enqueueResult(KeyEventProcessingResultDto.StringResult("x", shouldScrollToBottom = false))

        fixture.handler.keyTyped(event)

        assertThat(event.isConsumed).isTrue()
        assertThat(awaitWrittenString(fixture.session)).isEqualTo("x")
      }
    }

  // The dispatcher decides which key events reach the handler at all.

  @Test
  fun `dispatcher ignores one key typed event, not every following one`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      createFixture().use { fixture ->
        val dispatcher = createDispatcher(fixture)
        val events = "abc".map { character -> typedKeyEvent(fixture.editor.contentComponent, character) }
        // Only the last two are expected to reach the session: the first key typed event pairs with a key
        // pressed event that happened before the terminal was focused, and is dropped by design.
        fixture.session.enqueueResult(KeyEventProcessingResultDto.StringResult("b", shouldScrollToBottom = false))
        fixture.session.enqueueResult(KeyEventProcessingResultDto.StringResult("c", shouldScrollToBottom = false))

        events.forEach { event -> dispatcher.dispatch(event) }

        assertThat(fixture.session.processedEvents).containsExactly(events[1], events[2])
        assertThat(awaitWrittenString(fixture.session)).isEqualTo("b")
        assertThat(awaitWrittenString(fixture.session)).isEqualTo("c")
      }
    }

  @Test
  fun `dispatcher delivers the key typed event of a preceding key pressed event`(): Unit =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      createFixture().use { fixture ->
        val dispatcher = createDispatcher(fixture)
        val pressed = pressedKeyEvent(fixture.editor.contentComponent, KeyEvent.VK_A, 'a')
        val typed = typedKeyEvent(fixture.editor.contentComponent, 'a')
        fixture.session.enqueueResult(KeyEventProcessingResultDto.Unhandled)
        fixture.session.enqueueResult(KeyEventProcessingResultDto.StringResult("a", shouldScrollToBottom = false))

        dispatcher.dispatch(pressed)
        dispatcher.dispatch(typed)

        assertThat(fixture.session.processedEvents).containsExactly(pressed, typed)
        assertThat(awaitWrittenString(fixture.session)).isEqualTo("a")
      }
    }

  private fun createDispatcher(fixture: Fixture): IdeEventQueue.NonLockedEventDispatcher {
    return createTerminalKeyEventDispatcherForTests(
      editor = fixture.editor,
      settings = JBTerminalSystemSettingsProvider(),
      eventsHandler = fixture.handler,
      disposable = testRootDisposable,
    )
  }

  private fun createFixture(
    completeSessionImmediately: Boolean = true,
    scrollingModel: TerminalOutputScrollingModel? = null,
    withTypeAhead: Boolean = true,
  ): Fixture {
    val scope = terminalProjectScope(project).childScope("TerminalKeyEventsHandlerTest")
    val session = RecordingTerminalSession(scope)
    val sessionDeferred =
      if (completeSessionImmediately) CompletableDeferred<TerminalSession>(session) else CompletableDeferred()
    val listeners = mutableListOf<TerminalKeyEventsListener>()
    val editor = TerminalEditorFactory.createOutputEditor(project, JBTerminalSystemSettingsProvider(), scope)
    val outputModel = MutableTerminalOutputModelImpl(editor.document, maxOutputLength = 0)
    val typeAhead = if (withTypeAhead) RecordingTypeAhead() else null
    val sessionModel = TerminalSessionModelImpl()
    val handler = TerminalKeyEventsHandlerImpl(
      editor = editor,
      terminalInput = TerminalInput(
        terminalSessionDeferred = sessionDeferred,
        sessionModel = sessionModel,
        coroutineScope = scope,
        encodingManager = TerminalKeyEncodingManager(sessionModel),
      ),
      scrollingModel = scrollingModel,
      outputModel = outputModel,
      typeAhead = typeAhead,
      keyEventsListeners = listeners,
      sessionDeferred = sessionDeferred,
      coroutineScope = scope,
    )
    val fixture = Fixture(
      scope = scope,
      session = session,
      sessionDeferred = sessionDeferred,
      editor = editor,
      outputModel = outputModel,
      typeAhead = typeAhead,
      handler = handler,
      listeners = listeners,
    )
    fixture.addListener(object : TerminalKeyEventsListener {
      override fun afterKeyEvent(event: TerminalKeyEvent) {
        fixture.afterKeyEvents.add(event)
      }
    })
    return fixture
  }

  private class Fixture(
    private val scope: CoroutineScope,
    val session: RecordingTerminalSession,
    val sessionDeferred: CompletableDeferred<TerminalSession>,
    val editor: EditorEx,
    val outputModel: MutableTerminalOutputModelImpl,
    val typeAhead: RecordingTypeAhead?,
    val handler: TerminalKeyEventsHandlerImpl,
    private val listeners: MutableList<TerminalKeyEventsListener>,
  ) : AutoCloseable {
    val afterKeyEvents = mutableListOf<TerminalKeyEvent>()

    fun addListener(listener: TerminalKeyEventsListener) {
      listeners.add(listener)
    }

    suspend fun awaitBufferedEventsDrained() {
      handler.awaitBufferedEventsDrained()
    }

    suspend fun activateSession() {
      sessionDeferred.complete(session)
      awaitBufferedEventsDrained()
    }
    override fun close() {
      scope.cancel()
    }
  }

  private class RecordingTerminalSession(
    override val coroutineScope: CoroutineScope,
  ) : TerminalSession {
    private val processResults = ArrayDeque<KeyEventProcessingResultDto>()
    val processedEvents = mutableListOf<KeyEvent>()
    val inputEvents = Channel<TerminalInputEvent>(Channel.UNLIMITED)

    fun enqueueResult(result: KeyEventProcessingResultDto) {
      processResults.addLast(result)
    }

    override fun processMouseEvent(e: java.awt.event.MouseEvent, x: Int, y: Int): ByteArray? {
      error("Unexpected processMouseEvent call")
    }

    override fun processKeyEvent(e: KeyEvent): KeyEventProcessingResultDto {
      processedEvents += e
      return processResults.removeFirstOrNull() ?: KeyEventProcessingResultDto.Unhandled
    }

    override suspend fun getInputChannel(): SendChannel<TerminalInputEvent> = inputEvents

    override suspend fun getOutputFlow(): Flow<List<TerminalOutputEvent>> = emptyFlow()

    override suspend fun hasRunningCommands(): Boolean = false

    override val isClosed: Boolean = false
    override val eelDescriptor: EelDescriptor = LocalEelDescriptor
    override val processId: Long = 42L
  }

  private class RecordingTypeAhead : TerminalTypeAhead {
    val typedStrings = mutableListOf<String>()
    var backspaceCalls = 0

    override fun type(string: String) {
      typedStrings += string
    }

    override fun backspace() {
      backspaceCalls++
    }
  }

  private class RecordingScrollingModel : TerminalOutputScrollingModel {
    val scrollRequests = mutableListOf<Boolean>()

    override fun scrollToCursor(force: Boolean) {
      scrollRequests += force
    }

    override fun scrollByLines(lines: Int) {
      throw UnsupportedOperationException("not implemented")
    }

    override fun scrollByPages(pages: Int) {
      throw UnsupportedOperationException("not implemented")
    }
  }

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)

    private fun pressedKeyEvent(source: Component, keyCode: Int, keyChar: Char, modifiersEx: Int = 0): KeyEvent {
      return KeyEvent(source, KeyEvent.KEY_PRESSED, System.currentTimeMillis(), modifiersEx, keyCode, keyChar)
    }

    private fun typedKeyEvent(source: Component, keyChar: Char): KeyEvent {
      return KeyEvent(source, KeyEvent.KEY_TYPED, System.currentTimeMillis(), 0, KeyEvent.VK_UNDEFINED, keyChar)
    }

    private fun releasedKeyEvent(source: Component, keyCode: Int, keyChar: Char): KeyEvent {
      return KeyEvent(source, KeyEvent.KEY_RELEASED, System.currentTimeMillis(), 0, keyCode, keyChar)
    }

    private suspend fun awaitWrittenBytes(session: RecordingTerminalSession): ByteArray {
      return withTimeout(5.seconds) {
        (session.inputEvents.receive() as TerminalWriteBytesEvent).bytes
      }
    }

    private suspend fun awaitWrittenString(session: RecordingTerminalSession): String {
      return String(awaitWrittenBytes(session), StandardCharsets.UTF_8)
    }
  }
}
