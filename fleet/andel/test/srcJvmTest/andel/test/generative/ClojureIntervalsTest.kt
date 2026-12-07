package andel.test.generative

import clojure.lang.Symbol
import kotlin.test.Test

class ClojureIntervalsTest : ClojureTest() {
  init {
    requireFn.invoke(Symbol.create("andel.test.intervals-test"))
  }
  
  @Test
  fun `intervals-test`() {
    clojureTest("andel.test.intervals-test/intervals-test")
  }

}