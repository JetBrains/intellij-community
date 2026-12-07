// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.inline.completion.statistics

import com.intellij.codeInsight.inline.completion.statistics.LocalStatistics.Companion.getInstance
import com.intellij.codeInsight.inline.completion.statistics.LocalStatistics.Date
import com.intellij.internal.statistic.eventLog.events.EventFields
import com.intellij.internal.statistic.eventLog.events.EventPair
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertNotNull
import java.time.LocalDate

@TestApplication
class LocalStatisticsTest {

  private lateinit var statistics: LocalStatistics

  @BeforeEach
  fun setUp() {
    statistics = getInstance()
    // Clear any existing statistics
    statistics.loadState(LocalStatistics.State())
    statistics.forcePrune.set(true)
  }

  @AfterEach
  fun tearDown() {
    if (::statistics.isInitialized) {
      statistics.forcePrune.set(false)
    }
  }

  @Test
  fun testBasicStatisticsRecording() {
    val testField = EventFields.Int("test_field")
    LocalStatistics.Schema.register(testField)

    statistics.saveIfRegistered(EventPair(testField, 10))
    statistics.saveIfRegistered(EventPair(testField, 20))

    val state = statistics.state
    val statsForToday = state[Date.now()]
    assertNotNull(statsForToday, "Statistics for today should exist")

    val fieldStats = statsForToday!!.values["test_field"]
    assertNotNull(fieldStats, "Statistics for test_field should exist")
    assertEquals(2, fieldStats!!.count, "Count should be 2")
    assertEquals(30.0f, fieldStats.sum, 0.001f, "Sum should be 30.0")
  }

  @Test
  fun testBooleanStatisticsRecording() {
    val testField = EventFields.Boolean("test_bool_field")
    LocalStatistics.Schema.register(testField)

    statistics.saveIfRegistered(EventPair(testField, true))
    statistics.saveIfRegistered(EventPair(testField, false))
    statistics.saveIfRegistered(EventPair(testField, true))

    val state = statistics.state
    val statsForToday = state[Date.now()]
    assertNotNull(statsForToday, "Statistics for today should exist")

    val fieldStats = statsForToday!!.values["test_bool_field"]
    assertNotNull(fieldStats, "Statistics for test_bool_field should exist")
    assertEquals(3, fieldStats!!.count, "Count should be 3")

    assertEquals(2, fieldStats.distribution["true"], "Should have 2 true values")
    assertEquals(1, fieldStats.distribution["false"], "Should have 1 false value")
  }

  @Test
  fun testEnumStatisticsRecording() {
    val testField = EventFields.Enum("test_enum_field", TestEnum::class.java)
    LocalStatistics.Schema.register(testField)

    statistics.saveIfRegistered(EventPair(testField, TestEnum.VALUE1))
    statistics.saveIfRegistered(EventPair(testField, TestEnum.VALUE2))
    statistics.saveIfRegistered(EventPair(testField, TestEnum.VALUE1))

    val state = statistics.state
    val statsForToday = state[Date.now()]
    assertNotNull(statsForToday, "Statistics for today should exist")

    val fieldStats = statsForToday!!.values["test_enum_field"]
    assertNotNull(fieldStats, "Statistics for test_enum_field should exist")
    assertEquals(3, fieldStats!!.count, "Count should be 3")

    assertEquals(2, fieldStats.distribution["VALUE1"], "Should have 2 VALUE1 values")
    assertEquals(1, fieldStats.distribution["VALUE2"], "Should have 1 VALUE2 value")
  }

  @Test
  fun testUnregisteredFieldIsIgnored() {
    val unregisteredField = EventFields.Int("unregistered_field")

    statistics.saveIfRegistered(EventPair(unregisteredField, 10))

    val state = statistics.state
    val statsForToday = state[Date.now()]

    if (statsForToday != null) {
      assertNull(statsForToday.values["unregistered_field"], "Statistics for unregistered_field should not exist")
    }
  }

  @Test
  fun testWithMockedCurrentDate() {
    val testField = EventFields.Int("test_field_mocked_date")
    LocalStatistics.Schema.register(testField)

    val mockedDate = Date(2023, 1, 1, 1)
    statistics.withMockedCurrentDate(mockedDate) {
      saveIfRegistered(EventPair(testField, 10))
    }

    val state = statistics.state
    val statsForMockedDate = state[mockedDate]
    assertNotNull(statsForMockedDate, "Statistics for mocked date should exist")

    val fieldStats = statsForMockedDate!!.values["test_field_mocked_date"]
    assertNotNull(fieldStats, "Statistics for test_field_mocked_date should exist")
    assertEquals(1, fieldStats!!.count, "Count should be 1")
    assertEquals(10.0f, fieldStats.sum, 0.001f, "Sum should be 10.0")
  }

  @Test
  fun testPersistenceAcrossDays() {
    val testField = EventFields.Int("test_field_across_days")
    LocalStatistics.Schema.register(testField)

    val testState = LocalStatistics.State()

    // Save statistics for day 1
    val day1 = Date(2023, 1, 1, 1)
    statistics.loadState(testState)
    statistics.withMockedCurrentDate(day1) {
      saveIfRegistered(EventPair(testField, 10))
    }

    val fieldStatsDay1 = statistics.state[day1]!!.values["test_field_across_days"]
    assertNotNull(fieldStatsDay1, "Statistics for test_field_across_days on day 1 should exist")
    assertEquals(1, fieldStatsDay1!!.count, "Count for day 1 should be 1")
    assertEquals(10.0f, fieldStatsDay1.sum, 0.001f, "Sum for day 1 should be 10.0")

    // Save statistics for day 2
    val day2 = Date(2023, 1, 2, 1)
    statistics.withMockedCurrentDate(day2) {
      saveIfRegistered(EventPair(testField, 20))
    }

    val fieldStatsDay2 = statistics.state[day2]!!.values["test_field_across_days"]
    assertNotNull(fieldStatsDay2, "Statistics for test_field_across_days on day 2 should exist")
    assertEquals(1, fieldStatsDay2!!.count, "Count for day 2 should be 1")
    assertEquals(20.0f, fieldStatsDay2.sum, 0.001f, "Sum for day 2 should be 20.0")
  }

  @Test
  fun testDataPruning() {
    // Register a field for tracking
    val testField = EventFields.Int("test_field_pruning")
    LocalStatistics.Schema.register(testField)

    // Save statistics for an old date (more than 3 months ago)
    val oldDate = Date.now().minusMonths(4)
    statistics.withMockedCurrentDate(oldDate) {
      saveIfRegistered(EventPair(testField, 10))
    }

    // Save statistics for a recent date
    val recentDate = Date.now().minusMonths(1)
    statistics.withMockedCurrentDate(recentDate) {
      saveIfRegistered(EventPair(testField, 20))
    }

    // Save statistics for today and trigger pruning
    statistics.saveIfRegistered(EventPair(testField, 30))

    // Verify old data was pruned but recent data remains
    val state = statistics.state

    assertNull(state[oldDate], "Statistics for old date should be pruned")

    val fieldStatsRecent = state[recentDate]!!.values["test_field_pruning"]
    assertNotNull(fieldStatsRecent, "Statistics for test_field_pruning on recent date should exist")
    val fieldStatsToday = state[Date.now()]!!.values["test_field_pruning"]
    assertNotNull(fieldStatsToday, "Statistics for test_field_pruning today should exist")
  }

  // Test for hourly statistics
  @Test
  fun testHourlyStatistics() {
    val testField = EventFields.Int("test_hourly_field")
    LocalStatistics.Schema.register(testField)

    val baseDate = LocalDate.of(2023, 1, 1)
    val hour1Date = Date.of(baseDate, 10)
    val hour2Date = Date.of(baseDate, 15)

    statistics.withMockedCurrentDate(hour1Date) {
      saveIfRegistered(EventPair(testField, 100))
    }
    statistics.withMockedCurrentDate(hour2Date) {
      saveIfRegistered(EventPair(testField, 200))
    }

    // Verify we have separate stats for each hour
    val state = statistics.state

    val statsHour1 = state[hour1Date]
    assertNotNull(statsHour1, "Statistics for hour1 should exist")
    assertEquals(100.0f, statsHour1!!.values["test_hourly_field"]!!.sum, 0.001f, "Hour1 should have value 100")

    val statsHour2 = state[hour2Date]
    assertNotNull(statsHour2, "Statistics for hour2 should exist")
    assertEquals(200.0f, statsHour2!!.values["test_hourly_field"]!!.sum, 0.001f, "Hour2 should have value 200")
  }

  enum class TestEnum {
    VALUE1, VALUE2
  }
}
