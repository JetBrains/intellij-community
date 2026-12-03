// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.internal.statistics

import com.intellij.internal.statistic.collectors.fus.ActionCustomPlaceAllowlist
import com.intellij.internal.statistic.collectors.fus.ActionPlaceHolder
import com.intellij.internal.statistic.eventLog.EventLogConfiguration
import com.intellij.internal.statistic.eventLog.FeatureUsageData
import com.intellij.internal.statistic.service.fus.collectors.FUStateUsagesLogger
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Version
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.registerExtension
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class FeatureUsageDataTest {
  @TestDisposable
  lateinit var disposable: Disposable


  @Test
  fun `test empty data`() {
    val build = FeatureUsageData().build()
    assertTrue(build.isEmpty())
  }

  @Test
  fun `test add string data`() {
    val build = FeatureUsageData().addData("key", "my-value").build()
    assertTrue(build.size == 1)
    assertTrue(build["key"] == "my-value")
  }

  @Test
  fun `test add int data`() {
    val build = FeatureUsageData().addData("key", 99).build()
    assertTrue(build.size == 1)
    assertTrue(build["key"] == 99)
  }

  @Test
  fun `test add long data`() {
    val value: Long = 99
    val build = FeatureUsageData().addData("key", value).build()
    assertTrue(build.size == 1)
    assertTrue(build["key"] == 99L)
  }

  @Test
  fun `test add boolean data`() {
    val build = FeatureUsageData().addData("key", true).build()
    assertTrue(build.size == 1)
    assertTrue(build["key"] == true)
  }

  @Test
  fun `test add int array data`() {
    val build = FeatureUsageData().addData("key", listOf("1", "2", "3")).build()
    assertTrue(build.size == 1)
    assertEquals(build["key"], listOf("1", "2", "3"))
  }

  @Test
  fun `test add null place`() {
    val build = FeatureUsageData().addPlace(null).build()
    assertTrue(build.isEmpty())
  }

  @Test
  fun `test add empty place`() {
    val build = FeatureUsageData().addPlace("").build()
    assertTrue(build.size == 1)
    assertTrue(build.containsKey("place"))
    assertTrue(build["place"] == ActionPlaces.UNKNOWN)
  }

  @Test
  fun `test add common place`() {
    val build = FeatureUsageData().addPlace("TestTreeViewToolbar").build()
    assertTrue(build.size == 1)
    assertTrue(build.containsKey("place"))
    assertTrue(build["place"] == "TestTreeViewToolbar")
  }

  @Test
  fun `test add common popup place`() {
    val build = FeatureUsageData().addPlace("BookmarksPopup").build()
    assertTrue(build.size == 1)
    assertTrue(build.containsKey("place"))
    assertTrue(build["place"] == "BookmarksPopup")
  }

  @Test
  fun `test add custom popup place`() {
    val build = FeatureUsageData().addPlace("popup@my-custom-popup").build()
    assertTrue(build.size == 1)
    assertTrue(build.containsKey("place"))
    assertTrue(build["place"] == ActionPlaces.POPUP)
  }

  @Test
  fun `test add custom place`() {
    val build = FeatureUsageData().addPlace("my-custom-popup").build()
    assertTrue(build.size == 1)
    assertTrue(build.containsKey("place"))
    assertTrue(build["place"] == ActionPlaces.UNKNOWN)
  }

  @Test
  fun `test add anonymized path`() {
    val path = "/my/path/to/smth"
    val build = FeatureUsageData().addAnonymizedPath(path).build()
    assertTrue(build.size == 1)
    assertTrue(build.containsKey("file_path"))
    assertTrue(build["file_path"] != path)
    assertTrue(build["file_path"] != EventLogConfiguration.getInstance().getOrCreate("ABC").anonymize(path))
    assertTrue(build["file_path"] == EventLogConfiguration.getInstance().getOrCreate("FUS").anonymize(path))
    assertTrue(build["file_path"] != EventLogConfiguration.getInstance().getOrCreate("ABC").anonymizeSkipCache(path))
    assertTrue(build["file_path"] == EventLogConfiguration.getInstance().getOrCreate("FUS").anonymizeSkipCache(path))
  }

  @Test
  fun `test add anonymized path with another recorder`() {
    val path = "/my/path/to/smth"
    val build = FeatureUsageData("ABC").addAnonymizedPath(path).build()
    assertTrue(build.size == 1)
    assertTrue(build.containsKey("file_path"))
    assertTrue(build["file_path"] != path)
    assertTrue(build["file_path"] != EventLogConfiguration.getInstance().getOrCreate("FUS").anonymize(path))
    assertTrue(build["file_path"] == EventLogConfiguration.getInstance().getOrCreate("ABC").anonymize(path))
    assertTrue(build["file_path"] != EventLogConfiguration.getInstance().getOrCreate("FUS").anonymizeSkipCache(path))
    assertTrue(build["file_path"] == EventLogConfiguration.getInstance().getOrCreate("ABC").anonymizeSkipCache(path))
  }

  @Test
  fun `test add undefined path`() {
    val build = FeatureUsageData().addAnonymizedPath(null).build()
    assertTrue(build.size == 1)
    assertTrue(build.containsKey("file_path"))
    assertTrue(build["file_path"] == "undefined")
  }

  @Test
  fun `test add anonymized id`() {
    val id = "item-id"
    val build = FeatureUsageData().addAnonymizedId(id).build()
    assertTrue(build.size == 1)
    assertTrue(build.containsKey("anonymous_id"))
    assertTrue(build["anonymous_id"].toString().length == 64)
    assertTrue(build["anonymous_id"] != id)
    assertTrue(build["anonymous_id"] != EventLogConfiguration.getInstance().getOrCreate("ABC").anonymize(id))
    assertTrue(build["anonymous_id"] == EventLogConfiguration.getInstance().getOrCreate("FUS").anonymize(id))
    assertTrue(build["anonymous_id"] != EventLogConfiguration.getInstance().getOrCreate("ABC").anonymizeSkipCache(id))
    assertTrue(build["anonymous_id"] == EventLogConfiguration.getInstance().getOrCreate("FUS").anonymizeSkipCache(id))
  }

  @Test
  fun `test add anonymized id with another recorder`() {
    val id = "item-id"
    val build = FeatureUsageData("ABC").addAnonymizedId(id).build()
    assertTrue(build.size == 1)
    assertTrue(build.containsKey("anonymous_id"))
    assertTrue(build["anonymous_id"].toString().length == 64)
    assertTrue(build["anonymous_id"] != id)
    assertTrue(build["anonymous_id"] != EventLogConfiguration.getInstance().getOrCreate("FUS").anonymize(id))
    assertTrue(build["anonymous_id"] == EventLogConfiguration.getInstance().getOrCreate("ABC").anonymize(id))
    assertTrue(build["anonymous_id"] != EventLogConfiguration.getInstance().getOrCreate("FUS").anonymizeSkipCache(id))
    assertTrue(build["anonymous_id"] == EventLogConfiguration.getInstance().getOrCreate("ABC").anonymizeSkipCache(id))
  }

  @Test
  fun `test add anonymized value`() {
    val key = "item-key"
    val value = "item-value"
    val build = FeatureUsageData().addAnonymizedValue(key, value).build()
    assertTrue(build.size == 1)
    assertTrue(build.containsKey(key))
    assertTrue(build[key].toString().length == 64)
    assertTrue(build[key] != value)
    assertTrue(build[key] != EventLogConfiguration.getInstance().getOrCreate("ABC").anonymize(value))
    assertTrue(build[key] == EventLogConfiguration.getInstance().getOrCreate("FUS").anonymize(value))
    assertTrue(build[key] != EventLogConfiguration.getInstance().getOrCreate("ABC").anonymizeSkipCache(value))
    assertTrue(build[key] != EventLogConfiguration.getInstance().getOrCreate("FUS").anonymizeSkipCache(value, true))
    assertTrue(build[key] == EventLogConfiguration.getInstance().getOrCreate("FUS").anonymizeSkipCache(value))
  }

  @Test
  fun `test add anonymized value with another recorder`() {
    val key = "item-key"
    val value = "item-value"
    val build = FeatureUsageData("ABC").addAnonymizedValue(key, value).build()
    assertTrue(build.size == 1)
    assertTrue(build.containsKey(key))
    assertTrue(build[key].toString().length == 64)
    assertTrue(build[key] != value)
    assertTrue(build[key] != EventLogConfiguration.getInstance().getOrCreate("FUS").anonymize(value))
    assertTrue(build[key] == EventLogConfiguration.getInstance().getOrCreate("ABC").anonymize(value))
    assertTrue(build[key] != EventLogConfiguration.getInstance().getOrCreate("FUS").anonymizeSkipCache(value))
    assertTrue(build[key] != EventLogConfiguration.getInstance().getOrCreate("ABC").anonymizeSkipCache(value, true))
    assertTrue(build[key] == EventLogConfiguration.getInstance().getOrCreate("ABC").anonymizeSkipCache(value))
  }

  @Test
  fun `test add short anonymized value`() {
    val key = "item-short-key"
    val value = "item-short-value"
    val build = FeatureUsageData().addAnonymizedValue(key, value, true).build()
    assertTrue(build.size == 1)
    assertTrue(build.containsKey(key))
    assertTrue(build[key].toString().length == 12)
    assertTrue(build[key] != value)
    assertTrue(build[key] != EventLogConfiguration.getInstance().getOrCreate("ABC").anonymize(value, true))
    assertTrue(build[key] == EventLogConfiguration.getInstance().getOrCreate("FUS").anonymize(value, true))
    assertTrue(build[key] != EventLogConfiguration.getInstance().getOrCreate("ABC").anonymizeSkipCache(value, true))
    assertTrue(build[key] != EventLogConfiguration.getInstance().getOrCreate("FUS").anonymizeSkipCache(value, false))
    assertTrue(build[key] == EventLogConfiguration.getInstance().getOrCreate("FUS").anonymizeSkipCache(value, true))
  }

  @Test
  fun `test add short anonymized value with another recorder`() {
    val key = "item-short-key"
    val value = "item-short-value"
    val build = FeatureUsageData("ABC").addAnonymizedValue(key, value, true).build()
    assertTrue(build.size == 1)
    assertTrue(build.containsKey(key))
    assertTrue(build[key].toString().length == 12)
    assertTrue(build[key] != value)
    assertTrue(build[key] != EventLogConfiguration.getInstance().getOrCreate("FUS").anonymize(value, true))
    assertTrue(build[key] == EventLogConfiguration.getInstance().getOrCreate("ABC").anonymize(value, true))
    assertTrue(build[key] != EventLogConfiguration.getInstance().getOrCreate("FUS").anonymizeSkipCache(value, true))
    assertTrue(build[key] != EventLogConfiguration.getInstance().getOrCreate("ABC").anonymizeSkipCache(value, false))
    assertTrue(build[key] == EventLogConfiguration.getInstance().getOrCreate("ABC").anonymizeSkipCache(value, true))
  }

  @Test
  fun `test add dated short anonymized value`() {
    val key = "item-dated-short-key"
    val value = "item-dated-short-value"
    val timestamp = 1685722587000L
    val datePrefix = "230602-"
    val build = FeatureUsageData().addDatedShortAnonymizedValue(key, timestamp, value).build()
    assertTrue(build.size == 1)
    assertTrue(build.containsKey(key))
    assertTrue(build[key].toString().length == 19)
    assertTrue(build[key].toString().startsWith(datePrefix))
    assertTrue(build[key] != value)
    assertTrue(build[key] != datePrefix + EventLogConfiguration.getInstance().getOrCreate("ABC").anonymize(value, true))
    assertTrue(build[key] == datePrefix + EventLogConfiguration.getInstance().getOrCreate("FUS").anonymize(value, true))
    assertTrue(build[key] != datePrefix + EventLogConfiguration.getInstance().getOrCreate("ABC").anonymizeSkipCache(value, true))
    assertTrue(build[key] != datePrefix + EventLogConfiguration.getInstance().getOrCreate("FUS").anonymizeSkipCache(value, false))
    assertTrue(build[key] == datePrefix + EventLogConfiguration.getInstance().getOrCreate("FUS").anonymizeSkipCache(value, true))
  }

  @Test
  fun `test add dated short anonymized value with another recorder`() {
    val key = "item-dated-short-key"
    val value = "item-dated-short-value"
    val timestamp = 1685722587000L
    val datePrefix = "230602-"
    val build = FeatureUsageData("ABC").addDatedShortAnonymizedValue(key, timestamp, value).build()
    assertTrue(build.size == 1)
    assertTrue(build.containsKey(key))
    assertTrue(build[key].toString().length == 19)
    assertTrue(build[key].toString().startsWith(datePrefix))
    assertTrue(build[key] != value)
    assertTrue(build[key] != datePrefix + EventLogConfiguration.getInstance().getOrCreate("FUS").anonymize(value, true))
    assertTrue(build[key] == datePrefix + EventLogConfiguration.getInstance().getOrCreate("ABC").anonymize(value, true))
    assertTrue(build[key] != datePrefix + EventLogConfiguration.getInstance().getOrCreate("FUS").anonymizeSkipCache(value, true))
    assertTrue(build[key] != datePrefix + EventLogConfiguration.getInstance().getOrCreate("ABC").anonymizeSkipCache(value, false))
    assertTrue(build[key] == datePrefix + EventLogConfiguration.getInstance().getOrCreate("ABC").anonymizeSkipCache(value, true))
  }

  @Test
  fun `test add null obj version`() {
    val build = FeatureUsageData().addVersion(null).build()
    assertTrue(build.size == 1)
    assertTrue(build.containsKey("version"))
    assertTrue(build["version"] == "unknown.format")
  }

  @Test
  fun `test add null version`() {
    val build = FeatureUsageData().addVersionByString(null).build()
    assertTrue(build.size == 1)
    assertTrue(build.containsKey("version"))
    assertTrue(build["version"] == "unknown")
  }

  @Test
  fun `test add obj version`() {
    val build = FeatureUsageData().addVersion(Version(3, 5, 0)).build()
    assertTrue(build.size == 1)
    assertTrue(build.containsKey("version"))
    assertTrue(build["version"] == "3.5")
  }

  @Test
  fun `test add version`() {
    val build = FeatureUsageData().addVersionByString("5.11.0").build()
    assertTrue(build.size == 1)
    assertTrue(build.containsKey("version"))
    assertTrue(build["version"] == "5.11")
  }

  @Test
  fun `test add obj version with bugfix`() {
    val build = FeatureUsageData().addVersion(Version(3, 5, 9)).build()
    assertTrue(build.size == 1)
    assertTrue(build.containsKey("version"))
    assertTrue(build["version"] == "3.5")
  }

  @Test
  fun `test add version with bugfix`() {
    val build = FeatureUsageData().addVersionByString("5.11.98").build()
    assertTrue(build.size == 1)
    assertTrue(build.containsKey("version"))
    assertTrue(build["version"] == "5.11")
  }

  @Test
  fun `test add invalid version`() {
    val build = FeatureUsageData().addVersionByString("2018-11").build()
    assertTrue(build.size == 1)
    assertTrue(build.containsKey("version"))
    assertTrue(build["version"] == "2018.0")
  }

  @Test
  fun `test add empty version`() {
    val build = FeatureUsageData().addVersionByString("").build()
    assertTrue(build.size == 1)
    assertTrue(build.containsKey("version"))
    assertTrue(build["version"] == "unknown.format")
  }

  @Test
  fun `test add version with snapshot`() {
    val build = FeatureUsageData().addVersionByString("1.4-SNAPSHOT").build()
    assertTrue(build.size == 1)
    assertTrue(build.containsKey("version"))
    assertTrue(build["version"] == "1.4")
  }

  @Test
  fun `test add version with suffix`() {
    val build = FeatureUsageData().addVersionByString("2.5.0.BUILD-2017091412345").build()
    assertTrue(build.size == 1)
    assertTrue(build.containsKey("version"))
    assertTrue(build["version"] == "2.5")
  }

  @Test
  fun `test add version with letters`() {
    val build = FeatureUsageData().addVersionByString("abcd").build()
    assertTrue(build.size == 1)
    assertTrue(build.containsKey("version"))
    assertTrue(build["version"] == "unknown.format")
  }

  @Test
  fun `test copy empty data`() {
    val data = FeatureUsageData()
    val data2 = data.copy()
    assertTrue(data.build().isEmpty())
    assertEquals(data, data2)
    assertEquals(data.build(), data2.build())
  }

  @Test
  fun `test copy single element data`() {
    val data = FeatureUsageData().addData("new-key", "new-value")
    val data2 = data.copy()
    assertTrue(data.build().size == 1)
    assertTrue(data.build()["new-key"] == "new-value")
    assertEquals(data, data2)
    assertEquals(data.build(), data2.build())
  }

  @Test
  fun `test copy multi elements data`() {
    val data = FeatureUsageData().addData("new-key", "new-value").addData("second", "test")
    val data2 = data.copy()
    assertTrue(data.build().size == 2)
    assertTrue(data.build()["new-key"] == "new-value")
    assertTrue(data.build()["second"] == "test")
    assertEquals(data, data2)
    assertEquals(data.build(), data2.build())
  }

  @Test
  fun `test merge empty data`() {
    val data = FeatureUsageData()
    val data2 = FeatureUsageData()
    data.merge(data2, "pr")

    assertTrue(data.build().isEmpty())
  }

  @Test
  fun `test merge empty with not empty data`() {
    val data = FeatureUsageData()
    val data2 = FeatureUsageData().addData("key", "value")
    data.merge(data2, "pr")

    val build = data.build()
    assertTrue(build.size == 1)
    assertTrue(build["key"] == "value")
  }

  @Test
  fun `test merge empty with default not empty data`() {
    val data = FeatureUsageData()
    val data2 = FeatureUsageData().addData("data_1", "value")
    data.merge(data2, "pr_")

    val build = data.build()
    assertTrue(build.size == 1)
    assertTrue(build["pr_data_1"] == "value")
  }

  @Test
  fun `test merge not empty with empty data`() {
    val data = FeatureUsageData().addData("key", "value")
    val data2 = FeatureUsageData()
    data.merge(data2, "pr")

    val build = data.build()
    assertTrue(build.size == 1)
    assertTrue(build["key"] == "value")
  }

  @Test
  fun `test merge not empty default with empty data`() {
    val data = FeatureUsageData().addData("data_2", "value")
    val data2 = FeatureUsageData()
    data.merge(data2, "pr")

    val build = data.build()
    assertTrue(build.size == 1)
    assertTrue(build["data_2"] == "value")
  }

  @Test
  fun `test merge not empty data`() {
    val data = FeatureUsageData().addData("first", "value-1")
    val data2 = FeatureUsageData().addData("second", "value-2").addData("data_99", "default-value")
    data.merge(data2, "pr")

    assertTrue(data.build().size == 3)
    assertTrue(data.build()["first"] == "value-1")
    assertTrue(data.build()["second"] == "value-2")
    assertTrue(data.build()["prdata_99"] == "default-value")
  }

  @Test
  fun `test merge null group with null event data`() {
    val merged = FUStateUsagesLogger.mergeWithEventData(null, null)
    assertNull(merged)
  }

  @Test
  fun `test merge null group with count event data`() {
    val data = FeatureUsageData().addCount(10)
    val merged = FUStateUsagesLogger.mergeWithEventData(null, data)
    assertNotNull(merged)

    val build = merged!!.build()
    assertTrue(build.size == 1)
    assertTrue(build["count"] == 10)
  }

  @Test
  fun `test merge group with null event data`() {
    val group = FeatureUsageData().addData("first", "value-1")
    val merged = FUStateUsagesLogger.mergeWithEventData(group, null)
    assertNotNull(merged)

    val build = merged!!.build()
    assertTrue(build.size == 1)
    assertTrue(build["first"] == "value-1")
  }

  @Test
  fun `test merge count group with null event data`() {
    val group = FeatureUsageData().addData("first", "value-1").addCount(10)
    val merged = FUStateUsagesLogger.mergeWithEventData(group, null)
    assertNotNull(merged)

    val build = merged!!.build()
    assertTrue(build.size == 2)
    assertTrue(build["first"] == "value-1")
    assertTrue(build["count"] == 10)
  }

  @Test
  fun `test merge null group with event data`() {
    val event = FeatureUsageData().addData("first", 99)
    val merged = FUStateUsagesLogger.mergeWithEventData(null, event)
    assertNotNull(merged)

    val build = merged!!.build()
    assertTrue(build.size == 1)
    assertTrue(build["first"] == 99)
  }

  @Test
  fun `test merge null group with default named event data`() {
    val event = FeatureUsageData().addData("data_5", 99)
    val merged = FUStateUsagesLogger.mergeWithEventData(null, event)
    assertNotNull(merged)

    val build = merged!!.build()
    assertTrue(build.size == 1)
    assertTrue(build["event_data_5"] == 99)
  }

  @Test
  fun `test merge null group with event data with count`() {
    val event = FeatureUsageData().addData("first", true).addCount(10)
    val merged = FUStateUsagesLogger.mergeWithEventData(null, event)
    assertNotNull(merged)

    val build = merged!!.build()
    assertTrue(build.size == 2)
    assertTrue(build["first"] == true)
    assertTrue(build["count"] == 10)
  }

  @Test
  fun `test merge null group with default named event data with count`() {
    val event = FeatureUsageData().addData("data_9", true).addCount(7)
    val merged = FUStateUsagesLogger.mergeWithEventData(null, event)
    assertNotNull(merged)

    val build = merged!!.build()
    assertTrue(build.size == 2)
    assertTrue(build["event_data_9"] == true)
    assertTrue(build["count"] == 7)
  }

  @Test
  fun `test merge group with event data`() {
    val group = FeatureUsageData().addData("first", "value-1")
    val event = FeatureUsageData().addData("second", "value-2").addData("data_99", "default-value")
    val merged = FUStateUsagesLogger.mergeWithEventData(group, event)

    val build = merged!!.build()
    assertTrue(build.size == 3)
    assertTrue(build["first"] == "value-1")
    assertTrue(build["second"] == "value-2")
    assertTrue(build["event_data_99"] == "default-value")
  }

  @Test
  fun `test merge group with event data with not default value`() {
    val group = FeatureUsageData().addData("first", "value-1").addCount(10)
    val event = FeatureUsageData().addData("second", "value-2").addData("data_99", "default-value")
    val merged = FUStateUsagesLogger.mergeWithEventData(group, event)

    val build = merged!!.build()
    assertTrue(build.size == 4)
    assertTrue(build["first"] == "value-1")
    assertTrue(build["second"] == "value-2")
    assertTrue(build["event_data_99"] == "default-value")
    assertTrue(build["count"] == 10)
  }

  @Test
  fun `test merge group with group default event data fields`() {
    val group = FeatureUsageData().addPlace("EditorToolbar")
    val event = FeatureUsageData().addData("second", "value-2")
    val merged = FUStateUsagesLogger.mergeWithEventData(group, event)

    val build = merged!!.build()
    assertTrue(build.size == 2)
    assertTrue(build["place"] == "EditorToolbar")
    assertTrue(build["second"] == "value-2")
  }

  @Test
  fun `test merge group with event default event data fields`() {
    val group = FeatureUsageData().addData("first", "value-1")
    val event = FeatureUsageData().addPlace("EditorToolbar")
    val merged = FUStateUsagesLogger.mergeWithEventData(group, event)

    val build = merged!!.build()
    assertTrue(build.size == 2)
    assertTrue(build["first"] == "value-1")
    assertTrue(build["place"] == "EditorToolbar")
  }

  @Test
  fun `test copy group with default event data fields`() {
    val data = FeatureUsageData().addPlace("EditorToolbar")
    val copied = data.copy()

    val build = copied.build()
    assertTrue(build.size == 1)
    assertTrue(build["place"] == "EditorToolbar")
  }

  @Test
  fun `test add registered custom place`() {
    registerCustomActionPlace("MY_REGISTERED_PLACE")

    assertPlaceAllowed("MY_REGISTERED_PLACE")
  }

  @Test
  fun `test add multiple registered custom places`() {
    registerCustomActionPlace("FIRST;SECOND")

    assertPlaceAllowed("FIRST")
    assertPlaceAllowed("SECOND")
    assertPlaceUnknown("THIRD")
  }

  @Test
  fun `test add multiple extensions with registered custom places`() {
    registerCustomActionPlace("MULTIPLE_EXTENSIONS_FIRST;MULTIPLE_EXTENSIONS_SECOND")

    assertPlaceAllowed("MULTIPLE_EXTENSIONS_FIRST")
    assertPlaceAllowed("MULTIPLE_EXTENSIONS_SECOND")
    assertPlaceUnknown("MULTIPLE_EXTENSIONS_FORTH")

    registerCustomActionPlace("MULTIPLE_EXTENSIONS_THIRD")
    assertPlaceAllowed("MULTIPLE_EXTENSIONS_THIRD")
    assertPlaceUnknown("MULTIPLE_EXTENSIONS_FORTH")
  }

  private fun assertPlaceAllowed(place: String) {
    val build = FeatureUsageData().addPlace(place).build()
    assertTrue(build.size == 1)
    assertTrue(build.containsKey("place"))
    assertTrue(build["place"] == place)
  }

  private fun assertPlaceUnknown(place: String) {
    val build = FeatureUsageData().addPlace(place).build()
    assertTrue(build.size == 1)
    assertTrue(build.containsKey("place"))
    assertTrue(build["place"] == ActionPlaces.UNKNOWN)
  }

  private fun registerCustomActionPlace(place: String) {
    val extension = ActionCustomPlaceAllowlist()
    extension.places = place
    ApplicationManager.getApplication().registerExtension(ActionPlaceHolder.EP_NAME, extension, disposable)
  }
}