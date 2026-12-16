// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.fileEditor.impl.DockableEditor
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.splitOnDrop
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.ProjectWorkspaceFixture
import com.intellij.testFramework.junit5.fixture.projectWorkspaceFixture
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.Dimension
import javax.swing.SwingConstants

/** The split actions and the split drop on a window that holds the tabs of two member projects. See IJPL-265037. */
@TestApplication
internal class WorkspaceEditorSplitTest {
  private val fixture = projectWorkspaceFixture("lib")

  @Test
  fun splitKeepsTheProjectOfTheTab(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val (a, b) = openOneTabInEachProject(setup)
    val window = setup.workspaceFileEditorManager.windowOf(b)!!
    // the context menu of the tab of the member project, while the tab of the host project is selected
    setup.hostFileEditorManager.open(EditorOpenRequest(a.file, EditorTabActivation.SELECT))
    assertThat(window.selectedComposite).isSameAs(a)
    window.tabbedPane.editorTabs.popupInfo = window.findTabByComposite(b)

    performAction("SplitVertically", setup, window)

    assertSplitOpenedInTheMember(setup, window, a, b)
  }

  @Test
  fun splitAndMoveKeepsTheProjectOfTheTab(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val (a, b) = openOneTabInEachProject(setup)
    val window = setup.workspaceFileEditorManager.windowOf(b)!!

    performAction("MoveTabRight", setup, window)

    assertSplitOpenedInTheMember(setup, window, a, b)
  }

  @Test
  fun splitDropKeepsTheProjectOfTheTab(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val (a, b) = openOneTabInEachProject(setup)
    val window = setup.workspaceFileEditorManager.windowOf(b)!!
    val content = DockableEditor(img = null, file = b.file, presentation = Presentation(b.file.name), preferredSize = Dimension(),
                                 isPinned = false, isSingletonEditorInWindow = false,
                                 tabKey = window.findTabByComposite(b)!!.editorTabKey)
    // the drag closes the source tab, so the tab of the host project gets the selection
    window.closeTabs(listOf(b), EditorClosePurpose.REOPEN)
    assertThat(window.selectedComposite).isSameAs(a)

    splitOnDrop(window, content, SwingConstants.RIGHT)

    assertSplitOpenedInTheMember(setup, window, a, b)
  }

  private fun performAction(id: String, setup: ProjectWorkspaceFixture, window: EditorWindow) {
    assertThat(window.getContextComposite()?.project).isSameAs(setup.members[0])
    val context = SimpleDataContext.builder()
      .add(CommonDataKeys.PROJECT, setup.members[0])
      .add(EditorWindow.DATA_KEY, window)
      .build()
    val action = checkNotNull(ActionManager.getInstance().getAction(id)) { "No action $id" }
    action.actionPerformed(TestActionEvent.createTestEvent(action, context))
  }

  /** The file of [b] is open in a new window, in a tab of the member project and not of the host project. */
  private fun assertSplitOpenedInTheMember(setup: ProjectWorkspaceFixture, source: EditorWindow, a: EditorComposite, b: EditorComposite) {
    val newWindow = setup.workspaceFileEditorManager.windows.single { it !== source }
    val split = newWindow.composites().single()
    assertThat(split.file).isEqualTo(b.file)
    assertThat(split.project).isSameAs(setup.members[0])
    assertThat(setup.hostFileEditorManager.openFiles).containsExactly(a.file)
    assertThat(setup.memberFileEditorManagers[0].openFiles).contains(b.file)
  }

  private suspend fun openOneTabInEachProject(setup: ProjectWorkspaceFixture): Pair<EditorComposite, EditorComposite> {
    val a = setup.hostFileEditorManager.open(EditorOpenRequest(setup.createFile(setup.hostProject, "a.txt"), EditorTabActivation.SELECT)) as EditorComposite
    val b = setup.memberFileEditorManagers[0].open(EditorOpenRequest(setup.createFile(setup.members[0], "b.go"), EditorTabActivation.SELECT)) as EditorComposite
    return a to b
  }
}
