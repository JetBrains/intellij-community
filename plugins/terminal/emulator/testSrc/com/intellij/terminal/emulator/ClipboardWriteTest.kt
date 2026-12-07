// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.emulator

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.Base64

/**
 * The clipboard writes of the program: OSC 52, OSC 1337 `Copy`, and the write of the Kitty
 * clipboard protocol (OSC 5522). The emulator delivers a write of plain text through
 * [TerminalListener.onClipboardWrite], and a Kitty program gets the answer of the listener
 * as the status of its write.
 */
class ClipboardWriteTest {

  @Test
  fun osc52WritesTheStandardClipboard() = session(20, 5) { session ->
    session.write(osc("52;c;${base64("hello")}"))
    session.assertClipboardWrites(TerminalClipboardWrite(TerminalClipboardLocation.STANDARD, "hello"))
    session.assertScreenLines()
  }

  @Test
  fun osc52ClosedByStWritesTheClipboard() = session(20, 5) { session ->
    session.write(osc("52;c;${base64("hello")}", OscTerminator.ST))
    session.assertClipboardWrites(TerminalClipboardWrite(TerminalClipboardLocation.STANDARD, "hello"))
  }

  @Test
  fun osc52KeepsUnicodeText() = assertKeepsUnicodeText { text -> osc("52;c;${base64(text)}") }

  @Test
  fun osc1337CopyKeepsUnicodeText() = assertKeepsUnicodeText { text -> osc("1337;Copy=:${base64(text)}") }

  @Test
  fun kittyWriteKeepsUnicodeText() = assertKeepsUnicodeText { text -> kittyWrite(kittyData("text/plain", text)) }

  @Test
  fun osc52WritesThePrimarySelection() = session(20, 5) { session ->
    session.write(osc("52;p;${base64("hello")}"))
    session.assertClipboardWrites(TerminalClipboardWrite(TerminalClipboardLocation.PRIMARY, "hello"))
  }

  @Test
  fun osc52WritesTheSelectionClipboard() = session(20, 5) { session ->
    session.write(osc("52;s;${base64("hello")}"))
    session.assertClipboardWrites(TerminalClipboardWrite(TerminalClipboardLocation.SELECTION, "hello"))
  }

  @Test
  fun osc52WithNoLocationWritesTheStandardClipboard() = session(20, 5) { session ->
    session.write(osc("52;;${base64("hello")}"))
    session.assertClipboardWrites(TerminalClipboardWrite(TerminalClipboardLocation.STANDARD, "hello"))
  }

  @Test
  fun osc52WritesLargeText() = session(20, 5) { session ->
    val text = "0123456789abcdef".repeat(64 * 1024) // 1 MiB
    session.write(osc("52;c;${base64(text)}"))
    session.assertClipboardWrites(TerminalClipboardWrite(TerminalClipboardLocation.STANDARD, text))
  }

  // xterm permits several locations. The parser of the library takes one character only.
  @Test
  fun osc52WithTwoLocationsWritesNothing() = session(20, 5) { session ->
    session.write(osc("52;pc;${base64("hello")}"))
    session.assertClipboardWrites()
  }

  // In xterm, `q` is the secondary selection and a digit is a cut buffer. The library has
  // the standard clipboard for each location that is not `p` or `s`, and it does not pass the letter.
  @Test
  fun osc52WithAnotherXtermLocationWritesTheStandardClipboard() = session(20, 5) { session ->
    for (location in listOf("q", "0", "7")) {
      session.write(osc("52;$location;${base64(location)}"))
    }
    session.assertClipboardWrites(
      TerminalClipboardWrite(TerminalClipboardLocation.STANDARD, "q"),
      TerminalClipboardWrite(TerminalClipboardLocation.STANDARD, "0"),
      TerminalClipboardWrite(TerminalClipboardLocation.STANDARD, "7"),
    )
  }

  @Test
  fun osc52WithNoPayloadClearsTheClipboard() = session(20, 5) { session ->
    session.write(osc("52;c;"))
    session.assertClipboardWrites(TerminalClipboardWrite(TerminalClipboardLocation.STANDARD, null))
  }

  @Test
  fun osc52WithInvalidBase64WritesNothing() = session(20, 5) { session ->
    session.write(osc("52;c;not*base64"))
    session.assertClipboardWrites()
  }

  @Test
  fun osc52QueryWritesNothingAndGetsNoReply() = session(20, 5) { session ->
    session.write(osc("52;c;?"))
    session.assertClipboardWrites()
    session.assertResponses()
  }

  @Test
  fun osc1337CopyWritesTheStandardClipboard() = session(20, 5) { session ->
    session.write(osc("1337;Copy=:${base64("hello")}"))
    session.assertClipboardWrites(TerminalClipboardWrite(TerminalClipboardLocation.STANDARD, "hello"))
  }

  // The library keeps `Copy=:` and the base64 of an OSC 1337 in a buffer of 2048 bytes.
  @Test
  fun osc1337CopyWritesTheLongestTextThatFitsItsBuffer() = session(20, 5) { session ->
    val text = "a".repeat(1530) // 2040 base64 characters
    session.write(osc("1337;Copy=:${base64(text)}"))
    session.assertClipboardWrites(TerminalClipboardWrite(TerminalClipboardLocation.STANDARD, text))
  }

  @Test
  fun osc1337CopyLongerThanItsBufferWritesNothing() = session(20, 5) { session ->
    val text = "a".repeat(1533) // 2044 base64 characters
    session.write(osc("1337;Copy=:${base64(text)}"))
    session.assertClipboardWrites()
  }

  @Test
  fun writeWithNoListenerDoesNothing() = session(20, 5) { session ->
    session.emulator.listener = null
    session.write(osc("52;c;${base64("hello")}"))
    session.write("after")
    session.assertClipboardWrites()
    session.assertScreenLines("after")
  }

  @Test
  fun kittyWriteOfPlainTextIsDone() = session(20, 5) { session ->
    session.write(kittyWrite(kittyData("text/plain", "hello")))
    session.assertClipboardWrites(TerminalClipboardWrite(TerminalClipboardLocation.STANDARD, "hello"))
    session.assertResponses(kittyStatus("DONE"))
  }

  @Test
  fun kittyWriteWithAliasesOfPlainTextIsDone() = session(20, 5) { session ->
    session.write(kittyWrite(kittyData("text/plain", "hello"), kittyAlias("text/plain", "TEXT UTF8_STRING")))
    session.assertClipboardWrites(TerminalClipboardWrite(TerminalClipboardLocation.STANDARD, "hello"))
    session.assertResponses(kittyStatus("DONE"))
  }

  @Test
  fun kittyWriteAcceptsPlainTextNameWithParameter() = session(20, 5) { session ->
    session.write(kittyWrite(kittyData("text/plain", "hello"), kittyData("text/plain; charset=UTF-8", "hello")))
    session.assertClipboardWrites(TerminalClipboardWrite(TerminalClipboardLocation.STANDARD, "hello"))
    session.assertResponses(kittyStatus("DONE"))
  }

  // The rule needs an entry with the exact name `text/plain`.
  @Test
  fun kittyWriteOfPlainTextNameWithParameterAloneIsRefused() = session(20, 5) { session ->
    session.write(kittyWrite(kittyData("text/plain; charset=UTF-8", "hello")))
    session.assertClipboardWrites()
    session.assertResponses(kittyStatus("ENOSYS"))
  }

  @Test
  fun kittyWriteWithWhiteSpaceInsideTheTypeNameIsRefused() = session(20, 5) { session ->
    session.write(kittyWrite(kittyData("te xt/plain", "hello")))
    session.assertClipboardWrites()
    session.assertResponses(kittyStatus("ENOSYS"))
  }

  @Test
  fun deniedKittyWriteGetsEperm() = session(20, 5) { session ->
    session.clipboardWriteResult = TerminalClipboardWriteResult.DENIED
    session.write(kittyWrite(kittyData("text/plain", "hello")))
    session.assertResponses(kittyStatus("EPERM"))
  }

  @Test
  fun unsupportedKittyWriteGetsEnosys() = session(20, 5) { session ->
    session.clipboardWriteResult = TerminalClipboardWriteResult.UNSUPPORTED
    session.write(kittyWrite(kittyData("text/plain", "hello")))
    session.assertResponses(kittyStatus("ENOSYS"))
  }

  @Test
  fun kittyWriteOfPlainTextAndHtmlIsRefusedAsAWhole() = session(20, 5) { session ->
    session.write(kittyWrite(kittyData("text/plain", "hello"), kittyData("text/html", "<b>hello</b>")))
    session.assertClipboardWrites()
    session.assertResponses(kittyStatus("ENOSYS"))
  }

  // The same bytes do not make the HTML entry an alias of the text.
  @Test
  fun kittyWriteOfPlainTextAndHtmlWithTheSameBytesIsRefused() = session(20, 5) { session ->
    session.write(kittyWrite(kittyData("text/plain", "hello"), kittyData("text/html", "hello")))
    session.assertClipboardWrites()
    session.assertResponses(kittyStatus("ENOSYS"))
  }

  @Test
  fun kittyWriteOfInvalidUtf8GetsEinval() = session(20, 5) { session ->
    session.write(kittyWrite(kittyPacket("type=wdata:mime=${base64("text/plain")};$INVALID_UTF8_BASE64")))
    session.assertClipboardWrites()
    session.assertResponses(kittyStatus("EINVAL"))
  }

  @Test
  fun osc52WithInvalidUtf8WritesNothing() = session(20, 5) { session ->
    session.write(osc("52;c;$INVALID_UTF8_BASE64"))
    session.assertClipboardWrites()
  }

  @Test
  fun kittyWriteOfHtmlOnlyIsRefused() = session(20, 5) { session ->
    session.write(kittyWrite(kittyData("text/html", "<b>hello</b>")))
    session.assertClipboardWrites()
    session.assertResponses(kittyStatus("ENOSYS"))
  }

  @Test
  fun kittyWriteWithNoListenerGetsEperm() = session(20, 5) { session ->
    val responses = ArrayList<String>()
    session.emulator.listener = object : TerminalListener {
      override fun onRespondToHost(data: ByteArray) {
        responses.add(String(data, Charsets.UTF_8))
      }
    }
    session.write(kittyWrite(kittyData("text/plain", "hello")))
    session.assertClipboardWrites()
    assertThat(responses).containsExactly(kittyStatus("EPERM"))
  }
}

/**
 * UTF-8 texts that a decoder can damage: each length of a UTF-8 sequence, a surrogate
 * pair, a character sequence that a normalization changes, and control characters.
 */
private val UNICODE_TEXTS: List<String> = listOf(
  "héllo ✓", // sequences of 2 and 3 bytes
  "Привет, мир",
  "日本語 中文 한국어",
  "שלום مرحبا", // right-to-left
  "😀 \uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67 \uD83C\uDDFA\uD83C\uDDF8", // 4 bytes, a ZWJ sequence, a flag
  "\uDBFF\uDFFF", // U+10FFFF, the last code point
  "e\u0301 \u00E9", // "é" as two code points and as one: no normalization
  "\uFEFFtext", // a byte order mark stays in the text
  "\uFFFD", // a valid U+FFFD is not a decoding error
  "one\ntwo\r\nthree\tend\n",
  "a\u0000b\u001Bc\u0007d", // NUL, ESC and BEL are text inside the base64
)

/**
 * Checks that the listener gets each of [UNICODE_TEXTS] unchanged. [sequence] returns
 * the escape sequence that writes its text to the standard clipboard.
 */
private fun assertKeepsUnicodeText(sequence: (String) -> String) {
  for (text in UNICODE_TEXTS) {
    session(20, 5) { session ->
      session.write(sequence(text))
      session.assertClipboardWrites(TerminalClipboardWrite(TerminalClipboardLocation.STANDARD, text))
    }
  }
}

/** The base64 of "a", the byte 0xFF, "b". No UTF-8 text has the byte 0xFF. */
private val INVALID_UTF8_BASE64: String = Base64.getEncoder().encodeToString(byteArrayOf('a'.code.toByte(), 0xFF.toByte(), 'b'.code.toByte()))

/** A Kitty clipboard write: the start packet, [packets], and the packet that commits the write. */
private fun kittyWrite(vararg packets: String): String {
  return kittyPacket("type=write") + packets.joinToString("") + kittyPacket("type=wdata")
}

/** A data packet of a Kitty clipboard write with the content [data] of the MIME type [mime]. */
private fun kittyData(mime: String, data: String): String = kittyPacket("type=wdata:mime=${base64(mime)};${base64(data)}")

/** An alias packet of a Kitty clipboard write: each name in [aliases] gets the content of [mime]. */
private fun kittyAlias(mime: String, aliases: String): String = kittyPacket("type=walias:mime=${base64(mime)};${base64(aliases)}")

private fun kittyPacket(body: String): String = osc("5522;$body", OscTerminator.ST)

/** The reply of the terminal to a Kitty clipboard write. */
private fun kittyStatus(status: String): String = kittyPacket("type=write:status=$status")
