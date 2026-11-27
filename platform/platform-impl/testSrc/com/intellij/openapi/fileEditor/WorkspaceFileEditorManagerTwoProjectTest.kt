// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.ide.actions.CloseEditorAction
import com.intellij.ide.actions.Switcher
import com.intellij.ide.actions.SwitcherVirtualFile
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.history.WorkspaceEditorHistory
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.EditorCloseRequest
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.ProjectFileEditorManager
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager
import com.intellij.openapi.fileEditor.workspace.impl.WorkspaceFileEditorManagerImpl
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.openapi.workspace.LegacyWorkspaceHostApi
import com.intellij.openapi.workspace.WorkspaceMembersListener
import com.intellij.openapi.workspace.impl.memberKey
import com.intellij.openapi.workspace.workspace
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.TwoProjectWorkspace
import com.intellij.testFramework.junit5.fixture.twoProjectWorkspaceFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.Collections

/**
 * The workspace manager with two real project managers.
 * An assertion with the comment `one tree for the workspace` holds because the tabs of both projects are in one tree.
 */
@TestApplication
@Suppress("DEPRECATION")
internal class WorkspaceFileEditorManagerTwoProjectTest {
  private val fixture = twoProjectWorkspaceFixture()

  @Test
  @OptIn(LegacyWorkspaceHostApi::class)
  fun `two managers register in one workspace manager`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val host = setup.hostProject
    val member = setup.memberProject

    assertThat(member.workspace).isSameAs(host.workspace)
    assertThat(setup.workspace.hostProject).isSameAs(host)
    assertThat(setup.workspace.projects).containsExactly(host, member)
    assertThat(IdeFrameGuests.frameOwnerOf(member)).isSameAs(host)
    assertThat(host.name).isEqualTo("app")
    assertThat(member.name).isEqualTo("lib")
    assertThat(WorkspaceFileEditorManager.getInstance(member)).isSameAs(setup.workspaceManager)

    val hostSplitters = setup.hostManager.getAllSplitters()
    val memberSplitters = setup.memberManager.getAllSplitters()
    assertThat(setup.workspaceManager.getAllSplitters()).isEqualTo(hostSplitters)
    setup.activate(member)
    assertThat(setup.workspaceManager.getAllSplitters()).isEqualTo(hostSplitters)
    assertThat(memberSplitters).isEqualTo(hostSplitters) // one tree for the workspace
  }

  @Test
  fun `group 1 answers for the one tree of the workspace`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val (a, b) = openOneFileInEachProject(setup)
    val workspaceManager = setup.workspaceManager

    for (active in listOf(setup.hostProject, setup.memberProject)) {
      setup.activate(active)
      assertThat(workspaceManager.windows).containsExactly(*setup.hostManager.windows)
      assertThat(workspaceManager.windows).containsExactly(*setup.memberManager.windows)
      assertThat(workspaceManager.currentWindow).isSameAs(setup.hostManager.currentWindow)
      // the open of b comes last, so its tab is selected
      assertThat(projectOf(workspaceManager.selectedComposite)).isSameAs(setup.memberProject)
      assertThat(setup.hostManager.getAllComposites(a)).hasSize(1)
      assertThat(setup.memberManager.getAllComposites(b)).hasSize(1)
    }
  }

  @Test
  fun `a manager answers for the tree of the workspace`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val (a, b) = openOneFileInEachProject(setup)

    for (active in listOf(setup.hostProject, setup.memberProject)) {
      setup.activate(active)
      assertWorkspaceTree(setup, setup.hostManager, otherFile = b)
      assertWorkspaceTree(setup, setup.memberManager, otherFile = a)
    }
  }

  @Test
  fun `a file open in both projects gives two composites`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val file = setup.createFile(setup.hostProject, "shared.txt")
    setup.hostManager.open(EditorOpenRequest(file, EditorTabActivation.SELECT))
    setup.memberManager.open(EditorOpenRequest(file, EditorTabActivation.SELECT))
    setup.activate(setup.hostProject)

    val hostComposite = checkNotNull(setup.hostManager.getComposite(file))
    val memberComposite = checkNotNull(setup.memberManager.getComposite(file))
    assertThat(hostComposite).isNotSameAs(memberComposite)
    assertThat(projectOf(hostComposite)).isSameAs(setup.hostProject)
    assertThat(projectOf(memberComposite)).isSameAs(setup.memberProject)
    val hostWindow = setup.workspaceManager.windowOf(hostComposite)
    assertThat(hostWindow).isNotNull()
    assertThat(setup.workspaceManager.windowOf(memberComposite)).isSameAs(hostWindow) // one tree for the workspace
    assertThat(setup.hostManager.getAllComposites(file)).containsExactly(hostComposite)
    assertThat(setup.memberManager.getAllComposites(file)).containsExactly(memberComposite)
  }

  @Test
  fun `the suggested replacement of getComposite gives the composite of its own project`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val setup = fixture.get()
      val file = setup.createFile(setup.hostProject, "shared.txt")
      setup.hostManager.open(EditorOpenRequest(file, EditorTabActivation.SELECT))
      setup.memberManager.open(EditorOpenRequest(file, EditorTabActivation.SELECT))
      setup.activate(setup.memberProject)

      val hostComposite = checkNotNull(setup.hostManager.getComposite(file))
      assertThat(projectOf(hostComposite)).isSameAs(setup.hostProject)
      assertThat(setup.hostManager.getAllComposites(file).firstOrNull()).isSameAs(hostComposite)
      assertThat(setup.memberManager.getAllComposites(file).firstOrNull()).isSameAs(setup.memberManager.getComposite(file))
    }

  @Test
  fun `a background read of the selected editor gives the workspace selection with no warning`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val setup = fixture.get()
      val b = setup.createFile(setup.memberProject, "b.txt")
      val a = setup.createFile(setup.hostProject, "a.txt")
      // the tab of the host opens last, so it is the selected tab of the workspace
      setup.memberManager.open(EditorOpenRequest(b, EditorTabActivation.SELECT))
      setup.hostManager.open(EditorOpenRequest(a, EditorTabActivation.SELECT))
      setup.activate(setup.hostProject)
      waitUntil("The workspace selection must hold $a") { setup.workspaceManager.selectedCompositeFlow.value?.file == a }
      val warnings = Collections.synchronizedList(mutableListOf<String>())
      val processor = object : LoggedErrorProcessor() {
        override fun processWarn(category: String, message: String, t: Throwable?): Boolean {
          warnings.add(message)
          return true
        }
      }

      val selected = LoggedErrorProcessor.executeWith(processor).use {
        withContext(Dispatchers.Default) { setup.hostManager.selectedEditor }
      }

      assertThat(selected?.file).isEqualTo(a)
      assertThat(warnings.filter { it.contains("getCurrentWindow() on BGT") }).isEmpty()
    }

  @Test
  fun `a closed member leaves the other tabs alone`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val (a, _) = openOneFileInEachProject(setup)
    val workspaceManager = setup.workspaceManager

    val memberComposites = setup.memberManager.windows.flatMap { it.allComposites }
    assertThat(memberComposites).isNotEmpty()
    setup.memberManager.closeBlocking(EditorCloseRequest.Composites(memberComposites, EditorClosePurpose.PROJECT_CLOSED, moveFocus = true))
    assertThat(setup.memberManager.openFiles).isEmpty()
    assertThat(setup.hostManager.getComposite(a)).isNotNull()

    (setup.workspaceManager as WorkspaceFileEditorManagerImpl).memberClosing(setup.memberProject)
    setup.activate(setup.memberProject)
    assertThat(workspaceManager.windows).containsExactly(*setup.hostManager.windows) // one tree for the workspace
    assertThat(workspaceManager.currentWindow).isSameAs(setup.hostManager.currentWindow) // one tree for the workspace

    setup.activate(setup.hostProject)
    assertThat(workspaceManager.windows).containsExactly(*setup.hostManager.windows)
    assertThat(workspaceManager.currentWindow).isSameAs(setup.hostManager.currentWindow)
    assertThat(ProjectFileEditorManager.getInstance(setup.hostProject).getAllComposites(a))
      .containsExactlyElementsOf(setup.hostManager.windows.mapNotNull { it.getComposite(a) })
  }

  @Test
  fun `a closed member leaves the host tree alone`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val (a, _) = openOneFileInEachProject(setup)

    ProjectManagerEx.getInstanceEx().forceCloseProjectAsync(setup.memberProject, save = false)

    assertThat(IdeFrameGuests.activeProjectOf(setup.hostProject)).isSameAs(setup.hostProject)
    assertThat(setup.hostManager.getComposite(a)).isNotNull()
    assertThat(setup.workspaceManager.windows).containsExactly(*setup.hostManager.windows)
  }

  @Test
  fun `a closed member leaves the workspace order and keeps its saved records`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val a1 = setup.createFile(setup.hostProject, "a1.txt")
    val b1 = setup.createFile(setup.memberProject, "b1.txt")
    val a2 = setup.createFile(setup.hostProject, "a2.txt")
    for ((manager, file) in listOf(setup.hostManager to a1, setup.memberManager to b1, setup.hostManager to a2)) {
      manager.open(EditorOpenRequest(file, EditorTabActivation.SELECT))
    }
    val files = listOf(a1, b1, a2)
    val history = setup.workspace.service<WorkspaceEditorHistory>()
    // the history records a selection later
    waitUntil({ "The workspace order is ${history.entries().map { it.file.name }}" }) {
      history.entries().map { it.file }.filter { it in files } == files
    }
    val memberKey = setup.workspace.memberKey(setup.memberProject)

    // a real workspace tells its members listeners after the close of a member, see `WorkspaceImpl.publishMembersChanged`
    ProjectManagerEx.getInstanceEx().forceCloseProjectAsync(setup.memberProject, save = false)
    setup.workspace.messageBus.syncPublisher(WorkspaceMembersListener.TOPIC).memberRemoved(setup.memberProject)

    assertThat(history.entries().filter { it.file in files }).containsExactly(
      WorkspaceEditorHistory.Entry(setup.hostProject, a1),
      WorkspaceEditorHistory.Entry(setup.hostProject, a2),
    )
    assertThat(history.state.entries.filter { item -> files.any { it.url == item.url } }).containsExactly(
      WorkspaceEditorHistory.Item(project = null, url = a1.url),
      WorkspaceEditorHistory.Item(project = memberKey, url = b1.url),
      WorkspaceEditorHistory.Item(project = null, url = a2.url),
    )
  }

  @Test
  fun `the close editor action closes the tab of its window, not the tab of the active project`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val setup = fixture.get()
      val file = setup.createFile(setup.hostProject, "shared.txt")
      setup.hostManager.open(EditorOpenRequest(file, EditorTabActivation.SELECT))
      setup.memberManager.open(EditorOpenRequest(file, EditorTabActivation.SELECT))
      setup.activate(setup.hostProject)
      val hostComposite = checkNotNull(setup.hostManager.getComposite(file))
      val memberComposite = checkNotNull(setup.memberManager.getComposite(file))
      val memberWindow = checkNotNull(setup.workspaceManager.windowOf(memberComposite))

      val action = CloseEditorAction()
      val context = SimpleDataContext.builder()
        .add(CommonDataKeys.PROJECT, setup.hostProject)
        .add(EditorWindow.DATA_KEY, memberWindow)
        .add(CommonDataKeys.VIRTUAL_FILE, file)
        .build()
      action.actionPerformed(TestActionEvent.createTestEvent(action, context))

      assertThat(memberWindow.allComposites).doesNotContain(memberComposite)
      assertThat(setup.workspaceManager.windowOf(hostComposite)?.allComposites).contains(hostComposite)
    }

  @Test
  fun `a switcher row closes the tab of its composite`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val file = setup.createFile(setup.hostProject, "shared.txt")
    setup.hostManager.open(EditorOpenRequest(file, EditorTabActivation.SELECT))
    setup.memberManager.open(EditorOpenRequest(file, EditorTabActivation.SELECT))
    setup.activate(setup.hostProject)
    val hostComposite = checkNotNull(setup.hostManager.getComposite(file))
    val memberComposite = checkNotNull(setup.memberManager.getComposite(file))
    val memberWindow = checkNotNull(setup.workspaceManager.windowOf(memberComposite))

    val closed = Switcher.SwitcherPanel.closeVirtualFileForTest(setup.memberProject, file, memberWindow, memberComposite)

    assertThat(closed).isTrue()
    assertThat(memberWindow.allComposites).doesNotContain(memberComposite)
    assertThat(setup.workspaceManager.windowOf(hostComposite)?.allComposites).contains(hostComposite)
  }

  @Test
  fun `a switcher row with no tab keeps the tab of the other project`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val setup = fixture.get()
      val file = setup.createFile(setup.hostProject, "shared.txt")
      setup.hostManager.open(EditorOpenRequest(file, EditorTabActivation.SELECT))
      setup.memberManager.open(EditorOpenRequest(file, EditorTabActivation.SELECT))
      setup.activate(setup.memberProject)
      val memberComposite = checkNotNull(setup.memberManager.getComposite(file))
      val memberWindow = checkNotNull(setup.workspaceManager.windowOf(memberComposite))

      Switcher.SwitcherPanel.closeVirtualFileForTest(setup.hostProject, file, window = null)

      assertThat(memberWindow.allComposites).contains(memberComposite)
    }

  @Test
  fun `a switcher row opens the tab of its own project`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val file = setup.createFile(setup.hostProject, "shared.txt")
    val other = setup.createFile(setup.hostProject, "other.txt")
    for (manager in listOf(setup.hostManager, setup.memberManager)) {
      manager.open(EditorOpenRequest(file, EditorTabActivation.SELECT))
      manager.open(EditorOpenRequest(other, EditorTabActivation.SELECT))
    }
    val hostComposite = setup.hostManager.getAllComposites(file).single()
    val memberComposite = setup.memberManager.getAllComposites(file).single()
    val hostWindow = checkNotNull(setup.workspaceManager.windowOf(hostComposite))
    val memberWindow = checkNotNull(setup.workspaceManager.windowOf(memberComposite))
    val hostTabs = hostWindow.allComposites
    val memberTabs = memberWindow.allComposites
    setup.activate(setup.hostProject)

    val memberRow = SwitcherVirtualFile(setup.memberProject, file, memberWindow, memberComposite)
    Switcher.SwitcherPanel.openVirtualFileForTest(setup.hostProject, memberRow)

    assertThat(memberWindow.selectedComposite).isSameAs(memberComposite)
    assertThat(memberWindow.allComposites).containsExactlyElementsOf(memberTabs)
    assertThat(hostWindow.selectedComposite).isNotSameAs(hostComposite)

    val hostRow = SwitcherVirtualFile(setup.hostProject, file, hostWindow, hostComposite)
    Switcher.SwitcherPanel.openVirtualFileForTest(setup.memberProject, hostRow)

    assertThat(hostWindow.selectedComposite).isSameAs(hostComposite)
    assertThat(hostWindow.allComposites).containsExactlyElementsOf(hostTabs)
  }

  private suspend fun openOneFileInEachProject(setup: TwoProjectWorkspace): kotlin.Pair<VirtualFile, VirtualFile> {
    val a = setup.createFile(setup.hostProject, "a.txt")
    val b = setup.createFile(setup.memberProject, "b.txt")
    setup.hostManager.open(EditorOpenRequest(a, EditorTabActivation.SELECT))
    setup.memberManager.open(EditorOpenRequest(b, EditorTabActivation.SELECT))
    return a to b
  }

  /** [manager] answers for the windows of the workspace, and a lookup by file keeps the project of [manager]. */
  private fun assertWorkspaceTree(setup: TwoProjectWorkspace, manager: FileEditorManagerImpl, otherFile: VirtualFile) {
    assertThat(manager.windows).containsExactly(*setup.workspaceManager.windows)
    val projects = manager.windows.flatMap { it.allComposites }.map { projectOf(it) }
    assertThat(projects).containsExactlyInAnyOrder(setup.hostProject, setup.memberProject) // one tree for the workspace
    assertThat(manager.getComposite(otherFile)).isNull()
    assertThat(manager.getAllComposites(otherFile)).isEmpty()
  }

  /** `EditorComposite.project` is `internal`, so the test reads the project of the text editor of the composite. */
  private fun projectOf(composite: EditorComposite?): Project? {
    return composite?.allEditors?.filterIsInstance<TextEditor>()?.firstOrNull()?.editor?.project
  }
}
