// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.vcs.git.terminal

import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.fs.EelFiles
import com.intellij.platform.eel.provider.asEelPath
import com.intellij.platform.eel.provider.utils.awaitProcessResult
import com.intellij.platform.eel.provider.utils.stdoutString
import com.intellij.platform.eel.spawnProcess
import com.intellij.platform.testFramework.junit5.eel.params.api.EelHolder
import com.intellij.platform.testFramework.junit5.eel.params.api.TestApplicationWithEel
import com.intellij.terminal.completion.spec.ShellCommandResult
import com.intellij.util.execution.ParametersListUtil
import com.intellij.vcs.test.EelsForVcs
import git4idea.test.GitSingleRepoContext
import git4idea.test.branch
import git4idea.test.cd
import git4idea.test.git
import git4idea.test.gitExecutable
import git4idea.test.gitSingleRepoContextFixture
import git4idea.test.initRepo
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.block.session.ShellIntegrationFunctions.GET_DIRECTORY_FILES
import org.jetbrains.plugins.terminal.testFramework.completion.ShellCompletionTestFixture
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.params.ParameterizedClass
import java.nio.file.Path

@TestApplicationWithEel(osesMayNotHaveRemoteEels = [OS.WINDOWS, OS.LINUX, OS.MAC])
@ParameterizedClass
@EelsForVcs
internal class GitShellCommandOverrideSpecEelTest(private val eelHolder: EelHolder) {
  private val contextFixture = gitSingleRepoContextFixture()
  private val context: GitSingleRepoContext get() = contextFixture.get()

  @Test
  fun `test completions from registered Git repository on Eel`(): Unit = with(context) {
    repo.branch("feature/eel")
    repo.branch("bugfix/123")
    git("remote add upstream https://example.com/repo.git")
    repo.update()
    EelFiles.writeString(projectNioRoot.resolve("alpha.txt"), "alpha")
    EelFiles.writeString(projectNioRoot.resolve("beta.txt"), "beta")

    val completionFixture = ShellCompletionTestFixture.builder(project)
      .setCurrentDirectory(projectNioRoot.asEelPath().toString())
      .build()

    runBlocking {
      val switchCompletions = completionFixture.getCompletions("git switch ")
      assertThat(switchCompletions.map { it.name }).contains("master", "feature/eel", "bugfix/123")

      val currentBranchPriority = switchCompletions.first { it.name == "master" }.priority
      val otherBranchPriority = switchCompletions.first { it.name == "feature/eel" }.priority
      assertThat(currentBranchPriority).isGreaterThan(otherBranchPriority)

      val fetchCompletions = completionFixture.getCompletions("git fetch ")
      assertThat(fetchCompletions.map { it.name }).contains("upstream")

      val checkoutCompletionNames = completionFixture.getCompletions("git checkout ").map { it.name }
      assertThat(checkoutCompletionNames).contains("feature/eel")
      if (!(OS.WINDOWS.isCurrentOs && eelHolder.eel.platform.osFamily == EelOsFamily.Posix)) {
        assertThat(checkoutCompletionNames).contains("alpha.txt", "beta.txt")
      }
    }
  }

  @Test
  fun `test completions via git CLI execution for unregistered repository on Eel`(): Unit = with(context) {
    val unregisteredRepo = testNioRoot.resolve("unregistered")
    initRepo(project, unregisteredRepo, makeInitialCommit = true)
    cd(unregisteredRepo)
    git(project, "branch cli-branch")
    git(project, "remote add cli-remote https://example.com/cli.git")
    git(project, "config alias.co checkout")

    val completionFixture = ShellCompletionTestFixture.builder(project)
      .setCurrentDirectory(unregisteredRepo.asEelPath().toString())
      .mockShellCommandResults { command ->
        if (command.startsWith(GET_DIRECTORY_FILES.functionName)) {
          ShellCommandResult.create("", exitCode = 0)
        }
        else {
          runShellCommandOnEel(unregisteredRepo, command)
        }
      }
      .build()

    runBlocking {
      val switchCompletions = completionFixture.getCompletions("git switch ")
      assertThat(switchCompletions.map { it.name }).contains("master", "cli-branch")

      val fetchCompletions = completionFixture.getCompletions("git fetch ")
      assertThat(fetchCompletions.map { it.name }).contains("cli-remote")

      val aliasCompletions = completionFixture.getCompletions("git co ")
      assertThat(aliasCompletions.map { it.name }).contains("master", "cli-branch")
    }
  }

  private suspend fun runShellCommandOnEel(workDir: Path, command: String): ShellCommandResult {
    val commandList = ParametersListUtil.parse(command)
    val commandName = commandList.firstOrNull() ?: return ShellCommandResult.create("", exitCode = 0)
    val executable = if (commandName == "git") {
      Path.of(gitExecutable(eelHolder.eel)).asEelPath().toString()
    }
    else {
      commandName
    }
    val process = eelHolder.eel.exec
      .spawnProcess(executable)
      .args(commandList.drop(1))
      .workingDirectory(workDir.asEelPath())
      .eelIt()
    val result = process.awaitProcessResult()
    return ShellCommandResult.create(result.stdoutString, result.exitCode)
  }
}
