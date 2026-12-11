// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view

import com.intellij.openapi.editor.impl.view.LineRooms.LineRoom
import com.intellij.openapi.editor.impl.view.LineRooms.VisualLineMapping
import com.intellij.openapi.editor.impl.view.LineRooms.VisualLineRoom
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.TreeMap
import kotlin.random.Random

/**
 * Checks the visual line ranges of the tall lines with fixed line mappings and without an editor, see [LineRooms].
 */
internal class LineRoomsTest {
  @Test
  fun `each visual line of a tall line gets its room, and a later line gets the total room`() {
    val mapping = FixedLineMapping.wrapped(1, 2, 1, 1) // the second logical line takes two visual lines
    val rooms = LineRooms.create(mapping, fontSizes(1 to 2f, 3 to 3f), ::room)
    assertThat(roomOfAllLines(rooms, mapping)).containsExactly(
      VisualLineRoom(0, 0, 0),
      VisualLineRoom(0, 4, 2),
      VisualLineRoom(6, 4, 2),
      VisualLineRoom(12, 0, 0),
      VisualLineRoom(12, 8, 4),
      VisualLineRoom(24, 0, 0),
    )
  }

  @Test
  fun `a hidden line and a line without room get no range`() {
    val mapping = FixedLineMapping.wrapped(1, 0, 1) // a fold region hides the second logical line
    val rooms = LineRooms.create(mapping, fontSizes(1 to 2f, 2 to 1.1f), ::room)
    assertThat(rooms).isEqualTo(LineRooms.create(mapping, fontSizes(), ::room))
    assertThat(roomOfAllLines(rooms, mapping)).containsOnly(VisualLineRoom.NONE)
  }

  @Test
  fun `a visual line that a fold region shares between two tall lines gets the larger headroom and footroom`() {
    // a collapsed fold region joins the end of the second logical line and the start of the third one on one visual line
    val mapping = FixedLineMapping(
      first = intArrayOf(0, 1, 1, 2),
      last = intArrayOf(0, 1, 1, 2),
      joinedFirst = intArrayOf(0, 1, 1, 3),
      joinedLast = intArrayOf(0, 2, 2, 3),
      visibleLineCount = 3,
    )
    val rooms = LineRooms.create(mapping, fontSizes(1 to 2f, 2 to 3f), ::room)
    assertThat(roomOfAllLines(rooms, mapping)).containsExactly(
      VisualLineRoom(0, 0, 0),
      VisualLineRoom(0, 8, 4),
      VisualLineRoom(12, 0, 0),
      VisualLineRoom(12, 0, 0),
    )
  }

  @Test
  fun `an update after a change of lines gives the rooms of a fresh build`() {
    val random = Random(7)
    repeat(3000) { step ->
      val oldCounts = IntArray(1 + random.nextInt(12)) { visualLineCount(random) }
      val firstLine = random.nextInt(oldCounts.size)
      val oldLastLine = firstLine + random.nextInt(oldCounts.size - firstLine)
      val newLastLine = firstLine + random.nextInt(4)
      val lineDelta = newLastLine - oldLastLine
      val changedCounts = IntArray(newLastLine - firstLine + 1) { visualLineCount(random) }
      val newCounts = oldCounts.copyOfRange(0, firstLine) + changedCounts + oldCounts.copyOfRange(oldLastLine + 1, oldCounts.size)
      val oldFontSizes = randomFontSizes(random, 0, oldCounts.size - 1)
      val newFontSizes = randomFontSizes(random, firstLine, newLastLine)
      for ([line, em] in oldFontSizes) {
        if (line < firstLine) {
          newFontSizes[line] = em
        } else if (line > oldLastLine) {
          newFontSizes[line + lineDelta] = em
        }
      }
      // a soft wrap recalculation can widen the changed lines
      val dirtyFirstLine = maxOf(0, firstLine - random.nextInt(2))
      val dirtyLastLine = minOf(newCounts.size - 1, newLastLine + random.nextInt(2))
      val oldMapping = FixedLineMapping.wrapped(*oldCounts)
      val newMapping = FixedLineMapping.wrapped(*newCounts)
      val updated = LineRooms.create(oldMapping, LineFontSizes.of(oldFontSizes), ::room).update(
        mapping = newMapping,
        fontSizes = LineFontSizes.of(newFontSizes),
        dirtyFirstLine = dirtyFirstLine,
        dirtyLastLine = dirtyLastLine,
        oldLastLine = oldLastLine,
        lineDelta = lineDelta,
        roomOf = ::room,
      )
      val fresh = LineRooms.create(newMapping, LineFontSizes.of(newFontSizes), ::room)
      assertThat(updated).describedAs("step $step").isEqualTo(fresh)
      assertThat(roomOfAllLines(updated, newMapping)).describedAs("step $step").isEqualTo(roomOfAllLines(fresh, newMapping))
    }
  }

  @Test
  fun `the room above, a cursor and the line at a y agree with the room of each visual line`() {
    val random = Random(11)
    val lineHeight = 10
    repeat(500) { step ->
      val counts = IntArray(1 + random.nextInt(12)) { visualLineCount(random) }
      val mapping = FixedLineMapping.wrapped(*counts)
      val rooms = LineRooms.create(mapping, LineFontSizes.of(randomFontSizes(random, 0, counts.size - 1)), ::room)
      val cursor = rooms.cursor()
      var top = 0
      for (visualLine in 0..mapping.visibleLineCount) {
        val room = rooms.room(visualLine)
        val bottom = top + lineHeight + room.headroom + room.footroom
        cursor.moveTo(visualLine)
        assertThat(rooms.roomAbove(visualLine)).describedAs("step $step, line $visualLine").isEqualTo(room.before)
        assertThat(cursor.headroom()).describedAs("step $step, line $visualLine").isEqualTo(room.headroom)
        assertThat(cursor.footroom()).describedAs("step $step, line $visualLine").isEqualTo(room.footroom)
        assertThat(rooms.visualLineAt(top, lineHeight)).describedAs("step $step, top of line $visualLine").isEqualTo(visualLine)
        assertThat(rooms.visualLineAt(bottom - 1, lineHeight)).describedAs("step $step, bottom of line $visualLine").isEqualTo(visualLine)
        top = bottom
      }
      val earlierLine = random.nextInt(mapping.visibleLineCount + 1)
      cursor.moveTo(earlierLine)
      assertThat(cursor.headroom()).describedAs("step $step, back to line $earlierLine").isEqualTo(rooms.room(earlierLine).headroom)
    }
  }

  /**
   * Gives the room of each visual line of [mapping], and of the line after the last one.
   */
  private fun roomOfAllLines(rooms: LineRooms, mapping: VisualLineMapping): List<VisualLineRoom> {
    return (0..mapping.visibleLineCount).map(rooms::room)
  }

  /**
   * Gives a headroom and a footroom that grow with [em]. A size near 1 em gives no room.
   */
  private fun room(em: Float): LineRoom {
    return LineRoom(((em - 1) * 4).toInt(), ((em - 1) * 2).toInt())
  }

  private fun fontSizes(vararg ems: Pair<Int, Float>): LineFontSizes {
    return LineFontSizes.of(TreeMap(ems.toMap()))
  }

  /**
   * Gives a visual line count of a logical line. A count of 0 means that a fold region hides the line.
   */
  private fun visualLineCount(random: Random): Int {
    if (random.nextInt(7) == 0) {
      return 0
    }
    return 1 + random.nextInt(3)
  }

  private fun randomFontSizes(random: Random, firstLine: Int, lastLine: Int): TreeMap<Int, Float> {
    val ems = TreeMap<Int, Float>()
    for (line in firstLine..lastLine) {
      if (random.nextInt(3) == 0) {
        ems[line] = listOf(1.1f, 1.5f, 2f, 3f)[random.nextInt(4)]
      }
    }
    return ems
  }
}

/**
 * A line mapping from fixed arrays: the first and the last visual line of each logical line, and the lines that fold regions join.
 */
private class FixedLineMapping(
  private val first: IntArray,
  private val last: IntArray,
  private val hidden: BooleanArray = BooleanArray(first.size),
  private val joinedFirst: IntArray = IntArray(first.size) { it },
  private val joinedLast: IntArray = IntArray(first.size) { it },
  override val visibleLineCount: Int,
) : VisualLineMapping {
  override val lineCount: Int
    get() = first.size

  override fun isHidden(line: Int): Boolean {
    return hidden[line]
  }

  override fun firstVisualLine(line: Int): Int {
    return first[line]
  }

  override fun lastVisualLine(line: Int): Int {
    return last[line]
  }

  override fun firstJoinedLine(line: Int): Int {
    return joinedFirst[line]
  }

  override fun lastJoinedLine(line: Int): Int {
    return joinedLast[line]
  }

  companion object {
    /**
     * Gives the mapping of logical lines that take [counts] visual lines each, without joined lines.
     * A count of 0 hides the line.
     */
    fun wrapped(vararg counts: Int): FixedLineMapping {
      val first = IntArray(counts.size)
      val last = IntArray(counts.size)
      var visualLine = 0
      for (line in counts.indices) {
        first[line] = visualLine
        visualLine += counts[line]
        last[line] = maxOf(first[line], visualLine - 1)
      }
      return FixedLineMapping(first, last, BooleanArray(counts.size) { counts[it] == 0 }, visibleLineCount = visualLine)
    }
  }
}
