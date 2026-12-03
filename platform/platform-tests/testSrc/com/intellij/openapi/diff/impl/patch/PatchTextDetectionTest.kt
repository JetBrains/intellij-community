// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.diff.impl.patch

import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileEditor.impl.LoadTextUtil
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.HeavyTestHelper
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TestDataFile
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import java.io.File

@TestDataPath("\$CONTENT_ROOT/testData/diff/patchTextDetection/")
@TestApplication
class PatchTextDetectionTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val moduleFixture = projectFixture.moduleFixture()
  private val projectStructureDirFixture = tempPathFixture()
  private lateinit var testName: String

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, true)
  }

  @Test
  fun testClassicalContextDiff() {
    doTest(true)
  }

  @Test
  fun testClassicalUnifiedDiff() {
    doTest(true)
  }

  @Test
  fun testContextDiffWithExtraInfo() {
    doTest(true)
  }

  @Test
  fun testIdeaPatch() {
    doTest(true)
  }

  @Test
  fun testRandomText() {
    doTest(false)
  }

  @Test
  fun testNormalDiff() {
    doTest(false)
  }

  private fun doTest(expected: Boolean) {
    val testDataPath = getTestDir(testName)
    createTestProjectStructure(testDataPath)
    val patchPath = "$testDataPath/test.patch"
    val patchFile = StandardFileSystems.local().refreshAndFindFileByPath(patchPath.replace(File.separatorChar, '/'))

    val patchContents = patchFile!!.contentsToByteArray()
    val patchText = LoadTextUtil.getTextByBinaryPresentation(patchContents, patchFile)
    assertEquals(expected, PatchReader.isPatchContent((patchText.toString())))
  }


  private fun createTestProjectStructure(rootPath: String) {
    HeavyTestHelper.createTestProjectStructure(moduleFixture.get(), rootPath, projectStructureDirFixture.get(), true)
    timeoutRunBlocking(context = Dispatchers.EDT) { PsiDocumentManager.getInstance(projectFixture.get()).commitAllDocuments() }
  }

  private fun getTestDir(@TestDataFile dirName: String): String {
    return PlatformTestUtil.getPlatformTestDataPath() + "diff/patchTextDetection/" + dirName
  }
}