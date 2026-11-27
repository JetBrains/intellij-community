// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.impl.TestOnlyThreading
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.openapi.project.Project
import com.intellij.psi.impl.PsiManagerEx
import com.intellij.psi.impl.file.impl.ViewProviderRevalidator
import kotlinx.coroutines.withTimeout
import org.junit.Assert
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * Waits for the revalidation pass of [com.intellij.psi.impl.file.impl.EagerViewProviderRevalidation].
 * Call it when a test reads PSI after [com.intellij.psi.impl.file.impl.FileManagerEx.possiblyInvalidatePhysicalPsi].
 */
object PsiRevalidationTestUtil {
  private val DEFAULT_TIMEOUT: Duration = 10.minutes

  /**
   * Blocks until no revalidation of [project] waits or runs.
   * On the EDT, it releases the write-intent lock and dispatches the events while it waits.
   */
  @JvmStatic
  fun waitForRevalidation(project: Project) {
    val application = ApplicationManager.getApplication()
    Assert.assertFalse("Should not be invoked from write action", application.isWriteAccessAllowed)

    if (application.isDispatchThread) {
      do {
        TestOnlyThreading.releaseTheAcquiredWriteIntentLockThenExecuteActionAndTakeWriteIntentLockBack {
          PlatformTestUtil.waitWithEventsDispatching("Revalidation timeout", { !isInProgress(project) },
                                                     DEFAULT_TIMEOUT.inWholeSeconds.toInt())
        }
      }
      while (dispatchAllEventsInIdeEventQueue()) // the dispatched events can request a revalidation again
    }
    else {
      runBlockingMaybeCancellable {
        awaitRevalidation(project)
      }
    }
  }

  /**
   * Suspends until no revalidation of [project] waits or runs.
   */
  suspend fun awaitRevalidation(project: Project, timeout: Duration = DEFAULT_TIMEOUT) {
    val revalidator = project.serviceIfCreated<ViewProviderRevalidator>() ?: return
    withTimeout(timeout) {
      revalidator.awaitIdle()
    }
  }

  private fun isInProgress(project: Project): Boolean {
    return PsiManagerEx.getInstanceEx(project).fileManagerEx.isRevalidationInProgress
  }

  private fun dispatchAllEventsInIdeEventQueue(): Boolean {
    var hasDispatchedEvents = false
    while (PlatformTestUtil.dispatchNextEventIfAny() != null) {
      hasDispatchedEvents = true
    }
    return hasDispatchedEvents
  }
}
