// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit

import com.intellij.idea.TestFor
import com.intellij.openapi.Disposable
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.python.community.common.PythonTechnology
import com.intellij.python.junit5Tests.framework.PyFakeTechnologyFilter
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlin.time.Duration.Companion.milliseconds

@TestApplication
@TestFor(issues = ["PY-94776"])
internal class PythonTechnologyTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val project: Project get() = projectFixture.get()

  @TestDisposable
  lateinit var disposable: Disposable

  private val lifetimes = CopyOnWriteArrayList<Deferred<Unit>>()

  private fun endOf(lifetime: Disposable): Deferred<Unit> =
    CompletableDeferred<Unit>().also { Disposer.register(lifetime) { it.complete(Unit) } }

  @Test
  fun `a product without technologies enables Python in every project`() {
    assertTrue(PythonTechnology.isEnabled(project))
  }

  @Test
  fun `the check follows the technologies of the Python plugin`() {
    val filter = PyFakeTechnologyFilter.install(pythonApplies = false, disposable)
    assertFalse(PythonTechnology.isEnabled(project))

    filter.pythonApplies = true
    assertTrue(PythonTechnology.isEnabled(project))
  }

  @Test
  fun `a block runs in a project with the Python technology`(): Unit = timeoutRunBlocking {
    PyFakeTechnologyFilter.install(pythonApplies = true, disposable)
    PyFakeTechnologyFilter.publishChange(project)

    PythonTechnology.whileEnabled(project) { lifetimes.add(endOf(it)) }

    waitUntil("The block did not run") { lifetimes.size == 1 }
    assertFalse(lifetimes[0].isCompleted)
  }

  @Test
  fun `a block waits until the user enables the Python technology`(): Unit = timeoutRunBlocking {
    val filter = PyFakeTechnologyFilter.install(pythonApplies = false, disposable)
    PyFakeTechnologyFilter.publishChange(project)

    PythonTechnology.whileEnabled(project) { lifetimes.add(endOf(it)) }
    delay(100.milliseconds)
    assertEquals(0, lifetimes.size)

    filter.pythonApplies = true
    PyFakeTechnologyFilter.publishChange(project)
    waitUntil("The block did not run") { lifetimes.size == 1 }
  }

  @Test
  fun `an enable runs the waiting blocks one by one in the order of the calls`(): Unit = timeoutRunBlocking {
    val filter = PyFakeTechnologyFilter.install(pythonApplies = false, disposable)
    PyFakeTechnologyFilter.publishChange(project)
    val runs = CopyOnWriteArrayList<String>()
    PythonTechnology.whileEnabled(project) {
      Thread.sleep(100)
      runs.add("first")
    }
    PythonTechnology.whileEnabled(project) { runs.add("second") }

    filter.pythonApplies = true
    PyFakeTechnologyFilter.publishChange(project)
    waitUntil("The blocks did not run") { runs.size == 2 }
    assertEquals(listOf("first", "second"), runs)
  }

  @Test
  fun `a wait for the Python technology returns after the enable`(): Unit = timeoutRunBlocking {
    val filter = PyFakeTechnologyFilter.install(pythonApplies = false, disposable)
    PyFakeTechnologyFilter.publishChange(project)
    val wait = async { PythonTechnology.awaitEnabled(project) }
    delay(100.milliseconds)
    assertFalse(wait.isCompleted)

    filter.pythonApplies = true
    PyFakeTechnologyFilter.publishChange(project)
    wait.await()
  }

  @Test
  fun `a disable ends the lifetime and the next enable runs the block again`(): Unit = timeoutRunBlocking {
    val filter = PyFakeTechnologyFilter.install(pythonApplies = true, disposable)
    PyFakeTechnologyFilter.publishChange(project)
    PythonTechnology.whileEnabled(project) { lifetimes.add(endOf(it)) }

    filter.pythonApplies = false
    PyFakeTechnologyFilter.publishChange(project)
    lifetimes[0].await()

    filter.pythonApplies = true
    PyFakeTechnologyFilter.publishChange(project)
    waitUntil("The block did not run again") { lifetimes.size == 2 }
    assertFalse(lifetimes[1].isCompleted)
  }

  @Test
  fun `a disable ends the lifetime after a running block returns`(): Unit = timeoutRunBlocking {
    val filter = PyFakeTechnologyFilter.install(pythonApplies = true, disposable)
    PyFakeTechnologyFilter.publishChange(project)
    val started = CompletableDeferred<Deferred<Unit>>()
    val mayReturn = CountDownLatch(1)
    try {
      launch(Dispatchers.IO) {
        PythonTechnology.whileEnabled(project) {
          started.complete(endOf(it))
          mayReturn.await()
        }
      }
      val end = started.await()

      filter.pythonApplies = false
      val disable = launch { PyFakeTechnologyFilter.publishChange(project) }
      delay(100.milliseconds)
      assertFalse(end.isCompleted)

      mayReturn.countDown()
      disable.join()
      assertTrue(end.isCompleted)
    }
    finally {
      mayReturn.countDown()
    }
  }

  @Test
  fun `the next block and a later disable work after a cancelled block`(): Unit = timeoutRunBlocking {
    val filter = PyFakeTechnologyFilter.install(pythonApplies = false, disposable)
    PyFakeTechnologyFilter.publishChange(project)
    PythonTechnology.whileEnabled(project) { throw ProcessCanceledException() }
    PythonTechnology.whileEnabled(project) { lifetimes.add(endOf(it)) }

    filter.pythonApplies = true
    PyFakeTechnologyFilter.publishChange(project)
    assertEquals(1, lifetimes.size)

    filter.pythonApplies = false
    PyFakeTechnologyFilter.publishChange(project)
    assertTrue(lifetimes[0].isCompleted)
  }

  @Test
  fun `a change of another technology keeps the lifetime`(): Unit = timeoutRunBlocking {
    PyFakeTechnologyFilter.install(pythonApplies = true, disposable)
    PyFakeTechnologyFilter.publishChange(project)
    PythonTechnology.whileEnabled(project) { lifetimes.add(endOf(it)) }
    waitUntil("The block did not run") { lifetimes.size == 1 }

    PyFakeTechnologyFilter.publishChange(project)
    delay(100.milliseconds)

    assertEquals(1, lifetimes.size)
    assertFalse(lifetimes[0].isCompleted)
  }
}