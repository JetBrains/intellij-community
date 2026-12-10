// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.minimap

import com.intellij.ide.minimap.hover.MinimapHoverStateMachine
import com.intellij.ide.minimap.hover.MinimapHoverStateMachine.Companion.INITIAL_HOVER_DELAY
import com.intellij.ide.minimap.hover.MinimapHoverStateMachine.Companion.LEAVE_DELAY
import com.intellij.ide.minimap.hover.MinimapHoverStateMachine.Companion.RESHOW_WINDOW
import com.intellij.ide.minimap.hover.MinimapHoverTarget
import com.intellij.ide.minimap.render.MinimapRenderEntry
import com.intellij.ide.structureView.StructureViewTreeElement
import com.intellij.ide.util.treeView.smartTree.TreeElement
import com.intellij.navigation.ItemPresentation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import java.awt.Rectangle
import java.awt.geom.Rectangle2D
import javax.swing.Icon
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class MinimapHoverStateMachineTest {
  private val firstEntry = entry("first")
  private val first = target(firstEntry, "first", y = 0)
  private val firstMoved = target(firstEntry, "first", y = 5)
  private val second = target(entry("second"), "second", y = 20)
  private val parent = MinimapHoverTarget(entry("parent"), Rectangle(0, 0, 100, 100), "parent", icon = null, declarationWidth = 50)

  @Test
  fun testFirstTargetWaitsInitialDelay(): Unit = runTest {
    val machine = stateMachine()

    machine.updateTarget(first)
    advance(INITIAL_HOVER_DELAY - 1.milliseconds)
    assertNull(machine.activeTarget())

    advance(1.milliseconds)
    assertSame(first, machine.activeTarget())
  }

  @Test
  fun testRepeatedTargetKeepsInitialDelay(): Unit = runTest {
    val machine = stateMachine()

    machine.updateTarget(first)
    advance(INITIAL_HOVER_DELAY / 2)
    machine.updateTarget(first)
    advance(INITIAL_HOVER_DELAY / 2)

    assertSame(first, machine.activeTarget())
  }

  @Test
  fun testPendingTargetOfSameEntryKeepsInitialDelay(): Unit = runTest {
    val machine = stateMachine()

    machine.updateTarget(first)
    advance(INITIAL_HOVER_DELAY / 2)
    machine.updateTarget(firstMoved)
    advance(INITIAL_HOVER_DELAY / 2)

    assertSame(firstMoved, machine.activeTarget())
  }

  @Test
  fun testNewTargetRestartsInitialDelay(): Unit = runTest {
    val machine = stateMachine()

    machine.updateTarget(first)
    advance(INITIAL_HOVER_DELAY / 2)
    machine.updateTarget(second)
    advance(INITIAL_HOVER_DELAY - 1.milliseconds)
    assertNull(machine.activeTarget())

    advance(1.milliseconds)
    assertSame(second, machine.activeTarget())
  }

  @Test
  fun testSwitchIsImmediate(): Unit = runTest {
    val machine = activeStateMachine()

    machine.updateTarget(second)

    assertSame(second, machine.activeTarget())
  }

  @Test
  fun testSwitchToEnclosingTargetWaitsLeaveDelay(): Unit = runTest {
    val machine = activeStateMachine()

    machine.updateTarget(parent)
    advance(LEAVE_DELAY - 1.milliseconds)
    assertSame(first, machine.activeTarget())

    advance(1.milliseconds)
    assertSame(parent, machine.activeTarget())
  }

  @Test
  fun testSiblingDuringEnclosingDelaySwitchesAtOnce(): Unit = runTest {
    val machine = activeStateMachine()

    machine.updateTarget(parent)
    advance(LEAVE_DELAY / 2)
    machine.updateTarget(second)
    assertSame(second, machine.activeTarget())

    advance(LEAVE_DELAY)
    assertSame(second, machine.activeTarget())
  }

  @Test
  fun testSwitchToEnclosedTargetIsImmediate(): Unit = runTest {
    val machine = stateMachine()
    machine.updateTarget(parent)
    advance(INITIAL_HOVER_DELAY)

    machine.updateTarget(first)

    assertSame(first, machine.activeTarget())
  }

  @Test
  fun testLeaveKeepsTargetForLeaveDelay(): Unit = runTest {
    val machine = activeStateMachine()

    machine.leaveTarget()
    advance(LEAVE_DELAY - 1.milliseconds)
    assertSame(first, machine.activeTarget())

    advance(1.milliseconds)
    assertNull(machine.activeTarget())
  }

  @Test
  fun testTargetDuringLeaveDelaySwitchesAtOnce(): Unit = runTest {
    val machine = activeStateMachine()

    machine.leaveTarget()
    advance(LEAVE_DELAY / 2)
    machine.updateTarget(second)
    assertSame(second, machine.activeTarget())

    advance(LEAVE_DELAY)
    assertSame(second, machine.activeTarget())
  }

  @Test
  fun testSyncKeepsPendingLeave(): Unit = runTest {
    val machine = activeStateMachine()

    machine.leaveTarget()
    machine.syncActiveTarget(firstMoved)
    assertSame(firstMoved, machine.activeTarget())

    advance(LEAVE_DELAY)
    assertNull(machine.activeTarget())
  }

  @Test
  fun testLeaveCancelsPendingTarget(): Unit = runTest {
    val machine = stateMachine()

    machine.updateTarget(first)
    machine.leaveTarget()
    advance(INITIAL_HOVER_DELAY)

    assertNull(machine.activeTarget())
  }

  @Test
  fun testTargetInReshowWindowIsImmediate(): Unit = runTest {
    val machine = activeStateMachine()

    machine.updateTarget(null)
    advance(RESHOW_WINDOW - 1.milliseconds)
    machine.updateTarget(second)

    assertSame(second, machine.activeTarget())
  }

  @Test
  fun testTargetAfterReshowWindowWaitsInitialDelay(): Unit = runTest {
    val machine = activeStateMachine()

    machine.updateTarget(null)
    advance(RESHOW_WINDOW)
    machine.updateTarget(second)
    assertNull(machine.activeTarget())

    advance(INITIAL_HOVER_DELAY)
    assertSame(second, machine.activeTarget())
  }

  @Test
  fun testTargetAfterResetWaitsInitialDelay(): Unit = runTest {
    val machine = activeStateMachine()

    machine.reset()
    assertNull(machine.activeTarget())
    machine.updateTarget(second)
    assertNull(machine.activeTarget())

    advance(INITIAL_HOVER_DELAY)
    assertSame(second, machine.activeTarget())
  }

  @Test
  fun testStateChangesReachListener(): Unit = runTest {
    val changes = mutableListOf<MinimapHoverTarget?>()
    val machine = stateMachine { changes.add(it) }

    machine.updateTarget(first)
    advance(INITIAL_HOVER_DELAY)
    machine.updateTarget(second)
    machine.updateTarget(null)

    assertEquals(listOf(first, second, null), changes)
  }

  private fun TestScope.stateMachine(onStateChanged: (MinimapHoverTarget?) -> Unit = {}): MinimapHoverStateMachine {
    return MinimapHoverStateMachine(backgroundScope, EmptyCoroutineContext, testScheduler.timeSource, onStateChanged)
  }

  private fun TestScope.activeStateMachine(): MinimapHoverStateMachine {
    val machine = stateMachine()
    machine.updateTarget(first)
    advance(INITIAL_HOVER_DELAY)
    assertSame(first, machine.activeTarget())
    return machine
  }

  private fun TestScope.advance(duration: Duration) {
    testScheduler.advanceTimeBy(duration)
    testScheduler.runCurrent()
  }

  private fun entry(text: String): MinimapRenderEntry {
    return MinimapRenderEntry(element = StructureElement(text), rect2d = Rectangle2D.Double())
  }

  private fun target(entry: MinimapRenderEntry, text: String, y: Int): MinimapHoverTarget {
    return MinimapHoverTarget(entry, Rectangle(0, y, 100, 10), text, icon = null, declarationWidth = 50)
  }

  private class StructureElement(private val text: String) : StructureViewTreeElement {
    override fun getValue(): Any = text

    override fun getPresentation(): ItemPresentation {
      return object : ItemPresentation {
        override fun getPresentableText(): String = text
        override fun getIcon(unused: Boolean): Icon? = null
      }
    }

    override fun getChildren(): Array<TreeElement> = TreeElement.EMPTY_ARRAY
  }
}
