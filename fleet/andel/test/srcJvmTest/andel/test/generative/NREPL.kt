package andel.test.generative

import clojure.java.api.Clojure
import clojure.lang.Symbol

fun main() {
  val require = Clojure.`var`("clojure.core/require")
  require(Symbol.create("nrepl.cmdline"))
  val main = Clojure.`var`("nrepl.cmdline/-main")
  main()
}