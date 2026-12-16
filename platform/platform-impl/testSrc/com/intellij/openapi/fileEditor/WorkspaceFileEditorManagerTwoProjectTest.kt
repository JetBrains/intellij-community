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
import com.intellij.testFramework.junit5.fixture.ProjectWorkspaceFixture
import com.intellij.testFramework.junit5.fixture.projectWorkspaceFixture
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
  private val fixture = projectWorkspaceFixture("lib")

  @Test
  @OptIn(LegacyWorkspaceHostApi::class)
  fun `two managers register in one workspace manager`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val host = setup.hostProject
    val member = setup.members[0]

    assertThat(member.workspace).isSameAs(host.workspace)
    assertThat(setup.workspace.hostProject).isSameAs(host)
    assertThat(setup.workspace.projects).containsExactly(member)
    assertThat(IdeFrameGuests.frameOwnerOf(member)).isSameAs(host)
    assertThat(host.name).isEqualTo("host")
    assertThat(member.name).isEqualTo("lib")
    assertThat(WorkspaceFileEditorManager.getInstance(member)).isSameAs(setup.workspaceFileEditorManager)

    val hostSplitters = setup.hostFileEditorManager.getAllSplitters()
    val memberSplitters = setup.memberFileEditorManagers[0].getAllSplitters()
    assertThat(setup.workspaceFileEditorManager.getAllSplitters()).isEqualTo(hostSplitters)
    setup.activate(member)
    assertThat(setup.workspaceFileEditorManager.getAllSplitters()).isEqualTo(hostSplitters)
    assertThat(memberSplitters).isEqualTo(hostSplitters) // one tree for the workspace
  }

  @Test
  fun `group 1 answers for the one tree of the workspace`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val (a, b) = openOneFileInEachProject(setup)
    val workspaceManager = setup.workspaceFileEditorManager

    for (active in listOf(setup.hostProject, setup.members[0])) {
      setup.activate(active)
      assertThat(workspaceManager.windows).containsExactly(*setup.hostFileEditorManager.windows)
      assertThat(workspaceManager.windows).containsExactly(*setup.memberFileEditorManagers[0].windows)
      assertThat(workspaceManager.currentWindow).isSameAs(setup.hostFileEditorManager.currentWindow)
      // the open of b comes last, so its tab is selected
      assertThat(projectOf(workspaceManager.selectedComposite)).isSameAs(setup.members[0])
      assertThat(setup.hostFileEditorManager.getAllComposites(a)).hasSize(1)
      assertThat(setup.memberFileEditorManagers[0].getAllComposites(b)).hasSize(1)
    }
  }

  @Test
  fun `a manager answers for the tree of the workspace`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val (a, b) = openOneFileInEachProject(setup)

    for (active in listOf(setup.hostProject, setup.members[0])) {
      setup.activate(active)
      assertWorkspaceTree(setup, setup.hostFileEditorManager, otherFile = b)
      assertWorkspaceTree(setup, setup.memberFileEditorManagers[0], otherFile = a)
    }
  }

  @Test
  fun `a file open in both projects gives two composites`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val file = setup.createFile(setup.hostProject, "shared.txt")
    setup.hostFileEditorManager.open(EditorOpenRequest(file, EditorTabActivation.SELECT))
    setup.memberFileEditorManagers[0].open(EditorOpenRequest(file, EditorTabActivation.SELECT))
    setup.activate(setup.hostProject)

    val hostComposite = checkNotNull(setup.hostFileEditorManager.getComposite(file))
    val memberComposite = checkNotNull(setup.memberFileEditorManagers[0].getComposite(file))
    assertThat(hostComposite).isNotSameAs(memberComposite)
    assertThat(projectOf(hostComposite)).isSameAs(setup.hostProject)
    assertThat(projectOf(memberComposite)).isSameAs(setup.members[0])
    val hostWindow = setup.workspaceFileEditorManager.windowOf(hostComposite)
    assertThat(hostWindow).isNotNull()
    assertThat(setup.workspaceFileEditorManager.windowOf(memberComposite)).isSameAs(hostWindow) // one tree for the workspace
    assertThat(setup.hostFileEditorManager.getAllComposites(file)).containsExactly(hostComposite)
    assertThat(setup.memberFileEditorManagers[0].getAllComposites(file)).containsExactly(memberComposite)
  }

  @Test
  fun `the suggested replacement of getComposite gives the composite of its own project`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val setup = fixture.get()
      val file = setup.createFile(setup.hostProject, "shared.txt")
      setup.hostFileEditorManager.open(EditorOpenRequest(file, EditorTabActivation.SELECT))
      setup.memberFileEditorManagers[0].open(EditorOpenRequest(file, EditorTabActivation.SELECT))
      setup.activate(setup.members[0])

      val hostComposite = checkNotNull(setup.hostFileEditorManager.getComposite(file))
      assertThat(projectOf(hostComposite)).isSameAs(setup.hostProject)
      assertThat(setup.hostFileEditorManager.getAllComposites(file).firstOrNull()).isSameAs(hostComposite)
      assertThat(setup.memberFileEditorManagers[0].getAllComposites(file).firstOrNull()).isSameAs(setup.memberFileEditorManagers[0].getComposite(file))
    }

  @Test
  fun `a background read of the selected editor gives the workspace selection with no warning`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val setup = fixture.get()
      val b = setup.createFile(setup.members[0], "b.txt")
      val a = setup.createFile(setup.hostProject, "a.txt")
      // the tab of the host opens last, so it is the selected tab of the workspace
      setup.memberFileEditorManagers[0].open(EditorOpenRequest(b, EditorTabActivation.SELECT))
      setup.hostFileEditorManager.open(EditorOpenRequest(a, EditorTabActivation.SELECT))
      setup.activate(setup.hostProject)
      waitUntil("The workspace selection must hold $a") { setup.workspaceFileEditorManager.selectedCompositeFlow.value?.file == a }
      val warnings = Collections.synchronizedList(mutableListOf<String>())
      val processor = object : LoggedErrorProcessor() {
        override fun processWarn(category: String, message: String, t: Throwable?): Boolean {
          warnings.add(message)
          return true
        }
      }

      val selected = LoggedErrorProcessor.executeWith(processor).use {
        withContext(Dispatchers.Default) { setup.hostFileEditorManager.selectedEditor }
      }

      assertThat(selected?.file).isEqualTo(a)
      assertThat(warnings.filter { it.contains("getCurrentWindow() on BGT") }).isEmpty()
    }

  @Test
  fun `a closed member leaves the other tabs alone`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val (a, _) = openOneFileInEachProject(setup)
    val workspaceManager = setup.workspaceFileEditorManager

    val memberComposites = setup.memberFileEditorManagers[0].windows.flatMap { it.allComposites }
    assertThat(memberComposites).isNotEmpty()
    setup.memberFileEditorManagers[0].closeBlocking(EditorCloseRequest.Composites(memberComposites, EditorClosePurpose.PROJECT_CLOSED, moveFocus = true))
    assertThat(setup.memberFileEditorManagers[0].openFiles).isEmpty()
    assertThat(setup.hostFileEditorManager.getComposite(a)).isNotNull()

    (setup.workspaceFileEditorManager as WorkspaceFileEditorManagerImpl).memberClosing(setup.members[0])
    setup.activate(setup.members[0])
    assertThat(workspaceManager.windows).containsExactly(*setup.hostFileEditorManager.windows) // one tree for the workspace
    assertThat(workspaceManager.currentWindow).isSameAs(setup.hostFileEditorManager.currentWindow) // one tree for the workspace

    setup.activate(setup.hostProject)
    assertThat(workspaceManager.windows).containsExactly(*setup.hostFileEditorManager.windows)
    assertThat(workspaceManager.currentWindow).isSameAs(setup.hostFileEditorManager.currentWindow)
    assertThat(ProjectFileEditorManager.getInstance(setup.hostProject).getAllComposites(a))
      .containsExactlyElementsOf(setup.hostFileEditorManager.windows.mapNotNull { it.getComposite(a) })
  }

  @Test
  fun `a closed member leaves the host tree alone`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val (a, _) = openOneFileInEachProject(setup)

    setup.closeMember(setup.members[0])

    assertThat(IdeFrameGuests.activeProjectOf(setup.hostProject)).isSameAs(setup.hostProject)
    assertThat(setup.hostFileEditorManager.getComposite(a)).isNotNull()
    assertThat(setup.workspaceFileEditorManager.windows).containsExactly(*setup.hostFileEditorManager.windows)
  }

  @Test
  fun `a closed member leaves the workspace order and keeps its saved records`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val a1 = setup.createFile(setup.hostProject, "a1.txt")
    val b1 = setup.createFile(setup.members[0], "b1.txt")
    val a2 = setup.createFile(setup.hostProject, "a2.txt")
    for ((manager, file) in listOf(setup.hostFileEditorManager to a1, setup.memberFileEditorManagers[0] to b1, setup.hostFileEditorManager to a2)) {
      manager.open(EditorOpenRequest(file, EditorTabActivation.SELECT))
    }
    val files = listOf(a1, b1, a2)
    val history = setup.workspace.service<WorkspaceEditorHistory>()
    // the history records a selection later
    waitUntil({ "The workspace order is ${history.entries().map { it.file.name }}" }) {
      history.entries().map { it.file }.filter { it in files } == files
    }
    val memberKey = setup.workspace.memberKey(setup.members[0])

    // a real workspace tells its members listeners after the close of a member, see `WorkspaceImpl.publishMembersChanged`
    setup.closeMember(setup.members[0])
    setup.workspace.messageBus.syncPublisher(WorkspaceMembersListener.TOPIC).memberRemoved(setup.members[0])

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
      setup.hostFileEditorManager.open(EditorOpenRequest(file, EditorTabActivation.SELECT))
      setup.memberFileEditorManagers[0].open(EditorOpenRequest(file, EditorTabActivation.SELECT))
      setup.activate(setup.hostProject)
      val hostComposite = checkNotNull(setup.hostFileEditorManager.getComposite(file))
      val memberComposite = checkNotNull(setup.memberFileEditorManagers[0].getComposite(file))
      val memberWindow = checkNotNull(setup.workspaceFileEditorManager.windowOf(memberComposite))

      val action = CloseEditorAction()
      val context = SimpleDataContext.builder()
        .add(CommonDataKeys.PROJECT, setup.hostProject)
        .add(EditorWindow.DATA_KEY, memberWindow)
        .add(CommonDataKeys.VIRTUAL_FILE, file)
        .build()
      action.actionPerformed(TestActionEvent.createTestEvent(action, context))

      assertThat(memberWindow.allComposites).doesNotContain(memberComposite)
      assertThat(setup.workspaceFileEditorManager.windowOf(hostComposite)?.allComposites).contains(hostComposite)
    }

  @Test
  fun `a switcher row closes the tab of its composite`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val file = setup.createFile(setup.hostProject, "shared.txt")
    setup.hostFileEditorManager.open(EditorOpenRequest(file, EditorTabActivation.SELECT))
    setup.memberFileEditorManagers[0].open(EditorOpenRequest(file, EditorTabActivation.SELECT))
    setup.activate(setup.hostProject)
    val hostComposite = checkNotNull(setup.hostFileEditorManager.getComposite(file))
    val memberComposite = checkNotNull(setup.memberFileEditorManagers[0].getComposite(file))
    val memberWindow = checkNotNull(setup.workspaceFileEditorManager.windowOf(memberComposite))

    val closed = Switcher.SwitcherPanel.closeVirtualFileForTest(setup.members[0], file, memberWindow, memberComposite)

    assertThat(closed).isTrue()
    assertThat(memberWindow.allComposites).doesNotContain(memberComposite)
    assertThat(setup.workspaceFileEditorManager.windowOf(hostComposite)?.allComposites).contains(hostComposite)
  }

  @Test
  fun `a switcher row with no tab keeps the tab of the other project`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      val setup = fixture.get()
      val file = setup.createFile(setup.hostProject, "shared.txt")
      setup.hostFileEditorManager.open(EditorOpenRequest(file, EditorTabActivation.SELECT))
      setup.memberFileEditorManagers[0].open(EditorOpenRequest(file, EditorTabActivation.SELECT))
      setup.activate(setup.members[0])
      val memberComposite = checkNotNull(setup.memberFileEditorManagers[0].getComposite(file))
      val memberWindow = checkNotNull(setup.workspaceFileEditorManager.windowOf(memberComposite))

      Switcher.SwitcherPanel.closeVirtualFileForTest(setup.hostProject, file, window = null)

      assertThat(memberWindow.allComposites).contains(memberComposite)
    }

  @Test
  fun `a switcher row opens the tab of its own project`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val file = setup.createFile(setup.hostProject, "shared.txt")
    val other = setup.createFile(setup.hostProject, "other.txt")
    for (manager in listOf(setup.hostFileEditorManager, setup.memberFileEditorManagers[0])) {
      manager.open(EditorOpenRequest(file, EditorTabActivation.SELECT))
      manager.open(EditorOpenRequest(other, EditorTabActivation.SELECT))
    }
    val hostComposite = setup.hostFileEditorManager.getAllComposites(file).single()
    val memberComposite = setup.memberFileEditorManagers[0].getAllComposites(file).single()
    val hostWindow = checkNotNull(setup.workspaceFileEditorManager.windowOf(hostComposite))
    val memberWindow = checkNotNull(setup.workspaceFileEditorManager.windowOf(memberComposite))
    val hostTabs = hostWindow.allComposites
    val memberTabs = memberWindow.allComposites
    setup.activate(setup.hostProject)

    val memberRow = SwitcherVirtualFile(setup.members[0], file, memberWindow, memberComposite)
    Switcher.SwitcherPanel.openVirtualFileForTest(setup.hostProject, memberRow)

    assertThat(memberWindow.selectedComposite).isSameAs(memberComposite)
    assertThat(memberWindow.allComposites).containsExactlyElementsOf(memberTabs)
    assertThat(hostWindow.selectedComposite).isNotSameAs(hostComposite)

    val hostRow = SwitcherVirtualFile(setup.hostProject, file, hostWindow, hostComposite)
    Switcher.SwitcherPanel.openVirtualFileForTest(setup.members[0], hostRow)

    assertThat(hostWindow.selectedComposite).isSameAs(hostComposite)
    assertThat(hostWindow.allComposites).containsExactlyElementsOf(hostTabs)
  }

  private suspend fun openOneFileInEachProject(setup: ProjectWorkspaceFixture): kotlin.Pair<VirtualFile, VirtualFile> {
    val a = setup.createFile(setup.hostProject, "a.txt")
    val b = setup.createFile(setup.members[0], "b.txt")
    setup.hostFileEditorManager.open(EditorOpenRequest(a, EditorTabActivation.SELECT))
    setup.memberFileEditorManagers[0].open(EditorOpenRequest(b, EditorTabActivation.SELECT))
    return a to b
  }

  /** [manager] answers for the windows of the workspace, and a lookup by file keeps the project of [manager]. */
  private fun assertWorkspaceTree(setup: ProjectWorkspaceFixture, manager: FileEditorManagerImpl, otherFile: VirtualFile) {
    assertThat(manager.windows).containsExactly(*setup.workspaceFileEditorManager.windows)
    val projects = manager.windows.flatMap { it.allComposites }.map { projectOf(it) }
    assertThat(projects).containsExactlyInAnyOrder(setup.hostProject, setup.members[0]) // one tree for the workspace
    assertThat(manager.getComposite(otherFile)).isNull()
    assertThat(manager.getAllComposites(otherFile)).isEmpty()
  }

  /** `EditorComposite.project` is `internal`, so the test reads the project of the text editor of the composite. */
  private fun projectOf(composite: EditorComposite?): Project? {
    return composite?.allEditors?.filterIsInstance<TextEditor>()?.firstOrNull()?.editor?.project
  }
}
