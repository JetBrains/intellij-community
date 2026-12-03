// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.application

import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.getValue
import com.intellij.util.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicReference

@TestApplication
internal class PooledCoroutineContextTest {

  /// The test log writer must report the real cause, not the `UnhandledException` wrapper. See IJPL-254578.
  @Test
  fun `log error`() {
    val exception = RuntimeException()
    assertSame(exception, loggedErrorsAfterThrowingFromGlobalScope(exception), "Unhandled exception must be logged as itself")
  }

  @Test
  fun `do not log ProcessCanceledException`() {
    val exception = ProcessCanceledException()
    assertNull(loggedErrorsAfterThrowingFromGlobalScope(exception))
  }

  private fun loggedErrorsAfterThrowingFromGlobalScope(exception: Throwable): Throwable? = withNoopThreadUncaughtExceptionHandler {
    loggedError {
      runBlocking {
        @Suppress("EXPERIMENTAL_API_USAGE")
        GlobalScope.launch(Dispatchers.IO) {
          throw exception
        }.join()
      }
    }
  }

  private fun loggedError(block: () -> Unit): Throwable? {
    var throwable by AtomicReference<Throwable?>()
    LoggedErrorProcessor.executeWith<RuntimeException>(object : LoggedErrorProcessor() {
      override fun processError(category: String, message: String, details: Array<out String>, t: Throwable?): MutableSet<Action> {
        throwable = t
        return Action.NONE
      }
    }, block)
    return throwable
  }

  private fun <T> withNoopThreadUncaughtExceptionHandler(block: () -> T): T {
    val savedHandler = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { _, _ -> }
    try {
      return block()
    }
    finally {
      Thread.setDefaultUncaughtExceptionHandler(savedHandler)
    }
  }
}
