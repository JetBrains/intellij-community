// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.docking.impl

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.components.State
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.EditorTabKey
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManagerKeys
import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.fileEditor.FileEditorProviderBean
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.editorTabKey
import com.intellij.openapi.fileEditor.impl.DockableEditor
import com.intellij.openapi.fileEditor.impl.DockableEditorTabbedContainer
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.createEditorDockContainer
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.impl.WorkspaceFileEditorManagerImpl
import com.intellij.openapi.fileEditor.workspace.impl.projectEditorTree
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.workspace.impl.memberKey
import com.intellij.openapi.workspace.workspace
import com.intellij.platform.util.coroutines.childScope
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.TwoProjectWorkspace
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
import kotlinx.coroutines.coroutineScope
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
  private val managerFixture = projectFixture.fileEditorManagerFixture()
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
  fun `a task context restores the window of another key`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    managerFixture.get()
    val project = projectFixture.get()
    val dockManager = DockManager.getInstance(project) as DockManagerImpl
    val factory = LoadRecordingFactory()
    dockManager.register(LoadRecordingFactory.TYPE, factory, disposable)
    val otherWindow = recordingWindow(id = "9", name = "other")
    otherWindow.getChild("content").setAttribute("project", "/other")
    val state = Element("state").addContent(otherWindow).addContent(recordingWindow(id = "8", name = "own"))

    val error = runCatching { dockManager.restoreWindowsOf(project, state, false) }.exceptionOrNull()

    // a window holds the tabs of each member, so the key of the window filters nothing
    assertThat(error).isInstanceOf(StopRestoreException::class.java)
    assertThat(factory.loadedNames).containsExactly("other")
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
    val info = requireNotNull(tabs.tabs.firstOrNull { it.editorTabKey?.file == file })
    val tabKey = requireNotNull(info.editorTabKey)
    val label = requireNotNull(tabs.getTabLabel(info))
    val point = pointOn(tabs, Point(label.bounds.x + label.bounds.width / 2, label.bounds.y + label.bounds.height / 2))
    val container = manager.dockContainer as DockableEditorTabbedContainer

      // a detached window of a tab of the host takes a tab of the member
      assertThat(container.getContentResponse(dockableEditor(b1.file, bKey), point)).isEqualTo(ContentResponse.ACCEPT_MOVE)
    }
  }

  @Test
  fun detachedWindowStaysOpenWhenAMemberCloses(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = twoProjectFixture.get()
    withDetachedContainer(setup) { container, window ->
      val fileA1 = setup.createFile(setup.hostProject, "a1.txt")
      val a1 = setup.hostManager.open(EditorOpenRequest(fileA1, EditorTabActivation.SELECT, window.tabPlace())) as EditorComposite
      val fileB1 = setup.createFile(setup.memberProject, "b1.txt")
      setup.memberManager.open(EditorOpenRequest(fileB1, EditorTabActivation.SELECT, window.tabPlace()))

      (setup.workspaceManager as WorkspaceFileEditorManagerImpl).memberClosing(setup.memberProject)

      assertThat(window.composites().toList()).containsExactly(a1)
      assertThat(DockManager.getInstance(setup.hostProject).containers).contains(container)
    }
  }

  // A restored window needs the frame of the project, and this fixture has none. So the case checks the saved half only
  @Test
  fun savedWindowHoldsTheTabsOfBothProjects(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = twoProjectFixture.get()
    withDetachedContainer(setup) { container, window ->
      val fileA1 = setup.createFile(setup.hostProject, "a1.txt")
      setup.hostManager.open(EditorOpenRequest(fileA1, EditorTabActivation.SELECT, window.tabPlace()))
      val fileB1 = setup.createFile(setup.memberProject, "b1.txt")
      setup.memberManager.open(EditorOpenRequest(fileB1, EditorTabActivation.SELECT, window.tabPlace()))

      val files = fileElementsOf(container.state)

      assertThat(files).hasSize(2)
      assertThat(files.map { it.getAttributeValue("member") }).containsExactly(null, setup.memberProject.workspace.memberKey(setup.memberProject))
    }
  }

  /** Runs [action] with a detached editor container of the one tree of [setup], registered in the dock manager. */
  private suspend fun withDetachedContainer(
    setup: TwoProjectWorkspace,
    action: suspend (DockableEditorTabbedContainer, EditorWindow) -> Unit,
  ) {
    coroutineScope {
      val container = createEditorDockContainer(requireNotNull(projectEditorTree(setup.hostManager.project)), false, childScope("test dock"), false)
      val dockDisposable = Disposer.newDisposable(disposable)
      Disposer.register(dockDisposable, container)
      try {
        DockManager.getInstance(setup.hostProject).register(container, dockDisposable)
        action(container, requireNotNull(container.splitters.currentWindow))
      }
      finally {
        // a text editor is released on the EDT, so the tabs close before the container ends
        for (window in container.splitters.windows().toList()) {
          window.closeTabs(window.composites().toList(), EditorClosePurpose.PROGRAM)
        }
        Disposer.dispose(dockDisposable)
      }
    }
  }

  @Test
  fun `the close of a member removes the factory of the member`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = twoProjectFixture.get()
    val dockManager = DockManager.getInstance(setup.workspace) as DockManagerImpl
    val memberFactory = LoadRecordingFactory(setup.memberProject)
    dockManager.register(LoadRecordingFactory.TYPE, memberFactory, setup.memberProject)

    ProjectManagerEx.getInstanceEx().forceCloseProjectAsync(setup.memberProject, save = false)
    dockManager.restoreWindowsOf(setup.hostProject, Element("state").addContent(recordingWindow(id = "8", name = "own")), false)

    // the type has no factory, so the restore skips the window
    assertThat(memberFactory.loadedNames).isEmpty()
  }

  // A restored window needs the frame of the project, and this fixture has none. So the factory stops the restore at its first load
  @Test
  fun `the close of a member gives the type back to the factory of the host`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = twoProjectFixture.get()
    val dockManager = DockManager.getInstance(setup.workspace) as DockManagerImpl
    val hostFactory = LoadRecordingFactory(setup.hostProject)
    dockManager.register(LoadRecordingFactory.TYPE, hostFactory, setup.hostProject)
    val memberFactory = LoadRecordingFactory(setup.memberProject)
    dockManager.register(LoadRecordingFactory.TYPE, memberFactory, setup.memberProject)

    ProjectManagerEx.getInstanceEx().forceCloseProjectAsync(setup.memberProject, save = false)
    val state = Element("state").addContent(recordingWindow(id = "8", name = "own"))
    val error = runCatching { dockManager.restoreWindowsOf(setup.hostProject, state, false) }.exceptionOrNull()

    assertThat(error).isInstanceOf(StopRestoreException::class.java)
    assertThat(hostFactory.loadedNames).containsExactly("own")
    assertThat(memberFactory.loadedNames).isEmpty()
  }

  @Test
  fun `a member query gives only the registered containers of the member`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = twoProjectFixture.get()
    val dockManager = DockManager.getInstance(setup.workspace) as DockManagerImpl
    val hostContainer = LabelContainer("host")
    val memberContainer = LabelContainer("member")
    registerDockContainer(setup.hostProject, hostContainer, disposable)
    registerDockContainer(setup.memberProject, memberContainer, disposable)

    assertThat(dockManager.containers).contains(hostContainer, memberContainer)
    assertThat(dockManager.containersOf(setup.hostProject)).contains(hostContainer).doesNotContain(memberContainer)
    assertThat(dockManager.containersOf(setup.memberProject)).contains(memberContainer).doesNotContain(hostContainer)
    assertThat(dockManager.getContainerFor(setup.hostProject, memberContainer.containerComponent) { true }).isNull()
    assertThat(dockManager.getContainerFor(setup.memberProject, memberContainer.containerComponent) { true }).isSameAs(memberContainer)
  }

  @Test
  fun `the dock manager is a workspace service`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    managerFixture.get()
    val project = projectFixture.get()

    assertThat(DockManager.getInstance(project)).isSameAs(project.workspace.service<DockManager>())
  }

  @Test
  fun `the state has the workspace name`() {
    assertThat(DockManagerImpl::class.java.getAnnotation(State::class.java).name).isEqualTo("WorkspaceDockManager")
  }

  @Test
  fun `the view has the containers of the project`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val manager = managerFixture.get()
    val project = projectFixture.get()
    val file = LightVirtualFile("view.txt", "text")
    FileEditorProviderBean.EP_NAME.point.registerExtension(FileEditorProviderBean(LabelEditorProvider(file)), disposable)
    manager.openFileInNewWindow(file)
    try {
      val viewContainers = requireNotNull(dockManagerIfCreated(project)).containers
      assertThat(viewContainers).hasSizeGreaterThan(1)
      assertThat(viewContainers).containsExactlyInAnyOrderElementsOf(DockManager.getInstance(project).containers)
    }
    finally {
      manager.closeFile(file)
    }
  }

  /** Records each load. It holds [project], as the factory of a tool window of a project does. */
  private class LoadRecordingFactory(val project: Project? = null) : DockContainerFactory.Persistent {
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

/** The `file` elements of [element] and of each element in it. */
private fun fileElementsOf(element: Element): List<Element> {
  return (if (element.name == "file") listOf(element) else emptyList()) + element.children.flatMap { fileElementsOf(it) }
}

private fun recordingWindow(id: String, name: String): Element {
  return Element("window").setAttribute("id", id)
    .addContent(Element("content").setAttribute("type", "dock-workspace-test-recording").setAttribute("name", name))
}

private fun dockableEditor(file: VirtualFile, tabKey: EditorTabKey): DockableEditor {
  return DockableEditor(img = null, file = file, presentation = Presentation(file.name), preferredSize = Dimension(),
                        isPinned = false, isSingletonEditorInWindow = false, tabKey = tabKey)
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
