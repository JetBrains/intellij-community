// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.settingsRepository.test

import com.intellij.testFramework.file
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.rules.InMemoryFsExtension
import com.intellij.util.io.directoryStreamIfExists
import kotlinx.coroutines.runBlocking
import org.jetbrains.settingsRepository.SyncType
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import kotlin.io.path.readBytes

// empty means "no files, no HEAD, no commits"
@TestApplication
internal class OverwriteRemote {
  private val tempDirFixture = tempPathFixture()
  private val icsFixture = icsFixture(tempDirFixture)
  private val gitFixture = gitSyncFixture(icsFixture, tempDirFixture)

  @RegisterExtension
  @JvmField
  val inMemoryFs = InMemoryFsExtension()

  private val ics get() = icsFixture.get()
  private val git get() = gitFixture.get()
  private val provider get() = ics.provider
  private val repositoryManager get() = git.repositoryManager
  private val fs get() = inMemoryFs.fs

  @Test
  fun `not empty local and not empty remote`() {
    addLocalToFs()
    doTest(true)
  }

  @Test
  fun `not empty local and empty remote`() {
    addLocalToFs()
    doTest(false)
  }

  private fun addLocalToFs() {
    fs.file("local.xml", """<file path="local.xml" />""")
  }

  @Test
  fun `empty local`() {
    doTest(false)
  }

  @Test
  fun `empty local and empty remote`() {
    doTest(true)
  }

  private fun doTest(initialRemoteCommit: Boolean) = runBlocking<Unit> {
    git.createRemoteRepository(initialCommit = initialRemoteCommit)
    git.configureLocalRepository()

    val root = fs.getPath("/")
    root.directoryStreamIfExists {
      for (path in it) {
        provider.write(path.toString().substring(1), path.readBytes())
      }
      repositoryManager.commit()
    }

    git.sync(SyncType.OVERWRITE_REMOTE)
    git.restoreRemoteAfterPush()
    git.compare(fs)
  }

  @Test
  fun `second merge is null`() = runBlocking<Unit> {
    git.createLocalAndRemoteRepositories(initialCommit = true)

    git.sync(SyncType.MERGE)

    git.restoreRemoteAfterPush()

    git.compare(fs
      .file("local.xml", """<file path="local.xml" />""")
      .file(SAMPLE_FILE_NAME, SAMPLE_FILE_CONTENT))

    val localToFilePath = "_mac/local2.xml"
    git.addAndCommit(localToFilePath)
    git.sync(SyncType.OVERWRITE_REMOTE)
    git.restoreRemoteAfterPush()

    fs.file(localToFilePath, """<file path="$localToFilePath" />""")
    git.compare(fs)

    // test: merge to remote after such reset
    git.sync(SyncType.MERGE)

    git.restoreRemoteAfterPush()

    git.compare(fs)
  }
}
