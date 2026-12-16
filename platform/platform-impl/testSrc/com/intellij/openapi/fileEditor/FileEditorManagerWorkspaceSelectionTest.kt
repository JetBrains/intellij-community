// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.impl.SelectionState
import com.intellij.openapi.fileEditor.workspace.impl.WorkspaceFileEditorManagerImpl
import com.intellij.openapi.fileEditor.workspace.impl.collectEditorSelectionChanges
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectWorkspaceFixture
import com.intellij.util.ui.EDT
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.beans.PropertyChangeListener
import java.util.concurrent.CopyOnWriteArrayList
import javax.swing.JComponent
import javax.swing.JPanel
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** The selection events of the workspace manager with two real project managers. */
@TestApplication
@Suppress("DEPRECATION")
internal class FileEditorManagerWorkspaceSelectionTest {
  private val fixture = projectWorkspaceFixture("lib")

  @Test
  fun `a move between two projects gives two filtered events`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val host = setup.hostProject
    val member = setup.members[0]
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

    setup.hostFileEditorManager.open(EditorOpenRequest(a, EditorTabActivation.FOCUS))
    waitUntil(timeout = 5.seconds) { "workspace of host: null -> a.txt" in events }
    events.clear()

    setup.memberFileEditorManagers[0].open(EditorOpenRequest(b, EditorTabActivation.FOCUS))
    setup.activate(member)
    waitUntil(timeout = 5.seconds) { events.any { it.startsWith("workspace of") } }

    assertThat(events).containsExactly(
      "host: a.txt -> null",
      "lib: null -> b.txt",
      "workspace of lib: a.txt -> b.txt",
    )
    assertThat(setup.hostFileEditorManager.selectedEditor).isNull()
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

    setup.hostFileEditorManager.open(EditorOpenRequest(a, EditorTabActivation.FOCUS))
    waitUntil(timeout = 5.seconds) { contexts.any { it.startsWith("workspace") } }

    assertThat(contexts).containsExactly("project: EDT, write intent", "workspace: EDT, write intent")
  }

  @Test
  fun `a move between two projects deselects and selects one editor each and clears the flow of the old project`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val host = setup.hostProject
    val member = setup.members[0]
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
    setup.memberFileEditorManagers[0].open(EditorOpenRequest(b, EditorTabActivation.FOCUS))
    setup.memberFileEditorManagers[0].open(EditorOpenRequest(c, EditorTabActivation.FOCUS))
    setup.activate(member)
    waitUntil(timeout = 5.seconds) { workspaceSelection.lastOrNull() == c }
    setup.hostFileEditorManager.open(EditorOpenRequest(a, EditorTabActivation.FOCUS))
    setup.activate(host)
    waitUntil(timeout = 5.seconds) { workspaceSelection.lastOrNull() == a }
    notifications.clear()

    setup.memberFileEditorManagers[0].open(EditorOpenRequest(b, EditorTabActivation.FOCUS))
    setup.activate(member)
    waitUntil(timeout = 5.seconds) { workspaceSelection.lastOrNull() == b }

    assertThat(notifications).containsExactly("deselect a.txt", "select b.txt")
    waitUntil("The flow of the host must follow the workspace selection", timeout = 5.seconds) {
      setup.hostFileEditorManager.selectedEditorFlow.value == null
    }
    assertThat(setup.memberFileEditorManagers[0].selectedEditorFlow.value?.file).isEqualTo(b)
  }

  @Test
  fun `a switch of the active project with no tab change keeps the selection of the one tree`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val host = setup.hostProject
    val member = setup.members[0]
    val a = setup.createFile(host, "a.txt")
    val b = setup.createFile(member, "b.txt")
    val workspaceSelection = mutableListOf<String>()
    setup.workspace.messageBus.connect(disposable).subscribe(FileEditorManagerListener.WORKSPACE_FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun selectionChanged(event: FileEditorManagerEvent) {
        workspaceSelection.add("${event.oldFile?.name} -> ${event.newFile?.name}")
      }
    })
    setup.hostFileEditorManager.open(EditorOpenRequest(a, EditorTabActivation.FOCUS))
    setup.memberFileEditorManagers[0].open(EditorOpenRequest(b, EditorTabActivation.FOCUS))
    waitUntil(timeout = 5.seconds) { workspaceSelection.lastOrNull() == "a.txt -> b.txt" }
    workspaceSelection.clear()

    for (project in listOf(host, member, host)) {
      setup.activate(project)
      withContext(Dispatchers.Default) {}
      assertThat(setup.workspaceFileEditorManager.selectedComposite?.file).describedAs("the getter").isEqualTo(b)
      assertThat(setup.workspaceFileEditorManager.selectedCompositeFlow.value?.file).describedAs("the flow").isEqualTo(b)
      assertThat(setup.memberFileEditorManagers[0].selectedEditorFlow.value?.file).describedAs("the flow of the member").isEqualTo(b)
      assertThat(withContext(Dispatchers.Default) { setup.memberFileEditorManagers[0].currentFile }).describedAs("the background read").isEqualTo(b)
      assertThat(withContext(Dispatchers.Default) { setup.hostFileEditorManager.currentFile }).describedAs("the background read of the host").isNull()
    }
    assertThat(workspaceSelection).describedAs("one tree has one selected tab, so a project switch changes no selection").isEmpty()
  }

  @Test
  fun `the selection chain does not notify the editor of a disposed project`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val member = setup.members[0]
    val b = setup.createFile(member, "b.txt")
    val notifications = registerRecordingEditors(disposable, setOf(b))
    setup.memberFileEditorManagers[0].open(EditorOpenRequest(b, EditorTabActivation.FOCUS))
    val composite = checkNotNull(setup.memberFileEditorManagers[0].getComposite(b)) { "No composite of $b" }
    composite.waitForAvailable()
    val state = SelectionState(composite, checkNotNull(composite.selectedWithProvider) { "No selected editor of $b" })
    setup.closeMember(member)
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

  @Test
  fun `a closing project loses the selection, and a later editor switch of its tab does not bring it back`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val host = setup.hostProject
    val a = setup.createFile(host, "a.txt")
    registerRecordingEditors(disposable, setOf(a), FileEditorPolicy.PLACE_AFTER_DEFAULT_EDITOR)
    setup.hostFileEditorManager.open(EditorOpenRequest(a, EditorTabActivation.FOCUS))
    val composite = checkNotNull(setup.hostFileEditorManager.getComposite(a)) { "No composite of $a" }
    composite.waitForAvailable()
    val workspaceManager = setup.workspaceFileEditorManager as WorkspaceFileEditorManagerImpl
    waitUntil(timeout = 5.seconds) { workspaceManager.editorSelectionFlow.value?.composite === composite }

    // the close of the host keeps its tabs, so the tab of `a` stays the selected tab of the tree
    workspaceManager.memberClosing(host)
    waitUntil(timeout = 5.seconds) { workspaceManager.editorSelectionFlow.value == null }
    composite.setSelectedEditor(composite.allEditorsWithProviders.first { it.fileEditor is RecordingEditor })
    waitUntil(timeout = 5.seconds) { composite.selectedEditor is RecordingEditor }
    // the derivation of the selection runs on a background thread
    withContext(Dispatchers.Default) { delay(200.milliseconds) }

    assertThat(workspaceManager.selectedCompositeFlow.value).isNull()
    assertThat(workspaceManager.editorSelectionFlow.value).isNull()
  }

  @Test
  fun `a background read of the selected editor logs no warning`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val a = setup.createFile(setup.hostProject, "a.txt")
    setup.hostFileEditorManager.open(EditorOpenRequest(a, EditorTabActivation.FOCUS))
    waitUntil(timeout = 5.seconds) { setup.workspaceFileEditorManager.selectedCompositeFlow.value?.file == a }
    val warnings = CopyOnWriteArrayList<String>()
    val processor = object : LoggedErrorProcessor() {
      override fun processWarn(category: String, message: String, t: Throwable?): Boolean {
        if (message.startsWith("Requesting getCurrentWindow() on BGT")) {
          warnings.add(message)
        }
        return super.processWarn(category, message, t)
      }
    }

    val editor = LoggedErrorProcessor.executeWith(processor).use {
      withContext(Dispatchers.Default) { setup.hostFileEditorManager.selectedEditor }
    }

    assertThat(editor?.file).isEqualTo(a)
    assertThat(warnings).isEmpty()
  }

  private fun accessContext(): String {
    val thread = if (EDT.isCurrentThreadEdt()) "EDT" else "not EDT"
    val lock = if (ApplicationManager.getApplication().isWriteIntentLockAcquired) "write intent" else "no write intent"
    return "$thread, $lock"
  }

  /**
   * Registers an editor of each file of [files] with [policy]. Each editor adds its `selectNotify` and `deselectNotify` calls
   * to the result.
   */
  private fun registerRecordingEditors(
    disposable: Disposable,
    files: Set<VirtualFile>,
    policy: FileEditorPolicy = FileEditorPolicy.HIDE_DEFAULT_EDITOR,
  ): MutableList<String> {
    val notifications = mutableListOf<String>()
    FileEditorProviderBean.EP_NAME.point.registerExtension(FileEditorProviderBean(RecordingProvider(files, notifications, policy)), disposable)
    return notifications
  }

  private class RecordingProvider(
    private val files: Set<VirtualFile>,
    private val notifications: MutableList<String>,
    private val policy: FileEditorPolicy,
  ) : FileEditorProvider, DumbAware {
    override fun accept(project: Project, file: VirtualFile): Boolean = file in files

    override fun acceptRequiresReadAction(): Boolean = false

    override fun createEditor(project: Project, file: VirtualFile): FileEditor = RecordingEditor(file, notifications)

    override fun getEditorTypeId(): String = "workspace-selection-recording"

    override fun getPolicy(): FileEditorPolicy = policy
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
