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
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorCompositeProvider
import com.intellij.openapi.fileEditor.impl.EditorSplitterState
import com.intellij.openapi.fileEditor.impl.EditorTabTitleProvider
import com.intellij.openapi.fileEditor.impl.FileEditorOpenOptionsHint
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager
import com.intellij.openapi.fileEditor.workspace.impl.WorkspaceFileEditorManagerImpl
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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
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
import java.util.concurrent.atomic.AtomicReference
import javax.swing.SwingConstants
import kotlin.time.Duration.Companion.seconds

@TestApplication
@Suppress("DEPRECATION")
class FileEditorManagerStateRestoreTest : FileEditorManagerTestBase() {
  /** The workspace manager holds the saved layout. */
  private fun workspaceManagerImpl(): WorkspaceFileEditorManagerImpl {
    return WorkspaceFileEditorManager.getInstance(project) as WorkspaceFileEditorManagerImpl
  }

  @Test
  @Timeout(30)
  fun testInitFromBackgroundThread(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    assertThat(EventQueue.isDispatchThread()).isFalse()
    val fileEditorManager = manager
    workspaceManagerImpl().loadState(JDOMUtil.load(getXMLText()))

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

    val state = assertThatNotNull(workspaceManagerImpl().getState())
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
    val replaced = LightVirtualFile("replaced.txt", PlainTextFileType.INSTANCE, "replaced")
    val restored = LightVirtualFile("restored.txt", PlainTextFileType.INSTANCE, "restored")
    val closed = LightVirtualFile("closed.txt", PlainTextFileType.INSTANCE, "closed")
    val (restoredEntry, keptEntry) = fileEntries(
      """<file pinned="true"><entry file="${restored.url}" /></file>""",
      """<file current-in-tab="true"><entry file="${kept.url}" /></file>""",
    )
    try {
      val window = withContext(Dispatchers.EDT) {
        manager.openFile(kept, true)
        manager.openFile(replaced, true)
        manager.openFile(closed, true)
        currentWindow()
      }
      val (keptComposite, replacedComposite, closedComposite) = withContext(Dispatchers.EDT) {
        listOf(kept, replaced, closed).map { assertThatNotNull(window.getComposite(it)) }
      }
      val changes = listOf(
        replaceTab(replacedComposite, restored, restoredEntry),
        keepTab(keptComposite, keptEntry),
        closeTab(closedComposite),
      )

      val prepared = manager.prepareTabs(window, changes)

      withContext(Dispatchers.EDT) {
        assertThat(showTabs(window, prepared)).isTrue()
        assertThat(window.composites().map { it.file }.toList()).containsExactly(restored, kept)
        assertThat(window.getComposite(kept)).isSameAs(keptComposite)
        assertThat(assertThatNotNull(window.getComposite(restored)).isPinned).isTrue()
        assertThat(keptComposite.isPinned).isFalse()
        assertThat(window.selectedFile).isEqualTo(kept)
        assertThat(manager.isFileOpen(closed)).isFalse()
        assertThat(manager.isFileOpen(replaced)).isFalse()
        assertThat(replacedComposite.isDisposed()).isTrue()
        assertThat(manager.openFiles).contains(restored, kept)
      }
    }
    finally {
      withContext(Dispatchers.EDT) {
        for (file in listOf(kept, replaced, restored, closed)) {
          manager.closeFile(file)
        }
      }
    }
  }

  @Test
  fun testPreparedTabsLeaveTheOldTabsUntilTheSwitch(): Unit = timeoutRunBlocking {
    val kept = LightVirtualFile("kept.txt", PlainTextFileType.INSTANCE, "kept")
    val replaced = LightVirtualFile("replaced.txt", PlainTextFileType.INSTANCE, "replaced")
    val restored = LightVirtualFile("restored.txt", PlainTextFileType.INSTANCE, "restored")
    val (keptEntry, restoredEntry) = fileEntries(
      """<file current-in-tab="true"><entry file="${kept.url}" /></file>""",
      """<file><entry file="${restored.url}" /></file>""",
    )
    try {
      val window = withContext(Dispatchers.EDT) {
        manager.openFile(kept, true)
        manager.openFile(replaced, true)
        currentWindow()
      }
      val (keptComposite, keptTab, replacedComposite) = withContext(Dispatchers.EDT) {
        val keptCompositeAndTab = assertThatNotNull(window.findCompositeAndTab(kept))
        Triple(keptCompositeAndTab.first, keptCompositeAndTab.second, assertThatNotNull(window.getComposite(replaced)))
      }
      val replace = replaceTab(replacedComposite, restored, restoredEntry)

      val prepared = manager.prepareTabs(window, listOf(keepTab(keptComposite, keptEntry), replace))

      withContext(Dispatchers.EDT) {
        val newComposite = assertThatNotNull(prepared.newComposite(replace))
        assertThat(window.composites().toList()).containsExactly(keptComposite, replacedComposite)
        assertThat(window.selectedFile).isEqualTo(replaced)
        assertThat(window.getComposite(restored)).isNull()
        assertThat(newComposite.isDisposed()).isFalse()

        assertThat(showTabs(window, prepared)).isTrue()
        assertThat(window.composites().toList()).containsExactly(keptComposite, newComposite)
        assertThat(assertThatNotNull(window.findCompositeAndTab(kept)).second).isSameAs(keptTab)
        assertThat(window.selectedFile).isEqualTo(kept)
        assertThat(replacedComposite.isDisposed()).isTrue()
      }
    }
    finally {
      withContext(Dispatchers.EDT) {
        for (file in listOf(kept, replaced, restored)) {
          manager.closeFile(file)
        }
      }
    }
  }

  @Test
  fun testShowTabsRefusesAWindowWithANewTab(): Unit = timeoutRunBlocking {
    val replaced = LightVirtualFile("replaced.txt", PlainTextFileType.INSTANCE, "replaced")
    val restored = LightVirtualFile("restored.txt", PlainTextFileType.INSTANCE, "restored")
    val added = LightVirtualFile("added.txt", PlainTextFileType.INSTANCE, "added")
    val (restoredEntry) = fileEntries("""<file current-in-tab="true"><entry file="${restored.url}" /></file>""")
    try {
      val (window, replacedComposite) = withContext(Dispatchers.EDT) {
        manager.openFile(replaced, true)
        val window = currentWindow()
        window to assertThatNotNull(window.getComposite(replaced))
      }
      val replace = replaceTab(replacedComposite, restored, restoredEntry)
      val prepared = manager.prepareTabs(window, listOf(replace))

      withContext(Dispatchers.EDT) {
        val newComposite = assertThatNotNull(prepared.newComposite(replace))
        manager.openFile(added, true)

        assertThat(showTabs(window, prepared)).isFalse()
        assertThat(window.composites().map { it.file }.toList()).containsExactly(replaced, added)
        assertThat(replacedComposite.isDisposed()).isFalse()
        assertThat(newComposite.isDisposed()).isTrue()
        assertThat(manager.isFileOpen(restored)).isFalse()
      }
    }
    finally {
      withContext(Dispatchers.EDT) {
        for (file in listOf(replaced, restored, added)) {
          manager.closeFile(file)
        }
      }
    }
  }

  @Test
  fun testRemoteClientRestoreSkipsAMissingFile(): Unit = timeoutRunBlocking {
    val first = LightVirtualFile("first.txt", PlainTextFileType.INSTANCE, "first")
    val missing = LightVirtualFile("missing.txt", PlainTextFileType.INSTANCE, "missing")
    val selected = LightVirtualFile("selected.txt", PlainTextFileType.INSTANCE, "selected")
    val adapter = FileIdAdapter.getInstance()
    ApplicationManager.getApplication().replaceService(FileIdAdapter::class.java, object : FileIdAdapter by adapter {
      override fun getFile(fileEntry: FileEntry, virtualFileManager: VirtualFileManager, project: Project): VirtualFile? {
        return listOf(first, selected).firstOrNull { it.url == fileEntry.url }
      }
    }, disposable)
    val state = EditorSplitterState(JDOMUtil.load("""
      <component>
        <leaf>
          <file><entry file="${first.url}" /></file>
          <file><entry file="${missing.url}" /></file>
          <file current-in-tab="true"><entry file="${selected.url}" /></file>
        </leaf>
      </component>
    """))
    val requests = CopyOnWriteArrayList<EditorOpenRequest>()
    val errors = CopyOnWriteArrayList<String>()
    val clientId = ClientId("remote-restore-test")
    val session = ClientProjectSessionImpl(clientId, ClientType.GUEST, project as ProjectImpl)
    session.registerServiceInstance(ClientFileEditorManager::class.java, recordingClientManager(requests))
    val sessionDisposable = Disposer.newDisposable(disposable)
    project.service<ClientSessionsManager<ClientProjectSession>>().registerSession(sessionDisposable, session)
    try {
      LoggedErrorProcessor.executeWith(object : LoggedErrorProcessor() {
        override fun processError(category: String, message: String, details: Array<String>, t: Throwable?): Set<Action> {
          errors.add(message)
          return Action.NONE
        }
      }).use {
        withContext(clientId.asContextElement()) {
          assertThat(manager.restoreTabs(requestFocus = false, isLazyComposite = false, state = state)).isTrue()
        }
      }
    }
    finally {
      withContext(Dispatchers.EDT) { Disposer.dispose(sessionDisposable) }
    }

    assertThat(requests.map { it.file }).containsExactly(first, selected)
    assertThat(requests.map { it.activation }).containsExactly(EditorTabActivation.BACKGROUND, EditorTabActivation.SELECT)
    assertThat(errors).containsExactly("No file exists: ${missing.url}")
  }

  /** A client manager that records each open request. Each other call gets `false`, an empty list or `null`. */
  private fun recordingClientManager(requests: MutableList<EditorOpenRequest>): ClientFileEditorManager {
    return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ClientFileEditorManager::class.java)) { proxy, method, args ->
      when (method.name) {
        "open", "openBlocking" -> {
          requests.add(args[0] as EditorOpenRequest)
          FileEditorComposite.EMPTY
        }
        "equals" -> proxy === args[0]
        "hashCode" -> System.identityHashCode(proxy)
        "toString" -> "RecordingClientFileEditorManager"
        else -> when (method.returnType) {
          java.lang.Boolean.TYPE -> false
          List::class.java -> emptyList<Any>()
          else -> null
        }
      }
    } as ClientFileEditorManager
  }

  @Test
  fun testShowTabsReordersTheKeptTabs(): Unit = timeoutRunBlocking {
    val first = LightVirtualFile("first.txt", PlainTextFileType.INSTANCE, "first")
    val second = LightVirtualFile("second.txt", PlainTextFileType.INSTANCE, "second")
    val (secondEntry, firstEntry) = fileEntries(
      """<file current-in-tab="true"><entry file="${second.url}" /></file>""",
      """<file><entry file="${first.url}" /></file>""",
    )
    try {
      val window = withContext(Dispatchers.EDT) {
        manager.openFile(first, true)
        manager.openFile(second, true)
        currentWindow()
      }
      val (firstComposite, secondComposite) = withContext(Dispatchers.EDT) {
        listOf(first, second).map { assertThatNotNull(window.getComposite(it)) }
      }
      val changes = listOf(keepTab(secondComposite, secondEntry), keepTab(firstComposite, firstEntry))
      val prepared = manager.prepareTabs(window, changes)

      withContext(Dispatchers.EDT) {
        assertThat(window.selectedComposite).isSameAs(secondComposite)
        assertThat(showTabs(window, prepared)).isTrue()
        assertThat(window.composites().toList()).containsExactly(secondComposite, firstComposite)
        assertThat(window.selectedComposite).isSameAs(secondComposite)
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
  fun testShowTabsSelectsTheKeptTabOfTheCurrentEntry(): Unit = timeoutRunBlocking {
    val first = LightVirtualFile("first.txt", PlainTextFileType.INSTANCE, "first")
    val second = LightVirtualFile("second.txt", PlainTextFileType.INSTANCE, "second")
    val (firstEntry, secondEntry) = fileEntries(
      """<file current-in-tab="true"><entry file="${first.url}" /></file>""",
      """<file><entry file="${second.url}" /></file>""",
    )
    try {
      val window = withContext(Dispatchers.EDT) {
        manager.openFile(first, true)
        manager.openFile(second, true)
        currentWindow()
      }
      val (firstComposite, secondComposite) = withContext(Dispatchers.EDT) {
        listOf(first, second).map { assertThatNotNull(window.getComposite(it)) }
      }
      val changes = listOf(keepTab(firstComposite, firstEntry), keepTab(secondComposite, secondEntry))
      val prepared = manager.prepareTabs(window, changes)

      withContext(Dispatchers.EDT) {
        assertThat(window.selectedComposite).isSameAs(secondComposite)
        assertThat(showTabs(window, prepared)).isTrue()
        assertThat(window.composites().toList()).containsExactly(firstComposite, secondComposite)
        assertThat(window.selectedComposite).isSameAs(firstComposite)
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
  fun testShowTabsReleasesEachReplacementOfAClosedTabOnce(): Unit = timeoutRunBlocking {
    val closed = LightVirtualFile("closed.txt", PlainTextFileType.INSTANCE, "closed")
    val kept = LightVirtualFile("kept.txt", PlainTextFileType.INSTANCE, "kept")
    val restoredClosed = LightVirtualFile("restored-closed.txt", PlainTextFileType.INSTANCE, "restored closed")
    val restoredKept = LightVirtualFile("restored-kept.txt", PlainTextFileType.INSTANCE, "restored kept")
    val (closedEntry, keptEntry) = fileEntries(
      """<file><entry file="${restoredClosed.url}" /></file>""",
      """<file current-in-tab="true"><entry file="${restoredKept.url}" /></file>""",
    )
    try {
      val window = withContext(Dispatchers.EDT) {
        manager.openFile(closed, true)
        manager.openFile(kept, true)
        currentWindow()
      }
      val (closedComposite, keptComposite) = withContext(Dispatchers.EDT) {
        listOf(closed, kept).map { assertThatNotNull(window.getComposite(it)) }
      }
      val replacements = listOf(replaceTab(closedComposite, restoredClosed, closedEntry), replaceTab(keptComposite, restoredKept, keptEntry))
      val prepared = manager.prepareTabs(window, replacements)

      withContext(Dispatchers.EDT) {
        val disposals = replacements.map { disposalCounter(assertThatNotNull(prepared.newComposite(it))) }
        manager.closeFile(closed)

        assertThat(showTabs(window, prepared)).isFalse()
        prepared.release()
        assertThat(window.composites().toList()).containsExactly(keptComposite)
        assertThat(manager.isFileOpen(closed)).isFalse()
        assertThat(disposals.map { it.get() }).containsExactly(1, 1)
      }
    }
    finally {
      withContext(Dispatchers.EDT) {
        for (file in listOf(closed, kept, restoredClosed, restoredKept)) {
          manager.closeFile(file)
        }
      }
    }
  }

  @Test
  fun testShowTabsReleasesTheReplacementOfAClosedWindowOnce(): Unit = timeoutRunBlocking {
    val replaced = LightVirtualFile("replaced.txt", PlainTextFileType.INSTANCE, "replaced")
    val restored = LightVirtualFile("restored.txt", PlainTextFileType.INSTANCE, "restored")
    val (restoredEntry) = fileEntries("""<file current-in-tab="true"><entry file="${restored.url}" /></file>""")
    try {
      val (window, replacedComposite) = withContext(Dispatchers.EDT) {
        manager.openFile(replaced, true)
        val split = assertThatNotNull(currentWindow().split(SwingConstants.VERTICAL, forceSplit = true, virtualFile = replaced, focusNew = false))
        split to assertThatNotNull(split.getComposite(replaced))
      }
      val replace = replaceTab(replacedComposite, restored, restoredEntry)
      val prepared = manager.prepareTabs(window, listOf(replace))

      withContext(Dispatchers.EDT) {
        val disposals = disposalCounter(assertThatNotNull(prepared.newComposite(replace)))
        window.closeTabs(window.allComposites, EditorClosePurpose.PROGRAM)
        assertThat(window.isDisposed).isTrue()

        assertThat(showTabs(window, prepared)).isTrue()
        prepared.release()
        assertThat(disposals.get()).isEqualTo(1)
        assertThat(manager.isFileOpen(restored)).isFalse()
      }
    }
    finally {
      withContext(Dispatchers.EDT) {
        manager.closeFile(replaced)
        manager.closeFile(restored)
      }
    }
  }

  @Test
  fun testShowTabsLeavesTheTabsOfAnotherWindow(): Unit = timeoutRunBlocking {
    val replaced = LightVirtualFile("replaced.txt", PlainTextFileType.INSTANCE, "replaced")
    val restored = LightVirtualFile("restored.txt", PlainTextFileType.INSTANCE, "restored")
    val other = LightVirtualFile("other.txt", PlainTextFileType.INSTANCE, "other")
    val (restoredEntry) = fileEntries("""<file current-in-tab="true"><entry file="${restored.url}" /></file>""")
    try {
      val (window, otherWindow) = withContext(Dispatchers.EDT) {
        manager.openFile(replaced, true)
        manager.openFile(other, true)
        val window = currentWindow()
        val otherWindow = assertThatNotNull(window.split(SwingConstants.VERTICAL, forceSplit = true, virtualFile = other, focusNew = false))
        window.closeTabs(listOfNotNull(window.getComposite(other)), EditorClosePurpose.PROGRAM)
        window to otherWindow
      }
      val (replacedComposite, otherComposites) = withContext(Dispatchers.EDT) {
        assertThatNotNull(window.getComposite(replaced)) to otherWindow.composites().toList()
      }
      val replace = replaceTab(replacedComposite, restored, restoredEntry)
      val prepared = manager.prepareTabs(window, listOf(replace))

      withContext(Dispatchers.EDT) {
        val disposals = disposalCounter(assertThatNotNull(prepared.newComposite(replace)))
        assertThat(showTabs(window, prepared)).isTrue()
        assertThat(window.composites().map { it.file }.toList()).containsExactly(restored)
        assertThat(otherWindow.composites().toList()).isEqualTo(otherComposites)
        assertThat(disposals.get()).isEqualTo(0)
      }
    }
    finally {
      withContext(Dispatchers.EDT) {
        for (file in listOf(replaced, restored, other)) {
          manager.closeFile(file)
        }
      }
    }
  }

  @Test
  fun testPrepareTabsClosesTheNewCompositesWhenTheCallerIsCancelledInTheEdtBlock(): Unit = timeoutRunBlocking {
    val first = LightVirtualFile("first.txt", PlainTextFileType.INSTANCE, "first")
    val second = LightVirtualFile("second.txt", PlainTextFileType.INSTANCE, "second")
    val restoredFirst = LightVirtualFile("restored-first.txt", PlainTextFileType.INSTANCE, "restored first")
    val restoredSecond = LightVirtualFile("restored-second.txt", PlainTextFileType.INSTANCE, "restored second")
    val (firstEntry, secondEntry) = fileEntries(
      """<file current-in-tab="true"><entry file="${restoredFirst.url}" /></file>""",
      """<file><entry file="${restoredSecond.url}" /></file>""",
    )
    val caller = AtomicReference<Job>()
    ExtensionPointName.create<EditorCompositeProvider>("com.intellij.editorCompositeProvider").point.registerExtension(
      object : EditorCompositeProvider {
        override fun createComposite(
          project: Project,
          file: VirtualFile,
          fileEntry: FileEntry?,
          hint: FileEditorOpenOptionsHint?,
        ): EditorComposite? {
          if (file === restoredSecond) {
            caller.get().cancel()
          }
          return null
        }
      }, LoadingOrder.FIRST, disposable,
    )
    try {
      val window = withContext(Dispatchers.EDT) {
        manager.openFile(first, true)
        manager.openFile(second, true)
        currentWindow()
      }
      val (firstComposite, secondComposite) = withContext(Dispatchers.EDT) {
        listOf(first, second).map { assertThatNotNull(window.getComposite(it)) }
      }
      val changes = listOf(replaceTab(firstComposite, restoredFirst, firstEntry), replaceTab(secondComposite, restoredSecond, secondEntry))

      val job = launch(start = CoroutineStart.LAZY) { manager.prepareTabs(window, changes) }
      caller.set(job)
      job.join()

      assertThat(job.isCancelled).isTrue()
      withContext(Dispatchers.EDT) {
        assertThat(manager.openFiles).doesNotContain(restoredFirst, restoredSecond)
        assertThat(window.composites().toList()).containsExactly(firstComposite, secondComposite)
      }
    }
    finally {
      withContext(Dispatchers.EDT) {
        for (file in listOf(first, second, restoredFirst, restoredSecond)) {
          manager.closeFile(file)
        }
      }
    }
  }

  /** Shows [prepared] in [window] through the workspace manager of the project. */
  private fun showTabs(window: com.intellij.openapi.fileEditor.impl.EditorWindow, prepared: com.intellij.openapi.fileEditor.workspace.PreparedTabs): Boolean {
    return WorkspaceFileEditorManager.getInstance(project).showTabs(window, prepared)
  }

  /** Counts the disposals of [composite]. */
  private fun disposalCounter(composite: com.intellij.openapi.fileEditor.impl.EditorComposite): AtomicInteger {
    val count = AtomicInteger()
    Disposer.register(composite) { count.incrementAndGet() }
    return count
  }

  /** A change that replaces the tab of [composite] with a new composite of [file], with no hint. */
  private fun replaceTab(
    composite: com.intellij.openapi.fileEditor.impl.EditorComposite,
    file: VirtualFile,
    fileEntry: FileEntry,
  ): com.intellij.openapi.fileEditor.workspace.WindowTabChange.Replace {
    return com.intellij.openapi.fileEditor.workspace.WindowTabChange.Replace(
      composite, file, fileEntry, hint = null,
    )
  }

  private fun keepTab(composite: com.intellij.openapi.fileEditor.impl.EditorComposite, fileEntry: FileEntry) =
    com.intellij.openapi.fileEditor.workspace.WindowTabChange.Keep(composite, fileEntry)

  private fun closeTab(composite: com.intellij.openapi.fileEditor.impl.EditorComposite) =
    com.intellij.openapi.fileEditor.workspace.WindowTabChange.Close(composite)

  /** The saved entries of the `file` elements of [files], in their order. */
  private fun fileEntries(vararg files: String): List<FileEntry> {
    val state = EditorSplitterState(JDOMUtil.load("<component><leaf>${files.joinToString("")}</leaf></component>"))
    return assertThatNotNull(state.leaf).files
  }
}
