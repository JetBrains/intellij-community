// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.state

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * A change of the override notifies the listeners also when the value stays the same. The Remote Development backend
 * needs that event to send an override to the frontend, or to remove it there.
 */
class ObservableStateOverridingTest {
  private class TestState : ObservableState() {
    var size: Int by property(1)
  }

  /**
   * A state whose modifier refuses a negative size.
   */
  private class CheckedState : ObservableState() {
    var size: Int by property(
      initialValue = 1,
      outValueModifier = CustomOutValueModifier {
        require(it >= 0)
        it
      },
    )
  }

  /**
   * A state whose default fails while [failing] is set.
   */
  private class FailingDefaultState : ObservableState() {
    var failing: Boolean = false
    var size: Int by property(
      initialValue = 1,
      defaultValueCalculator = SyncDefaultValueCalculator {
        check(!failing)
        1
      },
    )
  }

  private val events = mutableListOf<String>()

  @Test
  fun testAnOverrideWithTheSameValueNotifiesTheOverridingOnly() {
    val state = TestState().recordEvents()

    state.size = 1

    assertEquals(listOf("overriding size"), events)
  }

  @Test
  fun testARemovedOverrideWithTheSameValueNotifiesTheOverridingOnly() {
    val state = TestState()
    state.size = 1
    state.recordEvents()

    state.clearOverriding(state::size)

    assertEquals(listOf("overriding size"), events)
  }

  @Test
  fun testAChangedValueNotifiesTheValueAndThenTheOverriding() {
    val state = TestState().recordEvents()

    state.size = 2
    state.size = 3
    state.clearOverriding(state::size)

    assertEquals(
      listOf("changed size", "overriding size", "changed size", "changed size", "overriding size"),
      events,
    )
  }

  /**
   * The property computes its value before it stores the override, so a failing modifier changes nothing.
   */
  @Test
  fun testAFailingModifierStoresNoOverride() {
    val state = CheckedState().recordEvents()

    assertThrows(IllegalArgumentException::class.java) {
      state.size = -1
    }

    assertFalse(state.isOverridden(state::size))
    assertEquals(1, state.size)
    assertEquals(emptyList<String>(), events)
  }

  /**
   * The property computes its default before it removes the override, so a failing calculator changes nothing.
   */
  @Test
  fun testAFailingDefaultKeepsTheOverride() {
    val state = FailingDefaultState()
    state.size = 5
    state.failing = true
    state.recordEvents()

    assertThrows(IllegalStateException::class.java) {
      state.clearOverriding(state::size)
    }

    assertTrue(state.isOverridden(state::size))
    assertEquals(5, state.size)
    assertEquals(emptyList<String>(), events)
  }

  private fun <S : ObservableState> S.recordEvents(): S {
    addPropertyChangeListener(object : ObservableStateListener {
      override fun propertyChanged(event: ObservableStateListener.PropertyChangeEvent) {
        events.add("changed ${event.propertyName}")
      }

      override fun overridingChanged(state: ObservableState, propertyName: String) {
        events.add("overriding $propertyName")
      }
    })
    return this
  }
}
