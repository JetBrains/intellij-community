// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.emulator.impl.ghostty

// @spec community/plugins/terminal/openspec/specs/clipboard-protocols/spec.md

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.terminal.emulator.TerminalClipboardLocation
import com.intellij.terminal.emulator.TerminalClipboardWrite
import com.intellij.terminal.emulator.TerminalClipboardWriteResult
import com.intellij.terminal.emulator.TerminalListener
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyClipboardLocation
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyClipboardWriteResult
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.C_BOOL
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.C_BYTE
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.C_INT
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.C_LONG
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.C_PTR
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.STRING
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyLayouts.STRING_OFF_LEN
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyResult
import com.intellij.terminal.emulator.impl.ghostty.bindings.GhosttyTerminalOption
import com.intellij.terminal.emulator.impl.ghostty.bindings.LibGhosttyVt
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.invoke.MethodHandle
import java.lang.invoke.MethodHandles
import java.nio.charset.CharacterCodingException
import java.util.Locale

/**
 * Passes the clipboard writes of the program to [TerminalListener.onClipboardWrite] and
 * replies with the answer of the listener.
 *
 * The library sends the writes of three protocols to one callback: OSC 52, OSC 1337 `Copy`,
 * and the Kitty clipboard protocol (OSC 5522). Only OSC 5522 reports the reply to the program.
 *
 * The class accepts plain text only. A request is plain text when it has a `text/plain`
 * entry, and each other entry has a name of plain text and the same bytes, as a Kitty
 * alias of `text/plain` has. Any other request with content gets `UNSUPPORTED` as
 * a whole, because all entries of a request must reach the clipboard together.
 * Text that is not valid UTF-8 gets `INVALID_DATA`.
 *
 * Not thread-safe: it follows the emulator's single-threaded contract.
 *
 * @param listenerSupplier returns the current listener of the emulator. With no listener, each
 *   write gets `DENIED`.
 */
internal class GhosttyClipboardWrite(private val listenerSupplier: () -> TerminalListener?) {
  // The `GhosttyClipboardWriteReply` of each reply. The library reads it only during the reply call.
  private lateinit var reply: MemorySegment

  /**
   * Installs the clipboard write callback on [terminal], and sets the size limit of a Kitty
   * clipboard write to [MAX_KITTY_WRITE_BYTES]. The upcall stub lives in [arena].
   *
   * @throws IllegalStateException if the library rejects the callback or the limit.
   * @throws RuntimeException if the stub cannot be created or a native call fails.
   */
  fun install(terminal: MemorySegment, arena: Arena) {
    installCallback(terminal, arena)
    setKittyWriteLimit(terminal)
  }

  private fun installCallback(terminal: MemorySegment, arena: Arena) {
    val result = try {
      reply = arena.allocate(REPLY)
      reply.set(C_LONG, OFF_REPLY_SIZE, REPLY.byteSize())
      val handle = MethodHandles.lookup().bind(this, "onWrite", WRITE_DESC.toMethodType())
      val stub = Linker.nativeLinker().upcallStub(handle, WRITE_DESC, arena)
      LibGhosttyVt.terminalSet(terminal, GhosttyTerminalOption.CLIPBOARD_WRITE.code, stub)
    }
    catch (t: Throwable) {
      rethrowControlFlowException(t)
      throw RuntimeException("installing CLIPBOARD_WRITE callback failed", t)
    }
    if (result != GhosttyResult.SUCCESS) {
      throw IllegalStateException("ghostty_terminal_set(CLIPBOARD_WRITE) returned $result")
    }
  }

  private fun setKittyWriteLimit(terminal: MemorySegment) {
    val result = try {
      Arena.ofConfined().use { confined ->
        val limit = confined.allocate(C_LONG) // size_t*; the library reads the value during the call and keeps no pointer
        limit.set(C_LONG, 0L, MAX_KITTY_WRITE_BYTES)
        LibGhosttyVt.terminalSet(terminal, GhosttyTerminalOption.CLIPBOARD_WRITE_MAX_BYTES.code, limit)
      }
    }
    catch (t: Throwable) {
      rethrowControlFlowException(t)
      throw RuntimeException("setting CLIPBOARD_WRITE_MAX_BYTES failed", t)
    }
    if (result != GhosttyResult.SUCCESS) {
      throw IllegalStateException("ghostty_terminal_set(CLIPBOARD_WRITE_MAX_BYTES) returned $result")
    }
  }

  /**
   * Invoked from native code when the program writes a clipboard. [write] points at a
   * borrowed `GhosttyClipboardWrite` that is valid only for this call. Replies before it
   * returns, because a return without a reply denies the write.
   *
   * Never throws: an exception thrown out of an FFM upcall terminates the JVM.
   */
  @Suppress("unused", "UNUSED_PARAMETER")
  private fun onWrite(terminal: MemorySegment, userdata: MemorySegment, write: MemorySegment) {
    try {
      val request = write.reinterpret(WRITE.byteSize())
      val result = try {
        process(request)
      }
      catch (t: Throwable) {
        // No rethrow, not even of a control flow exception: it would escape the upcall.
        logFailure("Failed to handle a clipboard write of the terminal program", t)
        GhosttyClipboardWriteResult.IO_ERROR
      }
      reply.set(C_INT, OFF_REPLY_RESULT, result.code)
      REPLY_FN.invokeExact(request.get(C_PTR, OFF_WRITE_REPLY), request, reply)
    }
    catch (t: Throwable) {
      logFailure("Failed to reply to a clipboard write of the terminal program", t)
    }
  }

  private fun process(request: MemorySegment): GhosttyClipboardWriteResult {
    val listener = listenerSupplier() ?: return GhosttyClipboardWriteResult.DENIED
    val location = GhosttyClipboardLocation.of(request.get(C_INT, OFF_WRITE_LOCATION))
                   ?: return GhosttyClipboardWriteResult.UNSUPPORTED
    val count = request.get(C_LONG, OFF_WRITE_CONTENTS_LEN)
    val text = if (count == 0L) {
      null // No entry means "clear the clipboard".
    }
    else {
      val contents = request.get(C_PTR, OFF_WRITE_CONTENTS).reinterpret(count * CONTENT.byteSize())
      val bytes = findPlainText(contents, count) ?: return GhosttyClipboardWriteResult.UNSUPPORTED
      decodeUtf8(bytes) ?: return GhosttyClipboardWriteResult.INVALID_DATA
    }
    return when (listener.onClipboardWrite(TerminalClipboardWrite(location.toApi(), text))) {
      TerminalClipboardWriteResult.ACCEPTED -> GhosttyClipboardWriteResult.SUCCESS
      TerminalClipboardWriteResult.DENIED -> GhosttyClipboardWriteResult.DENIED
      TerminalClipboardWriteResult.UNSUPPORTED -> GhosttyClipboardWriteResult.UNSUPPORTED
    }
  }

  /**
   * Returns the bytes of the text of [contents], an array of [count]
   * `GhosttyClipboardContent`, or null if the request is not plain text.
   */
  private fun findPlainText(contents: MemorySegment, count: Long): MemorySegment? {
    var text: MemorySegment? = null
    for (index in 0 until count) {
      val mime = readString(contents, index * CONTENT.byteSize() + OFF_CONTENT_MIME)
      val name = normalizeName(String(mime.toArray(C_BYTE), Charsets.UTF_8))
      // The same bytes do not make an entry plain text: an HTML entry can hold them too.
      if (name !in PLAIN_TEXT_NAMES) return null
      if (text == null && name == TEXT_PLAIN) {
        text = readString(contents, index * CONTENT.byteSize() + OFF_CONTENT_DATA)
      }
    }
    if (text == null) return null
    for (index in 0 until count) {
      val data = readString(contents, index * CONTENT.byteSize() + OFF_CONTENT_DATA)
      if (data.byteSize() != text.byteSize() || data.mismatch(text) != -1L) return null
    }
    return text
  }

  /**
   * Returns [name] in the form of [PLAIN_TEXT_NAMES]: in lower case and with no white
   * space around `;` and `=`. So `text/plain; charset=UTF-8` is equal to
   * `text/plain;charset=utf-8`. White space in any other place stays, and such a name
   * is not a name of plain text.
   */
  private fun normalizeName(name: String): String = name.replace(PARAMETER_SEPARATOR, "$1").lowercase(Locale.ROOT)

  /**
   * Returns the text of [bytes], or null if they are not valid UTF-8.
   *
   * The text of each protocol is UTF-8. The Kitty clipboard protocol defines `text/plain`
   * as UTF-8. OSC 52 and OSC 1337 `Copy` name no encoding, but the programs send UTF-8,
   * and the other terminals read the bytes as UTF-8 too.
   */
  private fun decodeUtf8(bytes: MemorySegment): String? {
    return try {
      // A new decoder reports a malformed input. `String(bytes)` replaces it with U+FFFD,
      // and then the clipboard gets a text that the program did not send.
      Charsets.UTF_8.newDecoder().decode(bytes.asByteBuffer()).toString()
    }
    catch (_: CharacterCodingException) {
      // OSC 52 and OSC 1337 report no status, so the log is the only trace of the refusal.
      LOG.debug { "Refused a clipboard write of the terminal program: ${bytes.byteSize()} bytes are not valid UTF-8" }
      null
    }
  }

  /** Returns the bytes of the `GhosttyString` at [offset] of [struct], with no copy. */
  private fun readString(struct: MemorySegment, offset: Long): MemorySegment {
    val length = struct.get(C_LONG, offset + STRING_OFF_LEN)
    return struct.get(C_PTR, offset).reinterpret(length)
  }

  private fun logFailure(message: String, t: Throwable) {
    try {
      LOG.warn(message, t)
    }
    catch (_: Throwable) {
      // The caller is an upcall, so nothing may escape, also not a failure of the logger.
    }
  }

  companion object {
    /**
     * The largest decoded size of one Kitty clipboard write. It equals the limit that the
     * parser of the library has for one OSC 52 sequence.
     */
    const val MAX_KITTY_WRITE_BYTES: Long = 8L * 1024 * 1024

    // `GhosttyTerminalClipboardWriteFn` (terminal.h):
    // `void(terminal, userdata, const GhosttyClipboardWrite* write)`.
    private val WRITE_DESC: FunctionDescriptor = FunctionDescriptor.ofVoid(C_PTR, C_PTR, C_PTR)

    /**
     * `GhosttyClipboardWrite` (terminal.h, frozen layout, 64 bytes, align 8):
     * `GhosttyClipboardLocation location; const GhosttyClipboardContent* contents;
     * size_t contents_len; GhosttyString name; bool granted; bool can_remember;
     * const void* ctx; GhosttyClipboardWriteReplyFn reply;`.
     */
    val WRITE: MemoryLayout = MemoryLayout.structLayout(
      C_INT.withName("location"),
      MemoryLayout.paddingLayout(4L),
      C_PTR.withName("contents"),
      C_LONG.withName("contents_len"),
      STRING.withName("name"),
      C_BOOL.withName("granted"),
      C_BOOL.withName("can_remember"),
      MemoryLayout.paddingLayout(6L),
      C_PTR.withName("ctx"),
      C_PTR.withName("reply"),
    )
    const val OFF_WRITE_LOCATION: Long = 0L
    const val OFF_WRITE_CONTENTS: Long = 8L
    const val OFF_WRITE_CONTENTS_LEN: Long = 16L
    const val OFF_WRITE_REPLY: Long = 56L

    /**
     * `GhosttyClipboardContent` (terminal.h, frozen layout, 32 bytes, align 8):
     * `GhosttyString mime; GhosttyString data;`.
     */
    val CONTENT: MemoryLayout = MemoryLayout.structLayout(
      STRING.withName("mime"),
      STRING.withName("data"),
    )
    const val OFF_CONTENT_MIME: Long = 0L
    const val OFF_CONTENT_DATA: Long = 16L

    /**
     * `GhosttyClipboardWriteReply` (terminal.h, sized struct, 16 bytes, align 8):
     * `size_t size; GhosttyClipboardWriteResult result; bool remember;`.
     */
    val REPLY: MemoryLayout = MemoryLayout.structLayout(
      C_LONG.withName("size"),
      C_INT.withName("result"),
      C_BOOL.withName("remember"),
      MemoryLayout.paddingLayout(3L),
    )
    const val OFF_REPLY_SIZE: Long = 0L
    const val OFF_REPLY_RESULT: Long = 8L

    private val PARAMETER_SEPARATOR: Regex = Regex("[ \\t]*([;=])[ \\t]*")

    private const val TEXT_PLAIN: String = "text/plain"

    // The names of plain text in UTF-8: the MIME type, and the X11 targets that a Kitty
    // alias gives it. In the form that [normalizeName] returns.
    private val PLAIN_TEXT_NAMES: Set<String> = setOf(TEXT_PLAIN, "text/plain;charset=utf-8", "utf8_string", "text", "string")

    // `GhosttyClipboardWriteReplyFn` (terminal.h), called through the pointer in `GhosttyClipboardWrite.reply`:
    // `void(const GhosttyClipboardWrite* write, const GhosttyClipboardWriteReply* reply)`.
    private val REPLY_FN: MethodHandle by lazy {
      Linker.nativeLinker().downcallHandle(FunctionDescriptor.ofVoid(C_PTR, C_PTR))
    }

    private val LOG: Logger = logger<GhosttyClipboardWrite>()

    private fun GhosttyClipboardLocation.toApi(): TerminalClipboardLocation = when (this) {
      GhosttyClipboardLocation.STANDARD -> TerminalClipboardLocation.STANDARD
      GhosttyClipboardLocation.SELECTION -> TerminalClipboardLocation.SELECTION
      GhosttyClipboardLocation.PRIMARY -> TerminalClipboardLocation.PRIMARY
    }
  }
}
