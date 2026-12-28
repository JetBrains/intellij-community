// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.starter.driver

import com.intellij.driver.client.Driver
import com.intellij.driver.sdk.StepInterceptor
import com.intellij.ide.starter.report.AllureHelper
import com.intellij.ide.starter.report.PlaywrightTrace
import com.intellij.ide.starter.utils.catchAll
import com.intellij.tools.ide.util.common.logOutput
import java.nio.file.Path
import java.util.concurrent.CompletableFuture

private val currentTrace = ThreadLocal<PlaywrightTrace?>()

internal class TraceStepInterceptor : StepInterceptor {
  override fun interceptGesture(name: String, action: () -> Unit) = intercept(name, action)

  override fun <T> intercept(name: String, action: () -> T): T {
    val trace = currentTrace.get() ?: return action()
    return trace.step(name, action)
  }
}

/**
 * Records [action] in a new trace in [reportsDir].
 * A nested context of the same IDE run has the same [reportsDir] and continues the current trace.
 * A nested context of a different IDE run gets its own trace. The outer trace continues after it.
 */
internal fun <T> Driver.withDriverTrace(reportsDir: Path, title: String, action: Driver.() -> T): T {
  val outer = currentTrace.get()
  if (outer?.archive?.parent == reportsDir) return action()

  val trace = catchAll {
    PlaywrightTrace(reportsDir, title) {
      CompletableFuture.supplyAsync { takeScreenshot(PlaywrightTrace.SCREENSHOT_FOLDER)?.let { Path.of(it) } }
    }
  }
  currentTrace.set(trace)
  try {
    return if (trace == null) action() else trace.step(title) { action() }
  }
  finally {
    if (outer == null) currentTrace.remove() else currentTrace.set(outer)
    if (trace != null) {
      catchAll {
        trace.close()
        logOutput("Driver trace: ${trace.archive.toUri()}")
        AllureHelper.attachDriverTrace(trace.archive)
      }
    }
  }
}
