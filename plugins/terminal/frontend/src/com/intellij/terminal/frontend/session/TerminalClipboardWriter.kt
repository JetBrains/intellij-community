// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.frontend.session

// @spec community/plugins/terminal/openspec/specs/clipboard-protocols/spec.md

import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.options.advanced.AdvancedSettings
import com.intellij.terminal.emulator.TerminalClipboardLocation
import com.intellij.terminal.emulator.TerminalClipboardWrite
import com.intellij.terminal.emulator.TerminalClipboardWriteResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.HeadlessException
import java.awt.datatransfer.StringSelection

/**
 * Writes the clipboard for the programs of the terminals: OSC 52, OSC 1337 `Copy`, and
 * a Kitty clipboard write (OSC 5522).
 *
 * A terminal session calls [check] when the program asks, and [write] for each accepted
 * request. Thread-safe.
 */
internal interface TerminalClipboardWriter {
  /**
   * Answers whether a write to [location] is permitted and possible. The answer is the
   * status that the program gets. The function returns at once, on any thread.
   */
  fun check(location: TerminalClipboardLocation): TerminalClipboardWriteResult

  /**
   * Takes a write that [check] accepted. The function returns at once, and the write
   * reaches the clipboard later. A newer write to the same clipboard of the OS replaces
   * a write that did not reach the clipboard yet. The function does not read the setting again.
   */
  fun write(write: TerminalClipboardWrite)

  companion object {
    /** The id of the advanced setting that permits the clipboard writes. */
    const val SETTING_ID: String = "terminal.allow.program.clipboard.write"

    fun getInstance(): TerminalClipboardWriter = service()
  }
}

internal class TerminalClipboardWriterImpl(coroutineScope: CoroutineScope) : TerminalClipboardWriter {
  // A conflated channel holds the latest write that did not reach its clipboard yet. So [write]
  // never blocks, and the memory has a limit also while the EDT is busy.
  private val clipboardWrites: Channel<TerminalClipboardWrite> = Channel(Channel.CONFLATED)

  // One channel for SELECTION and PRIMARY: they are one clipboard of the OS, the system selection.
  // So an older write to one of them cannot reach it after a newer write to the other.
  private val selectionWrites: Channel<TerminalClipboardWrite> = Channel(Channel.CONFLATED)

  init {
    // The scope of the service, not of a session: a write must survive a session that ends right after it.
    coroutineScope.launchWriter("clipboard", clipboardWrites)
    coroutineScope.launchWriter("selection", selectionWrites)
  }

  override fun check(location: TerminalClipboardLocation): TerminalClipboardWriteResult {
    if (!AdvancedSettings.getBoolean(TerminalClipboardWriter.SETTING_ID)) return TerminalClipboardWriteResult.DENIED
    return when (location) {
      TerminalClipboardLocation.STANDARD -> TerminalClipboardWriteResult.ACCEPTED
      TerminalClipboardLocation.SELECTION, TerminalClipboardLocation.PRIMARY -> {
        if (isSystemSelectionSupported()) TerminalClipboardWriteResult.ACCEPTED else TerminalClipboardWriteResult.UNSUPPORTED
      }
    }
  }

  override fun write(write: TerminalClipboardWrite) {
    val writes = when (write.location) {
      TerminalClipboardLocation.STANDARD -> clipboardWrites
      TerminalClipboardLocation.SELECTION, TerminalClipboardLocation.PRIMARY -> selectionWrites
    }
    writes.trySend(write)
  }

  private fun CoroutineScope.launchWriter(name: String, writes: Channel<TerminalClipboardWrite>) {
    launch(CoroutineName("Terminal clipboard writer: $name")) {
      for (write in writes) {
        // The EDT: CopyPasteManager keeps the clipboard history with no lock, and the
        // rest of the IDE uses it on the EDT. It also calls its listeners on this thread.
        // Not Dispatchers.UI: a listener can take a read action, and Dispatchers.UI forbids the RW lock.
        // Any modality: a program must be able to copy also while a modal dialog is open.
        withContext(Dispatchers.UiWithModelAccess + ModalityState.any().asContextElement()) {
          // [apply] rethrows nothing, so only a cancellation of the service ends the writer.
          apply(write)
        }
      }
    }
  }

  private fun isSystemSelectionSupported(): Boolean {
    return try {
      CopyPasteManager.getInstance().isSystemSelectionSupported
    }
    catch (_: HeadlessException) {
      // A headless JVM has no system selection, and the platform call throws there.
      false
    }
  }

  private fun apply(write: TerminalClipboardWrite) {
    try {
      // CopyPasteManager has no call that clears a clipboard, so an empty text replaces the content.
      val content = StringSelection(write.text.orEmpty())
      val copyPasteManager = CopyPasteManager.getInstance()
      when (write.location) {
        TerminalClipboardLocation.STANDARD -> copyPasteManager.setContents(content)
        TerminalClipboardLocation.SELECTION, TerminalClipboardLocation.PRIMARY -> {
          if (isSystemSelectionSupported()) {
            copyPasteManager.setSystemSelectionContents(content)
          }
        }
      }
    }
    catch (t: Throwable) {
      if (t is CancellationException || t is ControlFlowException) {
        // No rethrow: a cancellation from the platform code, such as a ProcessCanceledException
        // of a clipboard listener, must not end the coroutine that serves all terminals.
        // The logger refuses a control flow exception, so the line has only its class.
        LOG.warn("The write of the clipboard for a terminal program was cancelled: $write, ${t.javaClass.name}")
      }
      else {
        LOG.warn("Failed to write the clipboard for a terminal program: $write", t)
      }
    }
  }
}

private val LOG: Logger = logger<TerminalClipboardWriter>()
