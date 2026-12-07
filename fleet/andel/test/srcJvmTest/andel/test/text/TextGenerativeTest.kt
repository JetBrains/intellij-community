package andel.test.text

import andel.operation.Operation
import andel.test.generative.OtGenerativeTestHelper
import andel.test.generative.OtTestHelper
import andel.text.Text
import andel.text.replaceOperation
import org.quicktheories.QuickTheory
import org.quicktheories.core.Gen
import org.quicktheories.generators.SourceDSL
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals

class TextGenerativeTest {
  @Test
  fun `replace tail of a long string`() {
    val t = Text.Companion.fromString("x".repeat(3000))
    val tPrime = t.mutableView()
      .apply { edit(t.view().replaceOperation(3L.toInt(), t.charCount.toLong().toInt(), "y")) }
      .text()
    assertEquals('y', tPrime.view()[tPrime.charCount - 1])
  }

  private fun randomText(): Gen<String> {
    return SourceDSL.lists().of(SourceDSL.arbitrary().pick(' ', 'w')).ofSizeBetween(0, 20000).map { String(it.toCharArray()) }
  }

  @Test
  fun `generative edit`() {
    val editGen: Gen<Pair<String, Operation>> = randomText().flatMap { text ->
      OtGenerativeTestHelper.randomOperation(text, ::randomText).map { edit -> text to edit }
    }
    QuickTheory.qt()
      .withTestingTime(20, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(editGen)
      .checkAssert { (originalText, edit) ->
        val fleetText = Text.Companion.fromString(originalText)
        val newFleetText = fleetText.mutableView()
          .apply { edit(edit) }
          .text()
        val naivePlayOperation = OtTestHelper.playOperation(originalText, edit)
        assertEquals(naivePlayOperation, newFleetText.view().string(0, newFleetText.charCount))
      }
  }
}