// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.repo

import com.intellij.ide.GeneralSettings
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowId
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.ex.ToolWindowManagerListener
import com.intellij.openapi.wm.ex.ToolWindowManagerListener.ToolWindowManagerEventType

/**
 * Refreshes the `.git` directories of all Git repositories in the VFS when the Commit or the Version Control tool window gets focus.
 * [GitRepositoryUpdater] then reads the changes from the VFS events.
 */
internal class GitToolWindowActivationListener(private val project: Project) : ToolWindowManagerListener {
  override fun stateChanged(toolWindowManager: ToolWindowManager, toolWindow: ToolWindow, changeType: ToolWindowManagerEventType) {
    if (changeType != ToolWindowManagerEventType.ActivateToolWindow) return
    if (toolWindow.id != ToolWindowId.COMMIT && toolWindow.id != ToolWindowId.VCS) return
    if (!Registry.`is`("git.refresh.on.toolwindow.activation")) return
    if (!GeneralSettings.getInstance().isSyncOnFrameActivation) return

    for (repository in GitRepositoryManager.getInstance(project).repositories) {
      repository.repositoryFiles.refresh()
    }
  }
}
