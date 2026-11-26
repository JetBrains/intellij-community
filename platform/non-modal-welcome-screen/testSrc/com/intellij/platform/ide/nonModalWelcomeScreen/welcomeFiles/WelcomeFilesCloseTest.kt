// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.nonModalWelcomeScreen.welcomeFiles

import com.intellij.ide.IdeBundle
import com.intellij.ide.actions.WelcomeFilesRootType
import com.intellij.ide.actions.saveWelcomeFileAs
import com.intellij.ide.actions.saveWelcomeFilesOnClose
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.ide.scratch.ScratchFileService
import com.intellij.ide.vfs.rpcId
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.fileChooser.FileChooserDialog
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.fileChooser.FileSaverDescriptor
import com.intellij.openapi.fileChooser.FileSaverDialog
import com.intellij.openapi.fileChooser.impl.FileChooserFactoryImpl
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileDocumentSynchronizationVetoer
import com.intellij.openapi.fileEditor.FileEditorManagerKeys
import com.intellij.openapi.fileEditor.FileEditorOpenMode
import com.intellij.openapi.fileEditor.FileEditorOpenRequest
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.impl.tabActions.ALWAYS_SHOW_MODIFIED_MARKER
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.EditorCloseRequest
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileWrapper
import com.intellij.openapi.vfs.limits.FileSizeLimit
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesProvider
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesService
import com.intellij.openapi.wm.ex.ProjectFrameCapability
import com.intellij.openapi.wm.ex.ProjectFrameUiPolicy
import com.intellij.platform.project.projectId
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.fileEditorManagerFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.replaceService
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Component
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import javax.swing.SwingConstants
import kotlin.io.path.createDirectories
import kotlin.io.path.fileSize
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.outputStream
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val LARGE_TEXT_TAIL = "the last line of the large file\n"

/**
 * Checks the Home files of the welcome project: the modified marker on the tab, the Save File action of the tab menu,
 * and the prompts when a tab or the project closes.
 * A test save dialog replaces the real one. It selects no target, so the tests check no copy of a file.
 * A test directory chooser replaces the real one for the save of several files on the project close.
 */
@TestApplication
internal class WelcomeFilesCloseTest {
  @TestDisposable
  lateinit var disposable: Disposable

  private val projectFixture = projectFixture(
    openProjectTask = OpenProjectTask {
      beforeInitTasks += { it.putUserData(FileEditorManagerKeys.ALLOW_IN_LIGHT_PROJECT, true) }
    },
    openAfterCreation = true,
  )
  private val fileEditorManagerFixture = projectFixture.fileEditorManagerFixture()
  private val tempDirFixture = tempPathFixture()

  private val project: Project
    get() = projectFixture.get()

  private val manager: FileEditorManagerImpl
    get() = fileEditorManagerFixture.get()

  private val createdFiles = ArrayList<VirtualFile>()

  @AfterEach
  fun deleteCreatedFiles(): Unit = timeoutRunBlocking {
    edtWriteAction {
      for (file in createdFiles) {
        if (file.isValid) {
          file.delete(this)
        }
      }
    }
  }

  @Test
  fun `cancel keeps the tab and the file`(): Unit = timeoutRunBlocking {
    markAsWelcomeProject(project, disposable)
    val file = createWelcomeFile()
    openAndAwaitMarker(file)
    TestDialogManager.setTestDialog({ Messages.CANCEL }, disposable)

    val closed = withContext(Dispatchers.UiWithModelAccess) {
      manager.closeFileWithChecks(file, manager.currentWindow!!)
    }

    assertFalse(closed)
    assertTrue(withContext(Dispatchers.UiWithModelAccess) { manager.isFileOpen(file) })
    assertTrue(file.isValid)
  }

  @Test
  fun `do not save closes the tab and deletes the file`(): Unit = timeoutRunBlocking {
    markAsWelcomeProject(project, disposable)
    val file = createWelcomeFile()
    openAndAwaitMarker(file)
    TestDialogManager.setTestDialog(TestDialog.NO, disposable)

    val closed = withContext(Dispatchers.UiWithModelAccess) {
      manager.closeFileWithChecks(file, manager.currentWindow!!)
    }

    assertTrue(closed)
    assertFalse(withContext(Dispatchers.UiWithModelAccess) { manager.isFileOpen(file) })
    waitUntil("The Home file is not deleted", timeout = 5.seconds) { !file.isValid }
  }

  @Test
  fun `close all stops the questions at the first cancel`(): Unit = timeoutRunBlocking {
    markAsWelcomeProject(project, disposable)
    val discardedFile = createWelcomeFile()
    val cancelledFile = createWelcomeFile()
    val notAskedFile = createWelcomeFile()
    for (file in listOf(discardedFile, cancelledFile, notAskedFile)) {
      openAndAwaitMarker(file)
    }
    val regularFile = LightVirtualFile("regular.txt", "text")
    withContext(Dispatchers.UiWithModelAccess) {
      manager.openFile(regularFile, true)
    }
    val answers = listOf(Messages.NO, Messages.CANCEL)
    var questionCount = 0
    TestDialogManager.setTestDialog({ answers[questionCount++] }, disposable)

    val closedAll = withContext(Dispatchers.UiWithModelAccess) {
      val window = manager.currentWindow!!
      val filesToClose = listOf(discardedFile, cancelledFile, notAskedFile, regularFile)
      window.closeTabs(filesToClose.map { window.getComposite(it)!! }, EditorClosePurpose.USER)
    }

    assertFalse(closedAll)
    assertEquals(2, questionCount)
    withContext(Dispatchers.UiWithModelAccess) {
      assertFalse(manager.isFileOpen(discardedFile))
      assertTrue(manager.isFileOpen(cancelledFile))
      assertTrue(manager.isFileOpen(notAskedFile))
      assertFalse(manager.isFileOpen(regularFile))
    }
    waitUntil("The Home file is not deleted", timeout = 5.seconds) { !discardedFile.isValid }
    assertTrue(cancelledFile.isValid)
    assertTrue(notAskedFile.isValid)
  }

  @Test
  fun `a second close during the save asks nothing`(): Unit = timeoutRunBlocking {
    markAsWelcomeProject(project, disposable)
    val file = createWelcomeFile()
    openAndAwaitMarker(file)
    val answers = listOf(Messages.OK, Messages.CANCEL)
    var questionCount = 0
    TestDialogManager.setTestDialog({ answers[questionCount++] }, disposable)
    val closedDuringSave = CompletableDeferred<Boolean>()
    replaceSaveDialog {
      closedDuringSave.complete(manager.closeFileWithChecks(file, manager.currentWindow!!))
    }

    val closed = withContext(Dispatchers.UiWithModelAccess) {
      manager.closeFileWithChecks(file, manager.currentWindow!!)
    }

    assertFalse(closed)
    assertFalse(closedDuringSave.await())
    assertEquals(1, questionCount)
    // The save dialog selects no target, so a close after the dialog asks again.
    waitUntil("The close after the save dialog does not ask", timeout = 5.seconds) {
      withContext(Dispatchers.UiWithModelAccess) {
        manager.closeFileWithChecks(file, manager.currentWindow!!)
        questionCount == 2
      }
    }
    assertTrue(withContext(Dispatchers.UiWithModelAccess) { manager.isFileOpen(file) })
  }

  @Test
  fun `a failed save does not stop the next saves`(): Unit = timeoutRunBlocking {
    markAsWelcomeProject(project, disposable)
    val failedFile = createWelcomeFile()
    val nextFile = createWelcomeFile()
    for (file in listOf(failedFile, nextFile)) {
      openAndAwaitMarker(file)
    }
    TestDialogManager.setTestDialog(TestDialog.OK, disposable)
    val savedFileNames = ArrayList<String>()
    replaceSaveDialog { fileName ->
      savedFileNames += fileName
      check(fileName != failedFile.name) { "The test save dialog fails" }
    }

    val loggedErrors = CopyOnWriteArrayList<String>()
    val errorProcessor = object : LoggedErrorProcessor() {
      override fun processError(category: String, message: String, details: Array<out String>, t: Throwable?): Set<Action> {
        loggedErrors += message
        return Action.NONE
      }
    }

    LoggedErrorProcessor.executeWith(errorProcessor).use {
      withContext(Dispatchers.UiWithModelAccess) {
        val window = manager.currentWindow!!
        window.closeTabs(listOf(failedFile, nextFile).map { window.getComposite(it)!! }, EditorClosePurpose.USER)
      }

      waitUntil("The save of the next file does not start", timeout = 5.seconds) {
        withContext(Dispatchers.UiWithModelAccess) { savedFileNames.size == 2 }
      }
    }

    assertEquals(listOf(failedFile.name, nextFile.name), savedFileNames)
    assertEquals(listOf("Cannot save the Home file ${failedFile.name}"), loggedErrors)
  }

  @Test
  fun `a split copy closes without a question`(): Unit = timeoutRunBlocking {
    markAsWelcomeProject(project, disposable)
    val file = createWelcomeFile()
    openAndAwaitMarker(file)
    var questionCount = 0
    TestDialogManager.setTestDialog({ questionCount++; Messages.NO }, disposable)
    val (firstWindow, secondWindow) = withContext(Dispatchers.UiWithModelAccess) {
      val window = manager.currentWindow!!
      window to window.split(SwingConstants.VERTICAL, true, file, true)!!
    }
    waitUntil("The file is not open in two windows", timeout = 5.seconds) {
      withContext(Dispatchers.UiWithModelAccess) { manager.splitters.getAllComposites(file).size == 2 }
    }

    val closedCopy = withContext(Dispatchers.UiWithModelAccess) {
      manager.closeFileWithChecks(file, secondWindow)
    }

    assertTrue(closedCopy)
    assertEquals(0, questionCount)
    assertTrue(withContext(Dispatchers.UiWithModelAccess) { manager.isFileOpen(file) })
    assertTrue(file.isValid)

    val closedLast = withContext(Dispatchers.UiWithModelAccess) {
      manager.closeFileWithChecks(file, firstWindow)
    }

    assertTrue(closedLast)
    assertEquals(1, questionCount)
    waitUntil("The Home file is not deleted", timeout = 5.seconds) { !file.isValid }
  }

  @Test
  fun `a close of both split copies asks once`(): Unit = timeoutRunBlocking {
    markAsWelcomeProject(project, disposable)
    val file = createWelcomeFile()
    openAndAwaitMarker(file)
    var questionCount = 0
    TestDialogManager.setTestDialog({ questionCount++; Messages.NO }, disposable)
    val windows = withContext(Dispatchers.UiWithModelAccess) {
      val window = manager.currentWindow!!
      listOf(window, window.split(SwingConstants.VERTICAL, true, file, true)!!)
    }
    waitUntil("The file is not open in two windows", timeout = 5.seconds) {
      withContext(Dispatchers.UiWithModelAccess) { manager.splitters.getAllComposites(file).size == 2 }
    }

    val closedBoth = withContext(Dispatchers.UiWithModelAccess) {
      manager.closeBlocking(EditorCloseRequest.Composites(windows.map { it.getComposite(file)!! }, EditorClosePurpose.USER, moveFocus = false))
    }

    assertTrue(closedBoth)
    assertEquals(1, questionCount)
    assertFalse(withContext(Dispatchers.UiWithModelAccess) { manager.isFileOpen(file) })
    waitUntil("The Home file is not deleted", timeout = 5.seconds) { !file.isValid }
  }

  @Test
  fun `a close of both split copies asks nothing when a detached window shows the file`(): Unit = timeoutRunBlocking {
    markAsWelcomeProject(project, disposable)
    val file = createWelcomeFile()
    openAndAwaitMarker(file)
    var questionCount = 0
    TestDialogManager.setTestDialog({ questionCount++; Messages.CANCEL }, disposable)
    val windows = withContext(Dispatchers.UiWithModelAccess) {
      val window = manager.currentWindow!!
      listOf(window, window.split(SwingConstants.VERTICAL, true, file, true)!!)
    }
    try {
      manager.openFile(file, FileEditorOpenRequest.defaults().withOpenMode(FileEditorOpenMode.NEW_WINDOW))
      waitUntil("The file is not open in two split windows and in a detached window", timeout = 5.seconds) {
        withContext(Dispatchers.UiWithModelAccess) { manager.getAllComposites(file).size == 3 }
      }

      val closedBoth = withContext(Dispatchers.UiWithModelAccess) {
        manager.closeBlocking(EditorCloseRequest.Composites(windows.map { it.getComposite(file)!! }, EditorClosePurpose.USER, moveFocus = false))
      }

      assertEquals(0, questionCount)
      assertTrue(closedBoth)
      assertEquals(1, withContext(Dispatchers.UiWithModelAccess) { manager.getAllComposites(file).size })
      assertTrue(file.isValid)
    }
    finally {
      // The detached window goes away with its last editor.
      withContext(Dispatchers.EDT) {
        manager.closeBlocking(EditorCloseRequest.Composites(manager.getAllComposites(file), EditorClosePurpose.PROGRAM, moveFocus = false))
      }
    }
  }

  @Test
  fun `the tab menu shows Save File only for a Home file`(): Unit = timeoutRunBlocking {
    markAsWelcomeProject(project, disposable)
    val file = createWelcomeFile()
    openAndAwaitMarker(file)
    val regularFile = LightVirtualFile("regular.txt", "text")

    withContext(Dispatchers.UiWithModelAccess) {
      val homeFileEvent = createTabMenuEvent()
      saveFileAction.update(homeFileEvent)
      assertTrue(homeFileEvent.presentation.isEnabledAndVisible)

      manager.openFile(regularFile, true)
      val regularFileEvent = createTabMenuEvent()
      saveFileAction.update(regularFileEvent)
      assertFalse(regularFileEvent.presentation.isEnabledAndVisible)
    }
  }

  @Test
  fun `Save File in the tab menu shows the save dialog`(): Unit = timeoutRunBlocking {
    markAsWelcomeProject(project, disposable)
    val file = createWelcomeFile()
    openAndAwaitMarker(file)
    val savedFileNames = ArrayList<String>()
    replaceSaveDialog { savedFileNames += it }

    withContext(Dispatchers.UiWithModelAccess) {
      saveFileAction.actionPerformed(createTabMenuEvent())
    }

    waitUntil("The save dialog is not shown", timeout = 5.seconds) { savedFileNames.isNotEmpty() }
    assertEquals(listOf(file.name), savedFileNames)
    // The test save dialog selects no target, so the file stays open.
    assertTrue(withContext(Dispatchers.UiWithModelAccess) { manager.isFileOpen(file) })
    assertTrue(file.isValid)
  }

  @Test
  fun `backend finds a Home file only in the welcome project`(): Unit = timeoutRunBlocking {
    val file = createWelcomeFile()
    val api = WelcomeFilesApi.getInstance()
    assertFalse(api.isWelcomeFile(project.projectId(), file.rpcId()))

    markAsWelcomeProject(project, disposable)
    assertTrue(api.isWelcomeFile(project.projectId(), file.rpcId()))
  }

  @Test
  fun `project close cancel keeps the file`(): Unit = timeoutRunBlocking {
    markAsWelcomeProject(project, disposable)
    val file = createWelcomeFile()
    openAndAwaitMarker(file)
    var questionCount = 0
    TestDialogManager.setTestDialog({ questionCount++; Messages.CANCEL }, disposable)

    // The project manager calls the close handlers under the write-intent lock, so the test does the same.
    val canClose = withContext(Dispatchers.EDT) {
      ProjectManagerEx.getInstanceEx().canClose(project)
    }

    assertFalse(canClose)
    assertEquals(1, questionCount)
    assertTrue(withContext(Dispatchers.UiWithModelAccess) { manager.isFileOpen(file) })
    assertTrue(file.isValid)
  }

  @Test
  fun `project close with do not save deletes the files after one question`(): Unit = timeoutRunBlocking {
    markAsWelcomeProject(project, disposable)
    val files = listOf(createWelcomeFile(), createWelcomeFile())
    for (file in files) {
      openAndAwaitMarker(file)
    }
    var questionCount = 0
    TestDialogManager.setTestDialog({ questionCount++; Messages.NO }, disposable)

    // The project manager calls the close handlers under the write-intent lock, so the test does the same.
    val canClose = withContext(Dispatchers.EDT) {
      ProjectManagerEx.getInstanceEx().canClose(project)
    }

    assertTrue(canClose)
    assertEquals(1, questionCount)
    withContext(Dispatchers.UiWithModelAccess) {
      for (file in files) {
        assertFalse(manager.isFileOpen(file))
      }
    }
    waitUntil("The Home files are not deleted", timeout = 5.seconds) { files.none { it.isValid } }
  }

  @Test
  fun `project close with save copies the files to the selected directory`(): Unit = timeoutRunBlocking {
    markAsWelcomeProject(project, disposable)
    val files = listOf(createWelcomeFile(), createWelcomeFile())
    for (file in files) {
      openAndAwaitMarker(file)
    }
    val fileNames = files.map { it.name }.sorted()
    TestDialogManager.setTestDialog(TestDialog.OK, disposable)
    val targetDir = withContext(Dispatchers.IO) {
      LocalFileSystem.getInstance().refreshAndFindFileByNioFile(tempDirFixture.get())!!
    }
    replacePathChooser(targetDir)

    // The project manager calls the close handlers under the write-intent lock, so the test does the same.
    val canClose = withContext(Dispatchers.EDT) {
      ProjectManagerEx.getInstanceEx().canClose(project)
    }

    assertTrue(canClose)
    waitUntil("The Home files are not deleted", timeout = 5.seconds) { files.none { it.isValid } }
    assertEquals(fileNames, targetDir.children.map { it.name }.sorted())
  }

  @Test
  fun `project close keeps a file that is not saved, and saves the other files`(): Unit = timeoutRunBlocking {
    markAsWelcomeProject(project, disposable)
    val failedFile = createWelcomeFile()
    val savedFile = createWelcomeFile()
    for (file in listOf(failedFile, savedFile)) {
      openAndAwaitMarker(file)
    }
    val savedFileName = savedFile.name
    val messages = ArrayList<String>()
    TestDialogManager.setTestDialog({ messages += it; Messages.OK }, disposable)
    val targetPath = tempDirFixture.get()
    val targetDir = withContext(Dispatchers.IO) {
      // A directory with the name of the first file takes the place of its target, so the write of the first file fails.
      targetPath.resolve(failedFile.name).createDirectories()
      val dir = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(targetPath)!!
      VfsUtil.markDirtyAndRefresh(false, true, true, dir)
      dir
    }
    replacePathChooser(targetDir)

    // The project manager calls the close handlers under the write-intent lock, so the test does the same.
    val canClose = withContext(Dispatchers.EDT) {
      ProjectManagerEx.getInstanceEx().canClose(project)
    }

    assertFalse(canClose)
    assertTrue(failedFile.isValid)
    assertTrue(withContext(Dispatchers.UiWithModelAccess) { manager.isFileOpen(failedFile) })
    waitUntil("The saved Home file is not deleted", timeout = 5.seconds) { !savedFile.isValid }
    assertTrue(withContext(Dispatchers.IO) { targetPath.resolve(savedFileName).isRegularFile() })
    assertEquals(IdeBundle.message("welcome.files.save.error.message", failedFile.name), messages.last())
  }

  @Test
  fun `project close keeps a file whose copy fails`(): Unit = timeoutRunBlocking {
    markAsWelcomeProject(project, disposable)
    val file = createWelcomeFile()
    openAndAwaitMarker(file)
    val messages = ArrayList<String>()
    TestDialogManager.setTestDialog({ messages += it; Messages.OK }, disposable)
    // A directory has no document, and the copy to a directory fails.
    replaceSaveDialog(tempDirFixture.get()) {}

    // The project manager calls the close handlers under the write-intent lock, so the test does the same.
    val canClose = withContext(Dispatchers.EDT) {
      ProjectManagerEx.getInstanceEx().canClose(project)
    }

    assertFalse(canClose)
    assertTrue(file.isValid)
    assertTrue(withContext(Dispatchers.UiWithModelAccess) { manager.isFileOpen(file) })
    assertEquals(IdeBundle.message("welcome.files.save.error.message", file.name), messages.last())
  }

  @Test
  fun `project close keeps a file whose target stays unsaved`(): Unit = timeoutRunBlocking {
    markAsWelcomeProject(project, disposable)
    val file = createWelcomeFile()
    openAndAwaitMarker(file)
    withContext(Dispatchers.EDT) {
      val document = checkNotNull(FileDocumentManager.getInstance().getDocument(file))
      WriteCommandAction.runWriteCommandAction(project) { document.setText("text of the user") }
    }
    var questionCount = 0
    TestDialogManager.setTestDialog({ questionCount++; Messages.OK }, disposable)
    val target = tempDirFixture.get().resolve("vetoed.txt")
    replaceSaveDialog(target) {}
    var veto = true
    vetoSaveOf("vetoed.txt") { veto }

    // The project manager calls the close handlers under the write-intent lock, so the test does the same.
    val canClose = withContext(Dispatchers.EDT) {
      ProjectManagerEx.getInstanceEx().canClose(project)
    }
    val targetFile = withContext(Dispatchers.IO) { checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(target)) }
    createdFiles.add(targetFile)

    assertFalse(canClose)
    assertEquals(1, questionCount)
    assertTrue(file.isValid)
    assertTrue(withContext(Dispatchers.UiWithModelAccess) { manager.isFileOpen(file) })
    withContext(Dispatchers.EDT) {
      val documentManager = FileDocumentManager.getInstance()
      documentManager.getCachedDocument(targetFile)?.let { targetDocument ->
        assertFalse(documentManager.isDocumentUnsaved(targetDocument), "The document of the target has no unsaved text")
        assertEquals("", targetDocument.text, "The document of the target holds the text of the disk again")
      }
      veto = false
      documentManager.saveAllDocuments()
    }
    assertEquals("", withContext(Dispatchers.IO) { target.readText() }, "A later save of all documents writes nothing to the target")
  }

  @Test
  fun `project close keeps the unsaved text of a target that stays unsaved`(): Unit = timeoutRunBlocking {
    markAsWelcomeProject(project, disposable)
    val file = createWelcomeFile()
    openAndAwaitMarker(file)
    val target = tempDirFixture.get().resolve("vetoed.txt")
    val targetFile = withContext(Dispatchers.IO) {
      target.writeText("disk text")
      checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(target))
    }
    createdFiles.add(targetFile)
    val targetDocument = withContext(Dispatchers.EDT) {
      val documentManager = FileDocumentManager.getInstance()
      val document = checkNotNull(documentManager.getDocument(file))
      val targetDocument = checkNotNull(documentManager.getDocument(targetFile))
      WriteCommandAction.runWriteCommandAction(project) {
        document.setText("text of the user")
        targetDocument.setText("edits of the user")
      }
      targetDocument
    }
    TestDialogManager.setTestDialog(TestDialog.OK, disposable)
    replaceSaveDialog(target) {}
    vetoSaveOf("vetoed.txt") { true }

    try {
      // The project manager calls the close handlers under the write-intent lock, so the test does the same.
      val canClose = withContext(Dispatchers.EDT) {
        ProjectManagerEx.getInstanceEx().canClose(project)
      }

      assertFalse(canClose)
      withContext(Dispatchers.EDT) {
        assertEquals("edits of the user", targetDocument.text)
        assertTrue(FileDocumentManager.getInstance().isDocumentUnsaved(targetDocument), "The document of the target keeps its unsaved text")
      }
      assertEquals("disk text", withContext(Dispatchers.IO) { target.readText() })
      assertTrue(file.isValid)
      assertTrue(withContext(Dispatchers.UiWithModelAccess) { manager.isFileOpen(file) })
    }
    finally {
      // The unsaved text of the target is the expected result. A later save of all documents must not write it.
      withContext(Dispatchers.EDT) { FileDocumentManager.getInstance().reloadFromDisk(targetDocument) }
    }
  }

  @Test
  fun `project close with save of one file uses the save dialog`(): Unit = timeoutRunBlocking {
    markAsWelcomeProject(project, disposable)
    val file = createWelcomeFile()
    openAndAwaitMarker(file)
    TestDialogManager.setTestDialog(TestDialog.OK, disposable)
    val savedFileNames = ArrayList<String>()
    replaceSaveDialog { savedFileNames += it }

    // The project manager calls the close handlers under the write-intent lock, so the test does the same.
    val canClose = withContext(Dispatchers.EDT) {
      ProjectManagerEx.getInstanceEx().canClose(project)
    }

    // The test save dialog selects no target, so the close stops and the file stays.
    assertFalse(canClose)
    assertEquals(listOf(file.name), savedFileNames)
    assertTrue(file.isValid)
  }

  @Test
  fun `the save dialog starts in the given directory, and the caller opens the target`(): Unit = timeoutRunBlocking {
    markAsWelcomeProject(project, disposable)
    val file = createWelcomeFile()
    openAndAwaitMarker(file)
    val startDirectory = tempDirFixture.get()
    val target = startDirectory.resolve("saved.txt")
    val shownDirectories = ArrayList<Path?>()
    replaceSaveDialog(target) { shownDirectories += it }
    val openedTarget = CompletableDeferred<VirtualFile>()

    val saved = withContext(Dispatchers.EDT) {
      saveWelcomeFileAs(project, file, closeCurrentTab = true, startDirectory = startDirectory) { openedTarget.complete(it) }
    }

    assertTrue(saved)
    assertEquals(listOf<Path?>(startDirectory), shownDirectories)
    val targetFile = openedTarget.await()
    createdFiles.add(targetFile)
    assertEquals(target, targetFile.toNioPath())
    waitUntil("The Home file is not deleted", timeout = 5.seconds) { !file.isValid }
    assertFalse(withContext(Dispatchers.UiWithModelAccess) { manager.isFileOpen(targetFile) }, "The caller opens the target")
  }

  @Test
  fun `the save on the project close gives the directory of the copies to the caller`(): Unit = timeoutRunBlocking {
    markAsWelcomeProject(project, disposable)
    val file = createWelcomeFile()
    val nextFiles = listOf(createWelcomeFile(), createWelcomeFile())
    for (welcomeFile in nextFiles + file) {
      openAndAwaitMarker(welcomeFile)
    }
    val fileDirectory = tempDirFixture.get().resolve("one").createDirectories()
    val filesDirectory = tempDirFixture.get().resolve("several").createDirectories()
    val savedDirectories = ArrayList<Path>()

    replaceSaveDialog(fileDirectory.resolve("saved.txt")) {}
    assertTrue(withContext(Dispatchers.EDT) { saveWelcomeFilesOnClose(project, listOf(file)) { savedDirectories.add(it) } })
    assertEquals(listOf(fileDirectory), savedDirectories)

    replacePathChooser(withContext(Dispatchers.IO) { LocalFileSystem.getInstance().refreshAndFindFileByNioFile(filesDirectory)!! })
    assertTrue(withContext(Dispatchers.EDT) { saveWelcomeFilesOnClose(project, nextFiles) { savedDirectories.add(it) } })
    assertEquals(listOf(fileDirectory, filesDirectory), savedDirectories)
  }

  @Test
  fun `a save to a binary target writes the text of the editor`(): Unit = timeoutRunBlocking {
    markAsWelcomeProject(project, disposable)
    val file = createWelcomeFile()
    openAndAwaitMarker(file)
    val target = tempDirFixture.get().resolve("saved.zip")
    assertTrue(FileTypeManager.getInstance().getFileTypeByFileName(target.name).isBinary, "The target has a binary file type")
    withContext(Dispatchers.EDT) {
      val document = checkNotNull(FileDocumentManager.getInstance().getDocument(file))
      WriteCommandAction.runWriteCommandAction(project) { document.setText("text of the user") }
    }
    replaceSaveDialog(target) {}
    val openedTarget = CompletableDeferred<VirtualFile>()

    val saved = withContext(Dispatchers.EDT) {
      saveWelcomeFileAs(project, file, closeCurrentTab = true) { openedTarget.complete(it) }
    }

    assertTrue(saved)
    createdFiles.add(openedTarget.await())
    waitUntil("The Home file is not deleted", timeout = 5.seconds) { !file.isValid }
    assertEquals("text of the user", withContext(Dispatchers.IO) { target.readText() })
  }

  @Test
  fun `project close with save copies the whole content of a large file`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
    markAsWelcomeProject(project, disposable)
    val file = createWelcomeFile()
    openAndAwaitMarker(file)
    val size = withContext(Dispatchers.IO) {
      val size = writeLargeText(file.toNioPath())
      VfsUtil.markDirtyAndRefresh(false, false, false, file)
      size
    }
    withContext(Dispatchers.EDT) {
      val documentManager = FileDocumentManager.getInstance()
      val document = checkNotNull(documentManager.getDocument(file))
      assertTrue(documentManager.isPartialPreviewOfALargeFile(document), "The document holds only a preview of the file")
    }
    TestDialogManager.setTestDialog(TestDialog.OK, disposable)
    val target = tempDirFixture.get().resolve("large.txt")
    replaceSaveDialog(target) {}

    try {
      // The project manager calls the close handlers under the write-intent lock, so the test does the same.
      val canClose = withContext(Dispatchers.EDT) {
        ProjectManagerEx.getInstanceEx().canClose(project)
      }

      assertTrue(canClose)
      withContext(Dispatchers.IO) {
        assertEquals(size, target.fileSize())
        assertEquals(LARGE_TEXT_TAIL, readTail(target, LARGE_TEXT_TAIL.length))
      }
      waitUntil("The Home file is not deleted", timeout = 5.seconds) { !file.isValid }
    }
    finally {
      withContext(Dispatchers.IO) { LocalFileSystem.getInstance().refreshAndFindFileByNioFile(target) }?.let { createdFiles.add(it) }
    }
  }

  /**
   * Writes a text to [path] that is larger than the limit of the content loading. The last line is [LARGE_TEXT_TAIL].
   * Returns the size of the file.
   */
  private fun writeLargeText(path: Path): Long {
    val line = "The text of one line of a large file.\n"
    val chunk = line.repeat(1024 * 1024 / line.length).toByteArray(Charsets.US_ASCII)
    path.outputStream().use { output ->
      repeat(FileSizeLimit.getDefaultContentLoadLimit() / chunk.size + 1) { output.write(chunk) }
      output.write(LARGE_TEXT_TAIL.toByteArray(Charsets.US_ASCII))
    }
    return path.fileSize()
  }

  /** The last [length] bytes of the file of [path]. */
  private fun readTail(path: Path, length: Int): String {
    return Files.newByteChannel(path).use { channel ->
      val buffer = ByteBuffer.allocate(length)
      channel.position(channel.size() - length)
      while (buffer.hasRemaining() && channel.read(buffer) >= 0) {
        // The channel can give fewer bytes than the buffer has space for.
      }
      String(buffer.array(), 0, buffer.position(), Charsets.US_ASCII)
    }
  }

  private suspend fun createWelcomeFile(): VirtualFile {
    val file = edtWriteAction {
      WelcomeFilesRootType.Util.instance.findFile(project, "Untitled.txt", ScratchFileService.Option.create_new_always)
    }
    createdFiles.add(file)
    return file
  }

  private val saveFileAction: AnAction
    get() = checkNotNull(ActionManager.getInstance().getAction("WelcomeSaveFileAction")) { "The Save File action is not registered" }

  /**
   * Creates the event of the editor tab menu for the selected tab of the current window.
   */
  @RequiresEdt
  private fun createTabMenuEvent(): AnActionEvent {
    val dataContext = SimpleDataContext.builder()
      .add(CommonDataKeys.PROJECT, project)
      .add(EditorWindow.DATA_KEY, manager.currentWindow)
      .build()
    return AnActionEvent.createEvent(saveFileAction, dataContext, null, ActionPlaces.EDITOR_TAB_POPUP, ActionUiKind.POPUP, null)
  }

  private suspend fun openAndAwaitMarker(file: VirtualFile) {
    withContext(Dispatchers.UiWithModelAccess) {
      manager.openFile(file, true)
    }
    waitUntil("The Home file tab has no modified marker", timeout = 5.seconds) {
      file.getUserData(ALWAYS_SHOW_MODIFIED_MARKER) == true
    }
  }

  /**
   * Replaces the save dialog with a dialog that calls [onShow] with the file name and selects no target.
   */
  private fun replaceSaveDialog(onShow: (String) -> Unit) {
    val factory = object : FileChooserFactoryImpl() {
      override fun createSaveFileDialog(descriptor: FileSaverDescriptor, project: Project?): FileSaverDialog {
        return object : FileSaverDialog {
          override fun save(baseDir: VirtualFile?, filename: String?): VirtualFileWrapper? {
            onShow(filename.orEmpty())
            return null
          }

          override fun save(baseDir: Path?, filename: String?): VirtualFileWrapper? {
            onShow(filename.orEmpty())
            return null
          }
        }
      }
    }
    ApplicationManager.getApplication().replaceService(FileChooserFactory::class.java, factory, disposable)
  }

  /**
   * Replaces the save dialog with a dialog that calls [onShow] with its start directory and selects [target].
   */
  private fun replaceSaveDialog(target: Path, onShow: (Path?) -> Unit) {
    val factory = object : FileChooserFactoryImpl() {
      override fun createSaveFileDialog(descriptor: FileSaverDescriptor, project: Project?): FileSaverDialog {
        return object : FileSaverDialog {
          override fun save(baseDir: VirtualFile?, filename: String?): VirtualFileWrapper = save(baseDir?.toNioPath(), filename)

          override fun save(baseDir: Path?, filename: String?): VirtualFileWrapper {
            onShow(baseDir)
            return VirtualFileWrapper(target.toFile())
          }
        }
      }
    }
    ApplicationManager.getApplication().replaceService(FileChooserFactory::class.java, factory, disposable)
  }

  /**
   * Vetoes each save of a document of a file with the name [fileName] while [veto] gives true, until the test ends.
   */
  private fun vetoSaveOf(fileName: String, veto: () -> Boolean) {
    val vetoer = object : FileDocumentSynchronizationVetoer() {
      override fun maySaveDocument(document: Document, isSaveExplicit: Boolean): Boolean {
        return !veto() || FileDocumentManager.getInstance().getFile(document)?.name != fileName
      }
    }
    FileDocumentSynchronizationVetoer.EP_NAME.point.registerExtension(vetoer, disposable)
  }

  /**
   * Replaces the directory chooser with a chooser that selects [targetDir].
   */
  private fun replacePathChooser(targetDir: VirtualFile) {
    val factory = object : FileChooserFactoryImpl() {
      override fun createFileChooser(descriptor: FileChooserDescriptor, project: Project?, parent: Component?): FileChooserDialog {
        return FileChooserDialog { _, _ -> arrayOf(targetDir) }
      }
    }
    ApplicationManager.getApplication().replaceService(FileChooserFactory::class.java, factory, disposable)
  }

  // A fresh mask replaces the provider list, so the service drops the capabilities it cached for the project.
}

/**
 * Makes [welcomeProject] the welcome project until [disposable] is disposed.
 */
internal fun markAsWelcomeProject(welcomeProject: Project, disposable: Disposable) {
  val provider = object : ProjectFrameCapabilitiesProvider {
    override fun getCapabilities(project: Project): Set<ProjectFrameCapability> {
      return if (project === welcomeProject) setOf(ProjectFrameCapability.WELCOME_EXPERIENCE) else emptySet()
    }

    override fun getUiPolicy(project: Project, capabilities: Set<ProjectFrameCapability>): ProjectFrameUiPolicy? = null
  }
  ExtensionTestUtil.maskExtensions(ProjectFrameCapabilitiesService.EP_NAME, listOf(provider), disposable)
}
