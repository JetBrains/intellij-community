// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.snippets

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.registerOrReplaceServiceInstance
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabAccount
import org.jetbrains.plugins.gitlab.authentication.accounts.GitLabAccountManager
import org.jetbrains.plugins.gitlab.testutil.getGitLabTestDataPath
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.io.path.absolutePathString

@TestApplication
class GitLabSnippetServiceTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  @TestDisposable
  lateinit var disposable: Disposable

  private val project get() = projectFixture.get()

  private val service by lazy { project.service<GitLabSnippetService>() }

  private val testDataPath: String by lazy {
    val path = getGitLabTestDataPath("community/plugins/gitlab/gitlab-core/testResources")?.absolutePathString()
    requireNotNull(path)
    path
  }

  private fun createMockAccount(): GitLabAccount {
    return mockk<GitLabAccount> {
      every { id } returns "550"
      every { name } returns "user"
    }
  }

  private fun setAccountManager(accounts: Set<GitLabAccount>) {
    val accountManager = mockk<GitLabAccountManager> {
      every { accountsState } returns MutableStateFlow(accounts)
    }

    val application = ApplicationManager.getApplication()
    application.registerOrReplaceServiceInstance(GitLabAccountManager::class.java, accountManager, disposable)
  }

  @Test
  fun `test - canOpenDialog checks for nested files`() {
    val fileManager = VirtualFileManager.getInstance()
    val vf = fileManager.findFileByNioPath(Path.of(testDataPath, "snippets/1-nested-files"))

    setAccountManager(setOf(createMockAccount()))

    assertTrue(service.canCreateSnippet(null, vf, null))
  }

  @Test
  fun `test - canOpenDialog is false for empty files`() {
    val fileManager = VirtualFileManager.getInstance()
    val file = fileManager.findFileByNioPath(Path.of(testDataPath, "snippets/2-empty-file/empty.txt"))

    setAccountManager(setOf(createMockAccount()))

    val document = mockk<Document> {
      every { text } returns ""
      every { textLength } returns 0
    }

    val editor = mockk<Editor> {
      every { virtualFile } returns file
      every { this@mockk.document } returns document
    }

    assertFalse(service.canCreateSnippet(editor, null, null))
  }

  @Test
  fun `test - canOpenDialog prefers editor over selected files`() {
    val fileManager = VirtualFileManager.getInstance()
    val emptyFile = fileManager.findFileByNioPath(Path.of(testDataPath, "snippets/2-empty-file/empty.txt"))
    val nonEmptyFile = fileManager.findFileByNioPath(Path.of(testDataPath, "snippets/1-nested-files/example.txt"))

    setAccountManager(setOf(createMockAccount()))

    val document = mockk<Document> {
      every { text } returns ""
      every { textLength } returns 0
    }

    val editor = mockk<Editor> {
      every { virtualFile } returns emptyFile
      every { this@mockk.document } returns document
    }

    assertFalse(service.canCreateSnippet(editor, nonEmptyFile, null))
  }

  @Test
  fun `test - canOpenDialog is true for directory with empty file`() {
    val fileManager = VirtualFileManager.getInstance()

    setAccountManager(setOf(createMockAccount()))

    val vf = fileManager.findFileByNioPath(Path.of(testDataPath, "snippets/2-empty-file"))

    assertTrue(service.canCreateSnippet(null, vf, null))
  }
}