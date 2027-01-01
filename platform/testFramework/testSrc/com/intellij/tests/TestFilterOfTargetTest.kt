// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tests

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/** Tests of `JB_TEST_FILTER_BY_TARGET`: each target of a run of several targets takes its own classes. */
class TestFilterOfTargetTest {
  private val value = "//a:a_test;com.a.ATest;com.a.BTest:works with spaces;@@community+//a:a_test;com.b.CTest;//c:c_test"

  @Test
  fun `a target takes the classes after its own label`() {
    assertThat(BazelTestRun.testFilterOfTarget(value, "//a:a_test")).isEqualTo("com.a.ATest;com.a.BTest:works with spaces")
  }

  @Test
  fun `a target of the community repository is another target than the same label of the main repository`() {
    assertThat(BazelTestRun.testFilterOfTarget(value, "@@community+//a:a_test")).isEqualTo("com.b.CTest")
  }

  @Test
  fun `a target that the value does not name fails and runs no test`() {
    for (target in listOf("//d:d_test", "//c:c_test", "//a:a", null)) {
      assertThatThrownBy { BazelTestRun.testFilterOfTarget(value, target) }
        .isInstanceOf(IllegalArgumentException::class.java)
        .hasMessageStartingWith("JB_TEST_FILTER_BY_TARGET names no class for the target $target: ")
    }
  }
}
