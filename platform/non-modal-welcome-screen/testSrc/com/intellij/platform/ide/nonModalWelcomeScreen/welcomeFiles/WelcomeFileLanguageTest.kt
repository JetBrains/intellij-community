// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.nonModalWelcomeScreen.welcomeFiles

import com.intellij.icons.AllIcons
import com.intellij.ide.actions.WelcomeFilesRootType
import com.intellij.ide.scratch.ScratchFileService
import com.intellij.ide.ui.icons.icon
import com.intellij.ide.vfs.rpcId
import com.intellij.lang.Language
import com.intellij.lang.LanguageUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.FileTypes
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.project.projectId
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Checks the language of a Home file that [WelcomeFilesApi] gives to the status bar widget.
 */
@TestApplication
internal class WelcomeFileLanguageTest {
  @TestDisposable
  lateinit var disposable: Disposable

  private val projectFixture = projectFixture(openAfterCreation = true)

  private val project: Project
    get() = projectFixture.get()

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
  fun `language change sends the new file type`(): Unit = timeoutRunBlocking {
    markAsWelcomeProject(project, disposable)
    val file = createWelcomeFile()
    val api = WelcomeFilesApi.getInstance()
    val languages = Channel<String>(Channel.UNLIMITED)
    val job = launch {
      api.fileLanguage(project.projectId(), file.rpcId()).collect { languages.send(it.displayName) }
    }

    assertEquals(api.getLanguages().first { it.extension == "txt" }.displayName, languages.receive())
    val item = itemsWithoutLanguage(api).first()
    api.changeLanguage(project.projectId(), file.rpcId(), item.id)
    while (languages.receive() != item.displayName) {
      // The flow can send the old language once more before the file gets the new extension.
    }
    job.cancel()
  }

  @Test
  fun `file without an extension has the language of a txt file`(): Unit = timeoutRunBlocking {
    markAsWelcomeProject(project, disposable)
    val api = WelcomeFilesApi.getInstance()
    val txtFile = createWelcomeFile()
    val file = createWelcomeFile("Untitled")

    val expected = api.fileLanguage(project.projectId(), txtFile.rpcId()).first().displayName
    assertEquals(expected, api.fileLanguage(project.projectId(), file.rpcId()).first().displayName)
  }

  @Test
  fun `file with an extension of the list has the name of the list`(): Unit = timeoutRunBlocking {
    markAsWelcomeProject(project, disposable)
    val api = WelcomeFilesApi.getInstance()
    // The name comes from the list, also without the Python plugin.
    val item = api.getLanguages().first { it.extension == "py" }
    val file = createWelcomeFile("Untitled.py")

    assertEquals(item.displayName, api.fileLanguage(project.projectId(), file.rpcId()).first().displayName)
  }

  @Test
  fun `file with an extension outside the list has the extension as the name and the unknown icon`(): Unit = timeoutRunBlocking {
    markAsWelcomeProject(project, disposable)
    val file = createWelcomeFile("Untitled.welcomeFileLanguageTest")

    val language = WelcomeFilesApi.getInstance().fileLanguage(project.projectId(), file.rpcId()).first()

    assertEquals("welcomeFileLanguageTest", language.displayName)
    assertEquals(AllIcons.FileTypes.Unknown, language.icon?.icon())
  }

  @Test
  fun `language change adds the extension to a file without an extension`(): Unit = timeoutRunBlocking {
    markAsWelcomeProject(project, disposable)
    val file = createWelcomeFile("Untitled")
    val api = WelcomeFilesApi.getInstance()
    val item = itemsWithoutLanguage(api).first()

    api.changeLanguage(project.projectId(), file.rpcId(), item.id)

    assertEquals(item.extension, file.extension)
  }

  @Test
  fun `language change replaces an extension that has no file type`(): Unit = timeoutRunBlocking {
    markAsWelcomeProject(project, disposable)
    // A rename can give the file an extension of a plugin that is not installed.
    val file = createWelcomeFile("Untitled.welcomeFileLanguageTest")
    val api = WelcomeFilesApi.getInstance()
    val item = itemsWithoutLanguage(api).first()

    api.changeLanguage(project.projectId(), file.rpcId(), item.id)

    assertEquals("Untitled.${item.extension}", file.name)
  }

  @Test
  fun `language change renames a file to another extension of the same file type`(): Unit = timeoutRunBlocking {
    markAsWelcomeProject(project, disposable)
    val file = createWelcomeFile()
    val api = WelcomeFilesApi.getInstance()
    // Without the language plugins, the items have the unknown file type.
    val fileTypeManager = FileTypeManager.getInstance()
    val (first, second) = itemsWithoutLanguage(api).filter { fileTypeManager.getFileTypeByExtension(it.extension) == FileTypes.UNKNOWN }

    api.changeLanguage(project.projectId(), file.rpcId(), first.id)
    api.changeLanguage(project.projectId(), file.rpcId(), second.id)

    assertEquals("Untitled.${second.extension}", file.name)
  }

  @Test
  fun `undo of a language change gives the file its old name`(): Unit = timeoutRunBlocking {
    markAsWelcomeProject(project, disposable)
    val file = createWelcomeFile()
    val api = WelcomeFilesApi.getInstance()
    val item = itemsWithoutLanguage(api).first()
    api.changeLanguage(project.projectId(), file.rpcId(), item.id)
    assertEquals("Untitled.${item.extension}", file.name)

    withContext(Dispatchers.EDT) {
      val undoManager = UndoManager.getInstance(project)
      assertTrue(undoManager.isUndoAvailable(null))
      undoManager.undo(null)
    }

    assertEquals("Untitled.txt", file.name)
  }

  @Test
  fun `language mapping of a renamed file does not change the language`(): Unit = timeoutRunBlocking {
    markAsWelcomeProject(project, disposable)
    val file = createWelcomeFile()
    val language = TestLanguage()
    val mapping = ScratchFileService.getInstance().scratchesMapping
    try {
      // A rename of a file keeps the mapping of the language that the user selected before.
      edtWriteAction { mapping.setMapping(file, language) }

      val api = WelcomeFilesApi.getInstance()
      val expected = api.getLanguages().first { it.extension == "txt" }.displayName
      assertEquals(expected, api.fileLanguage(project.projectId(), file.rpcId()).first().displayName)
    }
    finally {
      edtWriteAction { mapping.setMapping(file, null) }
      language.unregisterLanguage(DefaultPluginDescriptor("WelcomeFileLanguageTest"))
    }
  }

  @Test
  fun `file outside the welcome project has no language`(): Unit = timeoutRunBlocking {
    val file = createWelcomeFile()

    assertNull(WelcomeFilesApi.getInstance().fileLanguage(project.projectId(), file.rpcId()).firstOrNull())
  }

  /**
   * Returns the items of the file types without a language. A change to such an item runs no code of a language plugin.
   */
  private suspend fun itemsWithoutLanguage(api: WelcomeFilesApi): List<WelcomeLanguageItem> {
    val fileTypeManager = FileTypeManager.getInstance()
    return api.getLanguages().filter { LanguageUtil.getFileTypeLanguage(fileTypeManager.getFileTypeByExtension(it.extension)) == null }
  }

  private suspend fun createWelcomeFile(name: String = "Untitled.txt"): VirtualFile {
    val file = edtWriteAction {
      WelcomeFilesRootType.Util.instance.findFile(project, name, ScratchFileService.Option.create_new_always)
    }
    createdFiles.add(file)
    return file
  }
}

private class TestLanguage : Language("WelcomeFileLanguageTest")
