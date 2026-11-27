// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.EditorCloseRequest
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.EditorTabPlace
import com.intellij.openapi.fileEditor.workspace.EditorTabPreview
import com.intellij.openapi.fileEditor.workspace.impl.WorkspaceFileEditorManagerImpl
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.TwoProjectWorkspace
import com.intellij.testFramework.junit5.fixture.twoProjectWorkspaceFixture
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The tabs of two member projects in the one tree of the workspace. */
@TestApplication
internal class WorkspaceOneWindowTest {
  private val fixture = twoProjectWorkspaceFixture()

  @Test
  fun tabsOfTwoProjectsShareOneWindow(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val (a, b) = openOneTabInEachProject(setup)

    val window = setup.workspaceManager.windows.single()
    assertThat(window.composites().toList()).containsExactly(a, b)
    assertThat(window.composites().map { it.project }.toList()).containsExactly(setup.hostProject, setup.memberProject)
  }

  @Test
  fun projectCloseOfTheMemberClosesItsTabsInEachWindow(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val mainTab = setup.memberManager.open(EditorOpenRequest(setup.createFile(setup.memberProject, "b1.txt"), EditorTabActivation.SELECT)) as EditorComposite
    val fileInDetachedWindow = setup.createFile(setup.memberProject, "b2.txt")
    val detachedTab = setup.memberManager.open(EditorOpenRequest(fileInDetachedWindow, EditorTabActivation.SELECT, EditorTabPlace.NewWindow(false))) as EditorComposite
    val detachedWindow = setup.workspaceManager.windowOf(detachedTab)!!
    try {
      assertThat(detachedWindow.owner.isFloating).isTrue()
      assertThat(setup.workspaceManager.windowOf(mainTab)).isNotSameAs(detachedWindow)

      setup.memberManager.closeBlocking(EditorCloseRequest.All(EditorClosePurpose.PROJECT_CLOSED))

      assertThat(setup.workspaceManager.windows.flatMap { it.composites().toList() }).isEmpty()
      assertThat(detachedWindow.composites().toList()).isEmpty()
      assertThat(setup.memberManager.openFiles).isEmpty()
    }
    finally {
      // a text editor is released on the EDT, so the tabs close before the fixture ends
      detachedWindow.closeTabs(detachedWindow.composites().toList(), EditorClosePurpose.PROGRAM)
    }
  }

  @Test
  fun memberCloseRemovesOnlyTheTabsOfItsProject(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val (a, b) = openOneTabInEachProject(setup)

    (setup.workspaceManager as WorkspaceFileEditorManagerImpl).memberClosing(setup.memberProject)

    assertThat(setup.workspaceManager.windows.flatMap { it.composites().toList() }).containsExactly(a)
    assertThat(b.isDisposeStarted).isTrue()
    assertThat(setup.memberManager.openFiles).isEmpty()
  }

  @Test
  fun trimToSizeClosesThePreviewTabOfTheMemberAndKeepsThePinnedTabOfTheHost(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val file = setup.createFile(setup.hostProject, "shared.txt")
    val a = setup.hostManager.open(EditorOpenRequest(file, EditorTabActivation.SELECT, pin = true)) as EditorComposite
    val b = setup.memberManager.open(EditorOpenRequest(file, EditorTabActivation.SELECT, preview = EditorTabPreview.FORCED_PREVIEW)) as EditorComposite
    val window = setup.workspaceManager.windowOf(a)!!
    assertThat(window.composites().toList()).containsExactly(a, b)
    assertThat(a.isPinned).isTrue()
    assertThat(b.isPreview).isTrue()

    window.trimToSize(fileToIgnore = null, transferFocus = false)

    assertThat(window.composites().toList()).containsExactly(a)
    assertThat(setup.hostManager.openFiles).containsExactly(file)
    assertThat(setup.memberManager.openFiles).isEmpty()
  }

  @Test
  fun projectManagerAnswersForTheWorkspaceTree(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    openOneTabInEachProject(setup)

    val windows = setup.workspaceManager.windows
    assertThat(windows).isNotEmpty()
    assertThat(FileEditorManagerEx.getInstanceEx(setup.hostProject).windows).containsExactly(*windows)
    assertThat(FileEditorManagerEx.getInstanceEx(setup.memberProject).windows).containsExactly(*windows)
  }

  @Test
  @Suppress("DEPRECATION")
  fun closeFileOfTheMemberClosesItsTabAfterTheTabOfTheHost(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val file = setup.createFile(setup.hostProject, "shared.txt")
    val a = setup.hostManager.open(EditorOpenRequest(file, EditorTabActivation.SELECT)) as EditorComposite
    val b = setup.memberManager.open(EditorOpenRequest(file, EditorTabActivation.SELECT)) as EditorComposite
    val window = setup.workspaceManager.windowOf(a)!!
    assertThat(window.composites().toList()).containsExactly(a, b)

    setup.memberManager.closeFile(file)

    assertThat(window.composites().toList()).containsExactly(a)
    assertThat(setup.hostManager.openFiles).containsExactly(file)
    assertThat(setup.memberManager.openFiles).isEmpty()
  }

  @Test
  fun closeCallsTheListenerOfTheProjectOfTheTab(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val (_, b) = openOneTabInEachProject(setup)
    val disposable = Disposer.newDisposable()
    try {
      val hostClosed = closedFilesOf(setup.hostProject, disposable)
      val memberClosed = closedFilesOf(setup.memberProject, disposable)

      setup.workspaceManager.windowOf(b)!!.closeTabs(listOf(b), EditorClosePurpose.PROGRAM)

      assertThat(memberClosed).containsExactly(b.file)
      assertThat(hostClosed).isEmpty()
    }
    finally {
      Disposer.dispose(disposable)
    }
  }

  @Test
  fun selectionMakesTheProjectActive(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val (a, b) = openOneTabInEachProject(setup)
    val window = setup.workspaceManager.windowOf(b)!!
    window.setSelectedComposite(a, focusEditor = false)
    awaitActiveProject(setup, setup.hostProject)

    window.setSelectedComposite(b, focusEditor = false)

    awaitActiveProject(setup, setup.memberProject)
  }

  @Test
  fun openWithFocusMakesTheProjectActive(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val (a, b) = openOneTabInEachProject(setup)
    awaitActiveProject(setup, setup.memberProject)

    setup.hostManager.open(EditorOpenRequest(a.file, EditorTabActivation.FOCUS))

    assertThat(setup.workspaceManager.windowOf(a)).isNotNull().isSameAs(setup.workspaceManager.windowOf(b))
    awaitActiveProject(setup, setup.hostProject)
  }

  private fun activeProjectOf(setup: TwoProjectWorkspace): Project = WindowManagerEx.getInstanceEx().getActiveProject(setup.hostProject)

  /** Waits until [expected] is the active project. The selection reaches the active project later, on a thread of the scope of the tree. */
  private suspend fun awaitActiveProject(setup: TwoProjectWorkspace, expected: Project) {
    waitUntil({ "The active project is ${activeProjectOf(setup)}, not $expected" }) { activeProjectOf(setup) === expected }
  }

  private suspend fun openOneTabInEachProject(setup: TwoProjectWorkspace): kotlin.Pair<EditorComposite, EditorComposite> {
    val a = setup.hostManager.open(EditorOpenRequest(setup.createFile(setup.hostProject, "a.txt"), EditorTabActivation.SELECT)) as EditorComposite
    val b = setup.memberManager.open(EditorOpenRequest(setup.createFile(setup.memberProject, "b.txt"), EditorTabActivation.SELECT)) as EditorComposite
    return a to b
  }

  /** The files that `fileClosed` of the bus of [project] gives, until [disposable] ends. */
  private fun closedFilesOf(project: Project, disposable: Disposable): List<VirtualFile> {
    val result = ArrayList<VirtualFile>()
    project.messageBus.connect(disposable).subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun fileClosed(source: FileEditorManager, file: VirtualFile) {
        result.add(file)
      }
    })
    return result
  }
}
