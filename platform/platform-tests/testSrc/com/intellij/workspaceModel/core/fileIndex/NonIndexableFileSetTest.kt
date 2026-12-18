// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.core.fileIndex

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.ContentIterator
import com.intellij.openapi.roots.ContentIteratorEx
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.roots.impl.assertIteratedContent
import com.intellij.openapi.util.io.IoTestUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileFilter
import com.intellij.openapi.vfs.newvfs.CacheAvoidingVirtualFile
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.backend.workspace.toVirtualFileUrl
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.newVirtualDirectory
import com.intellij.testFramework.newVirtualFile
import com.intellij.testFramework.workspaceModel.update
import com.intellij.util.ThreeState
import com.intellij.util.containers.TreeNodeProcessingResult
import com.intellij.util.indexing.iterateNonIndexableFilesImpl
import com.intellij.util.indexing.testEntities.IndexableKindFileSetTestContributor
import com.intellij.util.indexing.testEntities.IndexingTestEntity
import com.intellij.util.indexing.testEntities.NonIndexableKindFileSetTestContributor
import com.intellij.util.indexing.testEntities.NonIndexableTestEntity
import com.intellij.workspaceModel.core.fileIndex.impl.WorkspaceFileIndexEx
import com.intellij.workspaceModel.core.fileIndex.impl.WorkspaceFileIndexImpl
import com.intellij.workspaceModel.ide.NonPersistentEntitySource
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

@TestApplication
class NonIndexableFileSetTest {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)

  private val baseNonProjectDirFixture = vfsDeletedTempPathFixture()
  private val baseNonProjectDir: Path get() = baseNonProjectDirFixture.get()

  private val fileIndex
    get() = WorkspaceFileIndex.getInstance(projectFixture.get())

  private val projectFileIndex
    get() = ProjectFileIndex.getInstance(projectFixture.get())

  @TestDisposable
  private lateinit var disposable: Disposable
  private lateinit var customContentFileSetRoot: VirtualFile
  private lateinit var module: Module

  @BeforeEach
  fun setUp() {
    customContentFileSetRoot = baseNonProjectDir.newVirtualDirectory("root")
    module = projectFixture.get().createModule()
    WorkspaceFileIndexImpl.EP_NAME.point.registerExtension(NonIndexableKindFileSetTestContributor(), disposable)
    WorkspaceFileIndexImpl.EP_NAME.point.registerExtension(IndexableKindFileSetTestContributor(), disposable)
  }

  @Test
  fun `add a non indexable entity`() = runBlocking {
    val file = baseNonProjectDir.newVirtualFile("root/a.txt")
    val root = file.parent
    readAction {
      assertFalse(fileIndex.isInWorkspace(root))
      assertFalse(fileIndex.isInContent(root))
      assertFalse(fileIndex.isIndexable(root))
      assertIteratedContent(projectFixture.get(), mustNotContain = listOf(root, file))
    }

    val workspaceModel = projectFixture.get().serviceAsync<WorkspaceModel>()
    workspaceModel.update {
      val url = root.toVirtualFileUrl(workspaceModel.getVirtualFileUrlManager())
      it.addEntity(NonIndexableTestEntity(url, NonPersistentEntitySource))
    }

    readAction {
      assertTrue(fileIndex.isInWorkspace(file))
      assertTrue(fileIndex.isInContent(file))
      assertFalse(fileIndex.isIndexable(root))
      assertTrue(projectFileIndex.isInProjectOrExcluded(file))
      assertIteratedContent(projectFixture.get(), mustContain = listOf(root, file))
      val fileSet = fileIndex.findFileSet(file, true, true, true, true, true, true, true)
      assertNotNull(fileSet)
      assertEquals(WorkspaceFileKind.CONTENT_NON_INDEXABLE, fileSet!!.kind)
    }
  }

  @Test
  fun `non-existing non-indexable content root is in content by url`() = runBlocking {
    val workspaceModel = projectFixture.get().serviceAsync<WorkspaceModel>()
    val rootUrl = VfsUtilCore.pathToUrl(baseNonProjectDir.resolve("nonIndexableRoot").invariantSeparatorsPathString)
    workspaceModel.update {
      val url = workspaceModel.getVirtualFileUrlManager().storeAndGet(rootUrl)
      it.addEntity(NonIndexableTestEntity(url, NonPersistentEntitySource))
    }

    readAction {
      assertEquals(ThreeState.YES, fileIndex.isUrlInContent("$rootUrl/a.txt"))
    }
  }

  @Test
  fun `add a indexable and non indexable entity for the same file`() = runBlocking {
    val file = baseNonProjectDir.newVirtualFile("root/a.txt")
    val root = file.parent

    val workspaceModel = projectFixture.get().serviceAsync<WorkspaceModel>()
    workspaceModel.update {
      val url = root.toVirtualFileUrl(workspaceModel.getVirtualFileUrlManager())
      it.addEntity(NonIndexableTestEntity(url, NonPersistentEntitySource))
      it.addEntity(IndexingTestEntity(listOf(url), emptyList(), NonPersistentEntitySource))
      it.addEntity(NonIndexableTestEntity(url, NonPersistentEntitySource))
    }

    readAction {
      assertTrue(fileIndex.isInWorkspace(file))
      assertTrue(fileIndex.isInContent(file))
      assertTrue(projectFileIndex.isInProjectOrExcluded(file))
      assertTrue(fileIndex.isIndexable(root))
    }
  }

  @Test
  fun `process indexable content under a non-indexable root`() = runBlocking {
    val indexableFile = baseNonProjectDir.newVirtualFile("root/indexable/a.txt")
    val indexableRoot = indexableFile.parent
    val nonIndexableFile = baseNonProjectDir.newVirtualFile("root/non-indexable.txt")

    val workspaceModel = projectFixture.get().serviceAsync<WorkspaceModel>()
    workspaceModel.update {
      val urlManager = workspaceModel.getVirtualFileUrlManager()
      it.addEntity(NonIndexableTestEntity(customContentFileSetRoot.toVirtualFileUrl(urlManager), NonPersistentEntitySource))
      it.addEntity(IndexingTestEntity(listOf(indexableRoot.toVirtualFileUrl(urlManager)), emptyList(), NonPersistentEntitySource))
    }

    assertEquals(setOf(indexableRoot, indexableFile), processIndexableContentUnderDirectory(customContentFileSetRoot))
    readAction {
      assertFalse(fileIndex.isIndexable(nonIndexableFile))
    }
  }

  @Test
  fun `process indexable content skips non-indexable content`() = runBlocking {
    val indexableFile = baseNonProjectDir.newVirtualFile("root/indexable/a.txt")
    val nonIndexableFile = baseNonProjectDir.newVirtualFile("root/non-indexable/a.txt")
    val indexableRoot = indexableFile.parent
    val nonIndexableRoot = nonIndexableFile.parent

    val workspaceModel = projectFixture.get().serviceAsync<WorkspaceModel>()
    workspaceModel.update {
      val urlManager = workspaceModel.getVirtualFileUrlManager()
      it.addEntity(NonIndexableTestEntity(nonIndexableRoot.toVirtualFileUrl(urlManager), NonPersistentEntitySource))
      it.addEntity(IndexingTestEntity(listOf(indexableRoot.toVirtualFileUrl(urlManager)), emptyList(), NonPersistentEntitySource))
    }

    assertEquals(setOf(indexableRoot, indexableFile), processIndexableContentUnderDirectory(customContentFileSetRoot))
    readAction {
      assertFalse(fileIndex.isIndexable(nonIndexableFile))
    }
  }

  @Test
  fun `non-indexable walk does not descend into symlinks`() = runBlocking {
    assumeTrue(IoTestUtil.isSymLinkCreationSupported, "Can't create symlinks")
    baseNonProjectDir.newVirtualFile("root/a.txt")
    baseNonProjectDir.newVirtualFile("root/sub/b.txt")
    val outsideDir = baseNonProjectDir.newVirtualFile("outside/c.txt").parent
    val linkPath = customContentFileSetRoot.toNioPath().resolve("link")
    Files.createSymbolicLink(linkPath, outsideDir.toNioPath())
    assertNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(linkPath))

    val workspaceModel = projectFixture.get().serviceAsync<WorkspaceModel>()
    workspaceModel.update {
      val url = customContentFileSetRoot.toVirtualFileUrl(workspaceModel.getVirtualFileUrlManager())
      it.addEntity(NonIndexableTestEntity(url, NonPersistentEntitySource))
    }

    val rootPath = customContentFileSetRoot.path
    val visited = mutableListOf<VirtualFile>()
    assertTrue(iterateNonIndexableFilesImpl(projectFixture.get(), null, ContentIterator { file -> visited.add(file) }))

    val underRoot = visited.filter { it.path == rootPath || it.path.startsWith("$rootPath/") }
    assertEquals(setOf("", "a.txt", "sub", "sub/b.txt", "link"),
                 underRoot.mapTo(HashSet()) { it.path.removePrefix(rootPath).removePrefix("/") })
    assertTrue(underRoot.all { it is CacheAvoidingVirtualFile }, "walk must stay on cache-avoiding files: $underRoot")
  }

  private fun processIndexableContentUnderDirectory(root: VirtualFile): Set<VirtualFile> {
    val files = mutableSetOf<VirtualFile>()
    val processor = ContentIteratorEx { file ->
      files.add(file)
      TreeNodeProcessingResult.CONTINUE
    }
    val processed = WorkspaceFileIndexEx.getInstance(projectFixture.get())
      .processIndexableContentUnderDirectory(root, processor, VirtualFileFilter.ALL) { true }
    assertTrue(processed)
    return files
  }

  @Test
  fun `if parent directory is indexable, child also needs to be indexable`() = runBlocking {
    val file = baseNonProjectDir.newVirtualFile("indexable/non_indexable/a.txt")
    val nonIndexable = file.parent
    val indexable = file.parent.parent

    val workspaceModel = projectFixture.get().serviceAsync<WorkspaceModel>()
    val virtualFileManager = workspaceModel.getVirtualFileUrlManager()
    workspaceModel.update {
      it.addEntity(NonIndexableTestEntity(nonIndexable.toVirtualFileUrl(virtualFileManager), NonPersistentEntitySource))
      it.addEntity(IndexingTestEntity(listOf(indexable.toVirtualFileUrl(virtualFileManager)), emptyList(), NonPersistentEntitySource))
    }

    readAction {
      assertTrue(fileIndex.isIndexable(file))
    }
  }

}