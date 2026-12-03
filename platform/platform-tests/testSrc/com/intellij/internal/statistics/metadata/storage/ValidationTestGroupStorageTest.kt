// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.internal.statistics.metadata.storage


import com.intellij.internal.statistic.eventLog.validator.storage.GroupValidationTestRule
import com.intellij.internal.statistic.eventLog.validator.storage.ValidationTestRulesPersistedStorage
import com.intellij.internal.statistic.eventLog.validator.storage.persistence.EventLogMetadataSettingsPersistence
import com.intellij.internal.statistic.eventLog.validator.storage.persistence.EventsSchemePathSettings
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Paths

@TestApplication
internal class ValidationTestGroupStorageTest {
  private val storageFixture = validationRulesStorageFixture()

  @Test
  fun testAddGroupValidationRules() {
    val storageForTest = ValidationTestRulesPersistedStorage.getTestStorage(TEST_RECORDER_ID, true)!!
    storageForTest.addTestGroup(GroupValidationTestRule(TEST_GROUP_ID, false))

    val groupRules = storageForTest.getGroupRules(TEST_GROUP_ID)
    assertThat(groupRules).isNotNull
    assertThat(groupRules!!.getEventDataRules()).isEmpty()
  }

  @Test
  fun testAddGroupWithCustomRules() {
    val storageForTest = ValidationTestRulesPersistedStorage.getTestStorage(TEST_RECORDER_ID, true)!!
    storageForTest.addTestGroup(GroupValidationTestRule(
      TEST_GROUP_ID,
      true,
      "{\n" +
      "      \"event_id\" : [ \"{enum:RunSelectedBuild|RunTargetAction}\" ],\n" +
      "      \"event_data\" : {\n" +
      "        \"context_menu\" : [ \"{enum#boolean}\" ]\n" +
      "      }\n" +
      "    }"
    ))
    val groupRules = storageForTest.getGroupRules(TEST_GROUP_ID)
    assertThat(groupRules).isNotNull
    assertThat(groupRules!!.getEventDataRules()).isNotEmpty
  }

  @Test
  fun testCustomPathSetting() {
    val fileName = "default_rules_storage_test.server.json"
    val file = Paths.get("${PlatformTestUtil.getPlatformTestDataPath()}fus/metadata/storage/$fileName")
    EventLogMetadataSettingsPersistence.getInstance().setPathSettings(
      TEST_RECORDER_ID,
      EventsSchemePathSettings(file.toAbsolutePath().toString(), true)
    )
    val storageForTest = ValidationTestRulesPersistedStorage.getTestStorage(TEST_RECORDER_ID, true)!!
    storageForTest.update()

    assertThat(storageForTest.hasCustomPathMetadata()).isTrue
    assertThat(storageForTest.getGroupValidators("server.test.group")).isNotNull
  }

  @Test
  fun testCleanup() {
    val storageForTest1 = ValidationTestRulesPersistedStorage.getTestStorage(TEST_RECORDER_ID, true)!!
    storageForTest1.addTestGroup(GroupValidationTestRule(TEST_GROUP_ID, false))
    val storageForTest2 = ValidationTestRulesPersistedStorage.getTestStorage(SECOND_TEST_RECORDER_ID, true)!!
    storageForTest2.addTestGroup(GroupValidationTestRule(TEST_GROUP_ID, false))

    ValidationTestRulesPersistedStorage.cleanupAll(listOf(TEST_RECORDER_ID, SECOND_TEST_RECORDER_ID))
    assertThat(storageForTest1.getGroupRules(TEST_GROUP_ID)).isNull()
    assertThat(storageForTest2.getGroupRules(TEST_GROUP_ID)).isNull()
  }
}