// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.nonModalWelcomeScreen.homeFolderNotification

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ex.WelcomeScreenProjectProvider
import com.intellij.platform.ide.nonModalWelcomeScreen.newProjectNotification.WelcomeScreenOpenFileNotificationProvider
import com.intellij.platform.ide.nonModalWelcomeScreen.testProject
import com.intellij.psi.PsiFileSystemItem
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createParentDirectories
import kotlin.io.path.writeText

@TestApplication
internal class WelcomeHomeFolderNotificationProviderTest {
  @TestDisposable
  lateinit var disposable: Disposable

  private val tempPath by tempPathFixture()

  private val homePath: Path get() = tempPath.resolve("real/testHome")

  /** The parent of [homePath] through a symlink, as `out/dev-data` of a monorepo dev run. */
  private val linkedHomePath: Path get() = tempPath.resolve("link/testHome")

  private val welcomeProject = testProject("TestWelcomeProject")

  private val welcomeScreenProjectProvider by lazy { TestWelcomeScreenProjectProvider(homePath, welcomeProject) }

  private val provider = WelcomeHomeFolderNotificationProvider()

  @BeforeEach
  fun setUp() {
    Disposer.register(disposable, welcomeProject)
    homePath.createDirectories()
    Files.createSymbolicLink(tempPath.resolve("link"), homePath.parent)
    ExtensionTestUtil.maskExtensions(
      ExtensionPointName<WelcomeScreenProjectProvider>("com.intellij.welcomeScreenProjectProvider"),
      listOf(welcomeScreenProjectProvider),
      disposable,
    )
  }

  @Test
  fun `a file in the Home folder gets the notification`() {
    assertNotNull(collect(welcomeProject, file(homePath.resolve("notes.txt"))))
  }

  @Test
  fun `a file in a subfolder of the Home folder gets the notification`() {
    assertNotNull(collect(welcomeProject, file(homePath.resolve("folder/nested/notes.txt"))))
  }

  @Test
  fun `a file in the Home folder gets the notification when the Home path has a symlink`() {
    welcomeScreenProjectProvider.path = linkedHomePath
    assertNotNull(collect(welcomeProject, file(homePath.resolve("notes.txt"))))
  }

  @Test
  fun `a file in the Home folder gets the notification when the file path has a symlink`() {
    homePath.resolve("notes.txt").writeText("text")
    assertNotNull(collect(welcomeProject, file(linkedHomePath.resolve("notes.txt"))))
  }

  @Test
  fun `a symlink to an external file gets the Home notification and suppresses Open folder`() {
    val target = tempPath.resolve("external.txt").apply { writeText("text") }
    val link = homePath.resolve("work/notes.txt").createParentDirectories()
    Files.createSymbolicLink(link, target)
    val openedFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(link)!!
    val openFolderProvider = object : WelcomeScreenOpenFileNotificationProvider() {}

    assertEquals(openedFile.parent, runReadActionBlocking { findEntryRemovedOnOpen(openedFile) })
    assertNotNull(collect(welcomeProject, openedFile))
    assertNull(runReadActionBlocking { openFolderProvider.collectNotificationData(welcomeProject, openedFile) })
  }

  @Test
  fun `a symlink under the configured Home path resolves to its entry under the canonical Home directory`() {
    welcomeScreenProjectProvider.path = linkedHomePath
    val target = tempPath.resolve("external.txt").apply { writeText("text") }
    val link = homePath.resolve("work/notes.txt").createParentDirectories()
    Files.createSymbolicLink(link, target)
    val fileSystem = LocalFileSystem.getInstance()
    val openedFile = fileSystem.refreshAndFindFileByNioFile(linkedHomePath.resolve("work/notes.txt"))!!
    val entry = fileSystem.refreshAndFindFileByNioFile(link.parent)!!

    assertEquals(entry, runReadActionBlocking { findEntryRemovedOnOpen(openedFile) })
  }

  @Test
  fun `the project configuration of the Home folder gets no notification`() {
    assertNull(collect(welcomeProject, file(homePath.resolve(".idea/workspace.xml"))))
    assertNull(collect(welcomeProject, file(homePath.resolve("testHome.iml"))))
  }

  @Test
  fun `a file outside the Home folder gets no notification`() {
    assertNull(collect(welcomeProject, file(tempPath.resolve("project/notes.txt"))))
  }

  @Test
  fun `a file of the Home folder in another project gets no notification`() {
    assertNull(collect(testProject("RegularProject"), file(homePath.resolve("notes.txt"))))
  }

  @Test
  fun `a DS Store file without PSI is named in the warning like any other entry`(): Unit = timeoutRunBlocking {
    file(homePath.resolve(".DS_Store"))

    val events = runMove(withNoPsiEntry = false, hasPsi = { it.name != ".DS_Store" })

    assertEquals(2, events.size)
    assertTrue(events.first().contains("<br>.DS_Store<br>"))
    assertEquals("move: anchor.txt", events.last())
  }

  @Test
  fun `the move warning lists a file ignored in the IDE settings`(): Unit = timeoutRunBlocking {
    val file = file(homePath.resolve("notes.user-ignored"))
    val fileTypeManager = FileTypeManager.getInstance()
    val (isIgnored, warningEntries) = edtWriteAction {
      val originalIgnoredFiles = fileTypeManager.ignoredFilesList
      try {
        fileTypeManager.setIgnoredFilesList("$originalIgnoredFiles;*.user-ignored")
        fileTypeManager.isFileIgnored(file) to getEntriesForMoveWarning(mapOf(file to null))
      }
      finally {
        fileTypeManager.setIgnoredFilesList(originalIgnoredFiles)
      }
    }

    assertTrue(isIgnored)
    assertEquals(setOf(file), warningEntries)
  }

  @Test
  fun `the move warning lists directories with system metadata names`() {
    val directories = listOf(".DS_Store", "Thumbs.db").map {
      val path = homePath.resolve(it).createDirectories()
      LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)!!
    }

    assertEquals(directories.toSet(), getEntriesForMoveWarning(directories.associateWith { null }))
  }

  @Test
  fun `the warning about entries without PSI precedes the move dialog`(): Unit = timeoutRunBlocking {
    val events = runMove()

    assertEquals(2, events.size)
    assertTrue(events.first().contains("no-psi.txt"))
    assertEquals("move: anchor.txt", events.last())
  }

  @Test
  fun `an entry whose PSI is invalid is named in the warning`(): Unit = timeoutRunBlocking {
    val entry = file(homePath.resolve("entry.txt"))

    val events = runMove(psiValid = { it != entry })

    assertTrue(events.first().contains("entry.txt"))
    assertEquals("move: anchor.txt", events.last())
  }

  @Test
  fun `every entry with valid PSI is in the move dialog`(): Unit = timeoutRunBlocking {
    file(homePath.resolve("entry.txt"))

    val events = runMove(withNoPsiEntry = false)

    assertEquals(listOf("move: anchor.txt, entry.txt"), events)
  }

  @Test
  fun `Move all includes files created outside the IDE after Home was cached`(): Unit = timeoutRunBlocking {
    val anchor = file(homePath.resolve("anchor.txt"))
    assertEquals(listOf(anchor), readAction { anchor.parent.children.toList() })
    homePath.resolve("external.txt").writeText("text")
    homePath.resolve("no-psi-external.txt").writeText("text")

    val events = runMove(withNoPsiEntry = false, anchor = anchor)

    assertEquals(2, events.size)
    assertTrue(events.first().contains("no-psi-external.txt"))
    assertEquals("move: anchor.txt, external.txt", events.last())
  }

  @Test
  fun `the project configuration is neither moved nor named in the warning`(): Unit = timeoutRunBlocking {
    file(homePath.resolve("testHome.iml"))
    file(homePath.resolve(".idea/workspace.xml"))

    val events = runMove(withNoPsiEntry = false)

    assertEquals(listOf("move: anchor.txt"), events)
  }

  @Test
  fun `the move dialog stays closed when the project closes during the warning`(): Unit = timeoutRunBlocking {
    val project = object : Project by welcomeProject {
      private var disposed = false

      override fun isDisposed(): Boolean = disposed

      override fun dispose() {
        disposed = true
      }
    }
    Disposer.register(disposable, project)

    val events = runMove(project, duringWarning = { Disposer.dispose(project) })

    assertEquals(1, events.size)
    assertTrue(events.single().contains("no-psi.txt"))
  }

  /**
   * Runs [moveEntriesRemovedOnOpen] for the Home file `anchor.txt` and returns the dialogs in their order.
   * A move dialog is `move: <sorted names>`, a warning is `warning <text>`.
   * With [withNoPsiEntry], Home also holds `no-psi.txt`. An entry has PSI when [hasPsi] accepts it.
   */
  private suspend fun runMove(
    project: Project = welcomeProject,
    psiValid: (VirtualFile) -> Boolean = { true },
    hasPsi: (VirtualFile) -> Boolean = { !it.name.startsWith("no-psi") },
    withNoPsiEntry: Boolean = true,
    duringWarning: () -> Unit = {},
    anchor: VirtualFile = file(homePath.resolve("anchor.txt")),
  ): List<String> {
    if (withNoPsiEntry) {
      file(homePath.resolve("no-psi.txt"))
    }
    val home = anchor.parent
    val events = mutableListOf<String>()
    val dialogsCompleted = CompletableDeferred<Unit>()
    withContext(Dispatchers.EDT) {
      moveEntriesRemovedOnOpen(
        project, anchor, home,
        findPsi = {
          assertFalse(ApplicationManager.getApplication().isDispatchThread)
          if (it.parent == home && hasPsi(it)) testPsi(it, psiValid) else null
        },
        showWarning = {
          events.add("warning $it")
          duringWarning()
          if (project.isDisposed) {
            dialogsCompleted.complete(Unit)
          }
        },
        showMove = { entries, _ ->
          events.add("move: " + entries.map { it.virtualFile.name }.sorted().joinToString())
          dialogsCompleted.complete(Unit)
        },
      )
    }
    dialogsCompleted.await()
    return withContext(Dispatchers.EDT) { events.toList() }
  }

  private fun testPsi(file: VirtualFile, psiValid: (VirtualFile) -> Boolean): PsiFileSystemItem {
    return Proxy.newProxyInstance(PsiFileSystemItem::class.java.classLoader, arrayOf(PsiFileSystemItem::class.java)) { _, method, _ ->
      when (method.name) {
        "getVirtualFile" -> file
        "isValid" -> psiValid(file)
        else -> error("Unexpected PSI method ${method.name}")
      }
    } as PsiFileSystemItem
  }

  private fun collect(project: Project, file: VirtualFile) = runReadActionBlocking { provider.collectNotificationData(project, file) }

  private fun file(path: Path): VirtualFile {
    path.createParentDirectories().writeText("text")
    return LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)!!
  }

  private class TestWelcomeScreenProjectProvider(var path: Path, private val welcomeProject: Project) : WelcomeScreenProjectProvider() {
    override fun getWelcomeScreenProjectPath(): Path = path

    override fun canOpenFilesFromSystemFileManager(filePath: Path): Boolean = false

    override fun doIsWelcomeScreenProject(project: Project): Boolean = project === welcomeProject

    override fun doIsForceDisabledFileColors(): Boolean = false

    override fun doGetCreateNewFileProjectPrefix(): String = "testProject"
  }
}
