// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework

import com.intellij.application.options.CodeStyle
import com.intellij.formatting.fileSet.FileSetDescriptor
import com.intellij.psi.PsiFile
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

@TestApplication
class CodeStyleSettingsTrackerTest {
  /**
   * Tracker B stops in the middle of its compare of the excluded files. Then tracker A checks the same settings, and that check clears them.
   * The test lets B continue only when A waits for B or A is done, so the clear of A overlaps the compare of B exactly when no lock guards them.
   */
  @Test
  fun `a check does not clear the settings while another check compares them`() {
    val settings = CodeStyle.createTestSettings()
    val trackerA = CodeStyleSettingsTracker { settings }
    val compare = PausedCompare()
    settings.excludedFiles.setDescriptors(listOf(TestDescriptor(compare)))
    val trackerB = CodeStyleSettingsTracker { settings }
    // the compare calls `equals` only for two descriptors that are different objects
    settings.excludedFiles.setDescriptors(listOf(TestDescriptor(null)))

    val failureB = AtomicReference<Throwable>()
    val threadB = thread(name = "tracker B") { runCatching { trackerB.checkForSettingsDamage() }.onFailure(failureB::set) }
    assertTrue(compare.started.await(1, TimeUnit.MINUTES), "tracker B did not compare the excluded files")

    val failureA = AtomicReference<Throwable>()
    val threadA = thread(name = "tracker A") { runCatching { trackerA.checkForSettingsDamage() }.onFailure(failureA::set) }
    spinUntil("tracker A neither waits for tracker B nor ends") { !threadA.isAlive || threadA.waitsToCheck() }
    compare.mayEnd.countDown()

    threadB.join(TimeUnit.MINUTES.toMillis(1))
    threadA.join(TimeUnit.MINUTES.toMillis(1))
    assertNull(failureB.get(), "tracker B failed")
    assertNull(failureA.get(), "tracker A failed")
  }
}

private fun Thread.waitsToCheck(): Boolean {
  if (state != Thread.State.BLOCKED) return false
  val frame = stackTrace.firstOrNull() ?: return false
  return frame.className == CodeStyleSettingsTracker::class.java.name && frame.methodName == "checkForSettingsDamage"
}

private fun spinUntil(failureMessage: String, condition: () -> Boolean) {
  val deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(1)
  while (!condition()) {
    assertTrue(System.nanoTime() < deadline, failureMessage)
    Thread.onSpinWait()
  }
}

/** Stops the first compare of a [TestDescriptor] until [mayEnd] opens. */
private class PausedCompare {
  val started = CountDownLatch(1)
  val mayEnd = CountDownLatch(1)
  private val paused = AtomicBoolean()

  fun pauseOnce() {
    if (paused.compareAndSet(false, true)) {
      started.countDown()
      mayEnd.await(1, TimeUnit.MINUTES)
    }
  }
}

private class TestDescriptor(private val compare: PausedCompare?) : FileSetDescriptor {
  override fun matches(psiFile: PsiFile): Boolean = false

  override fun getType(): String = "test"

  override fun getPattern(): String? = null

  override fun setPattern(pattern: String?) {
  }

  override fun equals(other: Any?): Boolean {
    compare?.pauseOnce()
    return other is TestDescriptor
  }

  override fun hashCode(): Int = 0
}
