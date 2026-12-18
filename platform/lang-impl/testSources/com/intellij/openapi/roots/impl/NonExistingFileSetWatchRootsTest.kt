// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.roots.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.project.RootsChangeRescanningInfo
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.roots.ex.ProjectRootManagerEx
import com.intellij.openapi.util.EmptyRunnable
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.WatchRoots
import com.intellij.openapi.vfs.impl.local.LocalFileSystemImpl
import com.intellij.openapi.vfs.refreshAndFindVirtualDirectory
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.pollAssertionsAsync
import com.intellij.testFramework.workspaceModel.update
import com.intellij.util.TimeoutUtil
import com.intellij.util.indexing.testEntities.IndexableKindFileSetTestContributor
import com.intellij.util.indexing.testEntities.IndexingTestEntity
import com.intellij.util.system.OS
import com.intellij.workspaceModel.core.fileIndex.impl.WorkspaceFileIndexEx
import com.intellij.workspaceModel.core.fileIndex.impl.WorkspaceFileIndexImpl
import com.intellij.workspaceModel.ide.NonPersistentEntitySource
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Checks that the VFS notices a directory that appears in place of a workspace file set root, which did not exist yet.
 */
@TestApplication
internal class NonExistingFileSetWatchRootsTest {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)
  private val disposableFixture = disposableFixture()

  /** No watch root covers this directory: the project and its file sets are in another directory. */
  private val outsideProjectDirFixture = vfsDeletedTempPathFixture()

  private val disposable: Disposable get() = disposableFixture.get()

  @Test
  fun `a file set root that does not exist yet is watched`(): Unit = timeoutRunBlocking(timeout = 30.seconds) {
    val rootPath = outsideProjectDirFixture.get().resolve("future").resolve("fileset")
    addFileSetWithNonExistingRoot(rootPath)
    collectWatchRoots()

    readAction {
      val recursiveRoots = watchedRootPaths().first
      assertTrue(rootPath.invariantSeparatorsPathString in recursiveRoots, "recursive watch roots: $recursiveRoots")
    }
  }

  @Test
  fun `a new module file is watched before the first save`(): Unit = timeoutRunBlocking(timeout = 30.seconds) {
    val moduleFile = outsideProjectDirFixture.get().resolve("main/main.iml")
    projectFixture.get().createModule("main", outsideProjectDirFixture.get())
    collectWatchRoots()

    readAction {
      val flatRoots = watchedRootPaths().second
      assertTrue(Files.notExists(moduleFile))
      assertTrue(moduleFile.invariantSeparatorsPathString in flatRoots, "flat watch roots: $flatRoots")
    }
  }

  @Test
  fun `a created directory of a file set root that did not exist reaches the vfs`(): Unit = timeoutRunBlocking(timeout = 90.seconds) {
    assumeTrue(PathManager.findBinFile(OS.CURRENT.getBinaryName("fsnotifier")) != null, "The native file watcher is not available")
    val fileSystem = LocalFileSystem.getInstance()
    val watcher = (fileSystem as LocalFileSystemImpl).fileWatcher
    watcher.startup(null)
    try {
      // The directory is in the VFS already, and it is not watched.
      val watchedDir = checkNotNull(outsideProjectDirFixture.get().refreshAndFindVirtualDirectory())
      val rootPath = outsideProjectDirFixture.get().resolve("future").resolve("fileset")

      addFileSetWithNonExistingRoot(rootPath)
      collectWatchRoots()

      // The watcher receives the new roots asynchronously. Consume the events of its start before the directory appears,
      // otherwise a full reset of the watcher roots hides the missing watch root.
      TimeoutUtil.sleep(2000)
      watchedDir.refresh(false, true)
      TimeoutUtil.sleep(500)

      Files.createDirectories(rootPath)
      rootPath.resolve("file.txt").writeText("content")

      pollAssertionsAsync(total = 30.seconds, interval = 200.milliseconds) {
        watchedDir.refresh(false, true)
        val directory = fileSystem.findFileByPath(rootPath.invariantSeparatorsPathString)
        assertNotNull(directory, "The VFS does not know ${rootPath.invariantSeparatorsPathString}")
      }
    }
    finally {
      watcher.shutdown()
    }
  }

  @Test
  fun `a created file reaches the vfs when watched before it exists`(): Unit = timeoutRunBlocking(timeout = 90.seconds) {
    assumeTrue(PathManager.findBinFile(OS.CURRENT.getBinaryName("fsnotifier")) != null, "The native file watcher is not available")
    val fileSystem = LocalFileSystem.getInstance() as LocalFileSystemImpl
    val watcher = fileSystem.fileWatcher
    watcher.startup(null)
    try {
      val parent = checkNotNull(outsideProjectDirFixture.get().refreshAndFindVirtualDirectory())
      val filePath = outsideProjectDirFixture.get().resolve("file.txt")
      val path = filePath.invariantSeparatorsPathString
      WatchRoots.getInstance().watch(filePath, false).use {
        pollAssertionsAsync(total = 30.seconds, interval = 200.milliseconds) {
          assertTrue(watcher.isOperational && !watcher.isSettingRoots, "The file watcher is not ready")
        }

        // Refresh the parent before creation so that a watcher reset does not mask a missing notification.
        parent.refresh(false, false)
        readAction {
          assertNull(parent.findChild("file.txt"))
        }
        filePath.writeText("content")

        pollAssertionsAsync(total = 30.seconds, interval = 200.milliseconds) {
          parent.refresh(false, false)
          readAction {
            assertNotNull(fileSystem.findFileByPathIfCached(path), "The VFS does not know $path")
          }
        }
      }
    }
    finally {
      watcher.shutdown()
    }
  }

  /** Registers a recursive CONTENT file set whose root does not exist: its parent does not exist either. */
  private suspend fun addFileSetWithNonExistingRoot(rootPath: Path) {
    WorkspaceFileIndexImpl.EP_NAME.point.registerExtension(IndexableKindFileSetTestContributor(), disposable)
    val workspaceModel = WorkspaceModel.getInstance(projectFixture.get())
    @Suppress("UsagesOfObsoleteApi")
    val rootUrl = workspaceModel.getVirtualFileUrlManager().fromPath(rootPath.toString())
    workspaceModel.update { storage ->
      storage.addEntity(IndexingTestEntity(listOf(rootUrl), emptyList(), NonPersistentEntitySource))
    }
  }

  /** Collects the watch roots, as a project open or any other roots change does. */
  private fun collectWatchRoots() {
    WorkspaceFileIndexEx.getInstance(projectFixture.get()).initializeBlocking()
    runWriteAction {
      ProjectRootManagerEx.getInstanceEx(projectFixture.get())
        .makeRootsChange(EmptyRunnable.getInstance(), RootsChangeRescanningInfo.NO_RESCAN_NEEDED)
    }
  }

  private fun watchedRootPaths(): Pair<Set<String>, Set<String>> {
    return (ProjectRootManager.getInstance(projectFixture.get()) as ProjectRootManagerComponent).watchedRootPaths
  }
}
