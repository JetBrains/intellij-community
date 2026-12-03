// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.idea.svn

import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.io.systemIndependentPath
import com.intellij.openapi.vcs.FileStatus
import com.intellij.openapi.vcs.VcsConfiguration
import com.intellij.openapi.vcs.changes.Change
import com.intellij.openapi.vcs.changes.ChangesUtil.getAfterPath
import com.intellij.openapi.vcs.changes.ChangesUtil.getFilePath
import com.intellij.openapi.vfs.VfsUtilCore.virtualToIoFile
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.io.directoryContent
import org.jetbrains.idea.svn.SvnFixture.svnFixture
import org.jetbrains.idea.svn.history.SvnChangeList
import org.jetbrains.idea.svn.history.SvnRepositoryLocation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.exists
import kotlin.test.fail

@TestApplication
class SvnCommittedViewTest {
  private val svnFixture = svnFixture()
  private val fixture get() = svnFixture.get()

  @Test
  fun testAdd() {
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD)
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.REMOVE)

    val d1 = fixture.createDirInCommand(fixture.workingCopyDir, "d1")
    val f11 = fixture.createFileInCommand(d1, "f11.txt", "123\n456")
    val f12 = fixture.createFileInCommand(d1, "f12.txt", "----")
    fixture.checkin()

    assertRevisions(
      r(1,
        Data(f11, FileStatus.ADDED, null),
        Data(f12, FileStatus.ADDED, null),
        Data(d1, FileStatus.ADDED, null)
      )
    )
  }

  @Test
  fun testDelete() {
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD)
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.REMOVE)

    val d1 = fixture.createDirInCommand(fixture.workingCopyDir, "d1")
    val f11 = fixture.createFileInCommand(d1, "f11.txt", "123\n456")
    fixture.createFileInCommand(d1, "f12.txt", "----")
    fixture.checkin()

    fixture.deleteFileInCommand(f11)
    fixture.checkin()

    fixture.update()

    fixture.deleteFileInCommand(d1)
    fixture.checkin()

    assertRevisions(
      r(2, Data(f11, FileStatus.DELETED, null)),
      r(3, Data(d1, FileStatus.DELETED, null))
    )
  }

  @Test
  fun testReplaced() {
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD)
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.REMOVE)

    val d1 = fixture.createDirInCommand(fixture.workingCopyDir, "d1")
    fixture.createFileInCommand(d1, "f11.txt", "123\n456")
    fixture.createFileInCommand(d1, "f12.txt", "----")
    fixture.checkin()

    val dir = virtualToIoFile(d1)
    val d1Path = dir.absolutePath
    fixture.runInAndVerifyIgnoreOutput("delete", d1Path)
    assertTrue(dir.mkdir())
    fixture.runInAndVerifyIgnoreOutput("add", d1Path)
    fixture.checkin()

    assertRevisions(
      r(2, Data(d1, FileStatus.MODIFIED, "- replaced"))
    )
  }

  @Test
  fun testMoveDir() {
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD)
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.REMOVE)

    val d1 = fixture.createDirInCommand(fixture.workingCopyDir, "d1")
    val d2 = fixture.createDirInCommand(fixture.workingCopyDir, "d2")
    fixture.createFileInCommand(d1, "f11.txt", "123\n456")
    fixture.createFileInCommand(d1, "f12.txt", "----")
    fixture.checkin()

    fixture.moveFileInCommand(d1, d2)
    fixture.checkin()

    assertRevisions(
      r(2, Data(d1, FileStatus.MODIFIED, "- moved from .." + File.separatorChar))
    )
  }

  @Test
  fun testMoveDirChangeFile() {
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD)
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.REMOVE)

    val d1 = fixture.createDirInCommand(fixture.workingCopyDir, "d1")
    val d2 = fixture.createDirInCommand(fixture.workingCopyDir, "d2")
    val f11 = fixture.createFileInCommand(d1, "f11.txt", "123\n456")
    fixture.createFileInCommand(d1, "f12.txt", "----")
    fixture.checkin()

    val oldF11Path = virtualToIoFile(f11).absolutePath
    fixture.moveFileInCommand(d1, d2)
    fixture.editFileInCommand(f11, "new")
    fixture.checkin()

    assertRevisions(
      r(2,
        Data(d1, FileStatus.MODIFIED, "- moved from .." + File.separatorChar),
        Data(f11, FileStatus.MODIFIED, "- moved from " + FileUtil.toSystemDependentName("../../d1/"))
      )
    )
  }

  @Test
  fun testCopyDir() {
    val trunk = createSubtree()
    fixture.runInAndVerifyIgnoreOutput("import", "-m", "test", trunk.toString(), "${fixture.repoUrl}/trunk")
    fixture.runInAndVerifyIgnoreOutput("copy", "-m", "test", "${fixture.repoUrl}/trunk", "${fixture.repoUrl}/branch")

    assertRevisionsInPath(
      "branch",
      r(2, Data(File(fixture.workingCopyDir.path, "branch"), FileStatus.ADDED, "- copied from /trunk"))
    )
  }

  @Test
  fun testCopyAndModify() {
    val trunk = createSubtree()
    fixture.runInAndVerifyIgnoreOutput("import", "-m", "test", trunk.toString(), "${fixture.repoUrl}/trunk")

    fixture.update()

    fixture.runInAndVerifyIgnoreOutput("copy", fixture.workingCopyDir.path + "/trunk", fixture.workingCopyDir.path + "/branch")
    fixture.runInAndVerifyIgnoreOutput("propset", "testprop", "testval", fixture.workingCopyDir.path + "/branch/folder")
    fixture.checkin()

    assertRevisionsInPath(
      "branch",
      r(2,
        Data(File(fixture.workingCopyDir.path, "branch"), FileStatus.ADDED, "- copied from /trunk"),
        Data(File(fixture.workingCopyDir.path, "branch/folder"), FileStatus.MODIFIED, "- copied from /trunk/folder")
      )
    )
  }

  private fun createSubtree(): Path {
    val path = Paths.get(fixture.tempDirFixture.tempDirPath)
    directoryContent {
      dir("trunk") {
        dir("folder") {
          file("f1.txt")
          file("f2.txt")
        }
      }
    }.generate(path)

    return path.resolve("trunk")
  }

  private class Data(val myLocalPath: String, val myStatus: FileStatus, val myOriginText: String?) {
    constructor(file: VirtualFile, status: FileStatus, originText: String?) : this(file.path, status, originText)
    constructor(file: File, status: FileStatus, originText: String?) : this(file.systemIndependentPath, status, originText)

    fun isFor(change: Change) = myLocalPath == if (myStatus == FileStatus.DELETED) getFilePath(change).path else getAfterPath(change)?.path
  }

  private fun r(revision: Long, vararg changes: Data) = revision to changes.toList()

  private fun assertRevisions(vararg revisions: Pair<Long, List<Data>>) = assertRevisionsInPath("", *revisions)

  private fun assertRevisionsInPath(path: String, vararg revisions: Pair<Long, List<Data>>) {
    val provider = fixture.vcs.committedChangesProvider
    val changeLists = provider.getCommittedChanges(
      provider.createDefaultSettings(), SvnRepositoryLocation(fixture.repositoryUrl.appendPath(path, false)), 0)

    revisions.forEach { assertRevision(changeLists, it.first, it.second) }
  }

  private fun assertRevision(changeLists: List<SvnChangeList>, revision: Long, expectedChanges: List<Data>) {
    val changeList = changeLists.find { it.number == revision } ?: fail("Change list #$revision not found")
    val changes = changeList.changes.toList()
    assertEquals(expectedChanges.size, changes.size)

    for (expected in expectedChanges) {
      val change = changes.find { expected.isFor(it) } ?: fail(toString(expected, changes))

      assertEquals(expected.myOriginText, change.getOriginText(fixture.project))
      assertEquals(expected.myStatus, change.fileStatus)
    }
  }

  private fun toString(data: Data, changes: Collection<Change>): String {
    val changesInfo = changes.joinToString("\n") {
      val file = getFilePath(it).ioFile
      "'${file.absolutePath}' exists: ${file.exists()}"
    }
    return """
      |Data: ${data.myLocalPath} exists: ${Paths.get(data.myLocalPath).exists()}
      |Changes: $changesInfo
      """.trimMargin()
  }
}
