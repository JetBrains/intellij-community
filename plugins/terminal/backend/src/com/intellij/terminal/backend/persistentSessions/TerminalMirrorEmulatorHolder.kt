// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.backend.persistentSessions

import com.intellij.terminal.emulator.TerminalProgressState
import org.jetbrains.plugins.terminal.session.impl.dto.TerminalProgressStateDto
import org.jetbrains.plugins.terminal.session.impl.dto.TerminalProgressStatusDto
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.terminal.emulator.TerminalCustomCommandListener
import com.intellij.terminal.emulator.TerminalEmulator
import com.intellij.terminal.emulator.TerminalGridGeometry
import com.intellij.terminal.emulator.createTerminalEmulator
import fleet.rpc.core.Blob
import org.jetbrains.plugins.terminal.persistentSessions.TerminalPersistentSessionOutputEvent
import org.jetbrains.plugins.terminal.persistentSessions.TerminalShellIntegrationState

/**
 * The mirror of a persistent session: an emulator that parses all output of the process, and the shell integration state that this
 * output sets. The snapshot of an attach comes from it.
 *
 * Not thread-safe.
 */
internal class TerminalMirrorEmulatorHolder(geometry: TerminalGridGeometry, maxScrollbackBytes: Int) : AutoCloseable {
  private val emulator: TerminalEmulator = createTerminalEmulator(geometry, maxScrollbackBytes, MAX_CONTINUATION_BYTES)
  private val shellIntegration = ShellIntegrationStateHolder()

  init {
    // The process starts through the local Eel. On Windows, its PTY is ConPTY.
    emulator.setResizePullScrollback(LocalEelDescriptor.osFamily != EelOsFamily.Windows)
    // Do not set `TerminalEmulator.listener`. Only the emulator of the client replies to the queries of the program.
    emulator.customCommandListener = shellIntegration
  }

  fun write(text: String) {
    emulator.write(text)
  }

  /** Returns false when the emulator has the grid of [geometry] already. */
  fun resize(geometry: TerminalGridGeometry): Boolean {
    // A resize to the same grid ends a synchronized-output block.
    if (geometry.gridSize == emulator.size) return false
    emulator.resize(geometry)
    return true
  }

  /** Clears the screen and the history, as `GhosttyTerminalEmulatorHolder.clearBuffer` does. Returns false on the alternate screen. */
  fun clearBuffer(): Boolean {
    // As on the client: the alternate screen has no history, and a clear would remove the screen of the program.
    if (emulator.usingAlternateScreen) return false
    emulator.write(CLEAR_BUFFER_SEQUENCE)
    return true
  }

  /**
   * Takes the snapshot of the emulator and the shell integration state at the same point.
   * Returns null when the last write did not finish a sequence that the snapshot cannot carry. Then cut again after the next write.
   *
   * @throws IllegalStateException if the emulator fails to encode for another reason.
   */
  fun cut(): TerminalPersistentSessionOutputEvent.Snapshot? {
    val bytes = emulator.encodeSnapshot() ?: return null
    val progress = emulator.progress
    val status = when (progress?.state) {
      null -> TerminalProgressStatusDto.NONE
      TerminalProgressState.NORMAL -> TerminalProgressStatusDto.NORMAL
      TerminalProgressState.ERROR -> TerminalProgressStatusDto.ERROR
      TerminalProgressState.INDETERMINATE -> TerminalProgressStatusDto.INDETERMINATE
      TerminalProgressState.PAUSED -> TerminalProgressStatusDto.WARNING
    }
    return TerminalPersistentSessionOutputEvent.Snapshot(
      Blob(bytes), shellIntegration.toState(), TerminalProgressStateDto(status, progress?.percent),
    )
  }

  override fun close() {
    emulator.close()
  }
}

/**
 * Keeps the [TerminalShellIntegrationState] of the output: the last OSC 1341 command of each kind.
 *
 * Not thread-safe.
 */
private class ShellIntegrationStateHolder : TerminalCustomCommandListener {
  private var initialized: List<String>? = null
  private var aliasesReceived: List<String>? = null
  private var promptStarted: List<String>? = null
  private var promptFinished: List<String>? = null
  private var commandStarted: List<String>? = null
  private var lastCommandFinished: List<String>? = null

  fun toState(): TerminalShellIntegrationState = TerminalShellIntegrationState(
    initialized = initialized,
    aliasesReceived = aliasesReceived,
    currentBlock = listOfNotNull(promptStarted, promptFinished, commandStarted),
    lastCommandFinished = lastCommandFinished,
  )

  override fun onCustomCommand(args: List<String>) {
    when (args.firstOrNull()) {
      "initialized" -> initialized = args
      "aliases_received" -> aliasesReceived = args
      "prompt_started" -> {
        promptStarted = args
        promptFinished = null
        commandStarted = null
      }
      "prompt_finished" -> promptFinished = args
      "command_started" -> commandStarted = args
      "command_finished" -> {
        promptStarted = null
        promptFinished = null
        commandStarted = null
        lastCommandFinished = args
      }
    }
  }
}

/** A Kitty graphics chunk is up to about 4 KiB, so a cut inside a longer sequence is rare. */
private const val MAX_CONTINUATION_BYTES: Int = 1024 * 1024

/** The sequence of `GhosttyTerminalEmulatorHolder.clearBuffer` on the client: ED2 and the E3 extension, without the cursor-home. */
private val CLEAR_BUFFER_SEQUENCE: ByteArray = "\u001B[2J\u001B[3J".encodeToByteArray()
