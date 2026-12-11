// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view

import java.util.TreeMap

/**
 * The largest font size in em of each tall logical line, sorted by the line, see [LineRooms].
 * Thread-safe.
 */
internal class LineFontSizes private constructor(private val lines: IntArray, private val ems: FloatArray) {
  val size: Int
    get() = lines.size

  fun line(index: Int): Int {
    return lines[index]
  }

  fun em(index: Int): Float {
    return ems[index]
  }

  /**
   * Gives the font sizes in em after a change of the lines from [firstLine] to [lastLine].
   * The lines before the change keep their font sizes in em, and the lines after it move by [lineDelta].
   * The font sizes in em of the changed lines come from [replacement], with the lines after the change.
   * When nothing changes, it gives this instance.
   */
  fun replace(firstLine: Int, lastLine: Int, lineDelta: Int, replacement: TreeMap<Int, Float>): LineFontSizes {
    val prefixEnd = firstIndexAtOrAfter(firstLine)
    val suffixStart = firstIndexAtOrAfter(lastLine + 1)
    if (lineDelta == 0 && hasEntries(prefixEnd, suffixStart, replacement)) {
      return this
    }
    val suffixSize = lines.size - suffixStart
    val size = prefixEnd + replacement.size + suffixSize
    val newLines = IntArray(size)
    val newEms = FloatArray(size)
    lines.copyInto(newLines, 0, 0, prefixEnd)
    ems.copyInto(newEms, 0, 0, prefixEnd)
    var index = prefixEnd
    for ([line, em] in replacement) {
      newLines[index] = line
      newEms[index] = em
      index++
    }
    for (i in suffixStart until lines.size) {
      newLines[index] = lines[i] + lineDelta
      newEms[index] = ems[i]
      index++
    }
    return LineFontSizes(newLines, newEms)
  }

  /**
   * Gives the index of the first tall line at or after [line].
   */
  fun firstIndexAtOrAfter(line: Int): Int {
    return firstIndexAtOrAfter(lines, line)
  }

  /**
   * Tells whether a tall line lies from [firstLine] to [lastLine].
   */
  fun hasLineIn(firstLine: Int, lastLine: Int): Boolean {
    return firstIndexAtOrAfter(firstLine) < firstIndexAtOrAfter(lastLine + 1)
  }

  /**
   * Tells whether the entries from [start] until [end] have the lines and the font sizes in em of [replacement].
   */
  private fun hasEntries(start: Int, end: Int, replacement: TreeMap<Int, Float>): Boolean {
    if (end - start != replacement.size) {
      return false
    }
    var index = start
    for ([line, em] in replacement) {
      if (lines[index] != line || ems[index] != em) {
        return false
      }
      index++
    }
    return true
  }

  companion object {
    fun of(ems: TreeMap<Int, Float>): LineFontSizes {
      val lines = IntArray(ems.size)
      val values = FloatArray(ems.size)
      var index = 0
      for ([line, em] in ems) {
        lines[index] = line
        values[index] = em
        index++
      }
      return LineFontSizes(lines, values)
    }
  }
}
