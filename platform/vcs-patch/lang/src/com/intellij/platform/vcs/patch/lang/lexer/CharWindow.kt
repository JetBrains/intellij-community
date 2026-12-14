// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.lexer

import com.intellij.util.text.CharArrayUtil

/**
 * Reads the chars of a buffer through a window, so a char access costs no tree walk of an `ImmutableText`.
 * The window gets its chars with [CharArrayUtil.getChars], in one bulk copy for each window.
 * A buffer backed by an array is read directly.
 */
internal class CharWindow {
  private var buffer: CharSequence = ""
  private var bufferEnd = 0
  private var array: CharArray? = null
  private var window: CharArray? = null
  private var windowStart = 0
  private var windowEnd = 0

  fun reset(buffer: CharSequence, bufferEnd: Int) {
    this.buffer = buffer
    this.bufferEnd = bufferEnd
    array = CharArrayUtil.fromSequenceWithoutCopying(buffer)
    windowStart = 0
    windowEnd = 0
  }

  operator fun get(index: Int): Char {
    array?.let { return it[index] }
    if (index < windowStart || index >= windowEnd) fill(index)
    return window!![index - windowStart]
  }

  private fun fill(index: Int) {
    val window = window ?: CharArray(WINDOW_SIZE).also { window = it }
    windowStart = index
    windowEnd = minOf(index + window.size, bufferEnd)
    CharArrayUtil.getChars(buffer, window, index, 0, windowEnd - index)
  }
}

private const val WINDOW_SIZE = 4096
