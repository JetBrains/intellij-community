// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.vfs

import com.intellij.configurationStore.StorageManagerFileWriteRequestor
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.vcs.VcsConfiguration.StandardConfirmation.ADD
import com.intellij.openapi.vcs.VcsShowConfirmationOption.Value.DO_ACTION_SILENTLY
import com.intellij.platform.testFramework.junit5.eel.params.api.EelHolder
import com.intellij.platform.testFramework.junit5.eel.params.api.TestApplicationWithEel
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.vcs.AbstractVcsTestCase
import com.intellij.vcs.test.EelsForVcs
import git4idea.GitVcs
import git4idea.test.GitSingleRepoContext
import git4idea.test.git
import git4idea.test.gitSingleRepoContextFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.params.ParameterizedClass
import kotlin.time.Duration.Companion.seconds

/**
 * [GitVFSListener] adds a file that a user action creates in the IDE. A file that the IDE creates on its own, such as a settings
 * file, is left to the processor of the externally added files.
 */
@TestApplicationWithEel(osesMayNotHaveRemoteEels = [OS.WINDOWS, OS.LINUX, OS.MAC])
@ParameterizedClass
@EelsForVcs
class GitVFSListenerAddTest(private val eelHolder: EelHolder) {
  private val fixture = gitSingleRepoContextFixture()
  private val context: GitSingleRepoContext get() = fixture.get()

  @BeforeEach
  fun setUp(): Unit = with(context) {
    AbstractVcsTestCase.setStandardConfirmation(project, GitVcs.NAME, ADD, DO_ACTION_SILENTLY)
  }

  /**
   * One command creates both files, so the listener handles them in one batch. When the file of the user action is in Git,
   * the batch is done.
   */
  @Test
  fun `a file that the ide creates on its own is not added`(): Unit = with(context) {
    WriteCommandAction.writeCommandAction(project).run<Exception> {
      projectRoot.createChildData(UserActionRequestor, "user.txt")
      projectRoot.createChildData(IdeWriteRequestor, "settings.iml")
    }

    timeoutRunBlocking {
      waitUntil("The listener adds the file of the user action", timeout = 30.seconds) { status("user.txt") == "A" }
    }
    assertEquals("??", status("settings.iml"))
  }

  private object UserActionRequestor

  private object IdeWriteRequestor : StorageManagerFileWriteRequestor

  private fun GitSingleRepoContext.status(name: String): String = git("status --porcelain $name").take(2).trim()
}
