// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tools.ide.starter.bus.shared.server

import com.intellij.tools.ide.starter.bus.shared.dto.SharedEventDto
import com.intellij.tools.ide.starter.bus.shared.dto.SubscriberDto
import com.intellij.tools.ide.starter.bus.shared.server.services.EventsFlowService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class EventsFlowServiceTest {
  @Test
  fun `a repeated post of the same event registers the event once`() {
    val service = EventsFlowService()
    // the subscriber never reports the event as processed: the first post waits out the subscriber timeout
    service.newSubscriber(SubscriberDto("subscriber", "Event", "process", timeoutMs = 200))
    val event = SharedEventDto("Event", "event-1", "{}")
    val other = SharedEventDto("Event", "event-2", "{}")

    service.postAndWaitProcessing(event)
    service.postAndWaitProcessing(event) // HttpURLConnection re-sends a POST whose connection dropped before the response
    service.postAndWaitProcessing(other)

    assertEquals(listOf("event-1", "event-2"), service.getEvents("process").getValue("Event").map { it.eventId })
  }
}
