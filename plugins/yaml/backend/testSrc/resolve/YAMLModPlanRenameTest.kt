// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.yaml.resolve

import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.refactoring.BaseRefactoringProcessor
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.rename.RenamePsiElementProcessor
import com.intellij.testFramework.ModPlanRenameTestSupport
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.yaml.psi.YAMLAnchor
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import java.io.File

/** The tests of [YAMLRenameTest] on the ModPlan engine, on the same data, and the rename of an anchor with inline data. */
@TestApplication
class YAMLModPlanRenameTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)
  private lateinit var testMethodName: String

  private val testDataPath: String
    get() = PathManagerEx.getCommunityHomePath() + "/plugins/yaml/backend/testData/org/jetbrains/yaml/resolve/data/"

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    testMethodName = testInfo.testMethod.orElseThrow().name
    myFixture.testDataPath = testDataPath
  }

  @Test
  fun testAnchorsAndAliases() = doSuccessfulTest()

  @Test
  fun testPossibleRename1() = doSuccessfulTest()

  @Test
  fun testPossibleRename2() = doSuccessfulTest()

  @Test
  fun testConflictPostTest() = doConflictTest("post")

  @Test
  fun testConflictPrevTest() = doConflictTest("prev")

  @Test
  fun `test anchor is renamed with its aliases`() = runInEdtAndWait {
    myFixture.configureByText("test.yml", "def: &cur val\nuse1: *cur\nuse2: *cur\n")
    val anchor = findCurAnchor()
    assertInstanceOf(YAMLRenamePsiElementProcessor::class.java, RenamePsiElementProcessor.forElement(anchor))

    ModPlanRenameTestSupport.renameOnModPlan(myFixture.project, anchor, "zzz", ModPlanOptionValues.EMPTY)

    myFixture.checkResult("def: &zzz val\nuse1: *zzz\nuse2: *zzz\n")
  }

  @Test
  fun `test anchor that hides an alias of a previous anchor is refused`() = runInEdtAndWait {
    val text = "def1: &prev val1\ndef2: &cur val2\nuse1: *prev\nuse2: *cur\n"
    myFixture.configureByText("test.yml", text)

    assertThrows(BaseRefactoringProcessor.ConflictsInTestsException::class.java) {
      ModPlanRenameTestSupport.renameOnModPlan(myFixture.project, findCurAnchor(), "prev", ModPlanOptionValues.EMPTY)
    }
    myFixture.checkResult(text)
  }

  @Test
  fun `test anchor whose alias a next anchor takes over is refused`() = runInEdtAndWait {
    val text = "def1: &cur val1\nuse1: *cur\ndef2: &post val2\nuse2: *cur\n"
    myFixture.configureByText("test.yml", text)

    assertThrows(BaseRefactoringProcessor.ConflictsInTestsException::class.java) {
      ModPlanRenameTestSupport.renameOnModPlan(myFixture.project, findCurAnchor(), "post", ModPlanOptionValues.EMPTY)
    }
    myFixture.checkResult(text)
  }

  private fun doSuccessfulTest() = runInEdtAndWait {
    val testName = PlatformTestUtil.getTestName(testMethodName, true)
    myFixture.configureByFile("$testName.yml")
    assertInstanceOf(YAMLRenamePsiElementProcessor::class.java, RenamePsiElementProcessor.forElement(myFixture.elementAtCaret))
    ModPlanRenameTestSupport.renameElementAtCaretOnModPlan(myFixture, "zzz")
    myFixture.checkResultByFile("$testName.rename.txt", false)
  }

  private fun doConflictTest(newName: String) = runInEdtAndWait {
    val testName = PlatformTestUtil.getTestName(testMethodName, true)
    myFixture.configureByFile("$testName.yml")
    val answerFilePath = "$testDataPath$testName.conflicts.txt"
    try {
      ModPlanRenameTestSupport.renameElementAtCaretOnModPlan(myFixture, newName)
      fail("Expected conflicts: \n" + File(answerFilePath).readText())
    }
    catch (e: BaseRefactoringProcessor.ConflictsInTestsException) {
      PlatformTestUtil.assertSameLinesWithFile(answerFilePath, e.message!!)
    }
  }

  private fun findCurAnchor(): YAMLAnchor =
    PsiTreeUtil.collectElementsOfType(myFixture.file, YAMLAnchor::class.java).single { it.name == "cur" }
}
