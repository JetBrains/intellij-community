// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.backend.vcs

import com.intellij.openapi.util.text.StringUtil

/**
 * Finds the words that have the shape of a Git commit hash: 7 to 64 hexadecimal digits with at least one digit and
 * one letter.
 *
 * A digit-only word is not a hash, and a letter-only word is not a hash. A hex word inside a longer token, like a path, a URL, a UUID or `0x1f2e3d4c`, is
 * not a hash. A Java identity hash after `@`, like `java.lang.Object@5e2de80c`, is not a hash.
 *
 * The scan reads each character once and allocates nothing for a line without a hash. It stops after
 * [MAX_HASHES_PER_LINE] hashes.
 */
internal object TerminalCommitHashShape {
  private const val MIN_LENGTH = 7
  private const val MAX_LENGTH = 64
  const val MAX_HASHES_PER_LINE: Int = 100

  fun find(line: CharSequence): List<IntRange> {
    var result: MutableList<IntRange>? = null
    var i = 0
    while (i < line.length) {
      if (!StringUtil.isHexDigit(line[i])) {
        i++
        continue
      }
      val start = i
      var hasDigit = false
      var hasLetter = false
      while (i < line.length && StringUtil.isHexDigit(line[i])) {
        if (line[i] > '9') hasLetter = true else hasDigit = true
        i++
      }
      if (hasDigit && hasLetter && i - start in MIN_LENGTH..MAX_LENGTH && isWordStart(line, start) && isWordEnd(line, i)) {
        val ranges = result ?: ArrayList<IntRange>().also { result = it }
        ranges.add(start until i)
        if (ranges.size == MAX_HASHES_PER_LINE) break
      }
    }
    return result ?: emptyList()
  }

  /**
   * No word character, path separator, `#`, `:`, `-` or `@` before the word, and no `.` after a word character.
   * The `@` rule rejects a Java identity hash, like `java.lang.Object@5e2de80c`.
   */
  private fun isWordStart(line: CharSequence, start: Int): Boolean {
    if (start == 0) return true
    val before = line[start - 1]
    if (isWordChar(before) || before in "/\\#:-@") return false
    return !(before == '.' && start >= 2 && isWordChar(line[start - 2]))
  }

  /** No word character, path separator or `-` after the word, and no `.` before a word character. */
  private fun isWordEnd(line: CharSequence, end: Int): Boolean {
    if (end == line.length) return true
    val after = line[end]
    if (isWordChar(after) || after in "/\\-") return false
    return !(after == '.' && end + 1 < line.length && isWordChar(line[end + 1]))
  }

  /** A letter or a digit of any script, or `_`. */
  private fun isWordChar(c: Char): Boolean = c.isLetterOrDigit() || c == '_'
}
