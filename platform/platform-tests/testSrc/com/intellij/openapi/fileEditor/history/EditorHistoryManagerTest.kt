// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.history

import com.intellij.diagnostic.ThreadDumper
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.writeIntentReadAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.FileEditorStateLevel
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.impl.PsiAwareFileEditorManagerImpl
import com.intellij.openapi.fileEditor.impl.overrideFileEditorManagerImplementation
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.project.stateStore
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.common.publishHeapDump
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.executeSomeCoroutineTasksAndDispatchAllInvocationEvents
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.util.io.write
import com.intellij.util.ref.GCWatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Fail.fail
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

@TestApplication
class EditorHistoryManagerTest {
  @TempDir
  lateinit var tempDir: Path

  @TestDisposable
  lateinit var disposable: Disposable

  @Test
  fun deletingFileClosesTabAfterDeletionAndKeepsEditorState() {
    val dir = tempDir.toRealPath().resolve("foo")
    val file = dir.resolve("some.txt")
    file.write((0..9).joinToString("\n") { "line$it" })

    val virtualFile = StandardFileSystems.local().refreshAndFindFileByPath(file.invariantSeparatorsPathString)!!
    overrideFileEditorManagerImplementation(PsiAwareFileEditorManagerImpl::class.java, disposable)
    runBlocking {
      val projectManager = ProjectManagerEx.getInstanceEx()
      val project = projectManager.openProject(dir, createTestOpenProjectOptions())!!
      try {
        val historyManager = EditorHistoryManager.getInstance(project)
        withContext(Dispatchers.EDT) {
          val fileEditorManager = FileEditorManager.getInstance(project)
          var fileValidWhenClosed: Boolean? = null
          project.messageBus.connect(project).subscribe(
            FileEditorManagerListener.Before.FILE_EDITOR_MANAGER,
            object : FileEditorManagerListener.Before {
              override fun beforeFileClosed(source: FileEditorManager, file: VirtualFile) {
                fileValidWhenClosed = file.isValid
              }
            },
          )

          val editor = writeIntentReadAction {
            val editor = fileEditorManager.openTextEditor(OpenFileDescriptor(project, virtualFile), false)!!
            EditorTestUtil.waitForLoading(editor)
            editor
          }
          executeSomeCoroutineTasksAndDispatchAllInvocationEvents(project)

          val editorWithProvider = (fileEditorManager as FileEditorManagerEx).getSelectedEditorWithProvider(virtualFile)!!
          val provider = editorWithProvider.provider
          val initialState = requireNotNull(historyManager.getState(virtualFile, provider))
          val expectedState = writeIntentReadAction {
            editor.caretModel.moveToOffset(editor.document.getLineStartOffset(8) + 3)
            val state = editorWithProvider.fileEditor.getState(FileEditorStateLevel.FULL)
            (fileEditorManager as FileEditorManagerImpl).scheduleCloseFilesOnDeletion(virtualFile)
            VfsTestUtil.deleteFile(virtualFile)

            assertThat(virtualFile.isValid).isFalse()
            assertThat(fileEditorManager.isFileOpen(virtualFile)).isTrue()
            state
          }

          executeSomeCoroutineTasksAndDispatchAllInvocationEvents(project)
          assertThat(fileEditorManager.isFileOpen(virtualFile)).isFalse()
          assertThat(fileValidWhenClosed).isFalse()
          val actualState = requireNotNull(historyManager.getState(virtualFile, provider))
          assertThat(expectedState.canBeMergedWith(actualState, FileEditorStateLevel.NAVIGATION)).isTrue()
          assertThat(initialState.canBeMergedWith(actualState, FileEditorStateLevel.NAVIGATION)).isFalse()
        }
      }
      finally {
        projectManager.forceCloseProjectAsync(project)
      }
    }
  }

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
