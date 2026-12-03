// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.history

import com.intellij.mock.Mock
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.application.writeIntentReadAction
import com.intellij.openapi.command.CommandEvent
import com.intellij.openapi.command.CommandListener
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorComposite
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.FileEditorStateLevel
import com.intellij.openapi.fileEditor.ex.FileEditorWithProvider
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.history.PlaceInfo as HistoryPlaceInfo
import com.intellij.openapi.fileEditor.history.RecentPlacesListener as HistoryPlacesListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.twoProjectWorkspaceFixture
import com.intellij.testFramework.replaceService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Files

@TestApplication
internal class WorkspaceDocumentHistoryTest {
  @TestDisposable
  private lateinit var disposable: Disposable

  private val workspaceFixture = twoProjectWorkspaceFixture()
  private val projectCFixture = projectFixture()
  private val pathFixture = tempPathFixture()

  /** The host of the workspace. */
  private val projectA: Project
    get() = workspaceFixture.get().hostProject

  /** The member of the workspace. */
  private val projectB: Project
    get() = workspaceFixture.get().memberProject

  /** A project of another workspace. */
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

  @Test
  fun `the project history of each member gives the places of the workspace`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    withHistory { history, _, _ ->
      activate(projectA)
      makeNavigationChange(projectA, NamedState("next"))

      assertThat(IdeDocumentHistory.getInstance(projectA)).isInstanceOf(IdeDocumentHistoryImpl::class.java)
      assertThat(IdeDocumentHistory.getInstance(projectB).getBackPlaces()).isEqualTo(history.getBackPlaces())
    }
  }

  @Test
  fun `one back order for two members`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    withHistory { history, _, _ ->
      activate(projectA)
      makeNavigationChange(projectA, NamedState("next"))
      activate(projectB)
      makeNavigationChange(projectB, NamedState("last"))

      assertThat(history.getBackPlaces().map { it.project }).containsExactly(projectA, projectB)
      assertThat(history.getBackPlaces().map { it.navigationState.toString() }).containsExactly("start", "next")
    }
  }

  @Test
  fun `back to a place of B runs the command of B and opens with the manager of B`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    withHistory { history, memberA, memberB ->
      activate(projectB)
      makeNavigationChange(projectB, NamedState("next"))
      activate(projectA)

      history.back(projectA)

      assertThat(memberB.commands).isEqualTo(1)
      assertThat(memberB.opens).containsExactly(file)
      assertThat(memberA.commands).isZero()
      assertThat(memberA.opens).isEmpty()
    }
  }

  @Test
  fun `the place events go on the bus of the project of the place`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    withHistory { _, _, _ ->
      val addedInA = recordAddedPlaces(projectA)
      val addedInB = recordAddedPlaces(projectB)
      activate(projectB)

      makeNavigationChange(projectB, NamedState("next"))

      assertThat(addedInA).isEmpty()
      assertThat(addedInB.map { it.project }).containsExactly(projectB)
    }
  }

  @Test
  fun `a place of a closed member leaves the back places`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    withHistory { history, _, _ ->
      activate(projectA)
      makeNavigationChange(projectA, NamedState("next"))
      activate(projectB)
      makeNavigationChange(projectB, NamedState("last"))
      assertThat(history.getBackPlaces().map { it.project }).contains(projectB)

      closeProjectB()
      history.removeInvalidFilesFromStacks()

      assertThat(history.getBackPlaces().map { it.project }).containsExactly(projectA)
    }
  }

  @Test
  fun `a command of a project of another workspace takes no change place from the focus`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val changedFile = withContext(Dispatchers.IO) {
      val path = Files.writeString(pathFixture.get().resolve("changed.txt"), "text")
      LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)!!
    }
    withHistory { history, _, _ ->
      activate(projectA)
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
  fun `a place of a closed member opens in no member`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    withHistory { history, memberA, _ ->
      activate(projectB)
      makeNavigationChange(projectB, NamedState("next"))
      val placeOfB = history.getBackPlaces().single { it.project == projectB }
      activate(projectA)

      closeProjectB()
      history.gotoPlaceInfo(placeOfB, false)

      assertThat(memberA.opens).isEmpty()
    }
  }

  /**
   * Runs [action] with the history of the workspace and the recorders of the projects A and B.
   * Each recorder replaces the [FileEditorManager] service of its project.
   */
  private suspend fun withHistory(action: suspend (WorkspaceDocumentHistory, RecordingEditorManager, RecordingEditorManager) -> Unit) {
    val history = WorkspaceDocumentHistory.getInstance(projectA)
    action(history, createRecorder(projectA), createRecorder(projectB))
  }

  private fun createRecorder(project: Project): RecordingEditorManager {
    val manager = RecordingEditorManager()
    project.replaceService(FileEditorManager::class.java, manager, disposable)
    ApplicationManager.getApplication().messageBus.connect(disposable).subscribe(CommandListener.TOPIC, object : CommandListener {
      override fun commandStarted(event: CommandEvent) {
        if (event.project === project) {
          manager.commands++
        }
      }
    })
    return manager
  }

  private fun activate(project: Project) {
    workspaceFixture.get().activate(project)
  }

  private suspend fun closeProjectB() {
    ProjectManagerEx.getInstanceEx().forceCloseProjectAsync(projectB, save = false)
  }

  private fun makeNavigationChange(project: Project, newState: FileEditorState) {
    val history = WorkspaceDocumentHistory.getInstance(project)
    history.onCommandStarted(null)
    history.onSelectionChanged()
    history.onCommandFinished(project, null)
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
   * A file editor manager that selects the editor of the test. It records each open and each command of its project.
   */
  private inner class RecordingEditorManager : Mock.MyFileEditorManager() {
    var commands = 0

    /** The file of each open. */
    val opens = ArrayList<VirtualFile>()

    override val currentFile: VirtualFile
      get() = file

    override fun getSelectedEditorWithProvider(file: VirtualFile): FileEditorWithProvider = FileEditorWithProvider(editor, provider)

    override fun openBlocking(request: EditorOpenRequest): FileEditorComposite {
      opens.add(request.file)
      return FileEditorComposite.fromPair(Pair(arrayOf<FileEditor>(editor), arrayOf<FileEditorProvider>(provider)))
    }

    override fun getProvider(editor: FileEditor): FileEditorProvider = provider
  }

  private class NamedState(private val name: String) : FileEditorState {
    override fun canBeMergedWith(otherState: FileEditorState, level: FileEditorStateLevel): Boolean = false

    override fun toString(): String = name
  }
}
