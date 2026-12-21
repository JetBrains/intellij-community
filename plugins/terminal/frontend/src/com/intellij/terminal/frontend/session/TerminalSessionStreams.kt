// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.frontend.session

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.jetbrains.plugins.terminal.session.impl.TerminalInputEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalOutputEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalSession
import org.jetbrains.plugins.terminal.session.impl.TerminalSessionTerminatedEvent

/**
 * Returns [inputChannel] of the session, or a closed channel when the session is closed.
 */
internal fun TerminalSession.inputChannelUnlessClosed(inputChannel: SendChannel<TerminalInputEvent>): SendChannel<TerminalInputEvent> {
  if (isClosed) {
    return Channel<TerminalInputEvent>(capacity = 0).also { it.close() }
  }
  return inputChannel
}

/**
 * Returns [outputFlow] of the session, or a flow emitting [TerminalSessionTerminatedEvent] when the session is closed.
 */
internal fun TerminalSession.outputFlowUnlessClosed(outputFlow: Flow<List<TerminalOutputEvent>>): Flow<List<TerminalOutputEvent>> {
  if (isClosed) {
    return flowOf(listOf(TerminalSessionTerminatedEvent))
  }
  return outputFlow
}
