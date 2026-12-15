// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.history

import com.intellij.diagnostic.ThreadDumper
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.writeIntentReadAction
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorProviderBean
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.MockFileEditorProvider
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.impl.PsiAwareFileEditorManagerImpl
import com.intellij.openapi.fileEditor.impl.overrideFileEditorManagerImplementation
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.util.JDOMUtil
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.project.stateStore
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.common.publishHeapDump
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.util.io.write
import com.intellij.util.ref.GCWatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Fail.fail
import org.jdom.Element
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.time.Duration.Companion.minutes

@TestApplication
class EditorHistoryManagerTest {
  @TempDir
  lateinit var tempDir: Path

  @TestDisposable
  lateinit var disposable: Disposable

  @Test
  fun savingStateForNotOpenedEditors() {
    val dir = tempDir.toRealPath().resolve("foo")
    val file = dir.resolve("some.txt")
    file.write("first line\nsecond line")

    val virtualFile = StandardFileSystems.local().refreshAndFindFileByPath(file.invariantSeparatorsPathString)!!
    overrideFileEditorManagerImplementation(PsiAwareFileEditorManagerImpl::class.java, disposable)
    runBlocking {
      openProjectPerformTaskCloseProject(dir) { project ->
        val fileEditorManager = FileEditorManager.getInstance(project)
        val editor = fileEditorManager.openTextEditor(OpenFileDescriptor(project, virtualFile), false)!!
        try {
          EditorTestUtil.waitForLoading(editor)
          EditorTestUtil.addFoldRegion(editor, 15, 16, ".", true)
        }
        finally {
          fileEditorManager.closeFile(virtualFile)
        }
      }
      val threadDumpBefore = ThreadDumper.dumpThreadsToString()

      fun createWatcher() = GCWatcher.tracking(FileDocumentManager.getInstance().getCachedDocument(virtualFile))
      createWatcher().ensureCollected()

      val document = FileDocumentManager.getInstance().getCachedDocument(virtualFile)
      if (document != null) {
        fail<Any>("Document wasn't collected, see heap dump at ${
          publishHeapDump(EditorHistoryManagerTest::class.java.name)
        }")
        System.err.println("Keeping a reference to the document: $document")
        System.err.println(threadDumpBefore)
      }
      openProjectPerformTaskCloseProject(dir) { }
      openProjectPerformTaskCloseProject(dir) { project ->
        val newEditor = FileEditorManager.getInstance(project).openTextEditor(OpenFileDescriptor(project, virtualFile), false)!!
        EditorTestUtil.waitForLoading(newEditor)
        assertThat(newEditor.foldingModel.allFoldRegions.contentToString()).isEqualTo("[FoldRegion +(15:16), placeholder='.']")
      }
    }
  }

  @Test
  fun `blocking open on EDT loads the history off EDT`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
    overrideFileEditorManagerImplementation(PsiAwareFileEditorManagerImpl::class.java, disposable)
    val probe = HistoryLoadProbe()
    val dir = saveHistoryWith(probe)
    val file = StandardFileSystems.local().refreshAndFindFileByPath(dir.resolve("some.txt").invariantSeparatorsPathString)!!
    openProjectWithUnloadedHistory(dir) { project ->
      withContext(Dispatchers.EDT) {
        val manager = FileEditorManagerEx.getInstanceEx(project)
        assertThat(manager.openBlocking(EditorOpenRequest(file, EditorTabActivation.FOCUS)).allEditors).isNotEmpty()
        manager.closeFile(file)
      }
    }
    assertThat(probe.loadedOnEdt).containsExactly(false)
  }

  /** Saves a history with one entry of [probe] in a new project, and returns the directory of the project. */
  private suspend fun saveHistoryWith(probe: HistoryLoadProbe): Path {
    FileEditorProviderBean.EP_NAME.point.registerExtension(FileEditorProviderBean(probe), disposable)
    val dir = tempDir.toRealPath().resolve("probe")
    val file = dir.resolve("some.txt")
    file.write("text")
    val url = VfsUtilCore.pathToUrl(file.invariantSeparatorsPathString)
    openProjectPerformTaskCloseProject(dir) { project ->
      EditorHistoryManager.getInstance(project).loadState(JDOMUtil.load(
        """<state><entry file="$url"><provider editor-type-id="$HISTORY_LOAD_PROBE_ID"/></entry></state>"""
      ))
    }
    probe.loadedOnEdt.clear()
    return dir
  }
}

private const val HISTORY_LOAD_PROBE_ID = "history-load-probe"

/** Records the thread of each history load. `EditorHistoryManager.loadState` reads the state of each saved provider. */
private class HistoryLoadProbe : MockFileEditorProvider(editorTypeId = HISTORY_LOAD_PROBE_ID) {
  val loadedOnEdt = CopyOnWriteArrayList<Boolean>()

  override fun accept(project: Project, file: VirtualFile): Boolean = false

  override fun readState(sourceElement: Element, project: Project, file: Lazy<VirtualFile?>): FileEditorState {
    loadedOnEdt.add(ApplicationManager.getApplication().isDispatchThread)
    return FileEditorState.INSTANCE
  }
}

/** Opens the project of [projectDir], whose history is saved and not loaded, for [task]. */
private suspend fun openProjectWithUnloadedHistory(projectDir: Path, task: suspend (Project) -> Unit) {
  val projectManager = ProjectManagerEx.getInstanceEx()
  val project = projectManager.openProject(projectDir, createTestOpenProjectOptions())!!
  try {
    assertThat(project.serviceIfCreated<EditorHistoryManager>())
      .describedAs("the test needs a project whose history is not loaded")
      .isNull()
    task(project)
  }
  finally {
    projectManager.forceCloseProjectAsync(project)
  }
}

private suspend fun openProjectPerformTaskCloseProject(projectDir: Path, task: (Project) -> Unit) {
  val projectManager = ProjectManagerEx.getInstanceEx()
  val project = projectManager.openProject(projectDir, createTestOpenProjectOptions())!!
  val historyManager = EditorHistoryManager.getInstance(project)
  try {
    withContext(Dispatchers.EDT) {
      writeIntentReadAction {
        task(project)
        project.stateStore.saveComponent(historyManager)
      }
    }
  }
  finally {
    projectManager.forceCloseProjectAsync(project)
  }
}
