// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.docking.impl

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManagerKeys
import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.fileEditor.FileEditorProviderBean
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.editorTabKey
import com.intellij.openapi.fileEditor.impl.DockableEditor
import com.intellij.openapi.fileEditor.impl.DockableEditorTabbedContainer
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.fileEditorManagerFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.twoProjectWorkspaceFixture
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.awt.RelativeRectangle
import com.intellij.ui.docking.DockContainer
import com.intellij.ui.docking.DockContainer.ContentResponse
import com.intellij.ui.docking.DockContainerFactory
import com.intellij.ui.docking.DockManager
import com.intellij.ui.docking.DockableContent
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.jdom.Element
import org.junit.jupiter.api.Test
import java.awt.Component
import java.awt.Dimension
import java.awt.Point
import java.beans.PropertyChangeListener
import javax.swing.JComponent
import javax.swing.JLabel

/** Tests the dock manager as the dock manager of a workspace with the windows of each member project. */
@TestApplication
internal class DockManagerWorkspaceTest {
  @TestDisposable
  private lateinit var disposable: Disposable

  private val projectFixture = projectFixture(
    openProjectTask = OpenProjectTask {
      beforeInitTasks += { it.putUserData(FileEditorManagerKeys.ALLOW_IN_LIGHT_PROJECT, true) }
    },
    openAfterCreation = true,
  )
  private val managerFixture = projectFixture.fileEditorManagerFixture(initDockableContentFactory = true)
  private val twoProjectFixture = twoProjectWorkspaceFixture()

  @Test
  fun `a window id after a restore is new`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val manager = managerFixture.get()
    val dockManager = DockManager.getInstance(projectFixture.get()) as DockManagerImpl
    val window = Element("window").setAttribute("id", "5")
      .addContent(Element("content").setAttribute("type", "no-factory-type"))
    dockManager.loadState(Element("state").addContent(window))

    val file = LightVirtualFile("window.txt", "text")
    FileEditorProviderBean.EP_NAME.point.registerExtension(FileEditorProviderBean(LabelEditorProvider(file)), disposable)
    manager.openFileInNewWindow(file)
    try {
      // the pending window of the type with no factory stays in the state, after the live window
      val ids = dockManager.state.getChildren("window").map { it.getAttributeValue("id") }
      assertThat(ids).containsExactly("6", "5")
    }
    finally {
      manager.closeFile(file)
    }
  }

  // A restored window needs the frame of the project, and this fixture has none. So the factory stops the restore at its first load
  @Test
  fun `a member restores only the windows of its key`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    managerFixture.get()
    val project = projectFixture.get()
    val dockManager = DockManager.getInstance(project) as DockManagerImpl
    val factory = LoadRecordingFactory()
    dockManager.register(LoadRecordingFactory.TYPE, factory, disposable)
    val otherWindow = recordingWindow(id = "9", name = "other")
    otherWindow.getChild("content").setAttribute("project", "/other")
    val state = Element("state").addContent(otherWindow).addContent(recordingWindow(id = "8", name = "own"))

    val error = runCatching { dockManager.restoreWindowsOf(project, state, false) }.exceptionOrNull()

    assertThat(error).isInstanceOf(StopRestoreException::class.java)
    assertThat(factory.loadedNames).containsExactly("own")
  }

  @Test
  fun `a pending window of another key stays in the state`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    managerFixture.get()
    val dockManager = DockManager.getInstance(projectFixture.get()) as DockManagerImpl
    val window = Element("window").setAttribute("id", "3")
      .addContent(Element("content").setAttribute("type", "file-editors").setAttribute("project", "/other"))
    dockManager.loadState(Element("state").addContent(window))

    val windows = dockManager.state.getChildren("window")
    assertThat(windows.map { it.getAttributeValue("id") }).containsExactly("3")
    assertThat(windows.single().getChild("content").getAttributeValue("project")).isEqualTo("/other")
  }

  @Test
  fun `the editor container accepts a move of a tab of its own project`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val manager = managerFixture.get()
    val file = LightVirtualFile("A.txt", "text")
    manager.openFile(file, true)
    val tabs = requireNotNull(manager.currentWindow).tabbedPane.editorTabs
    tabs.size = Dimension(1000, 600)
    tabs.doLayout()
    val label = requireNotNull(tabs.getTabLabel(requireNotNull(tabs.tabs.firstOrNull { it.editorTabKey?.file == file })))
    val point = pointOn(tabs, Point(label.bounds.x + label.bounds.width / 2, label.bounds.y + label.bounds.height / 2))
    val container = manager.dockContainer as DockableEditorTabbedContainer

    val otherProject = ProjectManager.getInstance().defaultProject
    assertThat(container.getContentResponse(dockableEditor(file, otherProject), point)).isEqualTo(ContentResponse.DENY)
    assertThat(container.getContentResponse(dockableEditor(file, projectFixture.get()), point)).isEqualTo(ContentResponse.ACCEPT_MOVE)
  }

  private class LoadRecordingFactory : DockContainerFactory.Persistent {
    companion object {
      const val TYPE: String = "dock-workspace-test-recording"
    }

    val loadedNames = ArrayList<String?>()

    override fun createContainer(content: DockableContent<*>?): DockContainer = throw UnsupportedOperationException()

    override fun loadContainerFrom(element: Element): DockContainer {
      loadedNames.add(element.getAttributeValue("name"))
      throw StopRestoreException()
    }
  }

  private class StopRestoreException : RuntimeException()

  /** A container of a tool window, as the Terminal container. */
  private class LabelContainer(name: String) : DockContainer {
    private val component = JLabel(name)

    override fun getAcceptArea(): RelativeRectangle = RelativeRectangle(component)

    override fun getContentResponse(content: DockableContent<*>, point: RelativePoint?): ContentResponse = ContentResponse.DENY

    override fun getContainerComponent(): JComponent = component

    override fun add(content: DockableContent<*>, dropTarget: RelativePoint?) {
    }

    override fun isEmpty(): Boolean = true

    override fun isDisposeWhenEmpty(): Boolean = false
  }

  // A text editor of a new window leaks a composite in this fixture, so the window gets an editor with no `Editor`
  private class LabelEditorProvider(private val file: VirtualFile) : FileEditorProvider, DumbAware {
    override fun accept(project: Project, file: VirtualFile): Boolean = file === this.file

    override fun acceptRequiresReadAction(): Boolean = false

    override fun createEditor(project: Project, file: VirtualFile): FileEditor = LabelEditor(file)

    override fun getEditorTypeId(): String = "dock-workspace-test"

    override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.HIDE_DEFAULT_EDITOR
  }

  private class LabelEditor(private val file: VirtualFile) : UserDataHolderBase(), FileEditor {
    private val component = JLabel(file.name)

    override fun getComponent(): JComponent = component

    override fun getPreferredFocusedComponent(): JComponent = component

    override fun getName(): String = file.name

    override fun getFile(): VirtualFile = file

    override fun setState(state: FileEditorState) {
    }

    override fun isModified(): Boolean = false

    override fun isValid(): Boolean = true

    override fun addPropertyChangeListener(listener: PropertyChangeListener) {
    }

    override fun removePropertyChangeListener(listener: PropertyChangeListener) {
    }

    override fun dispose() {
    }
  }
}

private fun recordingWindow(id: String, name: String): Element {
  return Element("window").setAttribute("id", id)
    .addContent(Element("content").setAttribute("type", "dock-workspace-test-recording").setAttribute("name", name))
}

private fun dockableEditor(file: VirtualFile, project: Project): DockableEditor {
  return DockableEditor(img = null, file = file, presentation = Presentation(file.name), preferredSize = Dimension(),
                        isPinned = false, isSingletonEditorInWindow = false, project = project)
}

/**
 * Returns a point on [component] that keeps its coordinates.
 *
 * [RelativePoint] returns `(0, 0)` for a component without a window, and a test component has no window.
 */
private fun pointOn(component: Component, point: Point): RelativePoint = object : RelativePoint(component, point) {
  override fun getPoint(aTargetComponent: Component?): Point {
    return if (aTargetComponent === component) Point(point) else super.getPoint(aTargetComponent)
  }
}
