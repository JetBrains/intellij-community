// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.internal.statistics.config

import com.intellij.internal.statistic.config.eventLog.EventLogBuildType
import com.intellij.internal.statistics.TestEventLogUploadSettingsClient
import com.intellij.internal.statistics.TestHttpServerProcessing
import com.jetbrains.fus.reporting.model.config.v4.ConfigurationBucketRange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull

internal fun doConfigParserTest(
  config: String,
  existingConfig: Map<EventLogBuildType, List<ConfigurationBucketRange>> = emptyMap(),
  existingEndpoints: Map<String, String> = emptyMap(),
  notExistingConfig: Set<EventLogBuildType> = emptySet(),
  notExistingEndpoints: Set<String> = emptySet(),
  existingOptions: Map<String, String> = emptyMap(),
  notExistingOptions: Set<String> = emptySet(),
) {
  val serverProcessing = TestHttpServerProcessing(config)
  try {
    serverProcessing.serverStart()
    val configurationClient = TestEventLogUploadSettingsClient(serverProcessing.getUrl())

    val sendEnabled = existingConfig.isNotEmpty()
    assertEquals(sendEnabled, configurationClient.isSendEnabled())

    for (type in existingConfig.keys) {
      val actual = configurationClient.provideBucketRanges(type).firstOrNull()
      assertNotNull(actual)
      assertEquals(existingConfig[type]?.firstOrNull(), actual)
    }

    for (type in notExistingConfig) {
      assertNull(configurationClient.provideBucketRanges(type).firstOrNull())
    }

    for (endpoint in existingEndpoints) {
      assertEquals(endpoint.value, configurationClient.provideEndpointValue(endpoint.key))
    }

    for (endpoint in notExistingEndpoints) {
      assertNull(configurationClient.provideEndpointValue(endpoint))
    }

    val options = configurationClient.provideOptions()
    for (option in existingOptions) {
      assertEquals(option.value, options[option.key])
    }

    for (option in notExistingOptions) {
      assertNull(options[option])
    }
  }
  finally {
    serverProcessing.serverStop()
  }
}