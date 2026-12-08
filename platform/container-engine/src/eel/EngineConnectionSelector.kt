// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel

import com.intellij.platform.containerEngine.EngineConnectionKey
import com.intellij.platform.containerEngine.eel.ContainerEelPathSyntax.ESCAPED_ESCAPE_CHAR
import com.intellij.platform.containerEngine.eel.ContainerEelPathSyntax.ESCAPE_CHAR
import org.jetbrains.annotations.ApiStatus
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * Encodes and decodes the selector that holds the key of an engine connection: `c~<escaped connection key>`.
 *
 * The encoded form is one path segment on Unix and on Windows:
 * - A lowercase ASCII letter, a digit, `-` and `_` stay as they are.
 * - The escape character `~` becomes `~~`, as in the other selector kinds.
 * - Each other UTF-8 byte becomes `~` and two lowercase hex digits. This includes an uppercase letter,
 *   because Windows compares paths without case.
 *
 * Each connection key has exactly one encoded form. The decoder rejects each other form.
 *
 * **Examples:**
 * - `local-desktop-linux` → `c~local-desktop-linux`
 * - `local-My Engine` → `c~local-~4dy~20~45ngine`
 * - `a~b/c` → `c~a~~b~2fc`
 */
@ApiStatus.Internal
object EngineConnectionSelector {
  /** The prefix of the selector. No legacy Docker selector starts with it. */
  const val PREFIX: String = "c~"

  /** Returns true when [selector] has the prefix of this selector kind. The rest of [selector] can still be invalid. */
  fun hasPrefix(selector: String): Boolean = selector.startsWith(PREFIX)

  /**
   * Returns the selector for [key].
   *
   * @throws IllegalArgumentException when the key is empty.
   */
  fun encode(key: EngineConnectionKey): String {
    require(key.value.isNotEmpty()) { "Engine connection key cannot be empty" }
    return PREFIX + escape(key.value)
  }

  /**
   * Returns the connection key of [selector], or null when [selector] is not the canonical form of this selector kind.
   */
  fun decode(selector: String): EngineConnectionKey? {
    if (!hasPrefix(selector)) return null
    val escaped = selector.substring(PREFIX.length)
    val value = unescape(escaped) ?: return null
    if (value.isEmpty() || escape(value) != escaped) return null
    return EngineConnectionKey(value)
  }

  private fun isUnescaped(char: Char): Boolean = char in 'a'..'z' || char in '0'..'9' || char == '-' || char == '_'

  private fun escape(value: String): String = buildString {
    for (byte in value.toByteArray(Charsets.UTF_8)) {
      val char = (byte.toInt() and 0xFF).toChar()
      when {
        char == ESCAPE_CHAR -> append(ESCAPED_ESCAPE_CHAR)
        isUnescaped(char) -> append(char)
        else -> append(ESCAPE_CHAR).append(HEX_DIGITS[(byte.toInt() shr 4) and 0xF]).append(HEX_DIGITS[byte.toInt() and 0xF])
      }
    }
  }

  private fun unescape(escaped: String): String? {
    val bytes = ByteBuffer.allocate(escaped.length)
    var i = 0
    while (i < escaped.length) {
      val char = escaped[i]
      when {
        char != ESCAPE_CHAR -> {
          if (!isUnescaped(char)) return null
          bytes.put(char.code.toByte())
          i++
        }
        i + 1 < escaped.length && escaped[i + 1] == ESCAPE_CHAR -> {
          bytes.put(ESCAPE_CHAR.code.toByte())
          i += 2
        }
        i + 2 < escaped.length -> {
          val high = HEX_DIGITS.indexOf(escaped[i + 1])
          val low = HEX_DIGITS.indexOf(escaped[i + 2])
          if (high == -1 || low == -1) return null
          bytes.put(((high shl 4) or low).toByte())
          i += 3
        }
        else -> return null
      }
    }
    bytes.flip()
    val decoder = Charsets.UTF_8.newDecoder()
      .onMalformedInput(CodingErrorAction.REPORT)
      .onUnmappableCharacter(CodingErrorAction.REPORT)
    return try {
      decoder.decode(bytes).toString()
    }
    catch (_: CharacterCodingException) {
      null
    }
  }

  private const val HEX_DIGITS: String = "0123456789abcdef"
}
