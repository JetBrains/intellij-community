// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.codeWithMe.ClientId
import com.intellij.codeWithMe.asContextElement
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.client.ClientProjectSession
import com.intellij.openapi.client.ClientProjectSessionImpl
import com.intellij.openapi.client.ClientSessionsManager
import com.intellij.openapi.client.ClientType
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.fileEditor.impl.EditorSplitterState
import com.intellij.openapi.fileEditor.impl.EditorTabTitleProvider
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager
import com.intellij.openapi.fileEditor.workspace.impl.projectEditorSplitters
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.fileTypes.UserBinaryFileType
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.util.awaitWithCheckCanceled
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.impl.ProjectImpl
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.JDOMUtil
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.openapi.vfs.FileIdAdapter
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.platform.fileEditor.FileEntry
import com.intellij.testFramework.BinaryLightVirtualFile
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.SystemProperty
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.registerServiceInstance
import com.intellij.testFramework.replaceService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.jdom.Element
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.awt.EventQueue
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

@TestApplication
@Suppress("DEPRECATION")
class FileEditorManagerStateRestoreTest : FileEditorManagerTestBase() {
  @Test
  @Timeout(30)
  fun testInitFromBackgroundThread(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    assertThat(EventQueue.isDispatchThread()).isFalse()
    val fileEditorManager = manager
    fileEditorManager.loadState(JDOMUtil.load(getXMLText()))

    val (editorComponent, editorState) = fileEditorManager.init()
    assertThat(editorComponent).isSameAs(fileEditorManager.mainSplitters)
    assertThat(editorState).isNotNull()

    val (repeatedEditorComponent, consumedEditorState) = fileEditorManager.init()
    assertThat(repeatedEditorComponent).isSameAs(editorComponent)
    assertThat(consumedEditorState).isNull()
  }

  @Test
  fun `getState writes the tree of the workspace manager`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = openSourceFile("1.txt")

    val state = assertThatNotNull(manager.getState())
    assertThat(JDOMUtil.write(state)).contains(file.url)

    val expected = Element("state")
    projectEditorSplitters(project).writeExternal(expected)
    assertThat(JDOMUtil.write(state)).isEqualTo(JDOMUtil.write(expected))
  }

  @Test
  fun `a restore records the selection history in the tree`(): Unit = timeoutRunBlocking {
    val file = LightVirtualFile("restored.txt", PlainTextFileType.INSTANCE, "text")
    val state = createRestoreState(file)
    try {
      manager.mainSplitters.createTestEditors(state)
      withContext(Dispatchers.EDT) {
        val window = manager.windows.single { it.getComposite(file) != null }
        val workspaceManager = WorkspaceFileEditorManager.getInstance(project)
        assertThat(workspaceManager.getTabSelectionHistory()).contains(window to requireNotNull(window.getComposite(file)))
        assertThat(manager.getSelectionHistoryList()).contains(file to window)
      }
    }
    finally {
      withContext(Dispatchers.EDT) { manager.closeFile(file) }
    }
  }

  @Test
  @SystemProperty(propertyKey = "idea.delayed.editor.composite", propertyValue = "true")
  fun testDelayedEditorStateIsReadBeforeTheEditorsArePublished(): Unit = timeoutRunBlocking {
    val release = CompletableDeferred<Unit>()
    val selectedFile = LightVirtualFile("selected.txt", PlainTextFileType.INSTANCE, "text")
    val delayedFile = LightVirtualFile("delayed.txt", PlainTextFileType.INSTANCE, "text")
    val provider = object : MockFileEditorProvider(editorTypeId = "delayed", policy = FileEditorPolicy.HIDE_DEFAULT_EDITOR),
                            AsyncFileEditorProvider {
      override fun accept(project: Project, file: VirtualFile): Boolean = file === delayedFile

      override suspend fun createFileEditor(
        project: Project,
        file: VirtualFile,
        document: Document?,
        editorCoroutineScope: CoroutineScope,
      ): FileEditor {
        release.await()
        return createEditor(project, file)
      }

      override fun readState(sourceElement: Element, project: Project, file: Lazy<VirtualFile?>): FileEditorState {
        return DelayedEditorState(sourceElement.getAttributeValue("value"))
      }
    }
    registerProvider(provider)
    val state = createRestoreState(selectedFile, delayedFile) { file ->
      if (file === delayedFile) """<provider selected="true" editor-type-id="delayed"><state value="saved" /></provider>""" else ""
    }
    try {
      manager.mainSplitters.createTestEditors(state)
      val composite = withContext(Dispatchers.EDT) {
        assertThatNotNull(manager.windows.firstNotNullOfOrNull { it.getComposite(delayedFile) })
      }
      withContext(Dispatchers.EDT) {
        assertThat(composite.isAvailable()).isFalse()
        assertThat(manager.readDelayedEditorState(composite, provider)).isEqualTo(DelayedEditorState("saved"))
        assertThat(composite.allEditors).isEmpty()
      }

      release.complete(Unit)
      composite.waitForAvailable()

      withContext(Dispatchers.EDT) {
        assertThat(manager.readDelayedEditorState(composite, provider)).describedAs("the state after the editors").isNull()
      }
    }
    finally {
      release.complete(Unit)
      withContext(Dispatchers.EDT) {
        manager.closeFile(delayedFile)
        manager.closeFile(selectedFile)
      }
    }
  }

  private data class DelayedEditorState(val value: String?) : FileEditorState {
    override fun canBeMergedWith(otherState: FileEditorState, level: FileEditorStateLevel): Boolean = false
  }

  /**
   * Restores [files] as the project open restores a saved editor layout. The first file is the selected tab.
   * [entryContent] gives the saved provider states of each file.
   */
  private fun createRestoreState(vararg files: VirtualFile, entryContent: (VirtualFile) -> String = { "" }): EditorSplitterState {
    val adapter = FileIdAdapter.getInstance()
    ApplicationManager.getApplication().replaceService(FileIdAdapter::class.java, object : FileIdAdapter by adapter {
      override fun getFile(fileEntry: FileEntry, virtualFileManager: VirtualFileManager, project: Project): VirtualFile? {
        return files.firstOrNull { it.url == fileEntry.url } ?: adapter.getFile(fileEntry, virtualFileManager, project)
      }
    }, disposable)
    val entries = files.mapIndexed { index, file ->
      """<file current-in-tab="${index == 0}"><entry file="${file.url}">${entryContent(file)}</entry></file>"""
    }.joinToString("")
    return EditorSplitterState(JDOMUtil.load("<component><leaf>$entries</leaf></component>"))
  }

  @Test
  fun testRestoredCharsetReadStartsAfterSkeleton(): Unit = timeoutRunBlocking {
    val started = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)
    val file = object : BinaryLightVirtualFile("charset.txt", PlainTextFileType.INSTANCE, "text".toByteArray()) {
      override fun isCharsetSet(): Boolean = false

      override fun contentsToByteArray(cacheContent: Boolean): ByteArray {
        assertThat(ApplicationManager.getApplication().isDispatchThread).isFalse()
        assertThatNotNull(ProgressManager.getInstance().progressIndicator)
        started.complete(Unit)
        awaitWithCheckCanceled { release.await(10, TimeUnit.MILLISECONDS) }
        ProgressManager.checkCanceled()
        return super.contentsToByteArray(cacheContent)
      }
    }
    val application = ApplicationManager.getApplication()
    val adapter = FileIdAdapter.getInstance()
    application.replaceService(FileIdAdapter::class.java, object : FileIdAdapter by adapter {
      override fun getFile(fileEntry: FileEntry, virtualFileManager: VirtualFileManager, project: Project): VirtualFile? {
        return if (fileEntry.url == file.url) file else adapter.getFile(fileEntry, virtualFileManager, project)
      }
    }, disposable)
    val state = EditorSplitterState(JDOMUtil.load("""
      <component>
        <leaf>
          <file current-in-tab="true"><entry file="${file.url}" /></file>
        </leaf>
      </component>
    """))
    try {
      manager.mainSplitters.restoreEditors(state)
      started.await()
      val composite = withContext(Dispatchers.EDT) {
        assertThatNotNull(manager.getComposite(file)).also { assertThat(it.isAvailable()).isFalse() }
      }
      release.countDown()
      composite.availableJob.join()
      withContext(Dispatchers.EDT) {
        assertThat(manager.isFileOpen(file)).isTrue()
        assertThat(composite.allEditors).hasSize(1)
      }
    }
    finally {
      release.countDown()
      withContext(Dispatchers.EDT) { manager.closeFile(file) }
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  @SystemProperty(propertyKey = "idea.delayed.editor.composite", propertyValue = "true")
  fun testRestoredBackgroundTabPreloadsOnce(cancel: Boolean): Unit = timeoutRunBlocking {
    val started = CompletableDeferred<Unit>()
    val stopped = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)
    val reads = AtomicInteger()
    val file = object : BinaryLightVirtualFile("lazy.bin", object : UserBinaryFileType() {}, byteArrayOf(0)) {
      override fun isCharsetSet(): Boolean = false

      override fun contentsToByteArray(cacheContent: Boolean): ByteArray {
        assertThat(ApplicationManager.getApplication().isDispatchThread).isFalse()
        assertThatNotNull(ProgressManager.getInstance().progressIndicator)
        reads.incrementAndGet()
        started.complete(Unit)
        try {
          awaitWithCheckCanceled { release.await(10, TimeUnit.MILLISECONDS) }
          ProgressManager.checkCanceled()
          return super.contentsToByteArray(cacheContent)
        }
        finally {
          stopped.complete(Unit)
        }
      }
    }
    val selectedFile = LightVirtualFile("selected.txt", PlainTextFileType.INSTANCE, "text")
    val state = createRestoreState(selectedFile, file)
    val targetFile = file
    registerProvider(object : MockFileEditorProvider(policy = FileEditorPolicy.HIDE_DEFAULT_EDITOR), DumbAware {
      override fun accept(project: Project, file: VirtualFile): Boolean = file === targetFile
    })
    EditorTabTitleProvider.EP_NAME.point.registerExtension(object : EditorTabTitleProvider {
      override fun getEditorTabTitle(project: Project, file: VirtualFile): String? = if (file === targetFile) "Prepared tab" else null

      override fun getEditorTabTooltipHtml(project: Project, virtualFile: VirtualFile): HtmlChunk? =
        if (virtualFile === targetFile) HtmlChunk.text("Prepared tooltip") else null
    }, LoadingOrder.FIRST, disposable)
    val progress = captureFilePreparation(file, expectedVisibleInStatusBar = false)
    try {
      manager.mainSplitters.createTestEditors(state)
      withTimeout(5.seconds) { started.await() }
      val composite = withContext(Dispatchers.EDT) {
        val window = manager.windows.single { it.getComposite(file) != null }
        assertThatNotNull(window.getComposite(file)).also {
          assertThat(it.isAvailable()).isFalse()
        }
      }
      if (cancel) {
        withContext(Dispatchers.EDT) { composite.initDeferred.complete(Unit) }
        withTimeout(5.seconds) { progress.started.await() }.cancel()
        withTimeout(5.seconds) { stopped.await() }
        waitUntil { withContext(Dispatchers.EDT) { manager.getComposite(file) == null } }
        assertThat(composite.isDisposed()).isTrue()
      }
      else {
        release.countDown()
        waitUntil {
          withContext(Dispatchers.EDT) {
            val tab = manager.windows.single { it.getComposite(file) != null }.findCompositeAndTab(file)!!.second
            tab.text == "Prepared tab" && tab.tooltipHtmlText?.toString()?.contains("Prepared tooltip") == true
          }
        }
        composite.waitForAvailable()
        assertThat(composite.allEditors).hasSize(1)
      }
      assertThat(reads.get()).isEqualTo(1)
    }
    finally {
      release.countDown()
      withContext(Dispatchers.EDT) {
        manager.closeFile(file)
        manager.closeFile(selectedFile)
      }
    }
  }

  @Test
  fun testRestoreStartsAtTheProjectManager(): Unit = timeoutRunBlocking {
    val first = LightVirtualFile("first.txt", PlainTextFileType.INSTANCE, "first")
    val second = LightVirtualFile("second.txt", PlainTextFileType.INSTANCE, "second")
    val state = createRestoreState(first, second)
    try {
      assertThat(manager.restoreTabs(requestFocus = false, isLazyComposite = false, state = state)).isTrue()
      withContext(Dispatchers.EDT) {
        val window = manager.windows.single { it.getComposite(first) != null }
        assertThat(window.composites().map { it.file }.toList()).containsExactly(first, second)
        assertThat(manager.openFiles).contains(first, second)
      }
    }
    finally {
      withContext(Dispatchers.EDT) {
        manager.closeFile(first)
        manager.closeFile(second)
      }
    }
  }

  @Test
  fun testRestoreOfOneWindowKeepsTheOrderAndThePin(): Unit = timeoutRunBlocking {
    val kept = LightVirtualFile("kept.txt", PlainTextFileType.INSTANCE, "kept")
    val restored = LightVirtualFile("restored.txt", PlainTextFileType.INSTANCE, "restored")
    val closed = LightVirtualFile("closed.txt", PlainTextFileType.INSTANCE, "closed")
    // installs the file lookup of the three files
    createRestoreState(kept, restored, closed)
    val entries = assertThatNotNull(EditorSplitterState(JDOMUtil.load("""
      <component>
        <leaf>
          <file pinned="true"><entry file="${restored.url}" /></file>
          <file current-in-tab="true"><entry file="${kept.url}" /></file>
        </leaf>
      </component>
    """)).leaf).files
    try {
      val (window, keptComposite) = withContext(Dispatchers.EDT) {
        manager.openFile(kept, true)
        manager.openFile(closed, true)
        val window = currentWindow()
        window to assertThatNotNull(window.getComposite(kept))
      }

      manager.restoreTabs(window.tabPlace(), entries)

      withContext(Dispatchers.EDT) {
        assertThat(window.composites().map { it.file }.toList()).containsExactly(restored, kept)
        assertThat(window.getComposite(kept)).isSameAs(keptComposite)
        assertThat(assertThatNotNull(window.getComposite(restored)).isPinned).isTrue()
        assertThat(keptComposite.isPinned).isFalse()
        assertThat(window.selectedFile).isEqualTo(kept)
        assertThat(manager.isFileOpen(closed)).isFalse()
        assertThat(manager.openFiles).contains(restored, kept)
      }
    }
    finally {
      withContext(Dispatchers.EDT) {
        manager.closeFile(kept)
        manager.closeFile(restored)
        manager.closeFile(closed)
      }
    }
  }
}
