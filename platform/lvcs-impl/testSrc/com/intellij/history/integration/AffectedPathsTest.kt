// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.history.integration

import com.intellij.history.LocalHistory
import com.intellij.history.core.ChangeAndPathProcessor
import com.intellij.history.core.collectChanges
import com.intellij.history.integration.IntegrationFixture.Companion.createChildData
import com.intellij.history.integration.IntegrationFixture.Companion.rename
import com.intellij.history.integration.integrationFixture
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class AffectedPathsTest {
  private val fixture by integrationFixture()

  private val facade get() = LocalHistoryImpl.getInstanceImpl().facade!!

  @Test
  fun testSimpleFile() {
    val file = fixture.createFile("file.txt", "old")

    fixture.setContent(file, "new")
    fixture.setContent(file, "even newer")

    assertEquals(setOf(fixture.gateway.getPathOrUrl(file)), getPaths(file))
  }

  @Test
  fun testRenamedFile() {
    val file = fixture.createFile("file.txt", "old")
    val oldPath = fixture.gateway.getPathOrUrl(file)

    rename(file, "newFile.txt")

    fixture.setContent(file, "current")

    assertEquals(setOf(fixture.gateway.getPathOrUrl(file), oldPath), getPaths(file))
  }

  @Test
  fun testDirectory() {
    val directory = fixture.createDirectory("test")
    createChildData(directory, "file.txt")

    assertEquals(setOf(fixture.gateway.getPathOrUrl(directory)), getPaths(directory))
  }

  @Test
  fun testRenameDirectory() {
    val directory = fixture.createDirectory("test")
    val file = createChildData(directory, "file.txt")

    val oldDirectoryPath = fixture.gateway.getPathOrUrl(directory)
    val oldFilePath = fixture.gateway.getPathOrUrl(file)

    rename(directory, "newName")

    assertEquals(setOf(fixture.gateway.getPathOrUrl(directory), oldDirectoryPath), getPaths(directory))
    assertEquals(setOf(fixture.gateway.getPathOrUrl(file), oldFilePath), getPaths(file))
  }

  @Test
  fun testManyRenamesInTheSameChangeSet() {
    val file = fixture.createFile("file.txt", "content0")
    val paths = mutableSetOf(fixture.gateway.getPathOrUrl(file))

    val action = LocalHistory.getInstance().startAction("action")

    val names = listOf("file1.txt", "file2.txt", "file3.txt", "file4.txt")
    for (name in names) {
      rename(file, name)
      paths.add(fixture.gateway.getPathOrUrl(file))
    }

    action.finish()

    assertEquals(paths, getPaths(file))
  }

  private fun getPaths(file: VirtualFile): Set<String> {
    val paths = mutableSetOf<String>()
    facade.collectChanges(fixture.gateway.getPathOrUrl(file), ChangeAndPathProcessor(fixture.project.locationHash, null, paths::add) {})
    return paths
  }
}