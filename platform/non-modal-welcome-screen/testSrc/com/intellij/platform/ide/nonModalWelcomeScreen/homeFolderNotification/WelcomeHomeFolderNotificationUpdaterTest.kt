// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.nonModalWelcomeScreen.homeFolderNotification

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.wm.ex.WelcomeScreenProjectProvider
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.junit5.RunInEdt
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.util.application
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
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

  /**
   * Runs [action] in a write action and tells if [changesWelcomeProjectDirectory] accepts one of its events after the change.
   */
  private fun changesHome(action: () -> Unit): Boolean {
    var result = false
    val connection = application.messageBus.connect(disposable)
    connection.subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
      override fun after(events: List<VFileEvent>) {
        result = result || events.any(::changesWelcomeProjectDirectory)
      }
    })
    try {
      runWriteAction(action)
    }
    finally {
      connection.disconnect()
    }
    return result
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
}
