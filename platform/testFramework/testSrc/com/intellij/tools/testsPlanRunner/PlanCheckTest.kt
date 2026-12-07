// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tools.testsPlanRunner

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.platform.engine.discovery.DiscoverySelectors.selectClass

class PlanCheckTest {
  private val selectors = listOf(selectClass(Covered::class.java), selectClass(Missed::class.java), selectClass(NoTests::class.java))

  @Test
  fun `the check names each class with tests that is no unit of the plan`() {
    val plan = TestPlanFile(1, setOf("tests.jar"), mapOf(Covered::class.java.name to 0))

    assertThat(PlanCheck.missingUnits(plan, selectors)).containsExactly(Missed::class.java.name)
    assertThatThrownBy { PlanCheck.check(plan, "x.testplan", selectors, javaClass.classLoader) }
      .isInstanceOf(IllegalStateException::class.java)
      .hasMessageStartingWith("The scan of the plan jars found top-level classes with tests that are no unit of the test plan " +
                              "x.testplan: " +
                              Missed::class.java.name + " (in ")
  }

  @Test
  fun `a nested class of a unit is no missing unit`() {
    val plan = TestPlanFile(1, setOf("tests.jar"), mapOf(Covered::class.java.name to 0, Missed::class.java.name to 0))

    assertThat(PlanCheck.missingUnits(plan, selectors)).isEmpty()
  }

  @Test
  fun `a plan with every class with tests passes the check`() {
    val plan = TestPlanFile(1, setOf("tests.jar"), mapOf(Covered::class.java.name to 0, Missed::class.java.name to 0))

    PlanCheck.check(plan, "x.testplan", selectors, javaClass.classLoader)
  }

  @Test
  fun `only the first shard and a run without shards do the check`() {
    val plan = TestPlanFile(2, setOf("tests.jar"), mapOf(Covered::class.java.name to 0, Missed::class.java.name to 1))

    assertThat(PlanCheck.runsIn(PlanShard.of(plan, null, null))).isTrue()
    assertThat(PlanCheck.runsIn(PlanShard.of(plan, "2", "0"))).isTrue()
    assertThat(PlanCheck.runsIn(PlanShard.of(plan, "2", "1"))).isFalse()
  }

  class Covered {
    @Test
    fun covered() {
    }

    @Nested
    inner class Inner {
      @Test
      fun inner() {
      }
    }
  }

  class Missed {
    @Test
    fun missed() {
    }
  }

  class NoTests
}
