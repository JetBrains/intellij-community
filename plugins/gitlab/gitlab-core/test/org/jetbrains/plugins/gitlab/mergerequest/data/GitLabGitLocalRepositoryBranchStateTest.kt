// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.data

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.vcs.log.Hash
import com.intellij.vcs.log.impl.HashImpl
import git4idea.GitLocalBranch
import git4idea.GitRemoteBranch
import git4idea.GitStandardRemoteBranch
import git4idea.remote.GitRemoteUrlCoordinates
import git4idea.repo.GitBranchTrackInfo
import git4idea.repo.GitRemote
import git4idea.repo.GitRepoInfo
import git4idea.repo.GitRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import org.jetbrains.plugins.gitlab.api.dto.GitLabDiffRefs
import org.jetbrains.plugins.gitlab.util.GitLabProjectPath
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

private const val REMOTE_URL = "git@gitlab.com:group/repo.git"
private const val SOURCE_BRANCH = "feature"
private const val OLD_HEAD = "1111111111111111111111111111111111111111"
private const val NEW_HEAD = "2222222222222222222222222222222222222222"
private const val BASE_HEAD = "3333333333333333333333333333333333333333"

@TestApplication
internal class GitLabGitLocalRepositoryBranchStateTest {
  private val projectFixture = projectFixture()

  private val origin = GitRemote("origin", listOf(REMOTE_URL), listOf(REMOTE_URL), listOf(), listOf())
  private val sourceRemoteBranch = GitStandardRemoteBranch(origin, SOURCE_BRANCH)
  private val baseRemoteBranch = GitStandardRemoteBranch(origin, "main")
  private val localBranch = GitLocalBranch(SOURCE_BRANCH)

  @AfterEach
  fun tearDown() {
    unmockkAll()
  }

  @Test
  fun `isInSync reads the known head after the change of a fetch that moves the source branch`(): Unit = timeoutRunBlocking {
    val repository = TestRepository(projectFixture.get(), repositoryInfo(remoteHashes = mapOf(sourceRemoteBranch to hash(OLD_HEAD))))
    val localRepository = repository.createLocalRepository()
    val details = mergeRequestDetails()

    expectValues(localRepository, { isInSync(details) }, false, true) {
      repository.change(repositoryInfo(remoteHashes = mapOf(sourceRemoteBranch to hash(NEW_HEAD))))
    }
  }

  @Test
  fun `findBranchHashes reads the new head after the change of a commit that moves the head branch`(): Unit = timeoutRunBlocking {
    val repository = TestRepository(projectFixture.get(), repositoryInfo(
      localHashes = mapOf(localBranch to hash(OLD_HEAD)),
      remoteHashes = mapOf(baseRemoteBranch to hash(BASE_HEAD)),
    ))
    val localRepository = repository.createLocalRepository()

    expectValues(
      localRepository,
      { findBranchHashes(localBranch, baseRemoteBranch) },
      GitLabLocalRepository.BranchHashes(hash(OLD_HEAD), hash(BASE_HEAD)),
      GitLabLocalRepository.BranchHashes(hash(NEW_HEAD), hash(BASE_HEAD)),
    ) {
      repository.change(repositoryInfo(
        localHashes = mapOf(localBranch to hash(NEW_HEAD)),
        remoteHashes = mapOf(baseRemoteBranch to hash(BASE_HEAD)),
      ))
    }
  }

  @Test
  fun `findPushTarget is in sync after the change of a push that moves the tracked branch to the local head`(): Unit = timeoutRunBlocking {
    val repository = TestRepository(projectFixture.get(), repositoryInfo(
      localHashes = mapOf(localBranch to hash(NEW_HEAD)),
      remoteHashes = mapOf(sourceRemoteBranch to hash(OLD_HEAD)),
    ))
    repository.trackBranch(GitBranchTrackInfo(localBranch, sourceRemoteBranch, /* merge = */ true))
    val localRepository = repository.createLocalRepository()

    expectValues(
      localRepository,
      { findPushTarget(localBranch) },
      GitLabLocalRepository.PushTarget(sourceRemoteBranch, isInSync = false),
      GitLabLocalRepository.PushTarget(sourceRemoteBranch, isInSync = true),
    ) {
      repository.change(repositoryInfo(
        localHashes = mapOf(localBranch to hash(NEW_HEAD)),
        remoteHashes = mapOf(sourceRemoteBranch to hash(NEW_HEAD)),
      ))
    }
  }

  /**
   * Runs [query] on each emission of [GitLabLocalRepository.changes] of [localRepository].
   * Checks that the first result is [first], runs [change], and checks that the next result is [second].
   */
  private suspend fun <T> CoroutineScope.expectValues(
    localRepository: GitLabLocalRepository,
    query: suspend GitLabLocalRepository.() -> T,
    first: T,
    second: T,
    change: () -> Unit,
  ) {
    val values = Channel<T>(Channel.UNLIMITED)
    val collection = launch {
      localRepository.changes.collect { values.send(localRepository.query()) }
    }
    assertEquals(first, values.receive())
    change()
    assertEquals(second, values.receive())
    collection.cancel()
  }

  private fun repositoryInfo(
    localHashes: Map<GitLocalBranch, Hash> = emptyMap(),
    remoteHashes: Map<GitRemoteBranch, Hash> = emptyMap(),
  ): GitRepoInfo = mockk {
    every { remotes } returns listOf(origin)
    every { localBranchesWithHashes } returns localHashes
    every { remoteBranchesWithHashes } returns remoteHashes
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
      every { diffRefs } returns GitLabDiffRefs(BASE_HEAD, NEW_HEAD, BASE_HEAD)
    }
  }

  private fun hash(value: String): Hash = HashImpl.build(value)

  /**
   * A mock of a git repository whose info changes on [change], with the event that the real repository sends.
   */
  private inner class TestRepository(private val project: Project, initialInfo: GitRepoInfo) {
    private var info: GitRepoInfo = initialInfo
    private val repository = mockk<GitRepository>()

    init {
      val vcsRoot = mockk<VirtualFile> {
        every { path } returns "/repo"
        every { isDirectory } returns true
      }
      every { repository.project } returns project
      every { repository.root } returns vcsRoot
      every { repository.info } answers { info }
      every { repository.getBranchTrackInfo(any()) } returns null
    }

    /**
     * Makes [trackInfo] the upstream of its local branch.
     */
    fun trackBranch(trackInfo: GitBranchTrackInfo) {
      every { repository.getBranchTrackInfo(trackInfo.localBranch.name) } returns trackInfo
    }

    fun createLocalRepository(): GitLabLocalRepository =
      GitLabGitLocalRepository(GitRemoteUrlCoordinates(REMOTE_URL, origin, repository))

    fun change(newInfo: GitRepoInfo) {
      info = newInfo
      project.messageBus.syncPublisher(GitRepository.GIT_REPO_CHANGE).repositoryChanged(repository)
    }
  }
}
