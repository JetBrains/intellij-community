// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diagnostic

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The thread dump parsers read the event counter lines, so their text must not change.
 */
internal class EventCountDumperTest {
  @Test
  fun `the counters read by the caller are appended in the parsed format`() {
    val dump = EventCountDumper.addEventCountersTo(ThreadDump("threads", null, emptyArray()), 14820860, 13709473)

    assertThat(dump.rawDump).isEqualTo("threads\n---------- Event counts ----------\nPosted: 14820860\nReturned: 13709473")
  }
}
