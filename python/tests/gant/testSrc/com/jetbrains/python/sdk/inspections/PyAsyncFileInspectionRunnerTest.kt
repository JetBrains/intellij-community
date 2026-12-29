// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk.inspections

import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems

import com.intellij.idea.TestFor
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.psi.PsiFile
import com.intellij.python.pytools.backend.PipPyTool
import com.intellij.python.pytools.backend.PyExecutableCache
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntilAssertSucceeds
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.python.junit5Tests.framework.pyProjectFixture
import com.intellij.python.pyproject.model.internal.MODEL_REBUILD
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.jetbrains.python.sdk.PythonInterpreterListener
import com.intellij.util.ref.GCUtil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.lang.ref.Reference
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val PROGRESS_TITLE = "Test Progress"

@TestApplication
@Subsystems.Inspections
@Layers.Functional
class PyAsyncFileInspectionRunnerTest {

  private val projectFixture = projectFixture()
  private val pyProject by projectFixture.pyProjectFixture()
  private val otherPyProject by projectFixture.pyProjectFixture(tempPathFixture())
  private val module: Module get() = pyProject.residesOnModule
  private lateinit var expectedFixes: List<InterpreterFix>

  @BeforeEach
  fun setUp() {
    expectedFixes = listOf(TestInterpreterFix("Test Fix"))
  }

  @Test
  fun testInspectionNotBlocked(): Unit = timeoutRunBlocking {
    val barrier = CompletableDeferred<Unit>()
    val runner = PyAsyncFileInspectionRunner(PROGRESS_TITLE) {
      barrier.await()
      InspectionRunnerResult(expectedFixes, true)
    }

    // We expect the first call to return null immediately (as we don't have calculated result yet)
    assertNull(runner.runInspection(module))

    barrier.complete(Unit)
    waitUntilAssertSucceeds(timeout = 5.seconds) {
      val result = runner.runInspection(module)
      assertNotNull(result)
      assertEquals(expectedFixes.size, result!!.size)
    }
  }

  @Test
  fun testInspectionResultCached(): Unit = timeoutRunBlocking(timeout = 30.seconds) {
    var callCount = 0
    val runner = PyAsyncFileInspectionRunner(PROGRESS_TITLE, cacheTtl = 10.seconds) {
      callCount++
      InspectionRunnerResult(expectedFixes, true)
    }

    waitUntilAssertSucceeds(timeout = 5.seconds) {
      val result = runner.runInspection(module)
      assertNotNull(result)
      assertEquals(expectedFixes.size, result!!.size)
    }

    (1..100).map {
      launch {
        val randomDelay = Random.nextInt(2000).milliseconds
        delay(randomDelay)
        runner.runInspection(module)
      }
    }.joinAll()

    val result = runner.runInspection(module)
    assertNotNull(result)
    assertEquals(expectedFixes.size, result!!.size)
    assertEquals(1, callCount)
  }

  @Test
  fun testInspectionResultNotCached(): Unit = timeoutRunBlocking {
    var callCount = 0
    val runner = PyAsyncFileInspectionRunner(PROGRESS_TITLE) {
      delay(500.milliseconds)
      callCount++
      InspectionRunnerResult(expectedFixes, false)
    }

    // First run, no result yet
    assertNull(runner.runInspection(module))

    // Wait for the result of the first run
    waitUntilAssertSucceeds(timeout = 5.seconds) {
      val result = runner.runInspection(module)
      assertNotNull(result)
      assertEquals(expectedFixes.size, result!!.size)
      assertEquals(1, callCount)
    }

    // Should start second run, no result from the cache is returned
    assertNull(runner.runInspection(module))

    // Wait for the result of the second run
    waitUntilAssertSucceeds(timeout = 5.seconds) {
      val result = runner.runInspection(module)
      assertNotNull(result)
      assertEquals(expectedFixes.size, result!!.size)
      assertEquals(2, callCount)
    }
  }

  /** The cache lives longer than the test, so only the rebuild can make the runner compute the fixes again. */
  @Test
  @TestFor(issues = ["PY-89606"])
  fun testRebuildOfPyProjectModelComputesFixesAgain(): Unit = timeoutRunBlocking {
    val fixCount = AtomicInteger(1)
    val computations = AtomicInteger()
    val laterComputations = CompletableDeferred<Unit>()
    val runner = PyAsyncFileInspectionRunner(PROGRESS_TITLE, cacheTtl = 10.minutes) {
      if (computations.incrementAndGet() > 1) laterComputations.await()
      InspectionRunnerResult(List(fixCount.get()) { TestInterpreterFix("Fix $it") }, true)
    }
    waitUntilAssertSucceeds(timeout = 5.seconds) {
      assertThat(runner.runInspection(module)).hasSize(1)
    }

    fixCount.set(2)
    val project = module.project
    project.messageBus.syncPublisher(MODEL_REBUILD).modelRebuilt(project)

    assertThat(runner.runInspection(module))
      .describedAs("the old fixes stay on screen while the new ones are computed")
      .hasSize(1)
    laterComputations.complete(Unit)
    waitUntilAssertSucceeds(timeout = 5.seconds) {
      assertThat(runner.runInspection(module))
        .describedAs("the fixes computed after the rebuild of the pyproject.toml model")
        .hasSize(2)
    }
  }

  /** The cache lives longer than the test, so only the change of a tool can make the runner compute the fixes again. */
  @Test
  @TestFor(issues = ["PY-95370"])
  fun testChangedToolComputesFixesAgain(): Unit = timeoutRunBlocking {
    val fixCount = AtomicInteger(1)
    val runner = PyAsyncFileInspectionRunner(PROGRESS_TITLE, cacheTtl = 10.minutes) {
      InspectionRunnerResult(List(fixCount.get()) { TestInterpreterFix("Fix $it") }, true)
    }
    waitUntilAssertSucceeds(timeout = 5.seconds) {
      assertThat(runner.runInspection(module)).hasSize(1)
    }

    fixCount.set(2)
    PyExecutableCache.getInstance().invalidate(LocalEelDescriptor, PipPyTool.getInstance())

    waitUntilAssertSucceeds(timeout = 5.seconds) {
      assertThat(runner.runInspection(module))
        .describedAs("the fixes computed after the change of the tool")
        .hasSize(2)
    }
  }

  /** The cache lives longer than the test, so only the event can remove the fixes. */
  @Test
  fun testInterpreterChangeRemovesFixesOfItsProjectOnly(): Unit = timeoutRunBlocking {
    val computations = AtomicInteger()
    val runner = PyAsyncFileInspectionRunner(PROGRESS_TITLE, cacheTtl = 10.minutes) {
      computations.incrementAndGet()
      InspectionRunnerResult(expectedFixes, true)
    }
    waitUntilAssertSucceeds(timeout = 5.seconds) { assertNotNull(runner.runInspection(module)) }
    val publisher = ApplicationManager.getApplication().messageBus.syncPublisher(PythonInterpreterListener.TOPIC)

    publisher.interpreterChanged(otherPyProject, null, null)
    assertNotNull(runner.runInspection(module))
    assertEquals(1, computations.get())

    publisher.interpreterChanged(pyProject, null, null)
    waitUntilAssertSucceeds(timeout = 5.seconds) {
      assertNotNull(runner.runInspection(module))
      assertEquals(2, computations.get())
    }
  }

  /** The test holds the fix weakly, and not the module: the platform can hold a disposed module for a time of its own. */
  @Test
  fun testDisposedModuleRemovesItsFixes(): Unit = timeoutRunBlocking {
    val disposed = otherPyProject.residesOnModule
    var fix: WeakReference<InterpreterFix>? = null
    val runner = PyAsyncFileInspectionRunner(PROGRESS_TITLE, cacheTtl = 10.minutes) {
      val created = TestInterpreterFix("Fix")
      fix = WeakReference(created)
      InspectionRunnerResult(listOf(created), true)
    }
    waitUntilAssertSucceeds(timeout = 5.seconds) { assertNotNull(runner.runInspection(disposed)) }

    edtWriteAction { ModuleManager.getInstance(disposed.project).disposeModule(disposed) }

    GCUtil.tryGcSoftlyReachableObjects { fix?.get() == null }
    assertNull(fix?.get(), "the cache of the runner holds the fix of a disposed module")
    Reference.reachabilityFence(runner)
  }
}

private class TestInterpreterFix(val name: String) : InterpreterFix {
  override fun createActionLink(module: Module, project: Project, psiFile: PsiFile, executor: BusyGuardExecutor): com.intellij.ui.components.ActionLink {
    return com.intellij.ui.components.ActionLink(name) {}
  }
}