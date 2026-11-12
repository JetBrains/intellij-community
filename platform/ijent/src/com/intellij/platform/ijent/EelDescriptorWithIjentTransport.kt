// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ijent

import com.intellij.platform.eel.EelDescriptor
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.annotations.ApiStatus

/**
 * An environment served by an IJent session whose transport can drop and come back while the session lives
 * (for example, TCP with reconnects).
 *
 * The synchronous NIO bridge (`fsBlocking` in `intellij.platform.ijent.community.impl`) reads [ijentTransportConnected].
 * While it is `false`, a blocking file system call fails fast with
 * [com.intellij.platform.eel.EelUnavailableException.CommunicationFailure] instead of blocking its thread
 * (maybe the EDT) until the transport reconnects; a blocking call already in progress fails and its work is cancelled
 * when the value drops to `false`. Suspending Eel callers are not affected: they wait for the reconnect.
 *
 * Read [ijentTransportConnected] on every call; the instanceof check alone is not the answer, because the session changes.
 */
@ApiStatus.Internal
interface EelDescriptorWithIjentTransport : EelDescriptor {
  /**
   * [IjentSession.transportConnected] of the running session, or `null` when no session runs (not deployed yet, or dead):
   * then the bridge behaves as without this interface, so a call may deploy a new session.
   *
   * Must not do I/O or block: the bridge reads it before each blocking call, also on the EDT.
   */
  val ijentTransportConnected: StateFlow<Boolean>?
}
