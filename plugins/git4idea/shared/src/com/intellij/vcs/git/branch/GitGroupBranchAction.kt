// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.vcs.git.branch

import com.intellij.configurationStore.saveSettingsForRemoteDevelopment
import com.intellij.dvcs.branch.GroupingKey
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.actionSystem.remoting.ActionRemoteBehaviorSpecification
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.vcs.git.branch.popup.GitBranchesPopupKeys
import git4idea.config.GitVcsSettings
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
object GitGroupBranchDataKeys {
  val MULTIPLE_REPOSITORIES: DataKey<Boolean> = DataKey.create("Vcs.Git.Multiple.Repositories")

  /**
   * The project of the branches tree of the context: the tree shows its repositories and reads its [GitVcsSettings].
   *
   * In a frame of several projects, the project of the event is the active project of the frame, while the Git Log shows
   * the tree of the host project. A tree that can differ from the project of the event sets this key, so the actions
   * of the tree work with the repositories and the settings of the tree. [getSettingsProject] reads it.
   */
  val SETTINGS_PROJECT: DataKey<Project> = DataKey.create("Vcs.Git.Branches.Settings.Project")

  @JvmStatic
  fun getSettingsProject(e: AnActionEvent): Project? = e.getData(SETTINGS_PROJECT) ?: e.project
}

internal class GitGroupBranchByDirectoryAction :
  ToggleAction(),
  ActionRemoteBehaviorSpecification.FrontendOtherwiseBackend,
  DumbAware {

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun isSelected(e: AnActionEvent): Boolean {
    val project = GitGroupBranchDataKeys.getSettingsProject(e) ?: return false
    val widgetPopup = e.getData(GitBranchesPopupKeys.POPUP)

    return widgetPopup?.groupByDirectory ?: isGroupingEnabled(
      key = GroupingKey.GROUPING_BY_DIRECTORY,
      project = project,
    )
  }

  override fun setSelected(e: AnActionEvent, state: Boolean) {
    val project = GitGroupBranchDataKeys.getSettingsProject(e) ?: return
    val widgetPopup = e.getData(GitBranchesPopupKeys.POPUP)

    saveGrouping(
      coroutineScope = e.coroutineScope,
      key = GroupingKey.GROUPING_BY_DIRECTORY,
      project = project,
      state = state,
    )
    widgetPopup?.groupByDirectory = state
  }
}

internal class GitGroupBranchByRepositoryAction :
  ToggleAction(),
  ActionRemoteBehaviorSpecification.FrontendOtherwiseBackend,
  DumbAware {

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    super.update(e)

    e.presentation.isEnabledAndVisible = e.getData(GitGroupBranchDataKeys.MULTIPLE_REPOSITORIES) ?: false
  }

  override fun isSelected(e: AnActionEvent): Boolean {
    val project = GitGroupBranchDataKeys.getSettingsProject(e) ?: return false

    return isGroupingEnabled(
      key = GroupingKey.GROUPING_BY_REPOSITORY,
      project = project,
    )
  }

  override fun setSelected(e: AnActionEvent, state: Boolean) {
    val project = GitGroupBranchDataKeys.getSettingsProject(e) ?: return

    saveGrouping(
      coroutineScope = e.coroutineScope,
      key = GroupingKey.GROUPING_BY_REPOSITORY,
      project = project,
      state = state,
    )
  }
}

private fun isGroupingEnabled(
  key: GroupingKey,
  project: Project,
): Boolean {
  val settings = GitVcsSettings.getInstance(project)
  return settings.branchSettings.isGroupingEnabled(key)
}

private fun saveGrouping(
  coroutineScope: CoroutineScope,
  key: GroupingKey,
  project: Project,
  state: Boolean,
) {
  val settings = GitVcsSettings.getInstance(project)
  settings.setBranchGroupingSettings(key, state)
  saveSettingsForRemoteDevelopment(coroutineScope, project)
}
