package com.intellij.searchEverywhereMl.ranking.core

import com.intellij.internal.statistic.FUCollectorTestCase
import com.intellij.internal.statistic.eventLog.events.EventField
import com.intellij.internal.statistic.eventLog.events.ListEventField
import com.intellij.internal.statistic.eventLog.events.ObjectEventField
import com.intellij.internal.statistic.eventLog.events.ObjectListEventField
import com.intellij.internal.statistic.eventLog.events.JcpDataEventField
import com.intellij.internal.statistic.eventLog.events.PrimitiveEventField
import com.intellij.openapi.util.Disposer
import com.intellij.platform.searchEverywhere.SeProviderIdUtils
import com.intellij.searchEverywhereMl.MLSE_RECORDER_ID
import com.intellij.searchEverywhereMl.SearchEverywhereTab
import com.intellij.searchEverywhereMl.ranking.core.SearchEverywhereMLStatisticsCollector.COLLECTED_RESULTS_DATA_KEY
import com.intellij.searchEverywhereMl.ranking.core.SearchEverywhereMLStatisticsCollector.CONTRIBUTOR_FEATURES_LIST
import com.intellij.searchEverywhereMl.ranking.core.SearchEverywhereMLStatisticsCollector.ELEMENT_CONTRIBUTOR
import com.intellij.searchEverywhereMl.ranking.core.SearchEverywhereMLStatisticsCollector.GROUP
import com.intellij.searchEverywhereMl.ranking.core.SearchEverywhereMLStatisticsCollector.ITEM_SELECTED
import com.intellij.searchEverywhereMl.ranking.core.SearchEverywhereMLStatisticsCollector.REBUILD_REASON_KEY
import com.intellij.searchEverywhereMl.ranking.core.SearchEverywhereMLStatisticsCollector.SEARCH_INDEX_DATA_KEY
import com.intellij.searchEverywhereMl.ranking.core.SearchEverywhereMLStatisticsCollector.SELECTED_RESULT_ID
import com.intellij.searchEverywhereMl.ranking.core.SearchEverywhereMLStatisticsCollector.SESSION_CORRUPTED
import com.intellij.searchEverywhereMl.ranking.core.SearchEverywhereMLStatisticsCollector.SESSION_DURATION
import com.intellij.searchEverywhereMl.ranking.core.SearchEverywhereMLStatisticsCollector.SESSION_FINISHED
import com.intellij.searchEverywhereMl.ranking.core.SearchEverywhereMLStatisticsCollector.SESSION_ID
import com.intellij.searchEverywhereMl.ranking.core.SearchEverywhereMLStatisticsCollector.SESSION_STARTED
import com.intellij.searchEverywhereMl.ranking.core.SearchEverywhereMLStatisticsCollector.STATE_CHANGED
import com.intellij.searchEverywhereMl.ranking.core.adapters.SearchStateChangeReason
import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereStateFeaturesProvider
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail

@TestApplication
class SearchEverywhereMlStatisticsCollectorTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val project get() = projectFixture.get()

  val actionSelectionEvents by lazy {
    MockSearchEverywhereProvider.SingleActionSearchEverywhere.runSearchAndCollectLogEvents(project) {
      type("reg")
      selectFirstItem()
    }
  }

  val immediatelyCancelledSessionEvents by lazy {
    MockSearchEverywhereProvider.SingleActionSearchEverywhere.runSearchAndCollectLogEvents(project) {
      closePopup()
    }
  }

  @Test
  fun `SE open and instant close results in one session started and one session finished event`() {
    assertEquals(3, immediatelyCancelledSessionEvents.size)
    assertEquals(SESSION_STARTED.eventId, immediatelyCancelledSessionEvents.first().event.id)
    assertEquals(STATE_CHANGED.eventId, immediatelyCancelledSessionEvents[1].event.id)
    assertEquals(SESSION_FINISHED.eventId, immediatelyCancelledSessionEvents.last().event.id)
  }

  @Test
  fun `zero-state session finished event is marked corrupted`() {
    val disposable = Disposer.newDisposable()
    val events = try {
      FUCollectorTestCase.collectLogEvents(MLSE_RECORDER_ID, disposable, true) {
        val session = SearchEverywhereMLSearchSession.createNext(null)
        session.onSessionStarted(SearchEverywhereTab.Actions.tabId, isNewSearchEverywhere = true)
        session.onSessionFinished()
      }
    }
    finally {
      Disposer.dispose(disposable)
    }

    assertEquals(2, events.size)
    assertEquals(SESSION_STARTED.eventId, events.first().event.id)
    assertFalse(events.any { it.event.id == STATE_CHANGED.eventId })

    val sessionFinishedEvent = events.last()
    assertEquals(SESSION_FINISHED.eventId, sessionFinishedEvent.event.id)
    assertEquals(true, sessionFinishedEvent.event.data[SESSION_CORRUPTED.name])
  }

  @Test
  fun `first search restarted event has search started restart reason`() {
    val searchRestartedEvent = immediatelyCancelledSessionEvents.first { it.event.id == STATE_CHANGED.eventId }

    assertTrue(REBUILD_REASON_KEY.name in searchRestartedEvent.event.data,
               "${STATE_CHANGED.eventId} event should contain ${REBUILD_REASON_KEY.name} in its data")

    val reportedRestartRestored = searchRestartedEvent.event.data[REBUILD_REASON_KEY.name]

    assertTrue(reportedRestartRestored == SearchStateChangeReason.SEARCH_START.toString(),
               "First ${STATE_CHANGED.eventId} event's ${REBUILD_REASON_KEY.name} should be ${SearchStateChangeReason.SEARCH_START} " +
               "Got $reportedRestartRestored")
  }

  @Test
  fun `search restarted events after typing have query change restart reason`() {
    val reasons = actionSelectionEvents.filter { it.event.id == STATE_CHANGED.eventId }.map { it.event.data[REBUILD_REASON_KEY.name] }

    assertEquals(SearchStateChangeReason.SEARCH_START.toString(), reasons.first())
    reasons.drop(1).forEach { reason ->
      assertEquals(SearchStateChangeReason.QUERY_CHANGE.toString(), reason,
                   "${STATE_CHANGED.eventId} event after typing should have ${SearchStateChangeReason.QUERY_CHANGE}")
    }
  }

  @Test
  fun `all events are reported`() {
    assertEquals(1, actionSelectionEvents.count { it.event.id == SESSION_STARTED.eventId },
                 "Expected 1 SESSION_STARTED event")

    assertEquals(4, actionSelectionEvents.count { it.event.id == STATE_CHANGED.eventId },
                 "Expected 3 STATE_CHANGED events")

    assertEquals(1, actionSelectionEvents.count { it.event.id == ITEM_SELECTED.eventId },
                 "Expected 1 ITEM_SELECTED event")

    assertEquals(1, actionSelectionEvents.count { it.event.id == SESSION_FINISHED.eventId },
                 "Expected 1 SESSION_FINISHED event")
  }

  @Test
  fun `session duration is reported in session finished event`() {
    val sessionFinishedEvent = actionSelectionEvents.first { it.event.id == SESSION_FINISHED.eventId }

    assertTrue(SESSION_DURATION.name in sessionFinishedEvent.event.data,
               "SESSION_FINISHED event that closes a popup should have Search Everywhere session duration")
  }

  @Test
  fun `regular session finished event is not marked corrupted`() {
    val sessionFinishedEvent = actionSelectionEvents.first { it.event.id == SESSION_FINISHED.eventId }

    assertEquals(false, sessionFinishedEvent.event.data[SESSION_CORRUPTED.name])
  }

  @Test
  fun `item has a contributor info`() {
    val lastEventData = actionSelectionEvents.last { it.event.id == STATE_CHANGED.eventId }.event.data
    val collectedItems = assertInstanceOf(List::class.java, lastEventData[COLLECTED_RESULTS_DATA_KEY.name])
    val firstItem = assertInstanceOf(Map::class.java, collectedItems.first())
    assertTrue(ELEMENT_CONTRIBUTOR.name in firstItem)
    assertInstanceOf(String::class.java, firstItem[ELEMENT_CONTRIBUTOR.name])
  }

  @Test
  fun `contributor features are in a separate list`() {
    val lastEventData = actionSelectionEvents.last { it.event.id == STATE_CHANGED.eventId }.event.data

    assertTrue(CONTRIBUTOR_FEATURES_LIST.name in lastEventData)

    val contributorFeatures = assertInstanceOf(List::class.java, lastEventData[CONTRIBUTOR_FEATURES_LIST.name])
    assertInstanceOf(Map::class.java, contributorFeatures.first())
  }

  @Test
  fun `every event has search session id`() {
    val eventsMissingSessionId = actionSelectionEvents.filterNot { event -> SESSION_ID.name in event.event.data }

    if (eventsMissingSessionId.isNotEmpty()) {
      fail("The following events did not report ${SESSION_ID.name}: ${eventsMissingSessionId.joinToString(", ") { it.event.id }}")
    }
  }

  @Test
  fun `search with no results is properly reported`() {
    val provider = MockSearchEverywhereProvider(SeProviderIdUtils.ACTIONS_ID) { emptyList() }

    val events = provider.runSearchAndCollectLogEvents(project) {
      type("nonexistent")
      closePopup()
    }

    val searchRestartedEvents = events.filter { it.event.id == STATE_CHANGED.eventId }
    assertTrue(searchRestartedEvents.isNotEmpty())

    val lastSearchRestartedEvent = searchRestartedEvents.last()
    val collectedItems = assertInstanceOf(List::class.java, lastSearchRestartedEvent.event.data[COLLECTED_RESULTS_DATA_KEY.name])
    assertTrue(collectedItems.isEmpty(), "Expected empty list of collected items for non-existent search")

    assertEquals(0, collectedItems.size,
                 "Total number of items should be 0 for no results")
  }

  @Test
  fun `session started event contains required fields`() {
    val sessionStartedEvent = immediatelyCancelledSessionEvents.first { it.event.id == SESSION_STARTED.eventId }
    val data = sessionStartedEvent.event.data

    val requiredEvents = SESSION_STARTED.getFields() - SearchEverywhereStateFeaturesProvider.allFields.toSet()

    requiredEvents.forEach { field ->
      assertTrue(field.name in data, "${SESSION_STARTED.eventId} event should contain ${field.name}")
    }
  }

  @Test
  fun `search restarted events contain required fields`() {
    actionSelectionEvents.filter { it.event.id == STATE_CHANGED.eventId }
      .forEach { event ->
        val data = event.event.data

        STATE_CHANGED.getFields().forEach { field ->
          assertTrue(field.name in data, "${STATE_CHANGED.eventId} event should contain ${field.name}")
        }
      }
  }

  @Test
  fun `item selection event contains required fields`() {
    val selectionEvent = actionSelectionEvents.first { it.event.id == ITEM_SELECTED.eventId }
    val data = selectionEvent.event.data

    val requiredFields = ITEM_SELECTED.getFields() - SELECTED_RESULT_ID
    requiredFields.forEach { field ->
      assertTrue(field.name in data, "${ITEM_SELECTED.eventId} event should contain ${field.name}")
    }
  }

  @Test
  fun `search index is properly incremented in search restarted events`() {
    val events = MockSearchEverywhereProvider.SingleActionSearchEverywhere.runSearchAndCollectLogEvents(project) {
      type("a")
      type("b")
      type("c")
      closePopup()
    }

    val searchRestartedEvents = events.filter { it.event.id == STATE_CHANGED.eventId }
    assertTrue(searchRestartedEvents.isNotEmpty())

    // Check that search index is incremented for each search restart
    var previousIndex = -1
    for (event in searchRestartedEvents) {
      val currentIndex = event.event.data[SEARCH_INDEX_DATA_KEY.name] as Int
      assertTrue(currentIndex > previousIndex, "Search index should be incremented")
      previousIndex = currentIndex
    }
  }

  @Test
  fun `no duplicate field names under different object-fields`() {
    // This test is here to ensure that no field names are duplicated across different object allFields
    // Otherwise, this will lead to processing issues on the pipeline side
    val errors = mutableListOf<String>()

    GROUP.events.forEach { event ->
      event.getFields()
        .getFieldsRecursively()
        .groupingBy { it.name }
        .eachCount()
        .filter { it.value > 1 }
        .map { it.key }
        .forEach { duplicatedFieldName ->
          errors.add("Event ${event.eventId} has duplicate field name $duplicatedFieldName")
        }
    }

    if (errors.isNotEmpty()) {
      fail(errors.joinToString("\n"))
    }
  }

  @Test
  fun `all EventField names are snake_case`() {
    val snakeCase = Regex("^[a-z0-9]+(?:_[a-z0-9]+)*$")
    val errors = mutableListOf<String>()

    GROUP.events.forEach { event ->
      event.getFields()
        .getFieldsRecursively()
        .forEach { field ->
          if (!snakeCase.matches(field.name)) {
            errors.add("Event ${event.eventId} has non-snake_case field name '${field.name}'")
          }
        }
    }

    if (errors.isNotEmpty()) {
      fail(errors.joinToString("\n"))
    }
  }

  @Test
  fun `all event ids are lowercase dot separated words`() {
    val dotSeparatedLower = Regex("^[a-z0-9]+(?:\\.[a-z0-9]+)*$")
    val errors = mutableListOf<String>()

    GROUP.events.forEach { event ->
      if (!dotSeparatedLower.matches(event.eventId)) {
        errors.add("Event id '${event.eventId}' is not lowercase dot-separated words")
      }
    }

    if (errors.isNotEmpty()) {
      fail(errors.joinToString("\n"))
    }
  }

  private fun List<EventField<*>>.getFieldsRecursively(): List<EventField<*>> {
    return fold(emptyList()) { acc, field ->
      when (field) {
        is PrimitiveEventField<*> -> acc + field
        is ListEventField<*> -> acc + field
        is ObjectEventField -> acc + field + field.fields.toList().getFieldsRecursively()
        is ObjectListEventField -> acc + field + field.fields.toList().getFieldsRecursively()
        is JcpDataEventField -> acc + field
      }
    }
  }
}
