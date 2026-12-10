// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.updateSettings.impl.productMigration

import com.intellij.ide.IdeBundle
import com.intellij.internal.statistic.FUCollectorTestCase
import com.intellij.openapi.Disposable
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.jetbrains.fus.reporting.model.lion3.LogEvent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

@TestApplication
class MigrationInstallActivityTest {
  @TestDisposable
  lateinit var disposable: Disposable

  @Test
  fun `failure with a kind gives the failed result and the kind`() {
    val failure = MigrationInstallException(MigrationInstallFailure.CHECKSUM, IdeBundle.message("updates.migration.error.checksum"),
                                            "mismatch")
    val finished = finishedEvent { it.failed(failure) }
    assertEquals("failed", finished.event.data["result"])
    assertEquals("checksum", finished.event.data["failure_reason"])
  }

  @Test
  fun `unexpected error gives the install kind`() {
    val finished = finishedEvent { it.failed(IllegalStateException("unexpected")) }
    assertEquals("failed", finished.event.data["result"])
    assertEquals("install", finished.event.data["failure_reason"])
  }

  @Test
  fun `success has no failure reason`() {
    val finished = finishedEvent { it.succeeded() }
    assertEquals("succeeded", finished.event.data["result"])
    assertFalse(finished.event.data.containsKey("failure_reason"))
  }

  @Test
  fun `cancel has no failure reason`() {
    val finished = finishedEvent { it.cancelled() }
    assertEquals("cancelled", finished.event.data["result"])
    assertFalse(finished.event.data.containsKey("failure_reason"))
  }

  /** Checks the pair of events of one install and returns its `install.finished` event. */
  private fun finishedEvent(finish: (MigrationInstallActivity) -> Unit): LogEvent {
    val events = FUCollectorTestCase.collectLogEvents(disposable) {
      finish(MigrationInstallActivity(project = null))
    }.filter { it.group.id == "ide.update.migration" }
    assertEquals(listOf("install.started", "install.finished"), events.map { it.event.id })
    val finished = events[1]
    assertEquals(events[0].event.data["ide_activity_id"], finished.event.data["ide_activity_id"])
    assertNotNull(finished.event.data["duration_ms"])
    return finished
  }
}
