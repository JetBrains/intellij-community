// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.project

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.replaceService
import com.intellij.util.concurrency.ThreadingAssertions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * Checks that the project [SmartModeScheduler] takes its mode from the first [SmartModeProvider].
 */
@TestApplication
class SmartModeSchedulerImplTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  @TestDisposable
  lateinit var disposable: Disposable

  private val project: Project get() = projectFixture.get()
  private val scheduler: SmartModeScheduler get() = project.service<SmartModeScheduler>()

  /** Reports the mode of its flow. */
  private class FakeProvider(mode: Int) : SmartModeProvider {
    val mode: MutableStateFlow<Int> = MutableStateFlow(mode)

    override fun getCurrentMode(project: Project): Int = mode.value

    override fun modeChanged(project: Project): Flow<*> = mode
  }

  /** Reports one mode and never a change. */
  private class ConstantProvider(private val mode: Int) : SmartModeProvider {
    override fun getCurrentMode(project: Project): Int = mode

    override fun modeChanged(project: Project): Flow<*> = emptyFlow<Nothing>()
  }

  /** Uses the scanner of the project, but reports its own scanning state. */
  private class FakeScanner(scanner: UnindexedFilesScannerExecutor, running: Boolean) : UnindexedFilesScannerExecutor by scanner {
    override val isRunning: MutableStateFlow<Boolean> = MutableStateFlow(running)
    override val startedOrStoppedEvent: Flow<*> get() = isRunning
  }

  @BeforeEach
  fun setUp() {
    IndexingTestUtil.waitUntilIndexesAreReady(project)
    // The service is lazy. Create it before a test masks the providers.
    scheduler.getCurrentMode()
  }

  /** Masks the providers until [parentDisposable] is disposed. A mask must end before the next one starts. */
  private fun useProviders(vararg providers: SmartModeProvider, parentDisposable: Disposable = disposable) {
    ExtensionTestUtil.maskExtensions(SmartModeProvider.EP_NAME, providers.toList(), parentDisposable)
  }

  /** Schedules a runnable that checks the EDT contract, and returns its run counter. */
  private fun schedule(): AtomicInteger {
    val runs = AtomicInteger()
    scheduler.runWhenSmart {
      ThreadingAssertions.assertEventDispatchThread()
      assertFalse(ApplicationManager.getApplication().isWriteAccessAllowed)
      runs.incrementAndGet()
    }
    return runs
  }

  private suspend fun assertHeld(runs: AtomicInteger) {
    withContext(Dispatchers.EDT) {
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }
    assertEquals(0, runs.get())
  }

  private suspend fun awaitRun(runs: AtomicInteger) {
    withContext(Dispatchers.EDT) {
      PlatformTestUtil.waitWithEventsDispatching("The runnable did not run", { runs.get() == 1 }, 10)
    }
  }

  @Test
  fun `a dumb provider holds the runnable until it reports smart mode`(): Unit = timeoutRunBlocking {
    val provider = FakeProvider(SmartModeScheduler.DUMB)
    useProviders(provider)
    assertEquals(SmartModeScheduler.DUMB, scheduler.getCurrentMode())
    val runs = schedule()
    assertHeld(runs)

    provider.mode.value = 0
    awaitRun(runs)
    assertEquals(0, scheduler.getCurrentMode())
  }

  @Test
  fun `the first provider supplies the mode`() {
    val dumbFirst = Disposer.newDisposable(disposable)
    useProviders(ConstantProvider(SmartModeScheduler.DUMB), ConstantProvider(0), parentDisposable = dumbFirst)
    assertEquals(SmartModeScheduler.DUMB, scheduler.getCurrentMode())
    Disposer.dispose(dumbFirst)

    useProviders(ConstantProvider(0), ConstantProvider(SmartModeScheduler.DUMB))
    assertEquals(0, scheduler.getCurrentMode())
  }

  @Test
  fun `a change of the providers runs the held runnable`(): Unit = timeoutRunBlocking {
    // The provider never emits, so only the change of the providers can release the runnable.
    val dumbProvider = Disposer.newDisposable(disposable)
    useProviders(ConstantProvider(SmartModeScheduler.DUMB), parentDisposable = dumbProvider)
    val runs = schedule()
    assertHeld(runs)

    Disposer.dispose(dumbProvider)
    awaitRun(runs)
  }

  @Test
  fun `the mode is smart without a provider`(): Unit = timeoutRunBlocking {
    useProviders()
    assertEquals(0, scheduler.getCurrentMode())
    // On the EDT in smart mode, runWhenSmart runs the runnable at once.
    withContext(Dispatchers.EDT) {
      var runs = 0
      scheduler.runWhenSmart { runs++ }
      assertEquals(1, runs)
    }
  }

  @Test
  fun `the default project is always smart`() {
    useProviders(ConstantProvider(SmartModeScheduler.DUMB))
    val defaultProject = ProjectManager.getInstance().defaultProject
    assertEquals(0, defaultProject.service<SmartModeScheduler>().getCurrentMode())
  }

  @Test
  fun `the scheduler stops the collection of a replaced provider`(): Unit = timeoutRunBlocking {
    val provider = FakeProvider(SmartModeScheduler.DUMB)
    val providerDisposable = Disposer.newDisposable(disposable)
    useProviders(provider, parentDisposable = providerDisposable)
    // The scheduler of the default project can collect too.
    withContext(Dispatchers.EDT) {
      PlatformTestUtil.waitWithEventsDispatching("The scheduler did not collect the provider", { provider.mode.subscriptionCount.value > 0 }, 10)
    }

    Disposer.dispose(providerDisposable)
    withContext(Dispatchers.EDT) {
      PlatformTestUtil.waitWithEventsDispatching("The scheduler did not stop the collection", { provider.mode.subscriptionCount.value == 0 }, 10)
    }
  }

  @Test
  fun `the registered provider holds the runnable in dumb mode`(): Unit = timeoutRunBlocking {
    val token = DumbModeTestUtils.startEternalDumbModeTask(project)
    val runs = try {
      assertEquals(SmartModeScheduler.DUMB, scheduler.getCurrentMode())
      schedule().also { assertHeld(it) }
    }
    finally {
      DumbModeTestUtils.endEternalDumbModeTaskAndWaitForSmartMode(project, token)
    }
    awaitRun(runs)
    assertEquals(0, scheduler.getCurrentMode())
  }

  @Test
  fun `the registered provider holds the runnable while the scanning runs`(): Unit = timeoutRunBlocking {
    val scanner = FakeScanner(UnindexedFilesScannerExecutor.getInstance(project), running = true)
    project.replaceService(UnindexedFilesScannerExecutor::class.java, scanner, disposable)
    // The same providers again, so the scheduler collects the fake scanner.
    useProviders(*SmartModeProvider.EP_NAME.extensionList.toTypedArray())
    assertEquals(SmartModeScheduler.SCANNING, scheduler.getCurrentMode())
    val runs = schedule()
    assertHeld(runs)

    scanner.isRunning.value = false
    awaitRun(runs)
  }

  @Test
  fun `the dumb mode is endless when the always dumb provider is first`() {
    useProviders(AlwaysDumbModeProvider(), ConstantProvider(0))
    assertTrue(scheduler.isDumbModeEndless())
    assertTrue(DumbUtil.getInstance().isDumbModeEndless(project))
  }

  @Test
  fun `the dumb mode is not endless when another provider is first`() {
    useProviders(ConstantProvider(SmartModeScheduler.DUMB), AlwaysDumbModeProvider())
    assertFalse(scheduler.isDumbModeEndless())
    assertFalse(DumbUtil.getInstance().isDumbModeEndless(project))
  }

  @Test
  fun `a change of the providers changes the endless dumb mode`() {
    val alwaysDumb = Disposer.newDisposable(disposable)
    useProviders(AlwaysDumbModeProvider(), parentDisposable = alwaysDumb)
    assertTrue(scheduler.isDumbModeEndless())
    Disposer.dispose(alwaysDumb)

    val upgraded = Disposer.newDisposable(disposable)
    useProviders(AlwaysSmartModeProvider(), AlwaysDumbModeProvider(), parentDisposable = upgraded)
    assertFalse(scheduler.isDumbModeEndless())
    Disposer.dispose(upgraded)

    useProviders(AlwaysDumbModeProvider())
    assertTrue(scheduler.isDumbModeEndless())
  }

  @Test
  fun `the dumb mode is not endless without a provider`() {
    useProviders()
    assertFalse(scheduler.isDumbModeEndless())
    assertFalse(DumbUtil.getInstance().isDumbModeEndless(project))
  }

  @Test
  fun `the dumb mode of the default project is not endless`() {
    useProviders(AlwaysDumbModeProvider())
    val defaultProject = ProjectManager.getInstance().defaultProject
    assertFalse(defaultProject.service<SmartModeScheduler>().isDumbModeEndless())
  }
}
