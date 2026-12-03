// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.internal.statistics.metadata.storage

import com.intellij.internal.statistic.eventLog.validator.IntellijSensitiveDataValidator
import com.intellij.internal.statistic.eventLog.validator.storage.ValidationTestRulesPersistedStorage
import com.intellij.internal.statistic.eventLog.validator.storage.persistence.EventLogMetadataSettingsPersistence
import com.intellij.internal.statistic.eventLog.validator.storage.persistence.EventLogTestMetadataPersistence
import com.intellij.internal.statistic.eventLog.validator.storage.persistence.EventsSchemePathSettings
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import java.io.IOException

internal const val TEST_GROUP_ID = "test.group"
internal const val TEST_RECORDER_ID = "TEST"
internal const val SECOND_TEST_RECORDER_ID = "SECOND_TEST"

private val recordersToCleanUp = listOf(TEST_RECORDER_ID, SECOND_TEST_RECORDER_ID)

/**
 * Initializes the validation rules storages of [TEST_RECORDER_ID] and [SECOND_TEST_RECORDER_ID] before a test.
 * After the test, it removes their test groups, their test scheme files and their custom path settings.
 */
internal fun validationRulesStorageFixture(): TestFixture<Unit> = testFixture {
  for (recorder in recordersToCleanUp) {
    IntellijSensitiveDataValidator.getInstance(recorder)
  }
  initialized(Unit) {
    ValidationTestRulesPersistedStorage.cleanupAll()
    for (recorder in recordersToCleanUp) {
      val file = EventLogTestMetadataPersistence(recorder).eventsTestSchemeFile
      try {
        FileUtil.delete(file.parent)
      }
      catch (e: IOException) {
        fileLogger().error(e)
      }
      EventLogMetadataSettingsPersistence.getInstance().setPathSettings(
        recorder,
        EventsSchemePathSettings("", false)
      )
    }
  }
}