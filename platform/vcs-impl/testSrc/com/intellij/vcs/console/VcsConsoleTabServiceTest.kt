// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.vcs.console

import com.intellij.execution.ui.ConsoleViewContentType
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.changes.ui.ChangesViewContentManager
import com.intellij.platform.vcs.impl.shared.ui.ToolWindowLazyContent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
internal class VcsConsoleTabServiceTest {
  private val testProject = projectFixture()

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

  private fun consoleEditors(project: Project): List<Editor> {
    return EditorFactory.getInstance().allEditors.filter { it.project === project && it.editorKind == EditorKind.CONSOLE }
  }
}
