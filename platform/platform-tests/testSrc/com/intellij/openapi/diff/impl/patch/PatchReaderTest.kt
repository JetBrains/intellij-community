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
import com.intellij.vcs.log.util.VcsUserUtil
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import java.io.File

@TestDataPath("\$CONTENT_ROOT/testData/diff/patchReader/")
@TestApplication
class PatchReaderTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val moduleFixture = projectFixture.moduleFixture()
  private val projectStructureDirFixture = tempPathFixture()
  private lateinit var testName: String

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, true)
  }

  private val author = VcsUserUtil.createUser("D D", "aaaa@gmail.com")
  private val doubleSurname = VcsUserUtil.createUser("D D-D", "aaaa@gmail.com")
  private val longName = VcsUserUtil.createUser("very long author-surname", "aaaa@gmail.com")
  private val baseRevision = "d48bebc211cc216aaa78bdf25d7f0b0143d6333b"
  private val subjectLine = "Subject line"

  @Test
  @Throws(Exception::class)
  fun testPatchWithFileModeChangedOnly() {
    doTestPatchCount(1)
  }

  @Test
  @Throws(Exception::class)
  fun testPatchWithFileModeAndOther() {
    doTestPatchCount(2)
  }

  @Test
  @Throws(Exception::class)
  fun testPatchHeader() {
    doTest(PatchFileHeaderInfo(subjectLine, author, baseRevision))
  }

  @Test
  @Throws(Exception::class)
  fun testPatchHeaderWithMultiLineMessage() {
    doTest(PatchFileHeaderInfo("$subjectLine\n\n* another line", author, baseRevision))
  }

  @Test
  @Throws(Exception::class)
  fun testPatchHeaderMessageWithNoPatchPart() {
    doTest(PatchFileHeaderInfo(subjectLine, author, baseRevision))
  }

  @Test
  @Throws(Exception::class)
  fun testPatchHeaderWithoutBase() {
    doTest(PatchFileHeaderInfo(subjectLine, author, null))
  }

  @Test
  @Throws(Exception::class)
  fun testPatchHeaderWithoutAuthor() {
    doTest(PatchFileHeaderInfo(subjectLine, null, baseRevision))
  }

  @Test
  @Throws(Exception::class)
  fun testPatchHeaderWithoutMessage() {
    doTest(PatchFileHeaderInfo("", author, baseRevision))
  }

  @Test
  @Throws(Exception::class)
  fun testPatchHeaderWithoutAdditionalInfo() {
    doTest(PatchFileHeaderInfo("", null, null))
  }

  @Test
  @Throws(Exception::class)
  fun testPatchHeaderAdditionalInfoInWrongPlace() {
    doTest(PatchFileHeaderInfo("", null, null))
  }

  @Test
  @Throws(Exception::class)
  fun testPatchHeaderWithNoStateInfo() {
    doTest(PatchFileHeaderInfo(subjectLine, author, baseRevision))
  }

  @Test
  @Throws(Exception::class)
  fun testPatchHeaderWithDoubleSurname() {
    doTest(PatchFileHeaderInfo(subjectLine, doubleSurname, baseRevision))
  }

  @Test
  @Throws(Exception::class)
  fun testPatchHeaderWithLongName() {
    doTest(PatchFileHeaderInfo(subjectLine, longName, baseRevision))
  }

  @Test
  @Throws(Exception::class)
  fun testNotAPatch() {
    assertThrows(PatchSyntaxException::class.java) {
      read()
    }
  }

  @Test
  @Throws(Exception::class)
  fun testDevNullNewNameInGitHeaderOfBinaryPatch() {
    assertThrows(PatchSyntaxException::class.java) {
      read()
    }
  }

  @Test
  @Throws(Exception::class)
  fun testDevNullOldNameInGitHeaderOfBinaryPatch() {
    assertThrows(PatchSyntaxException::class.java) {
      read()
    }
  }

  @Test
  @Throws(Exception::class)
  fun testDevNullNewNameInGitHeaderWithoutContent() {
    assertThrows(PatchSyntaxException::class.java) {
      read()
    }
  }

  @Test
  @Throws(Exception::class)
  fun testDevNullOldNameInGitHeaderWithoutContent() {
    assertThrows(PatchSyntaxException::class.java) {
      read()
    }
  }

  @Test
  @Throws(Exception::class)
  fun testDevNullNewNameInGitHeaderOfTextDeletion() {
    val patch = read().allPatches.single()

    assertTrue(patch.isDeletedFile)
    assertEquals("A.txt", patch.beforeName)
    assertEquals("A.txt", patch.afterName)
  }

  @Test
  @Throws(Exception::class)
  fun testDevNullOldNameInGitHeaderOfTextCreation() {
    val patch = read().allPatches.single()

    assertTrue(patch.isNewFile)
    assertEquals("B.txt", patch.beforeName)
    assertEquals("B.txt", patch.afterName)
  }

  @Test
  @Throws(Exception::class)
  fun testIdeaPatchWithRevision() {
    val actual = read()
    val patch = actual.allPatches.single()

    assertEquals("(revision $baseRevision)", patch.beforeVersionId)
    assertEquals("(date 1718781070896)", patch.afterVersionId)
    assertEquals(PatchFileHeaderInfo(subjectLine, null, null), actual.patchFileInfo)
  }

  @Test
  @Throws(Exception::class)
  fun testPatchFromGitDiff() {
    val actual = read()
    val patch = actual.allPatches.single()

    assertEquals("2904247b52d1f", patch.beforeVersionId)
    assertEquals("817709f1a6fb1", patch.afterVersionId)
    assertEquals(PatchFileHeaderInfo("", null, null), actual.patchFileInfo)
  }

  @Test
  @Throws(Exception::class)
  fun testWindowsPathInPatch() {
    val actual = read()
    val patch = actual.allPatches.single()

    assertEquals("C:\\Users\\test\\AppData\\a.yaml", patch.beforeName)
    assertEquals("C:\\Users\\test\\AppData\\a.yaml", patch.afterName)
  }

  @Test
  @Throws(Exception::class)
  fun testOriginalLineNumbers() {
    val actual = read()
    val patch = actual.allPatches.single() as TextFilePatch
    val hunk = patch.hunks.single()
    val lines = hunk.lines

    // Verify that PatchLine objects have original line numbers from the diff file
    assertTrue(lines.isNotEmpty(), "Should have at least one line")
    
    // Check that line numbers are properly set (not all -1)
    val hasValidLineNumbers = lines.any { it.patchFileLineNumber >= 0 }
    assertTrue(hasValidLineNumbers, "At least some lines should have valid original line numbers")
    
    // Verify specific line numbers based on the test patch structure
    assertEquals(7, lines.size, "Expected 7 lines in the patch")
    
    // Assert specific original line numbers for each line based on actual debug output:
    // Line 0: CONTEXT, 'first line', originalLineNumber=3
    assertEquals(3, lines[0].patchFileLineNumber, "First line original line number")
    assertEquals(PatchLine.Type.CONTEXT, lines[0].type, "First line should be context")
    assertEquals("first line", lines[0].text, "First line text")
    
    // Line 1: REMOVE, 'second line', originalLineNumber=4
    assertEquals(4, lines[1].patchFileLineNumber, "Second line original line number")
    assertEquals(PatchLine.Type.REMOVE, lines[1].type, "Second line should be deleted")
    assertEquals("second line", lines[1].text, "Second line text")
    
    // Line 2: ADD, 'second line modified', originalLineNumber=5
    assertEquals(5, lines[2].patchFileLineNumber, "Third line original line number")
    assertEquals(PatchLine.Type.ADD, lines[2].type, "Third line should be added")
    assertEquals("second line modified", lines[2].text, "Third line text")
    
    // Line 3: ADD, 'new line added', originalLineNumber=6
    assertEquals(6, lines[3].patchFileLineNumber, "Fourth line original line number")
    assertEquals(PatchLine.Type.ADD, lines[3].type, "Fourth line should be added")
    assertEquals("new line added", lines[3].text, "Fourth line text")
    
    // Line 4: CONTEXT, 'third line', originalLineNumber=7
    assertEquals(7, lines[4].patchFileLineNumber, "Fifth line original line number")
    assertEquals(PatchLine.Type.CONTEXT, lines[4].type, "Fifth line should be context")
    assertEquals("third line", lines[4].text, "Fifth line text")
    
    // Line 5: CONTEXT, 'fourth line', originalLineNumber=8
    assertEquals(8, lines[5].patchFileLineNumber, "Sixth line original line number")
    assertEquals(PatchLine.Type.CONTEXT, lines[5].type, "Sixth line should be context")
    assertEquals("fourth line", lines[5].text, "Sixth line text")
    
    // Line 6: CONTEXT, 'fifth line', originalLineNumber=9
    assertEquals(9, lines[6].patchFileLineNumber, "Seventh line original line number")
    assertEquals(PatchLine.Type.CONTEXT, lines[6].type, "Seventh line should be context")
    assertEquals("fifth line", lines[6].text, "Seventh line text")
  }

  private fun doTestPatchCount(expected: Int) {
    val actual = read().allPatches.size
    assertEquals(expected, actual)
  }

  private fun doTest(expected: PatchFileHeaderInfo) {
    val actual = read().patchFileInfo
    assertEquals(expected, actual)
  }

  private fun read(): PatchReader {
    val testDataPath = getTestDir(testName)
    createTestProjectStructure(testDataPath)
    val patchPath = "$testDataPath/test.patch"
    val patchFile = StandardFileSystems.local().refreshAndFindFileByPath(patchPath.replace(File.separatorChar, '/'))

    val patchContents = patchFile!!.contentsToByteArray()
    val patchText = LoadTextUtil.getTextByBinaryPresentation(patchContents, patchFile)
    val patchReader = PatchReader(patchText.toString())
    patchReader.parseAllPatches()
    return patchReader
  }


  private fun createTestProjectStructure(rootPath: String) {
    HeavyTestHelper.createTestProjectStructure(moduleFixture.get(), rootPath, projectStructureDirFixture.get(), true)
    timeoutRunBlocking(context = Dispatchers.EDT) { PsiDocumentManager.getInstance(projectFixture.get()).commitAllDocuments() }
  }

  private fun getTestDir(@TestDataFile dirName: String): String {
    return PlatformTestUtil.getPlatformTestDataPath() + "diff/patchReader/" + dirName
  }
}