// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diagnostic

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * Overlapping freeze thread dumps share one coroutine dump slot. A dump that does not get it skips its coroutine dump without waiting.
 */
internal class CoroutineDumpGateTest {
  private val gate = CoroutineDumpGate()

  @Test
  fun `a second dump skips the coroutine dump while the first one builds it`() {
    val slots = gate.withSlot { first -> first to gate.withSlot { second -> second } }

    assertThat(slots).isEqualTo(true to false)
  }

  @Test
  fun `the next dump gets the slot after the previous one is done`() {
    gate.withSlot { }

    assertThat(gate.withSlot { it }).isTrue()
  }

  @Test
  fun `the next dump gets the slot after the previous one failed`() {
    assertThrows<IllegalStateException> { gate.withSlot { error("the coroutine dump failed") } }

    assertThat(gate.withSlot { it }).isTrue()
  }
}
