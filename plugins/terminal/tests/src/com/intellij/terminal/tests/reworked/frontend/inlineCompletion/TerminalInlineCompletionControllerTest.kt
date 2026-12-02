package com.intellij.terminal.tests.reworked.frontend.inlineCompletion

import com.intellij.codeInsight.inline.completion.InlineCompletionEvent
import com.intellij.codeInsight.inline.completion.InlineCompletionHandler
import com.intellij.codeInsight.inline.completion.InlineCompletionProvider
import com.intellij.codeInsight.inline.completion.InlineCompletionProviderID
import com.intellij.codeInsight.inline.completion.TypingEvent
import com.intellij.codeInsight.inline.completion.editor.InlineCompletionEditorType
import com.intellij.codeInsight.inline.completion.suggestion.InlineCompletionSuggestion
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.util.coroutines.childScope
import com.intellij.terminal.frontend.view.TerminalKeyEventImpl
import com.intellij.terminal.frontend.view.impl.TerminalEditorFactory
import com.intellij.terminal.frontend.view.impl.TerminalTypingTrackerImpl
import com.intellij.terminal.frontend.view.inlineCompletion.TerminalInlineCompletionController
import com.intellij.terminal.tests.reworked.util.outputPattern
import com.intellij.terminal.tests.reworked.util.updateContent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.asDisposable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.yield
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.JBTerminalSystemSettingsProvider
import org.jetbrains.plugins.terminal.block.reworked.TerminalSessionModelImpl
import org.jetbrains.plugins.terminal.session.ShellName
import org.jetbrains.plugins.terminal.util.terminalProjectScope
import org.jetbrains.plugins.terminal.view.TerminalOffset
import org.jetbrains.plugins.terminal.view.impl.MutableTerminalOutputModelImpl
import org.jetbrains.plugins.terminal.view.shellIntegration.impl.TerminalShellIntegrationImpl
import org.junit.jupiter.api.Test
import java.awt.Canvas
import java.awt.event.InputEvent
import java.awt.event.KeyEvent

/**
 * Covers only the controller's own responsibility: translating [com.intellij.terminal.frontend.view.impl.TerminalTypingTracker]
 * events into actual
 * [com.intellij.codeInsight.inline.completion.InlineCompletion] actions on the editor.
 * The typing/output matching logic itself is covered by
 * [com.intellij.terminal.tests.reworked.frontend.typing.TerminalTypingTrackerTest].
 */
@TestApplication
internal class TerminalInlineCompletionControllerTest {
  private val project get() = projectFixture.get()

  @Test
  fun `typing is forwarded after matching output confirmation`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    createFixture().use { fixture ->
      fixture.type('a', TerminalOffset.ZERO)
      assertThat(fixture.provider.events.tryReceive().getOrNull()).isNull()

      fixture.updateOutput("a<cursor>")

      assertThat(fixture.provider.events.receive()).isEqualTo(RecordedTyping('a', 0))
      assertThat(fixture.provider.events.tryReceive().getOrNull()).isNull()
    }
  }

  @Test
  fun `typing uses the cursor offset carried by the confirmed key event`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    createFixture().use { fixture ->
      fixture.updateOutput("foo<cursor>")

      fixture.type('a', TerminalOffset.of(3))
      fixture.updateOutput("fooa<cursor>")

      assertThat(fixture.provider.events.receive()).isEqualTo(RecordedTyping('a', 3))
    }
  }

  @Test
  fun `backspace is forwarded after matching output confirmation`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    createFixture().use { fixture ->
      fixture.updateOutput("a<cursor>")

      fixture.press(KeyEvent.VK_BACK_SPACE, TerminalOffset.of(1))
      fixture.updateOutput("<cursor>")

      assertThat(fixture.provider.events.receive()).isEqualTo(RecordedBackspace)
    }
  }

  @Test
  fun `typing and backspace events are forwarded in order`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    createFixture().use { fixture ->
      fixture.type('a', TerminalOffset.ZERO)
      fixture.updateOutput("a<cursor>")
      assertThat(fixture.provider.events.receive()).isEqualTo(RecordedTyping('a', 0))

      fixture.press(KeyEvent.VK_BACK_SPACE, TerminalOffset.of(1))
      fixture.updateOutput("<cursor>")
      assertThat(fixture.provider.events.receive()).isEqualTo(RecordedBackspace)
      assertThat(fixture.provider.events.tryReceive().getOrNull()).isNull()
    }
  }

  @Test
  fun `mismatch cancels an active inline completion session`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    createFixture().use { fixture ->
      fixture.type('a', TerminalOffset.ZERO)
      fixture.updateOutput("a<cursor>")
      val event = fixture.provider.events.receive()

      fixture.press(KeyEvent.VK_TAB, TerminalOffset.of(1))

      assertThat(fixture.provider.cancellations.receive()).isEqualTo(event)
    }
  }

  @Test
  fun `mismatch without an active inline completion session is a no-op`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    createFixture().use { fixture ->
      fixture.press(KeyEvent.VK_TAB, TerminalOffset.ZERO)

      assertThat(fixture.provider.events.tryReceive().getOrNull()).isNull()
      assertThat(fixture.provider.cancellations.tryReceive().getOrNull()).isNull()
    }
  }

  @Test
  fun `control typed keys and modified backspace are ignored`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    createFixture().use { fixture ->
      fixture.type('\n', TerminalOffset.ZERO)
      for (modifiersEx in listOf(
        InputEvent.ALT_DOWN_MASK,
        InputEvent.ALT_GRAPH_DOWN_MASK,
        InputEvent.CTRL_DOWN_MASK,
        InputEvent.META_DOWN_MASK,
        InputEvent.SHIFT_DOWN_MASK,
      )) {
        fixture.press(KeyEvent.VK_BACK_SPACE, TerminalOffset.ZERO, modifiersEx)
      }

      assertThat(fixture.provider.events.tryReceive().getOrNull()).isNull()
    }
  }

  @Test
  fun `completion is triggered for a new empty command`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    createFixture().use { fixture ->
      fixture.startNewCommand()

      assertThat(fixture.provider.events.receive()).isEqualTo(RecordedNewPrompt(0))
    }
  }

  @Test
  fun `completion is not triggered for the initial empty command`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    createFixture().use { fixture ->
      yield()

      assertThat(fixture.provider.events.tryReceive().getOrNull()).isNull()
    }
  }

  @Test
  fun `unrelated key events are ignored`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    createFixture().use { fixture ->
      fixture.keyEvent(KeyEvent.KEY_PRESSED, KeyEvent.VK_A, 'a', TerminalOffset.ZERO)
      fixture.keyEvent(KeyEvent.KEY_RELEASED, KeyEvent.VK_A, 'a', TerminalOffset.ZERO)

      assertThat(fixture.provider.events.tryReceive().getOrNull()).isNull()
    }
  }

  private suspend fun createFixture(): Fixture = Fixture(project).also {
    yield()  // Let the status collector consume the initial TypingCommand.
  }

  private class Fixture(project: Project) : AutoCloseable {
    private val scope = terminalProjectScope(project).childScope("TerminalInlineCompletionControllerTest")
    val provider = RecordingInlineCompletionProvider()
    val editor = TerminalEditorFactory.createOutputEditor(project, JBTerminalSystemSettingsProvider(), scope)
    val model = MutableTerminalOutputModelImpl(editor.document, maxOutputLength = 0)
    private val shellIntegration = TerminalShellIntegrationImpl(
      model, TerminalSessionModelImpl(), scope, LocalEelDescriptor, ShellName.of("unknown")
    )

    init {
      shellIntegration.onPromptStarted(TerminalOffset.ZERO)
      shellIntegration.onPromptFinished(TerminalOffset.ZERO)
    }

    private val typingTracker = TerminalTypingTrackerImpl(project, model, shellIntegration, scope)
    val controller = TerminalInlineCompletionController(editor, model, shellIntegration, typingTracker, scope)

    init {
      InlineCompletionHandler.registerTestHandler(provider, scope.asDisposable())
      controller.install()
    }

    fun updateOutput(pattern: String) {
      model.updateContent(0, outputPattern(pattern))
      typingTracker.handleContentChanged()
    }

    fun type(char: Char, cursorOffset: TerminalOffset) {
      typingTracker.handleKeyEvent(
        TerminalKeyEventImpl(KeyEvent(Canvas(), KeyEvent.KEY_TYPED, 0, 0, KeyEvent.VK_UNDEFINED, char), cursorOffset, model)
      )
    }

    fun press(keyCode: Int, cursorOffset: TerminalOffset, modifiersEx: Int = 0) {
      typingTracker.handleKeyEvent(TerminalKeyEventImpl(KeyEvent(Canvas(), KeyEvent.KEY_PRESSED, 0, modifiersEx, keyCode, KeyEvent.CHAR_UNDEFINED), cursorOffset, model))
    }

    suspend fun startNewCommand() {
      shellIntegration.onCommandStarted(TerminalOffset.ZERO, "")
      yield()
      shellIntegration.onCommandFinished(exitCode = 0)
      yield()
      shellIntegration.onPromptStarted(TerminalOffset.ZERO)
      yield()
      shellIntegration.onPromptFinished(TerminalOffset.ZERO)
    }

    fun keyEvent(id: Int, keyCode: Int, keyChar: Char, cursorOffset: TerminalOffset, modifiersEx: Int = 0) {
      typingTracker.handleKeyEvent(TerminalKeyEventImpl(KeyEvent(Canvas(), id, 0, modifiersEx, keyCode, keyChar), cursorOffset, model))
    }

    override fun close() {
      scope.cancel()
    }
  }

  private class RecordingInlineCompletionProvider : InlineCompletionProvider {
    val events = Channel<RecordedEvent>(Channel.UNLIMITED)
    val cancellations = Channel<RecordedEvent>(Channel.UNLIMITED)

    override val id = InlineCompletionProviderID("TerminalInlineCompletionControllerTest")

    override fun isEditorTypeSupported(editorType: InlineCompletionEditorType): Boolean = true

    override fun isEnabled(event: InlineCompletionEvent): Boolean {
      return event is InlineCompletionEvent.DocumentChange || event is InlineCompletionEvent.Backspace
    }

    override suspend fun getSuggestion(request: com.intellij.codeInsight.inline.completion.InlineCompletionRequest): InlineCompletionSuggestion {
      val recordedEvent = when (val event = request.event) {
        is InlineCompletionEvent.DocumentChange -> {
          when (val typing = event.typing) {
            is TypingEvent.OneSymbol -> RecordedTyping(typing.typed.single(), typing.range.startOffset)
            is TypingEvent.NewLine -> RecordedNewPrompt(typing.range.startOffset)
            else -> error("Unexpected typing event: $typing")
          }
        }
        is InlineCompletionEvent.Backspace -> RecordedBackspace
        else -> error("Unexpected event: $event")
      }
      events.send(recordedEvent)
      try {
        awaitCancellation()
      }
      finally {
        cancellations.trySend(recordedEvent)
      }
    }
  }

  private sealed interface RecordedEvent

  private data class RecordedTyping(val char: Char, val offset: Int) : RecordedEvent

  private data class RecordedNewPrompt(val offset: Int) : RecordedEvent

  private data object RecordedBackspace : RecordedEvent

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }
}
