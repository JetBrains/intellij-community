// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.emulator

// @spec community/plugins/terminal/openspec/specs/clipboard-protocols/spec.md

import org.jetbrains.annotations.ApiStatus

/** The clipboard that a program in the terminal writes to. */
@ApiStatus.Internal
enum class TerminalClipboardLocation {
  /** The system clipboard. */
  STANDARD,

  /** The selection clipboard, `s` in OSC 52. */
  SELECTION,

  /** The primary selection, `p` in OSC 52. */
  PRIMARY,
}

/**
 * A request of the program to replace the content of a clipboard with plain text.
 * It comes from OSC 52, OSC 1337 `Copy`, or a Kitty clipboard write (OSC 5522).
 *
 * @property text the new content, or null to clear the clipboard.
 */
@ApiStatus.Internal
data class TerminalClipboardWrite(
  val location: TerminalClipboardLocation,
  val text: String?,
) {
  /** Omits [text], so a log line holds no clipboard content. */
  override fun toString(): String = "TerminalClipboardWrite(location=$location, textLength=${text?.length})"
}

/**
 * The answer of [TerminalListener.onClipboardWrite]. A protocol with a write status,
 * such as OSC 5522, reports it to the program.
 */
@ApiStatus.Internal
enum class TerminalClipboardWriteResult {
  /** The embedder writes the clipboard. */
  ACCEPTED,

  /** A policy or the user forbids the write. */
  DENIED,

  /** The embedder has no such clipboard. */
  UNSUPPORTED,
}
