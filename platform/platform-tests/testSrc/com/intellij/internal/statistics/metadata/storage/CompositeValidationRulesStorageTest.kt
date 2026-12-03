// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.internal.statistics.metadata.storage

import com.intellij.internal.statistic.eventLog.validator.IntellijSensitiveDataValidator
import com.intellij.internal.statistic.eventLog.validator.storage.GroupValidationTestRule
import com.intellij.internal.statistic.eventLog.validator.storage.ValidationRulesInMemoryStorage
import com.intellij.internal.statistic.eventLog.validator.storage.ValidationTestRulesPersistedStorage
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

@TestApplication
internal class CompositeValidationRulesStorageTest {
  private val storageFixture = validationRulesStorageFixture()

  @AfterEach
  fun tearDown() {
    ValidationRulesInMemoryStorage.eventsValidators.clear()
  }

  @Test
  fun testGetGroupRulesFromTest() {
    val storage = IntellijSensitiveDataValidator.getInstance(TEST_RECORDER_ID).validationRulesStorage
    ValidationTestRulesPersistedStorage.getTestStorage(TEST_RECORDER_ID, true)!!
      .addTestGroup(GroupValidationTestRule(
        TEST_GROUP_ID,
        true,
        "{\n" +
        "      \"event_id\" : [ \"{enum:RunSelectedBuild|RunTargetAction}\" ],\n" +
        "      \"event_data\" : {\n" +
        "        \"context_menu\" : [ \"{enum#boolean}\" ]\n" +
        "      }\n" +
        "    }"
      ))

    val groupRules = storage.getGroupValidators(TEST_GROUP_ID).eventGroupRules
    assertThat(groupRules).isNotNull
    assertThat(groupRules!!.getEventDataRules()).isNotEmpty
  }
}