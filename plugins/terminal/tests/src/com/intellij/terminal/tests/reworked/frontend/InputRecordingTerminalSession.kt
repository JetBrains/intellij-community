package com.intellij.terminal.tests.reworked.frontend

import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.provider.LocalEelDescriptor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.jetbrains.plugins.terminal.session.impl.TerminalInputEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalOutputEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalSession
import java.awt.event.MouseEvent

/**
 * A fake [TerminalSession] that records each input event in [inputEvents]. It has no output and no running command,
 * and a mouse event fails the test. A subclass decides how the session processes a key event.
 */
internal abstract class InputRecordingTerminalSession(override val coroutineScope: CoroutineScope) : TerminalSession {
  val inputEvents: Channel<TerminalInputEvent> = Channel(Channel.UNLIMITED)

  override fun processMouseEvent(e: MouseEvent, x: Int, y: Int): ByteArray? = error("Unexpected processMouseEvent call")

  override suspend fun getInputChannel(): SendChannel<TerminalInputEvent> = inputEvents

  override suspend fun getOutputFlow(): Flow<List<TerminalOutputEvent>> = emptyFlow()

  override suspend fun hasRunningCommands(): Boolean = false

  override val isClosed: Boolean = false
  override val eelDescriptor: EelDescriptor = LocalEelDescriptor
  override val processId: Long = 42L
}
