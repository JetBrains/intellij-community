// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.ide.SelectInContext
import com.intellij.ide.SelectInTarget
import com.intellij.ide.actions.CloseAllEditorsButActiveAction
import com.intellij.ide.actions.CloseEditorsActionBase
import com.intellij.ide.actions.OpenInRightSplitAction
import com.intellij.ide.actions.Switcher
import com.intellij.ide.dnd.LinuxDragAndDropSupport.uriListFlavor
import com.intellij.ide.projectView.impl.nodes.PsiFileNode
import com.intellij.ide.ui.UISettings
import com.intellij.injected.editor.DocumentWindow
import com.intellij.injected.editor.VirtualFileWindow
import com.intellij.mock.Mock
import com.intellij.notebook.editor.BackedVirtualFile
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.application.WriteActionListener
import com.intellij.openapi.application.backgroundWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.application.writeIntentReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.FileDropManager
import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.extensions.TechnologyFilter
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.ex.FileEditorWithProvider
import com.intellij.openapi.fileEditor.ex.toEditorOpenRequest
import com.intellij.openapi.fileEditor.impl.DefaultPlatformFileEditorProvider
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorCompositeModel
import com.intellij.openapi.fileEditor.impl.EditorCompositeProvider
import com.intellij.openapi.fileEditor.impl.EditorTabPreCloseCheck
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.EditorWithProviderComposite
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.impl.FileEditorOpenOptionsHint
import com.intellij.openapi.fileEditor.impl.blockingWaitForCompositeFileOpen
import com.intellij.openapi.fileEditor.impl.getOrLoadDocumentUnderProgress
import com.intellij.openapi.fileEditor.impl.text.AsyncEditorLoader
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.EditorCloseRequest
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.EditorTabPlace
import com.intellij.openapi.fileEditor.workspace.EditorTabPreview
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager
import com.intellij.openapi.fileTypes.BinaryFileDecompiler
import com.intellij.openapi.fileTypes.BinaryFileTypeDecompilers
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.fileTypes.UnknownFileType
import com.intellij.openapi.fileTypes.UserBinaryFileType
import com.intellij.openapi.options.advanced.AdvancedSettings
import com.intellij.openapi.options.advanced.AdvancedSettingsImpl
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.util.awaitWithCheckCanceled
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.ActionCallback
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.ExpirableRunnable
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.io.IoTestUtil
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.VirtualFilePreCloseCheck
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.openapi.wm.IdeFrame
import com.intellij.platform.backend.navigation.NavigationRequest
import com.intellij.platform.backend.navigation.NavigationRequests
import com.intellij.platform.fileEditor.FileEntry
import com.intellij.platform.ide.navigation.AsyncNavigatable
import com.intellij.platform.ide.navigation.NavigationOptions
import com.intellij.platform.ide.navigation.NavigationService
import com.intellij.platform.ide.navigation.RequestedEditor
import com.intellij.platform.util.coroutines.childScope
import com.intellij.pom.Navigatable
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.impl.FakePsiElement
import com.intellij.testFramework.BinaryLightVirtualFile
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.FakeTechnologyFilterBase
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.assertErrorLogged
import com.intellij.testFramework.awaitPendingEditorOpen
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.executeSomeCoroutineTasksAndDispatchAllInvocationEvents
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.registerOrReplaceServiceInstance
import com.intellij.testFramework.replaceService
import com.intellij.util.io.write
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Component
import java.awt.Window
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.beans.PropertyChangeListener
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.SwingConstants
import kotlin.concurrent.thread
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds
import com.intellij.util.ui.EDT as EdtUtil

@TestApplication
@Suppress("DEPRECATION")
class FileEditorManagerTest : FileEditorManagerTestBase() {
  private val tempDirFixture = tempPathFixture()

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun testOpeningShowsTabDuringDocumentPreparation(navigate: Boolean): Unit = timeoutRunBlocking {
    val started = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)
    val file = createFileWithBlockedRead("progress.txt", started, release)
    val progress = captureFilePreparation(file)
    val opening = async {
      if (navigate) {
        val request = readAction { assertThatNotNull(NavigationRequest.sourceNavigationRequest(project, file, 2)) }
        NavigationService.getInstance(project).navigate(request)
      }
      else {
        manager.open(EditorOpenRequest(file, EditorTabActivation.SELECT))
      }
    }
    try {
      started.await()
      assertThat(progress.started.await().isActive).isTrue()
      withContext(Dispatchers.EDT) {
        val composite = assertThatNotNull(manager.getComposite(file))
        assertThat(composite.isAvailable()).isFalse()
      }
      waitUntil { progress.updates.contains("Reading the document") }
      release.countDown()
      opening.await()
      withContext(Dispatchers.EDT) {
        val composite = assertThatNotNull(manager.getComposite(file))
        assertThat(composite.isAvailable()).isTrue()
        val editor = composite.allEditors.filterIsInstance<TextEditor>().single().editor
        EditorTestUtil.waitForLoading(editor)
        if (navigate) assertThat(editor.caretModel.offset).isEqualTo(2)
      }
    }
    finally {
      release.countDown()
      opening.cancelAndJoin()
      withContext(Dispatchers.EDT) {
        manager.closeFile(file)
      }
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun testCancellingDocumentPreparationClosesLoadingTab(navigate: Boolean): Unit = timeoutRunBlocking {
    val started = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)
    val file = createFileWithBlockedRead("cancelled.txt", started, release)
    val progress = captureFilePreparation(file)
    val opening = async {
      if (navigate) {
        val request = readAction { assertThatNotNull(NavigationRequest.sourceNavigationRequest(project, file, -1)) }
        NavigationService.getInstance(project).navigate(request)
      }
      else {
        manager.open(EditorOpenRequest(file, EditorTabActivation.SELECT))
      }
    }
    try {
      started.await()
      withContext(Dispatchers.EDT) {
        assertThat(assertThatNotNull(manager.getComposite(file)).isAvailable()).isFalse()
      }
      progress.started.await().cancel()
      opening.join()
      release.countDown()
      if (navigate) {
        assertThat(opening.await()).isEqualTo(false)
      }
      else {
        assertThat(opening.isCancelled).isTrue()
      }
      withContext(Dispatchers.EDT) {
        assertThat(manager.isFileOpen(file)).isFalse()
      }
      assertThat(FileDocumentManager.getInstance().getCachedDocument(file)).isNull()

      val reopened = manager.open(EditorOpenRequest(file, EditorTabActivation.SELECT))
      assertThat(reopened.allEditors).isNotEmpty()
    }
    finally {
      release.countDown()
      opening.cancelAndJoin()
      withContext(Dispatchers.EDT) {
        manager.closeFile(file)
      }
    }
  }

  @Test
  fun testCancellingPreparationSkipsOpenRequestCallback(): Unit = timeoutRunBlocking {
    val started = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)
    val file = createFileWithBlockedRead("cancelled-request.txt", started, release)
    val progress = captureFilePreparation(file)
    val request = withContext(Dispatchers.EDT) {
      manager.requestOpenFile(file, FileEditorOpenRequest.withFocus(true))
    }
    val opening = request.thenAccept { error("The callback must not run after cancellation") }
    try {
      started.await()
      progress.started.await().cancel()
      assertFailsWith<CancellationException> { opening.await() }
      withContext(Dispatchers.EDT) {
        assertThat(manager.isFileOpen(file)).isFalse()
      }
      release.countDown()
      assertThat(
        manager.open(
          EditorOpenRequest(file, EditorTabActivation.SELECT)
        ).allEditors
      ).isNotEmpty()
    }
    finally {
      release.countDown()
      request.cancel(false)
      withContext(Dispatchers.EDT) { manager.closeFile(file) }
    }
  }

  @Test
  fun testCancellingEditorPreparationPreservesOtherCopy(): Unit = timeoutRunBlocking {
    val file = getSourceFile("1.txt")
    val loaded = manager.open(
      EditorOpenRequest(
        file, EditorTabActivation.SELECT
      )
    ) as EditorComposite
    val primaryWindow = withContext(Dispatchers.EDT) { currentWindow() }
    manager.open(EditorOpenRequest(getSourceFile("2.txt"), EditorTabActivation.SELECT, EditorTabPlace.RightSplit))
    val secondaryWindow = withContext(Dispatchers.EDT) { nextWindow(primaryWindow) }
    val progress = captureFilePreparation(file)
    val targetFile = file
    registerProvider(object : MockFileEditorProvider(policy = FileEditorPolicy.HIDE_DEFAULT_EDITOR), AsyncFileEditorProvider {
      override fun accept(project: Project, file: VirtualFile): Boolean = file == targetFile

      override suspend fun createFileEditor(
        project: Project,
        file: VirtualFile,
        document: Document?,
        editorCoroutineScope: CoroutineScope,
      ): FileEditor {
        withContext(Dispatchers.EDT) {
          assertThat(assertThatNotNull(secondaryWindow.getComposite(file)).isAvailable()).isFalse()
          primaryWindow.requestFocus(true)
        }
        progress.started.await().cancel()
        awaitCancellation()
      }
    })
    assertFailsWith<CancellationException> {
      manager.open(EditorOpenRequest(file, EditorTabActivation.SELECT, secondaryWindow.tabPlace()))
    }
    withContext(Dispatchers.EDT) {
      assertThat(primaryWindow.getComposite(file)).isSameAs(loaded)
      assertThat(secondaryWindow.getComposite(file)).isNull()
      assertThat(loaded.isAvailable()).isTrue()
    }
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun testCancellationAfterPublicationKeepsOpening(): Unit = timeoutRunBlocking {
    val file = LightVirtualFile("published.txt", PlainTextFileType.INSTANCE, "text")
    val progress = captureFilePreparation(file)
    val targetFile = file
    val nextEdtEvent = CompletableDeferred<Unit>()
    val openedAfterNextEdtEvent = CompletableDeferred<Boolean>()
    project.messageBus.connect(disposable).subscribe(FileOpenedSyncListener.TOPIC, object : FileOpenedSyncListener {
      override fun fileOpenedSync(source: FileEditorManager, file: VirtualFile, editorsWithProviders: List<FileEditorWithProvider>) {
        // The editors are published here, and the opening is not finished yet
        if (file == targetFile) {
          ApplicationManager.getApplication().invokeLater { nextEdtEvent.complete(Unit) }
          progress.started.getCompleted().cancel()
        }
      }
    })
    project.messageBus.connect(disposable).subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun fileOpened(source: FileEditorManager, file: VirtualFile) {
        if (file == targetFile) {
          openedAfterNextEdtEvent.complete(nextEdtEvent.isCompleted)
        }
      }
    })
    val scope = childScope("Published model flow")
    val collectionFinished = CompletableDeferred<Unit>()
    val composite = withContext(Dispatchers.EDT) {
      val provider = MockFileEditorProvider()
      val editor = provider.createEditor(project, file)
      EditorWithProviderComposite(file, flow {
        try {
          progress.started.await()
          emit(EditorCompositeModel(listOf(FileEditorWithProvider(editor, provider))))
          awaitCancellation()
        }
        finally {
          collectionFinished.complete(Unit)
        }
      }, project, scope)
    }
    try {
      composite.shownDeferred.await()
      progress.started.await().join()
      assertThat(openedAfterNextEdtEvent.await()).isTrue()
      // A cancellation of the preparation would also stop the model collection
      assertThat(collectionFinished.isCompleted).isFalse()
      assertThat(composite.isAvailable()).isTrue()
      assertThat(composite.isDisposed()).isFalse()
    }
    finally {
      withContext(Dispatchers.EDT) { Disposer.dispose(composite) }
    }
  }

  private class PausedEditorComposite(
    file: VirtualFile,
    model: Flow<EditorCompositeModel>,
    project: Project,
    scope: CoroutineScope,
    val afterOpenStarted: CompletableDeferred<Unit>,
    val continueAfterOpen: CompletableDeferred<Unit>,
  ) : EditorWithProviderComposite(file, model, project, scope) {
    override suspend fun afterFileOpen(scope: CoroutineScope, model: EditorCompositeModel) {
      afterOpenStarted.complete(Unit)
      continueAfterOpen.await()
    }
  }

  private fun createPausedComposite(
    file: VirtualFile,
    scope: CoroutineScope,
    afterOpenStarted: CompletableDeferred<Unit>,
    continueAfterOpen: CompletableDeferred<Unit>,
    collectionFinished: CompletableDeferred<Unit>,
  ): PausedEditorComposite {
    val provider = MockFileEditorProvider()
    val editor = provider.createEditor(project, file)
    val sink = CreatedFileEditorSink().also { it.register(editor) }
    val model = flow {
      try {
        emit(EditorCompositeModel(listOf(FileEditorWithProvider(editor, provider)), sink))
        awaitCancellation()
      }
      finally {
        collectionFinished.complete(Unit)
      }
    }
    return PausedEditorComposite(file, model, project, scope, afterOpenStarted, continueAfterOpen)
  }

  @Test
  fun testCompositeCloseAfterClaimCancelsContinuation(): Unit = timeoutRunBlocking {
    val file = LightVirtualFile("published-close.txt", PlainTextFileType.INSTANCE, "text")
    captureFilePreparation(file)
    val scope = childScope("Published continuation after composite close")
    val afterOpenStarted = CompletableDeferred<Unit>()
    val continueAfterOpen = CompletableDeferred<Unit>()
    val collectionFinished = CompletableDeferred<Unit>()
    val openedEvents = AtomicInteger()
    project.messageBus.connect(disposable).subscribe(FileOpenedSyncListener.TOPIC, object : FileOpenedSyncListener {
      override fun fileOpenedSync(source: FileEditorManager, file: VirtualFile, editorsWithProviders: List<FileEditorWithProvider>) {
        openedEvents.incrementAndGet()
      }
    })
    val composite = withContext(Dispatchers.EDT) {
      createPausedComposite(file, scope, afterOpenStarted, continueAfterOpen, collectionFinished)
    }
    try {
      composite.waitForAvailable()
      afterOpenStarted.await()
      withContext(Dispatchers.EDT) { Disposer.dispose(composite) }
      continueAfterOpen.complete(Unit)
      collectionFinished.await()
      assertThat(composite.shownDeferred.isCompleted).isFalse()
      assertThat(openedEvents.get()).isZero()
    }
    finally {
      continueAfterOpen.complete(Unit)
      withContext(Dispatchers.EDT) { Disposer.dispose(composite) }
    }
  }

  @Test
  fun testRemoteModelFlowStopsWhenCompositeDisposed(): Unit = timeoutRunBlocking {
    val file = LightVirtualFile("remote.txt", PlainTextFileType.INSTANCE, "text")
    val progress = captureFilePreparation(file)
    val scope = childScope("Remote model flow")
    val collectionFinished = CompletableDeferred<Unit>()
    val composite = withContext(Dispatchers.EDT) {
      val provider = MockFileEditorProvider()
      val editor = provider.createEditor(project, file)
      EditorWithProviderComposite(file, flow {
        try {
          progress.started.await()
          emit(EditorCompositeModel(listOf(FileEditorWithProvider(editor, provider))))
          awaitCancellation()
        }
        finally {
          collectionFinished.complete(Unit)
        }
      }, project, scope)
    }
    try {
      composite.shownDeferred.await()
      progress.started.await().join()
      assertThat(collectionFinished.isCompleted).isFalse()
    }
    finally {
      withContext(Dispatchers.EDT) { Disposer.dispose(composite) }
    }
    collectionFinished.await()
    assertThat(composite.availableJob.isCompleted).isTrue()
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun testRightSplitShowsSkeletonBeforeProviderLookup(accepted: Boolean): Unit = timeoutRunBlocking {
    manager.open(EditorOpenRequest(getSourceFile("1.txt"), EditorTabActivation.SELECT))
    val file = BinaryLightVirtualFile("provider.bin", object : UserBinaryFileType() {}, byteArrayOf(0))
    val started = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)
    val targetFile = file
    registerProvider(object : MockFileEditorProvider(policy = FileEditorPolicy.HIDE_DEFAULT_EDITOR), DumbAware {
      override fun accept(project: Project, file: VirtualFile): Boolean {
        if (file != targetFile) return false
        started.complete(Unit)
        awaitWithCheckCanceled { release.await(10, TimeUnit.MILLISECONDS) }
        return accepted
      }
    })
    val progress = captureFilePreparation(file)
    val opening = async {
      manager.open(
        EditorOpenRequest(
          file, EditorTabActivation.SELECT, EditorTabPlace.RightSplit
        )
      )
    }
    try {
      started.await()
      withContext(Dispatchers.EDT) {
        assertThat(manager.windows).hasSize(2)
        assertThat(assertThatNotNull(manager.getComposite(file)).isAvailable()).isFalse()
      }
      assertThat(progress.started.await().isActive).isTrue()
      release.countDown()
      assertThat(opening.await().allEditors.isNotEmpty()).isEqualTo(accepted)
      withContext(Dispatchers.EDT) {
        assertThat(manager.isFileOpen(file)).isEqualTo(accepted)
        assertThat(manager.windows).hasSize(if (accepted) 2 else 1)
      }
    }
    finally {
      release.countDown()
      opening.cancelAndJoin()
      withContext(Dispatchers.EDT) { manager.closeFile(file) }
    }
  }

  @Test
  @OptIn(ExperimentalCoroutinesApi::class)
  fun testCancellingAsyncBuilderDisposesCreatedEditor(): Unit = timeoutRunBlocking {
    val file = LightVirtualFile("builder.txt", PlainTextFileType.INSTANCE, "text")
    val created = CompletableDeferred<FileEditor>()
    val progress = captureFilePreparation(file)
    registerProvider(object : MockFileEditorProvider(policy = FileEditorPolicy.HIDE_DEFAULT_EDITOR), AsyncFileEditorProvider {
      override suspend fun createFileEditor(
        project: Project,
        file: VirtualFile,
        document: Document?,
        editorCoroutineScope: CoroutineScope,
      ): FileEditor {
        progress.started.await()
        super.createFileEditor(project, file, document, editorCoroutineScope)
        awaitCancellation()
      }

      override fun createEditorAsync(project: Project, file: VirtualFile): AsyncFileEditorProvider.Builder {
        return object : AsyncFileEditorProvider.Builder() {
          override fun build(): FileEditor {
            val editor = createEditor(project, file)
            created.complete(editor)
            progress.started.getCompleted().cancel()
            return editor
          }
        }
      }
    })
    try {
      assertFailsWith<CancellationException> {
        manager.open(
          EditorOpenRequest(
            file, EditorTabActivation.SELECT
          )
        )
      }
      val editor = created.await()
      waitUntil { withContext(Dispatchers.EDT) { Disposer.isDisposed(editor) } }
      withContext(Dispatchers.EDT) { assertThat(manager.isFileOpen(file)).isFalse() }
    }
    finally {
      withContext(Dispatchers.EDT) { manager.closeFile(file) }
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun testOpenFileDescriptorNavigationDoesNotBlockEdt(subclass: Boolean): Unit = timeoutRunBlocking {
    val file = getSourceFile("1.txt")
    val started = CompletableDeferred<Unit>()
    val proceed = CompletableDeferred<Unit>()
    registerGatedProvider(file, started, proceed)
    // a subclass that keeps `navigate` navigates the same way as the base class
    val descriptor = if (subclass) object : OpenFileDescriptor(project, file) {} else OpenFileDescriptor(project, file)
    val request = readAction {
      assertThatNotNull(descriptor.navigationRequest())
    }
    val navigation = async {
      NavigationService.getInstance(project).navigate(request)
    }
    try {
      started.await()
      withContext(Dispatchers.EDT) {
        assertThat(navigation.isCompleted).isFalse()
        assertThat(Thread.currentThread().stackTrace.map { it.methodName }).doesNotContain(::blockingWaitForCompositeFileOpen.name)
      }
      proceed.complete(Unit)
      navigation.await()
      withContext(Dispatchers.EDT) {
        assertThat(manager.isFileOpen(file)).isTrue()
      }
    }
    finally {
      proceed.complete(Unit)
      navigation.cancelAndJoin()
    }
  }

  @Test
  fun testPsiFileNavigationDoesNotBlockEdt(): Unit = timeoutRunBlocking {
    val file = getSourceFile("1.txt")
    val started = CompletableDeferred<Unit>()
    val proceed = CompletableDeferred<Unit>()
    registerGatedProvider(file, started, proceed)
    // a raw request of a PSI file navigates through the descriptor of the file
    val request = readAction {
      val psiFile = assertThatNotNull(PsiManager.getInstance(project).findFile(file))
      @Suppress("DEPRECATION")
      assertThatNotNull(NavigationRequests.getInstance().rawNavigationRequest(psiFile))
    }
    val navigation = async {
      NavigationService.getInstance(project).navigate(request)
    }
    try {
      started.await()
      withContext(Dispatchers.EDT) {
        assertThat(navigation.isCompleted).isFalse()
        assertThat(Thread.currentThread().stackTrace.map { it.methodName }).doesNotContain(::blockingWaitForCompositeFileOpen.name)
      }
      proceed.complete(Unit)
      navigation.await()
      withContext(Dispatchers.EDT) {
        assertThat(manager.isFileOpen(file)).isTrue()
      }
    }
    finally {
      proceed.complete(Unit)
      navigation.cancelAndJoin()
    }
  }

  @ParameterizedTest
  @CsvSource("false,false", "false,true", "true,false", "true,true")
  fun testProjectViewFileNodeNavigationDoesNotBlockEdt(subclass: Boolean, requestFocus: Boolean): Unit = timeoutRunBlocking {
    val file = getSourceFile("1.txt")
    val started = CompletableDeferred<Unit>()
    val proceed = CompletableDeferred<Unit>()
    registerGatedProvider(file, started, proceed)
    val node = readAction {
      val psiFile = assertThatNotNull(PsiManager.getInstance(project).findFile(file))
      // a subclass that keeps `navigate` navigates the same way as the base class
      if (subclass) object : PsiFileNode(project, psiFile, null) {} else PsiFileNode(project, psiFile, null)
    }
    val navigation = launch {
      node.navigateAsync(NavigationOptions.defaultOptions().requestFocus(requestFocus))
    }
    try {
      started.await()
      withContext(Dispatchers.EDT) {
        assertThat(navigation.isCompleted).isFalse()
        assertThat(Thread.currentThread().stackTrace.map { it.methodName }).doesNotContain(::blockingWaitForCompositeFileOpen.name)
      }
      proceed.complete(Unit)
      navigation.join()
      withContext(Dispatchers.EDT) {
        assertThat(manager.isFileOpen(file)).isTrue()
      }
    }
    finally {
      proceed.complete(Unit)
      navigation.cancelAndJoin()
    }
  }

  @Test
  fun testProjectViewFileNodeKeepsNavigationOfSubclass(): Unit = timeoutRunBlocking {
    val file = getSourceFile("1.txt")
    val navigatedOnEdt = CompletableDeferred<Boolean>()
    val node = readAction {
      val psiFile = assertThatNotNull(PsiManager.getInstance(project).findFile(file))
      object : PsiFileNode(project, psiFile, null) {
        override fun navigate(requestFocus: Boolean, preserveState: Boolean) {
          navigatedOnEdt.complete(ApplicationManager.getApplication().isDispatchThread)
        }
      }
    }

    node.navigateAsync(NavigationOptions.requestFocus())
    assertThat(navigatedOnEdt.await()).isTrue()
    withContext(Dispatchers.EDT) {
      assertThat(manager.isFileOpen(file)).isFalse()
    }
  }

  @Test
  fun testEmptyTabClosesAfterDescriptorNavigation(): Unit = timeoutRunBlocking {
    val target = getSourceFile("1.txt")
    val started = CompletableDeferred<Unit>()
    val publish = CompletableDeferred<Unit>()
    val closed = CompletableDeferred<Unit>()
    val selected = CompletableDeferred<Unit>()
    val scope = childScope("Empty editor composite")
    ExtensionPointName.create<EditorCompositeProvider>("com.intellij.editorCompositeProvider").point.registerExtension(
      object : EditorCompositeProvider {
        override fun createComposite(
          project: Project, file: VirtualFile, fileEntry: FileEntry?, hint: FileEditorOpenOptionsHint?,
        ): EditorComposite? {
          if (file != target) return null
          val model = flow {
            started.complete(Unit)
            publish.await()
            emit(EditorCompositeModel(emptyList()))
          }
          return EditorWithProviderComposite(file, model, project, scope).also {
            Disposer.register(it, Disposable { closed.complete(Unit) })
          }
        }
      }, disposable,
    )
    SelectInTarget.EP_NAME.getPoint(project).registerExtension(object : SelectInTarget, DumbAware {
      override fun canSelect(context: SelectInContext): Boolean = context.virtualFile == target
      override fun getWeight(): Float = -Float.MAX_VALUE
      override fun selectIn(context: SelectInContext, requestFocus: Boolean) {
        selected.complete(Unit)
      }
    }, disposable)

    val request = readAction { assertThatNotNull(OpenFileDescriptor(project, target).navigationRequest()) }
    val navigation = async { NavigationService.getInstance(project).navigate(request) }
    try {
      started.await()
      publish.complete(Unit)
      closed.await()
      assertThat(navigation.await()).isTrue()
      selected.await()
      withContext(Dispatchers.EDT) { assertThat(manager.isFileOpen(target)).isFalse() }
    }
    finally {
      publish.complete(Unit)
      navigation.cancelAndJoin()
      withContext(Dispatchers.EDT) { manager.closeFile(target) }
    }
  }

  @Test
  fun testDescriptorOpensOriginalFile(): Unit = timeoutRunBlocking {
    val original = getSourceFile("1.txt")
    val wrapper = object : LightVirtualFile("wrapper.txt"), BackedVirtualFile {
      override fun getOriginFile(): VirtualFile = original
    }
    val request = readAction { assertThatNotNull(OpenFileDescriptor(project, wrapper).navigationRequest()) }

    assertThat(NavigationService.getInstance(project).navigate(request)).isTrue()
    withContext(Dispatchers.EDT) {
      assertThat(manager.openFiles).containsExactly(original)
    }
  }

  @Test
  fun testDescriptorNavigatesInRequestedEditor(): Unit = timeoutRunBlocking {
    val target = LightVirtualFile("target.txt", PlainTextFileType.INSTANCE, "target")
    val other = LightVirtualFile("other.txt", PlainTextFileType.INSTANCE, "other")
    try {
      val composite = manager.open(EditorOpenRequest(target, EditorTabActivation.SELECT))
      manager.open(EditorOpenRequest(other, EditorTabActivation.SELECT))
      val editor = withContext(Dispatchers.EDT) {
        composite.allEditors.filterIsInstance<TextEditor>().single().editor.also { EditorTestUtil.waitForLoading(it) }
      }
      val request = readAction { assertThatNotNull(OpenFileDescriptor(project, target, 3).navigationRequest()) }
      val options = NavigationOptions.defaultOptions().requestFocus(false).requestedEditor(RequestedEditor.Specific(editor))

      assertThat(NavigationService.getInstance(project).navigate(request, options)).isTrue()
      withContext(Dispatchers.EDT) {
        assertThat(editor.caretModel.offset).isEqualTo(3)
        // the requested editor shows the file, so the navigation does not select its tab
        assertThat(manager.selectedFiles).containsExactly(other)
      }
    }
    finally {
      withContext(Dispatchers.EDT) {
        manager.closeFile(target)
        manager.closeFile(other)
      }
    }
  }

  @Test
  fun testRequestNavigateDoesNotWaitForEditors(): Unit = timeoutRunBlocking {
    val file = LightVirtualFile("request.txt", PlainTextFileType.INSTANCE, "abcdef")
    try {
      val navigation = withContext(Dispatchers.EDT) {
        OpenFileDescriptor(project, file, 3).requestNavigate(true).also {
          // the open needs the EDT, which this block still holds
          assertThat(it.isDone).isFalse()
        }
      }
      navigation.await()
      withContext(Dispatchers.EDT) {
        val editor = assertThatNotNull(manager.selectedTextEditor)
        EditorTestUtil.waitForLoading(editor)
        assertThat(manager.selectedFiles).containsExactly(file)
        assertThat(editor.caretModel.offset).isEqualTo(3)
      }
    }
    finally {
      withContext(Dispatchers.EDT) { manager.closeFile(file) }
    }
  }

  @Test
  fun testRequestNavigateIsPendingEditorOpen(): Unit = timeoutRunBlocking {
    val file = LightVirtualFile("pending.txt", PlainTextFileType.INSTANCE, "abcdef")
    try {
      withContext(Dispatchers.EDT) {
        OpenFileDescriptor(project, file, 3).requestNavigate(true)
      }
      // the wait does not take the future of the request
      project.awaitPendingEditorOpen()
      withContext(Dispatchers.EDT) {
        assertThat(manager.selectedFiles).containsExactly(file)
      }
    }
    finally {
      withContext(Dispatchers.EDT) { manager.closeFile(file) }
    }
  }

  @Test
  fun testRequestNavigateKeepsNavigationOfDescriptorSubclass(): Unit = timeoutRunBlocking {
    val file = getSourceFile("1.txt")
    val navigatedOnEdt = CompletableDeferred<Boolean>()
    val descriptor = object : OpenFileDescriptor(project, file) {
      override fun navigate(requestFocus: Boolean) {
        navigatedOnEdt.complete(ApplicationManager.getApplication().isDispatchThread)
      }
    }

    descriptor.requestNavigate(true).await()
    assertThat(navigatedOnEdt.await()).isTrue()
    withContext(Dispatchers.EDT) {
      assertThat(manager.isFileOpen(file)).isFalse()
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun testRequestNavigateCallsNavigateAsyncOfDescriptor(overridesNavigate: Boolean): Unit = timeoutRunBlocking {
    val calls = CopyOnWriteArrayList<String>()
    val descriptor = asyncDescriptor(overridesNavigate, calls)

    descriptor.requestNavigate(false).await()
    assertThat(calls).containsExactly("navigateAsync, requestFocus=false")
  }

  @Test
  fun testRequestNavigateStartsNavigateAsyncInBackground(): Unit = timeoutRunBlocking {
    val startedOnEdt = CompletableDeferred<Boolean>()
    val descriptor = object : OpenFileDescriptor(project, getSourceFile("1.txt")), AsyncNavigatable {
      override suspend fun navigateAsync(options: NavigationOptions) {
        startedOnEdt.complete(ApplicationManager.getApplication().isDispatchThread)
      }
    }

    withContext(Dispatchers.EDT) { descriptor.requestNavigate(false) }.await()
    assertThat(startedOnEdt.await()).isFalse()
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun testNavigationServiceCallsNavigateAsyncOfDescriptor(overridesNavigate: Boolean): Unit = timeoutRunBlocking {
    val calls = CopyOnWriteArrayList<String>()
    val descriptor = asyncDescriptor(overridesNavigate, calls)
    val request = readAction { assertThatNotNull(descriptor.navigationRequest()) }

    val options = NavigationOptions.defaultOptions().requestFocus(false)
    assertThat(NavigationService.getInstance(project).navigate(request, options)).isTrue()
    assertThat(calls).containsExactly("navigateAsync, requestFocus=false")
  }

  private fun asyncDescriptor(overridesNavigate: Boolean, calls: MutableList<String>): OpenFileDescriptor {
    val file = getSourceFile("1.txt")
    if (!overridesNavigate) {
      return object : OpenFileDescriptor(project, file), AsyncNavigatable {
        override suspend fun navigateAsync(options: NavigationOptions) {
          calls.add("navigateAsync, requestFocus=${options.requestFocus}")
        }
      }
    }
    return object : OpenFileDescriptor(project, file), AsyncNavigatable {
      override fun navigate(requestFocus: Boolean) {
        calls.add("navigate")
      }

      override suspend fun navigateAsync(options: NavigationOptions) {
        calls.add("navigateAsync, requestFocus=${options.requestFocus}")
      }
    }
  }

  @Test
  fun testRequestNavigateUsesBlockingNavigateByDefault(): Unit = timeoutRunBlocking {
    val descriptor = OpenFileDescriptor(project, getSourceFile("1.txt"))
    val calledOnEdt = mutableListOf<Boolean>()
    val navigator = object : FileNavigator {
      override fun navigate(descriptor: OpenFileDescriptor, requestFocus: Boolean) {
        calledOnEdt.add(ApplicationManager.getApplication().isDispatchThread)
      }

      override fun navigateInEditor(descriptor: OpenFileDescriptor, requestFocus: Boolean): Boolean = false
    }

    navigator.requestNavigate(descriptor, true).await()
    assertThat(calledOnEdt).containsExactly(true)
  }

  @Test
  fun testDescriptorUsesCustomFileNavigator(): Unit = timeoutRunBlocking {
    val file = getSourceFile("1.txt")
    val descriptor = OpenFileDescriptor(project, file)
    val calls = mutableListOf<OpenFileDescriptor>()
    val navigator = object : FileNavigatorImpl() {
      override suspend fun navigate(descriptor: OpenFileDescriptor, requestFocus: Boolean, requestedEditor: Editor?) {
        calls.add(descriptor)
      }
    }
    ApplicationManager.getApplication().replaceService(FileNavigator::class.java, navigator, disposable)
    val request = readAction { assertThatNotNull(descriptor.navigationRequest()) }

    assertThat(NavigationService.getInstance(project).navigate(request)).isTrue()
    assertThat(calls).containsExactly(descriptor)
    withContext(Dispatchers.EDT) {
      assertThat(manager.isFileOpen(file)).isFalse()
    }
  }

  @Test
  fun testCustomOpenFileDescriptorKeepsItsNavigation(): Unit = timeoutRunBlocking {
    val file = getSourceFile("1.txt")
    val navigated = CompletableDeferred<Boolean>()
    val descriptor = object : OpenFileDescriptor(project, file) {
      override fun navigate(requestFocus: Boolean) {
        navigated.complete(requestFocus)
      }
    }
    val request = readAction {
      assertThatNotNull(descriptor.navigationRequest())
    }

    assertThat(NavigationService.getInstance(project).navigate(request)).isTrue()
    assertThat(navigated.await()).isTrue()
    withContext(Dispatchers.EDT) {
      assertThat(manager.isFileOpen(file)).isFalse()
    }
  }

  @Test
  @RegistryKey(key = "hyperlink.ide.decompiler.open.file", value = "true")
  fun testDescriptorNavigationDecompilesInBackground(): Unit = timeoutRunBlocking {
    val fileType = object : UserBinaryFileType() {}
    val file = BinaryLightVirtualFile("descriptor.bin", fileType, byteArrayOf(0))
    val decompiledOnEdt = CompletableDeferred<Boolean>()
    val decompiler = BinaryFileDecompiler {
      decompiledOnEdt.complete(ApplicationManager.getApplication().isDispatchThread)
      "before target after"
    }
    BinaryFileTypeDecompilers.getInstance().addExplicitExtension(fileType, decompiler, disposable)
    val request = readAction { assertThatNotNull(OpenFileDescriptor(project, file).navigationRequest()) }
    try {
      assertThat(NavigationService.getInstance(project).navigate(request)).isTrue()
      assertThat(decompiledOnEdt.await()).isFalse()
      withContext(Dispatchers.EDT) {
        val editor = assertThatNotNull(manager.selectedTextEditor)
        EditorTestUtil.waitForLoading(editor)
        assertThat(editor.document.text).isEqualTo("before target after")
      }
    }
    finally {
      withContext(Dispatchers.EDT) {
        manager.closeFile(file)
      }
    }
  }

  @Test
  fun testSuspendingOpenUsesOriginalFile(): Unit = timeoutRunBlocking {
    val original = getSourceFile("1.txt")
    val wrapper = object : LightVirtualFile("wrapper.txt"), BackedVirtualFile {
      override fun getOriginFile(): VirtualFile = original
    }

    assertThat(
      manager.open(
        EditorOpenRequest(wrapper, EditorTabActivation.SELECT)
      ).allEditors
    ).isNotEmpty()
    withContext(Dispatchers.EDT) {
      assertThat(manager.openFiles).containsExactly(original)
    }
  }

  @Test
  @RegistryKey(key = "hyperlink.ide.decompiler.open.file", value = "true")
  fun testNavigationResolvesTargetAfterDecompilation(): Unit = timeoutRunBlocking {
    val fileType = object : UserBinaryFileType() {}
    val file = BinaryLightVirtualFile("navigation.bin", fileType, byteArrayOf(0))
    val decompiler = BinaryFileDecompiler { "before target after" }
    BinaryFileTypeDecompilers.getInstance().addExplicitExtension(fileType, decompiler, disposable)
    val request = createDecompilerNavigationRequest(file) {
      assertThat(ApplicationManager.getApplication().isDispatchThread).isFalse()
      assertThat(FileDocumentManager.getInstance().getCachedDocument(file)).isNotNull()
    }
    try {
      assertThat(NavigationService.getInstance(project).navigate(request)).isTrue()
      withContext(Dispatchers.EDT) {
        val editor = assertThatNotNull(manager.selectedTextEditor)
        EditorTestUtil.waitForLoading(editor)
        assertThat(editor.caretModel.offset).isEqualTo(7)
      }
    }
    finally {
      withContext(Dispatchers.EDT) {
        manager.closeFile(file)
      }
    }
  }

  @Test
  @RegistryKey(key = "hyperlink.ide.decompiler.open.file", value = "true")
  fun testNavigationCancelsWhenTabClosesDuringTargetResolution(): Unit = timeoutRunBlocking {
    val fileType = object : UserBinaryFileType() {}
    val file = BinaryLightVirtualFile("closed.bin", fileType, byteArrayOf(0))
    val decompiler = BinaryFileDecompiler { "before target after" }
    BinaryFileTypeDecompilers.getInstance().addExplicitExtension(fileType, decompiler, disposable)
    var navigated = false
    registerProvider(object : MockFileEditorProvider(policy = FileEditorPolicy.HIDE_DEFAULT_EDITOR), DumbAware {
      override fun createEditor(project: Project, file: VirtualFile): FileEditor {
        return object : Mock.MyFileEditor(), NavigatableFileEditor {
          override fun getComponent(): JComponent = JLabel()

          override fun getName(): String = "Non-Text Editor"

          override fun getFile(): VirtualFile = file

          override fun canNavigateTo(navigatable: Navigatable): Boolean = navigatable is OpenFileDescriptor

          override fun navigateTo(navigatable: Navigatable) {
            navigated = true
          }
        }
      }
    })
    val started = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)
    val request = createDecompilerNavigationRequest(file) {
      started.complete(Unit)
      awaitWithCheckCanceled { release.await(10, TimeUnit.MILLISECONDS) }
    }
    val navigation = async { NavigationService.getInstance(project).navigate(request) }
    try {
      started.await()
      withContext(Dispatchers.EDT) {
        val composite = assertThatNotNull(manager.getComposite(file))
        assertThat(composite.isAvailable()).isTrue()
        val editor = composite.allEditors.single()
        manager.closeFile(file)
        assertThat(Disposer.isDisposed(editor)).isTrue()
      }
      release.countDown()
      assertThat(navigation.await()).isFalse()
      assertThat(navigated).isFalse()
      withContext(Dispatchers.EDT) { assertThat(manager.isFileOpen(file)).isFalse() }
    }
    finally {
      release.countDown()
      navigation.cancelAndJoin()
      withContext(Dispatchers.EDT) { manager.closeFile(file) }
    }
  }

  private suspend fun createDecompilerNavigationRequest(file: VirtualFile, onOffsetRead: () -> Unit): NavigationRequest = readAction {
    val psiFile = assertThatNotNull(PsiManager.getInstance(project).findFile(file))
    val target = object : FakePsiElement() {
      override fun getParent(): PsiElement = psiFile

      override fun getName(): String = "target"

      override fun getTextOffset(): Int {
        onOffsetRead()
        return 7
      }

      override fun getTextRange(): TextRange = TextRange(7, 13)
    }
    assertThatNotNull(target.navigationRequest())
  }

  private fun createFileWithBlockedRead(
    name: String,
    started: CompletableDeferred<Unit>,
    release: CountDownLatch,
  ): VirtualFile {
    return object : BinaryLightVirtualFile(name, PlainTextFileType.INSTANCE, "text".toByteArray()) {
      override fun getLength(): Long = 4

      override fun contentsToByteArray(): ByteArray {
        assertThat(ApplicationManager.getApplication().isDispatchThread).isFalse()
        val indicator = assertThatNotNull(ProgressManager.getInstance().progressIndicator)
        indicator.text = "Reading the document"
        started.complete(Unit)
        awaitWithCheckCanceled { release.await(10, TimeUnit.MILLISECONDS) }
        ProgressManager.checkCanceled()
        return super.contentsToByteArray()
      }
    }
  }

  @Test
  fun `returns no document for a binary file without a decompiler`(): Unit = timeoutRunBlocking {
    val file = object : LightVirtualFile("binary", UnknownFileType.INSTANCE, "binary") {
      override fun getFileType(): FileType {
        assertFalse(ApplicationManager.getApplication().isReadAccessAllowed)
        return UnknownFileType.INSTANCE
      }
    }

    assertNull(FileDocumentManager.getInstance().getOrLoadDocumentUnderProgress(file))
  }

  @Test
  fun testTextEditorIsNotModifiedAfterSave(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val io = tempDirFixture.get().resolve("saved.txt")
    io.write("text")
    val file = assertThatNotNull(VirtualFileManager.getInstance().refreshAndFindFileByNioPath(io), "Can't find $io")
    val textEditor = assertThatIsInstanceOf<TextEditor>(manager.openFile(file, false).single())
    EditorTestUtil.waitForLoading(textEditor.editor)
    val document = textEditor.editor.document
    writeIntentReadAction {
      WriteCommandAction.runWriteCommandAction(project) { document.insertString(0, "new ") }
    }
    executeSomeCoroutineTasksAndDispatchAllInvocationEvents(project)
    assertThat(textEditor.isModified).isTrue()

    val saved = CompletableDeferred<Unit>()
    val listener = PropertyChangeListener { event ->
      if (event.propertyName == FileEditor.getPropModified() && event.oldValue == true && event.newValue == false) {
        saved.complete(Unit)
      }
    }
    textEditor.addPropertyChangeListener(listener)
    try {
      writeIntentReadAction {
        FileDocumentManager.getInstance().saveDocument(document)
      }
      saved.await()
      assertThat(textEditor.isModified).isFalse()
    }
    finally {
      textEditor.removePropertyChangeListener(listener)
    }
  }

  @Test
  fun testOpenRecentEditorTab(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    registerProvider(MyDumbAwareProvider("mock", MockFileEditorProvider.DEFAULT_FILE_EDITOR_NAME, FileEditorPolicy.PLACE_AFTER_DEFAULT_EDITOR))

    openFiles("""
                  <component name="FileEditorManager">
                    <leaf>
                      <file pinned="false" current="true" current-in-tab="true">
                        <entry selected="true" file="file://$projectDirMacro/src/1.txt">
                          <provider editor-type-id="mock" selected="true">
                            <state />
                          </provider>
                          <provider editor-type-id="text-editor">
                            <state/>
                          </provider>
                        </entry>
                      </file>
                    </leaf>
                  </component>
                """)
    val selectedEditors = manager.selectedEditors
    assertThat(selectedEditors).hasSize(1)
    assertThat(selectedEditors[0].name).isEqualTo(MockFileEditorProvider.DEFAULT_FILE_EDITOR_NAME)
  }

  @Test
  fun testTrackSelectedEditor(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    registerProvider(MyDumbAwareProvider("mock", MockFileEditorProvider.DEFAULT_FILE_EDITOR_NAME, FileEditorPolicy.PLACE_AFTER_DEFAULT_EDITOR))
    val file = getSourceFile("1.txt")
    val editors = manager.openFile(file, true)
    assertThat(editors).hasSize(2)
    assertThat(selectedEditorName(file)).isEqualTo("Text")
    manager.setSelectedEditor(file, "mock")
    assertThat(selectedEditorName(file)).isEqualTo(MockFileEditorProvider.DEFAULT_FILE_EDITOR_NAME)

    openSourceFile("2.txt")
    assertThat(selectedEditorName(file)).isEqualTo(MockFileEditorProvider.DEFAULT_FILE_EDITOR_NAME)
  }

  @Test
  fun testWindowClosingRetainsOtherWindows(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = openSourceFile("1.txt", focusEditor = false)
    val primaryWindow = currentWindow()
    val secondaryWindow = createVerticalSplitter(primaryWindow)
    manager.createSplitter(SwingConstants.VERTICAL, secondaryWindow)
    manager.closeFile(file, primaryWindow)
    assertThat(manager.windows).hasSize(2)
  }

  @Test
  fun testCloseFileWithChecksVetoesSingleClose(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = openSourceFile("1.txt")
    val window = currentWindow()
    var checkedFile: VirtualFile? = null
    registerPreCloseCheck(object : VirtualFilePreCloseCheck {
      override fun canCloseFile(file: VirtualFile): Boolean {
        checkedFile = file
        return false
      }
    })

    assertThat(manager.closeFileWithChecks(file, window)).isFalse()

    assertThat(checkedFile).isEqualTo(file)
    assertOpenFiles("1.txt")
  }

  @Test
  fun testCloseFilesWithChecksRunsBatchCheckOnceAndCancelsWholeCloseSet(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    openSourceFiles("1.txt", "2.txt")
    val window = currentWindow()
    var singleChecks = 0
    var batchFiles: List<VirtualFile> = emptyList()
    registerPreCloseCheck(object : VirtualFilePreCloseCheck {
      override fun canCloseFile(file: VirtualFile): Boolean {
        singleChecks++
        return true
      }

      override fun canCloseFiles(files: Collection<VirtualFile>): Boolean {
        batchFiles = files.toList()
        return false
      }
    })

    assertThat(window.closeTabs(window.allComposites, EditorClosePurpose.USER)).isFalse()

    assertThat(singleChecks).isZero()
    assertThat(batchFiles.map { it.name }).containsExactly("1.txt", "2.txt")
    assertOpenFiles("1.txt", "2.txt")
  }

  @Test
  fun testCloseFilesWithChecksClosesWholeSetAfterBatchCheck(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    openSourceFiles("1.txt", "2.txt")
    val window = currentWindow()
    var batchChecks = 0
    registerPreCloseCheck(object : VirtualFilePreCloseCheck {
      override fun canCloseFile(file: VirtualFile): Boolean = true

      override fun canCloseFiles(files: Collection<VirtualFile>): Boolean {
        batchChecks++
        return true
      }
    })

    assertThat(window.closeTabs(window.allComposites, EditorClosePurpose.USER)).isTrue()

    assertThat(batchChecks).isEqualTo(1)
    assertOpenFiles()
  }

  @Test
  fun testTabPreCloseCheckGetsEachClosingTab(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = openSourceFile("1.txt")
    val primaryWindow = currentWindow()
    val secondaryWindow = createVerticalSplitter(primaryWindow)
    val primaryTab = assertThatNotNull(primaryWindow.getComposite(file))
    val secondaryTab = assertThatNotNull(secondaryWindow.getComposite(file))
    var checkedTabs: List<EditorComposite> = emptyList()
    registerTabPreCloseCheck(object : EditorTabPreCloseCheck {
      override fun filterTabsToClose(composites: List<EditorComposite>): List<EditorComposite> {
        checkedTabs = composites
        return composites.filter { it === secondaryTab }
      }
    })

    val bothTabs = EditorCloseRequest.Composites(listOf(primaryTab, secondaryTab), EditorClosePurpose.USER, moveFocus = false)
    assertThat(manager.closeBlocking(bothTabs)).isFalse()

    assertThat(checkedTabs).containsExactly(primaryTab, secondaryTab)
    assertThat(manager.getAllComposites(file)).containsExactly(primaryTab)

    assertThat(manager.closeFileWithChecks(file, primaryWindow)).isFalse()

    assertThat(checkedTabs).containsExactly(primaryTab)
    assertThat(manager.getAllComposites(file)).containsExactly(primaryTab)
  }

  @Test
  fun testFailedTabPreCloseCheckLetsTabClose(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = openSourceFile("1.txt")
    var checkedAfterFailure = false
    registerTabPreCloseCheck(object : EditorTabPreCloseCheck {
      override fun filterTabsToClose(composites: List<EditorComposite>): List<EditorComposite> = throw IllegalStateException("check")
    })
    registerTabPreCloseCheck(object : EditorTabPreCloseCheck {
      override fun filterTabsToClose(composites: List<EditorComposite>): List<EditorComposite> {
        checkedAfterFailure = true
        return composites
      }
    })

    assertErrorLogged<IllegalStateException> {
      assertThat(manager.closeFileWithChecks(file, currentWindow())).isTrue()
    }

    assertThat(checkedAfterFailure).isTrue()
    assertOpenFiles()
  }

  @Test
  fun testFailedLegacyPreCloseCheckLetsTabClose(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = openSourceFile("1.txt")
    registerPreCloseCheck(object : VirtualFilePreCloseCheck {
      override fun canCloseFile(file: VirtualFile): Boolean = throw IllegalStateException("check")
    })

    assertErrorLogged<IllegalStateException> {
      assertThat(manager.closeFileWithChecks(file, currentWindow())).isTrue()
    }

    assertOpenFiles()
  }

  @Test
  fun testBatchPreCloseCheckGetsFileOnceForItsSplitCopies(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = openSourceFile("1.txt")
    val primaryWindow = currentWindow()
    val secondaryWindow = createVerticalSplitter(primaryWindow)
    var singleChecks = 0
    val batchChecks = ArrayList<List<VirtualFile>>()
    registerPreCloseCheck(object : VirtualFilePreCloseCheck {
      override fun canCloseFile(file: VirtualFile): Boolean {
        singleChecks++
        return true
      }

      override fun canCloseFiles(files: Collection<VirtualFile>): Boolean {
        batchChecks += files.toList()
        return true
      }
    })

    val bothTabs = listOf(primaryWindow, secondaryWindow).map { assertThatNotNull(it.getComposite(file)) }
    assertThat(manager.closeBlocking(EditorCloseRequest.Composites(bothTabs, EditorClosePurpose.USER, moveFocus = false))).isTrue()

    assertThat(singleChecks).isZero()
    assertThat(batchChecks).containsExactly(listOf(file))
    assertOpenFiles()
  }

  @Test
  fun testUncheckedCloseBypassesPreCloseCheck(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = openSourceFile("1.txt")
    val window = currentWindow()
    var checked = false
    registerPreCloseCheck(object : VirtualFilePreCloseCheck {
      override fun canCloseFile(file: VirtualFile): Boolean {
        checked = true
        return false
      }
    })

    manager.closeFile(file, window)

    assertThat(checked).isFalse()
    assertOpenFiles()
  }

  @Test
  fun testCloseEditorsActionRunsOneCheckForAllWindows(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val closable = openSourceFile("2.txt")
    val vetoed = openSourceFile("1.txt")
    val primaryWindow = currentWindow()
    val secondaryWindow = createVerticalSplitter(primaryWindow)
    val checks = registerRecordingTabCheck(vetoed)
    val action = object : CloseEditorsActionBase() {
      override fun isFileToClose(editor: EditorComposite, window: EditorWindow, fileEditorManager: FileEditorManagerEx): Boolean = true

      override fun getPresentationText(inSplitter: Boolean): String = "Close the tabs"
    }

    action.actionPerformed(TestActionEvent.createTestEvent(action, SimpleDataContext.getProjectContext(project)))

    assertThat(checks).hasSize(1)
    assertThat(checks.single()).containsExactlyInAnyOrder(closable, vetoed, vetoed)
    assertThat(primaryWindow.fileList).containsExactly(vetoed)
    assertThat(secondaryWindow.fileList).containsExactly(vetoed)
  }

  @Test
  fun testCloseAllButActiveWithNoWindowRunsOneCheck(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val vetoed = openSourceFile("1.txt")
    val primaryWindow = currentWindow()
    val secondaryWindow = createVerticalSplitter(primaryWindow)
    val kept = getSourceFile("2.txt")
    val closable = getSourceFile("3.txt")
    for (window in listOf(primaryWindow, secondaryWindow)) {
      manager.openBlocking(EditorOpenRequest(kept, EditorTabActivation.SELECT, window.tabPlace()))
    }
    manager.openBlocking(EditorOpenRequest(closable, EditorTabActivation.BACKGROUND, primaryWindow.tabPlace()))
    manager.currentWindow = null
    assertThat(WorkspaceFileEditorManager.getInstance(project).currentWindow).isNull()
    assertThat(manager.selectedFiles.first()).isEqualTo(kept)
    val checks = registerRecordingTabCheck(vetoed)

    val action = CloseAllEditorsButActiveAction()
    action.actionPerformed(TestActionEvent.createTestEvent(action, SimpleDataContext.getProjectContext(project)))

    assertThat(checks).hasSize(1)
    assertThat(checks.single()).containsExactlyInAnyOrder(vetoed, closable, vetoed)
    assertThat(primaryWindow.fileList).containsExactlyInAnyOrder(vetoed, kept)
    assertThat(secondaryWindow.fileList).containsExactlyInAnyOrder(vetoed, kept)
  }

  /** Registers a tab check that keeps each tab of [vetoed]. The result gets the files of the tabs of each run. */
  private fun registerRecordingTabCheck(vetoed: VirtualFile): List<List<VirtualFile>> {
    val checks = ArrayList<List<VirtualFile>>()
    registerTabPreCloseCheck(object : EditorTabPreCloseCheck {
      override fun filterTabsToClose(composites: List<EditorComposite>): List<EditorComposite> {
        checks.add(composites.map { it.file })
        return composites.filter { it.file != vetoed }
      }
    })
    return checks
  }

  @Test
  @Suppress("DEPRECATION")
  fun testSwitcherCloseWithWindowRunsPreCloseCheck(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = openSourceFile("1.txt")
    val window = currentWindow()
    var checkedFile: VirtualFile? = null
    registerPreCloseCheck(object : VirtualFilePreCloseCheck {
      override fun canCloseFile(file: VirtualFile): Boolean {
        checkedFile = file
        return false
      }
    })

    assertThat(Switcher.SwitcherPanel.closeVirtualFileForTest(project, file, window)).isFalse()

    assertThat(checkedFile).isEqualTo(file)
    assertOpenFiles("1.txt")
  }

  @Test
  @Suppress("DEPRECATION")
  fun testSwitcherCloseWithoutWindowRunsBatchPreCloseCheck(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = openSourceFile("1.txt")
    var singleChecks = 0
    var batchFiles: List<VirtualFile> = emptyList()
    registerPreCloseCheck(object : VirtualFilePreCloseCheck {
      override fun canCloseFile(file: VirtualFile): Boolean {
        singleChecks++
        return true
      }

      override fun canCloseFiles(files: Collection<VirtualFile>): Boolean {
        batchFiles = files.toList()
        return false
      }
    })

    assertThat(Switcher.SwitcherPanel.closeVirtualFileForTest(project, file, null)).isFalse()

    assertThat(singleChecks).isZero()
    assertThat(batchFiles).containsExactly(file)
    assertOpenFiles("1.txt")
  }

  @Test
  fun testOpenFileInTablessSplitter(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file1 = openSourceFile("1.txt", focusEditor = false)
    val file2 = openSourceFile("2.txt")
    // 1.txt and selected 2.txt
    val primaryWindow = currentWindow()
    primaryWindow.split(SwingConstants.VERTICAL, true, null, true)

    // 2.txt only, selected and focused
    val secondaryWindow = nextWindow(primaryWindow)
    val secondaryFile2Composite = assertThatNotNull(secondaryWindow.getComposite(file2))
    blockingWaitForCompositeFileOpen(secondaryFile2Composite)
    UISettings.getInstance().editorTabPlacement = UISettings.TABS_NONE
    // here we have to ignore 'searchForSplitter'
    manager.openBlocking(EditorOpenRequest(file1, EditorTabActivation.FOCUS, reuseOpen = true))
    assertThat(primaryWindow.tabCount).isEqualTo(2)
    assertThat(secondaryWindow.tabCount).isEqualTo(2)
    assertThat(primaryWindow.fileList).containsExactly(file1, file2)
    assertThat(secondaryWindow.fileList).containsExactly(file2, file1)
  }

  @Test
  fun testOpenInDumbMode(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    registerProvider(MockFileEditorProvider())
    registerProvider(MyDumbAwareProvider())
    val createdFile = DumbModeTestUtils.computeInDumbModeSynchronously(project) {
      val file = createTempFooBar()
      val editors = manager.openFile(file, false)
      assertThat(editors).describedAs(editors.joinToString { "$it of ${it.javaClass}" }).hasSize(1)
      file
    }

    manager.waitForAsyncUpdateOnProvidersChanged()
    executeSomeCoroutineTasksAndDispatchAllInvocationEvents(project)
    assertThat(manager.getAllEditorList(createdFile)).hasSize(2)
  }

  @Test
  fun testProvidersUpdateInDumbModeKeepsDumbUnawareEditors(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    // a dumb-unaware provider opens no editor while the project indexes after its start
    IndexingTestUtil.suspendUntilIndexesAreReady(project)
    registerProvider(MockFileEditorProvider())
    registerProvider(MyDumbAwareProvider())
    val file = createTempFooBar()
    assertThat(manager.openFile(file, false)).hasSize(2)

    // an update in the dumb mode, as after a roots change: the open dumb-unaware provider still accepts the file, and its editor stays
    DumbModeTestUtils.runInDumbModeSynchronously(project) {
      manager.waitForAsyncUpdateOnProvidersChanged()
      executeSomeCoroutineTasksAndDispatchAllInvocationEvents(project)
      assertThat(manager.getAllEditorList(file)).hasSize(2)
    }

    // the end of the dumb mode and a later update add no second editor of a provider
    manager.waitForAsyncUpdateOnProvidersChanged()
    executeSomeCoroutineTasksAndDispatchAllInvocationEvents(project)
    assertThat(manager.getAllEditorList(file)).hasSize(2)
  }

  @Test
  fun testProvidersUpdateInDumbModeAsksNoDumbUnawareProvider(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    // a dumb-unaware provider opens no editor while the project indexes after its start
    IndexingTestUtil.suspendUntilIndexesAreReady(project)
    registerProvider(MyDumbAwareProvider())
    // a dumb-unaware provider may need the indexes to accept a file; the open editor stays without the question
    registerProvider(object : MockFileEditorProvider("needsIndexes", "needs indexes", FileEditorPolicy.PLACE_AFTER_DEFAULT_EDITOR) {
      override fun accept(project: Project, file: VirtualFile): Boolean {
        if (DumbService.isDumb(project)) {
          throw IndexNotReadyException.create()
        }
        return true
      }
    })
    val file = createTempFooBar()
    assertThat(manager.openFile(file, false)).hasSize(2)

    DumbModeTestUtils.runInDumbModeSynchronously(project) {
      manager.waitForAsyncUpdateOnProvidersChanged()
      executeSomeCoroutineTasksAndDispatchAllInvocationEvents(project)
      assertThat(manager.getAllEditorList(file).map { it.name }).containsExactlyInAnyOrder(MockFileEditorProvider.DEFAULT_FILE_EDITOR_NAME, "needs indexes")
    }
  }

  @Test
  fun testProvidersUpdateInDumbModeFollowsTheTechOfADumbUnawareProvider(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    // a dumb-unaware provider opens no editor while the project indexes after its start
    IndexingTestUtil.suspendUntilIndexesAreReady(project)
    val filter = installTechnologyFilter()
    registerProvider(MyDumbAwareProvider())
    registerProvider(MockFileEditorProvider("ofTech", "of tech", FileEditorPolicy.PLACE_AFTER_DEFAULT_EDITOR), module = filter.module)
    val file = createTempFooBar()
    assertThat(manager.openFile(file, false)).hasSize(2)

    DumbModeTestUtils.runInDumbModeSynchronously(project) {
      // the module stops to apply in the dumb mode: the editor of its dumb-unaware provider is removed at once
      filter.setBlocked(true)
      manager.waitForAsyncUpdateOnProvidersChanged()
      executeSomeCoroutineTasksAndDispatchAllInvocationEvents(project)
      assertThat(manager.getAllEditorList(file).map { it.name }).containsExactly(MockFileEditorProvider.DEFAULT_FILE_EDITOR_NAME)

      // the module applies again in the dumb mode: a dumb-unaware provider opens no editor before the dumb mode ends
      filter.setBlocked(false)
      manager.waitForAsyncUpdateOnProvidersChanged()
      executeSomeCoroutineTasksAndDispatchAllInvocationEvents(project)
      assertThat(manager.getAllEditorList(file).map { it.name }).containsExactly(MockFileEditorProvider.DEFAULT_FILE_EDITOR_NAME)
    }

    manager.waitForAsyncUpdateOnProvidersChanged()
    executeSomeCoroutineTasksAndDispatchAllInvocationEvents(project)
    assertThat(manager.getAllEditorList(file).map { it.name }).containsExactlyInAnyOrder(MockFileEditorProvider.DEFAULT_FILE_EDITOR_NAME, "of tech")
  }

  @Test
  fun testProviderUpdateSkipsCompositeClosedDuringLookup(): Unit = timeoutRunBlocking {
    val targetFile = getSourceFile("1.txt")
    val composite = manager.open(
      EditorOpenRequest(
        targetFile, EditorTabActivation.SELECT
      )
    ) as EditorComposite
    withContext(Dispatchers.EDT) { manager.waitForAsyncUpdateOnProvidersChanged() }
    val started = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)
    registerProvider(object : MockFileEditorProvider("late-provider") {
      override fun accept(project: Project, file: VirtualFile): Boolean {
        if (file != targetFile) return false
        started.complete(Unit)
        awaitWithCheckCanceled { release.await(10, TimeUnit.MILLISECONDS) }
        return true
      }

      override fun createEditor(project: Project, file: VirtualFile): FileEditor {
        error("The composite closed before the provider lookup finished")
      }
    })
    val update = async(Dispatchers.EDT) { manager.waitForAsyncUpdateOnProvidersChanged() }
    try {
      started.await()
      withContext(Dispatchers.EDT) { manager.closeFile(targetFile) }
      release.countDown()
      update.await()
      assertThat(composite.isDisposed()).isTrue()
    }
    finally {
      release.countDown()
      update.cancelAndJoin()
    }
  }

  @Test
  fun testEditorsOfOpenFilesFollowTheTechsOfTheProject(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val filter = installTechnologyFilter()
    // both dumb-aware: the dumb mode of a previous test must not decide which editors open
    registerProvider(MyDumbAwareProvider())
    registerProvider(MyDumbAwareProvider("ofTech", "of tech", FileEditorPolicy.PLACE_AFTER_DEFAULT_EDITOR), module = filter.module)
    val file = createTempFooBar()
    assertThat(manager.openFile(file, false)).hasSize(2)

    // the module of the provider stops to apply: its editor is removed, the file stays open with the other one
    filter.setBlocked(true)
    manager.waitForAsyncUpdateOnProvidersChanged()
    executeSomeCoroutineTasksAndDispatchAllInvocationEvents(project)
    assertThat(manager.isFileOpen(file)).isTrue()
    assertThat(manager.getAllEditorList(file).map { it.name }).containsExactly(MockFileEditorProvider.DEFAULT_FILE_EDITOR_NAME)

    // the module applies again: the editor of its provider is added back
    filter.setBlocked(false)
    manager.waitForAsyncUpdateOnProvidersChanged()
    executeSomeCoroutineTasksAndDispatchAllInvocationEvents(project)
    assertThat(manager.getAllEditorList(file).map { it.name }).containsExactlyInAnyOrder(MockFileEditorProvider.DEFAULT_FILE_EDITOR_NAME, "of tech")
  }

  @Test
  fun testOpenSpecificTextEditor(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    registerProvider(MyTextEditorProvider("one", 1))
    registerProvider(MyTextEditorProvider("two", 2))
    val file = getSourceFile("Test.java")
    val request = FileEditorOpenRequest.withFocus(true)
    val composite = manager.requestOpenEditor(OpenFileDescriptor(project, file, 1), request).await()
    assertThat(composite.allEditors).hasSize(2)
    assertThat(selectedEditorName(file)).isEqualTo("one")
    val secondEditor = manager.requestOpenTextEditor(OpenFileDescriptor(project, file, 2), request).await()
    assertThat(secondEditor).isNotNull()
    assertThat(selectedEditorName(file)).isEqualTo("two")
  }

  @Test
  fun testOpenCreatesTheCompositeOnce(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = getSourceFile("Test.java")
    val calls = AtomicInteger()
    ExtensionPointName.create<EditorCompositeProvider>("com.intellij.editorCompositeProvider").point.registerExtension(
      object : EditorCompositeProvider {
        override fun createComposite(
          project: Project,
          file: VirtualFile,
          fileEntry: FileEntry?,
          hint: FileEditorOpenOptionsHint?,
        ): EditorComposite? {
          calls.incrementAndGet()
          return null
        }
      }, LoadingOrder.FIRST, disposable,
    )
    val first = manager.open(EditorOpenRequest(file, EditorTabActivation.SELECT))
    assertThat(calls.get()).isEqualTo(1)
    val second = manager.open(EditorOpenRequest(file, EditorTabActivation.SELECT))
    assertThat(calls.get()).isEqualTo(1)
    assertThat(second).isSameAs(first)
  }

  @Test
  fun testSuspendAndBlockingOpenUseOneStep(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val calls = AtomicInteger()
    ExtensionPointName.create<EditorCompositeProvider>("com.intellij.editorCompositeProvider").point.registerExtension(
      object : EditorCompositeProvider {
        override fun createComposite(
          project: Project,
          file: VirtualFile,
          fileEntry: FileEntry?,
          hint: FileEditorOpenOptionsHint?,
        ): EditorComposite? {
          calls.incrementAndGet()
          return null
        }
      }, LoadingOrder.FIRST, disposable,
    )
    val suspendFile = getSourceFile("1.txt")
    val suspendComposite = manager.open(EditorOpenRequest(suspendFile, EditorTabActivation.SELECT))
    assertThat(calls.get()).isEqualTo(1)
    assertThat(currentWindow().getComposite(project, suspendFile)).isSameAs(suspendComposite)

    val blockingFile = getSourceFile("2.txt")
    val blockingComposite = manager.openBlocking(EditorOpenRequest(blockingFile, EditorTabActivation.SELECT))
    assertThat(calls.get()).isEqualTo(2)
    assertThat(currentWindow().getComposite(project, blockingFile)).isSameAs(blockingComposite)
  }

  @Test
  fun testHideDefaultEditor(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = createTempFooBar()

    registerProvider(MyDefaultEditorProvider("t_default", "default"))

    manager.openFile(file, false)
    assertOpenedFileEditorsNames(file, "default")
    manager.closeAllFiles()

    registerProvider(MyDumbAwareProvider("t_hide_def_1", "hide_def_1", FileEditorPolicy.HIDE_DEFAULT_EDITOR))

    manager.openFile(file, false)
    assertOpenedFileEditorsNames(file, "hide_def_1")
    manager.closeAllFiles()

    registerProvider(MyDumbAwareProvider("t_hide_def_2", "hide_def_2", FileEditorPolicy.HIDE_DEFAULT_EDITOR))

    manager.openFile(file, false)
    assertOpenedFileEditorsNames(file, "hide_def_1", "hide_def_2")
    manager.closeAllFiles()

    registerProvider(MyDumbAwareProvider("t_passive", "passive", FileEditorPolicy.NONE))

    manager.openFile(file, false)
    assertOpenedFileEditorsNames(file, "hide_def_1", "hide_def_2", "passive")
    assertThat(manager.getAllEditorList(file)).hasSize(3)
  }

  @Test
  fun testHideOtherEditors(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = createTempFooBar()

    registerProvider(MyDefaultEditorProvider("t_default", "default"))
    registerProvider(MockFileEditorProvider("t_passive", "passive", FileEditorPolicy.NONE))
    registerProvider(MyDumbAwareProvider("t_hide_default", "hide_default", FileEditorPolicy.HIDE_DEFAULT_EDITOR))
    registerProvider(MyDumbAwareProvider("t_hide_others_1", "hide_others_1", FileEditorPolicy.HIDE_OTHER_EDITORS))

    manager.openFile(file, false)
    assertOpenedFileEditorsNames(file, "hide_others_1")
    manager.closeAllFiles()

    registerProvider(MyDumbAwareProvider("t_hide_others_2", "hide_others_2", FileEditorPolicy.HIDE_OTHER_EDITORS))
    registerProvider(MyDumbAwareProvider("t_hide_others_3", "hide_others_3", FileEditorPolicy.HIDE_OTHER_EDITORS))

    manager.openFile(file, false)
    assertOpenedFileEditorsNames(file, "hide_others_1", "hide_others_2", "hide_others_3")
  }

  @Test
  fun testHideOtherEditorsAfterDumbMode(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    registerProvider(MockFileEditorProvider("t_passive", "passive", FileEditorPolicy.NONE))
    registerProvider(MyDumbAwareProvider("t_hide_others", "hide_others", FileEditorPolicy.HIDE_OTHER_EDITORS))
    val file = DumbModeTestUtils.computeInDumbModeSynchronously(project) {
      val file = createTempFooBar()
      manager.openFile(file, false)
      file
    }

    manager.waitForAsyncUpdateOnProvidersChanged()
    executeSomeCoroutineTasksAndDispatchAllInvocationEvents(project)
    assertOpenedFileEditorsNames(file, "hide_others")
  }

  @Test
  fun testDumbUnawareHideOtherEditorsAfterDumbMode(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    registerProvider(MyDefaultEditorProvider("t_default", "default"))
    registerProvider(MyDumbAwareProvider("t_passive", "passive", FileEditorPolicy.NONE))
    registerProvider(MockFileEditorProvider("t_hide_others", "hide_others", FileEditorPolicy.HIDE_OTHER_EDITORS))
    val file = DumbModeTestUtils.computeInDumbModeSynchronously(project) {
      val file = createTempFooBar()
      manager.openFile(file, false)
      assertOpenedFileEditorsNames(file, "default", "passive")
      file
    }

    manager.waitForAsyncUpdateOnProvidersChanged()
    executeSomeCoroutineTasksAndDispatchAllInvocationEvents(project)
    assertOpenedFileEditorsNames(file, "hide_others")
    assertThat(manager.getSelectedEditor(file)?.name).isEqualTo("hide_others")
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("activeSplitterNavigationCases")
  fun testOpenInActiveSplitter(
    caseName: String,
    openInInactiveSplitter: Boolean,
    useCurrentWindow: Boolean,
    expectedTabCount: Int,
  ): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    if (!openInInactiveSplitter) {
      (AdvancedSettings.getInstance() as AdvancedSettingsImpl)
        .setSetting(FileEditorManagerImpl.EDITOR_OPEN_INACTIVE_SPLITTER, false, disposable)
    }

    val (file, secondaryWindow) = createSecondaryWindowWithSecondFileSelected()
    OpenFileDescriptor(project, file)
      .apply { if (useCurrentWindow) setUseCurrentWindow(true) }
      .navigate(true)
    assertThat(secondaryWindow.tabCount).describedAs(caseName).isEqualTo(expectedTabCount)
  }

  /**
   * Checks that `findWindowToReuse` returns the window where `openBlocking` reuses the editor tab of the file.
   * The file is open only in the other window of a split.
   * The query must not change the current window.
   */
  @Test
  fun testFindWindowToReuseMatchesOpenFile(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val file = openSourceFile("1.txt", focusEditor = false)
      val currentWindow = currentWindow()
      val otherWindow = createVerticalSplitter(currentWindow)
      manager.currentWindow = currentWindow
      openSourceFile("2.txt", focusEditor = false)
      manager.closeFile(file, currentWindow)
      assertThat(manager.windows.single { it.isFileOpen(file) }).isSameAs(otherWindow)

      val expectedComposite = assertThatNotNull(otherWindow.getComposite(file))
      val request = EditorOpenRequest(file, EditorTabActivation.SELECT)
      assertThat(manager.findWindowToReuse(request)).isSameAs(otherWindow)
      assertThat(manager.currentWindow).isSameAs(currentWindow)

      val composite = manager.openBlocking(request)
      assertThat(composite).isSameAs(expectedComposite)
    }
  }

  @Test
  fun testGetPreviousWindow(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    openSourceFile("1.txt", focusEditor = false)
    val currentWindow = currentWindow()
    val expectedFile = openSourceFile("2.txt", focusEditor = false)
    // the split copies the selected tab into the new window
    assertThat(currentWindow.selectedFile).isEqualTo(expectedFile)

    val secondaryWindow = createVerticalSplitter(currentWindow)

    assertThat(manager.windows).containsExactlyInAnyOrder(currentWindow, secondaryWindow)
    assertThat(secondaryWindow.selectedFile).isEqualTo(expectedFile)
    assertThat(manager.getPrevWindow(currentWindow)).isSameAs(secondaryWindow)
    assertThat(manager.getNextWindow(secondaryWindow)).isSameAs(currentWindow)
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun testFileEditorOpenRequestOptions(suspending: Boolean): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val exManager: FileEditorManagerEx = manager

    val file = getSourceFile("1.txt")
    val file2 = getSourceFile("2.txt")

    exManager.openFile(file, false)
    val primaryWindow = currentWindow(exManager)
    val secondaryWindow = createVerticalSplitter(primaryWindow, exManager)
    val request = FileEditorOpenRequest.withFocus(true).withPin(true)
    val composite = openInWindow(file2, secondaryWindow, request, suspending)
    assertThat(composite.allEditors).isNotEmpty()
    assertThat(secondaryWindow.isFileOpen(file2)).isTrue()
    assertThat(secondaryWindow.getComposite(file2)!!.isPinned).isTrue()
    exManager.closeFile(file, secondaryWindow)
  }

  @Test
  fun testFileEditorOpenRequestUsesManagedMode() {
    assertThat(FileEditorOpenRequest.defaults().openMode).isEqualTo(FileEditorOpenMode.MANAGED)
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun testDropOpensFilesInTargetWindow(explicitWindow: Boolean): Unit = timeoutRunBlocking {
    val first = getSourceFile("1.txt")
    val last = getSourceFile("2.txt")
    val target = withContext(Dispatchers.EDT) {
      openSourceFile("Test.java")
      val current = currentWindow()
      if (explicitWindow) createVerticalSplitter(current).also { manager.currentWindow = current } else current
    }
    val drop = object : Transferable {
      override fun getTransferDataFlavors() = arrayOf(uriListFlavor)
      override fun isDataFlavorSupported(flavor: DataFlavor) = flavor == uriListFlavor
      override fun getTransferData(flavor: DataFlavor) = listOf(first, last).joinToString("\r\n") { it.toNioPath().toUri().toASCIIString() }
    }
    project.service<FileDropManager>().handleDrop(drop, editor = null, editorWindowCandidate = target.takeIf { explicitWindow })
    withContext(Dispatchers.EDT) {
      assertThat(target.fileList).containsSubsequence(first, last)
      assertThat(target.selectedFile).isEqualTo(last)
    }
  }

  @ParameterizedTest
  @CsvSource("false, false, false, false", "true, false, false, true", "false, true, false, true",
             "true, true, false, true", "false, true, true, false", "true, true, true, false")
  fun testPreviewTabRequestOptions(
    automaticPreview: Boolean,
    forcePreview: Boolean,
    forbidPreview: Boolean,
    expectedPreview: Boolean,
  ): Unit = timeoutRunBlocking {
    val settings = UISettings.getInstance()
    val wasEnabled = withContext(Dispatchers.UI) {
      settings.openInPreviewTabIfPossible.also { settings.openInPreviewTabIfPossible = automaticPreview }
    }
    try {
      val file = LightVirtualFile("preview.txt", "text")
      file.putUserData(FileEditorManagerKeys.FORBID_PREVIEW_TAB, forbidPreview)
      val preview = if (forcePreview) EditorTabPreview.FORCED_PREVIEW else EditorTabPreview.PREVIEW
      manager.open(EditorOpenRequest(file, EditorTabActivation.SELECT, preview = preview))
      val isPreview = withContext(Dispatchers.EDT) { manager.getComposite(file)!!.isPreview }
      assertThat(isPreview).isEqualTo(expectedPreview)
      assertThat(withContext(Dispatchers.UI) { settings.openInPreviewTabIfPossible }).isEqualTo(automaticPreview)
    }
    finally {
      withContext(NonCancellable + Dispatchers.UI) {
        settings.openInPreviewTabIfPossible = wasEnabled
      }
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun testExplicitRequestPreservesOptionsInRightSplit(suspending: Boolean): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val first = getSourceFile("1.txt")
      val second = getSourceFile("2.txt")
      manager.requestOpenFile(first, FileEditorOpenRequest.defaults()).await()
      val request = FileEditorOpenRequest.defaults().withOpenMode(FileEditorOpenMode.RIGHT_SPLIT).withPin(true)
      val composite = if (suspending) manager.openFile(second, request) else manager.requestOpenFile(second, request).await()
      val rightWindow = manager.windows.single { it.isFileOpen(second) }
      assertThat(rightWindow.getComposite(second)).isSameAs(composite)
      assertThat((composite as EditorComposite).isPinned).isTrue()
      assertThat(rightWindow.selectedFile).isEqualTo(second)

      val third = getSourceFile("Test.java")
      manager.currentWindow = manager.windows.single { it !== rightWindow }
      val backgroundRequest = request.withSelectAsCurrent(false)
      val background = if (suspending) manager.openFile(third, backgroundRequest)
                       else manager.requestOpenFile(third, backgroundRequest).await()
      assertThat(rightWindow.getComposite(third)).isSameAs(background)
      assertThat((background as EditorComposite).isPinned).isTrue()
      assertThat(rightWindow.selectedFile).isEqualTo(second)
    }
  }

  @ParameterizedTest
  @CsvSource("false,false,false", "false,false,true", "false,true,false", "false,true,true",
             "true,false,false", "true,false,true", "true,true,false", "true,true,true")
  fun testNewRightSplitSelection(suspending: Boolean, selectAsCurrent: Boolean, requestFocus: Boolean): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      manager.requestOpenFile(getSourceFile("1.txt")).await()
      val originalWindow = manager.currentWindow
      val focusManager = RecordingFocusManager(IdeFocusManager.getGlobalInstance())
      ApplicationManager.getApplication().replaceService(IdeFocusManager::class.java, focusManager, disposable)
      val file = getSourceFile("2.txt")
      val request = FileEditorOpenRequest.defaults().withOpenMode(FileEditorOpenMode.RIGHT_SPLIT)
        .withSelectAsCurrent(selectAsCurrent).withRequestFocus(requestFocus)
      val composite = if (suspending) manager.openFile(file, request) else manager.requestOpenFile(file, request).await()
      val newWindow = manager.windows.single { it !== originalWindow }
      assertThat(newWindow.selectedComposite).isSameAs(composite)
      assertThat(newWindow.selectedFile).isEqualTo(file)
      val expectedWindow = if (selectAsCurrent) newWindow else originalWindow
      assertThat(manager.currentWindow).isSameAs(expectedWindow)
      executeSomeCoroutineTasksAndDispatchAllInvocationEvents(project)
      assertThat(manager.currentWindow).isSameAs(expectedWindow)
      if (!requestFocus || !selectAsCurrent) {
        assertThat(focusManager.requestedComponents).isEmpty()
      }
    }
  }

  @Suppress("OVERRIDE_DEPRECATION")
  private class RecordingFocusManager(private val delegate: IdeFocusManager) : IdeFocusManager() {
    val requestedComponents = mutableListOf<Component>()

    override fun requestFocus(component: Component, forced: Boolean): ActionCallback {
      requestedComponents.add(component)
      return ActionCallback.DONE
    }

    override fun getFocusTargetFor(component: JComponent): JComponent? = delegate.getFocusTargetFor(component)

    override fun doWhenFocusSettlesDown(runnable: Runnable) = delegate.doWhenFocusSettlesDown(runnable)

    override fun doWhenFocusSettlesDown(runnable: Runnable, modality: ModalityState) =
      delegate.doWhenFocusSettlesDown(runnable, modality)

    override fun doWhenFocusSettlesDown(runnable: ExpirableRunnable) = delegate.doWhenFocusSettlesDown(runnable)

    override fun getFocusedDescendantFor(component: Component): Component? = delegate.getFocusedDescendantFor(component)

    override fun isFocusTransferEnabled(): Boolean = delegate.isFocusTransferEnabled

    override fun getFocusOwner(): Component? = delegate.focusOwner

    override fun runOnOwnContext(context: DataContext, runnable: Runnable) = delegate.runOnOwnContext(context, runnable)

    override fun getLastFocusedFor(frame: Window?): Component? = delegate.getLastFocusedFor(frame)

    override fun getLastFocusedFrame(): IdeFrame? = delegate.lastFocusedFrame

    override fun getLastFocusedIdeWindow(): Window? = delegate.lastFocusedIdeWindow

    override fun toFront(component: JComponent) = delegate.toFront(component)
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun testLegacyRightSplitWithoutFocus(existingSplit: Boolean): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      manager.requestOpenFile(getSourceFile("1.txt")).await()
      val originalWindow = manager.currentWindow
      if (existingSplit) {
        openInRightSplit(getSourceFile("2.txt"), selectAsCurrent = true)
        manager.currentWindow = originalWindow
      }
      val file = getSourceFile("Test.java")
      // a right window that exists becomes current, and a new split window does not take the selection
      val rightWindow = openInRightSplit(file, selectAsCurrent = existingSplit)!!
      assertThat(rightWindow.selectedFile).isEqualTo(file)
      val expectedWindow = if (existingSplit) rightWindow else originalWindow
      assertThat(manager.currentWindow).isSameAs(expectedWindow)
      executeSomeCoroutineTasksAndDispatchAllInvocationEvents(project)
      assertThat(manager.currentWindow).isSameAs(expectedWindow)
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  @Suppress("DEPRECATION")
  fun testRightSplitActionWithoutFocus(existingSplit: Boolean): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      manager.requestOpenFile(getSourceFile("1.txt")).await()
      val originalWindow = manager.currentWindow
      if (existingSplit) {
        manager.open(EditorOpenRequest(getSourceFile("2.txt"), EditorTabActivation.SELECT, EditorTabPlace.RightSplit))
        manager.currentWindow = originalWindow
      }
      val file = getSourceFile("Test.java")
      val rightWindow = OpenInRightSplitAction.openInRightSplit(project, file, requestFocus = false)!!
      assertThat(rightWindow.selectedFile).isEqualTo(file)
      val expectedWindow = if (existingSplit) rightWindow else originalWindow
      assertThat(manager.currentWindow).isSameAs(expectedWindow)
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun testOpenAtTheDisposedWindowUsesTheDefaultPlace(suspending: Boolean): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      manager.requestOpenFile(getSourceFile("1.txt")).await()
      val file = getSourceFile("2.txt")
      val window = openInRightSplit(file, selectAsCurrent = false)!!
      val request = FileEditorOpenRequest.defaults()
      window.closeTabs(listOfNotNull(window.getComposite(project, file)), EditorClosePurpose.PROGRAM)
      assertThat(window.isDisposed).isTrue()
      // the place of a disposed window is the default place
      val composite = openInWindow(file, window, request, suspending)
      assertThat(manager.currentWindow!!.getComposite(file)).isSameAs(composite)
      assertThat(manager.currentWindow).isNotSameAs(window)
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun testNavigationRequestOwnsOpeningFlags(suspending: Boolean): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val first = getSourceFile("1.txt")
      val target = getSourceFile("Test.java")
      manager.requestOpenFile(first, FileEditorOpenRequest.defaults()).await()
      val descriptor = OpenFileDescriptor(project, target, 5).apply {
        isUseCurrentWindow = true
        isUsePreviewTab = true
      }
      val request = FileEditorOpenRequest.fromDescriptor(descriptor).withSelectAsCurrent(false).withPin(true)
      descriptor.isUseCurrentWindow = false
      descriptor.isUsePreviewTab = false
      val editor = if (suspending) manager.openTextEditor(descriptor, request)
                   else manager.requestOpenTextEditor(descriptor, request).await()
      assertThat(editor).isNotNull()
      assertThat(editor!!.caretModel.offset).isEqualTo(5)
      assertThat(manager.currentWindow!!.selectedFile).isEqualTo(first)
      assertThat(manager.getComposite(target)!!.isPinned).isTrue()
      assertThat(request.reuseOpen).isFalse()
      assertThat(request.usePreviewTab).isTrue()
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun testNavigationUsesCapturedDescriptorFlags(suspending: Boolean): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val file = getSourceFile("1.txt")
      val descriptor = OpenFileDescriptor(project, file).apply {
        isUseCurrentWindow = true
        isUsePreviewTab = true
      }
      val request = FileEditorOpenRequest.fromDescriptor(descriptor)
      descriptor.isUseCurrentWindow = false
      descriptor.isUsePreviewTab = false
      val settings = UISettings.getInstance()
      val oldPreviewSetting = settings.openInPreviewTabIfPossible
      settings.openInPreviewTabIfPossible = true
      try {
        val composite = if (suspending) manager.openEditor(descriptor, request)
                        else manager.requestOpenEditor(descriptor, request).await()
        assertThat((composite as EditorComposite).isPreview).isTrue()
      }
      finally {
        settings.openInPreviewTabIfPossible = oldPreviewSetting
      }
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  @Timeout(30)
  fun testRequestOpenFileDoesNotWait(explicitRequest: Boolean): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = getSourceFile("1.txt")
    val creationStarted = CompletableDeferred<Unit>()
    val proceedWithCreation = CompletableDeferred<Unit>()
    val provider = object : AsyncFileEditorProvider {
      override fun accept(project: Project, fileToAccept: VirtualFile): Boolean = fileToAccept == file
      override fun acceptRequiresReadAction(): Boolean = false
      override fun getEditorTypeId(): String = "request-overload"
      override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.HIDE_DEFAULT_EDITOR
      override fun createEditor(project: Project, file: VirtualFile): FileEditor = error("Use asynchronous creation")

      override suspend fun createFileEditor(
        project: Project,
        file: VirtualFile,
        document: Document?,
        editorCoroutineScope: CoroutineScope,
      ): FileEditor {
        creationStarted.complete(Unit)
        proceedWithCreation.await()
        return withContext(Dispatchers.EDT) {
          MyTextEditor(file, checkNotNull(document), "request-overload", 0)
        }
      }
    }
    registerProvider(provider)

    val baseManager: FileEditorManager = manager
    val future = if (explicitRequest) baseManager.requestOpenFile(file, FileEditorOpenRequest.defaults().withReuseOpen(true))
                 else baseManager.requestOpenFile(file)
    creationStarted.await()
    assertThat(future.isDone).isFalse()
    proceedWithCreation.complete(Unit)
    val composite = future.await()
    assertThat(composite.allEditors).hasSize(1)
    assertThat(composite.allProviders).containsExactly(provider)
  }

  @Test
  fun testRequestOpenTextEditorCompletesOnEdt(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = getSourceFile("1.txt")
    val creationStarted = CompletableDeferred<Unit>()
    val proceedWithCreation = CompletableDeferred<Unit>()

    registerProvider(object : AsyncFileEditorProvider {
      override fun accept(project: Project, fileToAccept: VirtualFile): Boolean = fileToAccept == file

      override fun acceptRequiresReadAction(): Boolean = false

      override fun getEditorTypeId(): String = "request-edt-completion"

      override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.HIDE_DEFAULT_EDITOR

      override fun createEditor(project: Project, file: VirtualFile): FileEditor = throw UnsupportedOperationException()

      override suspend fun createFileEditor(
        project: Project,
        file: VirtualFile,
        document: Document?,
        editorCoroutineScope: CoroutineScope,
      ): FileEditor {
        creationStarted.complete(Unit)
        proceedWithCreation.await()
        return withContext(Dispatchers.EDT) {
          MyTextEditor(file, checkNotNull(document), "request-edt-completion", 0)
        }
      }
    })

    // the callback is registered before the future completes, so it runs on the thread which completes it
    val completedOnEdt = CompletableDeferred<Boolean>()
    manager.requestOpenTextEditor(OpenFileDescriptor(project, file), FileEditorOpenRequest.defaults())
      .thenAccept { completedOnEdt.complete(EdtUtil.isCurrentThreadEdt()) }
    creationStarted.await()
    proceedWithCreation.complete(Unit)

    assertThat(completedOnEdt.await()).isTrue()
  }

  @Test
  fun testPsiFileNavigationHonorsRightSplit(): Unit = timeoutRunBlocking {
    val file = getSourceFile("1.txt")
    val file2 = getSourceFile("2.txt")
    manager.open(EditorOpenRequest(file, EditorTabActivation.FOCUS))
    val request = readAction {
      assertThatNotNull(assertThatNotNull(PsiManager.getInstance(project).findFile(file2)).navigationRequest())
    }

    NavigationService.getInstance(project).navigate(request, NavigationOptions.defaultOptions().openInRightSplit(true))

    withContext(Dispatchers.EDT) {
      val rightWindow = manager.windows.single { file2 in it.fileList }
      assertThat(rightWindow.fileList).containsExactly(file2)
      assertThat(manager.windows.single { it !== rightWindow }.fileList).containsExactly(file)
    }
  }

  @Test
  fun testRequestOpenFileHonorsRightSplitMode(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val exManager: FileEditorManagerEx = manager
    val file = getSourceFile("1.txt")
    val file2 = getSourceFile("2.txt")

    exManager.requestOpenFile(file, FileEditorOpenRequest.defaults()).await()
    assertThat(exManager.windowSplitCount).isEqualTo(1)

    exManager.requestOpenFile(file2, FileEditorOpenRequest.defaults().withOpenMode(FileEditorOpenMode.RIGHT_SPLIT)).await()
    assertThat(exManager.windowSplitCount).isEqualTo(2)
  }

  @Test
  fun testRightSplitModeKeepsOpenFileWithForbiddenSplitInItsWindow(): Unit = timeoutRunBlocking {
    val file = getSourceFile("1.txt")
    file.putUserData(FileEditorManagerKeys.FORBID_TAB_SPLIT, true)
    try {
      val originalComposite = withContext(Dispatchers.UiWithModelAccess) {
        openSingleTextEditor(file)
        checkNotNull(currentWindow().getComposite(file))
      }

      val composite = manager.open(
        EditorOpenRequest(
          file, EditorTabActivation.FOCUS, EditorTabPlace.RightSplit, reuseOpen = true
        )
      )

      assertThat(composite).isSameAs(originalComposite)
      assertThat(manager.windows).hasSize(1)
      withContext(Dispatchers.UiWithModelAccess) {
        assertThat(FileEditorManagerImpl.canOpenInSplit(manager, file, allowSplitCopy = false)).isFalse()
      }
      assertThat(manager.windows).hasSize(1)
    }
    finally {
      file.putUserData(FileEditorManagerKeys.FORBID_TAB_SPLIT, null)
    }
  }

  @ParameterizedTest(name = "openInInactiveSplitter={0}, reuseOpen={1}")
  @CsvSource("true, true", "true, false", "false, true", "false, false")
  fun testRefusedRightSplitKeepsOpenFileWithForbiddenSplitInItsWindow(openInInactiveSplitter: Boolean, reuseOpen: Boolean): Unit = timeoutRunBlocking {
    (AdvancedSettings.getInstance() as AdvancedSettingsImpl)
      .setSetting(FileEditorManagerImpl.EDITOR_OPEN_INACTIVE_SPLITTER, openInInactiveSplitter, disposable)
    val forbidden = getSourceFile("1.txt")
    val regular = getSourceFile("2.txt")
    forbidden.putUserData(FileEditorManagerKeys.FORBID_TAB_SPLIT, true)
    try {
      val (primaryWindow, originalComposite) = withContext(Dispatchers.UiWithModelAccess) {
        openSingleTextEditor(forbidden)
        openSingleTextEditor(regular)
        val primaryWindow = currentWindow()
        openRegularFileTwoWindowsAway(primaryWindow, regular)
        primaryWindow to checkNotNull(primaryWindow.getComposite(forbidden))
      }

      val composite = manager.open(
        EditorOpenRequest(forbidden, EditorTabActivation.FOCUS, EditorTabPlace.RightSplit, reuseOpen = reuseOpen),
      )

      assertThat(composite).isSameAs(originalComposite)
      assertThat(manager.windows).hasSize(3)
      assertFileOpenOnlyIn(forbidden, primaryWindow)
    }
    finally {
      forbidden.putUserData(FileEditorManagerKeys.FORBID_TAB_SPLIT, null)
    }
  }

  @Test
  fun testSyncRightSplitModeKeepsOpenFileWithForbiddenSplitInItsWindow(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      (AdvancedSettings.getInstance() as AdvancedSettingsImpl)
        .setSetting(FileEditorManagerImpl.EDITOR_OPEN_INACTIVE_SPLITTER, false, disposable)
      val forbidden = getSourceFile("1.txt")
      val regular = getSourceFile("2.txt")
      forbidden.putUserData(FileEditorManagerKeys.FORBID_TAB_SPLIT, true)
      try {
        openSingleTextEditor(forbidden)
        openSingleTextEditor(regular)
        val primaryWindow = currentWindow()
        openRegularFileTwoWindowsAway(primaryWindow, regular)
        val originalComposite = checkNotNull(primaryWindow.getComposite(forbidden))

        val composite = manager.openBlocking(
          EditorOpenRequest(
            forbidden, EditorTabActivation.FOCUS, EditorTabPlace.RightSplit
          )
        )

        assertThat(composite).isSameAs(originalComposite)
        assertThat(manager.windows).hasSize(3)
        assertFileOpenOnlyIn(forbidden, primaryWindow)
      }
      finally {
        forbidden.putUserData(FileEditorManagerKeys.FORBID_TAB_SPLIT, null)
      }
    }

  /**
   * Under [UISettings.TABS_NONE] the window lookup of a plain open matches the selected file only.
   * The split refusal matches every open file, so it must find a file which another file hides.
   */
  @Test
  fun testRightSplitModeKeepsUnselectedOpenFileWithForbiddenSplitInItsWindowWithoutTabs(): Unit = timeoutRunBlocking {
    (AdvancedSettings.getInstance() as AdvancedSettingsImpl)
      .setSetting(FileEditorManagerImpl.EDITOR_OPEN_INACTIVE_SPLITTER, false, disposable)
    val forbidden = getSourceFile("1.txt")
    val regular = getSourceFile("2.txt")
    forbidden.putUserData(FileEditorManagerKeys.FORBID_TAB_SPLIT, true)
    try {
      val (primaryWindow, originalComposite) = withContext(Dispatchers.UiWithModelAccess) {
        openSingleTextEditor(forbidden)
        openSingleTextEditor(regular)
        val primaryWindow = currentWindow()
        assertThat(primaryWindow.selectedFile).isSameAs(regular)
        openRegularFileTwoWindowsAway(primaryWindow, regular)
        UISettings.getInstance().editorTabPlacement = UISettings.TABS_NONE
        primaryWindow to checkNotNull(primaryWindow.getComposite(forbidden))
      }

      val composite = manager.open(
        EditorOpenRequest(
          forbidden, EditorTabActivation.FOCUS, EditorTabPlace.RightSplit
        )
      )

      assertThat(composite).isSameAs(originalComposite)
      assertThat(manager.windows).hasSize(3)
      assertFileOpenOnlyIn(forbidden, primaryWindow)
    }
    finally {
      forbidden.putUserData(FileEditorManagerKeys.FORBID_TAB_SPLIT, null)
    }
  }

  @Test
  fun testRightSplitModeOpensClosedFileWithForbiddenSplitInTheRightSplit(): Unit = timeoutRunBlocking {
    val file = getSourceFile("1.txt")
    file.putUserData(FileEditorManagerKeys.FORBID_TAB_SPLIT, true)
    try {
      withContext(Dispatchers.UiWithModelAccess) {
        openSingleTextEditor(getSourceFile("2.txt"))
      }
      val initialWindow = manager.windows.single()

      val composite = manager.open(
        EditorOpenRequest(
          file, EditorTabActivation.FOCUS, EditorTabPlace.RightSplit, reuseOpen = true
        )
      )

      assertThat(composite.allEditors).isNotEmpty()
      assertThat(manager.windows).hasSize(2)
      val splitWindow = manager.windows.single { it !== initialWindow }
      assertThat(splitWindow.fileList).containsExactly(file)
      assertThat(initialWindow.fileList).doesNotContain(file)
    }
    finally {
      file.putUserData(FileEditorManagerKeys.FORBID_TAB_SPLIT, null)
    }
  }

  @Test
  fun testCanOpenInRightSplitForFileWithForbiddenSplitOnlyWhileItIsClosed(): Unit = timeoutRunBlocking {
    val forbidden = getSourceFile("1.txt")
    val regular = getSourceFile("2.txt")
    forbidden.putUserData(FileEditorManagerKeys.FORBID_TAB_SPLIT, true)
    try {
      assertThat(OpenInRightSplitAction.canOpenInRightSplit(project, forbidden)).isTrue()
      assertThat(OpenInRightSplitAction.canOpenInRightSplit(project, regular)).isTrue()

      withContext(Dispatchers.UiWithModelAccess) {
        openSingleTextEditor(forbidden)
        openSingleTextEditor(regular)
      }

      assertThat(OpenInRightSplitAction.canOpenInRightSplit(project, forbidden)).isFalse()
      assertThat(OpenInRightSplitAction.canOpenInRightSplit(project, regular)).isTrue()
    }
    finally {
      forbidden.putUserData(FileEditorManagerKeys.FORBID_TAB_SPLIT, null)
    }
  }

  @ParameterizedTest
  @CsvSource("file,false", "file,true", "editor,false", "editor,true", "text,false", "text,true")
  fun testRequestCapturesOnlyManagedMode(api: String, explicitDefault: Boolean): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      manager.requestOpenFile(getSourceFile("1.txt"), FileEditorOpenRequest.defaults()).await()
      assertThat(manager.windowSplitCount).isEqualTo(1)
      val descriptor = OpenFileDescriptor(project, getSourceFile("2.txt"))
      val publicManager: FileEditorManager = manager
      val request = FileEditorOpenRequest.fromDescriptor(descriptor)
        .withOpenMode(if (explicitDefault) FileEditorOpenMode.DEFAULT else FileEditorOpenMode.MANAGED)
      lateinit var submitted: CompletableFuture<*>
      dispatchOpenInRightSplitGesture(disposable) {
        submitted = when (api) {
          "file" -> publicManager.requestOpenFile(descriptor.file, request)
          "editor" -> publicManager.requestOpenEditor(descriptor, request)
          else -> publicManager.requestOpenTextEditor(descriptor, request)
        }
      }
      submitted.await()
      assertThat(manager.windowSplitCount).isEqualTo(if (explicitDefault) 1 else 2)
      assertThat(request.openMode).isEqualTo(if (explicitDefault) FileEditorOpenMode.DEFAULT else FileEditorOpenMode.MANAGED)
    }

  @ParameterizedTest
  @ValueSource(strings = ["file", "editor", "text"])
  fun testSuspendingOpenIgnoresCurrentGesture(api: String): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    manager.openFile(getSourceFile("1.txt"), FileEditorOpenRequest.defaults())
    val descriptor = OpenFileDescriptor(project, getSourceFile("2.txt"))
    val request = FileEditorOpenRequest.defaults()
    lateinit var opening: Deferred<*>
    dispatchOpenInRightSplitGesture(disposable) {
      opening = async(start = CoroutineStart.UNDISPATCHED) {
        when (api) {
          "file" -> manager.openFile(descriptor.file, request)
          "editor" -> manager.openEditor(descriptor, request)
          else -> manager.openTextEditor(descriptor, request)
        }
      }
    }
    opening.await()
    assertThat(manager.isFileOpen(descriptor.file)).isTrue()
    assertThat(manager.windowSplitCount).isEqualTo(1)
    assertThat(request.openMode).isEqualTo(FileEditorOpenMode.MANAGED)
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun testExplicitWindowIgnoresCurrentGesture(suspending: Boolean): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    manager.openFile(getSourceFile("1.txt"), FileEditorOpenRequest.defaults())
    val targetWindow = currentWindow(manager)
    val file = getSourceFile("2.txt")
    val request = FileEditorOpenRequest.defaults()
    lateinit var opening: Deferred<FileEditorComposite>
    dispatchOpenInRightSplitGesture(disposable) {
      opening = async(start = CoroutineStart.UNDISPATCHED) {
        openInWindow(file, targetWindow, request, suspending)
      }
    }
    opening.await()
    assertThat(targetWindow.isFileOpen(file)).isTrue()
    assertThat(manager.windowSplitCount).isEqualTo(1)
    assertThat(request.openMode).isEqualTo(FileEditorOpenMode.MANAGED)
  }

  @Test
  @Timeout(30)
  fun testAwaitLoadedAfterOpeningTextEditor(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val editor = checkNotNull(manager.requestOpenTextEditor(
      OpenFileDescriptor(project, getSourceFile("1.txt")),
      FileEditorOpenRequest.defaults()).await()
    )
    manager.awaitLoaded(editor)
    assertThat(editor.isDisposed).isFalse()
    assertThat(AsyncEditorLoader.isEditorLoaded(editor)).isTrue()
  }

  @Test
  fun testRequestOpenFileCompletesWhenCompositeCloses(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = getSourceFile("1.txt")
    val creationStarted = CompletableDeferred<Unit>()

    registerProvider(object : AsyncFileEditorProvider {
      override fun accept(project: Project, fileToAccept: VirtualFile): Boolean = fileToAccept == file

      override fun acceptRequiresReadAction(): Boolean = false

      override fun getEditorTypeId(): String = "request-close-while-loading"

      override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.HIDE_DEFAULT_EDITOR

      override fun createEditor(project: Project, file: VirtualFile): FileEditor = throw UnsupportedOperationException()

      override suspend fun createFileEditor(
        project: Project,
        file: VirtualFile,
        document: Document?,
        editorCoroutineScope: CoroutineScope,
      ): FileEditor {
        creationStarted.complete(Unit)
        awaitCancellation()
      }
    })

    val completion = manager.requestOpenFile(file, FileEditorOpenRequest.defaults()).toCompletableFuture()
    creationStarted.await()
    manager.closeFile(file)

    waitUntil("The request must finish when the tab closes") {
      completion.isDone
    }
    assertThat(completion.isCancelled).isTrue()
  }

  @Test
  fun testRequestOpenFileCancellationDoesNotCancelOpening(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = getSourceFile("1.txt")
    val creationStarted = CompletableDeferred<Unit>()
    val proceedWithCreation = CompletableDeferred<Unit>()

    registerProvider(object : AsyncFileEditorProvider {
      override fun accept(project: Project, fileToAccept: VirtualFile): Boolean = fileToAccept == file

      override fun acceptRequiresReadAction(): Boolean = false

      override fun getEditorTypeId(): String = "request-cancel-wait"

      override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.HIDE_DEFAULT_EDITOR

      override fun createEditor(project: Project, file: VirtualFile): FileEditor = throw UnsupportedOperationException()

      override suspend fun createFileEditor(
        project: Project,
        file: VirtualFile,
        document: Document?,
        editorCoroutineScope: CoroutineScope,
      ): FileEditor {
        creationStarted.complete(Unit)
        proceedWithCreation.await()
        return withContext(Dispatchers.EDT) {
          MyTextEditor(file, checkNotNull(document), "request-cancel-wait", 0)
        }
      }
    })

    val completion = manager.requestOpenFile(file, FileEditorOpenRequest.defaults()).toCompletableFuture()
    creationStarted.await()
    assertThat(completion.cancel(false)).isTrue()
    proceedWithCreation.complete(Unit)

    waitUntil("The editor must open after the request future is canceled") {
      manager.getEditors(file).isNotEmpty()
    }
  }

  @Test
  fun testCloseFileWhileEditorIsBeingCreated(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = getSourceFile("1.txt")
    val creationStarted = CompletableDeferred<Unit>()
    val proceedWithCreation = CompletableDeferred<Unit>()
    val createdEditor = CompletableDeferred<Editor>()

    registerProvider(object : AsyncFileEditorProvider {
      override fun accept(project: Project, fileToAccept: VirtualFile): Boolean = fileToAccept == file

      override fun acceptRequiresReadAction(): Boolean = false

      override fun getEditorTypeId(): String = "close-while-loading"

      override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.HIDE_DEFAULT_EDITOR

      override fun createEditor(project: Project, file: VirtualFile): FileEditor = throw UnsupportedOperationException()

      override suspend fun createFileEditor(
        project: Project,
        file: VirtualFile,
        document: Document?,
        editorCoroutineScope: CoroutineScope,
      ): FileEditor {
        // NonCancellable makes the race deterministic: the editor creation finishes after the file is already closed
        return withContext(NonCancellable) {
          creationStarted.complete(Unit)
          proceedWithCreation.await()
          withContext(Dispatchers.EDT) {
            val textEditor = MyTextEditor(file, checkNotNull(document), "close-while-loading", 0)
            createdEditor.complete(textEditor.editor)
            textEditor
          }
        }
      }
    })

    // the window must exist before the non-waiting open below
    openSourceFile("2.txt", focusEditor = false)
    val window = currentWindow()
    manager.openBlocking(EditorOpenRequest(file, EditorTabActivation.SELECT, window.tabPlace(), waitForAvailability = false))
    creationStarted.await()
    manager.closeFile(file, window)
    proceedWithCreation.complete(Unit)

    val editor = createdEditor.await()
    waitUntil("editor created after the file was closed must be released") {
      !EditorFactory.getInstance().allEditors.contains(editor)
    }
  }

  /**
   * The real text editor path: [TextEditorWithPreviewProvider] creates the main editor first and only then suspends to build the
   * preview, so a close landing in between used to abandon a fully created `EditorImpl`.
   */
  @Test
  fun testCloseFileWhileSplitPreviewEditorIsBeingCreated(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = getSourceFile("1.txt")
    val previewCreationStarted = CompletableDeferred<Unit>()

    val previewProvider = object : AsyncFileEditorProvider {
      override fun accept(project: Project, fileToAccept: VirtualFile): Boolean = fileToAccept == file

      override fun acceptRequiresReadAction(): Boolean = false

      override fun getEditorTypeId(): String = "split-preview-never-finishes"

      override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.NONE

      override fun createEditor(project: Project, file: VirtualFile): FileEditor = throw UnsupportedOperationException()

      override suspend fun createFileEditor(
        project: Project,
        file: VirtualFile,
        document: Document?,
        editorCoroutineScope: CoroutineScope,
      ): FileEditor {
        previewCreationStarted.complete(Unit)
        // the main editor already exists at this point, so cancelling here is exactly the window that used to leak it
        awaitCancellation()
      }
    }
    registerProvider(object : TextEditorWithPreviewProvider(previewProvider) {})

    // the window must exist before the non-waiting open below
    openSourceFile("2.txt", focusEditor = false)
    val window = currentWindow()
    manager.openBlocking(EditorOpenRequest(file, EditorTabActivation.SELECT, window.tabPlace(), waitForAvailability = false))
    previewCreationStarted.await()

    val document = readAction { checkNotNull(FileDocumentManager.getInstance().getDocument(file)) }
    assertThat(EditorFactory.getInstance().allEditors.filter { it.document == document }).isNotEmpty()

    manager.closeFile(file, window)
    waitUntil("the main editor of a cancelled split open must be released") {
      EditorFactory.getInstance().allEditors.none { it.document == document }
    }
  }

  /**
   * The non-[AsyncFileEditorProvider] branch of the composite open: the editor is created in one EDT block, and a cancellation
   * arriving right after that block used to discard it.
   */
  @Test
  fun testCloseFileWhileNonAsyncEditorIsBeingCreated(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = getSourceFile("1.txt")
    val blockingEditorCreated = CompletableDeferred<Editor>()

    registerProvider(object : FileEditorProvider, DumbAware {
      override fun accept(project: Project, fileToAccept: VirtualFile): Boolean = fileToAccept == file

      override fun acceptRequiresReadAction(): Boolean = false

      override fun getEditorTypeId(): String = "non-async-close-while-loading"

      override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.HIDE_DEFAULT_EDITOR

      override fun createEditor(project: Project, file: VirtualFile): FileEditor {
        val document = checkNotNull(FileDocumentManager.getInstance().getDocument(file))
        return MyTextEditor(file, document, "non-async-close-while-loading", 0)
          .also { blockingEditorCreated.complete(it.editor) }
      }
    })
    // a sibling that never finishes keeps the composite open cancellable after the editor above already exists
    registerProvider(object : AsyncFileEditorProvider {
      override fun accept(project: Project, fileToAccept: VirtualFile): Boolean = fileToAccept == file

      override fun acceptRequiresReadAction(): Boolean = false

      override fun getEditorTypeId(): String = "sibling-never-finishes"

      override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.NONE

      override fun createEditor(project: Project, file: VirtualFile): FileEditor = throw UnsupportedOperationException()

      override suspend fun createFileEditor(
        project: Project,
        file: VirtualFile,
        document: Document?,
        editorCoroutineScope: CoroutineScope,
      ): FileEditor = awaitCancellation()
    })

    // the window must exist before the non-waiting open below
    openSourceFile("2.txt", focusEditor = false)
    val window = currentWindow()
    manager.openBlocking(EditorOpenRequest(file, EditorTabActivation.SELECT, window.tabPlace(), waitForAvailability = false))

    val editor = blockingEditorCreated.await()
    manager.closeFile(file, window)
    waitUntil("editor of a cancelled open must be released even for a non-async provider") {
      !EditorFactory.getInstance().allEditors.contains(editor)
    }
  }

  @Test
  fun testBlockingOpenUnderReadActionCompletesWhileBackgroundWriteActionIsPending(): Unit = timeoutRunBlocking {
    val virtualFile = getSourceFile("1.txt")
    val creationStarted = CompletableDeferred<Unit>()
    val proceedWithCreation = CompletableDeferred<Unit>()
    val writeActionPending = CompletableDeferred<Unit>()

    registerProvider(object : MockFileEditorProvider(policy = FileEditorPolicy.HIDE_DEFAULT_EDITOR), AsyncFileEditorProvider {
      override fun accept(project: Project, file: VirtualFile): Boolean = file == virtualFile

      override suspend fun createFileEditor(
        project: Project,
        file: VirtualFile,
        document: Document?,
        editorCoroutineScope: CoroutineScope,
      ): FileEditor {
        creationStarted.complete(Unit)
        proceedWithCreation.await()
        return withContext(Dispatchers.EDT) { createEditor(project, file) }
      }
    })

    val openJob = launch(Dispatchers.EDT) {
      // `runReadActionBlocking` starts no read action under the write-intent lock, and the test needs a real one
      @Suppress("ForbiddenInSuspectContextMethod", "SSBasedInspection")
      ApplicationManager.getApplication().runReadAction {
        manager.openFile(virtualFile, false)
      }
    }
    creationStarted.await()

    val threadingSupport = ApplicationManager.getApplication().threadingSupport
    val listener = object : WriteActionListener {
      override fun beforeWriteActionStart(action: Class<*>) {
        // bg write is pending
        if (!EdtUtil.isCurrentThreadEdt()) {
          writeActionPending.complete(Unit)
        }
      }
    }

    try {
      threadingSupport.addWriteActionListener(listener)

      val writeActionJob = launch(Dispatchers.Default) {
        backgroundWriteAction { }
      }
      writeActionPending.await()
      proceedWithCreation.complete(Unit)

      // keep shorter than test timeout
      val opened = withTimeoutOrNull(5.seconds) { openJob.join() } != null

      writeActionJob.cancelAndJoin()
      assertThat(opened).describedAs("the blocking open must complete while a background write action is pending").isTrue()
    }
    finally {
      threadingSupport.removeWriteActionListener(listener)
    }
  }

  @Test
  fun testMustNotAllowToTypeIntoFileRenamedToUnknownExtension(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val ioFile = IoTestUtil.createTestFile("test.txt", "")
    var file: VirtualFile? = null
    try {
      FileUtil.writeToFile(ioFile, byteArrayOf(1, 2, 3, 4, 29)) // to convince IDEA it's binary when renamed to an unknown extension
      file = assertThatNotNull(StandardFileSystems.local().refreshAndFindFileByPath(ioFile.absolutePath))
      assertThat(file.fileType).isEqualTo(PlainTextFileType.INSTANCE)
      FileEditorManager.getInstance(project).openFile(file, true)
      //noinspection SpellCheckingInspection
      renameInCommand(file, "test.unkneownExtensiosn")
      assertThat(file.fileType).isEqualTo(UnknownFileType.INSTANCE)
      assertThat(FileEditorManager.getInstance(project).isFileOpen(file)).isFalse() // must close
    }
    finally {
      try {
        ioFile.delete()
      }
      catch (_: IOException) {
      }
      VfsTestUtil.deleteFile(file!!)
    }
  }

  @Test
  fun testRenameUpdatesEditorsOfOpenFile(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    registerProvider(MyDefaultEditorProvider("t_default", "default"))
    registerProvider(object : MockFileEditorProvider("t_baz", "baz", FileEditorPolicy.HIDE_DEFAULT_EDITOR), DumbAware {
      override fun accept(project: Project, file: VirtualFile): Boolean = file.extension == "baz"
    })
    val file = createTempFooBar()
    manager.openFile(file, false)
    assertOpenedFileEditorsNames(file, "default")

    renameInCommand(file, "foo.baz")
    waitUntil("the renamed file must get the editor of its new extension") {
      manager.getEditors(file).map { it.name } == listOf("baz")
    }

    renameInCommand(file, "foo.bar")
    waitUntil("the file renamed back must get its old editor") {
      manager.getEditors(file).map { it.name } == listOf("default")
    }
  }

  @Test
  fun testOpenInRightSplitLeavesNoEmptySplitForFileWithoutProviders(): Unit = timeoutRunBlocking {
    val fileWithoutProviders = withContext(Dispatchers.UiWithModelAccess) {
      // a window to split has to exist, and its editor has to be loaded before the test ends, or it outlives the closed composite
      openSingleTextEditor(getSourceFile("1.txt"))
      createTempFooBar()
    }
    assertThat(manager.canOpenFile(fileWithoutProviders)).isFalse()

    val composite = manager.open(
      EditorOpenRequest(
        fileWithoutProviders, EditorTabActivation.FOCUS, EditorTabPlace.RightSplit
      )
    )

    assertThat(composite.allEditors).isEmpty()
    assertThat(manager.windows).hasSize(1)
  }

  /**
   * A requested window wins over an editor of the same file which is already open elsewhere.
   */
  @Test
  fun testRequestedWindowWinsOverAnAlreadyOpenEditor(): Unit = timeoutRunBlocking {
    val (file, secondaryWindow) = withContext(Dispatchers.UiWithModelAccess) {
      createSecondaryWindowWithSecondFileSelected()
    }
    assertThat(secondaryWindow.fileList).doesNotContain(file)

    manager.open(EditorOpenRequest(file, EditorTabActivation.SELECT, secondaryWindow.tabPlace(), reuseOpen = true))
    assertThat(secondaryWindow.fileList).contains(file)
  }

  /**
   * Without a requested window, the manager reuses the open editor.
   * A right-split batch overrides this behavior.
   */
  @Test
  fun testAlreadyOpenEditorIsReusedWithoutARequestedWindow(): Unit = timeoutRunBlocking {
    val (file, secondaryWindow) = withContext(Dispatchers.UiWithModelAccess) {
      createSecondaryWindowWithSecondFileSelected()
    }

    manager.open(EditorOpenRequest(file, EditorTabActivation.SELECT, reuseOpen = true))
    assertThat(secondaryWindow.fileList).doesNotContain(file)
  }

  @Test
  fun testRefillSkipsACompositeOfTheRequest(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val (first, secondaryWindow) = createSecondaryWindowWithSecondFileSelected()
    val primaryWindow = manager.windows.single { it !== secondaryWindow }
    val second = getSourceFile("2.txt")
    val closedFiles = mutableListOf<VirtualFile>()
    project.messageBus.connect(disposable).subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun fileClosed(source: FileEditorManager, file: VirtualFile) {
        closedFiles.add(file)
      }
    })
    val composites = listOf(assertThatNotNull(primaryWindow.getComposite(first)), assertThatNotNull(secondaryWindow.getComposite(second)))

    assertThat(manager.closeBlocking(EditorCloseRequest.Composites(composites, EditorClosePurpose.PROGRAM, moveFocus = true))).isTrue()

    assertThat(closedFiles).containsExactly(first, second)
    assertThat(manager.windows.flatMap { it.fileList }).isEmpty()
  }

  @Test
  fun testRefilledTabCountsAsOpen(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val (first, secondaryWindow) = createSecondaryWindowWithSecondFileSelected()
    val primaryWindow = manager.windows.single { it !== secondaryWindow }
    val second = getSourceFile("2.txt")

    manager.closeBlocking(EditorCloseRequest.Composites(listOf(assertThatNotNull(primaryWindow.getComposite(first))), EditorClosePurpose.PROGRAM, moveFocus = true))
    assertThat(primaryWindow.fileList).containsExactly(second)
    secondaryWindow.closeTabs(listOf(assertThatNotNull(secondaryWindow.getComposite(second))), EditorClosePurpose.PROGRAM)

    assertThat(manager.windows.flatMap { it.fileList }).containsExactly(second)
    assertThat(manager.hasOpenFiles()).isTrue()
  }

  @Test
  fun testCloseFileClosesEachTab(): Unit = timeoutRunBlocking {
    val file = withContext(Dispatchers.UiWithModelAccess) { openSourceFile("1.txt") }
    manager.openFile(file, FileEditorOpenRequest.defaults().withOpenMode(FileEditorOpenMode.NEW_WINDOW))
    withContext(Dispatchers.UiWithModelAccess) {
      try {
        assertThat(manager.getAllSplitters().filter { splitters -> splitters.windows().any { it.isFileOpen(file) } }).hasSize(2)

        manager.closeFile(file)

        assertThat(manager.getAllSplitters().flatMap { it.windows().toList() }.filter { it.isFileOpen(file) }).isEmpty()
      }
      finally {
        manager.closeBlocking(EditorCloseRequest.File(file, EditorClosePurpose.PROGRAM, moveFocus = false))
      }
    }
  }

  @Test
  fun testCloseFileOffEdtWithNoJob(): Unit = timeoutRunBlocking {
    val file = withContext(Dispatchers.UiWithModelAccess) { openSourceFile("1.txt") }
    val closed = CompletableDeferred<Unit>()
    // a raw thread has no job and no indicator
    thread(name = "close with no job") {
      try {
        manager.closeFile(file)
        closed.complete(Unit)
      }
      catch (t: Throwable) {
        closed.completeExceptionally(t)
      }
    }

    closed.await()

    withContext(Dispatchers.UiWithModelAccess) {
      assertThat(manager.isFileOpen(file)).isFalse()
    }
  }

  @Test
  fun testUnavailableCloseDoesNotRefill(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val (first, secondaryWindow) = createSecondaryWindowWithSecondFileSelected()
    val primaryWindow = manager.windows.single { it !== secondaryWindow }
    val second = getSourceFile("2.txt")

    manager.closeBlocking(EditorCloseRequest.Composites(listOf(assertThatNotNull(primaryWindow.getComposite(first))), EditorClosePurpose.UNAVAILABLE, moveFocus = true))

    assertThat(manager.windows).containsExactly(secondaryWindow)
    assertThat(secondaryWindow.fileList).containsExactly(second)
  }

  @Test
  fun testSelectionStaysWhenAnotherProjectIsActive(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = openSourceFile("1.txt")
    assertThat(manager.selectedEditor?.file).isEqualTo(file)

    val windowManager = com.intellij.openapi.wm.ex.WindowManagerEx.getInstanceEx()
    val guestDisposable = Disposer.newDisposable()
    val guest = com.intellij.mock.MockProject(null, guestDisposable)
    windowManager.addFrameGuest(project, guest)
    try {
      windowManager.setActiveProject(guest)
      assertThat(windowManager.getActiveProject(project)).isSameAs(guest)

      // the selected tab of the tree of the workspace is a tab of this project
      assertThat(manager.selectedEditor?.file).isEqualTo(file)
      assertThat(manager.currentFile).isEqualTo(file)
      assertThat(manager.selectedFiles).containsExactly(file)
    }
    finally {
      windowManager.removeFrameGuest(guest)
      Disposer.dispose(guestDisposable)
    }
  }

  @Test
  fun testPinChangePublishesBothLevels(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = openSourceFile("1.txt")
    val projectEvents = mutableListOf<VirtualFile>()
    val workspaceEvents = mutableListOf<kotlin.Pair<Project, VirtualFile>>()
    project.messageBus.connect(disposable).subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun filePinStateChanged(source: FileEditorManager, file: VirtualFile) {
        projectEvents.add(file)
      }
    })
    workspaceMessageBus().connect(disposable).subscribe(FileEditorManagerListener.WORKSPACE_FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun filePinStateChanged(source: FileEditorManager, file: VirtualFile) {
        workspaceEvents.add(source.project to file)
      }
    })

    currentWindow().setFilePinned(file, true)

    assertThat(projectEvents).containsExactly(file)
    assertThat(workspaceEvents).containsExactly(project to file)
  }

  @Test
  fun testOneProjectSelectionGivesOneEventOnEachLevel(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val projectEvents = mutableListOf<FileEditorManagerEvent>()
    val workspaceEvents = mutableListOf<FileEditorManagerEvent>()
    project.messageBus.connect(disposable).subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun selectionChanged(event: FileEditorManagerEvent) {
        projectEvents.add(event)
      }
    })
    workspaceMessageBus().connect(disposable).subscribe(FileEditorManagerListener.WORKSPACE_FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun selectionChanged(event: FileEditorManagerEvent) {
        workspaceEvents.add(event)
      }
    })
    val first = openSourceFile("1.txt")
    val second = openSourceFile("2.txt")

    manager.openFile(first, true)

    waitUntil(timeout = 5.seconds) { workspaceEvents.any { it.oldFile == second && it.newFile == first } }
    assertThat(projectEvents.filter { it.oldFile == second && it.newFile == first }).hasSize(1)
    val workspaceEvent = workspaceEvents.single { it.oldFile == second && it.newFile == first }
    assertThat(workspaceEvent.manager.project).isSameAs(project)
  }

  private fun workspaceMessageBus(): com.intellij.util.messages.MessageBus {
    val workspaceManager = com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager.getInstance(project)
    return (workspaceManager as com.intellij.openapi.fileEditor.workspace.impl.WorkspaceFileEditorManagerImpl).workspace.messageBus
  }

  /**
   * [FileEditorManagerImpl.findWindowToReuse] returns the window where `openBlocking` and `openFile` reuse the editor tab of a file.
   * The query rejects a wrapper of the file.
   * Synchronous opening of the wrapper reuses the editor tab of the file.
   */
  @Test
  fun testFindWindowToReuseRequiresOriginalFile(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = openSourceFile("1.txt", focusEditor = false)
    val window = currentWindow()
    val composite = assertThatNotNull(window.getComposite(file))
    val request = EditorOpenRequest(file, EditorTabActivation.SELECT)
    assertThat(manager.findWindowToReuse(request)).isSameAs(window)
    assertThat(manager.openBlocking(request)).isSameAs(composite)
    assertThat(manager.open(request)).isSameAs(composite)

    val virtualFiles = listOf(FakeVirtualFileWindow(file), FakeBackedVirtualFile(file))
    for (wrapper in virtualFiles) {
      val wrapperRequest = EditorOpenRequest(wrapper, EditorTabActivation.SELECT)
      assertFailsWith<IllegalArgumentException>(wrapper.javaClass.simpleName) {
        manager.findWindowToReuse(wrapperRequest)
      }
      assertThat(manager.openBlocking(wrapperRequest)).describedAs(wrapper.javaClass.simpleName).isSameAs(composite)
    }
  }

  /** Registers the only editor provider of [file]. It completes [started], then waits for [proceed] before it creates the editor. */
  private fun registerGatedProvider(file: VirtualFile, started: CompletableDeferred<Unit>, proceed: CompletableDeferred<Unit>) {
    registerProvider(object : MockFileEditorProvider(policy = FileEditorPolicy.HIDE_DEFAULT_EDITOR), AsyncFileEditorProvider {
      override fun accept(project: Project, candidate: VirtualFile): Boolean = candidate == file

      override suspend fun createFileEditor(
        project: Project,
        file: VirtualFile,
        document: Document?,
        editorCoroutineScope: CoroutineScope,
      ): FileEditor {
        started.complete(Unit)
        proceed.await()
        return createEditor(project, file)
      }
    })
  }

  /** Replaces the technology filter until the end of the test, see [TechnologyFilterForTest]. */
  private fun installTechnologyFilter(): TechnologyFilterForTest {
    val filter = TechnologyFilterForTest(project)
    ApplicationManager.getApplication().registerOrReplaceServiceInstance(TechnologyFilter::class.java, filter, disposable)
    return filter
  }

  private fun selectedEditorName(file: VirtualFile): String {
    return assertThatNotNull(manager.getSelectedEditor(file)).name
  }

  private fun nextWindow(window: EditorWindow, fileEditorManager: FileEditorManagerEx = manager): EditorWindow {
    return assertThatNotNull(fileEditorManager.getNextWindow(window))
  }

  private fun createVerticalSplitter(window: EditorWindow = currentWindow(), fileEditorManager: FileEditorManagerEx = manager): EditorWindow {
    fileEditorManager.createSplitter(SwingConstants.VERTICAL, window)
    return nextWindow(window, fileEditorManager)
  }

  /**
   * The right split selects a file in a sibling window also without the refusal.
   * So a test of the refusal uses a file two windows away.
   */
  private fun openRegularFileTwoWindowsAway(window: EditorWindow, file: VirtualFile) {
    val secondaryWindow = createVerticalSplitter(window)
    val tertiaryWindow = createVerticalSplitter(secondaryWindow)
    manager.openBlocking(EditorOpenRequest(file, EditorTabActivation.FOCUS, tertiaryWindow.tabPlace()))
    assertThat(currentWindow()).isSameAs(tertiaryWindow)
  }

  /** Opens [file] at the place of [window]: in a coroutine, or with the blocking form and a wait for the editors. */
  private suspend fun openInWindow(
    file: VirtualFile,
    window: EditorWindow,
    request: FileEditorOpenRequest,
    suspending: Boolean,
  ): FileEditorComposite {
    if (suspending) {
      return manager.open(request.toEditorOpenRequest(file, window.tabPlace()))
    }
    val composite = manager.openBlocking(request.toEditorOpenRequest(file, window.tabPlace()).copy(waitForAvailability = false))
    (composite as? EditorComposite)?.waitForAvailable()
    return composite
  }

  /** Opens [file] in the right split with no focus. `null`: no window shows the composite. */
  private fun openInRightSplit(file: VirtualFile, selectAsCurrent: Boolean): EditorWindow? {
    val activation = if (selectAsCurrent) EditorTabActivation.SELECT else EditorTabActivation.BACKGROUND
    val composite = manager.openBlocking(EditorOpenRequest(file, activation, EditorTabPlace.RightSplit, waitForAvailability = false)) as? EditorComposite ?: return null
    return manager.windows.firstOrNull { composite in it.composites() }
  }

  private fun assertFileOpenOnlyIn(file: VirtualFile, window: EditorWindow) {
    assertThat(window.fileList).contains(file)
    assertThat(manager.windows.filter { it !== window }).allSatisfy { assertThat(it.fileList).doesNotContain(file) }
  }

  private fun createSecondaryWindowWithSecondFileSelected(): SecondaryWindowFixture {
    val file = openSourceFile("1.txt", focusEditor = false)
    val primaryWindow = currentWindow()
    val secondaryWindow = createVerticalSplitter(primaryWindow)
    manager.openBlocking(EditorOpenRequest(getSourceFile("2.txt"), EditorTabActivation.FOCUS, secondaryWindow.tabPlace()))
    manager.closeFile(file, secondaryWindow)
    return SecondaryWindowFixture(file, secondaryWindow)
  }

  private fun openSingleTextEditor(file: VirtualFile): Editor {
    val editors = manager.openFile(file, false)
    assertThat(editors).hasSize(1)
    val editor = assertThatIsInstanceOf<TextEditor>(editors[0]).editor
    EditorTestUtil.waitForLoading(editor)
    return editor
  }

  private fun createTempFooBar(): VirtualFile {
    val io = Path.of(FileUtil.getTempDirectory(), "/src/foo.bar")
    io.write(byteArrayOf(1, 0, 2, 3))
    return assertThatNotNull(VirtualFileManager.getInstance().refreshAndFindFileByNioPath(io), "Can't find $io")
  }

  private fun assertOpenedFileEditorsNames(file: VirtualFile, vararg allNames: String) {
    val editors = manager.getEditors(file)
    assertThat(editors.map { it.name }).containsExactlyInAnyOrder(*allNames)
  }

  private inline fun <reified T : Any> assertThatIsInstanceOf(actual: Any?): T {
    assertThat(actual).isInstanceOf(T::class.java)
    return actual as T
  }

  private data class SecondaryWindowFixture(
    val file: VirtualFile,
    val secondaryWindow: EditorWindow,
  )

  /**
   * A [VirtualFileWindow] of [original], as for injected code.
   * The test reads no document of it.
   */
  private class FakeVirtualFileWindow(private val original: VirtualFile) : LightVirtualFile(original.name), VirtualFileWindow {
    override fun getDelegate(): VirtualFile = original

    override fun getDocumentWindow(): DocumentWindow = throw UnsupportedOperationException()
  }

  /** A [BackedVirtualFile] of [original], as for a notebook. */
  private class FakeBackedVirtualFile(private val original: VirtualFile) : LightVirtualFile(original.name), BackedVirtualFile {
    override fun getOriginFile(): VirtualFile = original
  }

  private class MyDumbAwareProvider : MockFileEditorProvider, DumbAware {
    constructor() : super("dumbAware")

    constructor(editorTypeId: String, fileEditorName: String, policy: FileEditorPolicy) : super(editorTypeId, fileEditorName, policy)
  }

  private class MyDefaultEditorProvider(editorTypeId: String, fileEditorName: String) :
    MockFileEditorProvider(editorTypeId, fileEditorName, FileEditorPolicy.NONE),
    DefaultPlatformFileEditorProvider,
    DumbAware

  private class MyTextEditorProvider(
    private val id: String,
    private val targetOffset: Int,
  ) : FileEditorProvider, DumbAware {
    override fun accept(project: Project, file: VirtualFile): Boolean = true

    override fun acceptRequiresReadAction(): Boolean = false

    override fun createEditor(project: Project, file: VirtualFile): FileEditor {
      val document = checkNotNull(FileDocumentManager.getInstance().getDocument(file))
      return MyTextEditor(file, document, id, targetOffset)
    }

    override fun getEditorTypeId(): String = id

    override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.HIDE_DEFAULT_EDITOR
  }

  private class MyTextEditor(
    private val file: VirtualFile,
    document: Document,
    private val name: String,
    private val targetOffset: Int,
  ) : Mock.MyFileEditor(), TextEditor {
    private val editor: Editor = EditorFactory.getInstance().createEditor(document)

    override fun dispose() {
      try {
        EditorFactory.getInstance().releaseEditor(editor)
      }
      finally {
        super.dispose()
      }
    }

    override fun getComponent(): JComponent = JLabel()

    override fun getName(): String = name

    override fun getEditor(): Editor = editor

    override fun canNavigateTo(navigatable: Navigatable): Boolean {
      return navigatable is OpenFileDescriptor && navigatable.offset == targetOffset
    }

    override fun navigateTo(navigatable: Navigatable) {
    }

    override fun getFile(): VirtualFile = file
  }

  companion object {
    @JvmStatic
    fun activeSplitterNavigationCases(): List<Arguments> = listOf(
      Arguments.of("default behavior reuses existing splitter", true, false, 1),
      Arguments.of("disabled inactive-splitter setting opens in active splitter", false, false, 2),
      Arguments.of("use current window still opens in active splitter", false, true, 2),
    )
  }
}

/**
 * A [TechnologyFilter] that keeps [module] from [project] while it is blocked, see [setBlocked].
 * A change publishes [TechnologyFilter.TOPIC] in a write action on the EDT, as the product filter does.
 */
private class TechnologyFilterForTest(private val project: Project) : FakeTechnologyFilterBase() {
  val module: PluginDescriptor = DefaultPluginDescriptor(PluginId.getId("test.file.editor.tech"), FileEditorManagerTest::class.java.classLoader)

  @Volatile
  private var isBlocked = false

  override fun isRestricted(project: Project): Boolean = isBlocked && project === this.project

  override fun isApplicable(module: PluginDescriptor, project: Project): Boolean = !isRestricted(project) || module !== this.module

  fun setBlocked(blocked: Boolean) {
    isBlocked = blocked
    incModificationCount()
    val publisher = ApplicationManager.getApplication().messageBus.syncPublisher(TechnologyFilter.TOPIC)
    runWriteAction {
      publisher.applicabilityChanged(project)
    }
  }
}

private fun renameInCommand(file: VirtualFile, newName: String) {
  WriteCommandAction.writeCommandAction(null).run<IOException> { file.rename(file, newName) }
}
