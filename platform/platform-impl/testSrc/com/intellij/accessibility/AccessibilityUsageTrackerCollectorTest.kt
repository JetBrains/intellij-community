// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.accessibility

import com.intellij.internal.statistic.eventLog.EventLogGroup
import com.intellij.internal.statistic.eventLog.StatisticsEventLogger
import com.intellij.internal.statistic.eventLog.StatisticsEventLoggerProvider
import com.intellij.internal.statistic.eventLog.StatisticsFileEventLogger
import com.intellij.openapi.Disposable
import com.intellij.openapi.extensions.impl.ExtensionPointImpl
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.jetbrains.fus.reporting.FeatureUsageLogWriter
import com.jetbrains.fus.reporting.model.lion3.LogEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import kotlin.time.Duration.Companion.seconds

@TestApplication
internal class AccessibilityUsageTrackerCollectorTest {
  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun `a flush that does not finish does not stop the caller`(@TestDisposable disposable: Disposable) = runTest(timeout = 10.seconds) {
    val logger = BlockedEventLogger()
    Disposer.register(disposable, logger)
    (StatisticsEventLoggerProvider.EP_NAME.point as ExtensionPointImpl<StatisticsEventLoggerProvider>)
      .maskAll(listOf(BlockedEventLoggerProvider(logger)), disposable, true)

    AccessibilityUsageTrackerCollector.featureTriggered(AccessibilityUsageTrackerCollector.SCREEN_READER_DETECTED)
    AccessibilityUsageTrackerCollector.flushRaisedEvents()

    assertThat(logger.isBlocked).isTrue()
    // The virtual time moves only when the time limit ends the wait.
    assertThat(currentTime).isPositive()
  }
}

private class BlockedEventLoggerProvider(override val logger: StatisticsEventLogger) : StatisticsEventLoggerProvider(
  "FUS",
  1,
  DEFAULT_SEND_FREQUENCY_MS,
  DEFAULT_MAX_FILE_SIZE_BYTES,
  false,
) {
  override fun isRecordEnabled(): Boolean = true

  override fun isSendEnabled(): Boolean = false
}

/**
 * An event logger whose thread is busy until the dispose, so a flush does not finish.
 */
private class BlockedEventLogger : StatisticsFileEventLogger(
  "FUS",
  "testSession",
  "999.999",
  "0",
  "1",
  object : FeatureUsageLogWriter<LogEvent> {
    override fun queueEvent(event: LogEvent) {}
  },
  Path.of(System.getProperty("java.io.tmpdir"), "accessibility-usage-test-event-logs"),
) {
  private val unblocked = CountDownLatch(1)

  val isBlocked: Boolean
    get() = unblocked.count == 1L

  init {
    logExecutor.execute { unblocked.await() }
  }

  override fun logAsync(
    group: EventLogGroup,
    eventId: String,
    dataProvider: () -> Map<String, Any>?,
    isState: Boolean,
  ): CompletableFuture<Void> = CompletableFuture.completedFuture(null)

  override fun dispose() {
    unblocked.countDown()
    super.dispose()
  }
}
