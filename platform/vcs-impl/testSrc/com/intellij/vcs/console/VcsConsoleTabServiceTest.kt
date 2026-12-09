// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.vcs.console

import com.intellij.execution.ui.ConsoleViewContentType
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.changes.ui.ChangesViewContentManager
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.platform.vcs.impl.shared.ui.ToolWindowLazyContent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.ui.content.ContentFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import javax.swing.JPanel

@TestApplication
internal class VcsConsoleTabServiceTest {
  private val testProject = projectFixture()
  private val otherProject = projectFixture()

  @Test
  fun `logging buffers output until the console tab is opened`(): Unit = timeoutRunBlocking {
    val project = testProject.get()
    val printer = launch {
      VcsConsoleTabServiceImpl(project, this).addMessage("git status", ConsoleViewContentType.NORMAL_OUTPUT)
    }
    try {
      withContext(Dispatchers.EDT) {
        val manager = ChangesViewContentManager.getInstance(project)
        waitUntil("The first message registers the Console tab") { manager.findContent(ChangesViewContentManager.CONSOLE) != null }
        assertTrue(consoleEditors(project).isEmpty(), "Logging created a console editor before the tab was shown")
        ToolWindowLazyContent.initLazyContent(checkNotNull(manager.findContent(ChangesViewContentManager.CONSOLE)))
        waitUntil("The console displays the buffered message") { consoleEditors(project).singleOrNull()?.document?.text == "git status\n" }
      }
    }
    finally {
      printer.cancelAndJoin()
    }
  }

  @Test
  fun `a show request creates the console editor while the tool window is hidden`(): Unit = timeoutRunBlocking {
    val project = testProject.get()
    val printer = launch {
      val service = VcsConsoleTabServiceImpl(project, this)
      service.addMessage("git status", ConsoleViewContentType.NORMAL_OUTPUT)
      service.showConsoleTabAndScrollToTheEnd()
    }
    try {
      withContext(Dispatchers.EDT) {
        waitUntil("The console displays the buffered message") { consoleEditors(project).singleOrNull()?.document?.text == "git status\n" }
      }
    }
    finally {
      printer.cancelAndJoin()
    }
  }

  /**
   * [ChangesViewContentManager] is a per-project service. A tool window with the `MultiProjectToolWindowFactory` marker, as
   * Version Control and Commit, belongs to one project only: the frame owner. The code that selects or finds a tab of such a
   * tool window must read the content manager of [ToolWindow.getProject], not of whatever project asks for the tab, see
   * [IJPL-262354](https://youtrack.jetbrains.com/issue/IJPL-262354).
   */
  @Test
  fun `getInstance of a tool window gives the content manager of the tool window's own project`(): Unit = timeoutRunBlocking {
    val ownerProject = testProject.get()
    withContext(Dispatchers.EDT) {
      val tabName = "Test Tab"
      val content = ContentFactory.getInstance().createContent(JPanel(), "Test", false).also { it.tabName = tabName }
      ChangesViewContentManager.getInstance(ownerProject).addContent(content)

      val toolWindowId = "VcsConsoleTabServiceTestToolWindow"
      val toolWindow = ToolWindowManager.getInstance(ownerProject).registerToolWindow(toolWindowId) {}
      try {
        // The tool window's own project owns its content manager.
        assertSame(ChangesViewContentManager.getInstance(ownerProject), ChangesViewContentManager.getInstance(toolWindow))

        // The manager of the tool window's own project sees the tab.
        assertSame(content, ChangesViewContentManager.getInstance(toolWindow).findContent(tabName))

        // An unrelated project's own manager never attached to this tool window, so it sees no tab.
        assertNull(ChangesViewContentManager.getInstance(otherProject.get()).findContent(tabName))
      }
      finally {
        ToolWindowManager.getInstance(ownerProject).unregisterToolWindow(toolWindowId)
      }
    }
  }

  private fun consoleEditors(project: Project): List<Editor> {
    return EditorFactory.getInstance().allEditors.filter { it.project === project && it.editorKind == EditorKind.CONSOLE }
  }
}
