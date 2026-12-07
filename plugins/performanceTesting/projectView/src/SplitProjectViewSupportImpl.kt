// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.performanceTesting.projectView

import com.intellij.ide.FileSelectInContext
import com.intellij.ide.impl.getProjectViewSelectInTargets
import com.intellij.ide.vfs.virtualFile
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.project.projectId
import com.intellij.platform.projectView.actions.SelectInSplitProjectView
import com.intellij.platform.projectView.pane.ProjectViewNodeModel
import com.intellij.platform.projectView.rpc.ProjectViewRpc
import com.intellij.platform.projectView.window.ProjectViewToolWindowService
import com.intellij.ui.treeStructure.TreeNodePresentationImpl
import com.intellij.util.ui.tree.TreeUtil
import com.jetbrains.performancePlugin.commands.SplitProjectViewSupport

internal class SplitProjectViewSupportImpl : SplitProjectViewSupport {
  override suspend fun findFile(project: Project, relativePath: String): VirtualFile? {
    return ProjectViewRpc.awaitConnectionAndGetInstance().findFileByRelativePath(project.projectId(), relativePath)?.virtualFile()
  }

  @Suppress("TestOnlyProblems") // this is not production code, so calling getProjectViewSelectInTargets is fine
  override suspend fun selectIn(project: Project, file: VirtualFile) {
    SelectInSplitProjectView.getInstance(project).selectInAndWait(
      context = FileSelectInContext(project, file),
      target = getProjectViewSelectInTargets(project).first(),
      requestFocus = false,
    )
  }

  @Suppress("TestOnlyProblems") // this is not production code, so calling awaitInitialization is fine
  override suspend fun awaitInitialization(project: Project) {
    ProjectViewToolWindowService.getInstance(project).awaitInitialization()
  }

  override fun isDirectoryNode(node: Any?, name: String): Boolean {
    val model = TreeUtil.getUserObject(node) as? ProjectViewNodeModel ?: return false
    val text = (model.presentation as? TreeNodePresentationImpl)?.mainText ?: return false
    return model.isDirectory() && text.endsWith(name)
  }
}
