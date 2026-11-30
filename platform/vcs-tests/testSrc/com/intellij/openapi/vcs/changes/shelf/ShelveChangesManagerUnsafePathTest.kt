// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.changes.shelf

import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.io.createDirectories
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText

/**
 * The shelf XML is in the project directory, so a repository can name any path in it.
 * The cleanup of the deleted shelves must delete only files in the shelf directory.
 */
@TestApplication
class ShelveChangesManagerUnsafePathTest {
  @TempDir
  lateinit var tempDir: Path

  private lateinit var projectFile: Path
  private lateinit var shelfDir: Path
  private lateinit var outsideDir: Path
  private var project: Project? = null

  @BeforeEach
  fun setUp() {
    val baseDir = tempDir.resolve("project").createDirectories()
    projectFile = baseDir.resolve("p.ipr")
    shelfDir = baseDir.resolve(".shelf").createDirectories()
    outsideDir = tempDir.resolve("outside").createDirectories()
  }

  @AfterEach
  fun closeProject() {
    project?.let { if (!it.isDisposed) PlatformTestUtil.forceCloseProjectWithoutSaving(it) }
  }

  @Test
  fun `cleanup of a deleted list does not delete files outside the shelf`() {
    val patch = createFile(outsideDir.resolve("patch.txt"))
    val binary = createFile(outsideDir.resolve("binary.txt"))
    writeChangeList("probe", """deleted="true"""", patch, binary)

    openProjectAndLoadShelf()

    assertThat(patch).exists()
    assertThat(binary).exists()
  }

  @Test
  fun `cleanup of a recycled list marked to delete does not delete files outside the shelf`() {
    val patch = createFile(outsideDir.resolve("patch.txt"))
    val binary = createFile(outsideDir.resolve("binary.txt"))
    writeChangeList("probe", """recycled="true" toDelete="true"""", patch, binary)

    openProjectAndLoadShelf()

    assertThat(patch).exists()
    assertThat(binary).exists()
  }

  @Test
  fun `cleanup does not follow a symbolic link in the shelf`() {
    val link = createSymbolicLinkOrSkip(shelfDir.resolve("link"), outsideDir)
    val patch = createFile(outsideDir.resolve("patch.txt"))
    val binary = createFile(outsideDir.resolve("binary.txt"))
    writeChangeList("probe", """deleted="true"""", link.resolve("patch.txt"), link.resolve("binary.txt"))

    openProjectAndLoadShelf()

    assertThat(patch).exists()
    assertThat(binary).exists()
  }

  @Test
  fun `cleanup does not delete a file that a symbolic link and a parent segment point to`() {
    val linkTarget = outsideDir.resolve("sub").createDirectories()
    val link = createSymbolicLinkOrSkip(shelfDir.resolve("link"), linkTarget)
    val patch = createFile(outsideDir.resolve("patch.txt"))
    val binary = createFile(outsideDir.resolve("binary.txt"))
    writeChangeList("probe", """deleted="true"""", link.resolve("../patch.txt"), link.resolve("../binary.txt"))

    openProjectAndLoadShelf()

    assertThat(patch).exists()
    assertThat(binary).exists()
  }

  @Test
  fun `cleanup of a list with a name outside the shelf does not delete an empty directory`() {
    val emptyDir = outsideDir.resolve("empty").createDirectories()
    val listDir = shelfDir.resolve("probe").createDirectories()
    val patch = createFile(listDir.resolve("shelved.patch"))
    val name = FileUtil.toSystemIndependentName(shelfDir.relativize(emptyDir).toString())
    writeChangeList(name, """deleted="true"""", patch, binary = null, fileName = "probe")

    openProjectAndLoadShelf()

    assertThat(emptyDir).exists()
  }

  @Test
  fun `cleanup of a deleted list deletes its files in the shelf`() {
    val listDir = shelfDir.resolve("probe").createDirectories()
    val patch = createFile(listDir.resolve("shelved.patch"))
    val binary = createFile(listDir.resolve("c.png"))
    writeChangeList("probe", """deleted="true"""", patch, binary)

    openProjectAndLoadShelf()

    assertThat(patch).doesNotExist()
    assertThat(binary).doesNotExist()
    assertThat(listDir).doesNotExist()
  }

  private fun createSymbolicLinkOrSkip(link: Path, target: Path): Path {
    try {
      Files.createSymbolicLink(link, target)
    }
    catch (e: IOException) {
      assumeTrue(false, "Cannot create a symbolic link: $e")
    }
    catch (e: UnsupportedOperationException) {
      assumeTrue(false, "Cannot create a symbolic link: $e")
    }
    return link
  }

  private fun createFile(path: Path): Path {
    path.writeText("content")
    return path
  }

  private fun writeChangeList(name: String, flags: String, patch: Path, binary: Path?, fileName: String = name) {
    val binaryElement = binary?.let {
      """
      |  <binary>
      |    <option name="BEFORE_PATH" value="a" />
      |    <option name="AFTER_PATH" value="b" />
      |    <option name="SHELVED_PATH" value="${FileUtil.toSystemIndependentName(it.toString())}" />
      |  </binary>
      """.trimMargin()
    }.orEmpty()
    shelfDir.resolve("$fileName.xml").writeText(
      """
      |<changelist name="$name" date="1000000000000" $flags>
      |  <option name="PATH" value="${FileUtil.toSystemIndependentName(patch.toString())}" />
      |  <option name="DESCRIPTION" value="probe" />
      |$binaryElement
      |</changelist>
      """.trimMargin()
    )
  }

  private fun openProjectAndLoadShelf() {
    val project = ProjectManagerEx.getInstanceEx().openProject(projectFile, createTestOpenProjectOptions())!!
    this.project = project
    timeoutRunBlocking {
      ShelveChangesManager.getInstance(project).scheduleShelvesLoading().await()
    }
  }
}
