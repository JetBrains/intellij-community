// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.editorconfig.language.documentation

import com.intellij.codeInsight.documentation.DocumentationManager
import com.intellij.lang.documentation.ide.IdeDocumentationTargetProvider
import com.intellij.openapi.application.readAction
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.editorconfig.language.codeinsight.documentation.EditorConfigDocumentationProvider
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class EditorConfigDocumentationTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)

  @Test
  fun testIndentSizeDoc(): Unit = timeoutRunBlocking {
    val file = myFixture.addFileToProject(
      ".editorconfig",
      """
        [*]
        indent_<caret>size = 2
      """.trimIndent()
    )
    myFixture.configureFromExistingVirtualFile(file.virtualFile)
    readAction {
      val offset = myFixture.editor.caretModel.offset
      val originalElement = myFixture.file.findElementAt(offset)
      val element = DocumentationManager.getInstance(myFixture.project).findTargetElement(myFixture.editor, myFixture.file)
      val targets = IdeDocumentationTargetProvider.getInstance(myFixture.project).documentationTargets(myFixture.editor, myFixture.file, offset)
      assertEquals(1, targets.size)
      val target = targets[0]
      val text = target.computePresentation().presentableText
      assertEquals("indent_size", text)
      val doc = EditorConfigDocumentationProvider().generateDoc(element, originalElement)
      val expected = "number of whitespace symbols used for indents"
      assertEquals(expected, doc)
    }
  }
}
