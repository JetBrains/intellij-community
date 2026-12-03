// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.history.integration

import com.intellij.history.LocalHistory
import com.intellij.history.integration.IntegrationFixture.Companion.createChildData
import com.intellij.history.integration.IntegrationFixture.Companion.rename
import com.intellij.history.integration.integrationFixture
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class ProcessContentsTest {
  private val fixture by integrationFixture()

  @Test
  fun testContentChange() {
    val file = createChildData(fixture.root, "file.txt")

    val contents = listOf("content1", "content2", "content3")
    for (c in contents) {
      fixture.setContent(file, c)
    }

    fixture.setContent(file, "currentContent")

    val actualContents = collectLocalHistoryContents(file)

    assertEquals(contents.asReversed() + listOf(""), actualContents)
  }

  @Test
  fun testTwoFileContentChange() {
    val file1 = createChildData(fixture.root, "file1.txt")
    val file2 = createChildData(fixture.root, "file2.txt")

    val contents1 = listOf("123", "4567", "891011")
    val contents2 = listOf("abc", "def", "ghijk")

    for (i in contents1.indices) {
      fixture.setContent(file1, contents1[i])
      fixture.setContent(file2, contents2[i])
    }

    fixture.setContent(file1, "currentContent1")
    fixture.setContent(file2, "currentContent2")

    val actualContents1 = collectLocalHistoryContents(file1)
    val actualContents2 = collectLocalHistoryContents(file2)

    assertEquals(contents1.asReversed() + listOf(""), actualContents1)
    assertEquals(contents2.asReversed() + listOf(""), actualContents2)
  }

  @Test
  fun testManyChangesInTheSameChangeSet() {
    val file = createChildData(fixture.root, "file.txt")

    val action = LocalHistory.getInstance().startAction("action")

    val contents = listOf("content1", "content2", "content3")
    for (c in contents) {
      fixture.setContent(file, c)
    }

    action.finish()

    fixture.setContent(file, "currentContent")

    val actualContents = collectLocalHistoryContents(file)

    assertEquals(listOf(contents.last(), ""), actualContents)
  }

  @Test
  fun testRename() {
    val file = createChildData(fixture.root, "file.txt")
    val initialContent = "initialContent"
    fixture.setContent(file, initialContent)

    rename(file, "file1.txt")

    val intermediateContent = "intermediateContent"
    fixture.setContent(file, intermediateContent)
    fixture.setContent(file, "currentContent")

    val actualContents = collectLocalHistoryContents(file)
    assertEquals(listOf(intermediateContent, initialContent, initialContent, ""), actualContents)
  }

  private fun collectLocalHistoryContents(file: VirtualFile): List<String> {
    return fixture.getContentFor(file, fixture.getChangesFor(file).mapTo(mutableSetOf()) { it.id })
  }
}