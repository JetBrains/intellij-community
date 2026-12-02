// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.console

import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ex.ToolWindowEx
import com.intellij.ui.SimpleTextAttributes
import com.jetbrains.python.PyBundle
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.NonNls

@Internal
class PythonConsoleToolWindowFactory : ToolWindowFactory, DumbAware {
  override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
    setStartConsoleEmptyText(project, toolWindow)
    val isStartedFromRunner = toolWindow.component.getClientProperty(PydevConsoleRunnerImpl.STARTED_BY_RUNNER)
    // we need it to distinguish Console toolwindows started by Console Runner from ones started by toolwindow activation
    if (isStartedFromRunner != "true") {
      // createToolWindowContent is @RequiresEdt and cannot suspend, while building the runner waits for the project
      // model. The runner therefore comes back on the EDT, which is also the write-safe context the former
      // TransactionGuard.submitTransaction stood for.
      launchPythonConsoleRunnerIfInterpreterExists(project, null) { it.runSync(true) }
    }
  }

  /**
   * Gives the empty tool window a link that starts a console.
   *
   * The automatic start above does nothing when the project has no interpreter yet. Without the link, the tool window then
   * stays empty, and nothing starts a console in it. The link starts the console without the interpreter check, so a project
   * without an interpreter shows the error of the runner.
   */
  private fun setStartConsoleEmptyText(project: Project, toolWindow: ToolWindow) {
    val emptyText = (toolWindow as? ToolWindowEx)?.emptyText ?: return
    emptyText.text = PyBundle.message("python.console.not.started")
    emptyText.appendSecondaryText(PyBundle.message("python.console.start.link"), SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES) {
      launchPythonConsoleRunner(project, null) { it.run(true) }
    }
  }

  companion object {
    @NonNls
    const val ID: String = "Python Console"
  }
}
