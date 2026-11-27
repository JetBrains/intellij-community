// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.fileEditor.impl.CountingPreCloseCheck
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorTabPreCloseCheck
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.EditorCloseRequest
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.ProjectFileEditorManager
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager
import com.intellij.openapi.fileEditor.workspace.impl.EditorTabSelectionEvent
import com.intellij.openapi.fileEditor.workspace.impl.WorkspaceFileEditorManagerImpl
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.workspace.workspace
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.fileEditorManagerFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import javax.swing.SwingConstants

@TestApplication
internal class ProjectFileEditorManagerTest {
  @TestDisposable
  private lateinit var disposable: Disposable

  private val projectFixture = projectFixture(
    openProjectTask = OpenProjectTask {
      beforeInitTasks += { it.putUserData(FileEditorManagerKeys.ALLOW_IN_LIGHT_PROJECT, true) }
    },
    openAfterCreation = true,
  )
  private val managerFixture = projectFixture.fileEditorManagerFixture()

  private val otherProjectFixture = projectFixture(
    openProjectTask = OpenProjectTask {
      beforeInitTasks += { it.putUserData(FileEditorManagerKeys.ALLOW_IN_LIGHT_PROJECT, true) }
    },
    openAfterCreation = true,
  )
  private val otherManagerFixture = otherProjectFixture.fileEditorManagerFixture()

  private val manager: FileEditorManagerImpl
    get() = managerFixture.get()

  private val workspaceManager: WorkspaceFileEditorManager
    get() = WorkspaceFileEditorManager.getInstance(projectFixture.get().workspace)

  @Test
  fun `close by file and closeEditorTabs close each tab`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = LightVirtualFile("split.txt")

    openInTwoWindows(file)
    assertThat(manager.close(EditorCloseRequest.File(file, EditorClosePurpose.PROGRAM, moveFocus = true))).isTrue()
    assertThat(manager.windows.filter { it.isFileOpen(file) }).isEmpty()

    openInTwoWindows(file)
    manager.closeEditorTabs(file)
    assertThat(manager.windows.filter { it.isFileOpen(file) }).isEmpty()
  }

  @Test
  fun `close by composites drops another project`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = LightVirtualFile("other.txt")
    val (otherComposite, otherWindow) = openTab(otherManagerFixture.get(), file)

    assertThat(manager.close(EditorCloseRequest.Composites(listOf(otherComposite), EditorClosePurpose.PROGRAM, moveFocus = true))).isTrue()
    assertThat(otherWindow.isFileOpen(file)).isTrue()
  }

  @Test
  fun `closeBlocking closes on the EDT with no dispatch`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = LightVirtualFile("blocking.txt")
    val (composite, window) = openTab(manager, file)

    assertThat(manager.closeBlocking(EditorCloseRequest.Composites(listOf(composite), EditorClosePurpose.PROGRAM, moveFocus = true))).isTrue()
    assertThat(window.isFileOpen(file)).isFalse()
  }

  @Test
  fun `close by composites runs one check for USER`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    var refused: VirtualFile? = null
    val check = CountingPreCloseCheck { it != refused }
    EditorTabPreCloseCheck.EP_NAME.point.registerExtension(check, disposable)

    val closed = LightVirtualFile("closed.txt")
    openInTwoWindows(closed)
    val closedComposites = manager.windows.mapNotNull { it.getComposite(closed) }
    assertThat(manager.closeBlocking(EditorCloseRequest.Composites(closedComposites, EditorClosePurpose.USER, moveFocus = true))).isTrue()
    assertThat(check.count).isEqualTo(1)
    assertThat(manager.windows.filter { it.isFileOpen(closed) }).isEmpty()

    val kept = LightVirtualFile("kept.txt")
    refused = kept
    openInTwoWindows(kept)
    val keptComposites = manager.windows.mapNotNull { it.getComposite(kept) }
    assertThat(keptComposites).hasSize(2)
    assertThat(manager.closeBlocking(EditorCloseRequest.Composites(keptComposites, EditorClosePurpose.USER, moveFocus = true))).isFalse()
    assertThat(check.count).isEqualTo(2)
    assertThat(manager.windows.mapNotNull { it.getComposite(kept) }).containsExactlyInAnyOrderElementsOf(keptComposites)
  }

  @Test
  fun `closeBlocking off the EDT closes the tab`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = LightVirtualFile("background.txt")
    val (composite, window) = openTab(manager, file)

    val closed = withContext(Dispatchers.Default) {
      manager.closeBlocking(EditorCloseRequest.Composites(listOf(composite), EditorClosePurpose.PROGRAM, moveFocus = true))
    }

    assertThat(closed).isTrue()
    assertThat(window.isFileOpen(file)).isFalse()
  }

  @Test
  fun `close events keep their order`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = LightVirtualFile("closed.txt")
    manager.openFile(file, true)
    val window = requireNotNull(manager.currentWindow)
    val events = mutableListOf<String>()
    val connection = projectFixture.get().messageBus.connect(disposable)
    connection.subscribe(FileEditorManagerListener.Before.FILE_EDITOR_MANAGER, object : FileEditorManagerListener.Before {
      override fun beforeFileClosed(source: FileEditorManager, closedFile: VirtualFile) {
        events.add("before ${closedFile.name}, open in the window: ${window.isFileOpen(closedFile)}")
      }
    })
    connection.subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun fileClosed(source: FileEditorManager, closedFile: VirtualFile) {
        events.add("closed ${closedFile.name}, open in the window: ${window.isFileOpen(closedFile)}")
      }

      override fun filePinStateChanged(source: FileEditorManager, pinnedFile: VirtualFile) {
        events.add("pin ${pinnedFile.name}")
      }
    })

    window.setFilePinned(file, true)
    window.setFilePinned(file, false)
    manager.closeFile(file)

    assertThat(events).containsExactly(
      "pin closed.txt",
      "pin closed.txt",
      "before closed.txt, open in the window: true",
      "closed closed.txt, open in the window: false",
    )
  }

  @Test
  fun `the tab UI topic publishes the pin and the selection to the project`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = LightVirtualFile("listened.txt")
    val (composite, _) = openTab(manager, file)
    val editor = requireNotNull(composite.selectedWithProvider)
    val otherFile = LightVirtualFile("other.txt")
    val (otherComposite, _) = openTab(manager, otherFile)
    val otherEditor = requireNotNull(otherComposite.selectedWithProvider)
    val pinned = mutableListOf<VirtualFile>()
    val selected = mutableListOf<FileEditorManagerEvent>()
    projectFixture.get().messageBus.connect(disposable).subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun filePinStateChanged(source: FileEditorManager, pinnedFile: VirtualFile) {
        pinned.add(pinnedFile)
      }

      override fun selectionChanged(event: FileEditorManagerEvent) {
        selected.add(event)
      }
    })

    val listener = requireNotNull((workspaceManager as WorkspaceFileEditorManagerImpl).tabUiPublisher)
    listener.tabPinStateChanged(composite)
    listener.selectionChanged(EditorTabSelectionEvent(
      oldComposite = otherComposite,
      oldEditorWithProvider = otherEditor,
      newComposite = composite,
      newEditorWithProvider = editor,
    ))

    assertThat(pinned).containsExactly(file)
    // the selection collector of the manager can publish the open of the files too
    assertThat(selected.filter { it.oldEditor === otherEditor.fileEditor && it.newEditor === editor.fileEditor }).hasSize(1)
  }

  @Test
  fun `a close of a tab counts the change of the open set`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = LightVirtualFile("counted.txt")
    val (_, window) = openTab(manager, file)
    val count = FileEditorManagerImpl.OPEN_FILE_SET_MODIFICATION_COUNT.modificationCount

    window.closeTabs(listOfNotNull(window.getComposite(manager.project, file)), EditorClosePurpose.PROGRAM)

    assertThat(window.isFileOpen(file)).isFalse()
    assertThat(FileEditorManagerImpl.OPEN_FILE_SET_MODIFICATION_COUNT.modificationCount).isGreaterThan(count)
  }

  @Test
  fun `open gives the composite and a window shows it`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = LightVirtualFile("opened.txt")

    val composite = requireNotNull(manager.open(EditorOpenRequest(file, EditorTabActivation.SELECT)) as? EditorComposite)

    val window = requireNotNull(manager.currentWindow)
    assertThat(window.getComposite(file)).isSameAs(composite)
    assertThat(workspaceManager.windowOf(composite)).isSameAs(window)
  }

  @Test
  fun `open with a window place opens in that window`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val (_, window) = openTab(manager, LightVirtualFile("first.txt"))
    manager.createSplitter(SwingConstants.VERTICAL, window)
    val otherWindow = manager.windows.single { it !== window }
    val file = LightVirtualFile("placed.txt")
    val request = EditorOpenRequest(file, EditorTabActivation.SELECT, place = otherWindow.tabPlace())

    val composite = manager.open(request)

    assertThat(otherWindow.getComposite(file)).isSameAs(composite)
    assertThat(window.isFileOpen(file)).isFalse()
    assertThat(manager.openBlocking(request)).isSameAs(composite)
    assertThat(otherWindow.composites().count { it.file == file }).isEqualTo(1)
  }

  @Test
  fun `openBlocking on the EDT opens with no dispatch`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = LightVirtualFile("blocking.txt")

    val composite = manager.openBlocking(EditorOpenRequest(file, EditorTabActivation.SELECT, waitForAvailability = false))

    assertThat(composite).isInstanceOf(EditorComposite::class.java)
    assertThat(requireNotNull(manager.currentWindow).getComposite(file)).isSameAs(composite)
  }

  @Test
  fun `a disposed window place is the default place`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val (_, window) = openTab(manager, LightVirtualFile("first.txt"))
    manager.createSplitter(SwingConstants.VERTICAL, window)
    val otherWindow = manager.windows.single { it !== window }
    val place = otherWindow.tabPlace()
    window.unsplitAll()
    assertThat(otherWindow.isDisposed).isTrue()
    val file = LightVirtualFile("default.txt")

    val composite = manager.open(EditorOpenRequest(file, EditorTabActivation.SELECT, place = place))

    assertThat(manager.currentWindow).isSameAs(window)
    assertThat(window.getComposite(file)).isSameAs(composite)
  }

  @Test
  fun `the open set holds each composite of a window of the project`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val split = LightVirtualFile("split.txt")
    openInTwoWindows(split)
    val single = LightVirtualFile("single.txt")
    openTab(manager, single)
    val otherProjectFile = LightVirtualFile("other.txt")
    val (otherComposite, _) = openTab(otherManagerFixture.get(), otherProjectFile)
    val projectManager = ProjectFileEditorManager.getInstance(projectFixture.get())

    val windowComposites = manager.windows.flatMap { it.allComposites }
    assertThat(windowComposites).hasSize(3)
    assertThat(projectManager.openComposites).containsAll(windowComposites).doesNotContain(otherComposite)
    assertThat(projectManager.getAllComposites(split)).hasSize(2)
    for (file in listOf(split, single, otherProjectFile, LightVirtualFile("unopened.txt"))) {
      assertThat(projectManager.isFileOpen(file)).describedAs(file.name).isEqualTo(projectManager.getAllComposites(file).isNotEmpty())
    }
  }

  private fun openTab(fileEditorManager: FileEditorManagerImpl, file: VirtualFile): Pair<EditorComposite, EditorWindow> {
    fileEditorManager.openBlocking(EditorOpenRequest(file, EditorTabActivation.FOCUS))
    val window = requireNotNull(fileEditorManager.currentWindow)
    return requireNotNull(window.getComposite(file)) to window
  }

  private fun openInTwoWindows(file: VirtualFile) {
    val (_, window) = openTab(manager, file)
    manager.createSplitter(SwingConstants.VERTICAL, window)
    assertThat(manager.windows.filter { it.isFileOpen(file) }).hasSize(2)
  }
}
