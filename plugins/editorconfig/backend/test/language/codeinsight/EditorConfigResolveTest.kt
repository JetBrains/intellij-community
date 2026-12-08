// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.editorconfig.language.codeinsight

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementVisitor
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiReference
import com.intellij.psi.util.PsiUtilCore
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo

@TestApplication
class EditorConfigResolveTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)
  private lateinit var testName: String

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, true)
    myFixture.testDataPath = "${PathManagerEx.getCommunityHomePath()}/plugins/editorconfig/testData/org/editorconfig/language/codeinsight/resolve/"
  }

  @Test
  fun testSubcaseHeader(): Unit = doTest()
  @Test
  fun testSiblingHeader(): Unit = doTest()
  @Test
  fun testDeclarationReference(): Unit = doTest()
  @Test
  fun testInsideSection(): Unit = doTest()
  @Test
  fun testIgnoreCase(): Unit = doTest()

  fun doTest() {
    val name = testName
    myFixture.configureByFile("$name/.editorconfig")
    val answerFilePath = "${myFixture.testDataPath}$name/resolve.txt"
    val result = ReadAction.computeBlocking<String, Throwable> { getSerializedResolveResults() }
    PlatformTestUtil.assertSameLinesWithFile(answerFilePath, result, true)
  }

  private fun getSerializedResolveResults(): String {
    val file = myFixture.file
    val referenceList = getReferencesInFile(file)
    val editor = myFixture.editor
    val sb = StringBuilder()

    for (reference in referenceList) {
      val targetElement = reference.resolve() ?: continue
      val sourceElement = reference.element
      val referenceRange = reference.rangeInElement
      val sourceElementText = sourceElement.text
      val sourceElementOffset = sourceElement.node.startOffset
      val targetElementNode = targetElement.node

      sb
        .append("'")
        .append(referenceRange.subSequence(sourceElementText))
        .append("'")
        .append(" at ")
        .append(editor.offsetToLogicalPosition(referenceRange.startOffset + sourceElementOffset))
        .append(" =>")
        .append('\n')
        .append("  ")
        .append(PsiUtilCore.getElementType(targetElementNode))
        .append(" at ")
        .append(editor.offsetToLogicalPosition(targetElementNode.startOffset))
        .append('\n')
    }
    return sb.toString()
  }

  private fun getReferencesInFile(file: PsiFile): List<PsiReference> {
    val referencesList = mutableListOf<PsiReference>()
    file.accept(object : PsiElementVisitor() {
      override fun visitElement(element: PsiElement) {
        referencesList.addAll(listOf(*element.references))
        element.acceptChildren(this)
      }
    })
    referencesList.sortBy { it.element.textRange.startOffset }
    return referencesList
  }
}
