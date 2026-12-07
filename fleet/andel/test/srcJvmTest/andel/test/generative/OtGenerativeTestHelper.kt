package andel.test.generative

import andel.operation.IntervalPoint
import andel.operation.Op
import andel.operation.Operation
import andel.operation.Point
import andel.operation.Sticky
import andel.test.generative.OtTestHelper.assertMatches
import org.quicktheories.core.Gen
import org.quicktheories.generators.SourceDSL
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToLong

object OtGenerativeTestHelper {
  private const val STRING_LENGTH_LIMIT = 15
  val codepointRange: IntRange = IntRange('A'.code, 'Z'.code)

  fun randomText(): Gen<String> {
    return SourceDSL.strings()
      .betweenCodePoints(codepointRange.first, codepointRange.last)
      .ofLengthBetween(0, STRING_LENGTH_LIMIT)
  }

  fun rangeLenGen(textLength: Long): Gen<Long> {
    return SourceDSL.doubles().between(0.0, ln(textLength.toDouble() + 1)).map {
      exp(it).roundToLong() - 1
    }
  }

  fun separatorsGen(textLength: Long): Gen<List<Long>> {
    return SourceDSL.lists().of(rangeLenGen(textLength)).ofSize(textLength.toInt()).map { l ->
      var s = 0L
      val result = mutableListOf<Long>()
      for (e in l) {
        s += e
        if (s >= textLength) break
        result.add(s)
      }
      result
    }
  }

  fun randomOperation(text: String, textGen: () -> Gen<String> = OtGenerativeTestHelper::randomText): Gen<Operation> {
    val textLength = text.length.toLong()
    val genChoice = SourceDSL.integers().between(0, 23)
    return separatorsGen(textLength).flatMap { separators ->
      val separatorsWithLimits = buildList {
        addAll(listOf(0L))
        addAll(separators)
        addAll(listOf(textLength))
      }
      SourceDSL.lists().of(genChoice).ofSize(separatorsWithLimits.size).map { choices ->
        separatorsWithLimits zip choices
      }
    }
      .zip(textGen.invoke(), ::Pair)
      .map { (separators: List<Pair<Long, Int>>, textToInsert: String) ->
        val separatorsWithLimits = buildList {
          addAll(listOf(0L to separators[0].second))
          addAll(separators.drop(2).sortedBy { it.first })
          addAll(listOf(textLength to separators[1].second))
        }
        var textToInsertIndex = 0
        separatorsWithLimits.zipWithNext { (a, selector), (b, _) ->
          when {
            selector < 8 -> {
              Op.Replace(text.substring(a.toInt(), b.toInt()), textToInsert.substring(textToInsertIndex, (textToInsertIndex + selector).coerceAtMost(textToInsert.length))).also {
                textToInsertIndex += selector
                if (textToInsertIndex >= textToInsert.length) textToInsertIndex = 0
              }
            }
            selector < 16 -> Op.Replace(text.substring(a.toInt(), b.toInt()), "")
            else -> Op.Retain(b - a)
          }
        }
      }.map { ops ->
        Operation(ops).also { result ->
          assertMatches(text, result)
        }
      }
  }

  fun randomPoint(textLength: Long): Gen<Point> {
    return SourceDSL.longs().between(0, textLength).zip(
      SourceDSL.integers().between(-1, 1).map { stickyOrdinal ->
        if (stickyOrdinal < 0) null else Sticky.entries[stickyOrdinal]
      }, IntervalPoint.Companion::invoke)
  }

}

fun <T> Gen<List<T>>.shuffle(): Gen<List<T>> {
  return this.flatMap { elements ->
    SourceDSL.lists().of(SourceDSL.integers().between(0, elements.size.coerceAtLeast(1) - 1)).ofSize(elements.size).map { indices ->
      indices.map { elements[it] }
    }
  }
}