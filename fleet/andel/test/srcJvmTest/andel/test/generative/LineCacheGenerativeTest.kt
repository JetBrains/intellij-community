package andel.test.generative

import andel.intervals.Interval
import andel.intervals.Intervals
import andel.lines.FixedWidthSoftWrapBuilder
import andel.lines.Interline
import andel.lines.layoutLines
import andel.test.linesCache.LineCacheTest
import andel.test.linesCache.simpleLines
import andel.text.Text
import fleet.util.normalizeLineEndings
import org.quicktheories.QuickTheory.qt
import org.quicktheories.core.Gen
import org.quicktheories.generators.SourceDSL
import org.quicktheories.generators.SourceDSL.strings
import java.util.concurrent.TimeUnit
import kotlin.test.Test

fun randomMultilineText(): Gen<String> {
  return strings()
    .betweenCodePoints(0x000A, OtGenerativeTestHelper.codepointRange.last)
    .ofLengthBetween(0, 1000)
    .map { s -> s.normalizeLineEndings() }
}


fun randomInterlines(text: String): Gen<Intervals<Long, Interline>> {
  return SourceDSL.lists().of(SourceDSL.longs().between(0, text.length.toLong())).ofSizeBetween(1, 10).map {
    Intervals.fromIntervals(it.mapIndexed { index, position ->
      Interval(
        id = index.toLong(),
        from = position,
        to = position,
        greedyLeft = false,
        greedyRight = false,
        data = LineCacheTest.TestInterline()
      )
    })
  }
}

class LineCacheGenerativeTest {
  @Test
  fun matchesSimpleGenerative() {
    qt()
      .withTestingTime(60, TimeUnit.SECONDS)
      .forAll(randomMultilineText())
      .check { text ->
        val t = Text.fromString(text)
        val cache = layoutLines(t, softWrapBuilder = FixedWidthSoftWrapBuilder())
        val cacheLines = cache.linesLayout().lines(0).toList()
        val simpleLines = simpleLines(t).toList()

        simpleLines == cacheLines
      }
  }

  @Test
  fun editGenerative() {
    qt()
      .withTestingTime(60, TimeUnit.SECONDS)
      .forAll(randomMultilineText().flatMap { text -> OtGenerativeTestHelper.randomOperation(text, ::randomMultilineText).map { text to it } })
      .check { (text, operation) ->
        val (afterLines, editedLines) = LineCacheTest.prepareLines(text, operation,
                                                     inlays = Intervals.droppingCollapsed().empty(),
                                                     interlines = Intervals.droppingCollapsed().empty(),
                                                     folds = Intervals.droppingCollapsed().empty())
        afterLines == editedLines
      }
  }

  @Test
  fun editGenerativeInterlines() {
    qt()
      .withTestingTime(120, TimeUnit.SECONDS)
      .forAll(randomMultilineText()
                .flatMap { text -> OtGenerativeTestHelper.randomOperation(text, ::randomMultilineText).map { text to it } }
                .flatMap { (text, operation) -> randomInterlines(text).map { Triple(text, operation, it) } })
      .check { (text, operation, interlines) ->
        val (afterLines, editedLines) = LineCacheTest.prepareLines(text, operation,
                                                     inlays = Intervals.droppingCollapsed().empty(),
                                                     interlines = interlines,
                                                     folds = Intervals.droppingCollapsed().empty())
        afterLines == editedLines
      }
  }


}