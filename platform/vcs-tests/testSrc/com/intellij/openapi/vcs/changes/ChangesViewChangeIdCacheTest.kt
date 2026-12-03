// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.changes

import com.intellij.openapi.vcs.ChangeListsTestFixture
import com.intellij.openapi.vcs.LocalFilePath
import com.intellij.openapi.vcs.changeListsFixture
import com.intellij.openapi.vcs.runTest
import com.intellij.platform.vcs.impl.shared.commit.EditedCommitDetails
import com.intellij.platform.vcs.impl.shared.rpc.ChangeId
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.vcs.changes.ChangesViewChangeIdProvider
import com.intellij.vcs.log.impl.HashImpl
import com.intellij.vcs.log.util.VcsUserUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
internal class ChangesViewChangeIdCacheTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val fixture by changeListsFixture(projectFixture)

  private lateinit var cache: ChangesViewChangeIdProvider

  @BeforeEach
  fun setUp() {
    cache = ChangesViewChangeIdProvider.getInstance(fixture.project)
  }

  @Test
  fun `test resolve change by id`(): Unit = fixture.runTest {
    addLocalFile(name = "file1.txt", content = "content1", baseContent = "base1")
    addLocalFile(name = "file2.txt", content = "content2", baseContent = "base2")
    refreshCLM()

    val changes = getChanges()
    assertEquals(2, changes.size)

    changes.forEach {
      assertChangeIsResolved(it)
    }
  }

  @Test
  fun `test resolve change from different changelists`(): Unit = fixture.runTest {
    createChangelist("Test List")
    addLocalFile(name = "file1.txt", content = "content1", baseContent = "base1")
    val file2 = addLocalFile(name = "file2.txt", content = "content2", baseContent = "base2")
    refreshCLM()
    file2.moveAllChangesTo("Test List")

    val changes = getChanges()
    assertEquals(2, changes.size)

    changes.forEach {
      assertChangeIsResolved(it)
    }
  }

  @Test
  fun `test return null for unknown id`(): Unit = fixture.runTest {
    val change = Change(null,
                        SimpleContentRevision("text", LocalFilePath("q", false), "2"))

    val fakeChange = ChangeListChange(change, "test", "test")
    val nonExistentId = ChangeId.getId(fakeChange)
    val resolvedChange = cache.getChangeListChange(nonExistentId)
    assertNull(resolvedChange)
  }

  @Test
  fun `test changes from edited commit presentation`(): Unit = fixture.runTest {
    val file1Path = "file1.txt".toFilePath
    val file2Path = "file2.txt".toFilePath
    val change1 = Change(
      SimpleContentRevision("base1", file1Path, "rev1"),
      SimpleContentRevision("content1", file1Path, "rev2")
    )
    val change2 = Change(
      SimpleContentRevision("base2", file2Path, "rev1"),
      SimpleContentRevision("content2", file2Path, "rev2")
    )
    
    val editedCommit = EditedCommitDetails(
      currentUser = null,
      committer = VcsUserUtil.createUser("John Doe", "john@example.com"),
      author = VcsUserUtil.createUser("Jane Doe", "jane@example.com"),
      commitHash = HashImpl.build("abc123"),
      subject = "Test commit",
      fullMessage = "Test commit\n\nDetailed message",
      changes = listOf(change1, change2)
    )

    ChangesViewWorkflowManager.getInstance(project).setEditedCommit(editedCommit)

    assertChangeIsResolved(change1, changeListChange = false)
    assertChangeIsResolved(change2, changeListChange = false)
  }

  private fun assertChangeIsResolved(change: Change, changeListChange: Boolean = true) {
    val resolvedChange = if (changeListChange) {
      cache.getChangeListChange(ChangeId.getId(change))
    } else {
      cache.getEditedCommitDetailsChange(ChangeId.getId(change))
    }
    assertSame(change, resolvedChange)
  }

  // Accessing change lists populates cache
  private fun ChangeListsTestFixture.getChanges(): List<Change> =
    ChangeListManager.getInstance(project).changeLists.flatMap { it.changes }
}