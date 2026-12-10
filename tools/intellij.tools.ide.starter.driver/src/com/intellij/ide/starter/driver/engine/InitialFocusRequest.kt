package com.intellij.ide.starter.driver.engine

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.driver.client.Driver
import com.intellij.driver.model.OnDispatcher
import com.intellij.driver.sdk.getOpenProjects
import com.intellij.driver.sdk.ui.components.common.tryEnsureIdeFocused
import com.intellij.tools.ide.util.common.logError

/**
 * Gives the focus to the project frame once per launch, on a Driver call that finds a shown frame.
 *
 * The runner calls [requestIfNeeded] from [Driver.beforeCall], and each launch has a new instance.
 * Until the request is done, it tries on each Driver call.
 * Meanwhile it gives the focus to a dialog or the Welcome screen once per launch.
 * A failed request goes to the log and ends the request for that kind of window.
 */
internal class InitialFocusRequest {
  @Volatile
  private var done = false
  private var windowFocused = false

  fun requestIfNeeded(driver: Driver) {
    if (done) return
    synchronized(this) {
      if (done) return
      var withProject = true
      try {
        if (!driver.isConnected) return
        driver.withContext(OnDispatcher.DEFAULT) {
          withProject = getOpenProjects().isNotEmpty()
          if (withProject) done = tryEnsureIdeFocused()
          else if (!windowFocused) windowFocused = tryEnsureIdeFocused()
        }
      }
      catch (e: Throwable) {
        rethrowControlFlowException(e)
        logError("The request to give the focus to the IDE failed", e)
        if (withProject) done = true else windowFocused = true
      }
    }
  }
}
