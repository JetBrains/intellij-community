// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.editorconfig.configmanagement

import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.fileEditor.impl.LoadTextUtil
import com.intellij.openapi.vfs.CharsetToolkit
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.encoding.EncodingManager
import com.intellij.openapi.vfs.encoding.EncodingProjectManager
import com.intellij.openapi.vfs.encoding.EncodingProjectManagerImpl
import com.intellij.openapi.vfs.encoding.EncodingProjectManagerImpl.BOMForNewUTF8Files
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TemporaryDirectory.Companion.generateTemporaryPath
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.editorconfig.Utils
import org.editorconfig.configmanagement.EditorConfigEncodingCache.Companion.getInstance
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files

@TestApplication
class EditorConfigEncodingTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val settingsFixture by editorConfigFileSettingsFixture(projectFixture, "plugins/editorconfig/testData/org/editorconfig/configmanagement/encoding")
  private val tempDir by tempPathFixture()
  private val project get() = projectFixture.get()
  private val testDataPath get() = settingsFixture.testDataPath
  private lateinit var testMethodName: String

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    testMethodName = testInfo.testMethod.get().name
  }

  @AfterEach
  fun tearDown() {
    getInstance().reset()
  }

  @Test
  fun testUtf8Bom() {
    val newFile = createTargetFile()
    assertArrayEquals(CharsetToolkit.UTF8_BOM, newFile.bom)
  }

  @Test
  fun testOverridden() {
    val newFile = createTargetFile()
    val charset = EncodingManager.getInstance().getEncoding(newFile, true)
    assertEquals(StandardCharsets.ISO_8859_1, charset)
  }

  @Test
  fun testForcedUtf8() {
    val newFile = createTargetFile()
    val dir = newFile.parent
    val editorConfig = dir.findChild(Utils.EDITOR_CONFIG_FILE_NAME)
    assertNotNull(editorConfig)
    val charset = editorConfig!!.charset
    assertEquals(StandardCharsets.UTF_8, charset)
  }

  // IDEA-317486
  @Test
  fun testSpaceAndCommentAfterCharset() {
    val newFile = createTargetFile()
    val charset = EncodingManager.getInstance().getEncoding(newFile, true)
    assertEquals(StandardCharsets.ISO_8859_1, charset)
  }

  @Test
  fun testUtf8OverridesProjectBom(): Unit = withProjectBom(BOMForNewUTF8Files.ALWAYS) {
    val newFile = createNewFile("test.txt")
    assertNull(newFile.bom)
    assertSavedBytes(newFile, null)
  }

  @Test
  fun testUtf8BomOverridesProjectNoBom(): Unit = withProjectBom(BOMForNewUTF8Files.NEVER) {
    val newFile = createNewFile("test.txt")
    assertArrayEquals(CharsetToolkit.UTF8_BOM, newFile.bom)
    assertSavedBytes(newFile, CharsetToolkit.UTF8_BOM)
  }

  @Test
  fun testUnsetCharsetUsesProjectBom(): Unit = withProjectBom(BOMForNewUTF8Files.ALWAYS) {
    assertArrayEquals(CharsetToolkit.UTF8_BOM, createNewFile("test.txt").bom)
  }

  @Test
  fun testInvalidCharsetUsesProjectBom(): Unit = withProjectBom(BOMForNewUTF8Files.ALWAYS) {
    assertArrayEquals(CharsetToolkit.UTF8_BOM, createNewFile("test.txt").bom)
  }

  @Test
  fun testDisabledEditorConfigUsesProjectBom(): Unit = withProjectBom(BOMForNewUTF8Files.ALWAYS) {
    Utils.isEnabledInTests = false
    assertArrayEquals(CharsetToolkit.UTF8_BOM, createNewFile("test.txt").bom)
  }

  @Test
  fun testNonUtf8CharsetGetsNoBom(): Unit = withProjectBom(BOMForNewUTF8Files.ALWAYS) {
    assertNull(createNewFile("test.txt").bom)
  }

  @Throws(IOException::class)
  private fun createTargetFile(): VirtualFile {
    val dir = generateTemporaryPath(PlatformTestUtil.getTestName(testMethodName, true), tempDir)
    Files.createDirectories(dir)
    Files.copy(testDataPath.resolve(".editorconfig"), dir.resolve(".editorconfig"))
    val targetDir = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(dir)
    val file = WriteAction.computeAndWait<VirtualFile, IOException> { targetDir!!.createChildData(this, "test.txt") }
    getInstance().computeAndCacheEncoding(project, file)
    return file
  }

  private fun createNewFile(name: String, relativeDir: String = ""): VirtualFile {
    val dir = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(testDataPath.resolve(relativeDir))!!
    return WriteAction.computeAndWait<VirtualFile, IOException> { dir.createChildData(this, name) }
  }

  private fun assertSavedBytes(file: VirtualFile, expectedBom: ByteArray?) {
    val text = "text"
    WriteAction.runAndWait<IOException> { LoadTextUtil.write(project, file, this, text, -1) }
    val expected = (expectedBom ?: ByteArray(0)) + text.toByteArray(StandardCharsets.UTF_8)
    assertArrayEquals(expected, Files.readAllBytes(file.toNioPath()))
  }

  private fun withProjectBom(option: BOMForNewUTF8Files, action: () -> Unit) {
    val manager = EncodingProjectManager.getInstance(project) as EncodingProjectManagerImpl
    val oldOption = manager.bomForNewUTF8Files
    val oldCharsetName = manager.defaultCharsetName
    manager.defaultCharsetName = CharsetToolkit.UTF8
    manager.setBOMForNewUtf8Files(option)
    try {
      action()
    }
    finally {
      manager.setBOMForNewUtf8Files(oldOption)
      manager.defaultCharsetName = oldCharsetName
    }
  }
}
