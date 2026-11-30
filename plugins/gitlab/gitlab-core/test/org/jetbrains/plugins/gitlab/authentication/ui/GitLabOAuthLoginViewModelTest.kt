// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.authentication.ui

import com.intellij.platform.util.coroutines.childScope
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.replaceService
import com.intellij.vcs.git.repo.GitRepositoriesHolder
import com.intellij.vcs.git.repo.GitRepositoryModel
import git4idea.GitStandardRemoteBranch
import git4idea.repo.GitRemote
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import org.jetbrains.plugins.gitlab.authentication.CustomServer
import org.jetbrains.plugins.gitlab.authentication.GitLabOAuthSettings
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
internal class GitLabOAuthLoginViewModelTest {
  private val projectFixture = projectFixture()
  private val disposableFixture = disposableFixture()

  private val project get() = projectFixture.get()

  private var repositoriesInitialized = false

  @BeforeEach
  fun setUp() {
    val remote = GitRemote("origin", listOf(REMOTE_URL), emptyList(), emptyList(), emptyList())
    val repository = mockk<GitRepositoryModel> {
      every { state.remoteBranches } returns setOf(GitStandardRemoteBranch(remote, "main"))
    }
    val repositoriesHolder = mockk<GitRepositoriesHolder> {
      every { initialized } answers { repositoriesInitialized }
      every { getAll() } returns listOf(repository)
    }
    project.replaceService(GitRepositoriesHolder::class.java, repositoriesHolder, disposableFixture.get())
    GitLabOAuthSettings.getInstance(project).customServers = listOf(CustomServer(CUSTOM_SERVER, "client-id"))
  }

  @AfterEach
  fun tearDown() {
    unmockkAll()
  }

  @Test
  fun `the server field shows the first server of a remote when the repositories are known`(): Unit = timeoutRunBlocking {
    repositoriesInitialized = true

    withViewModel { vm ->
      assertEquals(listOf(REMOTE_SERVER, CUSTOM_SERVER), vm.servers)
      assertEquals(REMOTE_SERVER, vm.serverUri.value)
    }
  }

  @Test
  fun `the list holds only the custom servers when the repositories are not known yet`(): Unit = timeoutRunBlocking {
    withViewModel { vm ->
      assertEquals(listOf(CUSTOM_SERVER), vm.servers)
      assertEquals(CUSTOM_SERVER, vm.serverUri.value)
    }
  }

  private suspend fun CoroutineScope.withViewModel(test: suspend (GitLabOAuthLoginViewModel) -> Unit) {
    val vmScope = childScope("GitLabOAuthLoginViewModelTest")
    try {
      test(GitLabOAuthLoginViewModel(project, vmScope, requiredServerPath = null) { _, _ -> true })
    }
    finally {
      vmScope.cancel()
    }
  }

  private companion object {
    const val REMOTE_URL = "https://remote.example.com/group/project.git"
    const val REMOTE_SERVER = "https://remote.example.com"
    const val CUSTOM_SERVER = "https://custom.example.com"
  }
}
