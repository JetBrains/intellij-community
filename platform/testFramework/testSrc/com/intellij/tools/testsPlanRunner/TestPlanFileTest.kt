// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tools.testsPlanRunner

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class TestPlanFileTest {
  @Test
  fun `the reader takes the shard count, the jars and the shard of each unit`() {
    val plan = TestPlanFile.parse("version\t1\nshards\t2\njar\ta.jar\njar\tb.jar\n0\tpkg.A\n1\tpkg.B\$Nested\n", "x.testplan")

    assertThat(plan.shardCount).isEqualTo(2)
    assertThat(plan.jars).containsExactly("a.jar", "b.jar")
    assertThat(plan.shardOfUnit).containsExactlyInAnyOrderEntriesOf(mapOf("pkg.A" to 0, "pkg.B\$Nested" to 1))
  }

  @Test
  fun `the reader refuses a malformed plan with the line`() {
    assertRefused("version\t2\n", "x.testplan:1: expected the line `version\\t1`, but got `version\t2`")
    assertRefused("version\t1\nshards\t0\n", "x.testplan:2: expected the line `shards\\t<count>` with a count above 0")
    assertRefused("version\t1\nshards\t2\njar\ta.jar\n2\tpkg.A\n", "x.testplan:4: expected a shard from 0 to 1, but got `2`")
    assertRefused("version\t1\nshards\t1\n0\tpkg.A\njar\ta.jar\n", "x.testplan:4: expected a shard from 0 to 0, but got `jar`")
    assertRefused("version\t1\nshards\t1\n0\tpkg.A\n0\tpkg.A\n", "x.testplan:4: the unit pkg.A has a second line")
    assertRefused("version\t1\nshards\t1\n0 pkg.A\n", "x.testplan:3: expected `jar\\t<name>` or `<shard>\\t<class>`, but got `0 pkg.A`")
  }

  private fun assertRefused(text: String, message: String) {
    assertThatThrownBy { TestPlanFile.parse(text, "x.testplan") }.isInstanceOf(IllegalArgumentException::class.java).hasMessage(message)
  }
}
