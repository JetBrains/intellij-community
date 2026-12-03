// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan

import com.intellij.modcommand.FutureVirtualFile
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileDocumentManagerListener
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.PsiManager
import com.intellij.psi.SmartPointerManager
import com.intellij.refactoring.listeners.RefactoringElementListener
import com.intellij.refactoring.listeners.RefactoringElementListenerProvider
import com.intellij.refactoring.listeners.RefactoringEventData
import com.intellij.refactoring.listeners.RefactoringEventListener
import com.intellij.refactoring.listeners.UndoRefactoringElementListener
import com.intellij.refactoring.move.moveFilesOrDirectories.MoveFilesOrDirectoriesProcessor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.containers.ContainerUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** The created directories, the moves and the element listeners of [ModPlanExecutor]. */
@TestApplication
class ModPlanExecutorTest {
  private val events = ArrayList<String>()

  private val projectFixture = projectFixture(openAfterCreation = true)
  private val myFixture by modPlanFixture(projectFixture)

  @TestDisposable
  lateinit var disposable: Disposable

  @BeforeEach
  fun setUp() {
    myFixture.project.messageBus.connect(disposable).subscribe(RefactoringEventListener.REFACTORING_EVENT_TOPIC, object : RefactoringEventListener {
      override fun refactoringStarted(refactoringId: String, beforeData: RefactoringEventData?) {
        events.add("started $refactoringId")
      }

      override fun refactoringDone(refactoringId: String, afterData: RefactoringEventData?) {
        events.add("done $refactoringId")
      }

      override fun undoRefactoring(refactoringId: String) {
        events.add("undo $refactoringId")
      }

      override fun redoRefactoring(refactoringId: String) {
        events.add("redo $refactoringId")
      }
    })
  }

  @Test
  fun `test the undo and the redo of the writes publish the events of the refactoring`(): Unit = timeoutRunBlocking {
    val a = addFile("a.txt", "a")
    val execution = execution(ModPlanEdit.Move(a, myFixture.tempDirFixture.findOrCreateDir("target"), "a.txt"))
    TestDialogManager.setTestDialog(TestDialog.OK, disposable)

    withContext(Dispatchers.EDT) {
      assertEquals(ModPlanExecutionResult.Applied, ModPlanExecutor.execute(execution, true))
      UndoManager.getInstance(myFixture.project).undo(null)
      UndoManager.getInstance(myFixture.project).redo(null)

      assertEquals(listOf("started refactoring.test", "done refactoring.test", "undo refactoring.test", "redo refactoring.test"), events)
      assertEquals("target", a.parent.name)
    }
  }

  @Test
  fun `test creates a file without changing an existing file`(): Unit = timeoutRunBlocking {
    val directory = addFile("a.txt", "a").parent

    val execution = execution(ModPlanEdit.Create(directory, "n.txt", "x"))

    withContext(Dispatchers.EDT) {
      assertEquals(ModPlanExecutionResult.Applied, ModPlanExecutor.execute(execution, true))
      assertEquals("x", textOf(directory.findChild("n.txt")!!))
    }
  }

  @Test
  fun `test a created file is opened after the writes and the undo removes it`(): Unit = timeoutRunBlocking {
    val directory = addFile("a.txt", "a").parent
    val execution = execution(ModPlanEdit.Create(directory, "n.txt", "x"), ModPlanEdit.Navigate(FutureVirtualFile(directory, "n.txt", null)))
    TestDialogManager.setTestDialog(TestDialog.OK, disposable)

    withContext(Dispatchers.EDT) {
      assertEquals(ModPlanExecutionResult.Applied, ModPlanExecutor.execute(execution, true))

      val created = directory.findChild("n.txt")!!
      assertEquals(listOf(created), FileEditorManager.getInstance(myFixture.project).openFiles.toList())
      UndoManager.getInstance(myFixture.project).undo(null)
      assertNull(directory.findChild("n.txt"))
    }
  }

  @Test
  fun `test an existing file is opened by a navigation`(): Unit = timeoutRunBlocking {
    val a = addFile("a.txt", "a")
    val execution = execution(ModPlanEdit.Create(a.parent, "n.txt", "x"), ModPlanEdit.Navigate(a))

    withContext(Dispatchers.EDT) {
      assertEquals(ModPlanExecutionResult.Applied, ModPlanExecutor.execute(execution, true))
      assertEquals(listOf(a), FileEditorManager.getInstance(myFixture.project).openFiles.toList())
    }
  }

  @Test
  fun `test moves to a new nested directory and undoes the whole operation`(): Unit = timeoutRunBlocking {
    val a = addFile("a.txt", "a")
    val root = a.parent
    val target = FutureVirtualFile(root, "target", null)
    val nested = FutureVirtualFile(target, "nested", null)
    val execution = execution(ModPlanEdit.CreateDirectory(target), ModPlanEdit.CreateDirectory(nested), ModPlanEdit.Move(a, nested, "b.txt"))
    TestDialogManager.setTestDialog(TestDialog.OK, disposable)

    assertNull(root.findChild("target"))
    withContext(Dispatchers.EDT) {
      assertEquals(ModPlanExecutionResult.Applied, ModPlanExecutor.execute(execution, true))
      assertEquals("a", textOf(root.findFileByRelativePath("target/nested/b.txt")!!))
      assertNull(root.findChild("a.txt"))

      UndoManager.getInstance(myFixture.project).undo(null)
      assertNull(root.findChild("target"))
      assertEquals("a", textOf(root.findChild("a.txt")!!))
    }
  }

  @Test
  fun `test creates a file in new nested directories and undoes the whole operation`(): Unit = timeoutRunBlocking {
    val root = addFile("a.txt", "a").parent
    val target = FutureVirtualFile(root, "target", null)
    val nested = FutureVirtualFile(target, "nested", null)
    val execution = execution(ModPlanEdit.CreateDirectory(target), ModPlanEdit.CreateDirectory(nested), ModPlanEdit.Create(nested, "n.txt", "x"))
    TestDialogManager.setTestDialog(TestDialog.OK, disposable)

    withContext(Dispatchers.EDT) {
      assertEquals(ModPlanExecutionResult.Applied, ModPlanExecutor.execute(execution, true))
      assertEquals("x", textOf(root.findFileByRelativePath("target/nested/n.txt")!!))

      UndoManager.getInstance(myFixture.project).undo(null)
      assertNull(root.findChild("target"))
    }
  }

  @Test
  fun `test a directory move rejects changes to a child`(): Unit = timeoutRunBlocking {
    val a = addFile("source/a.txt", "a")
    val directory = a.parent
    val execution = execution(ModPlanEdit.Move(directory, directory.parent, "target"))

    edit(a, "edited a")

    withContext(Dispatchers.EDT) {
      assertInstanceOf(ModPlanExecutionResult.Stale::class.java, ModPlanExecutor.execute(execution, true))
      assertEquals("source", directory.name)
      assertThat(events).isEmpty()
    }
  }

  @Test
  fun `test a directory move rejects a new child`(): Unit = timeoutRunBlocking {
    val a = addFile("source/a.txt", "a")
    val directory = a.parent
    val execution = execution(ModPlanEdit.Move(directory, directory.parent, "target"))

    addFile("source/b.txt", "b")

    withContext(Dispatchers.EDT) {
      assertInstanceOf(ModPlanExecutionResult.Stale::class.java, ModPlanExecutor.execute(execution, true))
      assertEquals("source", directory.name)
      assertThat(events).isEmpty()
    }
  }

  @Test
  fun `test a directory snapshot does not load child documents`(): Unit = timeoutRunBlocking {
    val directory = myFixture.tempDirFixture.findOrCreateDir("source")
    val child = WriteAction.compute<VirtualFile, RuntimeException> {
      directory.createChildData(this, "unopened.txt").also { it.setBinaryContent("original".toByteArray()) }
    }
    val loadedFiles = ContainerUtil.createConcurrentList<VirtualFile>()
    val connection = ApplicationManager.getApplication().messageBus.connect(disposable)
    connection.subscribe(FileDocumentManagerListener.TOPIC, object : FileDocumentManagerListener {
      override fun fileContentLoaded(file: VirtualFile, document: Document) {
        loadedFiles.add(file)
      }
    })

    val execution = execution(ModPlanEdit.Move(directory, directory.parent, "target"))
    connection.disconnect()

    // A cached document is held weakly, so its absence depends on the garbage collector; a load is an event.
    assertThat(loadedFiles).doesNotContain(child)
    edit(child, "changed after planning")
    withContext(Dispatchers.EDT) {
      assertInstanceOf(ModPlanExecutionResult.Stale::class.java, ModPlanExecutor.execute(execution, true))
      assertEquals("source", directory.name)
    }
  }

  @Test
  fun `test a move rejects a renamed source`(): Unit = timeoutRunBlocking {
    val a = addFile("a.txt", "a")
    val execution = execution(ModPlanEdit.Move(a, a.parent, "target.txt"))

    WriteCommandAction.runWriteCommandAction(myFixture.project) { a.rename(this, "renamed.txt") }

    withContext(Dispatchers.EDT) {
      assertEquals(ModPlanExecutionResult.Stale(listOf(a)), ModPlanExecutor.execute(execution, true))
      assertEquals("renamed.txt", a.name)
      assertThat(events).isEmpty()
    }
  }

  @Test
  fun `test a move rejects a read-only destination before writing`(): Unit = timeoutRunBlocking {
    val a = addFile("a.txt", "a")
    val target = addFile("target/marker.txt", "marker").parent
    val nested = FutureVirtualFile(target, "nested", null)
    val execution = execution(ModPlanEdit.CreateDirectory(nested), ModPlanEdit.Move(a, nested, "a.txt"))

    WriteAction.runAndWait<Exception> { target.isWritable = false }
    withContext(Dispatchers.EDT) {
      try {
        assertEquals(ModPlanExecutionResult.ReadOnly(listOf(target)), ModPlanExecutor.execute(execution, true))
        assertEquals("a", textOf(a))
        assertNull(target.findChild("nested"))
        assertThat(events).isEmpty()
      }
      finally {
        WriteAction.runAndWait<Exception> { target.isWritable = true }
      }
    }
  }

  @Test
  fun `test a directory move needs its children, its parent and its destination to be writable`() {
    val a = addFile("source/a.txt", "a")
    val directory = a.parent
    val destination = myFixture.tempDirFixture.findOrCreateDir("target")

    val execution = execution(ModPlanEdit.Move(directory, destination, "source"))

    assertThat(execution.writtenFilesAndDirectories).containsExactlyInAnyOrder(directory, a, directory.parent, destination)
  }

  @Test
  fun `test a renamed destination ancestor makes a move stale`(): Unit = timeoutRunBlocking {
    val source = addFile("source/a.txt", "a")
    val destination = myFixture.tempDirFixture.findOrCreateDir("target/nested")
    val execution = execution(ModPlanEdit.Move(source, destination, "a.txt"))

    WriteAction.runAndWait<Exception> { destination.parent.rename(this, "renamed") }

    withContext(Dispatchers.EDT) {
      assertEquals(ModPlanExecutionResult.Stale(listOf(destination)), ModPlanExecutor.execute(execution, true))
      assertEquals("source", source.parent.name)
      assertThat(events).isEmpty()
    }
  }

  @Test
  fun `test a renamed ancestor makes a creation in a future directory stale`(): Unit = timeoutRunBlocking {
    val ancestor = myFixture.tempDirFixture.findOrCreateDir("target")
    val directory = FutureVirtualFile(ancestor, "nested", null)
    val execution = execution(ModPlanEdit.CreateDirectory(directory), ModPlanEdit.Create(directory, "a.txt", "a"))

    WriteAction.runAndWait<Exception> { ancestor.rename(this, "renamed") }

    withContext(Dispatchers.EDT) {
      assertEquals(ModPlanExecutionResult.Stale(listOf(ancestor)), ModPlanExecutor.execute(execution, true))
      assertNull(ancestor.findChild("nested"))
      assertThat(events).isEmpty()
    }
  }

  @Test
  fun `test a creation in the place of a file that the plan deletes earlier is not stale`(): Unit = timeoutRunBlocking {
    val existing = addFile("target/a.png", "old")
    val directory = existing.parent
    val execution = execution(ModPlanEdit.Delete(existing), ModPlanEdit.CreateBinary(directory, "a.png", byteArrayOf(1, 2)))

    withContext(Dispatchers.EDT) {
      assertEquals(ModPlanExecutionResult.Applied, ModPlanExecutor.execute(execution, true))
      assertEquals(listOf<Byte>(1, 2), directory.findChild("a.png")!!.contentsToByteArray().toList())
    }
  }

  @Test
  fun `test another child of the destination does not make a move stale`(): Unit = timeoutRunBlocking {
    val source = addFile("source/a.txt", "a")
    val destination = myFixture.tempDirFixture.findOrCreateDir("target")
    val execution = execution(ModPlanEdit.Move(source, destination, "a.txt"))

    addFile("target/other.txt", "other")

    withContext(Dispatchers.EDT) {
      assertEquals(ModPlanExecutionResult.Applied, ModPlanExecutor.execute(execution, true))
      assertEquals(destination, source.parent)
    }
  }

  @Test
  fun `test the listeners and the events of a move are those of the legacy move`(): Unit = timeoutRunBlocking {
    val listenerEntries = ArrayList<String>()
    logListeners(listenerEntries)
    val legacySource = myFixture.addFileToProject("legacy/source/a.txt", "a")
    val legacyTargetDirectory = myFixture.tempDirFixture.findOrCreateDir("legacy/target")
    val legacyTarget = runReadActionBlocking { PsiManager.getInstance(myFixture.project).findDirectory(legacyTargetDirectory)!! }
    withContext(Dispatchers.EDT) {
      MoveFilesOrDirectoriesProcessor(myFixture.project, arrayOf(legacySource), legacyTarget, false, false, null, null).run()
      val legacyEntries = listenerEntries.toList()
      listenerEntries.clear()

      val source = myFixture.addFileToProject("modplan/source/a.txt", "a")
      val target = PsiManager.getInstance(myFixture.project).findDirectory(myFixture.tempDirFixture.findOrCreateDir("modplan/target"))!!
      val execution = execution(ModPlanEdit.Move(source.virtualFile, target.virtualFile, "a.txt"))
      // The events of MoveFilesOrDirectoriesProcessor: getBeforeData, getAfterData and the listener of every moved element.
      val result = ModPlanExecutor.execute(execution, true) {
        val movedFile = SmartPointerManager.createPointer<PsiElement>(source)
        val beforeData = RefactoringEventData().apply {
          addElements(arrayOf<PsiElement>(source))
          addTargetElement(target)
        }
        ModPlanRefactoring.WriteEvent(beforeData, listOf(ModPlanRefactoring.ElementChange(source, ModPlanRefactoring.ElementChange.Kind.MOVED, movedFile::getElement)),
                         { RefactoringEventData().apply { addElement(target) } })
      }

      assertEquals(ModPlanExecutionResult.Applied, result)
      assertEquals(listOf("started a.txt to target", "listener of a.txt", "moved to target/a.txt", "done target"), legacyEntries)
      assertEquals(legacyEntries, listenerEntries)
    }
  }

  @Test
  fun `test an element that is not found after the writes does not fail them`(): Unit = timeoutRunBlocking {
    val source = myFixture.addFileToProject("source.txt", "source")
    val other = myFixture.addFileToProject("other.txt", "other")
    val listenerEntries = ArrayList<String>()
    logListeners(listenerEntries)
    val execution = execution(ModPlanEdit.Create(source.virtualFile.parent, "created.txt", "created"))

    withContext(Dispatchers.EDT) {
      val result = ModPlanExecutor.execute(execution, true) {
        ModPlanRefactoring.WriteEvent(null, listOf(ModPlanRefactoring.ElementChange(source, ModPlanRefactoring.ElementChange.Kind.RENAMED) { null },
                                      ModPlanRefactoring.ElementChange(other, ModPlanRefactoring.ElementChange.Kind.RENAMED) { other }), { null })
      }

      assertEquals(ModPlanExecutionResult.Applied, result)
      assertEquals(listOf("started", "listener of source.txt", "listener of other.txt", "renamed to other.txt", "done"), listenerEntries)
    }
  }

  /** As in BaseRefactoringProcessor: a listener runs with no write action, so it may show a dialog. */
  @Test
  fun `test the listeners hear about the elements after the write action`(): Unit = timeoutRunBlocking {
    val file = myFixture.addFileToProject("a.txt", "a")
    val writeAccess = ArrayList<Boolean>()
    myFixture.project.extensionArea.getExtensionPoint(RefactoringElementListenerProvider.EP_NAME).registerExtension(
      RefactoringElementListenerProvider {
        object : RefactoringElementListener {
          override fun elementMoved(newElement: PsiElement) {}

          override fun elementRenamed(newElement: PsiElement) {
            writeAccess.add(ApplicationManager.getApplication().isWriteAccessAllowed)
          }
        }
      }, disposable,
    )
    val execution = execution(ModPlanEdit.Move(file.virtualFile, file.virtualFile.parent, "b.txt"))
    val renamedFile = runReadActionBlocking { SmartPointerManager.createPointer<PsiElement>(file) }

    withContext(Dispatchers.EDT) {
      val result = ModPlanExecutor.execute(execution, true) {
        ModPlanRefactoring.WriteEvent(null, listOf(ModPlanRefactoring.ElementChange(file, ModPlanRefactoring.ElementChange.Kind.RENAMED,
                                                                                     renamedFile::getElement)), { null })
      }

      assertEquals(ModPlanExecutionResult.Applied, result)
      assertEquals(listOf(false), writeAccess)
    }
  }

  /** As in RenameProcessor: the undo of a rename gives the listeners the old name, so a run configuration takes it back. */
  @Test
  fun `test the undo of a rename tells the listeners the old name`(): Unit = timeoutRunBlocking {
    val file = myFixture.addFileToProject("a.txt", "a")
    val root = file.virtualFile.parent
    val oldPath = file.virtualFile.path
    val oldNames = ArrayList<String>()
    myFixture.project.extensionArea.getExtensionPoint(RefactoringElementListenerProvider.EP_NAME).registerExtension(
      RefactoringElementListenerProvider {
        object : RefactoringElementListener, UndoRefactoringElementListener {
          override fun elementMoved(newElement: PsiElement) {}

          override fun elementRenamed(newElement: PsiElement) {}

          override fun undoElementMovedOrRenamed(newElement: PsiElement, oldQualifiedName: String) {
            oldNames.add(oldQualifiedName)
          }
        }
      }, disposable,
    )
    val execution = execution(ModPlanEdit.Move(file.virtualFile, root, "b.txt"))
    val renamedFile = runReadActionBlocking { SmartPointerManager.createPointer<PsiElement>(file) }
    TestDialogManager.setTestDialog(TestDialog.OK, disposable)

    withContext(Dispatchers.EDT) {
      val result = ModPlanExecutor.execute(execution, true) {
        ModPlanRefactoring.WriteEvent(null, listOf(ModPlanRefactoring.ElementChange(file, ModPlanRefactoring.ElementChange.Kind.RENAMED,
                                                                                     renamedFile::getElement)), { null })
      }
      assertEquals(ModPlanExecutionResult.Applied, result)
      assertThat(oldNames).isEmpty()

      UndoManager.getInstance(myFixture.project).undo(null)

      assertEquals(listOf(oldPath), oldNames)
      assertNotNull(root.findChild("a.txt"))
    }
  }

  @Test
  fun `test a stale plan asks for no events`(): Unit = timeoutRunBlocking {
    val source = myFixture.addFileToProject("source.txt", "source")
    val execution = execution(ModPlanEdit.Move(source.virtualFile, source.virtualFile.parent, "target.txt"))
    edit(source.virtualFile, "changed")

    withContext(Dispatchers.EDT) {
      val result = ModPlanExecutor.execute(execution, true) { error("A stale plan must not ask for the events") }

      assertInstanceOf(ModPlanExecutionResult.Stale::class.java, result)
      assertThat(events).isEmpty()
    }
  }

  /** Logs the refactoring events and the calls of the element listeners into [entries], by the names of the elements. */
  private fun logListeners(entries: MutableList<String>) {
    myFixture.project.extensionArea.getExtensionPoint(RefactoringElementListenerProvider.EP_NAME).registerExtension(
      RefactoringElementListenerProvider { element ->
        entries.add("listener of ${nameOf(element)}")
        object : RefactoringElementListener {
          override fun elementMoved(newElement: PsiElement) {
            entries.add("moved to ${nameOf(newElement.parent)}/${nameOf(newElement)}")
          }

          override fun elementRenamed(newElement: PsiElement) {
            entries.add("renamed to ${nameOf(newElement)}")
          }
        }
      }, disposable,
    )
    myFixture.project.messageBus.connect(disposable).subscribe(RefactoringEventListener.REFACTORING_EVENT_TOPIC, object : RefactoringEventListener {
      override fun refactoringStarted(refactoringId: String, beforeData: RefactoringEventData?) {
        val elements = beforeData?.getUserData(RefactoringEventData.PSI_ELEMENT_ARRAY_KEY).orEmpty().map { nameOf(it) }
        val target = beforeData?.getUserData(RefactoringEventData.TARGET_ELEMENT_KEY)?.let { " to ${nameOf(it)}" }.orEmpty()
        entries.add(("started " + elements.joinToString()).trim() + target)
      }

      override fun refactoringDone(refactoringId: String, afterData: RefactoringEventData?) {
        entries.add(("done " + afterData?.getUserData(RefactoringEventData.PSI_ELEMENT_KEY)?.let { nameOf(it) }.orEmpty()).trim())
      }
    })
  }

  private fun nameOf(element: PsiElement?): String = (element as? PsiFileSystemItem)?.name.orEmpty()

  private fun addFile(name: String, text: String): VirtualFile = myFixture.addFileToProject(name, text).virtualFile

  /** The execution of [edits], planned as a refactoring plans it: in a read action on a pooled thread. */
  private fun execution(vararg edits: ModPlanEdit): ModPlanExecution {
    val plan = inBackground {
      val anchor = PsiManager.getInstance(myFixture.project).findDirectory(LocalFileSystem.getInstance().findFileByPath(myFixture.tempDirPath)!!)!!
      ModPlan.createPlan(edits.toList(), ModPlanConflicts.EMPTY, "Test refactoring", "refactoring.test", anchor, false)
    }
    return (plan as ModPlan.AcceptedPlan).execution
  }

  private fun textOf(file: VirtualFile): String = runReadActionBlocking { FileDocumentManager.getInstance().getDocument(file)!!.text }

  private fun edit(file: VirtualFile, newText: String) {
    val document = runReadActionBlocking { FileDocumentManager.getInstance().getDocument(file)!! }
    WriteCommandAction.runWriteCommandAction(myFixture.project) {
      document.setText(newText)
      PsiDocumentManager.getInstance(myFixture.project).commitDocument(document)
    }
  }
}
