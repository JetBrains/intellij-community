package andel.test.text

import andel.text.Text
import andel.text.replaceOperation
import kotlin.test.Test
import kotlin.test.assertEquals

class TextTest {
  @Test
  fun `replace tail of a long string`() {
    val t = Text.fromString("x".repeat(3000))
    val tPrime = t.mutableView()
      .apply { edit(t.view().replaceOperation(3L.toInt(), t.charCount.toLong().toInt(), "y")) }
      .text()
    assertEquals('y', tPrime.view()[tPrime.charCount - 1])
  }
}