package andel.test.generative

import andel.operation.BorderKind
import andel.operation.IntervalPoint
import andel.operation.Op
import andel.operation.Operation
import andel.operation.Point
import andel.operation.Sticky
import andel.operation.compose
import andel.operation.composeAll
import andel.operation.invert
import andel.operation.normalizeHard
import andel.operation.plus
import andel.operation.shiftPoints2
import andel.operation.transform
import andel.operation.transformOnto
import andel.test.operation.reversed
import andel.text.TextRange
import org.quicktheories.QuickTheory
import org.quicktheories.core.Gen
import org.quicktheories.generators.SourceDSL
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals

class OtGenerativeTest {

  private fun <T> checkOperationsEqualWeak(
    operations: Gen<T>,
    producer: (T) -> Triple<String, List<Operation>, List<Operation>>
  ) {
    QuickTheory.qt()
      .withTestingTime(2, TimeUnit.SECONDS)
      .forAll(operations)
      .checkAssert { data ->
        val (text, operations1, operations2) = producer(data)
        assertEquals(operations1.fold(text) { s, operation -> OtTestHelper.playOperation(s, operation) }, operations2.fold(text) { s, operation ->
          OtTestHelper.playOperation(
            s, operation)
        })
      }
  }

  data class TrackPointsOptions(
    val neutralOnly: Boolean,
    val directionsLeft: List<Sticky>,
    val directionsRight: List<Sticky>
  )

  private fun checkOperationsEqual(
    operations: Gen<Triple<String, List<Operation>, List<Operation>>>,
    trackPoints: TrackPointsOptions? = TrackPointsOptions(neutralOnly = false, emptyList(), emptyList())
  ) {
    return QuickTheory.qt()
      .withTestingTime(2, TimeUnit.SECONDS)
      .forAll(operations.flatMap { (text, operations1, operations2) ->
        val textLength = text.length.toLong()
        val pointsGen = when {
          trackPoints != null -> SourceDSL.lists().of(OtGenerativeTestHelper.randomPoint(textLength)).ofSizeBetween(0, sqrt(textLength.toDouble()).toInt())
          else -> Gen { emptyList() }
        }
        pointsGen.map { points ->
          if (trackPoints?.neutralOnly == true) {
            points.map { it.copy(pointData = it.pointData.copy(sticky = null)) }.sorted()
          }
          else points.sorted()
        }.map { points ->
          Triple(text, points, Pair(operations1, operations2))
        }
      })
      .checkAssert { (text, points, operations) ->
        val operations1 = operations.first
        val operations2 = operations.second
        assertEquals(operations1.fold(text) { s, operation -> OtTestHelper.playOperation(s, operation) }, operations2.fold(text) { s, operation ->
          OtTestHelper.playOperation(
            s, operation)
        })
        if (trackPoints != null) {
          require(operations1.size == trackPoints.directionsLeft.size)
          require(operations2.size == trackPoints.directionsRight.size)
          val points1 = operations1.zip(trackPoints.directionsLeft).fold(points) { acc, (operation, direction) ->
            shiftPoints2(acc, operation, direction)
          }
          val points2 = operations2.zip(trackPoints.directionsRight).fold(points) { acc, (operation, direction) ->
            shiftPoints2(acc, operation, direction)
          }
          assertEquals(points1, points2)
        }
      }
  }

  @Test
  fun invertRightWeak() {
    checkOperationsEqual(trackPoints = null, operations = OtGenerativeTestHelper.randomText().flatMap { text ->
      OtGenerativeTestHelper.randomOperation(text).map { operation ->
        Triple(text, listOf(operation, operation.invert()), listOf())
      }
    })
  }

  @Test
  fun invertLeftWeak() {
    checkOperationsEqual(trackPoints = null, operations = OtGenerativeTestHelper.randomText().flatMap { text ->
      OtGenerativeTestHelper.randomOperation(text).map { operation ->
        Triple(OtTestHelper.playOperation(text, operation), listOf(operation.invert(), operation), listOf())
      }
    })
  }

  @Test
  fun composeWeak() {
    checkOperationsEqual(trackPoints = null, operations = OtGenerativeTestHelper.randomText().flatMap { text ->
      SourceDSL.lists().of(OtGenerativeTestHelper.randomOperation(text)).ofSize(2).map { (operation1, operation2) ->
        val composed = operation1.invert().compose(operation2)
        Triple(OtTestHelper.playOperation(text, operation1), listOf(composed), listOf(operation1.invert(), operation2))
      }
    })
  }

  @Ignore
  @Test
  fun fastSumWeak() {
    checkOperationsEqualWeak(
      operations = OtGenerativeTestHelper.randomText().flatMap { text ->
        SourceDSL.lists().of(OtGenerativeTestHelper.randomOperation(text)).ofSizeBetween(0, 5).map { operations ->
          text to operations
        }
      },
      producer = { (text, composableOperations) ->
        val sumFast = composeAll(composableOperations).takeIf { !it.isEmpty } ?: Operation.empty(text.length.toLong())
        val sumFold = composableOperations.fold(Operation.empty(text.length.toLong()), Operation::plus)
        Triple(text, listOf(sumFold), listOf(sumFast))
      }
    )
  }

  @Test
  fun invertComposeStrong() {
    checkOperationsEqual(
      trackPoints = TrackPointsOptions(
        neutralOnly = false,
        directionsLeft = listOf(Sticky.RIGHT),
        directionsRight = listOf(Sticky.RIGHT)
      ),
      operations = OtGenerativeTestHelper.randomText().flatMap { text ->
        SourceDSL.lists().of(OtGenerativeTestHelper.randomOperation(text)).ofSize(2).map { (operation1, operation2) ->
          val composed = operation1.invert().compose(operation2)
          val inverseComposed = operation2.invert().compose(operation1).invert()
          Triple(OtTestHelper.playOperation(text, operation1), listOf(composed), listOf(inverseComposed))
        }
      })
  }

  @Test
  fun reverseComposeStrong() {
    checkOperationsEqual(
      trackPoints = TrackPointsOptions(
        neutralOnly = false,
        directionsLeft = listOf(Sticky.RIGHT),
        directionsRight = listOf(Sticky.RIGHT)
      ),
      operations = OtGenerativeTestHelper.randomText().flatMap { text ->
        SourceDSL.lists().of(OtGenerativeTestHelper.randomOperation(text)).ofSize(2).map { (operation1, operation2) ->
          val composed = operation1.invert().compose(operation2)
          val reverseComposed = operation1.invert().reversed().compose(operation2.reversed()).reversed()
          Triple(OtTestHelper.playOperation(text, operation1), listOf(composed), listOf(reverseComposed))
        }
      })
  }

  @Test
  fun invertStrong() {
    checkOperationsEqual(
      trackPoints = TrackPointsOptions(
        neutralOnly = true,
        directionsLeft = listOf(
          Sticky.LEFT,
          Sticky.RIGHT,
          Sticky.LEFT,
          Sticky.RIGHT
        ),
        directionsRight = listOf(
          Sticky.LEFT,
          Sticky.RIGHT
        )
      ),
      operations = OtGenerativeTestHelper.randomText().flatMap { text ->
        OtGenerativeTestHelper.randomOperation(text).map { operation ->
          Triple(text, listOf(
            operation,
            operation.invert(),
            operation,
            operation.invert(),
          ), listOf(
            operation,
            operation.invert(),
          ))
        }
      }
    )
  }

  @Test
  fun transformWeak() {
    checkOperationsEqual(trackPoints = null, operations = OtGenerativeTestHelper.randomText().flatMap { text ->
      SourceDSL.lists().of(OtGenerativeTestHelper.randomOperation(text)).ofSize(2).map { (operation1, operation2) ->
        val transformed1 = operation1.transform(operation2, Sticky.RIGHT)
        val transformed2 = operation2.transform(operation1, Sticky.LEFT)
        Triple(text, listOf(operation1, transformed2), listOf(operation2, transformed1))
      }
    })
  }

  @Test
  fun normalizeHardWeak() {
    checkOperationsEqual(trackPoints = null, operations = OtGenerativeTestHelper.randomText().flatMap { text ->
      OtGenerativeTestHelper.randomOperation(text).map { operation ->
        val normalized = operation.normalizeHard()
        Triple(text, listOf(operation), listOf(normalized))
      }
    })
  }

  fun Operation.toAnchors(): List<TextRange> {
    var cursor = 0L
    val result = mutableListOf<TextRange>()
    for (op in ops) {
      if (op is Op.Replace) {
        result.add(TextRange(cursor, cursor + op.lenBefore))
      }
      cursor += op.lenBefore
    }
    return result
  }

  @Test
  fun undoLikesRanges() {
    QuickTheory.qt()
      .withTestingTime(20, TimeUnit.SECONDS)
      .forAll(OtGenerativeTestHelper.randomText().flatMap { text ->
        OtGenerativeTestHelper.randomOperation(text).flatMap { ourOperation ->
          OtGenerativeTestHelper.randomOperation(OtTestHelper.playOperation(text, ourOperation)).map { theirOperation ->
            Triple(text, ourOperation, theirOperation)
          }
        }
      })
      .checkAssert { (text, ourOperation, theirOperation) ->
        val undoOperation = ourOperation.invert().transform(theirOperation, Sticky.LEFT)
        OtTestHelper.playOperation(
          OtTestHelper.playOperation(OtTestHelper.playOperation(text, ourOperation), theirOperation), undoOperation)
        val initialAnchors = ourOperation.invert().toAnchors()
        val movedAnchors = initialAnchors.map {
          it.transformOnto(theirOperation, Sticky.LEFT)
        }
        val undoAnchors = undoOperation.toAnchors()
        assertEquals(
          movedAnchors,
          undoAnchors
        )
      }
  }

  @Test
  fun transformIntervals() {
    QuickTheory.qt()
      .withTestingTime(2, TimeUnit.SECONDS)
      .forAll(OtGenerativeTestHelper.randomText().flatMap { text ->
        val operationGen = OtGenerativeTestHelper.randomOperation(text)
        val pointsGen = OtGenerativeTestHelper.separatorsGen(text.length.toLong()).shuffle().flatMap { positions ->
          SourceDSL.lists().of(SourceDSL.arbitrary().pick(Sticky.LEFT, null, Sticky.RIGHT)).ofSize(positions.size).map { orientations ->
            positions.zip(orientations, Point::invoke)
          }
        }
        val intervalsGen = OtGenerativeTestHelper.separatorsGen(text.length.toLong()).shuffle().map { positions ->
          positions.asSequence().distinct().chunked(2).filter { it.size == 2 }.map { it.sorted() }.map { (start, end) ->
            IntervalPoint(Unit, start, Sticky.RIGHT, BorderKind.START) to IntervalPoint(Unit, end, Sticky.LEFT, BorderKind.END)
          }.toList()
        }
        operationGen.zip(pointsGen, intervalsGen, ::Triple)
      })
      .checkAssert { (operation, points, intervals) ->
        val intervalPoints = intervals.withIndex().flatMap { (i, pair) ->
          listOf(pair.first.withId(i), pair.second.withId(i))
        }
        val singlePoints = points.withIndex().map { (i, p) -> p.withId(i + intervals.size) }
        val mixedPoints = (intervalPoints + singlePoints).sorted()
        val expectedIntervalPoints = intervals.map { TextRange(it.first.offset, it.second.offset) }
          .map { it.transformOnto(operation, Sticky.LEFT) }.withIndex().flatMap { (i, textRange) ->
            if (textRange.isEmpty) listOf(IntervalPoint(i, textRange.start, null, null))
            else listOf(IntervalPoint(i, textRange.start, Sticky.RIGHT, BorderKind.START),
                        IntervalPoint(i, textRange.end, Sticky.LEFT, BorderKind.END))
          }
        val expectedSinglePoints = points.withIndex().map { (i, point) ->
          shiftPoints2(listOf(point), operation, Sticky.LEFT).single().withId(i + intervals.size)
        }
        val computed = shiftPoints2(mixedPoints, operation, Sticky.LEFT)
        assertEquals(expectedSinglePoints.toSet() + expectedIntervalPoints.toSet(), computed.toSet())
      }
  }

}