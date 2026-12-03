// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework

import com.intellij.application.options.CodeStyle
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

@TestApplication
class CodeStyleSettingsTrackerTest {
  /**
   * The fixtures of one test class tear down concurrently, and their projects share the code style settings of the application scheme.
   */
  @Test
  fun `trackers of the same settings check them concurrently`(): Unit = runBlocking(Dispatchers.Default) {
    val settings = CodeStyle.createTestSettings()
    repeat(500) {
      val trackers = (1..4).map { async { CodeStyleSettingsTracker { settings } } }.awaitAll()
      trackers.map { async { it.checkForSettingsDamage() } }.awaitAll()
    }
  }
}
