/*
 * Copyright 2000-2016 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package git4idea.remote

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.vcs.git.branch.GitGroupBranchDataKeys
import git4idea.GitUtil.getRepositoryManager

class GitConfigureRemotesAction : DumbAwareAction() {
  override fun update(e: AnActionEvent) {
    val project = GitGroupBranchDataKeys.getSettingsProject(e)
    e.presentation.isEnabledAndVisible = project != null && !getRepositoryManager(project).repositories.isEmpty()
  }

  override fun getActionUpdateThread(): ActionUpdateThread {
    return ActionUpdateThread.BGT
  }

  override fun actionPerformed(e: AnActionEvent) {
    val project = GitGroupBranchDataKeys.getSettingsProject(e)!!
    GitConfigureRemotesDialog(project, getRepositoryManager(project).repositories).show()
  }
}
