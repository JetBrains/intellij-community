// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.repo

import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.vcsUtil.VcsUtil
import com.intellij.vfs.AsyncVfsEventsPostProcessorImpl
import git4idea.test.gitSingleRepoContextFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Files
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * An untracked file that is deleted on disk leaves [GitUntrackedFilesHolder] after the next refresh of the VFS, also
 * when only a full refresh of the holder found the file and the VFS did not know it. The refresh of each test is flat
 * and covers only the folder of the file, so no change of `.git` starts a full refresh of the holder.
 */
@TestApplication
internal class GitUntrackedFileDeletionTest {
  private val fixture = gitSingleRepoContextFixture()
  private val context get() = fixture.get()

  @Test
  fun `a deleted untracked file that the VFS knows leaves the untracked files`(): Unit = timeoutRunBlocking {
    checkDeletion(vfsKnowsTheFile = true)
  }

  @Test
  fun `a deleted untracked file that only a full refresh found leaves the untracked files`(): Unit = timeoutRunBlocking {
    checkDeletion(vfsKnowsTheFile = false)
  }

  @Test
  fun `a deleted untracked file that only a full refresh found in a folder with unloaded children leaves the untracked files`(): Unit =
    timeoutRunBlocking {
      checkDeletion(vfsKnowsTheFile = false, loadChildren = false)
    }

  private suspend fun checkDeletion(vfsKnowsTheFile: Boolean, loadChildren: Boolean = true) {
    val holder = context.repo.untrackedFilesHolder
    val folder = context.repo.root.toNioPath().resolve("scratch").createDirectories()
    val dir = withContext(Dispatchers.IO) { checkNotNull(VfsUtil.findFile(folder, true)) }
    if (loadChildren) dir.children
    holder.invalidate()
    holder.awaitNotBusy()

    val file = folder.resolve("probe.txt")
    file.writeText("probe")
    if (vfsKnowsTheFile) refreshFlat(dir)
    // a full refresh, as after a change of the index, finds the file whether the VFS knows it or not
    holder.invalidate()
    holder.awaitNotBusy()
    val path = VcsUtil.getFilePath(file, false)
    assertThat(holder.untrackedFilePaths).contains(path)
    // the VFS must know the file before its deletion, or the deletion sends no event
    withTimeout(10.seconds) {
      while (LocalFileSystem.getInstance().findFileByPathIfCached(path.path) == null) delay(10.milliseconds)
    }

    Files.delete(file)
    refreshFlat(dir)
    holder.awaitNotBusy()

    assertThat(holder.untrackedFilePaths).doesNotContain(path)
  }

  /** Refreshes the children of [dir] and waits until the VCS listeners process the events of the refresh. */
  private suspend fun refreshFlat(dir: VirtualFile) = withContext(Dispatchers.IO) {
    VfsUtil.markDirtyAndRefresh(false, false, true, dir)
    AsyncVfsEventsPostProcessorImpl.waitEventsProcessed()
  }
}
