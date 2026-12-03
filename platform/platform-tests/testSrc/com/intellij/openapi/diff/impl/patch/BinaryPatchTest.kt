// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.diff.impl.patch

import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vcs.changes.patch.BinaryPatchWriter.writeBinaries
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TestDataFile
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import java.io.StringWriter
import java.nio.file.Paths

@TestDataPath("\$CONTENT_ROOT/testData/diff/binaryPatch/")
@TestApplication
class BinaryPatchTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private lateinit var testName: String

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, true)
  }

  var dataFileName = "data.bin"
  var filePatchName = "file.patch"

  @Test
  fun testAddedPng() {
    doTest()
  }

  @Test
  fun testAddedEmptyPng() {
    doTest()
  }

  @Test
  fun testAddedGif() {
    doTest()
  }

  @Test
  fun testLen1() {
    doTest()

  }

  @Test
  fun testLen2() {
    doTest()
  }

  @Test
  fun testLen3() {
    doTest()
  }

  @Test
  fun testLetterXasLen() {
    doTest()
  }

  @Test
  fun testReversePatchCreation() {
    doTest(true)
  }

  private fun doTest(reverse: Boolean = false) {
    val testDataPath = Paths.get(getTestDir(testName))
    val dataFile = testDataPath.resolve(dataFileName).toFile()
    dataFile.setExecutable(false)
    val decodedContentBytes = FileUtil.loadFileBytes(dataFile)
    val encodedFile = testDataPath.resolve(filePatchName)
    val stringWriter = StringWriter()
    val binaryPatch = if (reverse) BinaryFilePatch(decodedContentBytes, null) else BinaryFilePatch(null, decodedContentBytes)
    binaryPatch.beforeName = dataFileName
    binaryPatch.afterName = dataFileName
    writeBinaries(projectFixture.get(), testDataPath, listOf(binaryPatch), stringWriter)
    assertEquals(FileUtil.loadFile(encodedFile.toFile(), true), stringWriter.toString())
    val reader = PatchReader(encodedFile)
    reader.parseAllPatches()
    val patches = reader.allPatches
    assertTrue(patches.size == 1)
    assertTrue(binaryPatch.afterContent.contentEquals((patches.first() as BinaryFilePatch).afterContent))
  }

  private fun getTestDir(@TestDataFile dirName: String): String {
    return PlatformTestUtil.getPlatformTestDataPath() + "diff/binaryPatch/" + dirName
  }
}