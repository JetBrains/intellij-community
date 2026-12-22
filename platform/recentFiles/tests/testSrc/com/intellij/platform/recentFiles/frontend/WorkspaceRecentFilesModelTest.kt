// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")

package com.intellij.platform.recentFiles.frontend

import com.intellij.icons.AllIcons
import com.intellij.ide.ui.UISettings
import com.intellij.ide.vfs.rpcId
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.history.PlaceInfo
import com.intellij.openapi.fileEditor.history.RecentPlacesListener
import com.intellij.openapi.fileEditor.history.WorkspaceDocumentHistory
import com.intellij.openapi.fileEditor.history.WorkspaceEditorHistory
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.workspace.WorkspaceMembersListener
import com.intellij.openapi.workspace.workspace
import com.intellij.platform.project.ProjectId
import com.intellij.platform.project.projectId
import com.intellij.platform.recentFiles.frontend.model.FrontendRecentFilesModel
import com.intellij.platform.recentFiles.frontend.model.FrontendRecentFilesMutableState
import com.intellij.platform.recentFiles.frontend.model.WorkspaceRecentFiles
import com.intellij.platform.recentFiles.frontend.model.synchronizeRecentFiles
import com.intellij.platform.recentFiles.shared.FileChangeKind
import com.intellij.platform.recentFiles.shared.FileSwitcherApi
import com.intellij.platform.recentFiles.shared.LocalRecentFilesEvent
import com.intellij.platform.recentFiles.shared.RecentFileEventsModel
import com.intellij.platform.recentFiles.shared.RecentFileKind
import com.intellij.platform.recentFiles.shared.RecentFileKind.RECENTLY_EDITED
import com.intellij.platform.recentFiles.shared.RecentFileKind.RECENTLY_OPENED
import com.intellij.platform.recentFiles.shared.RecentFileKind.RECENTLY_OPENED_UNPINNED
import com.intellij.platform.recentFiles.shared.RecentFilesBackendRequest
import com.intellij.platform.recentFiles.shared.RecentFilesEvent
import com.intellij.platform.recentFiles.shared.SwitcherRpcDto
import com.intellij.platform.recentFiles.shared.createRecentFileViewModel
import com.intellij.platform.recentFiles.shared.getFilesToShow
import com.intellij.platform.recentFiles.shared.toRpcModel
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.projectWorkspaceFixture
import fleet.rpc.client.RpcClientDisconnectedException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.JSplitPane
import javax.swing.SwingConstants
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
internal class WorkspaceRecentFilesModelTest {
  private val fixture = projectWorkspaceFixture("app", "lib")
  private val otherProject = projectFixture()

  @Test
  fun `the popup follows editor selection across projects and ignores frame focus`(): Unit = timeoutRunBlocking {
    val setup = fixture.get()
    val history = setup.workspace.service<WorkspaceEditorHistory>()
    setup.workspace.messageBus.connect(this).subscribe(FileEditorManagerListener.WORKSPACE_FILE_EDITOR_MANAGER, RecentlySelectedEditorListener())
    val model = FrontendRecentFilesModel.getInstanceAsync(setup.members[0])
    assertSame(model, FrontendRecentFilesModel.getInstance(setup.members[1]))
    val one = setup.createFile(setup.members[0], "one.txt")
    val two = setup.createFile(setup.members[1], "two.txt")
    val three = setup.createFile(setup.members[0], "three.txt")
    withContext(Dispatchers.EDT) {
      setup.memberFileEditorManagers[0].open(EditorOpenRequest(one, EditorTabActivation.SELECT))
      setup.memberFileEditorManagers[1].open(EditorOpenRequest(two, EditorTabActivation.SELECT))
      setup.memberFileEditorManagers[0].open(EditorOpenRequest(three, EditorTabActivation.SELECT))
      waitUntil("The workspace records all three files") { history.entries().map { it.file } == listOf(one, two, three) }
      for (project in setup.workspace.projects) {
        setup.activate(project)
        val rows = FrontendRecentFilesModel.getInstance(project).getRecentFiles(RECENTLY_OPENED)
        assertEquals(listOf(three, two, one), rows.map { it.virtualFile })
        assertEquals(two, rows[initialFileIndex(rows.first(), rows.size)].virtualFile)
      }

      setup.memberFileEditorManagers[1].open(EditorOpenRequest(two, EditorTabActivation.SELECT))
      waitUntil("The workspace records the second selection") { history.entries().lastOrNull()?.file == two }
      val rows = FrontendRecentFilesModel.getInstance(setup.members[0]).getRecentFiles(RECENTLY_OPENED)
      assertEquals(listOf(two, three, one), rows.map { it.virtualFile })
      assertEquals(three, rows[initialFileIndex(rows.first(), rows.size)].virtualFile)
      assertEquals(0, initialFileIndex(rows.first(), 1))
    }
  }

  @Test
  fun `the last eligible owner opens and closes a shared file`(): Unit = timeoutRunBlocking {
    val setup = fixture.get()
    val file = setup.createFile(setup.members[0], "shared.txt")
    val model = FrontendRecentFilesModel.getInstanceAsync(setup.members[0])
    setup.workspace.messageBus.connect(this).subscribe(FileEditorManagerListener.WORKSPACE_FILE_EDITOR_MANAGER, RecentlySelectedEditorListener())
    val history = setup.workspace.service<WorkspaceEditorHistory>()
    withContext(Dispatchers.EDT) {
      setup.memberFileEditorManagers[0].open(EditorOpenRequest(file, EditorTabActivation.SELECT))
      setup.memberFileEditorManagers[1].open(EditorOpenRequest(file, EditorTabActivation.SELECT))
      waitUntil("The member selected the shared file last") { history.entries().lastOrNull()?.project === setup.members[1] }
      val row = model.getRecentFiles(RECENTLY_OPENED).single()
      assertSame(setup.members[1], row.project)
      assertSame(setup.members[1], model.getRecentFiles(RECENTLY_OPENED_UNPINNED).first().project)
      closeEditorForFile(row)
      assertEquals(1, setup.memberFileEditorManagers[0].getAllComposites(file).size)
      assertEquals(0, setup.memberFileEditorManagers[1].getAllComposites(file).size)
      model.hideFiles(RECENTLY_OPENED, listOf(row))
      assertSame(setup.members[0], model.getRecentFiles(RECENTLY_OPENED).single().project)

      openEditorForFiles(listOf(row), FileEditorManagerImpl.OpenMode.DEFAULT)
      waitUntil("The file opens in its own project") { setup.workspaceFileEditorManager.selectedComposite?.project === setup.members[1] }
      assertEquals(1, setup.memberFileEditorManagers[0].getAllComposites(file).size)
      assertEquals(1, setup.memberFileEditorManagers[1].getAllComposites(file).size)
    }
  }

  @Test
  fun `the quick popup keeps each window only with visible tabs`(): Unit = timeoutRunBlocking {
    val setup = fixture.get()
    val file = setup.createFile(setup.members[1], "split.txt")
    val model = FrontendRecentFilesModel.getInstanceAsync(setup.members[1])
    setup.workspace.messageBus.connect(this).subscribe(FileEditorManagerListener.WORKSPACE_FILE_EDITOR_MANAGER, RecentlySelectedEditorListener())
    withContext(Dispatchers.EDT) {
      setup.memberFileEditorManagers[1].open(EditorOpenRequest(file, EditorTabActivation.SELECT))
      val first = checkNotNull(setup.workspaceFileEditorManager.currentWindow)
      val second = checkNotNull(first.split(JSplitPane.HORIZONTAL_SPLIT, true, file, false))
      val settings = UISettings.getInstance()
      val placement = settings.editorTabPlacement
      try {
        settings.editorTabPlacement = SwingConstants.TOP
        val rows = model.getRecentFiles(RECENTLY_OPENED_UNPINNED)
        assertEquals(setOf(first, second), rows.map { it.editorWindow }.toSet())
        assertEquals(listOf(setup.members[1], setup.members[1]), rows.map { it.project })
        assertEquals(setup.workspaceFileEditorManager.getTabSelectionHistory().map { it.first }, rows.map { it.editorWindow })
        val active = checkNotNull(setup.workspaceFileEditorManager.currentWindow)
        assertEquals(1, initialFileIndex(rows.single { it.editorWindow === active }, rows.size))
        assertEquals(0, initialFileIndex(rows.single { it.editorWindow !== active }, rows.size))
        assertEquals(emptyList<VirtualFile>(), collectFilesFromFrontendEditorSelectionHistory(setup.members[0]))
        assertEquals(listOf(file, file), collectFilesFromFrontendEditorSelectionHistory(setup.members[1]))
        settings.editorTabPlacement = UISettings.TABS_NONE
        assertEquals(null, model.getRecentFiles(RECENTLY_OPENED_UNPINNED).single().editorWindow)
      }
      finally {
        settings.editorTabPlacement = placement
      }
    }
  }

  @Test
  fun `with a tab limit of one the quick popup shows and hides the opened files`(): Unit = timeoutRunBlocking {
    val setup = fixture.get()
    val one = setup.createFile(setup.members[0], "one.txt")
    val two = setup.createFile(setup.members[1], "two.txt")
    val history = setup.workspace.service<WorkspaceEditorHistory>()
    val model = FrontendRecentFilesModel.getInstanceAsync(setup.members[0])
    withContext(Dispatchers.EDT) {
      val settings = UISettings.getInstance()
      val limit = settings.editorTabLimit
      val placement = settings.editorTabPlacement
      try {
        settings.editorTabPlacement = SwingConstants.TOP
        settings.editorTabLimit = 1
        setup.memberFileEditorManagers[0].open(EditorOpenRequest(one, EditorTabActivation.SELECT))
        setup.memberFileEditorManagers[1].open(EditorOpenRequest(two, EditorTabActivation.SELECT))
        checkNotNull(checkNotNull(setup.workspaceFileEditorManager.currentWindow).split(JSplitPane.HORIZONTAL_SPLIT, true, two, false))
        waitUntil("The workspace records both files") { history.entries().map { it.file } == listOf(one, two) }
        assertTrue(setup.memberFileEditorManagers[0].getAllComposites(one).isEmpty())
        assertEquals(listOf(two, two), setup.workspaceFileEditorManager.getTabSelectionHistory().map { it.second.file })

        val rows = model.getRecentFiles(RECENTLY_OPENED_UNPINNED)
        assertEquals(listOf(two, one), rows.map { it.virtualFile })
        model.hideFiles(RECENTLY_OPENED_UNPINNED, listOf(rows.last()))
        assertEquals(listOf(two), model.getRecentFiles(RECENTLY_OPENED).map { it.virtualFile })
      }
      finally {
        settings.editorTabLimit = limit
        settings.editorTabPlacement = placement
      }
    }
  }

  @Test
  fun `a hidden edited file comes back only after its next change`(): Unit = timeoutRunBlocking {
    val setup = fixture.get()
    val a = setup.members[0]
    val one = setup.createFile(a, "one.txt")
    val two = setup.createFile(a, "two.txt")
    val model = FrontendRecentFilesModel.getInstanceAsync(a)
    val places = a.messageBus.syncPublisher(RecentPlacesListener.TOPIC)
    fun place(file: VirtualFile) = PlaceInfo(file, FileEditorState.INSTANCE, "text-editor", null, false, null, System.currentTimeMillis(), a)
    withContext(Dispatchers.EDT) {
      fun rows() = model.getRecentFiles(RECENTLY_EDITED).map { it.virtualFile }
      model.applyFrontendChanges(RECENTLY_EDITED, listOf(one), FileChangeKind.ADDED, a)
      model.applyFrontendChanges(RECENTLY_EDITED, listOf(two), FileChangeKind.ADDED, a)
      assertEquals(listOf(two, one), rows())
      model.hideFiles(RECENTLY_EDITED, model.getRecentFiles(RECENTLY_EDITED).take(1))
      assertEquals(listOf(one), rows())
      // the removal of the model must come before the change, so that the removal cannot hide the file again
      RecentFileEventsModel.getInstance(a).getRecentFiles(RECENTLY_EDITED).first { it is LocalRecentFilesEvent.ItemsRemoved && two in it.batch }

      places.recentPlaceAdded(place(two), false, null)
      assertEquals(listOf(one), rows())
      places.recentPlaceAdded(place(two), true, null)
      waitUntil("The change shows the hidden file again") { rows() == listOf(two, one) }
    }

    val state = FrontendRecentFilesMutableState(a)
    state.remove(RECENTLY_EDITED, listOf(two))
    val presentation = readAction { createRecentFileViewModel(two, a) }.toRpcModel()
    state.applyEvent(RECENTLY_EDITED, RecentFilesEvent.ItemsAdded(listOf(presentation)))
    assertTrue(state.isHidden(RECENTLY_EDITED, two))
  }

  @Test
  fun `a reset keeps the files that the frontend added`(): Unit = timeoutRunBlocking {
    val setup = fixture.get()
    val b = setup.members[1]
    val local = setup.createFile(b, "local.txt")
    val server = setup.createFile(b, "server.txt")
    val removed = setup.createFile(b, "removed.txt")
    val history = setup.workspace.service<WorkspaceEditorHistory>()
    val state = FrontendRecentFilesMutableState(b)
    val presentations = readAction { listOf(local, server, removed).map { createRecentFileViewModel(it, b).toRpcModel() } }
    withContext(Dispatchers.EDT) {
      fun rows() = WorkspaceRecentFiles(setup.workspace, mapOf(b to state)).rows(RECENTLY_OPENED).map { it.virtualFile }
      state.add(RECENTLY_OPENED, listOf(local, removed))
      state.applyEvent(RECENTLY_OPENED, RecentFilesEvent.ItemsAdded(presentations))
      state.applyEvent(RECENTLY_OPENED, RecentFilesEvent.ItemsRemoved(listOf(removed.rpcId())))
      state.applyEvent(RECENTLY_OPENED, RecentFilesEvent.AllItemsRemoved())
      state.applyEvent(RECENTLY_OPENED, RecentFilesEvent.ItemsAdded(emptyList()))
      assertEquals(listOf(local), rows())

      history.moveToTop(b, removed)
      history.moveToTop(b, server)
      history.moveToTop(b, local)
      assertEquals(listOf(local), rows())
    }
  }

  @Test
  fun `the newest event goes on top whatever made it and an echo keeps the order`(): Unit = timeoutRunBlocking {
    val setup = fixture.get()
    val a = setup.members[0]
    val b = setup.members[1]
    val tab = setup.createFile(a, "tab.txt")
    val light = LightVirtualFile("light.txt", "text")
    val session = setup.createFile(b, "session.txt")
    val history = setup.workspace.service<WorkspaceEditorHistory>()
    val newestOrder = AtomicInteger()
    val states = setup.workspace.projects.associateWith { FrontendRecentFilesMutableState(it, newestOrder) }
    val tabPresentation = readAction { createRecentFileViewModel(tab, a) }.toRpcModel()
    val sessionPresentation = readAction { createRecentFileViewModel(session, b) }.toRpcModel()
    withContext(Dispatchers.EDT) {
      fun rows() = WorkspaceRecentFiles(setup.workspace, states).rows(RECENTLY_OPENED).map { it.virtualFile }
      history.moveToTop(a, tab)
      states.getValue(a).add(RECENTLY_OPENED, listOf(tab), awaitsEcho = true)
      states.getValue(b).add(RECENTLY_OPENED, listOf(light), awaitsEcho = true)
      assertEquals(listOf(light, tab), rows())

      states.getValue(a).applyEvent(RECENTLY_OPENED, RecentFilesEvent.ItemsAdded(listOf(tabPresentation)))
      assertEquals(listOf(light, tab), rows())
      states.getValue(b).applyEvent(RECENTLY_OPENED, RecentFilesEvent.ItemsAdded(listOf(sessionPresentation)))
      assertEquals(listOf(session, light, tab), rows())
      states.getValue(a).applyEvent(RECENTLY_OPENED, RecentFilesEvent.ItemsAdded(listOf(tabPresentation)))
      assertEquals(listOf(tab, session, light), rows())
    }
  }

  @Test
  fun `a later event of the model puts its file above every known order`(): Unit = timeoutRunBlocking {
    val setup = fixture.get()
    val a = setup.members[0]
    val b = setup.members[1]
    val a0 = setup.createFile(a, "a0.txt")
    val b1 = setup.createFile(b, "b1.txt")
    val a2 = setup.createFile(a, "a2.txt")
    val b3 = setup.createFile(b, "b3.txt")
    val newestOrder = AtomicInteger()
    val states = setup.workspace.projects.associateWith { FrontendRecentFilesMutableState(it, newestOrder) }
    suspend fun presentation(file: VirtualFile, project: Project, order: Int? = null): SwitcherRpcDto =
      readAction { createRecentFileViewModel(file, project, order) }.toRpcModel()
    val replyOfA = listOf(presentation(a2, a, 2), presentation(a0, a, 0))
    val replyOfB = listOf(presentation(b1, b, 1))
    val added = listOf(presentation(b3, b))
    val onTop = listOf(presentation(a0, a))
    val refreshed = listOf(presentation(b1, b))
    withContext(Dispatchers.EDT) {
      fun rows() = WorkspaceRecentFiles(setup.workspace, states).rows(RECENTLY_EDITED).map { it.virtualFile }
      for ((project, reply) in listOf(a to replyOfA, b to replyOfB)) {
        states.getValue(project).applyEvent(RECENTLY_EDITED, RecentFilesEvent.AllItemsRemoved())
        states.getValue(project).applyEvent(RECENTLY_EDITED, RecentFilesEvent.ItemsAdded(reply))
      }
      assertEquals(listOf(a2, b1, a0), rows())

      states.getValue(b).applyEvent(RECENTLY_EDITED, RecentFilesEvent.ItemsAdded(added))
      assertEquals(listOf(b3, a2, b1, a0), rows())
      states.getValue(a).applyEvent(RECENTLY_EDITED, RecentFilesEvent.ItemsUpdated(onTop, true))
      assertEquals(listOf(a0, b3, a2, b1), rows())
      states.getValue(b).applyEvent(RECENTLY_EDITED, RecentFilesEvent.ItemsUpdated(refreshed, false))
      assertEquals(listOf(a0, b3, a2, b1), rows())
    }
  }

  @Test
  fun `a cold client receives the workspace order before a metadata refresh and a project reset`(): Unit = timeoutRunBlocking {
    val setup = fixture.get()
    val a = setup.members[0]
    val b = setup.members[1]
    val one = setup.createFile(a, "one.txt")
    val two = setup.createFile(b, "two.txt")
    val three = setup.createFile(a, "three.txt")
    val history = setup.workspace.service<WorkspaceEditorHistory>()
    history.moveToTop(a, one)
    history.moveToTop(b, two)
    history.moveToTop(a, three)
    val states = setup.workspace.projects.associateWith { FrontendRecentFilesMutableState(it) }
    val replies = states.keys.associateWith { project ->
      val source = RecentFileEventsModel.getInstance(project)
      source.emitRecentFiles(createFilesSearchRequestRequest(RECENTLY_OPENED, project))
      val events = source.getRecentFiles(RECENTLY_OPENED).first { event ->
        event is LocalRecentFilesEvent.ItemsAdded && event.batch.any { it.virtualFile == if (project === a) three else two }
      }
      events.toRpcModel() as RecentFilesEvent.ItemsAdded
    }
    history.removeAll(a)
    history.removeAll(b)
    withContext(Dispatchers.EDT) {
      fun rows() = WorkspaceRecentFiles(setup.workspace, states).rows(RECENTLY_OPENED)
      for (project in listOf(b, a)) states.getValue(project).applyEvent(RECENTLY_OPENED, replies.getValue(project))
      assertEquals(listOf(three, two, one), rows().map { it.virtualFile })
      val old = replies.getValue(a).batch.last() as SwitcherRpcDto.File
      states.getValue(a).applyEvent(RECENTLY_OPENED, RecentFilesEvent.ItemsUpdated(listOf(old.copy(mainText = "new")), true))
      assertEquals(listOf(three, two, one), rows().map { it.virtualFile })
      assertEquals("new", rows().last().mainText)
      history.moveToTop(a, three)
      history.moveToTop(b, two)
      history.moveToTop(a, one)
      assertEquals(listOf(three, two, one), rows().map { it.virtualFile })
      states.getValue(b).applyEvent(RECENTLY_OPENED, RecentFilesEvent.AllItemsRemoved())
      assertEquals(listOf(three, one), rows().map { it.virtualFile })
      states.getValue(a).applyEvent(RECENTLY_OPENED, RecentFilesEvent.ItemsRemoved(listOf(one.rpcId())))
      assertEquals(listOf(three), rows().map { it.virtualFile })
    }
  }

  @Test
  fun `each connection subscribes before the fetch and stops before the next connection`(): Unit = timeoutRunBlocking {
    val setup = fixture.get()
    val project = setup.members[1]
    val state = FrontendRecentFilesMutableState(project)
    val local = Connection(project)
    val disconnected = Connection(project, disconnect = true)
    val remote = Connection(project)
    val connections = listOf(local, disconnected, remote).iterator()
    val job = launch {
      synchronizeRecentFiles(project, state, resolve = {
        val api = connections.next()
        if (api !== local) assertEquals(emptySet<RecentFileKind>(), local.subscribed)
        if (api === remote) assertEquals(emptySet<RecentFileKind>(), disconnected.subscribed)
        api
      }, awaitBackend = { local.fetched.await() })
    }
    try {
      remote.fetched.await()
      assertEquals(RecentFileKind.entries.toSet(), remote.subscribed)
    }
    finally {
      job.cancelAndJoin()
    }
    assertEquals(emptySet<RecentFileKind>(), remote.subscribed)
  }

  private class Connection(private val project: Project, private val disconnect: Boolean = false) : FileSwitcherApi {
    val subscribed = ConcurrentHashMap.newKeySet<RecentFileKind>()
    val fetched = CompletableDeferred<Unit>()
    private val requests = ConcurrentHashMap.newKeySet<RecentFileKind>()

    override suspend fun getRecentFileEvents(fileKind: RecentFileKind, projectId: ProjectId): Flow<RecentFilesEvent> = flow {
      assertEquals(project.projectId(), projectId)
      assertTrue(subscribed.add(fileKind))
      try {
        awaitCancellation()
      }
      finally {
        subscribed.remove(fileKind)
      }
    }

    override suspend fun updateRecentFilesBackendState(request: RecentFilesBackendRequest): Boolean {
      assertEquals(project.projectId(), request.projectId)
      assertEquals(RecentFileKind.entries.toSet(), subscribed)
      if (disconnect) throw RpcClientDisconnectedException("test", null)
      assertTrue(requests.add((request as RecentFilesBackendRequest.FetchFiles).filesKind))
      if (requests.size == RecentFileKind.entries.size) fetched.complete(Unit)
      return true
    }
  }

  @Test
  @RegistryKey(key = "switcher.typing.debounce.interval.ms", value = "20")
  fun `typing belongs to its workspace and a later selection keeps the edit order`(): Unit = timeoutRunBlocking {
    val setup = fixture.get()
    val a = setup.members[0]
    val b = setup.members[1]
    val one = setup.createFile(a, "one.txt")
    val two = setup.createFile(b, "two.txt")
    val other = otherProject.get()
    val elsewhere = LightVirtualFile("elsewhere.txt", "text")
    val model = FrontendRecentFilesModel.getInstance(a)
    val otherModel = FrontendRecentFilesModel.getInstance(other)
    val listeners = listOf(RecentFilesEditorTypingListener(setup.workspace), RecentFilesEditorTypingListener(other.workspace))
    fun type(project: Project, file: VirtualFile) {
      val data = SimpleDataContext.builder()
        .add(CommonDataKeys.WORKSPACE, project.workspace)
        .add(CommonDataKeys.PROJECT, project)
        .add(CommonDataKeys.VIRTUAL_FILE, file)
        .build()
      listeners.forEach { it.afterEditorTyping('x', data) }
    }
    withContext(Dispatchers.EDT) {
      type(a, one)
      type(other, elsewhere)
      waitUntil("Both workspaces receive the edit") {
        model.getRecentFiles(RECENTLY_EDITED).isNotEmpty() && otherModel.getRecentFiles(RECENTLY_EDITED).isNotEmpty()
      }
      type(b, two)
      waitUntil("The second project receives its edit") { model.getRecentFiles(RECENTLY_EDITED).size == 2 }
      val documents = setup.workspace.service<WorkspaceDocumentHistory>()
      documents.loadState(WorkspaceDocumentHistory.State(listOf(one.path, two.path)))
      setup.workspace.service<WorkspaceEditorHistory>().moveToTop(a, two)
      setup.memberFileEditorManagers[0].open(EditorOpenRequest(one, EditorTabActivation.SELECT))
      val rows = model.getRecentFiles(RECENTLY_EDITED)
      assertEquals(listOf(two, one), rows.map { it.virtualFile })
      assertSame(b, rows.first().project)
      assertEquals(listOf(elsewhere), otherModel.getRecentFiles(RECENTLY_EDITED).map { it.virtualFile })
    }
  }

  @Test
  fun `a member that rejoins gets a fresh subscription`(): Unit = timeoutRunBlocking {
    val setup = fixture.get()
    val a = setup.members[0]
    val b = setup.members[1]
    val one = LightVirtualFile("one.txt", "test")
    val two = LightVirtualFile("two.txt", "test")
    val three = LightVirtualFile("three.txt", "test")
    val model = FrontendRecentFilesModel.getInstance(a)
    val changes = setup.workspace.messageBus.syncPublisher(WorkspaceMembersListener.TOPIC)
    withContext(Dispatchers.EDT) {
      fun rows() = model.getRecentFiles(RECENTLY_OPENED).map { it.virtualFile }
      model.applyFrontendChanges(RECENTLY_OPENED, listOf(one), FileChangeKind.ADDED, a)
      model.applyFrontendChanges(RECENTLY_OPENED, listOf(two), FileChangeKind.ADDED, b)
      assertEquals(setOf(one, two), rows().toSet())
      changes.memberRemoved(b)
      waitUntil("Only the first project remains") { rows() == listOf(one) }
      model.applyFrontendChanges(RECENTLY_OPENED, listOf(two), FileChangeKind.ADDED, b)
      assertEquals(listOf(one), rows())
      changes.memberAdded(b)
      waitUntil("The second project can add files again") {
        model.applyFrontendChanges(RECENTLY_OPENED, listOf(three), FileChangeKind.ADDED, b)
        three in rows()
      }
      assertEquals(setOf(one, three), rows().toSet())
    }
  }

  @Test
  fun `one open tab uses the most recent thirty files across both projects`(): Unit = timeoutRunBlocking {
    val setup = fixture.get()
    val history = setup.workspace.service<WorkspaceEditorHistory>()
    val model = FrontendRecentFilesModel.getInstanceAsync(setup.members[0])
    val active = setup.createFile(setup.members[1], "active.txt")
    val older = List(35) { LightVirtualFile("file$it.txt", "text") }
    withContext(Dispatchers.EDT) {
      for ((index, file) in older.withIndex()) {
        history.moveToTop(if (index % 2 == 0) setup.members[0] else setup.members[1], file)
      }
      setup.memberFileEditorManagers[1].open(EditorOpenRequest(active, EditorTabActivation.SELECT))
      waitUntil("The editor history includes the active tab") { history.entries().lastOrNull()?.file == active }
      val rows = model.getRecentFiles(RECENTLY_OPENED_UNPINNED)
      assertEquals(listOf(active) + older.asReversed().take(29), rows.map { it.virtualFile })
      assertSame(setup.workspaceFileEditorManager.currentWindow, rows.first().editorWindow)
    }
  }

  @Test
  fun `a hidden file gives its place within the limit to the next recent file`(): Unit = timeoutRunBlocking {
    val setup = fixture.get()
    val a = setup.members[0]
    val b = setup.members[1]
    val one = setup.createFile(a, "one.txt")
    val two = setup.createFile(b, "two.txt")
    val three = setup.createFile(a, "three.txt")
    val history = setup.workspace.service<WorkspaceEditorHistory>()
    val model = FrontendRecentFilesModel.getInstanceAsync(a)
    withContext(Dispatchers.EDT) {
      val settings = UISettings.getInstance()
      val limit = settings.recentFilesLimit
      try {
        settings.recentFilesLimit = 1
        for ((project, file) in listOf(a to one, b to two, a to three)) {
          model.applyFrontendChanges(RECENTLY_OPENED, listOf(file), FileChangeKind.ADDED, project)
          history.moveToTop(project, file)
        }
        val rows = model.getRecentFiles(RECENTLY_OPENED)
        assertEquals(listOf(three, two), rows.map { it.virtualFile })
        model.hideFiles(RECENTLY_OPENED, listOf(rows.first()))
        assertEquals(listOf(two, one), model.getRecentFiles(RECENTLY_OPENED).map { it.virtualFile })
      }
      finally {
        settings.recentFilesLimit = limit
      }
    }
  }

  @Test
  @RegistryKey(key = "editor.navigation.history.stack.size", value = "100")
  fun `a limit of recent files above the history stack size keeps the presentation of every row`(): Unit = timeoutRunBlocking {
    val setup = fixture.get()
    val a = setup.members[0]
    val count = 120
    val files = List(count) { setup.createFile(a, "file$it.txt") }
    val history = setup.workspace.service<WorkspaceEditorHistory>()
    val state = FrontendRecentFilesMutableState(a)
    // as the reply to `FetchFiles`: the newest file first, each with its position in the workspace history
    val reply = readAction { files.withIndex().reversed().map { (index, file) -> createRecentFileViewModel(file, a, index).toRpcModel() } }
    withContext(Dispatchers.EDT) {
      val settings = UISettings.getInstance()
      val limit = settings.recentFilesLimit
      try {
        settings.recentFilesLimit = count
        files.forEach { history.moveToTop(a, it) }
        state.applyEvent(RECENTLY_OPENED, RecentFilesEvent.AllItemsRemoved())
        state.applyEvent(RECENTLY_OPENED, RecentFilesEvent.ItemsAdded(reply))
        val rows = WorkspaceRecentFiles(setup.workspace, mapOf(a to state)).rows(RECENTLY_OPENED)
        assertEquals(files.asReversed(), rows.map { it.virtualFile })
        // a row with no presentation of the model shows this icon
        assertTrue(rows.none { it.icon === AllIcons.FileTypes.Unknown })
      }
      finally {
        settings.recentFilesLimit = limit
      }
    }
  }

  @Test
  fun `restored paths use the last editor or the only project with a presentation`(): Unit = timeoutRunBlocking {
    val setup = fixture.get()
    val a = setup.members[0]
    val b = setup.members[1]
    val shared = setup.createFile(a, "shared.txt")
    val older = setup.createFile(a, "older.txt")
    val history = setup.workspace.service<WorkspaceEditorHistory>()
    val documents = setup.workspace.service<WorkspaceDocumentHistory>()
    val states = setup.workspace.projects.associateWith { FrontendRecentFilesMutableState(it) }
    val presentation = readAction { createRecentFileViewModel(older, a) }.toRpcModel()
    withContext(Dispatchers.EDT) {
      history.moveToTop(a, shared)
      history.moveToTop(b, shared)
      documents.loadState(WorkspaceDocumentHistory.State(listOf(older.path, shared.path)))
      states.getValue(a).applyEvent(RECENTLY_EDITED, RecentFilesEvent.AllItemsRemoved())
      states.getValue(a).applyEvent(RECENTLY_EDITED, RecentFilesEvent.ItemsAdded(listOf(presentation)))
      val rows = WorkspaceRecentFiles(setup.workspace, states).rows(RECENTLY_EDITED)
      assertEquals(listOf(shared, older), rows.map { it.virtualFile })
      assertEquals(listOf(b, a), rows.map { it.project })
      assertEquals(listOf(shared), getFilesToShow(b, RECENTLY_EDITED, emptyList()).map { it.file })
      assertTrue(getFilesToShow(a, RECENTLY_EDITED, emptyList()).none { it.file == shared })
    }
  }
}
