// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework.fixtures.impl

import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.backgroundWriteAction
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.application.useBackgroundWriteAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.psi.PsiFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.TimeoutUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Tests that [CodeInsightTestFixtureImpl.invokeIntention] returns only after the intention and the runnables it queued
 * have run (IJPL-257006).
 *
 * The test holds the write-intent lock on the EDT, so a background write action that it starts stays pending, and the
 * EDT queue holds back every `invokeLater` runnable until that write action ends. Each `doTest*` body runs on the EDT, which
 * holds the write-intent lock.
 */
@TestApplication
class InvokeIntentionUnderBackgroundWriteActionTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)

  @BeforeEach
  fun assumeBackgroundWriteAction() {
    assumeTrue(useBackgroundWriteAction)
  }

  /**
   * A background write action is pending before the intention runs (IJPL-257006); `invokeIntention` must release the
   * write-intent lock while it waits.
   */
  @Test
  fun testIntentionRunsWhileBackgroundWriteActionIsPending(): Unit = timeoutRunBlocking {
    doTestIntentionRunsWhileBackgroundWriteActionIsPending()
  }

  /**
   * The intention queues a runnable, and a background write action becomes pending before that runnable runs. Swift
   * create-from-usage fixes start their template in such a runnable.
   */
  @Test
  fun testRunnableQueuedByIntentionRunsWhenWriteActionBecomesPending(): Unit = timeoutRunBlocking {
    doTestRunnableQueuedByIntentionRuns()
  }

  @Test
  fun testExceptionFromIntentionReachesCaller(): Unit = timeoutRunBlocking {
    doTestExceptionFromIntentionReachesCaller()
  }

  private suspend fun doTestIntentionRunsWhileBackgroundWriteActionIsPending(): Unit = withContext(Dispatchers.EDT) {
    myFixture.configureByText("a.txt", "<caret>before")
    val intention = ReplaceTextIntention("after")
    val writeActionRan = AtomicBoolean()
    val writeActionFinished = CompletableFuture<Unit>()
    startPendingBackgroundWriteAction(100, writeActionRan, writeActionFinished)
    try {
      myFixture.launchAction(intention)

      assertEquals(1, intention.invocationCount.get(), "launchAction returned before the intention ran")
      assertTrue(writeActionRan.get(), "The background write action did not run, so the case was not reproduced")
      myFixture.checkResult("after")
      writeActionFinished.get(30, TimeUnit.SECONDS)
    }
    finally {
      // after a failure the intention is still queued; run it while the editor exists
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }
  }

  private suspend fun doTestRunnableQueuedByIntentionRuns(): Unit = withContext(Dispatchers.EDT) {
    myFixture.configureByText("a.txt", "<caret>text")
    val intention = QueueingIntention()

    myFixture.launchAction(intention)

    assertTrue(intention.queuedRunnableExecuted.get(),
               "launchAction returned while the EDT queue held back a runnable that the intention queued")
    assertTrue(intention.queuedRunnableRanAfterWriteAction.get(),
               "The queued runnable ran before the write action, so the case was not reproduced")
    intention.writeActionFinished.get(30, TimeUnit.SECONDS)
  }

  private suspend fun doTestExceptionFromIntentionReachesCaller(): Unit = withContext(Dispatchers.EDT) {
    myFixture.configureByText("a.txt", "<caret>text")
    val exception = assertThrows(IllegalStateException::class.java) {
      myFixture.launchAction(ThrowingIntention())
    }
    assertTrue(exception.message.orEmpty().contains(ThrowingIntention.MESSAGE), exception.message)
  }
}

/**
 * Starts a background write action on a new thread and returns when a write action is pending. The write action sets
 * [ran], sleeps for [holdMillis] and then completes [finished].
 */
private fun startPendingBackgroundWriteAction(holdMillis: Long, ran: AtomicBoolean, finished: CompletableFuture<Unit>) {
  thread(name = "IJPL-257006 background write action") {
    try {
      runBlocking {
        backgroundWriteAction {
          ran.set(true)
          TimeoutUtil.sleep(holdMillis)
        }
      }
      finished.complete(Unit)
    }
    catch (t: Throwable) {
      finished.completeExceptionally(t)
    }
  }
  waitUntilWriteActionIsPending()
}

/**
 * Waits up to 10 seconds until a write action is pending.
 */
private fun waitUntilWriteActionIsPending() {
  val deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
  while (!ApplicationManagerEx.getApplicationEx().isWriteActionPending) {
    check(System.nanoTime() < deadlineNs) { "The background write action did not become pending" }
    Thread.onSpinWait()
  }
}

/**
 * Intention that replaces the document text with [newText] and counts its runs.
 */
private class ReplaceTextIntention(private val newText: String) : IntentionAction {
  val invocationCount: AtomicInteger = AtomicInteger()

  override fun getText(): String {
    return "Replace text"
  }

  override fun getFamilyName(): String {
    return this.text
  }

  override fun isAvailable(project: Project, editor: Editor?, psiFile: PsiFile?): Boolean {
    return true
  }

  override fun invoke(project: Project, editor: Editor?, psiFile: PsiFile?) {
    this.invocationCount.incrementAndGet()
    editor!!.document.setText(this.newText)
  }

  /**
   * `true`, so the platform makes the read-only file writable before [invoke].
   */
  override fun startInWriteAction(): Boolean {
    return true
  }
}

/**
 * Intention that queues two runnables. The first starts a pending background write action, so the EDT queue holds the
 * second one back until that write action ends.
 */
private class QueueingIntention : IntentionAction {
  val writeActionRan: AtomicBoolean = AtomicBoolean()
  val writeActionFinished: CompletableFuture<Unit> = CompletableFuture()
  val queuedRunnableExecuted: AtomicBoolean = AtomicBoolean()
  val queuedRunnableRanAfterWriteAction: AtomicBoolean = AtomicBoolean()

  override fun getText(): String {
    return "Queue runnables"
  }

  override fun getFamilyName(): String {
    return this.text
  }

  override fun isAvailable(project: Project, editor: Editor?, psiFile: PsiFile?): Boolean {
    return true
  }

  override fun invoke(project: Project, editor: Editor?, psiFile: PsiFile?) {
    val application = ApplicationManager.getApplication()
    application.invokeLater {
      startPendingBackgroundWriteAction(200, this.writeActionRan, this.writeActionFinished)
    }
    application.invokeLater {
      this.queuedRunnableRanAfterWriteAction.set(this.writeActionRan.get())
      this.queuedRunnableExecuted.set(true)
    }
  }

  override fun startInWriteAction(): Boolean {
    return false
  }
}

/**
 * Intention that throws [IllegalStateException] from [invoke].
 */
private class ThrowingIntention : IntentionAction {
  override fun getText(): String {
    return "Throw"
  }

  override fun getFamilyName(): String {
    return this.text
  }

  override fun isAvailable(project: Project, editor: Editor?, psiFile: PsiFile?): Boolean {
    return true
  }

  override fun invoke(project: Project, editor: Editor?, psiFile: PsiFile?) {
    throw IllegalStateException(MESSAGE)
  }

  override fun startInWriteAction(): Boolean {
    return false
  }

  companion object {
    const val MESSAGE: String = "intention failed"
  }
}
