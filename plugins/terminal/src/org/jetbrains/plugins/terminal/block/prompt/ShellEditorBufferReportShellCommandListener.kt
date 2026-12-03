// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.terminal.block.prompt

import com.google.common.base.Ascii
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.terminal.block.session.BlockTerminalSession
import org.jetbrains.plugins.terminal.block.session.CommandFinishedEvent
import org.jetbrains.plugins.terminal.block.session.KeyBinding
import org.jetbrains.plugins.terminal.block.session.ShellCommandListener
import org.jetbrains.plugins.terminal.util.ShellType
import java.nio.charset.StandardCharsets

/**
 * When the terminal is busy, user can continue typing (i.e., next command).
 * Supports extracting this collected input buffer and inserting it to the prompt editor when the command is finished.
 * Without this class, the collected input buffer will be lost and the user would have to type command again.
 */
@ApiStatus.Internal
class ShellEditorBufferReportShellCommandListener(
  private val blockTerminalSession: BlockTerminalSession,
  private val onShellEditorBufferReceived: (String) -> Unit,
) : ShellCommandListener {

  @Volatile
  private var isBlockClosedRecently: Boolean = false

  override fun commandBufferReceived(buffer: String) {
    onShellEditorBufferReceived(buffer)
  }

  override fun initialized() {
    isBlockClosedRecently = true
  }

  override fun commandFinished(event: CommandFinishedEvent) {
    isBlockClosedRecently = true
  }

  override fun promptShown() {
    if (isBlockClosedRecently) {
      isBlockClosedRecently = false
      sendCodeToReportBuffer(blockTerminalSession)
    }
  }

  override fun promptStateUpdated(newState: TerminalPromptState) {
    // Bash reports the prompt state before readline starts, so a request at this point can get lost. Bash waits for [promptShown].
    // Zsh has no `prompt_shown` event.
    if (isBlockClosedRecently && blockTerminalSession.shellIntegration.shellType != ShellType.BASH) {
      isBlockClosedRecently = false
      sendCodeToReportBuffer(blockTerminalSession)
    }
  }

  private fun sendCodeToReportBuffer(
    blockTerminalSession: BlockTerminalSession
  ) {
    if (blockTerminalSession.shellIntegration.shellType !in setOf(ShellType.ZSH, ShellType.BASH)) {
      // Other shell types are not supported yet.
      return
    }

    val escapeSymbol = byteArrayOf(Ascii.ESC)
    val iSymbol = "o".toByteArray(StandardCharsets.UTF_8)
    blockTerminalSession.commandExecutionManager.sendKeyBinding(KeyBinding(escapeSymbol + iSymbol))
  }
}
