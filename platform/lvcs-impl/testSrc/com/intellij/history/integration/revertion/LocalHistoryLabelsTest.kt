// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.history.integration.revertion

import com.intellij.history.Label
import com.intellij.history.LocalHistory
import com.intellij.history.LocalHistoryException
import com.intellij.history.integration.IntegrationFixture.Companion.createChildData
import com.intellij.history.integration.IntegrationFixture.Companion.createChildDirectory
import com.intellij.history.integration.IntegrationFixture.Companion.delete
import com.intellij.history.integration.IntegrationFixture.Companion.rename
import com.intellij.history.integration.LocalHistoryImpl
import com.intellij.history.integration.integrationFixture
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class LocalHistoryLabelsTest {
  private val fixture by integrationFixture()

  @Test
  fun testFileCreation() {
    val fileBeforeLabel = "first.txt"
    val fileAfterLabel = "second.txt"

    createChildData(fixture.root, fileBeforeLabel)
    val testLabel = LocalHistory.getInstance().putSystemLabel(fixture.project, "testLabel")
    createChildData(fixture.root, fileAfterLabel)

    testLabel.revert(fixture.project, fixture.root)

    assertNull(fixture.root.findChild(fileAfterLabel))
    assertNotNull(fixture.root.findChild(fileBeforeLabel))
  }

  @Test
  fun testFileCreationAsFirstAction() {
    val beforeFileCreated = LocalHistory.getInstance().putSystemLabel(fixture.project, "beforeFileCreated")

    val fileName = "foo.txt"
    createChildData(fixture.root, fileName)

    beforeFileCreated.revert(fixture.project, fixture.root)

    assertNull(fixture.root.findChild(fileName))
  }

  @Test
  fun testPutLabelAndRevertInstantly() {
    val fileName = "foo.txt"
    val content: Byte = 123
    createFile(fileName, content)

    val testLabel = LocalHistory.getInstance().putSystemLabel(fixture.project, "testLabel")
    testLabel.revert(fixture.project, fixture.root)

    val file = fixture.root.findChild(fileName)
    assertNotNull(file)
    assertEquals(content, file!!.contentsToByteArray()[0])
  }

  @Test
  fun testFileDeletion() {
    val fileName = "foo.txt"
    val content: Byte = 123
    var file: VirtualFile? = createFile(fileName, content)

    val beforeDeletion = LocalHistory.getInstance().putSystemLabel(fixture.project, "testLabel")
    delete(file!!)
    beforeDeletion.revert(fixture.project, fixture.root)

    file = fixture.root.findChild(fileName)
    assertNotNull(file)
    assertEquals(123, file!!.contentsToByteArray()[0].toInt())
  }

  @Test
  fun testFileDeletionWithContent() {
    val fileName = "foo.txt"
    var file: VirtualFile? = createChildData(fixture.root, fileName)

    val beforeContentChange = LocalHistory.getInstance().putSystemLabel(fixture.project, "beforeContentChange")
    fixture.setContent(file!!, 123)
    delete(file)
    beforeContentChange.revert(fixture.project, fixture.root)

    file = fixture.root.findChild(fileName)
    assertNotNull(file)
    assertEquals(0, file!!.contentsToByteArray().size)
  }

  @Test
  fun testParentAndChildRename() {
    val oldDirName = "dir"
    val oldFileName = "foo.txt"
    val content: Byte = 123
    var dir: VirtualFile? = createChildDirectory(fixture.root, oldDirName)
    var file: VirtualFile? = createChildData(dir!!, oldFileName)
    fixture.setContent(file!!, content)

    val newDirName = "dir2"
    val newFileName = "bar.txt"

    val localHistory = LocalHistory.getInstance()
    val beforeDirRename = localHistory.putSystemLabel(fixture.project, "beforeDirRename")
    rename(dir, newDirName)
    val beforeFileRename = localHistory.putSystemLabel(fixture.project, "beforeFileRename")
    rename(file, newFileName)

    beforeFileRename.revert(fixture.project, file)

    dir = fixture.root.findChild(newDirName)
    assertNotNull(dir)

    assertNull(dir!!.findChild(newFileName))
    file = dir.findChild(oldFileName)
    assertNotNull(file)
    assertEquals(content, file!!.contentsToByteArray()[0])

    beforeDirRename.revert(fixture.project, fixture.root)

    assertNull(fixture.root.findChild(newDirName))
    dir = fixture.root.findChild(oldDirName)
    assertNotNull(dir)
    assertNull(dir!!.findChild(newFileName))

    file = dir.findChild(oldFileName)
    assertNotNull(file)
    assertEquals(content, file!!.contentsToByteArray()[0])
  }

  @Test
  fun testRevertContentChange() {
    val fileName = "foo.txt"
    val initialContent: Byte = 1
    var file: VirtualFile? = createFile(fileName, initialContent)

    val beforeFileModified = LocalHistory.getInstance().putSystemLabel(fixture.project, "initialFileContent")
    for (content in byteArrayOf(2, 3, 4)) {
      fixture.setContent(file!!, content)
    }
    beforeFileModified.revert(fixture.project, fixture.root)

    file = fixture.root.findChild(fileName)
    assertNotNull(file)
    assertEquals(initialContent, file!!.contentsToByteArray()[0])
  }

  @Test
  fun testRevertContentChangeOnlyForFile() {
    val fileName1 = "foo.txt"
    val fileName2 = "foo2.txt"
    val initialContent: Byte = 1
    var file1: VirtualFile? = createFile(fileName1, initialContent)
    var file2: VirtualFile? = createFile(fileName2, initialContent)

    val beforeModifications = LocalHistory.getInstance().putSystemLabel(fixture.project, "beforeModifications")
    val lastContent: Byte = 10
    for (content in byteArrayOf(2, 3, 4, lastContent)) {
      fixture.setContent(file1!!, content)
      fixture.setContent(file2!!, content)
    }
    beforeModifications.revert(fixture.project, file1!!)

    file1 = fixture.root.findChild(fileName1)
    assertNotNull(file1)
    assertEquals(initialContent, file1!!.contentsToByteArray()[0])

    file2 = fixture.root.findChild(fileName2)
    assertNotNull(file2)
    assertEquals(lastContent, file2!!.contentsToByteArray()[0])
  }

  @Test
  fun testValidLabel() {
    createChildData(fixture.root, "foo.txt")
    val label = LocalHistory.getInstance().putSystemLabel(fixture.project, "testLabel")

    val found = timeoutRunBlocking { LocalHistory.getInstance().isLabelValid(fixture.project, label.id) }

    assertTrue(found)
  }

  @Test
  fun testInvalidLabels() {
    timeoutRunBlocking { LocalHistory.getInstance().isLabelValid(fixture.project, Label.NON_EXISTENT_ID) }.let {
      assertFalse(it)
    }

    timeoutRunBlocking { LocalHistory.getInstance().isLabelValid(fixture.project, "not-a-number") }.let {
      assertFalse(it)
    }

    timeoutRunBlocking { LocalHistory.getInstance().isLabelValid(fixture.project, "999999999") }.let {
      assertFalse(it)
    }
  }

  @Test
  fun testPurgedLabelIsInvalid() {
    val lh = LocalHistoryImpl.getInstanceImpl()
    timeoutRunBlocking {
      val label = lh.putSystemLabel(fixture.project, "testLabel")
      lh.cleanupForNextTest()
      assertFalse(lh.isLabelValid(fixture.project, label.id))
    }
  }

  @Test
  fun testRevertToLabelByIdRevertsContentChange() {
    val fileName = "foo.txt"
    val initialContent: Byte = 1
    val file = createFile(fileName, initialContent)

    val label = LocalHistory.getInstance().putSystemLabel(fixture.project, "initialFileContent")
    for (content in byteArrayOf(2, 3, 4)) {
      fixture.setContent(file, content)
    }

    timeoutRunBlocking {
      LocalHistory.getInstance().revertToLabel(fixture.project, label.id, fixture.root)
    }

    val reverted = fixture.root.findChild(fileName)
    assertNotNull(reverted)
    assertEquals(initialContent, reverted!!.contentsToByteArray()[0])
  }

  @Test
  fun testRevertToLabelByIdThrowsForNullInstanceId() {
    assertThrows(IllegalArgumentException::class.java) {
      timeoutRunBlocking {
        LocalHistory.getInstance().revertToLabel(fixture.project, Label.NON_EXISTENT_ID, fixture.root)
      }
    }
  }

  @Test
  fun testRevertToLabelByIdThrowsForNonNumericId() {
    assertThrows(IllegalArgumentException::class.java) {
      timeoutRunBlocking {
        LocalHistory.getInstance().revertToLabel(fixture.project, "not-a-number", fixture.root)
      }
    }
  }

  @Test
  fun testRevertToLabelByIdThrowsForUnknownNumericId() {
    assertThrows(LocalHistoryException::class.java) {
      timeoutRunBlocking {
        LocalHistory.getInstance().revertToLabel(fixture.project, "999999999", fixture.root)
      }
    }
  }

  private fun createFile(fileName: String, content: Byte): VirtualFile {
    val file = createChildData(fixture.root, fileName)
    fixture.setContent(file, content)
    return file
  }
}
