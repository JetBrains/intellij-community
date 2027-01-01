// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.history.EditorHistoryManager
import com.intellij.openapi.fileEditor.history.HistoryEntry
import com.intellij.openapi.fileEditor.history.PROVIDER_ELEMENT
import com.intellij.openapi.fileEditor.history.STATE_ELEMENT
import com.intellij.openapi.fileEditor.history.WorkspaceEditorHistory
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.EditorCloseRequest
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.impl.WorkspaceFileEditorManagerImpl
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.workspace.workspace
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.fileEditor.parseFileEntry
import com.intellij.platform.fileEditor.writeWindow
import com.intellij.platform.ide.ideFingerprint
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.ProjectWorkspaceFixture
import com.intellij.testFramework.junit5.fixture.projectWorkspaceFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.yield
import org.assertj.core.api.Assertions.assertThat
import org.jdom.Element
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import javax.swing.JSplitPane

/** The saved layout of a workspace with a host and one member, and with a host and three members. */
@TestApplication
internal class WorkspaceEditorLayoutTest {
  private val fixture = projectWorkspaceFixture("lib")
  private val severalMembersFixture = projectWorkspaceFixture("first", "second", "third", hostName = "severalHost")

  @Test
  fun fileEntryWritesTheMemberKey(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val hostFile = setup.createFile(setup.hostProject, "a.txt")
    val memberFile = setup.createFile(setup.members[0], "b.txt")
    val memberKey = FileUtil.toSystemIndependentName(checkNotNull(setup.members[0].basePath))

    val hostElement = writtenFileElement(setup, setup.hostFileEditorManager, hostFile)
    val memberElement = writtenFileElement(setup, setup.memberFileEditorManagers[0], memberFile)

    assertThat(hostElement.getAttributeValue("member")).isNull()
    assertThat(memberElement.getAttributeValue("member")).isEqualTo(memberKey)
    assertThat(parseFileEntry(hostElement, ideFingerprint()).memberKey).isNull()
    assertThat(parseFileEntry(memberElement, ideFingerprint()).memberKey).isEqualTo(memberKey)
  }

  @Test
  fun entryHoldsTheEditorState(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val manager = setup.hostFileEditorManager
    val file = setup.createFile(setup.hostProject, "c.txt", "0123456789")
    val composite = manager.open(EditorOpenRequest(file, EditorTabActivation.SELECT)) as EditorComposite
    composite.waitForAvailable()
    (composite.selectedEditor as TextEditor).editor.caretModel.moveToOffset(5)

    val element = writtenFileElement(setup, composite)
    val providerElements = element.getChild(HistoryEntry.TAG).getChildren(PROVIDER_ELEMENT)
    assertThat(providerElements).isNotEmpty()
    assertThat(providerElements.mapNotNull { it.getChild(STATE_ELEMENT) }).isNotEmpty()

    // the close records the editor state in the history; remove the entry, so that only the saved entry gives the state
    manager.close(EditorCloseRequest.File(file, EditorClosePurpose.PROGRAM, moveFocus = true))
    EditorHistoryManager.getInstance(setup.hostProject).removeFile(file)
    val fileEntry = parseFileEntry(element, ideFingerprint())
    val restored = manager.open(EditorOpenRequest(file, EditorTabActivation.SELECT, fileEntry = fileEntry)) as EditorComposite
    restored.waitForAvailable()
    assertThat((restored.selectedEditor as TextEditor).editor.caretModel.offset).isEqualTo(5)
  }

  @Test
  fun stateHoldsTheTabsOfBothMembers(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val hostFile = setup.createFile(setup.hostProject, "a.txt")
    val memberFile = setup.createFile(setup.members[0], "b.txt")
    setup.hostFileEditorManager.open(EditorOpenRequest(hostFile, EditorTabActivation.SELECT))
    setup.memberFileEditorManagers[0].open(EditorOpenRequest(memberFile, EditorTabActivation.SELECT))

    val state = checkNotNull(workspaceManagerImpl(setup).getState())
    val leaf = checkNotNull(state.getChild("leaf")) { "The state has no split: one window" }
    val fileElements = leaf.getChildren("file")
    assertThat(fileElements.map { parseFileEntry(it, ideFingerprint()).url }).containsExactly(hostFile.url, memberFile.url)
    assertThat(fileElements.map { it.getAttributeValue("member") }).containsExactly(null, memberKeyOf(setup))
  }

  @Test
  fun fileEditorManagerHasNoState(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    assertThat(setup.hostFileEditorManager).isNotInstanceOf(PersistentStateComponent::class.java)
    assertThat(setup.workspaceFileEditorManager).isInstanceOf(PersistentStateComponent::class.java)
  }

  @Test
  fun hostRestoreKeepsTheTabsOfAMemberPending(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val a1 = setup.createFile(setup.hostProject, "a1.txt")
    val b = setup.createFile(setup.members[0], "b.txt")
    val a2 = setup.createFile(setup.hostProject, "a2.txt")
    val memberKey = memberKeyOf(setup)
    val workspaceManager = workspaceManagerImpl(setup)
    workspaceManager.loadState(Element("state").addContent(Element("leaf")
      .addContent(savedFileElement(a1, memberKey = null))
      .addContent(savedFileElement(b, memberKey = memberKey))
      .addContent(savedFileElement(a2, memberKey = null))))

    assertThat(setup.hostFileEditorManager.restoreTabs(requestFocus = false, isLazyComposite = false)).isTrue()

    val window = setup.workspaceFileEditorManager.windows.single { it.pendingTabs.isNotEmpty() }
    assertThat(window.composites().map { it.file }.toList()).containsExactly(a1, a2)
    assertThat(window.composites().map { it.project }.toList()).containsOnly(setup.hostProject)
    val pendingTab = window.pendingTabs.single()
    assertThat(pendingTab.memberKey).isEqualTo(memberKey)
    assertThat(pendingTab.index).isEqualTo(1)
    assertThat(pendingTab.fileEntry.url).isEqualTo(b.url)

    val leaf = checkNotNull(checkNotNull(workspaceManager.getState()).getChild("leaf"))
    assertThat(leaf.getChildren("file").map { parseFileEntry(it, ideFingerprint()).url }).containsExactly(a1.url, b.url, a2.url)
    assertThat(leaf.getChildren("file")[1].getAttributeValue("member")).isEqualTo(memberKey)
  }

  @Test
  fun pendingTabKeepsTheEditorStateOfItsFile(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val a = setup.createFile(setup.hostProject, "a.txt")
    val b = setup.createFile(setup.members[0], "b.txt")
    val memberHistory = EditorHistoryManager.getInstance(setup.members[0])
    setup.memberFileEditorManagers[0].open(EditorOpenRequest(b, EditorTabActivation.SELECT))
    setup.memberFileEditorManagers[0].close(EditorCloseRequest.File(b, EditorClosePurpose.PROGRAM, moveFocus = true))
    // the order drops the record of b, as a trim by the files of another member does
    setup.members[0].workspace.service<WorkspaceEditorHistory>().remove(setup.members[0], b)
    assertThat(memberHistory.getSelectedProvider(b)).isNotNull()

    workspaceManagerImpl(setup).loadState(Element("state").addContent(Element("leaf")
      .addContent(savedFileElement(a, memberKey = null))
      .addContent(savedFileElement(b, memberKey = memberKeyOf(setup)))))
    assertThat(setup.hostFileEditorManager.restoreTabs(requestFocus = false, isLazyComposite = false)).isTrue()
    memberHistory.getState()

    assertThat(memberHistory.getSelectedProvider(b)).isNotNull()
  }

  @Test
  fun pendingTabsOpenAtTheirPlace(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val (a1, b, a2) = loadStateWithAMemberTabInTheMiddle(setup)

    assertThat(setup.hostFileEditorManager.restoreTabs(requestFocus = false, isLazyComposite = false)).isTrue()
    assertThat(setup.memberFileEditorManagers[0].restoreTabs(requestFocus = false, isLazyComposite = false)).isTrue()

    assertLiveTabsInOneWindow(setup, a1, b, a2)
  }

  /** [restoreOrder] holds the indexes of the members in the order of their restores. */
  @ParameterizedTest
  @ValueSource(strings = ["012", "021", "102", "120", "201", "210"])
  fun tabsOfSeveralMembersKeepTheSavedOrder(restoreOrder: String): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = severalMembersFixture.get()
    val files = ArrayList<VirtualFile>()
    val elements = ArrayList<Element>()
    for (round in 0..1) {
      for (member in listOf(2, 0, 1)) {
        files.add(setup.createFile(setup.members[member], "$round.txt"))
        elements.add(savedFileElement(files.last(), memberKeyOf(setup, member)))
      }
      files.add(setup.createFile(setup.hostProject, "$round.txt"))
      elements.add(savedFileElement(files.last(), memberKey = null))
    }
    loadLeaf(setup, elements)

    setup.hostFileEditorManager.restoreTabs(requestFocus = false, isLazyComposite = false)
    for (member in restoreOrder.map(Char::digitToInt)) {
      setup.memberFileEditorManagers[member].restoreTabs(requestFocus = false, isLazyComposite = false)
      // a save between two restores keeps the order too
      assertSavedLeaf(setup, *files.toTypedArray())
    }
    assertThat(liveFiles(setup)).containsExactlyElementsOf(files)

    for (member in restoreOrder.map(Char::digitToInt)) {
      workspaceManagerImpl(setup).memberClosing(setup.members[member])
      assertSavedLeaf(setup, *files.toTypedArray())
    }
  }

  @Test
  fun pendingTabKeepsItsPlaceWhenAnEarlierTabIsGone(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val closed = setup.createFile(setup.hostProject, "closed.txt")
    val b = setup.createFile(setup.members[0], "b.txt")
    val a1 = setup.createFile(setup.hostProject, "a1.txt")
    val a2 = setup.createFile(setup.hostProject, "a2.txt")
    loadLeaf(setup, listOf(closed to null, b to memberKeyOf(setup), a1 to null, a2 to null).map { (file, memberKey) -> savedFileElement(file, memberKey) })

    assertThat(setup.hostFileEditorManager.restoreTabs(requestFocus = false, isLazyComposite = false)).isTrue()
    setup.hostFileEditorManager.close(EditorCloseRequest.File(closed, EditorClosePurpose.PROGRAM, moveFocus = true))
    assertSavedLeaf(setup, b, a1, a2)
    assertThat(setup.memberFileEditorManagers[0].restoreTabs(requestFocus = false, isLazyComposite = false)).isTrue()

    assertThat(liveFiles(setup)).containsExactly(b, a1, a2)
  }

  @Test
  fun pendingTabFollowsItsSavedNeighbourWhenTheTabsChange(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val (a1, b, a2) = loadStateWithAMemberTabInTheMiddle(setup)
    setup.hostFileEditorManager.restoreTabs(requestFocus = false, isLazyComposite = false)
    val window = setup.workspaceFileEditorManager.windows.single()
    val added = setup.createFile(setup.hostProject, "added.txt")
    setup.hostFileEditorManager.open(EditorOpenRequest(added, EditorTabActivation.BACKGROUND, place = window.tabPlace(index = 0)))

    assertSavedLeaf(setup, added, a1, b, a2)
    setup.memberFileEditorManagers[0].restoreTabs(requestFocus = false, isLazyComposite = false)

    assertThat(liveFiles(setup)).containsExactly(added, a1, b, a2)
  }

  @Test
  fun restoredPendingTabCanBeDraggedOut(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    loadStateWithAMemberTabInTheMiddle(setup)

    assertThat(setup.hostFileEditorManager.restoreTabs(requestFocus = false, isLazyComposite = false)).isTrue()
    assertThat(setup.memberFileEditorManagers[0].restoreTabs(requestFocus = false, isLazyComposite = false)).isTrue()

    val tabs = setup.workspaceFileEditorManager.windows.single().tabbedPane.tabs.tabs
    assertThat(tabs).hasSize(3)
    assertThat(tabs).allMatch { it.canBeDraggedOut() }
  }

  @Test
  fun windowOfOnlyMemberTabsIsCurrentAfterTheMemberRestore(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val b = setup.createFile(setup.members[0], "b.txt")
    workspaceManagerImpl(setup).loadState(Element("state").addContent(Element("leaf")
      .addContent(savedFileElement(b, memberKey = memberKeyOf(setup)))))

    assertThat(setup.hostFileEditorManager.restoreTabs(requestFocus = false, isLazyComposite = false)).isTrue()
    assertThat(setup.memberFileEditorManagers[0].restoreTabs(requestFocus = false, isLazyComposite = false)).isTrue()

    // with no current window, the splitters show the empty state above the tabs
    val window = setup.workspaceFileEditorManager.windows.single()
    assertThat(window.composites().map { it.file }.toList()).containsExactly(b)
    assertThat(setup.workspaceFileEditorManager.mainSplitters?.currentWindow).isSameAs(window)
  }

  @Test
  fun memberBeforeHostGetsLiveTabs(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val (a1, b, a2) = loadStateWithAMemberTabInTheMiddle(setup)

    val memberRestore = async { setup.memberFileEditorManagers[0].restoreTabs(requestFocus = false, isLazyComposite = false) }
    // the restore of the member starts and waits for the layout of the host
    repeat(100) { yield() }
    assertThat(memberRestore.isCompleted).isFalse()
    assertThat(setup.hostFileEditorManager.restoreTabs(requestFocus = false, isLazyComposite = false)).isTrue()
    // the restore of the host gave the tab of the member a live tab, so no tab is pending
    assertThat(setup.workspaceFileEditorManager.windows.single().pendingTabs).isEmpty()
    assertThat(memberRestore.await()).isTrue()

    assertLiveTabsInOneWindow(setup, a1, b, a2)
  }

  @Test
  fun stateKeepsTheTabsOfAClosedMember(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val (a1, b, a2) = loadStateWithAMemberTabInTheMiddle(setup)
    setup.hostFileEditorManager.restoreTabs(requestFocus = false, isLazyComposite = false)
    setup.memberFileEditorManagers[0].restoreTabs(requestFocus = false, isLazyComposite = false)

    workspaceManagerImpl(setup).memberClosing(setup.members[0])

    val window = setup.workspaceFileEditorManager.windows.single()
    assertThat(window.composites().map { it.file }.toList()).containsExactly(a1, a2)
    assertThat(window.pendingTabs.map { it.index }).containsExactly(1)
    assertSavedLeaf(setup, a1, b, a2)
  }

  @Test
  fun closedMemberTabsOpenAgain(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val (a1, b, a2) = loadStateWithAMemberTabInTheMiddle(setup)
    setup.hostFileEditorManager.restoreTabs(requestFocus = false, isLazyComposite = false)
    setup.memberFileEditorManagers[0].restoreTabs(requestFocus = false, isLazyComposite = false)
    workspaceManagerImpl(setup).memberClosing(setup.members[0])

    assertThat(setup.memberFileEditorManagers[0].restoreTabs(requestFocus = false, isLazyComposite = false)).isTrue()

    assertLiveTabsInOneWindow(setup, a1, b, a2)
  }

  @Test
  fun emptyWindowGivesPendingTabsToTheCurrentWindow(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val a = setup.createFile(setup.hostProject, "a.txt")
    val b = setup.createFile(setup.members[0], "b.txt")
    val hostComposite = setup.hostFileEditorManager.open(EditorOpenRequest(a, EditorTabActivation.SELECT)) as EditorComposite
    val leftWindow = setup.workspaceFileEditorManager.windowOf(hostComposite)!!
    val rightWindow = checkNotNull(leftWindow.split(orientation = JSplitPane.HORIZONTAL_SPLIT, forceSplit = true, virtualFile = null, focusNew = true))
    setup.memberFileEditorManagers[0].open(EditorOpenRequest(b, EditorTabActivation.SELECT, place = rightWindow.tabPlace()))
    rightWindow.closeTabs(rightWindow.composites().filter { it.project === setup.hostProject }.toList(), EditorClosePurpose.PROGRAM)
    assertThat(rightWindow.composites().map { it.file }.toList()).containsExactly(b)

    workspaceManagerImpl(setup).memberClosing(setup.members[0])

    assertThat(setup.workspaceFileEditorManager.windows.toList()).containsExactly(leftWindow)
    val state = checkNotNull(workspaceManagerImpl(setup).getState())
    assertThat(state.getChild("splitter")).isNull()
    val fileElements = checkNotNull(state.getChild("leaf")).getChildren("file")
    assertThat(fileElements.map { parseFileEntry(it, ideFingerprint()).url }).containsExactly(a.url, b.url)
    assertThat(fileElements[1].getAttributeValue("member")).isEqualTo(memberKeyOf(setup))
  }

  /** Loads a saved layout of one window with the tabs [fileElements]. */
  private fun loadLeaf(setup: ProjectWorkspaceFixture, fileElements: List<Element>) {
    val leaf = Element("leaf")
    fileElements.forEach { leaf.addContent(it) }
    workspaceManagerImpl(setup).loadState(Element("state").addContent(leaf))
  }

  /** The files of the live tabs of the one window, in the order of the tabs. */
  private fun liveFiles(setup: ProjectWorkspaceFixture): List<VirtualFile> {
    return setup.workspaceFileEditorManager.windows.single().composites().map { it.file }.toList()
  }

  /** Loads a saved layout of one window with the tabs a1 of the host, b of the member and a2 of the host. */
  private suspend fun loadStateWithAMemberTabInTheMiddle(setup: ProjectWorkspaceFixture): List<VirtualFile> {
    val a1 = setup.createFile(setup.hostProject, "a1.txt")
    val b = setup.createFile(setup.members[0], "b.txt")
    val a2 = setup.createFile(setup.hostProject, "a2.txt")
    workspaceManagerImpl(setup).loadState(Element("state").addContent(Element("leaf")
      .addContent(savedFileElement(a1, memberKey = null))
      .addContent(savedFileElement(b, memberKey = memberKeyOf(setup)))
      .addContent(savedFileElement(a2, memberKey = null))))
    return listOf(a1, b, a2)
  }

  /** The one window holds the live tabs a1, b and a2 in this order, b of the member, and no pending tab. */
  private fun assertLiveTabsInOneWindow(setup: ProjectWorkspaceFixture, a1: VirtualFile, b: VirtualFile, a2: VirtualFile) {
    val window = setup.workspaceFileEditorManager.windows.single()
    assertThat(window.composites().map { it.file }.toList()).containsExactly(a1, b, a2)
    assertThat(window.composites().toList()[1].project).isSameAs(setup.members[0])
    assertThat(window.pendingTabs).isEmpty()
    assertThat(setup.memberFileEditorManagers[0].openFiles).containsExactly(b)
    assertSavedLeaf(setup, a1, b, a2)
  }

  private fun assertSavedLeaf(setup: ProjectWorkspaceFixture, vararg files: VirtualFile) {
    val leaf = checkNotNull(checkNotNull(workspaceManagerImpl(setup).getState()).getChild("leaf"))
    assertThat(leaf.getChildren("file").map { parseFileEntry(it, ideFingerprint()).url }).containsExactly(*files.map { it.url }.toTypedArray())
  }

  private fun workspaceManagerImpl(setup: ProjectWorkspaceFixture): WorkspaceFileEditorManagerImpl {
    return setup.workspaceFileEditorManager as WorkspaceFileEditorManagerImpl
  }

  /** The key of the [member] of [setup] in the saved layout. */
  private fun memberKeyOf(setup: ProjectWorkspaceFixture, member: Int = 0): String {
    return FileUtil.toSystemIndependentName(checkNotNull(setup.members[member].basePath))
  }

  /** A saved `file` element of [file] with no editor state. */
  private fun savedFileElement(file: VirtualFile, memberKey: String?): Element {
    val element = Element("file").addContent(Element(HistoryEntry.TAG).setAttribute(HistoryEntry.FILE_ATTRIBUTE, file.url))
    if (memberKey != null) {
      element.setAttribute("member", memberKey)
    }
    return element
  }

  /** Opens [file] through [manager] and gives the `file` element that the save of its window writes. */
  private suspend fun writtenFileElement(setup: ProjectWorkspaceFixture, manager: FileEditorManagerImpl, file: VirtualFile): Element {
    return writtenFileElement(setup, manager.open(EditorOpenRequest(file, EditorTabActivation.SELECT)) as EditorComposite)
  }

  /** Gives the `file` element of [composite] that the save of its window writes. */
  private fun writtenFileElement(setup: ProjectWorkspaceFixture, composite: EditorComposite): Element {
    val file = composite.file
    val window = setup.workspaceFileEditorManager.windowOf(composite)!!
    val leaf = Element("leaf")
    writeWindow(leaf, window, emptyMap())
    return leaf.getChildren("file").single { parseFileEntry(it, ideFingerprint()).url == file.url }
  }
}
