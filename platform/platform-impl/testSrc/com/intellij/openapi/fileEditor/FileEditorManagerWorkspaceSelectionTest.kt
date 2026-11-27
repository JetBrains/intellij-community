// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.impl.SelectionState
import com.intellij.openapi.fileEditor.workspace.impl.collectEditorSelectionChanges
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.twoProjectWorkspaceFixture
import com.intellij.util.ui.EDT
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.beans.PropertyChangeListener
import javax.swing.JComponent
import javax.swing.JPanel
import kotlin.time.Duration.Companion.seconds

/** The selection events of the workspace manager with two real project managers. */
@TestApplication
@Suppress("DEPRECATION")
internal class FileEditorManagerWorkspaceSelectionTest {
  private val fixture = twoProjectWorkspaceFixture()

  @Test
  fun `a move between two projects gives two filtered events`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val host = setup.hostProject
    val member = setup.memberProject
    val a = setup.createFile(host, "a.txt")
    val b = setup.createFile(member, "b.txt")
    val events = mutableListOf<String>()
    for (project in listOf(host, member)) {
      project.messageBus.connect(disposable).subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
        override fun selectionChanged(event: FileEditorManagerEvent) {
          events.add("${project.name}: ${event.oldFile?.name} -> ${event.newFile?.name}")
        }
      })
    }
    setup.workspace.messageBus.connect(disposable).subscribe(FileEditorManagerListener.WORKSPACE_FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun selectionChanged(event: FileEditorManagerEvent) {
        events.add("workspace of ${event.manager.project.name}: ${event.oldFile?.name} -> ${event.newFile?.name}")
      }
    })

    setup.hostManager.open(EditorOpenRequest(a, EditorTabActivation.FOCUS))
    waitUntil(timeout = 5.seconds) { "workspace of app: null -> a.txt" in events }
    events.clear()

    setup.memberManager.open(EditorOpenRequest(b, EditorTabActivation.FOCUS))
    setup.activate(member)
    waitUntil(timeout = 5.seconds) { events.any { it.startsWith("workspace of") } }

    assertThat(events).containsExactly(
      "app: a.txt -> null",
      "lib: null -> b.txt",
      "workspace of lib: a.txt -> b.txt",
    )
    assertThat(setup.hostManager.selectedEditor).isNull()
  }

  @Test
  fun `the listeners get the selection change in the EDT with write intent`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val host = setup.hostProject
    val a = setup.createFile(host, "a.txt")
    val contexts = mutableListOf<String>()
    host.messageBus.connect(disposable).subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun selectionChanged(event: FileEditorManagerEvent) {
        contexts.add("project: ${accessContext()}")
      }
    })
    setup.workspace.messageBus.connect(disposable).subscribe(FileEditorManagerListener.WORKSPACE_FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun selectionChanged(event: FileEditorManagerEvent) {
        contexts.add("workspace: ${accessContext()}")
      }
    })

    setup.hostManager.open(EditorOpenRequest(a, EditorTabActivation.FOCUS))
    waitUntil(timeout = 5.seconds) { contexts.any { it.startsWith("workspace") } }

    assertThat(contexts).containsExactly("project: EDT, write intent", "workspace: EDT, write intent")
  }

  @Test
  fun `a move between two projects deselects and selects one editor each and clears the flow of the old project`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val host = setup.hostProject
    val member = setup.memberProject
    val a = setup.createFile(host, "a.txt")
    val b = setup.createFile(member, "b.txt")
    val c = setup.createFile(member, "c.txt")
    val notifications = registerRecordingEditors(disposable, setOf(a, b, c))
    val workspaceSelection = mutableListOf<VirtualFile?>()
    setup.workspace.messageBus.connect(disposable).subscribe(FileEditorManagerListener.WORKSPACE_FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun selectionChanged(event: FileEditorManagerEvent) {
        workspaceSelection.add(event.newFile)
      }
    })
    // the editor of a new tab gets `selectNotify` from its composite too, so the switch goes to a tab that is open already
    setup.memberManager.open(EditorOpenRequest(b, EditorTabActivation.FOCUS))
    setup.memberManager.open(EditorOpenRequest(c, EditorTabActivation.FOCUS))
    setup.activate(member)
    waitUntil(timeout = 5.seconds) { workspaceSelection.lastOrNull() == c }
    setup.hostManager.open(EditorOpenRequest(a, EditorTabActivation.FOCUS))
    setup.activate(host)
    waitUntil(timeout = 5.seconds) { workspaceSelection.lastOrNull() == a }
    notifications.clear()

    setup.memberManager.open(EditorOpenRequest(b, EditorTabActivation.FOCUS))
    setup.activate(member)
    waitUntil(timeout = 5.seconds) { workspaceSelection.lastOrNull() == b }

    assertThat(notifications).containsExactly("deselect a.txt", "select b.txt")
    waitUntil("The flow of the host must follow the workspace selection", timeout = 5.seconds) {
      setup.hostManager.selectedEditorFlow.value == null
    }
    assertThat(setup.memberManager.selectedEditorFlow.value?.file).isEqualTo(b)
  }

  @Test
  fun `a switch of the active project with no tab change gives the selection of the shown tree`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val host = setup.hostProject
    val member = setup.memberProject
    val a = setup.createFile(host, "a.txt")
    val b = setup.createFile(member, "b.txt")
    val workspaceSelection = mutableListOf<String>()
    setup.workspace.messageBus.connect(disposable).subscribe(FileEditorManagerListener.WORKSPACE_FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun selectionChanged(event: FileEditorManagerEvent) {
        workspaceSelection.add("${event.oldFile?.name} -> ${event.newFile?.name}")
      }
    })
    setup.hostManager.open(EditorOpenRequest(a, EditorTabActivation.FOCUS))
    setup.memberManager.open(EditorOpenRequest(b, EditorTabActivation.FOCUS))
    setup.activate(member)
    waitUntil(timeout = 5.seconds) { workspaceSelection.lastOrNull() == "a.txt -> b.txt" }
    workspaceSelection.clear()

    for ((project, file) in listOf(host to a, member to b, host to a)) {
      val other = if (file == a) b else a
      setup.activate(project)
      waitUntil("The workspace selection must follow the active project ${project.name}", timeout = 5.seconds) {
        workspaceSelection.lastOrNull() == "${other.name} -> ${file.name}"
      }
      val manager = setup.managerOf(project)
      assertThat(setup.workspaceManager.selectedComposite?.file).describedAs("the getter").isEqualTo(file)
      assertThat(setup.workspaceManager.selectedCompositeFlow.value?.file).describedAs("the flow").isEqualTo(file)
      assertThat(manager.selectedEditorFlow.value?.file).describedAs("the flow of the project").isEqualTo(file)
      assertThat(withContext(Dispatchers.Default) { manager.currentFile }).describedAs("the background read").isEqualTo(file)
      assertThat(withContext(Dispatchers.Default) { setup.managerOf(if (project === host) member else host).currentFile })
        .describedAs("the background read of the other project")
        .isNull()
    }
    assertThat(workspaceSelection).containsExactly("b.txt -> a.txt", "a.txt -> b.txt", "b.txt -> a.txt")
  }

  @Test
  fun `the selection chain does not notify the editor of a disposed project`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val member = setup.memberProject
    val b = setup.createFile(member, "b.txt")
    val notifications = registerRecordingEditors(disposable, setOf(b))
    setup.memberManager.open(EditorOpenRequest(b, EditorTabActivation.FOCUS))
    val composite = checkNotNull(setup.memberManager.getComposite(b)) { "No composite of $b" }
    composite.waitForAvailable()
    val state = SelectionState(composite, checkNotNull(composite.selectedWithProvider) { "No selected editor of $b" })
    ProjectManagerEx.getInstanceEx().forceCloseProjectAsync(member, save = false)
    notifications.clear()

    val selection = MutableSharedFlow<SelectionState?>()
    val published = mutableListOf<EditorComposite?>()
    val chain = launch(Dispatchers.Default) {
      collectEditorSelectionChanges(selection) { _, newState -> published.add(newState?.composite) }
    }
    selection.subscriptionCount.first { it > 0 }
    selection.emit(null)
    selection.emit(state)
    waitUntil(timeout = 5.seconds) { composite in published }
    chain.cancel()

    assertThat(notifications).isEmpty()
  }

  private fun accessContext(): String {
    val thread = if (EDT.isCurrentThreadEdt()) "EDT" else "not EDT"
    val lock = if (ApplicationManager.getApplication().isWriteIntentLockAcquired) "write intent" else "no write intent"
    return "$thread, $lock"
  }

  /** Registers an editor of each file of [files]. Each editor adds its `selectNotify` and `deselectNotify` calls to the result. */
  private fun registerRecordingEditors(disposable: Disposable, files: Set<VirtualFile>): MutableList<String> {
    val notifications = mutableListOf<String>()
    FileEditorProviderBean.EP_NAME.point.registerExtension(FileEditorProviderBean(RecordingProvider(files, notifications)), disposable)
    return notifications
  }

  private class RecordingProvider(private val files: Set<VirtualFile>, private val notifications: MutableList<String>) : FileEditorProvider, DumbAware {
    override fun accept(project: Project, file: VirtualFile): Boolean = file in files

    override fun acceptRequiresReadAction(): Boolean = false

    override fun createEditor(project: Project, file: VirtualFile): FileEditor = RecordingEditor(file, notifications)

    override fun getEditorTypeId(): String = "workspace-selection-recording"

    override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.HIDE_DEFAULT_EDITOR
  }

  private class RecordingEditor(private val file: VirtualFile, private val notifications: MutableList<String>) : UserDataHolderBase(), FileEditor {
    private val component = JPanel()

    override fun selectNotify() {
      notifications.add("select ${file.name}")
    }

    override fun deselectNotify() {
      notifications.add("deselect ${file.name}")
    }

    override fun getComponent(): JComponent = component

    override fun getPreferredFocusedComponent(): JComponent = component

    override fun getName(): String = "recording"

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
