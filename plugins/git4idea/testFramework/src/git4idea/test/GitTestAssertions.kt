// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.test

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vcs.Executor
import com.intellij.openapi.vcs.FilePath
import com.intellij.openapi.vcs.FileStatus
import com.intellij.openapi.vcs.changes.Change
import com.intellij.openapi.vcs.changes.ChangeListManager
import com.intellij.openapi.vcs.changes.ChangeListManagerImpl
import com.intellij.openapi.vcs.changes.LocalChangeList
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.ui.UIUtil
import com.intellij.vcs.log.VcsCommitMetadata
import com.intellij.vcsUtil.VcsUtil.getFilePath
import git4idea.changes.GitChangeUtils
import git4idea.history.GitHistoryUtils
import git4idea.history.GitLogUtil
import git4idea.repo.GitRepository
import org.assertj.core.api.Assertions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

fun GitRepository.assertStatus(file: VirtualFile, status: Char) {
  assertStatus(file.toNioPath(), status)
}

fun GitRepository.assertStatus(file: FilePath, status: Char) {
  assertStatus(file.ioFile.toPath(), status)
}

fun GitRepository.assertStatus(file: Path, status: Char) {
  val relativePath = root.toNioPath().toAbsolutePath().normalize()
    .relativize(file.toAbsolutePath().normalize())
    .invariantSeparatorsPathString
  val actualStatus = git("status --porcelain '$relativePath'").trim()
  assertTrue(!actualStatus.isEmpty(), "File status is not-changed: $actualStatus")
  assertEquals(status, actualStatus[0], "File status is incorrect: $actualStatus")
}

fun GitRepository.assertStatus(file: File, status: Char) {
  assertStatus(file.toPath(), status)
}

/**
 * Checks the latest part of git history by commit messages.
 */
fun GitRepository.assertLatestHistory(vararg expectedMessages: String) {
  assertLatestHistory( { it.fullMessage }, *expectedMessages)
}

fun GitRepository.assertLatestSubjects(vararg expectedMessages: String) {
  assertLatestHistory( { it.subject }, *expectedMessages)
}

private fun GitRepository.assertLatestHistory(mapping: (VcsCommitMetadata) -> String, vararg expectedMessages: String) {
  val actualMessages = GitLogUtil.collectMetadata(project, root).commits
    .map(mapping)
    .subList(0, expectedMessages.size)
  assertEquals(expectedMessages.asList(), actualMessages, "History is incorrect")
}

fun GitRepository.assertStagedChanges(changes: ChangesBuilder.() -> Unit) {
  val cb = ChangesBuilder()
  cb.changes()

  val actualChanges = GitChangeUtils.getStagedChanges(project, root)
  for (change in cb.changes) {
    val found = actualChanges.find(change.gitDiffChangeMatcher)
    assertNotNull(found, "The change [$change] is not staged")
    actualChanges.remove(found)
  }
  assertTrue(actualChanges.isEmpty())
}

fun GitRepository.assertCommitted(depth: Int = 1, changes: ChangesBuilder.() -> Unit) {
  val cb = ChangesBuilder()
  cb.changes()

  val allChanges = GitHistoryUtils.history(project, root, "-${depth}")[depth - 1].changes
  val actualChanges = allChanges.toMutableSet()
  for (change in cb.changes) {
    val found = actualChanges.find(change.changeMatcher)
    assertNotNull(found, "The change [$change] wasn't committed\n$allChanges")
    actualChanges.remove(found)
  }
  assertTrue(actualChanges.isEmpty())
}

fun GitRepository.assertCurrentBranch(name: String) {
  assertEquals(name, this.currentBranchName, "Current branch is incorrect in ${this}")
}

fun GitRepository.assertCurrentRevision(reference: String) {
  val expectedRef = git("rev-parse HEAD")
  val currentRef = git("rev-parse $reference")

  assertEquals(expectedRef, currentRef, "Current revision is incorrect in ${this}")
}

fun GitPlatformTestContext.assertLastMessage(actual: String, failMessage: String = "Last commit is incorrect") {
  assertMessage(actual, lastMessage(), failMessage)
}

fun assertMessage(actual: String, expected: String, failMessage: String = "Commit message is incorrect") {
  Assertions.assertThat(actual).isEqualToIgnoringWhitespace(expected).withFailMessage(failMessage)
}

fun ChangeListManager.assertNoChanges() {
  assertTrue(allChanges.isEmpty(), "No changes is expected: ${allChanges.joinToString()}}")
}

fun ChangeListManager.assertOnlyDefaultChangelist() {
  assertEquals(1, changeListsNumber, "Only default changelist is expected among: ${dumpChangeLists()}")
  assertEquals(LocalChangeList.getDefaultName(), defaultChangeList.name, "Default changelist is not active")
}

fun ChangeListManager.waitScheduledChangelistDeletions() {
  (this as ChangeListManagerImpl).waitEverythingDoneInTestMode()
  ApplicationManager.getApplication().invokeAndWait {
    UIUtil.dispatchAllInvocationEvents()
  }
}

fun ChangeListManager.assertChangeListExists(comment: String): LocalChangeList {
  val changeLists = changeLists
  val list = changeLists.find { it.comment == comment }
  assertNotNull(list, "Didn't find changelist with comment '$comment' among: ${dumpChangeLists()}")
  return list!!
}

private fun ChangeListManager.dumpChangeLists() = changeLists.joinToString { "'${it.name}' - '${it.comment}'" }

fun ChangeListManager.assertChanges(changes: ChangesBuilder.() -> Unit): List<Change> {
  this as ChangeListManagerImpl

  val cb = ChangesBuilder()
  cb.changes()

  val vcsChanges = allChanges
  val allChanges = mutableListOf<Change>()
  val actualChanges = HashSet(vcsChanges)

  for (change in cb.changes) {
    val found = actualChanges.find(change.changeMatcher)
    assertNotNull(found, "The change [$change] not found\n$vcsChanges")
    actualChanges.remove(found)
    allChanges.add(found!!)
  }
  assertTrue(actualChanges.isEmpty(), actualChanges.joinToString())
  return allChanges
}

class ChangesBuilder {


  data class AChange(val type: FileStatus,
                     val nameBefore: String?,
                     val nameAfter: String?,
                     val matcher: (FileStatus, FilePath?, FilePath?) -> Boolean,
                     val changeMatcher: (Change) -> Boolean) {

    val gitDiffChangeMatcher: (GitChangeUtils.GitDiffChange) -> Boolean = { it -> matcher(it.status, it.beforePath, it.afterPath) }

    constructor(type: FileStatus, nameBefore: String?, nameAfter: String?, matcher: (FileStatus, FilePath?, FilePath?) -> Boolean)
      : this(type, nameBefore, nameAfter, matcher,
             changeMatcher = { matcher(it.fileStatus, it.beforeRevision?.file, it.afterRevision?.file) })

    override fun toString(): String {
      when {
        type == FileStatus.ADDED -> return "A: $nameAfter"
        type == FileStatus.DELETED -> return "D: $nameAfter"
        nameBefore != nameAfter -> return "M: $nameBefore -> $nameAfter"
        else -> return "M: $nameAfter"
      }
    }
  }

  val changes = linkedSetOf<AChange>()

  fun deleted(name: String) {
    assertTrue(changes.add(AChange(FileStatus.DELETED, nameBefore = name, nameAfter = null)
                           { status, beforePath, afterPath ->
                             status == FileStatus.DELETED && beforePath.relativePath == name && afterPath == null
                           }))
  }

  fun added(name: String, newContent: String) {
    val addition = AChange(FileStatus.ADDED, nameBefore = null, nameAfter = name,
                           matcher = { status, beforePath, afterPath ->
                             status == FileStatus.ADDED && beforePath == null && afterPath.relativePath == name },
                           changeMatcher = { change ->
                             change.afterRevision!!.content?.normalizeNewLines() == newContent
                           })
    assertTrue(changes.add(addition))
  }

  fun added(name: String) {
    assertTrue(changes.add(AChange(FileStatus.ADDED, nameBefore = null, nameAfter = name)
                           { status, beforePath, afterPath ->
                             status == FileStatus.ADDED && beforePath == null && afterPath.relativePath == name
                           }))
  }

  fun modified(name: String, oldContent: String, newContent: String) {
    val modification = AChange(FileStatus.MODIFIED, nameBefore = name, nameAfter = name,
                               matcher = { status, beforePath, afterPath ->
                                status == FileStatus.MODIFIED && beforePath.relativePath == name && afterPath.relativePath == name
                              },
                               changeMatcher = { change ->
                                change.beforeRevision!!.content?.normalizeNewLines() == oldContent &&
                                change.afterRevision!!.content?.normalizeNewLines() == newContent
                              })
    assertTrue(changes.add(modification))
  }

  fun modified(name: String) {
    assertTrue(changes.add(AChange(FileStatus.MODIFIED, nameBefore = name, nameAfter = name)
                           { status, beforePath, afterPath ->
                             status == FileStatus.MODIFIED && beforePath.relativePath == name && afterPath.relativePath == name
                           }))
  }

  fun rename(from: String, to: String) {
    assertTrue(changes.add(AChange(FileStatus.MODIFIED, from, to) { status, beforePath, afterPath ->
      beforePath != null && afterPath != null && beforePath.path != afterPath.path &&
      from == beforePath.relativePath && to == afterPath.relativePath
    }))
  }
}

private val FilePath?.relativePath: String
  get() = FileUtil.getRelativePath(Executor.ourCurrentDir().invariantSeparatorsPathString, this!!.path, '/')!!

/**
 * Convert line separators to compare file content correctly
 */
fun String.normalizeNewLines(): String = replace("\r\n", "\n")