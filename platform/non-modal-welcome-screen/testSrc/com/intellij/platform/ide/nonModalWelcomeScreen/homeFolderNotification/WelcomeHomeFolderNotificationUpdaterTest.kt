// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.nonModalWelcomeScreen.homeFolderNotification

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.impl.text.AsyncEditorLoader
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.runInDumbMode
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListenerBackgroundable
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesProvider
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesService
import com.intellij.openapi.wm.ex.ProjectFrameCapability
import com.intellij.openapi.wm.ex.ProjectFrameUiPolicy
import com.intellij.openapi.wm.ex.WelcomeScreenProjectProvider
import com.intellij.platform.ide.nonModalWelcomeScreen.testProject
import com.intellij.platform.ide.nonModalWelcomeScreen.welcomeFiles.markAsWelcomeProject
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.assertNothingLogged
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RunInEdt
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.fileEditorManagerFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.ui.EditorNotifications
import com.intellij.ui.EditorNotificationsImpl
import com.intellij.util.application
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.JComponent
import kotlin.io.path.createDirectories
import kotlin.io.path.createParentDirectories
import kotlin.io.path.writeText

@TestApplication
@RunInEdt(writeIntent = true)
internal class WelcomeHomeFolderNotificationUpdaterTest {
  @TestDisposable
  lateinit var disposable: Disposable

  private val tempPath by tempPathFixture()

  private val homePath: Path get() = tempPath.resolve("real/testHome")

  @BeforeEach
  fun setUp() {
    homePath.createDirectories()
    ExtensionTestUtil.maskExtensions(
      ExtensionPointName<WelcomeScreenProjectProvider>("com.intellij.welcomeScreenProjectProvider"),
      listOf(TestWelcomeScreenProjectProvider(homePath)),
      disposable,
    )
  }

  @Test
  fun `a move out of the Home folder changes it`() {
    val file = file(homePath.resolve("notes.txt"))
    val outside = directory(tempPath.resolve("outside"))

    assertTrue(changesHome { file.move(this, outside) })
  }

  @Test
  fun `a move into a subfolder of the Home folder changes it`() {
    val file = file(tempPath.resolve("outside/notes.txt"))
    val subfolder = directory(homePath.resolve("folder"))

    assertTrue(changesHome { file.move(this, subfolder) })
  }

  @Test
  fun `a move into the Home folder through a symlink changes it`() {
    Files.createSymbolicLink(tempPath.resolve("link"), homePath.parent)
    val file = file(tempPath.resolve("outside/notes.txt"))
    val linkedHome = directory(tempPath.resolve("link/testHome"))

    assertTrue(changesHome { file.move(this, linkedHome) })
  }

  @Test
  fun `a rename in the Home folder changes it`() {
    val file = file(homePath.resolve("folder/notes.txt"))

    assertTrue(changesHome { file.rename(this, "notes.iml") })
  }

  @Test
  fun `a move and a rename outside the Home folder do not change it`() {
    val file = file(tempPath.resolve("outside/notes.txt"))
    val other = directory(tempPath.resolve("other"))

    assertFalse(changesHome { file.move(this, other) })
    assertFalse(changesHome { file.rename(this, "other.txt") })
  }

  @Test
  fun `a change of the file content in the Home folder does not change it`() {
    val file = file(homePath.resolve("notes.txt"))

    assertFalse(changesHome { file.setBinaryContent("new text".toByteArray()) })
  }

  @Test
  fun `unrelated VFS events do not compute frame capabilities`() {
    val file = file(homePath.resolve("notes.txt"))
    val outside = file(tempPath.resolve("outside/notes.txt"))
    val project = object : Project by testProject("OpenProject") {
      override fun isOpen(): Boolean = true
      override fun isInitialized(): Boolean = true
    }
    val provider = countCapabilities(project)

    withVfsListener(WelcomeHomeFolderNotificationUpdater(project)) {
      file.setBinaryContent("new text".toByteArray())
      outside.rename(this, "renamed.txt")
    }

    assertEquals(0, provider.calls)
  }

  @Test
  fun `a move before the project store is set skips frame capabilities`() {
    val file = file(tempPath.resolve("outside/notes.txt"))
    val home = directory(homePath)
    val project = object : Project by testProject("NewProject") {
      override fun isOpen(): Boolean = false
      override fun isInitialized(): Boolean = false
      override fun getName(): String = throw UninitializedPropertyAccessException("storeDescriptor has not been initialized")
    }
    val provider = countCapabilities(project) { it.name }

    assertNothingLogged {
      withVfsListener(WelcomeHomeFolderNotificationUpdater(project)) {
        file.move(this, home)
      }
    }

    assertEquals(0, provider.calls)
  }

  @Test
  fun `a move in an open project is handled while startup activities run`() {
    val file = file(tempPath.resolve("outside/notes.txt"))
    val home = directory(homePath)
    val project = object : Project by testProject("StartingProject") {
      override fun isOpen(): Boolean = true
      override fun isInitialized(): Boolean = false
    }
    val provider = countCapabilities(project)

    withVfsListener(WelcomeHomeFolderNotificationUpdater(project)) {
      file.move(this, home)
    }

    assertEquals(1, provider.calls)
  }

  private fun countCapabilities(project: Project, onCompute: (Project) -> Unit = {}): CountingProvider {
    val provider = CountingProvider(project, onCompute)
    ExtensionTestUtil.maskExtensions(ProjectFrameCapabilitiesService.EP_NAME, listOf(provider), disposable)
    return provider
  }

  private class CountingProvider(private val target: Project, private val onCompute: (Project) -> Unit) : ProjectFrameCapabilitiesProvider {
    var calls = 0
      private set

    override fun getCapabilities(project: Project): Set<ProjectFrameCapability> {
      if (project === target) {
        calls++
        onCompute(project)
      }
      return emptySet()
    }

    override fun getUiPolicy(project: Project, capabilities: Set<ProjectFrameCapability>): ProjectFrameUiPolicy? = null
  }

  /**
   * Runs [action] in a write action and tells if [changesWelcomeProjectDirectory] accepts one of its events after the change.
   */
  private fun changesHome(action: () -> Unit): Boolean {
    var result = false
    withVfsListener(object : BulkFileListenerBackgroundable {
      override fun after(events: List<VFileEvent>) {
        result = result || events.any(::changesWelcomeProjectDirectory)
      }
    }, action)
    return result
  }

  private fun withVfsListener(listener: BulkFileListenerBackgroundable, action: () -> Unit) {
    val connection = application.messageBus.connect(disposable)
    connection.subscribe(VirtualFileManager.VFS_CHANGES_BG, listener)
    try {
      runWriteAction(action)
    }
    finally {
      connection.disconnect()
    }
  }
}

@TestApplication
internal class WelcomeHomeFolderNotificationUpdaterEditorTest {
  @TestDisposable
  lateinit var disposable: Disposable

  private val projectFixture = projectFixture(openAfterCreation = true)
  private val fileEditorManagerFixture = projectFixture.fileEditorManagerFixture()
  private val tempPath by tempPathFixture()
  private val project: Project get() = projectFixture.get()
  private val notifications: EditorNotificationsImpl get() = EditorNotifications.getInstance(project) as EditorNotificationsImpl
  private val homePath: Path get() = tempPath.resolve("testHome")

  @BeforeEach
  fun setUp() {
    homePath.createDirectories()
    ExtensionTestUtil.maskExtensions(
      ExtensionPointName<WelcomeScreenProjectProvider>("com.intellij.welcomeScreenProjectProvider"),
      listOf(TestWelcomeScreenProjectProvider(homePath)),
      disposable,
    )
    markAsWelcomeProject(project, disposable)
  }

  @Test
  fun `moves and a rename update the banner of an open file`(): Unit = timeoutRunBlocking {
    val outside = directory(tempPath.resolve("outside"))
    val home = directory(homePath)
    val settings = directory(homePath.resolve(".idea"))
    val file = file(tempPath.resolve("outside/notes.txt"))
    val editor = open(file)
    assertNull(banner(editor))

    edtWriteAction { file.move(this, home) }
    assertNotNull(banner(editor))

    edtWriteAction { file.move(this, settings) }
    assertNull(banner(editor))

    edtWriteAction { file.move(this, home) }
    val beforeRename = banner(editor)
    assertNotNull(beforeRename)

    edtWriteAction { file.rename(this, "renamed.txt") }
    val afterRename = banner(editor)
    assertNotNull(afterRename)
    assertNotSame(beforeRename, afterRename)

    edtWriteAction { file.move(this, outside) }
    assertNull(banner(editor))
  }

  @Test
  fun `moving a directory in dumb mode updates the banner of its open file`(): Unit = timeoutRunBlocking {
    val home = directory(homePath)
    val file = file(tempPath.resolve("outside/folder/notes.txt"))
    val folder = file.parent
    val editor = open(file)
    assertNull(banner(editor))

    DumbService.getInstance(project).runInDumbMode {
      edtWriteAction { folder.move(this, home) }
      assertNotNull(banner(editor))
    }
  }

  private suspend fun open(file: VirtualFile): TextEditor {
    val editor = withContext(Dispatchers.EDT) {
      fileEditorManagerFixture.get().openFile(file, true).filterIsInstance<TextEditor>().single()
    }
    AsyncEditorLoader.awaitLoaded(editor.editor)
    notifications.updateNotifications(file)
    return editor
  }

  private suspend fun banner(editor: TextEditor): JComponent? {
    notifications.awaitUpdateJobs()
    return withContext(Dispatchers.EDT) {
      notifications.getNotificationPanels(editor).entries
        .firstOrNull { it.key.name == WelcomeHomeFolderNotificationProvider::class.java.name }?.value
    }
  }
}

private fun file(path: Path): VirtualFile {
  path.createParentDirectories().writeText("text")
  return LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)!!
}

private fun directory(path: Path): VirtualFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path.createDirectories())!!

private class TestWelcomeScreenProjectProvider(private val path: Path) : WelcomeScreenProjectProvider() {
  override fun getWelcomeScreenProjectPath(): Path = path

  override fun canOpenFilesFromSystemFileManager(filePath: Path): Boolean = false

  override fun doIsWelcomeScreenProject(project: Project): Boolean = false

  override fun doIsForceDisabledFileColors(): Boolean = false

  override fun doGetCreateNewFileProjectPrefix(): String = "testProject"
}
