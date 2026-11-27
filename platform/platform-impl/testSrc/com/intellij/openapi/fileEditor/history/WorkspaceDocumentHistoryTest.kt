// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.history

import com.intellij.mock.Mock
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.application.writeIntentReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.ComponentManagerEx
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorComposite
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.FileEditorStateLevel
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.ex.FileEditorWithProvider
import com.intellij.openapi.fileEditor.history.PlaceInfo as HistoryPlaceInfo
import com.intellij.openapi.fileEditor.history.RecentPlacesListener as HistoryPlacesListener
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.FileEditorOpenOptions
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.workspace.workspace
import com.intellij.platform.util.coroutines.childScope
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Files

@TestApplication
internal class WorkspaceDocumentHistoryTest {
  @TestDisposable
  private lateinit var disposable: Disposable

  private val projectAFixture = projectFixture()
  private val projectBFixture = projectFixture()
  private val projectCFixture = projectFixture()
  private val pathFixture = tempPathFixture()

  private val projectA: Project
    get() = projectAFixture.get()

  private val projectB: Project
    get() = projectBFixture.get()

  private val projectC: Project
    get() = projectCFixture.get()

  private val file = Mock.MyVirtualFile()
  private val provider = object : Mock.MyFileEditorProvider() {
    override fun getEditorTypeId(): String = "EditorType"
  }
  private var editorState: FileEditorState = NamedState("start")
  private val editor = object : Mock.MyFileEditor() {
    override fun getState(level: FileEditorStateLevel): FileEditorState = editorState

    override fun setState(state: FileEditorState) {
      editorState = state
    }

    override fun getFile(): VirtualFile = this@WorkspaceDocumentHistoryTest.file
  }

  /**
   * The active project of the frame that the history of a case reads.
   */
  private var activeProject: Project? = null

  @Test
  fun `getInstance gives the executor of the project`() {
    val executor = IdeDocumentHistory.getInstance(projectA)

    assertThat(executor).isInstanceOf(IdeDocumentHistoryImpl::class.java)
    assertThat(projectA.workspace.service<WorkspaceDocumentHistory>().executorOf(projectA)).isSameAs(executor)
  }

  @Test
  fun `one back order for two members`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    withHistory { history, executorA, executorB ->
      activeProject = projectA
      makeNavigationChange(executorA, NamedState("next"))
      activeProject = projectB
      makeNavigationChange(executorB, NamedState("last"))

      assertThat(history.getBackPlaces().map { it.project }).containsExactly(projectA, projectB)
      assertThat(history.getBackPlaces().map { it.navigationState.toString() }).containsExactly("start", "next")
    }
  }

  @Test
  fun `back to a place of B runs the command of B and opens with the manager of B`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    withHistory { history, executorA, executorB ->
      activeProject = projectB
      makeNavigationChange(executorB, NamedState("next"))
      activeProject = projectA

      history.back(executorA)

      assertThat(executorB.commands).isEqualTo(1)
      assertThat(executorB.opens).containsExactly(file)
      assertThat(executorA.commands).isZero()
      assertThat(executorA.opens).isEmpty()
    }
  }

  @Test
  fun `the place events go on the bus of the project of the place`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    withHistory { _, _, executorB ->
      val addedInA = recordAddedPlaces(projectA)
      val addedInB = recordAddedPlaces(projectB)
      activeProject = projectB

      makeNavigationChange(executorB, NamedState("next"))

      assertThat(addedInA).isEmpty()
      assertThat(addedInB.map { it.project }).containsExactly(projectB)
    }
  }

  @Test
  fun `a place of an unregistered member leaves the back places`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    withHistory { history, executorA, executorB ->
      activeProject = projectA
      makeNavigationChange(executorA, NamedState("next"))
      activeProject = projectB
      makeNavigationChange(executorB, NamedState("last"))
      assertThat(history.getBackPlaces().map { it.project }).contains(projectB)

      history.unregister(executorB)
      history.removeInvalidFilesFromStacks()

      assertThat(history.getBackPlaces().map { it.project }).containsExactly(projectA)
    }
  }

  @Test
  fun `a command of a project with no executor takes no change place from the focus`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val changedFile = withContext(Dispatchers.IO) {
      val path = Files.writeString(pathFixture.get().resolve("changed.txt"), "text")
      LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)!!
    }
    withHistory { history, _, _ ->
      activeProject = projectA
      // the history gets the command of the application bus with the project of the command
      writeIntentReadAction {
        val document = FileDocumentManager.getInstance().getDocument(changedFile)!!
        WriteCommandAction.runWriteCommandAction(projectC) {
          document.insertString(0, "change ")
        }
        FileDocumentManager.getInstance().saveDocument(document)
      }

      assertThat(history.isNavigatePreviousChangeAvailable()).isFalse()
      assertThat(history.getChangedFiles()).isEmpty()
    }
  }

  @Test
  fun `a place of a member with no executor is opened by no executor`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    withHistory { history, executorA, executorB ->
      activeProject = projectB
      makeNavigationChange(executorB, NamedState("next"))
      val placeOfB = history.getBackPlaces().single { it.project == projectB }
      activeProject = projectA

      history.unregister(executorB)
      history.gotoPlaceInfo(placeOfB, false)

      assertThat(executorA.opens).isEmpty()
    }
  }

  /**
   * Runs [action] with a new history of project A and the executors of the projects A and B. The history ends after [action].
   */
  private suspend fun withHistory(action: suspend (WorkspaceDocumentHistory, RecordingExecutor, RecordingExecutor) -> Unit) {
    val scope = (projectA as ComponentManagerEx).getCoroutineScope().childScope("WorkspaceDocumentHistoryTest")
    try {
      val history = WorkspaceDocumentHistory(scope, projectA) { activeProject }
      val executorA = createExecutor(projectA, history)
      val executorB = createExecutor(projectB, history)
      action(history, executorA, executorB)
    }
    finally {
      activeProject = null
      scope.cancel()
    }
  }

  private fun createExecutor(project: Project, history: WorkspaceDocumentHistory): RecordingExecutor {
    val executor = RecordingExecutor(project, history)
    Disposer.register(disposable, executor)
    return executor
  }

  private fun makeNavigationChange(executor: RecordingExecutor, newState: FileEditorState) {
    executor.onCommandStarted(null)
    executor.onSelectionChanged()
    executor.onCommandFinished(executor.executorProject, null)
    editorState = newState
  }

  private fun recordAddedPlaces(project: Project): List<HistoryPlaceInfo> {
    val added = ArrayList<HistoryPlaceInfo>()
    project.messageBus.connect(disposable).subscribe(HistoryPlacesListener.TOPIC, object : HistoryPlacesListener {
      override fun recentPlaceAdded(place: HistoryPlaceInfo, isChanged: Boolean, groupId: Any?) {
        added.add(place)
      }
    })
    return added
  }

  /**
   * An executor that records each command and each open. Each place that it gives has its project.
   */
  private inner class RecordingExecutor(val executorProject: Project, history: WorkspaceDocumentHistory)
    : IdeDocumentHistoryImpl(executorProject, history) {
    var commands = 0
      private set

    /** The file of each open of the file editor manager of this executor. */
    val opens = ArrayList<VirtualFile>()

    private val manager = RecordingEditorManager(opens)

    override fun getFileEditorManager(): FileEditorManagerEx = manager

    override fun getSelectedEditor(): FileEditorWithProvider = FileEditorWithProvider(editor, provider)

    override fun createPlaceInfo(fileEditor: FileEditor, fileProvider: FileEditorProvider): HistoryPlaceInfo {
      return HistoryPlaceInfo(
        file = file,
        navigationState = editorState,
        editorTypeId = provider.editorTypeId,
        window = null,
        isPreviewTab = false,
        caretPosition = null,
        timeStamp = -1,
        project = executorProject,
      )
    }

    override fun executeCommand(runnable: Runnable, name: String?, groupId: Any?) {
      commands++
      onCommandStarted(groupId)
      runnable.run()
      onSelectionChanged()
      onCommandFinished(executorProject, groupId)
    }
  }

  private inner class RecordingEditorManager(private val opens: MutableList<VirtualFile>) : Mock.MyFileEditorManager() {
    override fun openFile(file: VirtualFile, window: EditorWindow?, options: FileEditorOpenOptions): FileEditorComposite {
      opens.add(file)
      return FileEditorComposite.fromPair(Pair(arrayOf<FileEditor>(editor), arrayOf<FileEditorProvider>(provider)))
    }

    override fun getProvider(editor: FileEditor): FileEditorProvider = provider
  }

  private class NamedState(private val name: String) : FileEditorState {
    override fun canBeMergedWith(otherState: FileEditorState, level: FileEditorStateLevel): Boolean = false

    override fun toString(): String = name
  }
}
