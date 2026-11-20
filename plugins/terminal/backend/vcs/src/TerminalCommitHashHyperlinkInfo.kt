// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.backend.vcs

import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.FilePath
import com.intellij.vcs.log.impl.VcsCommitHashNavigator
import org.jetbrains.plugins.terminal.hyperlinks.TerminalAsyncHyperlinkInfo

/** Shows the commit of [hash] in the VCS Log, see [VcsCommitHashNavigator.showCommit]. */
internal class TerminalCommitHashHyperlinkInfo(
  private val hash: String,
  private val workingDirectory: FilePath?,
) : TerminalAsyncHyperlinkInfo {
  override suspend fun navigate(project: Project, mouseEvent: EditorMouseEvent?) {
    project.serviceAsync<VcsCommitHashNavigator>().showCommit(hash, workingDirectory)
  }

  override fun navigate(project: Project) {
    VcsCommitHashNavigator.getInstance(project).showCommit(hash, workingDirectory)
  }
}
