// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileChooser.actions

import com.intellij.ide.GeneralSettings
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.EDT
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.utils.io.createDirectory
import com.intellij.util.io.TrashBin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@TestApplication
class VirtualFileDeleteProviderTest {
  private val tempDirFixture = vfsDeletedTempPathFixture()
  private val tempDir: Path get() = tempDirFixture.get()

  @TestDisposable
  lateinit var disposable: Disposable

  @Test
  fun `the provider deletes the selected files and keeps the order of the selection array`(): Unit = timeoutRunBlocking {
    val files = createFiles("selected", 50)
    val settings = GeneralSettings.getInstance()
    val deletingToBin = settings.isDeletingToBin
    settings.isDeletingToBin = false
    Disposer.register(disposable) { settings.isDeletingToBin = deletingToBin }
    TestDialogManager.setTestDialog(TestDialog.OK, disposable)

    val selection = files.reversed().toTypedArray()
    withContext(Dispatchers.EDT) {
      VirtualFileDeleteProvider().deleteElement(
        SimpleDataContext.builder().add(CommonDataKeys.VIRTUAL_FILE_ARRAY, selection).build()
      )
    }

    assertTrue(files.none { it.isValid || Files.exists(it.toNioPath()) })
    assertEquals(files.reversed(), selection.toList(), "the provider must not sort the array of the data context")
  }

  @Test
  fun `the trash check gives the same result as the check of one file`() {
    val files = createFiles("dir", 2)
    val checked = files + files.first().parent
    val check = TrashBin.createCanMoveToTrashCheck()

    assertEquals(checked.map { TrashBin.canMoveToTrash(it) }, checked.map { check.test(it) })
  }

  private fun createFiles(dirName: String, count: Int): List<VirtualFile> {
    val dir = tempDir.createDirectory(dirName)
    repeat(count) { Files.writeString(dir.resolve("file$it.txt"), "$it") }
    val vDir = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dir)!!
    vDir.refresh(false, true)
    return vDir.children.sortedBy { it.name }
  }
}
