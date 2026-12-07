package andel.test.generative

import clojure.lang.Symbol
import kotlin.test.Test

class ClojureTextTest : ClojureTest() {

  init {
    requireFn.invoke(Symbol.create("andel.test.text-test"))
  }

  @Test
  fun `test-play`() {
    clojureTest("andel.test.text-test/test-play")
  }

  @Test
  fun `test-substring`() {
    clojureTest("andel.test.text-test/test-substring")
  }

  @Test
  fun `test-play-many`() {
    clojureTest("andel.test.text-test/test-play-many")
  }

  @Test
  fun `test-tree-is-persistent-using-persistent-play`() {
    clojureTest("andel.test.text-test/test-tree-is-persistent-using-persistent-play")
  }
}