// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.externalSystem.autoimport

import com.intellij.openapi.externalSystem.autoimport.ExternalSystemModificationType.EXTERNAL
import com.intellij.openapi.externalSystem.util.Parallel.Companion.parallel
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Test

// Test for the mock auto-sync test infrastructure
@TestApplication
class MockProjectAwareTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val autoReload by autoReloadFixture(projectFixture, parallel = true)

  @Test
  fun `test wait for single mock reload function (parallel)`(): Unit = with(autoReload) {
    test {
      waitForAllProjectActivities {
        forceReloadProject()
      }
      assertStateAndReset(numReload = 1, notified = false, event = "project reload")
    }
  }

  @Test
  fun `test wait for mock reload function (parallel)`(): Unit = with(autoReload) {
    test {
      val threadNum = maxOf(Runtime.getRuntime().availableProcessors(), 10)
      parallel {
        repeat(threadNum) {
          thread {
            waitForAllProjectActivities {
              forceReloadProject()
            }
          }
        }
      }
      assertStateAndReset(numReload = threadNum, notified = false, event = "$threadNum parallel project reloads")
    }
  }

  @Test
  fun `test wait for indirect mock reload function (parallel)`(): Unit = with(autoReload) {
    test { settingsFile ->
      waitForAllProjectActivities {
        settingsFile.modify(EXTERNAL)
      }
      assertStateAndReset(numReload = 1, notified = false, event = "project reload")
    }
  }
}