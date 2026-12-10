// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.junit.report

import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.project.Project
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.runInEdtAndWait
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

@TestApplication
class JUnitReportXmlDetectionCacheTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val project: Project get() = projectFixture.get()

  @BeforeEach
  fun setUp() {
    IndexingTestUtil.waitUntilIndexesAreReady(project)
  }

  @Test
  fun testRevisionChangedDuringDetectionIsRetried() {
    val file = BlockingLightVirtualFile()

    try {
      // A cache miss schedules detection for the initial file revision.
      assertNull(JUnitReportXmlDetector.looksLikeJUnitReportFile(project, file))
      file.awaitDetectionStarted()
      file.changeRevision()
    }
    finally {
      file.continueDetection()
    }

    waitForDetection()
    assertEquals(1, file.inputStreamAccessCount)
    // The stale result was discarded, so this lookup schedules detection for the current file revision.
    assertNull(JUnitReportXmlDetector.looksLikeJUnitReportFile(project, file))

    waitForDetection()
    // The retried detection result is now cached.
    assertEquals(true, JUnitReportXmlDetector.looksLikeJUnitReportFile(project, file))
    assertEquals(2, file.inputStreamAccessCount)
  }

  @Test
  fun testDetectionResultIsCachedUntilFileRevisionChanges() {
    val file = TrackingLightVirtualFile()

    // A cache miss schedules detection for the initial file revision.
    assertNull(JUnitReportXmlDetector.looksLikeJUnitReportFile(project, file))
    waitForDetection()
    // Repeated lookups reuse the cached result without reopening the file.
    assertEquals(true, JUnitReportXmlDetector.looksLikeJUnitReportFile(project, file))
    assertEquals(true, JUnitReportXmlDetector.looksLikeJUnitReportFile(project, file))
    assertEquals(1, file.inputStreamAccessCount)

    file.changeRevision()

    // The revision mismatch discards the cached result and schedules detection again.
    assertNull(JUnitReportXmlDetector.looksLikeJUnitReportFile(project, file))
    waitForDetection()
    // Repeated lookups reuse the new cached result without reopening the file.
    assertEquals(true, JUnitReportXmlDetector.looksLikeJUnitReportFile(project, file))
    assertEquals(true, JUnitReportXmlDetector.looksLikeJUnitReportFile(project, file))
    assertEquals(2, file.inputStreamAccessCount)
  }

  private open class TrackingLightVirtualFile : LightVirtualFile("report.xml", "<testsuite/>") {
    private val inputStreamAccesses = AtomicInteger()

    val inputStreamAccessCount: Int
      get() = inputStreamAccesses.get()

    override fun getInputStream(): InputStream {
      inputStreamAccesses.incrementAndGet()
      return super.getInputStream()
    }

    fun changeRevision() {
      modificationStamp += 1
    }
  }

  private class BlockingLightVirtualFile : TrackingLightVirtualFile() {
    private val detectionStarted = CountDownLatch(1)
    private val detectionMayContinue = CountDownLatch(1)

    override fun getInputStream(): InputStream {
      detectionStarted.countDown()
      detectionMayContinue.await()
      return super.getInputStream()
    }

    fun awaitDetectionStarted() {
      detectionStarted.await()
    }

    fun continueDetection() = detectionMayContinue.countDown()
  }

  private fun waitForDetection() {
    runInEdtAndWait {
      NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
    }
  }
}
