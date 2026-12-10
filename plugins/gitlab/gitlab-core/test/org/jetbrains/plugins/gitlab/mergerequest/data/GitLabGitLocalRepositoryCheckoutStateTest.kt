// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.data

import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import git4idea.GitLocalBranch
import git4idea.GitStandardRemoteBranch
import git4idea.remote.GitRemoteUrlCoordinates
import git4idea.repo.GitBranchTrackInfo
import git4idea.repo.GitRemote
import git4idea.repo.GitRepoInfo
import git4idea.repo.GitRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.jetbrains.plugins.gitlab.util.GitLabProjectPath
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val REMOTE_URL = "git@gitlab.com:group/repo.git"
private const val SOURCE_BRANCH = "feature"

@TestApplication
internal class GitLabGitLocalRepositoryCheckoutStateTest {
  private val projectFixture = projectFixture()

  @AfterEach
  fun tearDown() {
    unmockkAll()
  }

  @Test
  fun `a checkout during the first check reaches the checkout state`(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    val origin = GitRemote("origin", listOf(REMOTE_URL), listOf(REMOTE_URL), listOf(), listOf())
    val trackInfo = GitBranchTrackInfo(GitLocalBranch(SOURCE_BRANCH), GitStandardRemoteBranch(origin, SOURCE_BRANCH), true)
    val repositoryInfo = mockk<GitRepoInfo> {
      every { remotes } returns listOf(origin)
    }
    val vcsRoot = mockk<VirtualFile> {
      every { path } returns "/repo"
      every { isDirectory } returns true
    }
    var checkedOutBranch = "main"
    val repository = mockk<GitRepository>()
    every { repository.project } returns project
    every { repository.root } returns vcsRoot
    every { repository.info } returns repositoryInfo
    every { repository.branchTrackInfos } returns listOf(trackInfo)
    every { repository.currentBranchName } answers {
      // The first check reads the old branch, and the checkout of the source branch happens at the same time.
      val branchOfCheck = checkedOutBranch
      if (branchOfCheck != SOURCE_BRANCH) {
        checkedOutBranch = SOURCE_BRANCH
        project.messageBus.syncPublisher(GitRepository.GIT_REPO_CHANGE).repositoryChanged(repository)
      }
      branchOfCheck
    }
    val localRepository = GitLabGitLocalRepository(GitRemoteUrlCoordinates(REMOTE_URL, origin, repository))

    val details = mergeRequestDetails()
    val isCheckedOut = localRepository.changes.map { localRepository.isCheckedOut(details) }.first { it }

    assertTrue(isCheckedOut)
  }

  private fun mergeRequestDetails(): GitLabMergeRequestFullDetails {
    val project = GitLabMergeRequestFullDetails.ProjectDetails(
      path = GitLabProjectPath("group", "repo"),
      httpUrlToRepo = "https://gitlab.com/group/repo.git",
      sshUrlToRepo = REMOTE_URL
    )
    return mockk {
      every { sourceProject } returns project
      every { sourceBranch } returns SOURCE_BRANCH
    }
  }
}
