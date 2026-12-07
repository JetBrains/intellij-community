package andel.test.generative

import clojure.java.api.Clojure
import clojure.lang.IFn
import clojure.lang.Keyword
import clojure.lang.Symbol
import java.io.StringWriter

abstract class ClojureTest {
  val ResultKey = Keyword.intern("result")
  val requireFn: IFn = Clojure.`var`("clojure.core/require")
  init {
    requireFn(Symbol.create("clojure.pprint"))
  }
  val pprintFn: IFn = Clojure.`var`("clojure.pprint/pprint")

  fun clojureTest(qualifiedName: String) {
    val result = Clojure.`var`(qualifiedName).invoke() as Map<Keyword, Any>
    val successOrException = result[ResultKey]
    if (successOrException is Throwable) throw successOrException
    val success = successOrException as Boolean
    if (!success) {
      val writer = StringWriter()
      pprintFn(result, writer)
      throw AssertionError("clojure.test.check test failure: \n $writer")
    }
  }
}