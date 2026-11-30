// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.actions

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.progress.coroutineToIndicator
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.HtmlBuilder
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.openapi.vcs.FileStatus
import com.intellij.openapi.vcs.VcsDataKeys
import com.intellij.openapi.vcs.VcsException
import com.intellij.openapi.vcs.VcsNotifier
import com.intellij.openapi.vcs.changes.ChangeListManager
import com.intellij.openapi.vcs.changes.VcsDirtyScopeManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.vcsUtil.VcsUtil
import git4idea.GitUtil
import git4idea.i18n.GitBundle
import git4idea.util.GitFileUtils
import kotlinx.coroutines.launch
import org.jetbrains.annotations.Nls

internal class GitRemoveFromVcsAction : DumbAwareAction() {
  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    val project = e.project
    val files = e.getData(VcsDataKeys.VIRTUAL_FILES)?.toList()
    if (project == null || files.isNullOrEmpty()) {
      e.presentation.isEnabledAndVisible = false
      return
    }

    val changeListManager = ChangeListManager.getInstance(project)
    val repositoryManager = GitUtil.getRepositoryManager(project)
    e.presentation.isEnabledAndVisible = files.all { file ->
      val filePath = VcsUtil.getFilePath(file)
      val status = changeListManager.getStatus(filePath)
      file.isValid && repositoryManager.getRepositoryForFileQuick(filePath) != null &&
      status != FileStatus.IGNORED && (file.isDirectory || status != FileStatus.UNKNOWN)
    }
  }

  override fun actionPerformed(e: AnActionEvent) {
    val project = e.project ?: return
    val files = e.getData(VcsDataKeys.VIRTUAL_FILES)?.toList() ?: return
    if (files.isEmpty() || files.any { !it.isValid }) return

    e.coroutineScope.launch {
      withBackgroundProgress(project, GitBundle.message("action.Git.RemoveFromVcs.progress")) {
        coroutineToIndicator {
          try {
            removeFilesFromVersionControl(project, files)
          }
          catch (e: VcsException) {
            VcsNotifier.getInstance(project).notifyError(
              "git.remove.from.vcs.failed",
              GitBundle.message("action.Git.RemoveFromVcs.error.title"),
              HtmlBuilder().appendWithSeparators(HtmlChunk.br(), e.messages.map { HtmlChunk.text(it) }).toString(),
              true,
            )
          }
        }
      }
    }
  }
}

/**
 * Removes [files] from the index of each repository and keeps them on disk.
 * A failure in one repository does not stop the other repositories.
 *
 * @throws VcsException with the messages of all failed repositories.
 */
@RequiresBackgroundThread
@Throws(VcsException::class)
internal fun removeFilesFromVersionControl(project: Project, files: Collection<VirtualFile>) {
  if (files.isEmpty() || files.any { !it.isValid }) return

  val repositoryManager = GitUtil.getRepositoryManager(project)
  val errors = mutableListOf<@Nls String>()
  for ([repository, repositoryFiles] in files.groupBy { repositoryManager.getRepositoryForFileQuick(VcsUtil.getFilePath(it)) }) {
    if (repository == null) continue
    val [directories, regularFiles] = repositoryFiles.partition { it.isDirectory }
    try {
      GitFileUtils.deleteFilesFromCache(project, repository.root, repositoryFiles, recursive = directories.isNotEmpty())
    }
    catch (e: VcsException) {
      errors.addAll(e.messages)
    }
    VcsDirtyScopeManager.getInstance(project).filesDirty(regularFiles, directories)
  }
  if (errors.isNotEmpty()) throw VcsException(errors)
}