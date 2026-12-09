// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.emulator

import com.intellij.terminal.emulator.impl.ghostty.GhosttyTerminalEmulator
import org.jetbrains.annotations.ApiStatus

/**
 * Creates a [TerminalEmulator] backed by the bundled Ghostty VT engine.
 *
 * Kept out of `TerminalEmulator.kt` so the API file itself has no dependency on a concrete engine.
 *
 * @param initialGeometry the grid size and the cell pixel size at start.
 *   Each [TerminalEmulator.resize] replaces it.
 * @param maxScrollbackBytes see [GhosttyTerminalEmulator.create].
 * @param maxContinuationBytes the largest input, in bytes, that [TerminalEmulator.encodeSnapshot] keeps when the last
 *   [TerminalEmulator.write] did not finish it. Such input is an escape sequence or a UTF-8 character.
 *   Zero, the default, turns this tracking off. Set it for an emulator that you encode between two writes of a program.
 */
@ApiStatus.Internal
fun createTerminalEmulator(
  initialGeometry: TerminalGridGeometry,
  maxScrollbackBytes: Int = 10 * 1024 * 1024,
  maxContinuationBytes: Int = 0,
): TerminalEmulator {
  require(maxScrollbackBytes >= 0) { "maxScrollbackBytes must be non-negative, was $maxScrollbackBytes" }
  require(maxContinuationBytes >= 0) { "maxContinuationBytes must be non-negative, was $maxContinuationBytes" }
  return GhosttyTerminalEmulator.create(initialGeometry, maxScrollbackBytes.toLong(), maxContinuationBytes.toLong())
}

/**
 * Decodes a [snapshot] of [TerminalEmulator.encodeSnapshot] into a new [TerminalEmulator].
 *
 * The new emulator has the grid and the scrollback limit of the snapshot. If the grid of the embedder differs, call
 * [TerminalEmulator.resize] after the listener is set. A resize to the same grid is not free: it ends a synchronized-output block.
 * The new emulator has no listeners. It uses [progress] and the defaults for other state that the snapshot omits.
 * It does not keep the unfinished input of the snapshot for its own snapshots.
 *
 * @param progress the last report carried alongside the binary snapshot. Null clears the progress.
 * @param cellSize the cell pixel size for the size queries. Each [TerminalEmulator.resize] replaces it.
 * @throws IllegalArgumentException if the engine rejects [snapshot], for example a snapshot of another engine build.
 * @throws IllegalStateException if the engine fails the decode for another reason, for example out of memory.
 */
@ApiStatus.Internal
fun restoreTerminalEmulator(snapshot: ByteArray, cellSize: CellPixelSize, progress: TerminalProgress? = null): TerminalEmulator =
  GhosttyTerminalEmulator.restoreFromSnapshot(snapshot, cellSize, progress)
