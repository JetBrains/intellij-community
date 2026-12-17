// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.ui.branch.dashboard

import com.intellij.ide.projectView.impl.ProjectViewListener
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project

/**
 * Tells whether the Workspace tree of the project has restored its expanded rows, see [ProjectViewListener.initCompleted].
 * The branches tree takes the expanded project rows of the Workspace tree only until then, see [FilteringBranchesTree].
 *
 * The branches tree can appear after the Project View restored its state, and then it hears no event. So the listener
 * [BranchesWorkspaceTreeRestoreListener], which the platform creates for the event, keeps the answer here.
 */
@Service(Service.Level.PROJECT)
internal class BranchesWorkspaceTreeRestore {
  @Volatile
  var isRestored: Boolean = false
    private set

  internal fun markRestored() {
    isRestored = true
  }

  companion object {
    fun getInstance(project: Project): BranchesWorkspaceTreeRestore = project.service()
  }
}

/** Keeps that the Project View restored its state, see [BranchesWorkspaceTreeRestore]. */
internal class BranchesWorkspaceTreeRestoreListener(private val project: Project) : ProjectViewListener {
  override fun initCompleted() {
    BranchesWorkspaceTreeRestore.getInstance(project).markRestored()
  }
}
