// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.ui.toolwindow.model

import com.intellij.collaboration.async.launchNow
import com.intellij.collaboration.ui.toolwindow.ReviewToolwindowProjectViewModel
import com.intellij.collaboration.ui.toolwindow.ReviewToolwindowTabs
import com.intellij.collaboration.ui.toolwindow.ReviewToolwindowTabsStateHolder
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.project.Project
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.Nls
import org.jetbrains.plugins.gitlab.GitLabProjectsManager
import org.jetbrains.plugins.gitlab.GitLabRepositoriesManager
import org.jetbrains.plugins.gitlab.api.GitLabProjectConnection
import org.jetbrains.plugins.gitlab.api.GitLabProjectConnectionManager
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabAccountManager
import org.jetbrains.plugins.gitlab.mergerequest.ui.GitLabConnectedProjectViewModelBase
import org.jetbrains.plugins.gitlab.mergerequest.ui.toolwindow.GitLabReviewTab
import org.jetbrains.plugins.gitlab.util.GitLabProjectMapping
import org.jetbrains.plugins.gitlab.util.GitLabStatistics

internal class GitLabToolWindowConnectedProjectViewModel(
  parentCs: CoroutineScope,
  private val project: Project,
  accountManager: GitLabAccountManager,
  projectsManager: GitLabRepositoriesManager,
  private val connection: GitLabProjectConnection,
  private val activate: () -> Unit,
) : ReviewToolwindowProjectViewModel<GitLabReviewTab, GitLabReviewTabViewModel>,
    GitLabConnectedProjectViewModelBase(parentCs, project, connection, accountManager, projectsManager) {

  override val projectName: @Nls String = connection.repo.repository.projectPath.name

  private val tabsHelper = ReviewToolwindowTabsStateHolder<GitLabReviewTab, GitLabReviewTabViewModel>()
  override val tabs: StateFlow<ReviewToolwindowTabs<GitLabReviewTab, GitLabReviewTabViewModel>> = tabsHelper.tabs.asStateFlow()

  private fun showTab(tab: GitLabReviewTab, place: GitLabStatistics.ToolWindowOpenTabActionPlace) {
    when (tab) {
      is GitLabReviewTab.ReviewSelected -> tabsHelper.showTab(tab, {
        GitLabStatistics.logTwTabOpened(project, tab.toStatistics(), place)
        createDetailsVm(it)
      })
      GitLabReviewTab.NewMergeRequest -> {
        val projectMapping = findProjectMapping()
        if (projectMapping == null) {
          closeConnection()
          return
        }
        tabsHelper.showTab(tab, {
          GitLabStatistics.logTwTabOpened(project, tab.toStatistics(), place)
          createCreationVm(projectMapping)
        })
      }
    }
  }

  private fun createDetailsVm(tab: GitLabReviewTab.ReviewSelected): GitLabReviewTabViewModel =
    GitLabReviewTabViewModel.Details(cs, tab.mrIid, getDetailsViewModel(tab.mrIid))

  private fun createCreationVm(projectMapping: GitLabProjectMapping): GitLabReviewTabViewModel =
    GitLabReviewTabViewModel.CreateMergeRequest(
      project, cs, connection.projectData, projectMapping, avatarIconProvider,
      openReviewTabAction = { mrIid ->
        tabsHelper.showTabInstead(GitLabReviewTab.NewMergeRequest, GitLabReviewTab.ReviewSelected(mrIid), {
          GitLabStatistics.logTwTabOpened(project, GitLabReviewTab.NewMergeRequest.toStatistics(),
                                          GitLabStatistics.ToolWindowOpenTabActionPlace.CREATION)
          createDetailsVm(it)
        })
      },
      onReviewCreated = {
        cs.launchNow {
          mergeRequestCreatedSignal.emit(Unit)
        }
      }
    )

  private fun findProjectMapping(): GitLabProjectMapping? {
    val connectionMapping = connection.repo
    return project.service<GitLabProjectsManager>().knownRepositoriesState.value
      .find {
        it.remoteUrl.url == connectionMapping.remoteUrl.url &&
        it.remoteUrl.remote == connectionMapping.remoteUrl.remote &&
        it.repositoryId == connectionMapping.repositoryId
      }
      ?.copy(repository = connection.projectData.projectCoordinates)
  }

  private fun closeConnection() {
    cs.launch {
      project.serviceAsync<GitLabProjectConnectionManager>().closeConnection()
    }
  }

  override fun selectTab(tab: GitLabReviewTab?) = tabsHelper.select(tab)
  override fun closeTab(tab: GitLabReviewTab) = tabsHelper.close(tab)

  override fun openMergeRequestDetails(mrIid: String?, place: GitLabStatistics.ToolWindowOpenTabActionPlace, focus: Boolean) {
    val tab = if (mrIid == null) GitLabReviewTab.NewMergeRequest else GitLabReviewTab.ReviewSelected(mrIid)
    showTab(tab, place)
    if (focus) {
      activate()
    }
  }

  @RequiresEdt
  override fun openMergeRequestTimeline(mrIid: String, focus: Boolean) {
    cs.launch(ModalityState.current().asContextElement()) {
      filesController.openTimeline(mrIid, focus)
    }
  }

  @RequiresEdt
  override fun openMergeRequestDiff(mrIid: String, focus: Boolean) {
    cs.launch(ModalityState.current().asContextElement()) {
      filesController.openDiff(mrIid, focus)
    }
  }

  override fun viewMergeRequestList() {
    selectTab(null)
  }

  override fun closeNewMergeRequestDetails() {
    closeTab(GitLabReviewTab.NewMergeRequest)
  }

  init {
    cs.launchNow {
      try {
        awaitCancellation()
      }
      finally {
        withContext(NonCancellable + ModalityState.any().asContextElement()) {
          filesController.closeAllFiles()
        }
      }
    }
  }

  companion object {
    private fun GitLabReviewTab.toStatistics(): GitLabStatistics.ToolWindowTabType {
      return when (this) {
        GitLabReviewTab.NewMergeRequest -> GitLabStatistics.ToolWindowTabType.CREATION
        is GitLabReviewTab.ReviewSelected -> GitLabStatistics.ToolWindowTabType.DETAILS
      }
    }
  }
}