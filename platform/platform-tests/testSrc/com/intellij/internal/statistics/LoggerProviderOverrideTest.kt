// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.internal.statistics

import com.intellij.internal.statistic.eventLog.StatisticsEventLogProviderUtil
import com.intellij.internal.statistic.eventLog.StatisticsEventLoggerProvider
import com.intellij.internal.statistic.eventLog.StatisticsEventLoggerProvider.Companion.EP_NAME
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class LoggerProviderOverrideTest {
  @TestDisposable
  lateinit var disposable: Disposable

  companion object {
    private const val fusRecorderId = "FUS"
  }

  private class TestLoggerProvider: StatisticsEventLoggerProvider(fusRecorderId, 123, DEFAULT_SEND_FREQUENCY_MS, DEFAULT_MAX_FILE_SIZE_BYTES) {
    override fun isRecordEnabled() = false
    override fun isSendEnabled() = false
  }

  @BeforeEach
  fun setUp() {
    installEP()
  }

  fun installEP() {
    val ep = ApplicationManager.getApplication().extensionArea.getExtensionPoint(EP_NAME)
    ep.registerExtension(TestLoggerProvider(), LoadingOrder.FIRST, disposable)
  }

  @Test
  fun testFUSLoggerProviderOverridden() {
    val provider = StatisticsEventLogProviderUtil.getEventLogProvidersExt(fusRecorderId).first()
    assertInstanceOf(TestLoggerProvider::class.java, provider)
  }

}