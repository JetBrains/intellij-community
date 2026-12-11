// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view

import org.jetbrains.annotations.ApiStatus

/**
 * The headroom and the footroom of the tall lines of one editor: the room above and below the text row that larger text needs.
 * See [com.intellij.openapi.editor.impl.EditorLineMetrics], which computes them and publishes them in the [EditorViewSnapshot].
 *
 * The rooms keep the tall lines as visual line ranges, sorted, with the total room before each range.
 * A logical line that a collapsed fold region hides has no range.
 * When a collapsed fold region joins two tall lines on one visual line,
 * that visual line gets the larger headroom and footroom of the two.
 * Its range then belongs to the later logical line.
 * The rooms also keep the logical line of each range and the visual line count of the ranges.
 * A change uses them to update the rooms, see [update].
 * The rooms read the visual lines only from a [VisualLineMapping], so they need no editor.
 *
 * The visual lines belong to the folds and the soft wraps of the editor when the rooms were published.
 * Thread-safe.
 */
@ApiStatus.Internal
class LineRooms private constructor(
  private val logicalLines: IntArray,
  private val firstVisualLines: IntArray,
  private val lastVisualLines: IntArray,
  private val headrooms: IntArray,
  private val footrooms: IntArray,
  internal val visibleLineCount: Int,
) {
  private val heightBefore = IntArray(logicalLines.size)

  init {
    var total = 0
    for (index in logicalLines.indices) {
      heightBefore[index] = total
      val lineCount = lastVisualLines[index] - firstVisualLines[index] + 1
      total += lineCount * (headrooms[index] + footrooms[index])
    }
  }

  /**
   * Gives the headroom and the footroom of [visualLine], and the total room of the visual lines above it.
   */
  fun room(visualLine: Int): VisualLineRoom {
    val index = lastRangeStartingAtOrBefore(visualLine)
    if (index < 0) {
      return VisualLineRoom.NONE
    }
    val roomPerLine = headrooms[index] + footrooms[index]
    if (visualLine > lastVisualLines[index]) {
      val lineCount = lastVisualLines[index] - firstVisualLines[index] + 1
      return VisualLineRoom(heightBefore[index] + lineCount * roomPerLine, 0, 0)
    }
    val before = heightBefore[index] + (visualLine - firstVisualLines[index]) * roomPerLine
    return VisualLineRoom(before, headrooms[index], footrooms[index])
  }

  /**
   * Gives the total room of the visual lines above [visualLine], the same as the `before` of [room].
   */
  fun roomAbove(visualLine: Int): Int {
    val index = lastRangeStartingAtOrBefore(visualLine)
    if (index < 0) {
      return 0
    }
    val lineCount = minOf(visualLine, lastVisualLines[index] + 1) - firstVisualLines[index]
    return heightBefore[index] + lineCount * (headrooms[index] + footrooms[index])
  }

  /**
   * Gives the visual line whose line box holds [y], when each visual line is [lineHeight] high plus its room.
   * The y coordinate starts at 0 at the top of visual line 0, and it counts no insets, inlays or custom fold regions.
   */
  fun visualLineAt(y: Int, lineHeight: Int): Int {
    val index = lastRangeStartingAtOrAbove(y, lineHeight)
    if (index < 0) {
      return y / lineHeight
    }
    val firstLine = firstVisualLines[index]
    val roomPerLine = headrooms[index] + footrooms[index]
    val lineInRange = (y - firstLine * lineHeight - heightBefore[index]) / (lineHeight + roomPerLine)
    if (firstLine + lineInRange <= lastVisualLines[index]) {
      return firstLine + lineInRange
    }
    val lineCount = lastVisualLines[index] - firstLine + 1
    return (y - heightBefore[index] - lineCount * roomPerLine) / lineHeight
  }

  /**
   * Gives a cursor that reads the headroom and the footroom of one visual line after another.
   */
  fun cursor(): Cursor {
    return Cursor()
  }

  /**
   * Gives the rooms after a change of the logical lines from [dirtyFirstLine] to [dirtyLastLine] of the new text.
   * The tall lines of these logical lines get their visual lines from [mapping] again.
   * The tall lines before them keep their visual lines.
   * The tall lines after them move by [lineDelta] logical lines and by the change of the visual line count of [mapping].
   * A document change replaces the old logical lines up to [oldLastLine], and the range must hold the new lines of the change.
   * The range grows to the logical lines that collapsed fold regions join to it, so a shared visual line gets its room again.
   * When nothing changes, it gives this instance.
   */
  internal fun update(
    mapping: VisualLineMapping,
    fontSizes: LineFontSizes,
    dirtyFirstLine: Int,
    dirtyLastLine: Int,
    oldLastLine: Int,
    lineDelta: Int,
    roomOf: (Float) -> LineRoom,
  ): LineRooms {
    requireChangedLinesInRange(dirtyFirstLine, dirtyLastLine, oldLastLine, lineDelta)
    val newVisibleLineCount = mapping.visibleLineCount
    val visualDelta = newVisibleLineCount - visibleLineCount
    val firstLine = mapping.firstJoinedLine(dirtyFirstLine)
    val lastLine = mapping.lastJoinedLine(dirtyLastLine)
    val keptBefore = firstIndexAtOrAfter(logicalLines, firstLine)
    val keptAfter = firstIndexAtOrAfter(logicalLines, lastLine - lineDelta + 1)
    val sizeStart = fontSizes.firstIndexAtOrAfter(firstLine)
    val sizeEnd = fontSizes.firstIndexAtOrAfter(lastLine + 1)
    val unchanged = lineDelta == 0 &&
                    visualDelta == 0 &&
                    keptBefore == keptAfter &&
                    sizeStart == sizeEnd
    if (unchanged) {
      return this
    }
    val builder = Builder(keptBefore + sizeEnd - sizeStart + logicalLines.size - keptAfter)
    for (index in 0 until keptBefore) {
      addRange(builder, index, lineDelta = 0, visualDelta = 0)
    }
    for (index in sizeStart until sizeEnd) {
      builder.addLine(mapping, fontSizes.line(index), roomOf(fontSizes.em(index)))
    }
    for (index in keptAfter until logicalLines.size) {
      addRange(builder, index, lineDelta, visualDelta)
    }
    return builder.build(newVisibleLineCount)
  }

  /**
   * Adds the range at [index] to [builder], moved by [lineDelta] logical lines and by [visualDelta] visual lines.
   */
  private fun addRange(builder: Builder, index: Int, lineDelta: Int, visualDelta: Int) {
    builder.add(
      logicalLine = logicalLines[index] + lineDelta,
      firstVisualLine = firstVisualLines[index] + visualDelta,
      lastVisualLine = lastVisualLines[index] + visualDelta,
      headroom = headrooms[index],
      footroom = footrooms[index],
    )
  }

  private fun requireChangedLinesInRange(dirtyFirstLine: Int, dirtyLastLine: Int, oldLastLine: Int, lineDelta: Int) {
    require(dirtyLastLine >= oldLastLine + lineDelta) {
      "the lines $dirtyFirstLine..$dirtyLastLine miss the changed lines up to ${oldLastLine + lineDelta}"
    }
  }

  /**
   * Gives the index of the last range whose first line box starts at or above [y], or -1 when no range does, see [visualLineAt].
   */
  private fun lastRangeStartingAtOrAbove(y: Int, lineHeight: Int): Int {
    var low = 0
    var high = firstVisualLines.size - 1
    var result = -1
    while (low <= high) {
      val middle = (low + high) ushr 1
      if (firstVisualLines[middle] * lineHeight + heightBefore[middle] <= y) {
        result = middle
        low = middle + 1
      } else {
        high = middle - 1
      }
    }
    return result
  }

  private fun lastRangeStartingAtOrBefore(visualLine: Int): Int {
    var low = 0
    var high = firstVisualLines.size - 1
    var result = -1
    while (low <= high) {
      val middle = (low + high) ushr 1
      if (firstVisualLines[middle] <= visualLine) {
        result = middle
        low = middle + 1
      } else {
        high = middle - 1
      }
    }
    return result
  }

  /**
   * Two rooms are equal when they give each visual line the same headroom and footroom.
   */
  override fun equals(other: Any?): Boolean {
    return other is LineRooms &&
           firstVisualLines.contentEquals(other.firstVisualLines) &&
           lastVisualLines.contentEquals(other.lastVisualLines) &&
           headrooms.contentEquals(other.headrooms) &&
           footrooms.contentEquals(other.footrooms)
  }

  override fun hashCode(): Int {
    return firstVisualLines.contentHashCode()
  }

  /**
   * Reads the headroom and the footroom of one visual line after another.
   * A move to a later visual line passes the ranges between, so a walk over the visual lines costs O(1) for each line.
   * A move to an earlier visual line searches the ranges again.
   * Not thread-safe. Use it only on the thread that created it.
   */
  inner class Cursor internal constructor() {
    private var index = -1 // the last range that starts at or before the visual line, or -1 when no range does
    private var visualLine = NOT_POSITIONED // the visual line of the cursor, or NOT_POSITIONED before the first move
    private var lineHeadroom = 0 // the headroom of the visual line of the cursor
    private var lineFootroom = 0 // the footroom of the visual line of the cursor

    /**
     * Moves the cursor to [visualLine].
     */
    fun moveTo(visualLine: Int) {
      if (visualLine == this.visualLine) {
        return
      }
      if (this.visualLine == NOT_POSITIONED || visualLine < this.visualLine) {
        index = lastRangeStartingAtOrBefore(visualLine)
      } else {
        while (index + 1 < firstVisualLines.size && firstVisualLines[index + 1] <= visualLine) {
          index++
        }
      }
      this.visualLine = visualLine
      if (index >= 0 && visualLine <= lastVisualLines[index]) {
        lineHeadroom = headrooms[index]
        lineFootroom = footrooms[index]
      } else {
        lineHeadroom = 0
        lineFootroom = 0
      }
    }

    /**
     * Gives the headroom of the visual line of the cursor.
     */
    fun headroom(): Int {
      return lineHeadroom
    }

    /**
     * Gives the footroom of the visual line of the cursor.
     */
    fun footroom(): Int {
      return lineFootroom
    }
  }

  /**
   * The headroom and the footroom of one visual line, and the total room of the visual lines above it.
   */
  data class VisualLineRoom(val before: Int, val headroom: Int, val footroom: Int) {
    /**
     * Tells whether the visual line is taller than its text row.
     */
    fun isTallLine(): Boolean {
      return headroom > 0 || footroom > 0
    }

    companion object {
      @JvmField
      val NONE: VisualLineRoom = VisualLineRoom(0, 0, 0)
    }
  }

  /**
   * The headroom and the footroom of each visual line of one logical line.
   */
  internal data class LineRoom(val headroom: Int, val footroom: Int)

  /**
   * The visual lines of the logical lines, as the rooms read them. The rooms read the editor only through this mapping.
   */
  internal interface VisualLineMapping {
    /**
     * The number of logical lines.
     */
    val lineCount: Int

    /**
     * The number of visual lines.
     */
    val visibleLineCount: Int

    /**
     * Tells whether a collapsed fold region hides the logical [line], so that the line has no visual line of its own.
     */
    fun isHidden(line: Int): Boolean

    /**
     * Gives the visual line of the start of the logical [line].
     */
    fun firstVisualLine(line: Int): Int

    /**
     * Gives the visual line of the end of the logical [line].
     */
    fun lastVisualLine(line: Int): Int

    /**
     * Gives the first logical line that collapsed fold regions join to the start of [line].
     */
    fun firstJoinedLine(line: Int): Int

    /**
     * Gives the last logical line that collapsed fold regions join to the end of [line].
     */
    fun lastJoinedLine(line: Int): Int
  }

  /**
   * Collects the visual line ranges of the tall lines in the order of the lines, and makes the [LineRooms] of them.
   */
  private class Builder(capacity: Int) {
    private var logicalLines = IntArray(capacity)
    private var firstVisualLines = IntArray(capacity)
    private var lastVisualLines = IntArray(capacity)
    private var headrooms = IntArray(capacity)
    private var footrooms = IntArray(capacity)
    private var size = 0

    /**
     * Adds the visual line range of the tall logical [line] with [room].
     * A line without room gets no range, and so does a line that a collapsed fold region hides, see [VisualLineMapping.isHidden].
     */
    fun addLine(mapping: VisualLineMapping, line: Int, room: LineRoom) {
      if (line >= mapping.lineCount || (room.headroom == 0 && room.footroom == 0) || mapping.isHidden(line)) {
        return
      }
      add(
        logicalLine = line,
        firstVisualLine = mapping.firstVisualLine(line),
        lastVisualLine = mapping.lastVisualLine(line),
        headroom = room.headroom,
        footroom = room.footroom,
      )
    }

    /**
     * Adds a range of visual lines after the ranges of the lines before it.
     * When the range starts on the last visual line of the previous range, a collapsed fold region joins their lines.
     * The shared visual line then gets the larger headroom and footroom of the two ranges.
     */
    fun add(
      logicalLine: Int,
      firstVisualLine: Int,
      lastVisualLine: Int,
      headroom: Int,
      footroom: Int,
    ) {
      val previous = size - 1
      if (previous < 0 || lastVisualLines[previous] < firstVisualLine) {
        append(logicalLine, firstVisualLine, lastVisualLine, headroom, footroom)
        return
      }
      requireSharedLine(previous, firstVisualLine)
      val sharedHeadroom = maxOf(headrooms[previous], headroom)
      val sharedFootroom = maxOf(footrooms[previous], footroom)
      if (firstVisualLines[previous] < firstVisualLine) {
        lastVisualLines[previous] = firstVisualLine - 1
        append(logicalLine, firstVisualLine, firstVisualLine, sharedHeadroom, sharedFootroom)
      } else {
        logicalLines[previous] = logicalLine
        headrooms[previous] = sharedHeadroom
        footrooms[previous] = sharedFootroom
      }
      if (firstVisualLine < lastVisualLine) {
        append(logicalLine, firstVisualLine + 1, lastVisualLine, headroom, footroom)
      }
    }

    fun build(visibleLineCount: Int): LineRooms {
      return LineRooms(
        trimmed(logicalLines),
        trimmed(firstVisualLines),
        trimmed(lastVisualLines),
        trimmed(headrooms),
        trimmed(footrooms),
        visibleLineCount,
      )
    }

    private fun requireSharedLine(previous: Int, firstVisualLine: Int) {
      require(lastVisualLines[previous] == firstVisualLine) {
        "the range from the visual line $firstVisualLine overlaps the range " +
        "${firstVisualLines[previous]}..${lastVisualLines[previous]} before it"
      }
    }

    private fun append(
      logicalLine: Int,
      firstVisualLine: Int,
      lastVisualLine: Int,
      headroom: Int,
      footroom: Int,
    ) {
      if (size == logicalLines.size) {
        grow()
      }
      logicalLines[size] = logicalLine
      firstVisualLines[size] = firstVisualLine
      lastVisualLines[size] = lastVisualLine
      headrooms[size] = headroom
      footrooms[size] = footroom
      size++
    }

    /**
     * Makes room for more ranges. A shared visual line splits a range, so the builder can need more ranges than lines.
     */
    private fun grow() {
      val capacity = maxOf(4, size * 2)
      logicalLines = logicalLines.copyOf(capacity)
      firstVisualLines = firstVisualLines.copyOf(capacity)
      lastVisualLines = lastVisualLines.copyOf(capacity)
      headrooms = headrooms.copyOf(capacity)
      footrooms = footrooms.copyOf(capacity)
    }

    private fun trimmed(values: IntArray): IntArray {
      if (values.size == size) {
        return values
      }
      return values.copyOf(size)
    }
  }

  companion object {
    private const val NOT_POSITIONED = Int.MIN_VALUE

    /**
     * The rooms of an editor without tall lines, before its first build.
     */
    @JvmField
    val NONE: LineRooms = LineRooms(IntArray(0), IntArray(0), IntArray(0), IntArray(0), IntArray(0), 0)

    /**
     * Builds the visual line ranges of all tall lines of [fontSizes] from the visual lines of [mapping].
     */
    internal fun create(
      mapping: VisualLineMapping,
      fontSizes: LineFontSizes,
      roomOf: (Float) -> LineRoom,
    ): LineRooms {
      val builder = Builder(fontSizes.size)
      for (index in 0 until fontSizes.size) {
        builder.addLine(mapping, fontSizes.line(index), roomOf(fontSizes.em(index)))
      }
      return builder.build(mapping.visibleLineCount)
    }
  }
}

/**
 * Gives the index of the first value of the sorted [values] at or after [value].
 */
internal fun firstIndexAtOrAfter(values: IntArray, value: Int): Int {
  var low = 0
  var high = values.size
  while (low < high) {
    val middle = (low + high) ushr 1
    if (values[middle] < value) {
      low = middle + 1
    } else {
      high = middle
    }
  }
  return low
}
