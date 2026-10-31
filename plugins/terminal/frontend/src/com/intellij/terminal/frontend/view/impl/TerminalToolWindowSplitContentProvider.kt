// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.frontend.view.impl

import com.intellij.openapi.project.Project
import com.intellij.terminal.frontend.toolwindow.TerminalToolWindowTabsManager
import com.intellij.terminal.frontend.toolwindow.getTerminalTab
import com.intellij.terminal.frontend.toolwindow.impl.shouldUseReworkedTerminal
import com.intellij.toolWindow.ToolWindowSplitContentProvider
import com.intellij.ui.content.Content
import com.intellij.util.concurrency.annotations.RequiresEdt
import org.jetbrains.plugins.terminal.TerminalOptionsProvider
import org.jetbrains.plugins.terminal.TerminalTabState
import org.jetbrains.plugins.terminal.TerminalToolWindowManager
import org.jetbrains.plugins.terminal.fus.TerminalStartupFusInfo
import org.jetbrains.plugins.terminal.fus.TerminalTabOpeningWay

internal class TerminalToolWindowSplitContentProvider : ToolWindowSplitContentProvider {
  override fun createContentCopy(project: Project, content: Content): Content {
    return createTerminalContentCopy(project, content, TerminalTabOpeningWay.SPLIT_TOOLWINDOW)
  }
}

/**
 * Creates the content of a new terminal session with the working directory of [content].
 * The new content is not added to the tool window. The caller places it.
 */
@RequiresEdt
internal fun createTerminalContentCopy(project: Project, content: Content, openingWay: TerminalTabOpeningWay): Content {
  return if (shouldUseReworkedTerminal()) {
    createReworkedTerminalContent(project, content, TerminalStartupFusInfo(openingWay))
  }
  else {
    createClassicTerminalContent(project, content)
  }
}

private fun createReworkedTerminalContent(project: Project, content: Content, fusInfo: TerminalStartupFusInfo): Content {
  val originalView = content.getTerminalTab()?.view
  val currentDirectory = originalView?.workingDirectoryFlow?.value

  return TerminalToolWindowTabsManager.getInstance(project).createTabBuilder()
    .workingDirectory(currentDirectory?.toString())
    .shouldAddToToolWindow(false)
    .startupFusInfo(fusInfo)
    .createTab()
    .content
}

private fun createClassicTerminalContent(
  project: Project,
  originalContent: Content,
): Content {
  val widget = TerminalToolWindowManager.findWidgetByContent(originalContent)
  val currentDirectory = widget?.getCurrentDirectory()
  val tabState = TerminalTabState().also {
    it.myWorkingDirectory = currentDirectory
  }

  val manager = TerminalToolWindowManager.getInstance(project)
  return manager.createTerminalContent(
    manager.terminalRunner,
    TerminalOptionsProvider.instance.terminalEngine,
    null,
    tabState,
    true,
    null,
  )
}