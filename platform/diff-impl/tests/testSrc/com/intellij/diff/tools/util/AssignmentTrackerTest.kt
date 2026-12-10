// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diff.tools.util

import com.intellij.diff.impl.AssignmentTracker
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.fail

@TestApplication
class AssignmentTrackerTest {
  @Test
  fun testCallbackOrderForNestedAssignments(): Unit = timeoutRunBlocking {
    val events = mutableListOf<String>()
    val tracker = object : AssignmentTracker() {
      override fun onEachAssignment() {
        events += "onEachAssignment"
      }

      override fun onEachUnassignment() {
        events += "onEachUnassignment"
      }

      override fun onFirstAssignment() {
        events += "onFirstAssignment"
      }

      override fun onLastUnassignment() {
        events += "onLastUnassignment"
      }
    }

    withContext(Dispatchers.EDT) {
      tracker.onAssigned(true)
      tracker.onAssigned(true)
      tracker.onAssigned(false)
      tracker.onAssigned(false)
      tracker.onAssigned(true)
      tracker.onAssigned(false)
    }

    assertEquals(
      listOf(
        "onFirstAssignment",
        "onEachAssignment",
        "onEachAssignment",
        "onEachUnassignment",
        "onEachUnassignment",
        "onLastUnassignment",
        "onFirstAssignment",
        "onEachAssignment",
        "onEachUnassignment",
        "onLastUnassignment",
      ),
      events,
    )
  }

  @Test
  fun testExceptionFromOverriddenCallbackIsNotPropagated(): Unit = timeoutRunBlocking {
    val tracker = object : AssignmentTracker() {
      override fun onEachAssignment() {
        throw NullPointerException("shall not be propagated")
      }
    }

    withContext(Dispatchers.EDT) {
      LoggedErrorProcessor.executeWith<RuntimeException>(MyLoggedErrorProcessor) {
        try {
          tracker.onAssigned(true)
        }
        catch (t: Throwable) {
          fail("Exception should not be propagated from AssignmentTracker.onAssigned: $t")
        }
      }
    }
  }

  private object MyLoggedErrorProcessor : LoggedErrorProcessor() {
    override fun processError(category: String, message: String, details: Array<out String>, t: Throwable?): MutableSet<Action> {
      if (category.contains("AssignmentTracker") && t is NullPointerException) {
        return Action.NONE
      }
      return Action.ALL
    }
  }
}
