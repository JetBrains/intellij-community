// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInspection

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiManager
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.assertErrorLogged
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class ProblemDescriptionUtilTest {
  companion object {
    private val projectFixture = projectFixture()
    private val sourceRootFixture = projectFixture.moduleFixture().sourceRootFixture()
  }

  private val project get() = projectFixture.get()

  @Test
  fun testHtmlTagsInElementText() {
    doTest("Ref: #ref", "<b/>", "Ref: <b/>", "Ref: <b/>")
  }

  @Test
  fun testHtmlMessage() {
    doTest("<html>Ref#treeend: <table/></html>", "xxx", "<html>Ref: <table/></html>", "Ref")
  }

  @Test
  fun testHtmlMessageWithXmlCode() {
    doTest("<html><xml-code>&lt;foo&gt;</xml-code></html>", "xxx", "<html>&lt;foo&gt;</html>", "<foo>")
  }

  @Test
  fun testEscapedXmlInHtmlMessage() {
    doTest("<html>&lt;foo&gt;</html>", "xxx", "<html>&lt;foo&gt;</html>", "<foo>")
  }

  @Test
  fun testNoHtml() {
    doTest("Can be simplified to 'a < b'", "xxx", "Can be simplified to 'a < b'", "Can be simplified to 'a < b'")
  }
  
  @Test
  fun testBinaryFile() {
    val file = VfsTestUtil.createFile(sourceRootFixture.get().virtualFile, "foo.bmp")
    runReadActionBlocking {
      val psiFile = PsiManager.getInstance(project).findFile(file)!!
      ProblemDescriptorBase(psiFile, psiFile, "", null, ProblemHighlightType.GENERIC_ERROR_OR_WARNING, false, null, false, false)
      assertErrorLogged<Throwable> {
        ProblemDescriptorBase(psiFile, psiFile, "", null, ProblemHighlightType.GENERIC_ERROR_OR_WARNING, false, TextRange.EMPTY_RANGE, false, false)
      }
    }
  }

  internal fun doTest(message: String,
                      element: String,
                      expectedEditorMessage: String,
                      expectedTreeMessage: String) {
    runReadActionBlocking {
      val psiElement : PsiElement = PsiFileFactory.getInstance(project).createFileFromText("x.txt", PlainTextLanguage.INSTANCE, element)

      val descriptorBase = object : ProblemDescriptorBase(psiElement, psiElement, message, null, ProblemHighlightType.GENERIC_ERROR_OR_WARNING,
                                                 false, null, true, false){
      }
      
      assertEquals(expectedEditorMessage, ProblemDescriptorUtil.renderDescriptionMessage (descriptorBase, psiElement))
      assertEquals(expectedTreeMessage,   ProblemDescriptorUtil.renderDescriptionMessage (descriptorBase, psiElement, ProblemDescriptorUtil.TRIM_AT_TREE_END))
    }
  }
} 