// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.fileEditor.history.HistoryEntry
import com.intellij.openapi.fileEditor.history.PROVIDER_ELEMENT
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.EditorCloseRequest
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.impl.WorkspaceFileEditorManagerImpl
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.fileEditor.parseFileEntry
import com.intellij.platform.fileEditor.writeWindow
import com.intellij.platform.ide.ideFingerprint
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.TwoProjectWorkspace
import com.intellij.testFramework.junit5.fixture.twoProjectWorkspaceFixture
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.jdom.Element
import org.junit.jupiter.api.Test

/** The saved layout of a workspace with two members. */
@TestApplication
internal class WorkspaceEditorLayoutTest {
  private val fixture = twoProjectWorkspaceFixture()

  @Test
  fun fileEntryWritesTheMemberKey(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val hostFile = setup.createFile(setup.hostProject, "a.txt")
    val memberFile = setup.createFile(setup.memberProject, "b.txt")
    val memberKey = FileUtil.toSystemIndependentName(checkNotNull(setup.memberProject.basePath))

    val hostElement = writtenFileElement(setup, setup.hostManager, hostFile)
    val memberElement = writtenFileElement(setup, setup.memberManager, memberFile)

    assertThat(hostElement.getAttributeValue("member")).isNull()
    assertThat(memberElement.getAttributeValue("member")).isEqualTo(memberKey)
    assertThat(parseFileEntry(hostElement, ideFingerprint()).memberKey).isNull()
    assertThat(parseFileEntry(memberElement, ideFingerprint()).memberKey).isEqualTo(memberKey)
  }

  @Test
  fun entryHasNoEditorState(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val manager = setup.hostManager
    val file = setup.createFile(setup.hostProject, "c.txt", "0123456789")
    val composite = manager.open(EditorOpenRequest(file, EditorTabActivation.SELECT)) as EditorComposite
    composite.waitForAvailable()
    (composite.selectedEditor as TextEditor).editor.caretModel.moveToOffset(5)

    val element = writtenFileElement(setup, composite)
    assertThat(element.getChild(HistoryEntry.TAG).getChildren(PROVIDER_ELEMENT)).isEmpty()

    // the close records the editor state in the history of the project
    manager.close(EditorCloseRequest.File(file, EditorClosePurpose.PROGRAM, moveFocus = true))
    val fileEntry = parseFileEntry(element, ideFingerprint())
    val restored = manager.open(EditorOpenRequest(file, EditorTabActivation.SELECT, fileEntry = fileEntry)) as EditorComposite
    restored.waitForAvailable()
    assertThat((restored.selectedEditor as TextEditor).editor.caretModel.offset).isEqualTo(5)
  }

  @Test
  fun stateHoldsTheTabsOfBothMembers(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val hostFile = setup.createFile(setup.hostProject, "a.txt")
    val memberFile = setup.createFile(setup.memberProject, "b.txt")
    setup.hostManager.open(EditorOpenRequest(hostFile, EditorTabActivation.SELECT))
    setup.memberManager.open(EditorOpenRequest(memberFile, EditorTabActivation.SELECT))

    val state = checkNotNull(workspaceManagerImpl(setup).getState())
    val leaf = checkNotNull(state.getChild("leaf")) { "The state has no split: one window" }
    val fileElements = leaf.getChildren("file")
    assertThat(fileElements.map { parseFileEntry(it, ideFingerprint()).url }).containsExactly(hostFile.url, memberFile.url)
    assertThat(fileElements.map { it.getAttributeValue("member") }).containsExactly(null, memberKeyOf(setup))
  }

  @Test
  fun fileEditorManagerHasNoState(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    assertThat(setup.hostManager).isNotInstanceOf(PersistentStateComponent::class.java)
    assertThat(setup.workspaceManager).isInstanceOf(PersistentStateComponent::class.java)
  }

  @Test
  fun hostRestoreKeepsTheTabsOfAMemberPending(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val a1 = setup.createFile(setup.hostProject, "a1.txt")
    val b = setup.createFile(setup.memberProject, "b.txt")
    val a2 = setup.createFile(setup.hostProject, "a2.txt")
    val memberKey = memberKeyOf(setup)
    val workspaceManager = workspaceManagerImpl(setup)
    workspaceManager.loadState(Element("state").addContent(Element("leaf")
      .addContent(savedFileElement(a1, memberKey = null))
      .addContent(savedFileElement(b, memberKey = memberKey))
      .addContent(savedFileElement(a2, memberKey = null))))

    assertThat(setup.hostManager.restoreTabs(requestFocus = false, isLazyComposite = false)).isTrue()

    val window = setup.workspaceManager.windows.single { it.pendingTabs.isNotEmpty() }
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

  private fun workspaceManagerImpl(setup: TwoProjectWorkspace): WorkspaceFileEditorManagerImpl {
    return setup.workspaceManager as WorkspaceFileEditorManagerImpl
  }

  /** The key of the member project in the saved layout. */
  private fun memberKeyOf(setup: TwoProjectWorkspace): String {
    return FileUtil.toSystemIndependentName(checkNotNull(setup.memberProject.basePath))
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
  private suspend fun writtenFileElement(setup: TwoProjectWorkspace, manager: FileEditorManagerImpl, file: VirtualFile): Element {
    return writtenFileElement(setup, manager.open(EditorOpenRequest(file, EditorTabActivation.SELECT)) as EditorComposite)
  }

  /** Gives the `file` element of [composite] that the save of its window writes. */
  private fun writtenFileElement(setup: TwoProjectWorkspace, composite: EditorComposite): Element {
    val file = composite.file
    val window = setup.workspaceManager.windowOf(composite)!!
    val leaf = Element("leaf")
    writeWindow(leaf, window, emptyMap())
    return leaf.getChildren("file").single { parseFileEntry(it, ideFingerprint()).url == file.url }
  }
}
