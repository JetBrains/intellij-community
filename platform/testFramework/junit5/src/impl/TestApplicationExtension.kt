// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("SSBasedInspection")

package com.intellij.testFramework.junit5.impl

import com.intellij.ide.AppLifecycleListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.LeakHunter
import com.intellij.testFramework.common.MockitoThreadLocalCleanup
import com.intellij.testFramework.common.TheAiSlopToPerformMockKThreadLocalCleanup
import com.intellij.testFramework.common.assertDisposerEmpty
import com.intellij.testFramework.common.assertNonDefaultProjectsAreNotLeaked
import com.intellij.testFramework.common.cleanApplicationState
import com.intellij.testFramework.common.disposeTestApplication
import com.intellij.testFramework.common.initTestApplication
import com.intellij.testFramework.common.isApplicationInitialized
import com.intellij.testFramework.common.isTestRerunPending
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitForAppLeakingThreads
import com.intellij.util.ui.EDT
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.extension.AfterEachCallback
import org.junit.jupiter.api.extension.BeforeAllCallback
import org.junit.jupiter.api.extension.ExtensionContext
import java.lang.AutoCloseable
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

@TestOnly
class TestApplicationExtension : BeforeAllCallback, AfterEachCallback {
  override fun beforeAll(context: ExtensionContext) {
    context.testApplication().getOrThrow()
    ThreadLeakTrackerExtension.refreshPerClassThreadLeakBaseline(context)
  }

  override fun afterEach(context: ExtensionContext) {
    ApplicationManager.getApplication().cleanApplicationState()
  }
}

/**
 * Starts the shared test application once for the run of this context.
 *
 * In a run with parallel classes, a class that starts the application must be isolated, as each class with
 * [TestApplication][com.intellij.testFramework.junit5.TestApplication] is. Otherwise its tests change the global state of
 * the application beside other tests, and the checks of the whole JVM skip its tests, so the call fails.
 */
@TestOnly
fun ExtensionContext.testApplication(): Result<Unit> {
  check(!runsBesideOtherTests()) {
    "${testClass.map { it.name }.orElse(uniqueId)} starts the test application beside other tests of a parallel run. " +
    "Annotate it with @TestApplication or @Isolated"
  }
  val store = root.getStore(ExtensionContext.Namespace.GLOBAL)
  val resource = store.computeIfAbsent("application") {
    TestApplicationResource(initTestApplication())
  } as TestApplicationResource
  return resource.initializationResult
}

@TestOnly
fun testApplicationToken(): AutoCloseable = TestApplicationResource(initTestApplication())


private val useCount = AtomicInteger(0)

@TestOnly
private class TestApplicationResource(val initializationResult: Result<Unit>) : AutoCloseable {
  init {
    useCount.incrementAndGet()
  }
  override fun close() {
    if (useCount.decrementAndGet() != 0 || !isApplicationInitialized) {
      return
    }
    check(!EDT.isCurrentThreadEdt())
    if (!initializationResult.isSuccess) {
      return
    }

    if (skipTestApplicationDispose() || isTestRerunPending()) {
      return
    }

    TheAiSlopToPerformMockKThreadLocalCleanup.clearMockKCallRecorder()
    MockitoThreadLocalCleanup.clearMockitoState()
    timeoutRunBlocking(200.seconds, "TestApplication.close()") {
      withContext(Dispatchers.EDT) {
        val application = ApplicationManager.getApplication()
        application.messageBus.syncPublisher(AppLifecycleListener.TOPIC).appWillBeClosed(false)
        yield()
        LeakHunter.cleanupAllProjects()
        waitForAppLeakingThreads(application, 10, TimeUnit.SECONDS)
        assertNonDefaultProjectsAreNotLeaked() // TODO? ability to disable this check for local (=non-build-server) runs
        yield()
        disposeTestApplication()
      }
      assertDisposerEmpty()
    }
  }
}

private fun skipTestApplicationDispose(): Boolean =
  System.getProperty("intellij.testFramework.junit5.skip.test.application.dispose", "false").toBooleanStrict()
