package andel.test.generative

import clojure.lang.Symbol
import kotlin.test.Ignore
import kotlin.test.Test

@Ignore
class ClojureCursorTest : ClojureTest() {

  init {
    requireFn.invoke(Symbol.create("andel.test.cursor-test"))
  }

  @Test
  fun `cursor-test`() {
    clojureTest("andel.test.cursor-test/cursor-test")
  }
}