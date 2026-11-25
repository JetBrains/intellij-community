// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.search

import com.intellij.idea.TestFor
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.util.Processor
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The inheritor search on a background thread lets a write action run between two found inheritors.
 *
 * Each probe runs the search on the test thread, which is not the EDT. The consumer requests a write action on the EDT
 * at the first inheritor and waits until the write action is pending. At the next inheritor, the write action is done.
 */
@TestFor(classes = [PyClassInheritorsSearchExecutor::class], issues = ["PY-92739"])
@Subsystems.CodeInsight
@Components.Navigation
@Layers.Functional
class PyClassInheritorsSearchTest : PyCodeInsightTestCase() {

  @Test
  fun `a write action runs before the deep search reports the inheritor of an inheritor`() {
    val base = configureBase("""
      class Base:
          pass

      class Child(Base):
          pass

      class GrandChild(Child):
          pass
    """.trimIndent())

    val probe = searchWithWriteActionRequest(base, checkDeep = true)

    assertEquals(listOf("Child", "GrandChild"), probe.inheritors)
    assertTrue(probe.writeActionDoneAtNextInheritor, "The write action waited for the whole deep search")
  }

  @Test
  fun `a write action runs before the search reports the next direct inheritor`() {
    val base = configureBase("""
      class Base:
          pass

      class First(Base):
          pass

      class Second(Base):
          pass
    """.trimIndent())

    val probe = searchWithWriteActionRequest(base, checkDeep = false)

    assertEquals(setOf("First", "Second"), probe.inheritors.toSet())
    assertTrue(probe.writeActionDoneAtNextInheritor, "The write action waited for the whole search")
  }

  private fun configureBase(text: String): PyClass = runInEdtAndGet {
    (myFixture.configureByText("a.py", text) as PyFile).findTopLevelClass("Base")!!
  }

  private class Probe(val inheritors: List<String?>, val writeActionDoneAtNextInheritor: Boolean)

  private fun searchWithWriteActionRequest(base: PyClass, checkDeep: Boolean): Probe {
    val writeActionRequested = AtomicBoolean()
    val writeActionDone = CountDownLatch(1)
    val inheritors = mutableListOf<String?>()
    var writeActionDoneAtNextInheritor = false
    PyClassInheritorsSearch.search(base, checkDeep).forEach(Processor { inheritor ->
      inheritors += inheritor.name
      if (inheritors.size == 1) {
        ApplicationManager.getApplication().invokeLater {
          writeActionRequested.set(true)
          ApplicationManager.getApplication().runWriteAction { writeActionDone.countDown() }
        }
        waitUntilWriteActionPending(writeActionRequested)
      }
      else if (inheritors.size == 2) {
        writeActionDoneAtNextInheritor = writeActionDone.count == 0L
      }
      true
    })
    assertTrue(writeActionDone.await(WAIT_SECONDS, TimeUnit.SECONDS), "The write action did not run")
    return Probe(inheritors, writeActionDoneAtNextInheritor)
  }

  private fun waitUntilWriteActionPending(writeActionRequested: AtomicBoolean) {
    val application = ApplicationManagerEx.getApplicationEx()
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS)
    while (!writeActionRequested.get() || !application.isWriteActionPending) {
      check(System.nanoTime() < deadline) { "The write action did not become pending" }
      Thread.sleep(1)
    }
  }

  private companion object {
    const val WAIT_SECONDS = 10L
  }
}
