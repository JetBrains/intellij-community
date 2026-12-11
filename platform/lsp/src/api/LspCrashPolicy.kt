// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.api

import org.jetbrains.annotations.ApiStatus

/**
 * The reaction of the LSP Client to an unexpected stop of the server, see [LspClientDescriptor.crashPolicy].
 *
 * A crash is an unexpected server stop: the process exited or the connection broke, and the IDE did not ask for the stop.
 * The LSP Client restarts the crashed server with the same descriptor, at most [maxRestarts] times within [windowMs] milliseconds.
 * The next crash inside the window leaves the client terminated, and the user restarts it from the Language Services widget.
 * `maxRestarts = 0` turns the auto-restart off.
 *
 * [restartExitCodes] are the exit codes a running server uses to ask for a restart, for example after it updated itself.
 * Such an exit is a planned restart, not a crash: the LSP Client restarts the server after the same [restartDelayMs],
 * counts no crash, and does not apply [maxRestarts]. An exit code outside the set is a crash.
 * A server that exits before it finished the `initialize` handshake crashed, whatever its exit code.
 */
@ApiStatus.Experimental
data class LspCrashPolicy(
  val maxRestarts: Int = 3,
  val windowMs: Long = 3 * 60 * 1000L,
  val restartExitCodes: Set<Int> = emptySet(),
  val restartDelayMs: Long = 1000L,
) {
  /** True when a running server that exits with [exitCode] asks for a restart. An unknown or absent code is a crash. */
  fun isPlannedRestart(exitCode: Int?): Boolean = exitCode != null && exitCode in restartExitCodes

  companion object {
    /** The bounded auto-restart: at most 3 restarts within 3 minutes. */
    @JvmField
    val DEFAULT: LspCrashPolicy = LspCrashPolicy()

    /** No auto-restart: a crashed server stays terminated until the user restarts it. */
    @JvmField
    val NEVER: LspCrashPolicy = LspCrashPolicy(maxRestarts = 0)
  }
}
