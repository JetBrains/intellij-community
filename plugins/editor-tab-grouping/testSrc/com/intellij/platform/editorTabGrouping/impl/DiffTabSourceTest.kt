// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.editorTabGrouping.impl

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.chains.DiffRequestProducer
import com.intellij.diff.chains.SimpleDiffRequestProducer
import com.intellij.diff.contents.DiffContent
import com.intellij.diff.editor.DiffEditorViewerFileEditor
import com.intellij.diff.editor.DiffViewerVirtualFile
import com.intellij.diff.impl.DiffRequestProcessor
import com.intellij.diff.requests.DiffRequest
import com.intellij.diff.requests.ErrorDiffRequest
import com.intellij.diff.requests.LoadingDiffRequest
import com.intellij.diff.requests.NoDiffRequest
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.diff.tools.combined.CombinedBlockId
import com.intellij.diff.tools.combined.CombinedBlockProducer
import com.intellij.diff.tools.combined.CombinedDiffManager
import com.intellij.diff.tools.combined.CombinedPathBlockId
import com.intellij.diff.util.DiffUserDataKeysEx.ScrollToPolicy
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vcs.FilePath
import com.intellij.openapi.vcs.LocalFilePath
import com.intellij.openapi.vcs.UrlFilePath
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.nio.file.Path

@TestApplication
@Timeout(30)
class DiffTabSourceTest {
  private val projectFixture = projectFixture()
  private val contentFactory get() = DiffContentFactory.getInstance()

  @Test
  fun `a file gives itself and text gives nothing`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val file = LightVirtualFile("File.txt", "text")
    assertEquals(TabSource.Known(files = setOf(file)), request(content(file), contentFactory.create("clipboard")).tabSource())
    val highlighted = contentFactory.create(projectFixture.get(), "text", file)
    val source = request(highlighted, contentFactory.create("clipboard")).tabSource() as TabSource.Known
    assertFalse(file in source.files, "The file of the highlighting is not the source")
  }

  @Test
  fun `a request without its contents tells whether it loads`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    assertEquals(TabSource.Loading, LoadingDiffRequest().tabSource())
    assertEquals(TabSource.Known(), NoDiffRequest.INSTANCE.tabSource())
    assertEquals(TabSource.Unavailable, ErrorDiffRequest("error").tabSource())
  }

  @Test
  fun `a tab follows the request of its own editor`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val project = projectFixture.get()
    val first = LightVirtualFile("First.txt", "first")
    val second = LightVirtualFile("Second.txt", "second")
    val processor = TestProcessor(project)
    val file = object : DiffViewerVirtualFile("Diff") {
      override fun createViewer(project: Project) = error("The source must create no viewer")
    }
    val editor = DiffEditorViewerFileEditor(project, file, processor)
    val editors = MutableStateFlow<List<FileEditor>?>(null)
    val sources = ArrayList<TabSource>()
    val flow = checkNotNull(tabSources(file) { editors })
    val job = launch(start = CoroutineStart.UNDISPATCHED) { flow.collect(sources::add) }
    try {
      suspend fun awaitLast(expected: TabSource) = waitUntil("$expected") { sources.lastOrNull() == expected }

      awaitLast(TabSource.Loading)
      processor.show(request(content(first), contentFactory.createEmpty()))
      editors.value = listOf(editor)
      awaitLast(TabSource.Known(files = setOf(first)))
      processor.show(request(content(first), content(second)))
      awaitLast(TabSource.Known(files = setOf(first, second)))
      processor.show(LoadingDiffRequest())
      awaitLast(TabSource.Loading)
      processor.show(NoDiffRequest.INSTANCE)
      awaitLast(TabSource.Known())
      editors.value = emptyList()
      awaitLast(TabSource.Unavailable)
    }
    finally {
      job.cancelAndJoin()
      Disposer.dispose(editor)
    }
  }

  @Test
  fun `a combined diff tab gives the paths of all its blocks and follows them`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val project = projectFixture.get()
    val processor = CombinedDiffManager.getInstance(project).createProcessor()
    val file = object : DiffViewerVirtualFile("Combined") {
      override fun createViewer(project: Project) = error("The source must create no viewer")
    }
    val editor = DiffEditorViewerFileEditor(project, file, processor)
    val sources = ArrayList<TabSource>()
    val flow = checkNotNull(tabSources(file) { flowOf(listOf(editor)) })
    val job = launch(start = CoroutineStart.UNDISPATCHED) { flow.collect(sources::add) }
    try {
      suspend fun awaitLast(expected: TabSource) = waitUntil("$expected") { sources.lastOrNull() == expected }

      awaitLast(TabSource.Known())
      processor.setBlocks(listOf(block("/a/First.txt"), block("/b/Second.txt")))
      awaitLast(TabSource.Known(paths = setOf(Path.of(localPath("/a/First.txt")), Path.of(localPath("/b/Second.txt")))))
      processor.setBlocks(listOf(block("/a/First.txt")))
      awaitLast(TabSource.Known(paths = setOf(Path.of(localPath("/a/First.txt")))))
      processor.setBlocks(emptyList())
      awaitLast(TabSource.Known())
    }
    finally {
      job.cancelAndJoin()
      Disposer.dispose(editor)
    }
  }

  @Test
  fun `a block with no full local path leaves a combined diff without a source`() {
    val local = block("/a/File.txt")
    assertEquals(TabSource.Unavailable, listOf(local, block(LocalFilePath("src/File.txt", false))).tabSource())
    assertEquals(TabSource.Unavailable, listOf(local, block(UrlFilePath("https://example.com/File.txt", false))).tabSource())
    assertEquals(TabSource.Unavailable, listOf(local, CombinedBlockProducer(object : CombinedBlockId {}, producer())).tabSource())
  }

  private fun block(path: String) = block(LocalFilePath(localPath(path), false))

  private fun block(path: FilePath) = CombinedBlockProducer(CombinedPathBlockId(path, null), producer())

  private fun producer(): DiffRequestProducer = SimpleDiffRequestProducer.create("Block") { NoDiffRequest.INSTANCE }

  private fun content(file: LightVirtualFile): DiffContent = contentFactory.create(projectFixture.get(), file)

  private fun request(before: DiffContent, after: DiffContent) = SimpleDiffRequest("Diff", before, after, null, null)

  private class TestProcessor(project: Project) : DiffRequestProcessor(project) {
    private var request: DiffRequest = NoDiffRequest.INSTANCE

    fun show(request: DiffRequest) {
      this.request = request
      updateRequest(true)
    }

    override fun updateRequest(force: Boolean, scrollToChangePolicy: ScrollToPolicy?) {
      applyRequest(request, force, scrollToChangePolicy)
    }
  }
}
