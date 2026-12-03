// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.svn

import com.intellij.openapi.Disposable
import com.intellij.openapi.command.WriteCommandAction.writeCommandAction
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil.toSystemDependentName
import com.intellij.openapi.vcs.FileStatus
import com.intellij.openapi.vcs.VcsConfiguration
import com.intellij.openapi.vcs.changes.Change
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.TestLoggerFactory
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.testFramework.vcs.VcsTestFixture.verify
import org.assertj.core.api.Assertions.assertThat
import org.hamcrest.CoreMatchers.allOf
import org.hamcrest.CoreMatchers.nullValue
import org.hamcrest.FeatureMatcher
import org.hamcrest.Matcher
import org.hamcrest.MatcherAssert.assertThat
import org.hamcrest.Matchers.contains
import org.hamcrest.Matchers.containsInAnyOrder
import org.hamcrest.Matchers.equalToIgnoringCase
import org.hamcrest.Matchers.startsWith
import org.jetbrains.annotations.NonNls
import org.jetbrains.idea.svn.SvnFixture.svnFixture
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.io.IOException
import java.nio.file.Paths
import kotlin.io.path.invariantSeparatorsPathString

@NonNls
private const val LOG_SEPARATOR_START = "-------------"

@TestApplication
class SvnRenameTest {
  private val svnFixture = svnFixture()
  private val fixture get() = svnFixture.get()

  private var testRootDisposable: Disposable? = null

  @BeforeEach
  fun before() {
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD)

    testRootDisposable = Disposer.newDisposable("SvnRenameTest")
    TestLoggerFactory.enableDebugLogging(testRootDisposable!!,
                                         "#com.intellij.openapi.command.impl",
                                         "#com.intellij.history.integration.revertion.UndoChangeRevertingVisitor",
                                         "#com.intellij.openapi.command.impl.ChangeRange",
                                         "#com.intellij.openapi.command.impl.UndoableGroup")
  }

  @AfterEach
  fun after() {
    testRootDisposable?.let { Disposer.dispose(it) }
    testRootDisposable = null
  }

  @Test
  fun testSimpleRename() {
    val a = fixture.createFileInCommand("a.txt", "test")
    fixture.checkin()

    fixture.renameFileInCommand(a, "b.txt")
    fixture.runAndVerifyStatus(
      "D a.txt", "> moved to b.txt",
      "A + b.txt", "> moved from a.txt"
    )
  }

  // IDEADEV-18844
  @Test
  fun testRenameReplace() {
    val a = fixture.createFileInCommand("a.txt", "old")
    val aNew = fixture.createFileInCommand("aNew.txt", "new")
    fixture.checkin()

    fixture.renameFileInCommand(a, "aOld.txt")
    fixture.renameFileInCommand(aNew, "a.txt")
    fixture.runAndVerifyStatus(
      "R + a.txt", "> moved to aOld.txt", "> moved from aNew.txt",
      "D aNew.txt", "> moved to a.txt",
      "A + aOld.txt", "> moved from a.txt"
    )
  }

  // IDEADEV-16251
  @Test
  fun testRenameAddedPackage() {
    val dir = fixture.createDirInCommand(fixture.workingCopyDir, "child")
    fixture.createFileInCommand(dir, "a.txt", "content")
    fixture.renameFileInCommand(dir, "newchild")
    fixture.runAndVerifyStatusSorted("A newchild", "A newchild/a.txt")
  }

  // IDEADEV-8091
  @Test
  fun testDoubleRename() {
    val a = fixture.createFileInCommand("a.txt", "test")
    fixture.checkin()

    fixture.renameFileInCommand(a, "b.txt")
    fixture.renameFileInCommand(a, "c.txt")
    fixture.runAndVerifyStatus(
      "D a.txt", "> moved to c.txt",
      "A + c.txt", "> moved from a.txt"
    )
  }

  // IDEADEV-15876
  @Test
  fun testRenamePackageWithChildren() {
    val child = prepareDirectoriesForRename()

    fixture.renameFileInCommand(child, "childnew")
    fixture.runAndVerifyStatus(
      "D child", "> moved to childnew",
      "D child/a.txt",
      "D child/grandChild",
      "D child/grandChild/b.txt",
      "A + childnew", "> moved from child"
    )

    fixture.refreshVfs()   // wait for end of refresh operations initiated from SvnFileSystemListener
    fixture.changeListManager.ensureUpToDate()

    Assumptions.assumeTrue(child.isValid, "Suspecting blinking IDEA-182560. Test aborted.")
    assertChanges(
      "child" to "childnew",
      "child/a.txt" to "childnew/a.txt",
      "child/grandChild" to "childnew/grandChild",
      "child/grandChild/b.txt" to "childnew/grandChild/b.txt"
    )
  }

  private fun prepareDirectoriesForRename(): VirtualFile {
    val child = fixture.createDirInCommand(fixture.workingCopyDir, "child")
    val grandChild = fixture.createDirInCommand(child, "grandChild")
    fixture.createFileInCommand(child, "a.txt", "a")
    fixture.createFileInCommand(grandChild, "b.txt", "b")
    fixture.checkin()
    return child
  }

  // IDEADEV-19065
  @Test
  fun testCommitAfterRenameDir() {
    val child = prepareDirectoriesForRename()

    fixture.renameFileInCommand(child, "newchild")
    fixture.checkin()

    val runResult = fixture.runSvn("log", "-q", "newchild/a.txt")
    verify(runResult)
    val lines = runResult.stdout.lines().filterNot { it.isEmpty() || it.startsWith(LOG_SEPARATOR_START) }
    assertThat(lines, contains(startsWith("r2 |"), startsWith("r1 |")))
  }

  // todo - undo; undo after commit
  // IDEADEV-9755
  @Test
  fun testRollbackRenameDir() {
    val child = prepareDirectoriesForRename()
    fixture.renameFileInCommand(child, "newchild")

    fixture.changeListManager.ensureUpToDate()
    val change = fixture.changeListManager.getChange(fixture.workingCopyDir.findChild("newchild")!!)
    assertNotNull(change)

    fixture.rollback(listOf(change))
    assertThat(File(fixture.workingCopyDir.path, "newchild")).doesNotExist()
    assertThat(File(fixture.workingCopyDir.path, "child")).exists()
  }

  // todo undo; undo after commit
  // IDEADEV-7697
  @Test
  fun testMovePackageToParent() {
    val child = fixture.createDirInCommand(fixture.workingCopyDir, "child")
    val grandChild = fixture.createDirInCommand(child, "grandChild")
    fixture.createFileInCommand(grandChild, "a.txt", "a")
    fixture.checkin()
    fixture.moveFileInCommand(grandChild, fixture.workingCopyDir)
    fixture.refreshVfs()   // wait for end of refresh operations initiated from SvnFileSystemListener
    fixture.changeListManager.ensureUpToDate()
    assertChanges("child/grandChild" to "grandChild", "child/grandChild/a.txt" to "grandChild/a.txt")
  }

  // IDEADEV-19223
  @Test
  fun testRollbackRenameWithUnversioned() {
    val child = fixture.createDirInCommand(fixture.workingCopyDir, "child")
    fixture.createFileInCommand(child, "a.txt", "a")
    fixture.checkin()
    fixture.disableSilentOperation(VcsConfiguration.StandardConfirmation.ADD)
    val unversioned = fixture.createFileInCommand(child, "u.txt", "u")
    val unversionedDir = fixture.createDirInCommand(child, "uc")
    fixture.createFileInCommand(unversionedDir, "c.txt", "c")

    fixture.changeListManager.ensureUpToDate()
    assertEquals(FileStatus.UNKNOWN, fixture.changeListManager.getStatus(unversioned))

    fixture.renameFileInCommand(child, "newchild")
    val childPath = File(fixture.workingCopyDir.path, "child")
    val newChildPath = File(fixture.workingCopyDir.path, "newchild")
    assertThat(File(newChildPath, "a.txt")).exists()
    assertThat(File(newChildPath, "u.txt")).exists()
    assertThat(File(childPath, "u.txt")).doesNotExist()

    fixture.refreshVfs()
    fixture.changeListManager.ensureUpToDate()
    val changes = mutableListOf(
      fixture.changeListManager.getChange(fixture.workingCopyDir.findChild("newchild")!!.findChild("a.txt")!!)!!,
      fixture.changeListManager.getChange(fixture.workingCopyDir.findChild("newchild")!!)!!
    )

    fixture.rollback(changes)
    assertThat(File(childPath, "a.txt")).exists()
    assertThat(File(childPath, "u.txt")).exists()
    assertThat(File(childPath, "uc")).exists()
    assertThat(File(childPath, "uc/c.txt")).exists()
  }

  // IDEA-13824
  @Test
  fun testRenameFileRenameDir() {
    val child = prepareDirectoriesForRename()
    val f = child.findChild("a.txt")
    fixture.renameFileInCommand(f, "anew.txt")
    fixture.renameFileInCommand(child, "newchild")

    fixture.runAndVerifyStatus(
      "D child", "> moved to newchild",
      "D child/a.txt",
      "D child/grandChild",
      "D child/grandChild/b.txt",
      "A + newchild", "> moved from child",
      "D + newchild/a.txt", "> moved to newchild/anew.txt",
      "A + newchild/anew.txt", "> moved from newchild/a.txt"
    )

    fixture.refreshVfs()   // wait for end of refresh operations initiated from SvnFileSystemListener
    fixture.changeListManager.ensureUpToDate()

    fixture.runAndVerifyStatus(
      "D child", "> moved to newchild",
      "D child/a.txt",
      "D child/grandChild",
      "D child/grandChild/b.txt",
      "A + newchild", "> moved from child",
      "D + newchild/a.txt", "> moved to newchild/anew.txt",
      "A + newchild/anew.txt", "> moved from newchild/a.txt"
    )

    fixture.commit(fixture.changeListManager.defaultChangeList.changes.toList(), "test")
  }

  // IDEADEV-19364
  @Test
  fun testUndoMovePackage() {
    val parent1 = fixture.createDirInCommand(fixture.workingCopyDir, "parent1")
    val parent2 = fixture.createDirInCommand(fixture.workingCopyDir, "parent2")
    val child = fixture.createDirInCommand(parent1, "child")
    fixture.createFileInCommand(child, "a.txt", "a")
    fixture.checkin()

    fixture.moveFileInCommand(child, parent2)

    makeVfsRefreshBehaveMaybe {
      fixture.undoFileMove()
      Assumptions.assumeTrue(child.isValid, "Suspecting blinking IDEA-182560. Test aborted.")

      val childPath = File(parent1.path, "child")
      assertThat(childPath).exists()
      assertThat(File(childPath, "a.txt")).exists()
    }
  }

  // IDEADEV-19552
  @Test
  fun testUndoRename() {
    val file = fixture.createFileInCommand(fixture.workingCopyDir, "a.txt", "A")
    fixture.checkin()

    fixture.renameFileInCommand(file, "b.txt")

    makeVfsRefreshBehaveMaybe {
      fixture.undoFileRename()
      assertThat(File(fixture.workingCopyDir.path, "a.txt")).exists()
      assertThat(File(fixture.workingCopyDir.path, "b.txt")).doesNotExist()
    }
  }

  @Test
  fun testUndoCommittedRenameFile() {
    val file = fixture.createFileInCommand(fixture.workingCopyDir, "a.txt", "A")
    fixture.checkin()

    fixture.renameFileInCommand(file, "b.txt")
    fixture.checkin()

    makeVfsRefreshBehaveMaybe {
      fixture.undoFileRename()
      fixture.runAndVerifyStatus(
        "A + a.txt", "> moved from b.txt",
        "D b.txt", "> moved to a.txt"
      )
    }
  }

  // IDEADEV-19336
  @Test
  fun testUndoMoveCommittedPackage() {
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.REMOVE)
    val parent1 = fixture.createDirInCommand(fixture.workingCopyDir, "parent1")
    val parent2 = fixture.createDirInCommand(fixture.workingCopyDir, "parent2")
    val child = fixture.createDirInCommand(parent1, "child")
    fixture.createFileInCommand(child, "a.txt", "a")
    fixture.checkin()

    fixture.moveFileInCommand(child, parent2)
    fixture.checkin()

    makeVfsRefreshBehaveMaybe {
      fixture.undoFileMove()
      Assumptions.assumeTrue(child.isValid, "Suspecting blinking IDEA-182560. Test aborted.")

      fixture.runAndVerifyStatus(
        "A + parent1/child", "> moved from parent2/child",
        "D parent2/child", "> moved to parent1/child",
        "D parent2/child/a.txt"
      )
    }
  }

  @Test
  fun testMoveToUnversioned() {
    val file = fixture.createFileInCommand(fixture.workingCopyDir, "a.txt", "A")
    val child = moveToNewPackage(file, "child")
    fixture.runAndVerifyStatusSorted("A child", "A child/a.txt")
    fixture.checkin()
    fixture.disableSilentOperation(VcsConfiguration.StandardConfirmation.ADD)
    val unversioned = fixture.createDirInCommand(fixture.workingCopyDir, "unversioned")
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD)
    fixture.runAndVerifyStatusSorted("? unversioned")

    fixture.moveFileInCommand(child, unversioned)
    fixture.runAndVerifyStatusSorted("? unversioned", "D child", "D child/a.txt")
  }

  @Test
  fun testUndoMoveToUnversioned() {
    val file = fixture.createFileInCommand(fixture.workingCopyDir, "a.txt", "A")
    val child = moveToNewPackage(file, "child")
    fixture.runAndVerifyStatusSorted("A child", "A child/a.txt")
    fixture.checkin()
    fixture.disableSilentOperation(VcsConfiguration.StandardConfirmation.ADD)
    val unversioned = fixture.createDirInCommand(fixture.workingCopyDir, "unversioned")
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD)
    fixture.runAndVerifyStatusSorted("? unversioned")

    fixture.moveFileInCommand(child, unversioned)
    fixture.runAndVerifyStatusSorted("? unversioned", "D child", "D child/a.txt")

    makeVfsRefreshBehaveMaybe {
      fixture.undoFileMove()
      Assumptions.assumeTrue(child.isValid, "Suspecting blinking IDEA-182560. Test aborted.")

      fixture.runAndVerifyStatusSorted("? unversioned")
    }
  }

  @Test
  fun testUndoMoveUnversionedToUnversioned() {
    fixture.disableSilentOperation(VcsConfiguration.StandardConfirmation.ADD)
    val file = fixture.createFileInCommand(fixture.workingCopyDir, "a.txt", "A")
    fixture.runAndVerifyStatusSorted("? a.txt")
    val unversioned = fixture.createDirInCommand(fixture.workingCopyDir, "unversioned")
    fixture.moveFileInCommand(file, unversioned)
    fixture.runAndVerifyStatusSorted("? unversioned")

    makeVfsRefreshBehaveMaybe {
      fixture.undoFileMove()
      Assumptions.assumeTrue(file.isValid, "Suspecting blinking IDEA-182560. Test aborted.")

      fixture.runAndVerifyStatusSorted("? a.txt", "? unversioned")
    }
  }

  @Test
  fun testUndoMoveAddedToUnversioned() {
    val file = fixture.createFileInCommand(fixture.workingCopyDir, "a.txt", "A")
    fixture.runAndVerifyStatusSorted("A a.txt")
    fixture.disableSilentOperation(VcsConfiguration.StandardConfirmation.ADD)
    val unversioned = fixture.createDirInCommand(fixture.workingCopyDir, "unversioned")
    fixture.moveFileInCommand(file, unversioned)
    fixture.runAndVerifyStatusSorted("? unversioned")

    makeVfsRefreshBehaveMaybe {
      fixture.undoFileMove()
      Assumptions.assumeTrue(file.isValid, "Suspecting blinking IDEA-182560. Test aborted.")

      fixture.runAndVerifyStatusSorted("? a.txt", "? unversioned")
    }
  }

  @Test
  fun testUndoMoveToUnversionedCommitted() {
    val file = fixture.createFileInCommand(fixture.workingCopyDir, "a.txt", "A")
    val child = moveToNewPackage(file, "child")
    fixture.runAndVerifyStatusSorted("A child", "A child/a.txt")
    fixture.checkin()
    fixture.disableSilentOperation(VcsConfiguration.StandardConfirmation.ADD)
    val unversioned = fixture.createDirInCommand(fixture.workingCopyDir, "unversioned")
    fixture.enableSilentOperation(VcsConfiguration.StandardConfirmation.ADD)
    fixture.runAndVerifyStatusSorted("? unversioned")

    fixture.moveFileInCommand(child, unversioned)
    fixture.runAndVerifyStatusSorted("? unversioned", "D child", "D child/a.txt")
    fixture.checkin()

    makeVfsRefreshBehaveMaybe {
      fixture.undoFileMove()
      Assumptions.assumeTrue(child.isValid, "Suspecting blinking IDEA-182560. Test aborted.")

      fixture.runAndVerifyStatusSorted("? child", "? unversioned")
    }
  }

  // IDEA-92941
  @Test
  fun testUndoNewMove() {
    val sink = fixture.createDirInCommand(fixture.workingCopyDir, "sink")
    val child = fixture.createDirInCommand(fixture.workingCopyDir, "child")
    fixture.runAndVerifyStatusSorted("A child", "A sink")
    fixture.checkin()
    val file = fixture.createFileInCommand(child, "a.txt", "A")
    fixture.runAndVerifyStatusSorted("A child/a.txt")
    fixture.moveFileInCommand(file, sink)
    fixture.runAndVerifyStatusSorted("A sink/a.txt")

    makeVfsRefreshBehaveMaybe {
      fixture.undoFileMove()
      Assumptions.assumeTrue(file.isValid, "Suspecting blinking IDEA-182560. Test aborted.")

      fixture.runAndVerifyStatusSorted("A child/a.txt")
    }
  }

  // todo undo, undo committed?
  @Test
  fun testMoveToNewPackage() {
    val file = fixture.createFileInCommand(fixture.workingCopyDir, "a.txt", "A")
    moveToNewPackage(file, "child")
    fixture.runAndVerifyStatusSorted("A child", "A child/a.txt")
  }

  @Test
  fun testMoveToNewPackageCommitted() {
    val file = fixture.createFileInCommand(fixture.workingCopyDir, "a.txt", "A")
    fixture.checkin()
    moveToNewPackage(file, "child")
    fixture.runAndVerifyStatus(
      "D a.txt", "> moved to child/a.txt",
      "A child",
      "A + child/a.txt", "> moved from a.txt"
    )
  }

  private fun moveToNewPackage(file: VirtualFile, packageName: String) =
    writeCommandAction(fixture.project)
      .withName("SvnRenameTest MoveToNewPackage") //NON-NLS
      .compute<VirtualFile, IOException> {
        val packageDirectory = fixture.workingCopyDir.createChildDirectory(this, packageName)
        file.move(this, packageDirectory)
        packageDirectory
      }

  private fun assertChanges(vararg expected: Pair<String?, String?>) {
    val changes = fixture.changeListManager.defaultChangeList.changes.toMutableList()
    assertThat(changes, containsInAnyOrder(expected.map { changeMatcher(it) }))
  }

  private fun changeMatcher(paths: Pair<String?, String?>) = allOf(beforePathMatcher(paths.first), afterPathMatcher(paths.second))

  private fun beforePathMatcher(beforePath: String?) =
    object : FeatureMatcher<Change, String?>(pathMatcher(beforePath), "before path", "before path") {
      override fun featureValueOf(actual: Change) = actual.beforeRevision?.file?.path
    }

  private fun afterPathMatcher(afterPath: String?) =
    object : FeatureMatcher<Change, String?>(pathMatcher(afterPath), "after path", "after path") {
      override fun featureValueOf(actual: Change) = actual.afterRevision?.file?.path
    }

  fun pathMatcher(path: String?): Matcher<in String?> = if (path == null) nullValue()
  else equalToIgnoringCase(Paths.get(fixture.workingCopyDir.path).resolve(toSystemDependentName(path)).invariantSeparatorsPathString)

  /*
   * Try to workaround IDEA-182560
   */
  private fun makeVfsRefreshBehaveMaybe(runnable: () -> Unit) {
    runInEdtAndWait(runnable)
  }
}
