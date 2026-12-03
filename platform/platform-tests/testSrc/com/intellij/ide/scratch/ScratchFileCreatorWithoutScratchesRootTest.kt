// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.scratch

import com.intellij.lang.LanguageUtil
import com.intellij.lang.xml.XMLLanguage
import com.intellij.openapi.Disposable
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Checks the platform scratch API when the scratch plugin is not loaded.
 * The test masks every root type, so the "Scratches" root is absent.
 */
@TestApplication
class ScratchFileCreatorWithoutScratchesRootTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  private val project: Project
    get() = projectFixture.get()

  @BeforeEach
  fun setUp(@TestDisposable disposable: Disposable) {
    ExtensionTestUtil.maskExtensions(RootType.ROOT_EP, emptyList(), disposable)
  }

  @Test
  fun testScratchesRootIsAbsent() {
    assertNull(ScratchUtil.findScratchesRootType())
  }

  @Test
  fun testFileIsNotInScratchesRoot() {
    val vFile = myFixture.configureByText("a.txt", "").virtualFile
    assertFalse(ScratchUtil.isInScratchesRoot(vFile))
    assertFalse(ScratchUtil.isScratch(vFile))
  }

  @Test
  fun testCreationReturnsNull() {
    val context = ScratchFileCreationHelper.Context()
    context.language = PlainTextLanguage.INSTANCE
    assertNull(ScratchFileCreator.doCreateNewScratch(project, context))
    assertNull(ScratchFileCreator.createScratchFile(project, "scratch.txt", PlainTextLanguage.INSTANCE, "text"))
  }

  @Test
  fun testFallbackCreatesTempFileWithText() {
    val file = ScratchFileCreator.createScratchOrTempFile(project, "dump.txt", PlainTextLanguage.INSTANCE, "text")!!
    assertEquals("dump.txt", file.name)
    assertEquals("text", VfsUtilCore.loadText(file))
    assertFalse(ScratchUtil.isScratch(file))
    assertFalse(ScratchUtil.isInScratchesRoot(file))
    // NonProjectFileWritingAccessProvider allows a file under the temp directory only outside unit-test mode,
    // so the test checks the location instead of the write access
    assertTrue(FileUtil.isAncestor(FileUtil.getTempDirectory(), file.path, true))
  }

  @Test
  fun testFallbackAddsLanguageExtension() {
    val file = ScratchFileCreator.createScratchOrTempFile(project, "scheme", XMLLanguage.INSTANCE, "<a/>")!!
    assertEquals("scheme.xml", file.name)
    assertEquals(XMLLanguage.INSTANCE, LanguageUtil.getFileLanguage(file))
  }

  @Test
  fun testFallbackPicksFreeName() {
    val first = ScratchFileCreator.createScratchOrTempFile(project, "same.txt", null, "1")!!
    val second = ScratchFileCreator.createScratchOrTempFile(project, "same.txt", null, "2")!!
    assertEquals("same.txt", first.name)
    assertEquals("same_1.txt", second.name)
    assertEquals("2", VfsUtilCore.loadText(second))
  }
}
