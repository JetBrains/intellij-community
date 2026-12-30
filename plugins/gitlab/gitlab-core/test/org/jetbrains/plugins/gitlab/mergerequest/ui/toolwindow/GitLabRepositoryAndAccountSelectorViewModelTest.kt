// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.ui.toolwindow

import com.intellij.collaboration.async.childScope
import com.intellij.openapi.project.Project
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import org.jetbrains.plugins.gitlab.GitLabRepositoriesManager
import org.jetbrains.plugins.gitlab.api.GitLabProjectCoordinates
import org.jetbrains.plugins.gitlab.api.GitLabServerPath
import org.jetbrains.plugins.gitlab.authentication.GitLabCredentials
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabAccount
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabAccountManager
import org.jetbrains.plugins.gitlab.mergerequest.ui.toolwindow.model.GitLabRepositoryAndAccountSelectorViewModel
import org.jetbrains.plugins.gitlab.util.GitLabProjectPath
import org.jetbrains.plugins.gitlab.util.GitLabRemoteMapping
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
internal class GitLabRepositoryAndAccountSelectorViewModelTest {

  private val projectManager = mockk<GitLabRepositoriesManager>()
  private val accountManager = mockk<GitLabAccountManager>()
  private val project = mockk<Project>()

  @Test
  fun `single mapping and account initial selection`() = timeoutRunBlocking {
    val projectMapping = createProjectMapping()
    every { projectManager.knownRepositoriesState } returns MutableStateFlow(setOf(projectMapping))

    val account = GitLabAccount(name = "test", server = GitLabServerPath.DEFAULT_SERVER)
    every { accountManager.accountsState } returns MutableStateFlow(setOf(account))
    every { accountManager.getCredentialsFlow(any()) } returns MutableStateFlow(GitLabCredentials.Token(""))
    coEvery { accountManager.findCredentials(any()) } returns GitLabCredentials.Token("")
    every { accountManager.canPersistCredentials } returns MutableStateFlow(true)

    val scope = childScope(this::class)
    val vm = GitLabRepositoryAndAccountSelectorViewModel(project, scope, projectManager, accountManager, null) { _, _ -> mockk() }

    vm.submitAvailableState.awaitValue(true)
    assertEquals(projectMapping, vm.repoSelectionState.value)
    assertEquals(account, vm.accountSelectionState.value)
    vm.missingCredentialsState.awaitValue(false)
    vm.isLoginAvailable.awaitValue(false)

    scope.cancel()
  }

  @Test
  fun `multiple accounts initial selection falls back to the first account by name`() = timeoutRunBlocking {
    val projectMapping = createProjectMapping()
    every { projectManager.knownRepositoriesState } returns MutableStateFlow(setOf(projectMapping))

    val account = GitLabAccount(name = "test", server = GitLabServerPath.DEFAULT_SERVER)
    val secondAccount = GitLabAccount(name = "secondAccount", server = GitLabServerPath.DEFAULT_SERVER)
    mockAccounts(MutableStateFlow(setOf(account, secondAccount)))

    val scope = childScope(this::class)
    val vm = GitLabRepositoryAndAccountSelectorViewModel(project, scope, projectManager, accountManager, null) { _, _ -> mockk() }

    vm.submitAvailableState.awaitValue(true)
    assertEquals(projectMapping, vm.repoSelectionState.value)
    assertEquals(secondAccount, vm.accountSelectionState.value)
    assertEquals(false, vm.isLoginAvailable.value)

    vm.selectAccount(account)

    vm.submitAvailableState.awaitValue(true)
    assertEquals(projectMapping, vm.repoSelectionState.value)
    assertEquals(account, vm.accountSelectionState.value)

    scope.cancel()
  }

  @Test
  fun `selected account is shown when the accounts get it`() = timeoutRunBlocking {
    val projectMapping = createProjectMapping()
    every { projectManager.knownRepositoriesState } returns MutableStateFlow(setOf(projectMapping))

    val account = GitLabAccount(name = "test", server = GitLabServerPath.DEFAULT_SERVER)
    val newAccount = GitLabAccount(name = "newAccount", server = GitLabServerPath.DEFAULT_SERVER)
    val accounts = MutableStateFlow(setOf(account))
    mockAccounts(accounts)

    val scope = childScope(this::class)
    val vm = GitLabRepositoryAndAccountSelectorViewModel(project, scope, projectManager, accountManager, null) { _, _ -> mockk() }

    vm.selectAccount(newAccount)
    assertEquals(account, vm.accountSelectionState.value)

    accounts.value = setOf(account, newAccount)
    assertEquals(newAccount, vm.accountSelectionState.value)
    vm.submitAvailableState.awaitValue(true)

    scope.cancel()
  }

  private fun createProjectMapping(): GitLabRemoteMapping =
    TestProjectMapping(GitLabProjectCoordinates(GitLabServerPath.DEFAULT_SERVER, GitLabProjectPath("owner", "project")))

  private fun mockAccounts(accounts: StateFlow<Set<GitLabAccount>>) {
    every { accountManager.accountsState } returns accounts
    every { accountManager.getCredentialsFlow(any()) } returns MutableStateFlow(GitLabCredentials.Token(""))
    coEvery { accountManager.findCredentials(any()) } returns GitLabCredentials.Token("")
    every { accountManager.canPersistCredentials } returns MutableStateFlow(true)
  }

  /**
   * Waits until the state has the [expected] value.
   */
  private suspend fun <T> StateFlow<T>.awaitValue(expected: T) {
    first { it == expected }
  }
}

/**
 * Overrides [repository] in a class, because the view model reads it through the supertype `HostedGitRemoteMapping`.
 * A MockK stub of the narrowed property does not answer that call.
 */
private class TestProjectMapping(
  override val repository: GitLabProjectCoordinates,
) : GitLabRemoteMapping by mockk()
