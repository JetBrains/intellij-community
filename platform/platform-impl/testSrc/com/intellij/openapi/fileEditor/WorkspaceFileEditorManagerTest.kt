// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.ide.startup.impl.StartupManagerImpl
import com.intellij.mock.MockProject
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.components.ComponentManagerEx
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.impl.editorTabKeyImpl
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.EditorCloseRequest
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager
import com.intellij.openapi.fileEditor.workspace.impl.WorkspaceFileEditorManagerImpl
import com.intellij.openapi.fileEditor.workspace.impl.projectEditorSplitters
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.startup.StartupManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFilePreCloseCheck
import com.intellij.openapi.workspace.impl.memberKey
import com.intellij.openapi.workspace.workspace
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.platform.util.coroutines.childScope
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.fileEditorManagerFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.replaceService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.Color
import javax.swing.JPanel
import javax.swing.SwingConstants
import kotlinx.coroutines.withContext

@TestApplication
internal class WorkspaceFileEditorManagerTest {
  @TestDisposable
  private lateinit var disposable: Disposable

  private val projectFixture = projectFixture(
    openProjectTask = OpenProjectTask {
      beforeInitTasks += { it.putUserData(FileEditorManagerKeys.ALLOW_IN_LIGHT_PROJECT, true) }
    },
    openAfterCreation = true,
  )
  private val managerFixture = projectFixture.fileEditorManagerFixture()
  private val closedProjectPathFixture = tempPathFixture()

  private val project: Project
    get() = projectFixture.get()

  private val manager: FileEditorManagerImpl
    get() = managerFixture.get()

  private val workspaceManager: WorkspaceFileEditorManager
    get() = WorkspaceFileEditorManager.getInstance(project.workspace)

  @Test
  fun `the two accessors give one service`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    assertThat(WorkspaceFileEditorManager.getInstance(project)).isSameAs(WorkspaceFileEditorManager.getInstance(project.workspace))
  }

  @Test
  fun `the splitters give the workspace of the project`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    assertThat(manager.mainSplitters.workspace).isSameAs(project.workspace)
  }

  @Test
  fun `the service gives the manager and the tree of the project`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val implementation = workspaceManager as WorkspaceFileEditorManagerImpl
    assertThat(implementation.managerOf(project)).isSameAs(manager)
    assertThat(implementation.treeOf(project)).isSameAs(manager.editorTree)
  }

  @Test
  fun `group 1 answers the same as the manager`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val first = LightVirtualFile("first.txt")
    val second = LightVirtualFile("second.txt")
    manager.openFile(first, true)
    manager.openFile(second, true)
    val window = requireNotNull(manager.currentWindow)
    manager.createSplitter(SwingConstants.VERTICAL, window)

    assertThat(workspaceManager.windows).containsExactly(*manager.windows)
    assertThat(workspaceManager.currentWindow).isSameAs(manager.currentWindow)
    assertThat(workspaceManager.mainSplitters).isSameAs(manager.mainSplitters)
    assertThat(workspaceManager.dockContainer).isSameAs(manager.dockContainer)
    assertThat(workspaceManager.hasSplitOrUndockedWindows()).isEqualTo(manager.hasSplitOrUndockedWindows()).isTrue()
    val component = requireNotNull(manager.component)
    assertThat(workspaceManager.getSplittersFor(component)).isSameAs(manager.getSplittersFor(component))
  }

  @Test
  fun `windowOf finds the window of a composite`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = LightVirtualFile("split.txt")
    val tabs = openInTwoWindows(file)
    val (firstComposite, firstWindow) = tabs[0]
    val (secondComposite, secondWindow) = tabs[1]

    assertThat(firstComposite).isNotSameAs(secondComposite)
    assertThat(workspaceManager.windowOf(firstComposite)).isSameAs(firstWindow)
    assertThat(workspaceManager.windowOf(secondComposite)).isSameAs(secondWindow)

    firstWindow.closeTabs(listOf(firstComposite), EditorClosePurpose.PROGRAM)
    assertThat(workspaceManager.windowOf(firstComposite)).isNull()
    assertThat(workspaceManager.windowOf(secondComposite)).isSameAs(secondWindow)
  }

  @Test
  fun `openTab opens in the window of the place`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = LightVirtualFile("opened.txt")
    manager.openBlocking(EditorOpenRequest(file, EditorTabActivation.SELECT))
    val window = requireNotNull(manager.currentWindow)

    manager.createSplitter(SwingConstants.VERTICAL, window)
    val otherWindow = manager.windows.single { it !== window }
    val second = LightVirtualFile("second.txt")
    val secondComposite = manager.openBlocking(EditorOpenRequest(second, EditorTabActivation.SELECT, place = otherWindow.tabPlace()))
    assertThat(otherWindow.getComposite(second)).isSameAs(secondComposite)

    val step = workspaceManager.openTab(project, EditorOpenRequest(second, EditorTabActivation.SELECT, place = otherWindow.tabPlace()))
    assertThat(step).isEqualTo(otherWindow to secondComposite)

    val third = LightVirtualFile("third.txt")
    val (thirdWindow, thirdComposite) = requireNotNull(workspaceManager.openTab(project, EditorOpenRequest(third, EditorTabActivation.SELECT, place = window.tabPlace())))
    assertThat(thirdWindow).isSameAs(window)
    assertThat(window.getComposite(third)).isSameAs(thirdComposite)
  }

  @Test
  fun `the close of composites closes each tab in its window`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val byComposites = LightVirtualFile("composites.txt")
    val tabs = openInTwoWindows(byComposites)
    assertThat(manager.closeBlocking(EditorCloseRequest.Composites(listOf(tabs[0].first), EditorClosePurpose.PROGRAM, moveFocus = true))).isTrue()
    assertThat(tabs[0].second.isFileOpen(byComposites)).isFalse()
    assertThat(tabs[1].second.getComposite(byComposites)).isSameAs(tabs[1].first)

    VirtualFilePreCloseCheck.EP_NAME.point.registerExtension(object : VirtualFilePreCloseCheck {
      override fun canCloseFile(file: VirtualFile): Boolean = false
    }, disposable)
    val kept = tabs[1]
    assertThat(manager.closeBlocking(EditorCloseRequest.Composites(listOf(kept.first), EditorClosePurpose.USER, moveFocus = true))).isFalse()
    assertThat(kept.second.getComposite(byComposites)).isSameAs(kept.first)
  }

  @Test
  fun `setTabPinned pins the tab of the composite`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = LightVirtualFile("pinned.txt")
    manager.openFile(file, true)
    val composite = requireNotNull(manager.currentWindow?.getComposite(file))

    workspaceManager.setTabPinned(composite, true)
    assertThat(composite.isPinned).isTrue()

    workspaceManager.setTabPinned(composite, false)
    assertThat(composite.isPinned).isFalse()
  }

  @Test
  fun `selection values follow the current window`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val first = LightVirtualFile("first.txt")
    val second = LightVirtualFile("second.txt")
    manager.openFile(first, true)
    manager.openFile(second, true)
    manager.createSplitter(SwingConstants.VERTICAL, requireNotNull(manager.currentWindow))

    val currentWindow = requireNotNull(manager.currentWindow)
    val selected = requireNotNull(currentWindow.selectedComposite)
    assertThat(workspaceManager.selectedComposite).isSameAs(selected)
    assertThat(workspaceManager.selectedCompositeFlow.first { it != null }).isSameAs(selected)
    val expected = listOf(currentWindow) + manager.windows.filter { it !== currentWindow }
    assertThat(workspaceManager.selectedComposites).containsExactlyElementsOf(expected.mapNotNull { it.selectedComposite })
    assertThat(workspaceManager.getTabSelectionHistory()).containsExactlyElementsOf(
      manager.getSelectionHistoryList().mapNotNull { (file, window) -> window.getComposite(file)?.let { window to it } }
    ).isNotEmpty()
  }

  @Test
  fun `a presentation applies to the tab`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = LightVirtualFile("presented.txt")
    manager.openFile(file, true)
    val window = requireNotNull(manager.currentWindow)
    val composite = requireNotNull(window.getComposite(file))
    val tab = window.tabbedPane.tabs.tabs.single { it.editorTabKeyImpl?.composite === composite }

    val implementation = workspaceManager as WorkspaceFileEditorManagerImpl
    val changed = manager.computeTabPresentation(composite).copy(title = "changed.txt", backgroundColor = Color.RED)
    implementation.applyTabPresentation(composite, changed)
    assertThat(tab.text).isEqualTo("changed.txt")
    assertThat(tab.tabColor).isEqualTo(Color.RED)

    val computed = manager.computeTabPresentation(composite)
    implementation.applyTabPresentation(composite, computed)
    assertThat(manager.computeTabPresentation(composite)).isEqualTo(computed)
    assertThat(tab.text).isEqualTo(computed.title)
  }

  @Test
  fun `the dispose of the manager ends the tree`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val splitters = manager.mainSplitters
    val other = FileEditorManagerImpl(project, (project as ComponentManagerEx).getCoroutineScope().childScope("other manager"))
    val otherSplitters = other.mainSplitters
    assertThat(otherSplitters).isNotSameAs(splitters)

    Disposer.dispose(other)
    assertThat(otherSplitters.coroutineScope.isActive).isFalse()

    assertThat(projectEditorSplitters(project)).isSameAs(manager.mainSplitters).isSameAs(splitters)
  }

  @Test
  fun `a member with a window uses the tree of the window`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = LightVirtualFile("split.txt")
    val (first, second) = openInTwoWindows(file).map { it.second }
    val windowManager = WindowManagerEx.getInstanceEx()
    val guest = MockProject(null, disposable)
    windowManager.addFrameGuest(project, guest)
    try {
      windowManager.setActiveProject(guest)
      assertThat(windowManager.getActiveProject(project)).isSameAs(guest)

      assertThat(workspaceManager.windows).isEmpty()
      assertThat(first.owner.getNextWindow(first)).isSameAs(manager.getNextWindow(first)).isSameAs(second)
      assertThat(second.owner.getPrevWindow(second)).isSameAs(manager.getPrevWindow(second)).isSameAs(first)
    }
    finally {
      windowManager.removeFrameGuest(guest)
    }
  }

  @Test
  fun `the splitters are null when the active project has no tree`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    manager.openFile(LightVirtualFile("live.txt"), true)
    val component = requireNotNull(manager.currentWindow).component
    assertThat(workspaceManager.mainSplitters).isSameAs(manager.mainSplitters)
    assertThat(workspaceManager.getSplittersFor(component)).isSameAs(manager.mainSplitters)

    val windowManager = WindowManagerEx.getInstanceEx()
    val guest = MockProject(null, disposable)
    windowManager.addFrameGuest(project, guest)
    try {
      windowManager.setActiveProject(guest)

      // the guest has no file editor manager, so there is no tree to answer from
      assertThat(workspaceManager.mainSplitters).isNull()
      assertThat(workspaceManager.getSplittersFor(component)).isNull()
    }
    finally {
      windowManager.removeFrameGuest(guest)
    }
  }

  @Test
  fun `the splitters are null after the close of the project`(): Unit = timeoutRunBlocking {
    val path = closedProjectPathFixture.get()
    val task = OpenProjectTask {}.prepareForTests(asNewProject = true)
    val projectManager = ProjectManagerEx.getInstanceEx()
    val closedProject = projectManager.newProjectAsync(path, task)
    projectManager.openProjectAsync(path, task.withProject(closedProject))
    val closedWorkspaceManager = try {
      closedProject.putUserData(FileEditorManagerKeys.ALLOW_IN_LIGHT_PROJECT, true)
      val scope = (closedProject as ComponentManagerEx).getCoroutineScope().childScope("the manager of the closed project")
      val closedManager = FileEditorManagerImpl(closedProject, scope)
      closedProject.replaceService(FileEditorManager::class.java, closedManager, closedProject)
      val result = WorkspaceFileEditorManager.getInstance(closedProject)
      withContext(Dispatchers.UiWithModelAccess) {
        assertThat(result.mainSplitters).isSameAs(closedManager.mainSplitters)
      }
      (StartupManager.getInstance(closedProject) as StartupManagerImpl).allActivitiesPassedFuture.join()
      result
    }
    finally {
      projectManager.forceCloseProjectAsync(closedProject, save = false)
    }

    withContext(Dispatchers.UiWithModelAccess) {
      assertThat(closedWorkspaceManager.mainSplitters).isNull()
      assertThat(closedWorkspaceManager.getSplittersFor(JPanel())).isNull()
    }
  }

  @Test
  fun `the next window of the last window is the first window`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val file = LightVirtualFile("cycle.txt")
    manager.openFile(file, true)
    val start = requireNotNull(manager.currentWindow)
    start.split(orientation = SwingConstants.VERTICAL, forceSplit = true, virtualFile = null, focusNew = false)
    start.split(orientation = SwingConstants.VERTICAL, forceSplit = true, virtualFile = null, focusNew = false)
    val splitters = start.owner
    val windows = splitters.getOrderedWindows()
    assertThat(windows).hasSize(3)

    assertThat(splitters.getNextWindow(windows[0])).isSameAs(windows[1])
    assertThat(splitters.getNextWindow(windows[2])).isSameAs(windows[0])
    assertThat(splitters.getPrevWindow(windows[0])).isSameAs(windows[2])
    assertThat(splitters.getPrevWindow(windows[1])).isSameAs(windows[0])
  }

  @Test
  fun `the member key of the host project is null`() {
    assertThat(project.workspace.memberKey(project)).isNull()
  }

  private fun openInTwoWindows(file: VirtualFile): List<Pair<EditorComposite, EditorWindow>> {
    manager.openFile(file, true)
    manager.createSplitter(SwingConstants.VERTICAL, requireNotNull(manager.currentWindow))
    val tabs = manager.windows.mapNotNull { window -> window.getComposite(file)?.let { it to window } }
    assertThat(tabs).hasSize(2)
    return tabs
  }
}
