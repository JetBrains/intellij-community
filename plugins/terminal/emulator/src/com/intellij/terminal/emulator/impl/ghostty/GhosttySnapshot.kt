// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.emulator.impl.ghostty

// @spec community/plugins/terminal/openspec/specs/persistent-sessions/spec.md

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.C_BYTE
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.C_INT
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.C_LONG
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.C_PTR
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyResult
import com.intellij.terminal.emulator.impl.ghostty.bindings.LibGhosttyVt
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.MemorySegment
import java.lang.invoke.MethodHandle

/**
 * Encodes a native terminal into a snapshot, and decodes a snapshot into a new native terminal (`snapshot.h`).
 *
 * The snapshot format has its own version, and the ABI promise of the library does not cover it.
 * A snapshot has no build id. So decode a snapshot only with the library build that encoded it.
 */
internal object GhosttySnapshot {
  /**
   * Encodes [terminal]. No other call may change [terminal] during the encode.
   * Returns null when the parser is inside an escape sequence, and the continuation tracking of [terminal] does not hold
   * the start of that sequence.
   *
   * @throws IllegalStateException if the library fails the encode for another reason, for example out of memory.
   * @throws RuntimeException if a native call fails.
   */
  fun encode(terminal: MemorySegment): ByteArray? {
    Arena.ofConfined().use { arena ->
      val outPtr = arena.allocate(C_PTR)
      val outLen = arena.allocate(C_LONG)
      val code = try {
        ENCODE_ALLOC.invokeExact(terminal, MemorySegment.NULL, outPtr, outLen) as Int
      }
      catch (t: Throwable) {
        rethrowControlFlowException(t)
        throw RuntimeException("ghostty_snapshot_encode_alloc failed", t)
      }
      // `snapshot.h` gives INVALID_VALUE for this state. `GhosttyResult.of` also maps an unknown code to it, so compare the code.
      if (code == GhosttyResult.INVALID_VALUE.code) return null
      val result = GhosttyResult.of(code)
      check(result == GhosttyResult.SUCCESS) { "ghostty_snapshot_encode_alloc returned $result" }
      val bytes = outPtr.get(C_PTR, 0L)
      val length = outLen.get(C_LONG, 0L)
      try {
        return bytes.reinterpret(length).toArray(C_BYTE)
      }
      finally {
        free(bytes, length)
      }
    }
  }

  /**
   * Decodes [snapshot] into a new native terminal. The caller owns the terminal and frees it with `ghostty_terminal_free`.
   *
   * The terminal has no callbacks, and the library defaults for each option that the snapshot does not carry.
   *
   * @throws IllegalArgumentException if the library rejects [snapshot].
   * @throws IllegalStateException if the library fails the decode for another reason, for example out of memory.
   * @throws RuntimeException if a native call fails.
   */
  fun decode(snapshot: ByteArray): MemorySegment {
    Arena.ofConfined().use { arena ->
      // The decoder borrows the source bytes until it is freed.
      val source = arena.allocate(snapshot.size.toLong())
      MemorySegment.copy(snapshot, 0, source, C_BYTE, 0L, snapshot.size)
      val outDecoder = arena.allocate(C_PTR)
      val created = try {
        GhosttyResult.of(DECODER_NEW_BUF.invokeExact(MemorySegment.NULL, outDecoder, source, snapshot.size.toLong()) as Int)
      }
      catch (t: Throwable) {
        rethrowControlFlowException(t)
        throw RuntimeException("ghostty_snapshot_decoder_new_buf failed", t)
      }
      check(created == GhosttyResult.SUCCESS) { "ghostty_snapshot_decoder_new_buf returned $created" }
      val decoder = outDecoder.get(C_PTR, 0L)
      try {
        val outTerminal = arena.allocate(C_PTR)
        val decoded = try {
          GhosttyResult.of(DECODER_DECODE.invokeExact(decoder, outTerminal) as Int)
        }
        catch (t: Throwable) {
          rethrowControlFlowException(t)
          throw RuntimeException("ghostty_snapshot_decoder_decode failed", t)
        }
        require(decoded != GhosttyResult.INVALID_VALUE) { "ghostty_snapshot_decoder_decode rejected the snapshot" }
        check(decoded == GhosttyResult.SUCCESS) { "ghostty_snapshot_decoder_decode returned $decoded" }
        return outTerminal.get(C_PTR, 0L)
      }
      finally {
        decoderFree(decoder)
      }
    }
  }

  /** `ghostty_free` with the default allocator. */
  private fun free(ptr: MemorySegment, len: Long) {
    FREE.invokeExact(MemorySegment.NULL, ptr, len)
  }

  private fun decoderFree(decoder: MemorySegment) {
    DECODER_FREE.invokeExact(decoder)
  }

  // `GhosttyResult ghostty_snapshot_encode_alloc(GhosttyTerminal, const GhosttyAllocator*, uint8_t** out_ptr, size_t* out_len)`
  private val ENCODE_ALLOC: MethodHandle by lazy {
    LibGhosttyVt.downcall("ghostty_snapshot_encode_alloc", FunctionDescriptor.of(C_INT, C_PTR, C_PTR, C_PTR, C_PTR))
  }

  // `void ghostty_free(const GhosttyAllocator*, uint8_t* ptr, size_t len)`
  private val FREE: MethodHandle by lazy {
    LibGhosttyVt.downcall("ghostty_free", FunctionDescriptor.ofVoid(C_PTR, C_PTR, C_LONG))
  }

  // `GhosttyResult ghostty_snapshot_decoder_new_buf(const GhosttyAllocator*, GhosttySnapshotDecoder*, const uint8_t* ptr, size_t len)`
  private val DECODER_NEW_BUF: MethodHandle by lazy {
    LibGhosttyVt.downcall("ghostty_snapshot_decoder_new_buf", FunctionDescriptor.of(C_INT, C_PTR, C_PTR, C_PTR, C_LONG))
  }

  // `GhosttyResult ghostty_snapshot_decoder_decode(GhosttySnapshotDecoder, GhosttyTerminal*)`
  private val DECODER_DECODE: MethodHandle by lazy {
    LibGhosttyVt.downcall("ghostty_snapshot_decoder_decode", FunctionDescriptor.of(C_INT, C_PTR, C_PTR))
  }

  // `void ghostty_snapshot_decoder_free(GhosttySnapshotDecoder)`
  private val DECODER_FREE: MethodHandle by lazy {
    LibGhosttyVt.downcall("ghostty_snapshot_decoder_free", FunctionDescriptor.ofVoid(C_PTR))
  }
}
