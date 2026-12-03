// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.internal.statistics

import com.intellij.internal.statistic.eventLog.ExternalEventLogListenerProviderExtension
import com.intellij.internal.statistic.utils.StatisticsUploadAssistant
import com.intellij.openapi.Disposable
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private class TestEventLogListenerProvider : ExternalEventLogListenerProviderExtension {
  override fun forceLoggingAlwaysEnabled(): Boolean = true
}

@TestApplication
class ExternalEventLogListenerProviderExtensionTest {
  @TestDisposable
  lateinit var disposable: Disposable

  @Test
  fun testForceCollectionWithoutRecord() {
    ExtensionTestUtil.maskExtensions(ExternalEventLogListenerProviderExtension.EP_NAME, listOf(TestEventLogListenerProvider()),
                                     disposable)

    assertTrue(!StatisticsUploadAssistant.isCollectAllowed() && StatisticsUploadAssistant.isCollectAllowedOrForced())
  }

  @Test
  fun testNotForceCollectionWithoutRecord() {
    assertFalse(!StatisticsUploadAssistant.isCollectAllowed() && StatisticsUploadAssistant.isCollectAllowedOrForced())
  }
}