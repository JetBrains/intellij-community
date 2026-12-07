package andel.test.operation

import andel.editor.CaretPosition
import andel.operation.Op
import andel.operation.Operation
import andel.operation.Point
import andel.operation.Sticky
import andel.operation.intValue
import andel.operation.opposite
import andel.operation.shiftPoints
import andel.operation.shiftPoints2
import andel.operation.transformOnto
import andel.test.generative.OtTestHelper
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals

fun Operation.reversed(): Operation {
  return Operation(
    ops
      .map { op ->
        when (op) {
          is Op.Retain -> Op.Retain(len = op.len)
          is Op.Replace -> Op.Replace(delete = op.delete.reversed(), insert = op.insert.reversed())
        }
      }
      .toList()
      .reversed()
  )
}

fun insert(insert: String) = Op.Replace(delete = "", insert = insert)
fun delete(delete: String) = Op.Replace(delete = delete, insert = "")
fun replace(delete: String, insert: String) = Op.Replace(delete = delete, insert = insert)
fun List<Point>.reversed(text: String): List<Point> {
  return this.map { Point(text.length - it.offset, it.sticky?.opposite()) }.reversed()
}

class TransformationTest {

  @Ignore
  @Test
  fun testShiftCaret() {
    assertEquals(CaretPosition(1, 0, 2),
                 CaretPosition(1, 0, 2)
                   .transformOnto(Operation(replace("a", "b"), replace("a", "b")), Sticky.LEFT))
  }

  @Test
  fun testShift() {
    val textBefore = "aa"
    val textAfter = "bb"
    val points = (0L..textBefore.length).flatMap {
      listOf(Point(it, Sticky.LEFT),
             Point(it, null),
             Point(it, Sticky.RIGHT))
    }

    fun assertPoints(operation: Operation, expected: List<Long>) {
      val computedDiff = points.asSequence().shiftPoints(operation, direction = { Sticky.LEFT })
      val computedMoved = points.zip(computedDiff.asIterable()).map { (point, shift) -> point.copy(offset = point.offset + shift) }
      assertEquals(textAfter, OtTestHelper.playOperation(textBefore, operation))
      assertEquals(expected, computedMoved.map { it.offset })

      val computedPoints2 = shiftPoints2(points, operation, neutralDirection = Sticky.LEFT)
      val expectedPoints2 = computedMoved.sortedWith(compareBy({ it.offset }, { it.sticky.intValue() }))
      assertEquals(expectedPoints2, computedPoints2)

      val computedDiffReversed = points.reversed(textBefore).asSequence().shiftPoints(operation.reversed(), direction = { Sticky.RIGHT })
      val computedMovedReversed = points.reversed(textBefore).zip(computedDiffReversed.asIterable()).map { (point, shift) -> point.copy(offset = point.offset + shift) }
      assertEquals(textAfter.reversed(), OtTestHelper.playOperation(textBefore.reversed(), operation.reversed()))
      assertEquals(expected, computedMovedReversed.reversed(textAfter).map { it.offset })

      val computedPointsReversed2 = shiftPoints2(points.reversed(textBefore), operation.reversed(), neutralDirection = Sticky.RIGHT)
      val expectedPointsReversed2 = computedMovedReversed.sortedWith(compareBy<Point> { it.offset }.thenBy { it.sticky.intValue() })
      assertEquals(computedPointsReversed2, expectedPointsReversed2)
    }

    assertPoints(Operation(replace("aa", "bb")), listOf(0, 0, 2, 0, 0, 2, 0, 2, 2))

    assertPoints(Operation(delete("aa"), insert("bb")), listOf(0, 0, 0, 0, 0, 0, 0, 0, 2))
    assertPoints(Operation(insert("bb"), delete("aa")), listOf(0, 0, 2, 2, 2, 2, 2, 2, 2))
    assertPoints(Operation(replace("a", "b"), replace("a", "b")), listOf(0, 0, 1, 0, 1, 2, 1, 2, 2))
    assertPoints(Operation(insert("b"), replace("aa", "b")), listOf(0, 0, 2, 1, 1, 2, 1, 2, 2))
    assertPoints(Operation(replace("aa", "b"), insert("b")), listOf(0, 0, 1, 0, 0, 1, 0, 1, 2))
    assertPoints(Operation(delete("a"), replace("a", "bb")), listOf(0, 0, 0, 0, 0, 2, 0, 2, 2))
    assertPoints(Operation(replace("a", "bb"), delete("a")), listOf(0, 0, 2, 0, 2, 2, 2, 2, 2))

    assertPoints(Operation(delete("a"), insert("b"), replace("a", "b")), listOf(0, 0, 0, 0, 0, 2, 1, 2, 2))
    assertPoints(Operation(insert("b"), delete("a"), replace("a", "b")), listOf(0, 0, 1, 1, 1, 2, 1, 2, 2))
    assertPoints(Operation(replace("a", "b"), delete("a"), insert("b")), listOf(0, 0, 1, 0, 1, 1, 1, 1, 2))
    assertPoints(Operation(replace("a", "b"), insert("b"), delete("a")), listOf(0, 0, 1, 0, 1, 2, 2, 2, 2))
    assertPoints(Operation(insert("b"), insert("b"), delete("aa")), listOf(0, 0, 2, 2, 2, 2, 2, 2, 2))
    assertPoints(Operation(delete("aa"), insert("b"), insert("b")), listOf(0, 0, 0, 0, 0, 0, 0, 0, 2))
    assertPoints(Operation(delete("a"), delete("a"), insert("bb")), listOf(0, 0, 0, 0, 0, 0, 0, 0, 2))
    assertPoints(Operation(insert("bb"), delete("a"), delete("a")), listOf(0, 0, 2, 2, 2, 2, 2, 2, 2))
    assertPoints(Operation(insert("b"), delete("aa"), insert("b")), listOf(0, 0, 1, 1, 1, 1, 1, 1, 2))
    assertPoints(Operation(delete("a"), insert("bb"), delete("a")), listOf(0, 0, 0, 0, 0, 2, 2, 2, 2))
    assertPoints(Operation(delete("a"), replace("a", "b"), insert("b")), listOf(0, 0, 0, 0, 0, 1, 0, 1, 2))
    assertPoints(Operation(insert("b"), replace("a", "b"), delete("a")), listOf(0, 0, 2, 1, 2, 2, 2, 2, 2))

    assertPoints(Operation(delete("a"), insert("b"), delete("a"), insert("b")), listOf(0, 0, 0, 0, 0, 1, 1, 1, 2))
    assertPoints(Operation(insert("b"), delete("a"), insert("b"), delete("a")), listOf(0, 0, 1, 1, 1, 2, 2, 2, 2))
    assertPoints(Operation(insert("b"), delete("a"), delete("a"), insert("b")), listOf(0, 0, 1, 1, 1, 1, 1, 1, 2))
    assertPoints(Operation(delete("a"), insert("b"), insert("b"), delete("a")), listOf(0, 0, 0, 0, 0, 2, 2, 2, 2))
  }
}