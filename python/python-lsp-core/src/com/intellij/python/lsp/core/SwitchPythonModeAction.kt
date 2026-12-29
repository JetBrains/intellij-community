// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.lsp.core

import com.intellij.CommonBundle
import com.intellij.diagnostic.VMOptions
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.ui.Messages
import com.intellij.util.ui.IoErrorText
import com.intellij.util.ui.RestartDialogImpl
import com.jetbrains.python.PyBundle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

internal object SwitchPythonModeAction {
  private const val SELECTOR = "idea.suppressed.plugins.set.selector"
  private const val CLASSIC = "classic"
  private const val LSP = "lspMode"

  private val currentMode: String?
    get() {
      if (System.getProperty("idea.suppressed.plugins.set.$CLASSIC") != "com.intellij.python.lspMode" ||
          System.getProperty("idea.suppressed.plugins.set.$LSP") != "com.intellij.python.classic" ||
          !VMOptions.canWriteOptions()) {
        return null
      }
      return System.getProperty(SELECTOR)
    }

  fun isClassicMode(): Boolean = currentMode == CLASSIC

  fun create(): AnAction? = when (currentMode) {
    CLASSIC -> DumbAwareAction.create(PyBundle.message("python.mode.switch.to.lsp")) { switchTo(it, LSP) }
    LSP -> DumbAwareAction.create(PyBundle.message("python.mode.switch.to.classic")) { switchTo(it, CLASSIC) }
    else -> null
  }

  private fun switchTo(e: AnActionEvent, target: String) {
    val answer = RestartDialogImpl.showRestartRequired(showCancelButton = true, launchRestart = false)
    if (answer == Messages.CANCEL) return

    val project = e.project
    e.coroutineScope.launch(Dispatchers.EDT) {
      try {
        withContext(Dispatchers.IO) {
          VMOptions.setProperty(SELECTOR, target)
        }
      }
      catch (error: IOException) {
        val message = PyBundle.message("python.mode.switch.failed", IoErrorText.message(error))
        Messages.showErrorDialog(project, message, CommonBundle.getErrorTitle())
        return@launch
      }
      if (answer == Messages.YES) ApplicationManagerEx.getApplicationEx().restart(true)
    }
  }
}
