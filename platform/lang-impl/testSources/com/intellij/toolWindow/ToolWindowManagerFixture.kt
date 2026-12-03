// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.toolWindow

import com.intellij.ide.ui.LafManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.ComponentManagerEx
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID
import com.intellij.openapi.wm.ex.ToolWindowManagerListener.ToolWindowManagerEventType
import com.intellij.openapi.wm.impl.IdeFrameImpl
import com.intellij.openapi.wm.impl.ToolWindowManagerImpl
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.replaceService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly

/**
 * Replaces the [ToolWindowManager] of the project with a new [ToolWindowManagerImpl] on a new tool window pane.
 * The manager fires no state change events.
 * The fixture disposes the manager and restores the original service after each test.
 */
@TestOnly
fun TestFixture<Project>.toolWindowManagerFixture(): TestFixture<ToolWindowManagerImpl> = testFixture { _ ->
  val project = this@toolWindowManagerFixture.init()
  withContext(Dispatchers.EDT) {
    LafManager.getInstance() // Maybe we need this in a superclass, but for now only tool window manager tests break if it's not available.
  }

  val disposable = Disposer.newDisposable("toolWindowManagerFixture")
  val manager = object : ToolWindowManagerImpl(coroutineScope = (project as ComponentManagerEx).getCoroutineScope(), project = project) {
    override fun fireStateChanged(changeType: ToolWindowManagerEventType, toolWindow: ToolWindow?) {}
  }
  project.replaceService(ToolWindowManager::class.java, manager, disposable)

  val pane = ToolWindowPane.create(IdeFrameImpl(), WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID)

  val reopeningEditorJob = Job().also { it.complete() }
  manager.doInit(pane,
                 project.messageBus.connect(disposable),
                 reopeningEditorJob,
                 taskListDeferred = null)
  initialized(manager) {
    try {
      Disposer.dispose(manager)
    }
    finally {
      Disposer.dispose(disposable)
    }
  }
}
