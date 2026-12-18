// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.core.fileIndex

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ContentIteratorEx
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileFilter
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.ex.temp.TempFileSystem
import com.intellij.openapi.vfs.newvfs.NewVirtualFile
import com.intellij.platform.backend.workspace.toVirtualFileUrl
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.workspace.jps.entities.ContentRootEntity
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.storage.impl.url.toVirtualFileUrl
import com.intellij.platform.workspace.storage.url.VirtualFileUrl
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.utils.io.createDirectory
import com.intellij.util.containers.TreeNodeProcessingResult
import com.intellij.workspaceModel.core.fileIndex.impl.WorkspaceFileIndexEx
import com.intellij.workspaceModel.ide.NonPersistentEntitySource
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Path

@TestApplication
internal class IterateContentUnderExcludedDirectoryTest {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)
  private val rootDirFixture = vfsDeletedTempPathFixture()
  private val rootDir: Path get() = rootDirFixture.get()

  private val project: Project get() = projectFixture.get()

  @Test
  fun `file set filter is called without read lock when custom filter is null`(): Unit = runBlocking {
    val contentRoot = createContentRoot("content")
    val readStates = mutableListOf<Boolean>()
    val processor = ContentIteratorEx { _ -> TreeNodeProcessingResult.CONTINUE }

    WorkspaceFileIndexEx.getInstance(project)
      .processContentUnderDirectory(contentRoot, processor, null) {
        readStates.add(ApplicationManager.getApplication().isReadAccessAllowed)
        true
      }

    assertThat(readStates).isNotEmpty()
    assertThat(readStates).containsOnly(false)
  }

  @Test
  fun `custom filter is called with read lock`(): Unit = runBlocking {
    val contentRoot = createContentRoot("content")
    val fileSetFilterReadStates = mutableListOf<Boolean>()
    val customFilterReadStates = mutableListOf<Boolean>()
    val processor = ContentIteratorEx { _ -> TreeNodeProcessingResult.CONTINUE }
    val customFilter = VirtualFileFilter {
      customFilterReadStates.add(ApplicationManager.getApplication().isReadAccessAllowed)
      true
    }

    WorkspaceFileIndexEx.getInstance(project)
      .processContentUnderDirectory(contentRoot, processor, customFilter) {
        fileSetFilterReadStates.add(ApplicationManager.getApplication().isReadAccessAllowed)
        true
      }

    assertThat(fileSetFilterReadStates).isNotEmpty()
    assertThat(fileSetFilterReadStates).containsOnly(false)
    assertThat(customFilterReadStates).isNotEmpty()
    assertThat(customFilterReadStates).containsOnly(true)
  }

  @Test
  fun `content fileset under exclude by-pattern`(): Unit = runBlocking {
    // Use TempFileSystem directly to avoid VFS refresh/events: local history listens to them and may call
    // processContentUnderDirectory before this test checks that excludedByPattern has no cached VirtualFileUrl.
    val testRoot = createTempDirectory(TempFileSystem.getInstance().findFileByPath("/")!!,
                                       "iterateContentUnderExcludedDirectory-${System.nanoTime()}")
    val contentRoot = createTempDirectory(testRoot, "content")
    val contentFile = createTempFile(contentRoot, "contentFile.txt")
    val excludedByPattern = createTempDirectory(contentRoot, "excludedByPattern")
    val contentUnderExclude = createTempDirectory(excludedByPattern, "some/other/dirs/between/contentUnderExclude")
    val innerContentFile = createTempFile(contentUnderExclude, "innerContentFile.txt")

    val contentRootVfu = contentRoot.toVirtualFileUrl()
    val contentRootUnderExcludeVfu = contentUnderExclude.toVirtualFileUrl()
    project.workspaceModel.update("create content roots") { storage ->
      val moduleEntity = ModuleEntity("module", emptyList(), NonPersistentEntitySource) {
        contentRoots = listOf(ContentRootEntity(contentRootVfu, listOf(excludedByPattern.name), NonPersistentEntitySource),
                              ContentRootEntity(contentRootUnderExcludeVfu, emptyList(), NonPersistentEntitySource))
      }
      val m = storage.addEntity(moduleEntity)
    }
    assertThat(project.workspaceModel.getVirtualFileUrlManager().get(excludedByPattern.url)).isNull()

    val files = mutableSetOf<VirtualFile>()
    val processor = ContentIteratorEx { file ->
      files.add(file)
      TreeNodeProcessingResult.CONTINUE
    }

    WorkspaceFileIndexEx.getInstance(project)
      .processContentUnderDirectory(contentRoot, processor, VirtualFileFilter.ALL) { true }

    assertThat(files).containsExactlyInAnyOrder(contentRoot, contentFile, contentUnderExclude, innerContentFile)
  }

  @Test
  fun `does not resolve uncached virtual files under excluded directory`(): Unit = runBlocking {
    val contentRootPath = rootDir.createDirectory("content")
    val uncachedPath = rootDir.createDirectory("content/excluded/uncached")
    val contentRoot = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(contentRootPath)!!

    val urlManager = project.workspaceModel.getVirtualFileUrlManager()
    val contentRootUrl = contentRootPath.toVirtualFileUrl(urlManager)
    val uncachedUrl = uncachedPath.toVirtualFileUrl(urlManager)

    project.workspaceModel.update("create content root") { storage ->
      storage.addEntity(ModuleEntity("module", emptyList(), NonPersistentEntitySource) {
        contentRoots = listOf(ContentRootEntity(contentRootUrl, listOf("excluded"), NonPersistentEntitySource))
      })
    }

    assertThat(VfsUtil.findFileByUrlIfCached(uncachedUrl.url)).isNull()

    val processor = ContentIteratorEx { _ -> TreeNodeProcessingResult.CONTINUE }
    WorkspaceFileIndexEx.getInstance(project)
      .processContentUnderDirectory(contentRoot, processor, VirtualFileFilter.ALL) { true }

    assertThat(VfsUtil.findFileByUrlIfCached(uncachedUrl.url)).isNull()
  }

  @Test
  fun `does not call getChildren on an excluded directory`(): Unit = runBlocking {
    // Use TempFileSystem directly to avoid VFS refresh/events: local history listens to them and may call
    // processContentUnderDirectory before this test checks the excluded directory.
    val testRoot = createTempDirectory(TempFileSystem.getInstance().findFileByPath("/")!!,
                                       "iterateContentUnderExcludedDirectory-${System.nanoTime()}")
    val contentRoot = createTempDirectory(testRoot, "content")
    val excludedDirectory = createTempDirectory(contentRoot, "excluded") as NewVirtualFile
    val contentUnderExclude = createTempDirectory(excludedDirectory, "contentUnderExclude")

    val contentRootVfu = contentRoot.toVirtualFileUrl()
    val contentRootUnderExcludeVfu = contentUnderExclude.toVirtualFileUrl()
    project.workspaceModel.update("create content roots") { storage ->
      storage.addEntity(ModuleEntity("module", emptyList(), NonPersistentEntitySource) {
        contentRoots = listOf(ContentRootEntity(contentRootVfu, listOf(excludedDirectory.name), NonPersistentEntitySource),
                              ContentRootEntity(contentRootUnderExcludeVfu, emptyList(), NonPersistentEntitySource))
      })
    }
    IndexingTestUtil.waitUntilIndexesAreReady(project)

    assertThat(excludedDirectory.allChildrenLoaded()).isFalse

    val processedFiles = mutableListOf<VirtualFile>()
    val processor = ContentIteratorEx { file ->
      processedFiles.add(file)
      TreeNodeProcessingResult.CONTINUE
    }

    WorkspaceFileIndexEx.getInstance(project)
      .processContentUnderDirectory(excludedDirectory, processor, VirtualFileFilter.ALL) { true }

    assertThat(processedFiles).containsExactly(contentUnderExclude)
    assertThat(excludedDirectory.allChildrenLoaded()).isFalse
  }

  private fun VirtualFile.toVirtualFileUrl(): VirtualFileUrl =
    this.toVirtualFileUrl(project.workspaceModel.getVirtualFileUrlManager())

  private suspend fun createContentRoot(relativePath: String): VirtualFile {
    val contentRootPath = rootDir.createDirectory(relativePath)
    val contentRoot = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(contentRootPath)!!
    val urlManager = project.workspaceModel.getVirtualFileUrlManager()
    val contentRootUrl = contentRootPath.toVirtualFileUrl(urlManager)
    project.workspaceModel.update("create content root") { storage ->
      storage.addEntity(ModuleEntity("module", emptyList(), NonPersistentEntitySource) {
        contentRoots = listOf(ContentRootEntity(contentRootUrl, emptyList(), NonPersistentEntitySource))
      })
    }
    return contentRoot
  }

  private fun createTempDirectory(parent: VirtualFile, relativePath: String): VirtualFile {
    val fileSystem = TempFileSystem.getInstance()
    return relativePath.split('/').fold(parent) { currentParent, name ->
      fileSystem.createChildDirectory(this, currentParent, name)
      fileSystem.findFileByPath(childPath(currentParent, name))!!
    }
  }

  private fun createTempFile(parent: VirtualFile, name: String): VirtualFile {
    val fileSystem = TempFileSystem.getInstance()
    fileSystem.createChildFile(this, parent, name)
    return fileSystem.findFileByPath(childPath(parent, name))!!
  }

  private fun childPath(parent: VirtualFile, childName: String): String =
    if (parent.path == "/") "/$childName" else "${parent.path}/$childName"
}
