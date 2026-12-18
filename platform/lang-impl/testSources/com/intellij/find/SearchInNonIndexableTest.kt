// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.find

import com.intellij.find.impl.FindInProjectUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.readAction
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.CacheAvoidingVirtualFile
import com.intellij.platform.backend.workspace.toVirtualFileUrl
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.testFramework.IndexingTestUtil.Companion.waitUntilIndexesAreReady
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.assertions.Assertions.assertThat
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.newVirtualDirectory
import com.intellij.testFramework.newVirtualFile
import com.intellij.usageView.UsageInfo
import com.intellij.util.CommonProcessors.CollectProcessor
import com.intellij.util.Processor
import com.intellij.util.indexing.FilesDeque
import com.intellij.util.indexing.testEntities.IndexableKindFileSetTestContributor
import com.intellij.util.indexing.testEntities.IndexingTestEntity
import com.intellij.util.indexing.testEntities.NonIndexableKindFileSetTestContributor
import com.intellij.util.indexing.testEntities.NonIndexableTestEntity
import com.intellij.util.indexing.testEntities.NonRecursiveFileSetContributor
import com.intellij.util.indexing.testEntities.NonRecursiveTestEntity
import com.intellij.workspaceModel.core.fileIndex.impl.WorkspaceFileIndexImpl
import com.intellij.workspaceModel.ide.NonPersistentEntitySource
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.util.Collections.synchronizedList
import kotlin.io.path.createDirectory

/**
 * Run with `-cp intellij.idea.ultimate.test.main`
 */
@TestApplication
@RegistryKey("find.in.files.in.non.indexable.enable", "true")
class SearchInNonIndexableTest() {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)
  private val baseDir get() = projectDirFixture.get()
  private val project get() = projectFixture.get()
  private val workspaceModel get() = project.workspaceModel
  private val urlManager get() = workspaceModel.getVirtualFileUrlManager()

  @TestDisposable
  private lateinit var disposable: Disposable


  @BeforeEach
  fun setup(): Unit = runBlocking {
    WorkspaceFileIndexImpl.EP_NAME.point.registerExtension(NonIndexableKindFileSetTestContributor(), disposable)
    WorkspaceFileIndexImpl.EP_NAME.point.registerExtension(IndexableKindFileSetTestContributor(), disposable)
    WorkspaceFileIndexImpl.EP_NAME.point.registerExtension(NonRecursiveFileSetContributor(), disposable)

    val nonIndexableDir = baseDir.newVirtualDirectory("non-indexable").toVirtualFileUrl(urlManager)
    baseDir.newVirtualFile("non-indexable/file1", "this is a file with some data".toByteArray())
    baseDir.newVirtualFile("non-indexable/file2", "this is a file with some <DELETED>".toByteArray())

    //do NOT use newVirtualDirectory() to avoid caching dir/files into VFS:
    val externalDir = baseDir.resolve("external-dir").createDirectory()
    Files.writeString(externalDir.resolve("external-file1"), "this is an external file with some data")

    val indexableDir = baseDir.newVirtualDirectory("indexable").toVirtualFileUrl(urlManager)
    baseDir.newVirtualFile("indexable/infile1", "this is a file with some data and indexes".toByteArray())

    val indexableNonRecursive = baseDir.newVirtualDirectory("non-indexable/indexable-non-recursive").toVirtualFileUrl(urlManager)
    baseDir.newVirtualFile("non-indexable/indexable-non-recursive/non-indexable-beats-non-recursive-content", "this is a file with some data".toByteArray())

    val excludedDir = baseDir.newVirtualDirectory("non-indexable/excluded").toVirtualFileUrl(urlManager)
    baseDir.newVirtualFile("non-indexable/excluded/file-in-excluded", "this is a file inside an excluded directory".toByteArray())

    project.workspaceModel.update("add non-indexable root") { storage ->
      storage.addEntity(NonIndexableTestEntity(nonIndexableDir, NonPersistentEntitySource))
      storage.addEntity(IndexingTestEntity(listOf(indexableDir), listOf(excludedDir), NonPersistentEntitySource))
      storage.addEntity(NonRecursiveTestEntity(indexableNonRecursive, NonPersistentEntitySource))
    }
    VfsTestUtil.syncRefresh()
    waitUntilIndexesAreReady(project)
  }

  @Test
  fun `non-indexable files deque`(): Unit = runBlocking {
    val deque = readAction { FilesDeque.nonIndexableDequeue(project) }
    val files = mutableListOf<VirtualFile>()
    while (true) {
      val file = readAction { deque.computeNext() } ?: break
      files.add(file)
    }
    val names = files.map { it.name }
    assertThat(names).containsExactlyInAnyOrder("non-indexable", "file1", "file2", "non-indexable-beats-non-recursive-content")

    for (file in files) {
      assertThat(file).isInstanceOf(CacheAvoidingVirtualFile::class.java)
        .describedAs { "nonIndexableFiles() should provide cache-avoiding files" }
    }
  }

  @Test
  fun `find 'data' in files`(): Unit = runBlocking {
    val model = model(stringToFind = "data")

    val usages = synchronizedList<UsageInfo?>(ArrayList())
    val consumer: Processor<UsageInfo?> = CollectProcessor<UsageInfo?>(usages)
    val presentation = FindInProjectUtil.setupProcessPresentation(false, FindInProjectUtil.setupViewPresentation(false, model))

    FindInProjectUtil.findUsages(model, project, consumer, presentation)
    val fileNames = usages.map { it!!.virtualFile!!.name }
    assertThat(fileNames).containsExactlyInAnyOrder("file1", "infile1", "non-indexable-beats-non-recursive-content")
  }


  @Test
  @RegistryKey("find.in.files.in.non.indexable.enable", "false")
  fun `find 'data' only in indexable`(): Unit = runBlocking {
    val model = model(stringToFind = "data")

    val usages = synchronizedList<UsageInfo?>(ArrayList())
    val consumer: Processor<UsageInfo?> = CollectProcessor<UsageInfo?>(usages)
    val presentation = FindInProjectUtil.setupProcessPresentation(false, FindInProjectUtil.setupViewPresentation(false, model))

    FindInProjectUtil.findUsages(model, project, consumer, presentation)
    val fileNames = usages.map { it!!.virtualFile!!.name }
    assertThat(fileNames).containsExactlyInAnyOrder("infile1")
  }

  @Test
  fun `find 'indexes' only in indexable`(): Unit = runBlocking {
    val model = model(stringToFind = "indexes")

    val usages = synchronizedList<UsageInfo?>(ArrayList())
    val consumer: Processor<UsageInfo?> = CollectProcessor<UsageInfo?>(usages)
    val presentation = FindInProjectUtil.setupProcessPresentation(false, FindInProjectUtil.setupViewPresentation(false, model))

    FindInProjectUtil.findUsages(model, project, consumer, presentation)
    val fileNames = usages.map { it!!.virtualFile!!.name }
    assertThat(fileNames).containsExactlyInAnyOrder("infile1")
  }

  @Test
  fun `string could be found in a directory outside VFS`(): Unit = runBlocking {
    val model = model(stringToFind = "external").apply {
      isProjectScope = false
      directoryName = baseDir.toString() + "/external-dir/"
    }
    model.customScope

    val usages = synchronizedList<UsageInfo?>(ArrayList())
    val consumer: Processor<UsageInfo?> = CollectProcessor<UsageInfo?>(usages)
    val presentation = FindInProjectUtil.setupProcessPresentation(false, FindInProjectUtil.setupViewPresentation(false, model))

    FindInProjectUtil.findUsages(model, project, consumer, presentation)

    val fileNames = usages.map { it!!.virtualFile!!.name }
    assertThat(fileNames).containsExactlyInAnyOrder("external-file1")

    val cacheAvoidingFiles = usages.count { it!!.virtualFile is CacheAvoidingVirtualFile }
    assertThat(cacheAvoidingFiles)
      .describedAs { "Search in an external directory should produce CacheAvoidingVirtualFile by default" }
      .isEqualTo(1)
  }

  @Test
  fun `don't traverse non indexable when scope is directory`() {
    val model = model("a").apply {
      isProjectScope = false
      directoryName = baseDir.resolve("indexable").toString()
    }

    val usages = synchronizedList<UsageInfo?>(ArrayList())
    val consumer: Processor<UsageInfo?> = CollectProcessor<UsageInfo?>(usages)
    val presentation = FindInProjectUtil.setupProcessPresentation(false, FindInProjectUtil.setupViewPresentation(false, model))

    FindInProjectUtil.findUsages(model, project, consumer, presentation)

    assertThat(usages).isNotEmpty()

    val files = usages.map { baseDir.relativize(it!!.virtualFile!!.toNioPath()).toString() }.distinct()
    assertThat(files).noneMatch { it.contains("non-indexable") }
  }


  private fun model(stringToFind: String): FindModel = FindModel().apply {
    this.stringToFind = stringToFind
    stringToReplace = ""
    isReplaceState = false
    isWholeWordsOnly = false
    searchContext = FindModel.SearchContext.ANY
    isFromCursor = false
    isForward = true
    isGlobal = true
    isRegularExpressions = false
    regExpFlags = 0
    isCaseSensitive = false
    isMultipleFiles = true
    isPromptOnReplace = true
    isReplaceAll = false
    isProjectScope = true
    directoryName = null
    isWithSubdirectories = true
    isSearchInProjectFiles = false
    fileFilter = null
    moduleName = null
    customScopeName = null
  }
}
