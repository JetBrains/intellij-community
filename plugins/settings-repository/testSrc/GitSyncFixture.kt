// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.settingsRepository.test

import com.intellij.openapi.vcs.merge.MergeSession
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.lib.Repository
import org.jetbrains.settingsRepository.CannotResolveConflictInTestMode
import org.jetbrains.settingsRepository.SyncType
import org.jetbrains.settingsRepository.conflictResolver
import org.jetbrains.settingsRepository.git.GitRepositoryManager
import org.jetbrains.settingsRepository.git.commit
import org.jetbrains.settingsRepository.git.resetHard
import java.nio.file.FileSystem
import java.nio.file.Path

internal class GitSyncFixture(private val ics: IcsFixture, private val tempDir: Path) : AutoCloseable {
  val repositoryManager: GitRepositoryManager
    get() = ics.icsManager.repositoryManager

  val repository: Repository
    get() = repositoryManager.repository

  lateinit var remoteRepository: Repository

  init {
    conflictResolver = { files, mergeProvider ->
      val mergeSession = mergeProvider.createMergeSession(files)
      for (file in files) {
        val mergeData = mergeProvider.loadRevisions(file)
        if (mergeData.CURRENT.contentEquals(MARKER_ACCEPT_MY) || mergeData.LAST.contentEquals(MARKER_ACCEPT_THEIRS)) {
          mergeSession.conflictResolvedForFile(file, MergeSession.Resolution.AcceptedYours)
        }
        else if (mergeData.CURRENT.contentEquals(MARKER_ACCEPT_THEIRS) || mergeData.LAST.contentEquals(MARKER_ACCEPT_MY)) {
          mergeSession.conflictResolvedForFile(file, MergeSession.Resolution.AcceptedTheirs)
        }
        else if (mergeData.LAST.contentEquals(MARKER_ACCEPT_MY)) {
          file.setBinaryContent(mergeData.LAST)
          mergeProvider.conflictResolvedForFile(file)
        }
        else {
          throw CannotResolveConflictInTestMode()
        }
      }
    }
  }

  override fun close() {
    if (::remoteRepository.isInitialized) {
      remoteRepository.close()
    }
  }

  class FileInfo(val name: String, val data: ByteArray)

  suspend fun addAndCommit(path: String): FileInfo {
    val data = """<file path="$path" />""".toByteArray()
    ics.provider.write(path, data)
    repositoryManager.commit()
    return FileInfo(path, data)
  }

  fun createRemoteRepository(branchName: String? = null, initialCommit: Boolean = false) {
    val repository = tempDir.createRepository("upstream")
    if (initialCommit) {
      repository
        .add(SAMPLE_FILE_NAME, SAMPLE_FILE_CONTENT)
        .commit("")
    }
    if (branchName != null) {
      if (!initialCommit) {
        // jgit cannot checkout&create branch if no HEAD (no commits in our empty repository), so we create initial empty commit
        repository.commit("")
      }
      Git(repository).checkout().setCreateBranch(true).setName(branchName).call()
    }

    remoteRepository = repository
  }

  fun restoreRemoteAfterPush() {
    /** we must not push to non-bare repository - but we do it in test (our sync merge equals to "pull&push"),
    "
    By default, updating the current branch in a non-bare repository
    is denied, because it will make the index and work tree inconsistent
    with what you pushed, and will require 'git reset --hard' to match the work tree to HEAD.
    "
    so, we do "git reset --hard"
     */
    remoteRepository.resetHard()
  }

  suspend fun sync(syncType: SyncType) {
    ics.icsManager.sync(syncType)
  }

  suspend fun createLocalAndRemoteRepositories(remoteBranchName: String? = null, initialCommit: Boolean = false) {
    createRemoteRepository(remoteBranchName, true)
    configureLocalRepository(remoteBranchName)
    if (initialCommit) {
      addAndCommit("local.xml")
    }
  }

  fun configureLocalRepository(remoteBranchName: String? = null) {
    repositoryManager.setUpstream(remoteRepository.workTree.absolutePath, remoteBranchName)
  }

  fun compare(fs: FileSystem): FileSystem {
    val root = fs.getPath("/")
    compareFiles(root, repository.workTreePath)
    compareFiles(root, remoteRepository.workTreePath)
    return fs
  }
}

internal fun gitSyncFixture(ics: TestFixture<IcsFixture>, tempDir: TestFixture<Path>): TestFixture<GitSyncFixture> = testFixture {
  val fixture = GitSyncFixture(ics.init(), tempDir.init())
  initialized(fixture) {
    fixture.close()
  }
}
