// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.eval4j.test

import org.jetbrains.eval4j.jdi.test.jdiEvalTests
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import java.util.stream.Stream

/**
 * Evaluates each method of [TestData] with the eval4j interpreter and compares the result with a direct call.
 */
class Eval4jTest {
  @TestFactory
  fun reflectionEval(): List<DynamicTest> = reflectionEvalTests()

  /**
   * Jupiter closes the stream after the last test, and the close stops the debuggee JVM.
   */
  @TestFactory
  fun jdiEval(): Stream<DynamicTest> = jdiEvalTests()
}
