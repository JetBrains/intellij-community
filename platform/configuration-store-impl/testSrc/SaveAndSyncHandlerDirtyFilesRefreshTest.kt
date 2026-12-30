// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.configurationStore

import com.intellij.ide.GeneralSettings
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.newvfs.NewVirtualFile
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import org.junit.jupiter.api.Test
import kotlin.io.path.createDirectory
import kotlin.io.path.writeText
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * [SaveAndSyncHandlerImpl] with the refresh on dirty files.
 * The native file watcher does not run in tests, so the test marks the files dirty itself
 */
@TestApplication
@RegistryKey(key = "vfs.refresh.on.dirty.files", value = "true")
internal class SaveAndSyncHandlerDirtyFilesRefreshTest {
  private companion object {
    /** The refresh needs an open project */
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val tempDirFixture = vfsDeletedTempPathFixture()

  @Test
  fun `changes next to a new file are visible`(): Unit = timeoutRunBlocking(60.seconds) {
    IndexingTestUtil.waitUntilIndexesAreReady(projectFixture.get())
    GeneralSettings.getInstance().isBackgroundSync = true

    // an empty directory: there are no clean files that could become dirty together with the new ones, and hide the problem
    val dirPath = tempDirFixture.get().resolve("dir").createDirectory()
    val dir = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dirPath)) as NewVirtualFile
    VfsUtil.markDirtyAndRefresh(/* async = */ false, /* recursive = */ true, /* reloadChildren = */ true, dir)

    @Suppress("RAW_SCOPE_CREATION")
    val handlerCoroutineScope = CoroutineScope(coroutineContext + SupervisorJob() + CoroutineName("SaveAndSyncHandlerDirtyFilesRefreshTest"))
    SaveAndSyncHandlerImpl(handlerCoroutineScope, listenDelay = Duration.ZERO)
    try {
      delay(3.seconds) // wait for handler to start listening, and to finish its first refresh

      dirPath.resolve("a.txt").writeText("1")
      dir.markDirty()
      waitUntil("The first file must appear in the VFS", timeout = 10.seconds) { dir.findChildIfCached("a.txt") != null }

      // The VFS creates a file dirty, and its parents too. If they stay dirty, the marks below change nothing, and the scheduler does not
      // notice the changes
      delay(5.seconds)
      dirPath.resolve("b.txt").writeText("1")
      dir.markDirty()
      waitUntil("The second file must appear in the VFS", timeout = 10.seconds) { dir.findChildIfCached("b.txt") != null }

      delay(5.seconds)
      val first = checkNotNull(dir.findChildIfCached("a.txt"))
      dirPath.resolve("a.txt").writeText("changed")
      first.markDirty()
      waitUntil("The change of the first file must be visible", timeout = 10.seconds) { first.length == "changed".length.toLong() }
    }
    finally {
      handlerCoroutineScope.coroutineContext.job.cancelAndJoin()
    }
  }
}
