// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.move

import com.intellij.ide.CopyPasteDelegator
import com.intellij.ide.PsiCopyPasteManager
import com.intellij.ide.projectView.impl.ProjectViewDropTarget
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.LangDataKeys
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiReference
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.ui.treeStructure.Tree
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import javax.swing.JLabel
import javax.swing.tree.TreePath
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * A move of the elements of a frame guest from a component of the frame owner runs in the guest, see
 * [MoveHandler.moveProjectOf].
 *
 * One project owns the frame, a second project is its guest, and a third project has a frame of its own.
 */
@TestApplication
class FrameGuestMoveProjectTest {
  private val ownerFixture = projectFixture(openAfterCreation = true)
  private val guestFixture = projectFixture(openAfterCreation = true)
  private val otherFixture = projectFixture(openAfterCreation = true)
  private val directoryFixture = tempPathFixture()

  @TestDisposable
  private lateinit var disposable: Disposable

  private val owner: Project get() = ownerFixture.get()
  private val guest: Project get() = guestFixture.get()
  private val other: Project get() = otherFixture.get()

  @BeforeEach
  fun joinGuest() {
    WindowManagerEx.getInstanceEx().addFrameGuest(owner, guest)
  }

  @AfterEach
  fun leaveGuest() {
    WindowManagerEx.getInstanceEx().removeFrameGuest(guest)
  }

  @Test
  fun `a move of the elements of a frame guest runs in the guest`(): Unit = timeoutRunBlocking {
    val file = psiFile(guest, "from/file.txt")

    assertSame(guest, readAction { MoveHandler.moveProjectOf(owner, arrayOf(file)) })
  }

  @Test
  fun `a move of the elements of a project of another frame runs in the project of the component`(): Unit = timeoutRunBlocking {
    val file = psiFile(other, "from/file.txt")

    assertSame(owner, readAction { MoveHandler.moveProjectOf(owner, arrayOf(file)) })
  }

  @Test
  fun `a move of the elements of two projects, and of no element, runs in the project of the component`(): Unit = timeoutRunBlocking {
    val ownerFile = psiFile(owner, "from/owner.txt")
    val guestFile = psiFile(guest, "from/guest.txt")

    assertSame(owner, readAction { MoveHandler.moveProjectOf(owner, arrayOf(ownerFile, guestFile)) })
    assertSame(owner, readAction { MoveHandler.moveProjectOf(owner, PsiElement.EMPTY_ARRAY) })
  }

  @Test
  fun `a drop of a file of a frame guest onto a tree of the frame owner gives the guest to the Move handler`(): Unit = timeoutRunBlocking {
    val file = psiFile(guest, "from/file.txt")
    val target = psiDirectory(guest, "to")
    val moveProjects = moveProjects()
    val dropTarget = object : ProjectViewDropTarget(Tree(), owner) {
      override fun getPsiElement(path: TreePath): PsiElement? = null

      override fun getModule(element: PsiElement): Module? = null
    }

    withContext(Dispatchers.EDT) {
      dropTarget.createMoveHandler().doDrop(ProjectViewDropTarget.DropContext(arrayOf(file), target, null))
    }

    assertEquals(listOf(guest), moveProjects)
  }

  @Test
  fun `a paste of a cut file of a frame guest in a component of the frame owner gives the guest to the Move handler`(): Unit = timeoutRunBlocking {
    val file = psiFile(guest, "from/file.txt")
    val target = psiDirectory(guest, "to")
    val moveProjects = moveProjects()
    val context = DataContext { dataId -> if (LangDataKeys.PASTE_TARGET_PSI_ELEMENT.`is`(dataId)) target else null }

    withContext(Dispatchers.EDT) {
      PsiCopyPasteManager.getInstance().setElements(arrayOf(file), false)
      try {
        (CopyPasteDelegator(owner, JLabel()).pasteProvider as CopyPasteDelegator.MyEditable).performDefaultPaste(context)
      }
      finally {
        PsiCopyPasteManager.getInstance().clear()
      }
    }

    assertEquals(listOf(guest), moveProjects)
  }

  /**
   * Puts one Move handler in the place of all handlers of the platform. It takes each move, moves nothing, and the
   * list gets the project of each move.
   *
   * The Move action asks the handlers only for a project in the smart mode, so the call waits for the indexes.
   */
  private suspend fun moveProjects(): List<Project> {
    val projects = CopyOnWriteArrayList<Project>()
    val handler = object : MoveHandlerDelegate() {
      override fun canMove(elements: Array<out PsiElement>, targetContainer: PsiElement?, reference: PsiReference?): Boolean = true

      override fun doMove(project: Project, elements: Array<out PsiElement>, targetContainer: PsiElement?, callback: MoveCallback?) {
        projects.add(project)
      }
    }
    ExtensionTestUtil.maskExtensions(MoveHandlerDelegate.EP_NAME, listOf(handler), disposable)
    for (project in listOf(owner, guest)) {
      IndexingTestUtil.suspendUntilIndexesAreReady(project)
    }
    return projects
  }

  private suspend fun psiFile(project: Project, path: String): PsiFile {
    val nioPath = directoryFixture.get().resolve(path)
    withContext(Dispatchers.IO) {
      nioPath.parent.createDirectories()
      nioPath.writeText("")
    }
    val file = checkNotNull(virtualFile(nioPath)) { "No file $nioPath" }
    return readAction { checkNotNull(PsiManager.getInstance(project).findFile(file)) { "No PSI of $nioPath" } }
  }

  private suspend fun psiDirectory(project: Project, path: String): PsiDirectory {
    val nioPath = directoryFixture.get().resolve(path)
    withContext(Dispatchers.IO) { nioPath.createDirectories() }
    val directory = checkNotNull(virtualFile(nioPath)) { "No directory $nioPath" }
    return readAction { checkNotNull(PsiManager.getInstance(project).findDirectory(directory)) { "No PSI of $nioPath" } }
  }

  private suspend fun virtualFile(path: Path): VirtualFile? = withContext(Dispatchers.IO) {
    VirtualFileManager.getInstance().refreshAndFindFileByNioPath(path)
  }
}
