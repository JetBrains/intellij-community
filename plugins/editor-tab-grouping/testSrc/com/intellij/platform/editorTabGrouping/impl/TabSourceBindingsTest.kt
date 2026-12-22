// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.editorTabGrouping.impl

import com.intellij.openapi.application.EDT
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger

@TestApplication
@Timeout(30)
class TabSourceBindingsTest {
  private val known = TabSource.Known(scope = Path.of(localPath("/a")))

  @Test
  fun `a tab follows its source and stops with its release`(): Unit = timeoutRunBlocking {
    val state = MutableStateFlow<TabSource>(TabSource.Unavailable)
    val changes = ArrayList<TabSource>()
    withContext(Dispatchers.EDT) {
      val bindings = TabSourceBindings(this) { _, source -> changes.add(source) }
      assertEquals(TabSource.Unavailable, bindings.bind("tab", state))
      assertTrue(changes.isEmpty(), "The first answer is the result of the bind")
      state.value = known
      waitUntil { changes == listOf<TabSource>(known) }
      bindings.release("tab")
      state.subscriptionCount.first { it == 0 }
      bindings.bind("tab", state)
      state.subscriptionCount.first { it == 1 }
      bindings.releaseAll()
      state.subscriptionCount.first { it == 0 }
    }
  }

  @Test
  fun `a source that fails takes its answer back`(): Unit = timeoutRunBlocking {
    val errors = AtomicInteger()
    val processor = object : LoggedErrorProcessor() {
      override fun processError(category: String, message: String, details: Array<out String>, t: Throwable?): Set<Action> {
        errors.incrementAndGet()
        return Action.NONE
      }
    }
    LoggedErrorProcessor.executeWith(processor).use {
      withContext(Dispatchers.EDT) {
        val bindings = TabSourceBindings(this) { _, _ -> }
        assertEquals(TabSource.Unavailable, bindings.bind("tab", flow {
          emit(known)
          error("follow")
        }))
      }
    }
    assertEquals(1, errors.get())
  }
}
