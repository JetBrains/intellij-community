// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.terminal

import com.intellij.openapi.diagnostic.logger
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.jediterm.terminal.TtyConnector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.terminal.arrangement.ProcessInfoUtil
import org.jetbrains.plugins.terminal.session.impl.dto.TerminalGridGeometryDto
import org.jetbrains.plugins.terminal.session.toTermSize

/**
 * The [TerminalProcessConnector] of a process that the IDE starts through Eel.
 * It reads and writes the process through [ttyConnector]. The process does not survive the exit of the client.
 */
@ApiStatus.Internal
class TerminalEelProcessConnector(private val ttyConnector: TtyConnector) : TerminalProcessConnector {
  override val processInfo: TerminalProcessInfo = TerminalEelProcessInfo(ttyConnector)

  override val output: Flow<TerminalProcessOutput> = flow {
    val buffer = CharArray(4096)
    while (true) {
      // Blocks until the process prints or exits. A cancellation does not stop it.
      val count = ttyConnector.read(buffer, 0, buffer.size)
      if (count <= 0) break // EOF
      emit(TerminalProcessOutput.Text(String(buffer, 0, count)))
    }
  }

  override fun write(bytes: ByteArray) {
    ttyConnector.write(bytes)
  }

  override fun resize(geometry: TerminalGridGeometryDto) {
    ttyConnector.resize(geometry.gridSize.toTermSize())
  }

  override fun clearBuffer() {
    // No action required
  }

  override fun close() {
    ttyConnector.close()
  }

  override fun toString(): String {
    return "TerminalEelProcessConnector(ttyConnector=$ttyConnector)"
  }
}

@ApiStatus.Internal
class TerminalEelProcessInfo(private val ttyConnector: TtyConnector) : TerminalProcessInfo {
  /**
   * In production, [ttyConnector] is always a [LocalTerminalTtyConnector].
   * Null only in tests that drive the session through a fake connector.
   */
  private val localTtyConnector: LocalTerminalTtyConnector? = ttyConnector.original as? LocalTerminalTtyConnector

  /** Falls back to [LocalEelDescriptor] for a fake connector of a test. */
  override val eelDescriptor: EelDescriptor
    get() = localTtyConnector?.eelDescriptor ?: LocalEelDescriptor

  private var missingLocalTtyConnectorLogged = false

  /** A miss can happen only in tests where a fake connector is used, so `LOG.error` to fail the test. */
  override val processId: Long
    get() {
      val connector = localTtyConnector
      if (connector == null) {
        if (!missingLocalTtyConnectorLogged) {
          missingLocalTtyConnectorLogged = true
          LOG.error("Unable to find LocalTerminalTtyConnector in $ttyConnector")
        }
        return -1
      }
      return connector.shellEelProcess.eelProcess.pid.value
    }

  override val isWinConPty: Boolean
    get() = localTtyConnector?.isWinConPty() == true

  override val isStateful: Boolean
    get() = false

  override suspend fun hasRunningCommands(): Boolean {
    return withContext(Dispatchers.IO) {
      TerminalUtil.hasRunningCommands(ttyConnector)
    }
  }

  override suspend fun currentWorkingDirectory(): String? {
    val connector = localTtyConnector ?: return null
    return ProcessInfoUtil.getInstance().getCurrentWorkingDirectory(connector.process)
  }

  override fun toString(): String {
    return "TerminalEelProcessInfo(ttyConnector=$ttyConnector)"
  }
}

private val LOG = logger<TerminalEelProcessConnector>()
