// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.findDocument
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.pycharm.community.ide.impl.newProjectWizard.welcome.PyWelcome
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.jetbrains.python.Result
import com.jetbrains.python.errorProcessing.MessageError
import com.jetbrains.python.getOrThrow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.io.path.deleteExisting
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.writeText

@TestApplication
internal class PyWelcomeTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val tempDirFixture = tempPathFixture()
  private val project get() = projectFixture.get()
  private val tempDir get() = tempDirFixture.get()

  @Test // junit5-skill
  fun `the script is created in a directory that VFS replaced`(): Unit = timeoutRunBlocking {
    val dir = tempDir.resolve("project")
    val staleDir = createThenDelete(dir) { createDirectory() }
    withContext(Dispatchers.IO) { dir.createDirectory() }

    val psiFile = makeScript(staleDir).getOrThrow()

    val script = psiFile.virtualFile
    assertThat(script.toNioPath()).isEqualTo(dir.resolve("main.py")).content().contains("print_hi")
    assertThat(readAction { psiFile.text }).contains("print_hi")
    assertThat(textOf(script)).contains("print_hi")
  }

  @Test // junit5-skill
  fun `an existing script that VFS does not know stays unchanged`(): Unit = timeoutRunBlocking {
    val path = tempDir.resolve("main.py")
    val dir = withContext(Dispatchers.IO) {
      refreshAndFind(tempDir)!!.also {
        it.children // VFS now has the full list of children, without the script
        path.writeText("user_code = 1")
      }
    }

    val psiFile = makeScript(dir).getOrThrow()

    assertThat(psiFile.virtualFile.toNioPath()).isEqualTo(path).hasContent("user_code = 1")
  }

  @Test // junit5-skill
  fun `an opened directory that VFS replaced gets no script if it has a user file`(): Unit = timeoutRunBlocking {
    val dir = tempDir.resolve("opened")
    val staleDir = createThenDelete(dir) { createDirectory() }
    withContext(Dispatchers.IO) { dir.createDirectory().resolve("user.py").createFile() }

    PyWelcome.makeWelcomeScriptForOpenedDir(project, staleDir, interpreterHome = null)

    assertThat(dir.listDirectoryEntries()).containsExactly(dir.resolve("user.py"))
  }

  @Test // junit5-skill
  fun `an opened empty directory that VFS replaced gets the script`(): Unit = timeoutRunBlocking {
    val dir = tempDir.resolve("opened")
    val staleDir = createThenDelete(dir) { createDirectory() }
    withContext(Dispatchers.IO) { dir.createDirectory() }

    PyWelcome.makeWelcomeScriptForOpenedDir(project, staleDir, interpreterHome = null)

    assertThat(dir.resolve("main.py")).content().contains("print_hi")
  }

  @Test // junit5-skill
  fun `the text is written to a file that is open in an editor`(): Unit = timeoutRunBlocking {
    val file = withContext(Dispatchers.IO) { refreshAndFind(tempDir.resolve("open.py").createFile())!! }
    val psiFile = readAction { PsiManager.getInstance(project).findFile(file)!! }
    val document = readAction { file.findDocument()!! }
    val editor = withContext(Dispatchers.EDT) { EditorFactory.getInstance().createEditor(document, project) }
    try {
      PyWelcome.writeText(psiFile)
    }
    finally {
      withContext(Dispatchers.EDT) { EditorFactory.getInstance().releaseEditor(editor) }
    }

    assertThat(textOf(file)).contains("print_hi")
  }

  @Test // junit5-skill
  fun `a directory that no longer exists is an error`(): Unit = timeoutRunBlocking {
    val staleDir = createThenDelete(tempDir.resolve("deleted")) { createDirectory() }

    val error = makeScript(staleDir).errorOrNull!!

    assertThat(error.message).isEqualTo("Couldn't create welcome script: The directory does not exist")
  }

  @Test // junit5-skill
  fun `a script that cannot be written is an error`(): Unit = timeoutRunBlocking {
    val notDirectory = withContext(Dispatchers.IO) { refreshAndFind(tempDir.resolve("file.txt").createFile())!! }

    val error = makeScript(notDirectory).errorOrNull!!

    assertThat(error.message).startsWith("Couldn't create welcome script: java.io.IOException: ").contains(notDirectory.path)
  }

  /** Creates the script without a condition, as the New Project wizard does. */
  private suspend fun makeScript(dir: VirtualFile): Result<PsiFile, MessageError> =
    PyWelcome.makeWelcomeScript(project, dir) { _, createScriptFile -> createScriptFile() }

  /** Creates a file, then deletes it from the disk and from VFS. */
  private suspend fun createThenDelete(path: Path, create: Path.() -> Unit): VirtualFile = withContext(Dispatchers.IO) {
    path.create()
    val file = refreshAndFind(path)!!
    path.deleteExisting()
    file.refresh(false, false)
    assertThat(file.isValid).isFalse()
    file
  }

  private fun refreshAndFind(path: Path): VirtualFile? = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(path)

  private suspend fun textOf(file: VirtualFile): String = readAction { file.findDocument()!!.text }
}
