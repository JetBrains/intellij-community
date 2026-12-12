// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.codeInsight.daemon

import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.codeInsight.daemon.impl.analysis.FileHighlightingSetting
import com.intellij.codeInsight.daemon.impl.analysis.HighlightLevelUtil
import com.intellij.codeInspection.sillyAssignment.SillyAssignmentInspection
import com.intellij.diff.DiffContentFactory
import com.intellij.diff.contents.DocumentContent
import com.intellij.diff.util.DiffUtil
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.impl.DocumentMarkupModel
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.vcsUtil.VcsUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Checks the error stripe marks of a diff editor.
 * A revision shows syntax errors, but no errors that depend on the project context.
 */
@TestApplication
class RevisionDiffErrorStripeTest {
  companion object {
    private val projectFixture = lightJavaProjectFixture()
  }

  private val myFixture: LightJavaCodeInsightTestFixture by lightJavaCodeInsightFixture(projectFixture)

  @BeforeEach
  fun setUp() {
    myFixture.enableInspections(SillyAssignmentInspection())
  }

  @Test
  fun testLocalFile(): Unit = timeoutRunBlocking {
    val file = myFixture.addFileToProject("Local.java", TEXT).virtualFile
    val content = readAction { DiffContentFactory.getInstance().create(myFixture.project, file) } as DocumentContent
    assertEquals((SYNTAX_ERRORS + CONTEXT_ERRORS + WARNINGS).sorted(), getErrorStripeMarks(content, null))
  }

  @Test
  fun testRevisionWithDefaultLevel(): Unit = timeoutRunBlocking {
    val content = createRevisionContent("DefaultLevel.java")
    assertEquals(SYNTAX_ERRORS, getErrorStripeMarks(content, null))
  }

  @Test
  fun testRevisionWithInspectionsLevel(): Unit = timeoutRunBlocking {
    val content = createRevisionContent("InspectionsLevel.java")
    assertEquals(SYNTAX_ERRORS + WARNINGS, getErrorStripeMarks(content, FileHighlightingSetting.FORCE_HIGHLIGHTING))
  }

  private suspend fun createRevisionContent(fileName: String): DocumentContent {
    val filePath = VcsUtil.getFilePath(myFixture.addFileToProject(fileName, "").virtualFile)
    return readAction { DiffContentFactory.getInstance().create(myFixture.project, TEXT, filePath) }
  }

  private suspend fun getErrorStripeMarks(content: DocumentContent, level: FileHighlightingSetting?): List<String> =
    withContext(Dispatchers.EDT) {
      val project = myFixture.project
      val document = content.document
      val psiFile = PsiDocumentManager.getInstance(project).getPsiFile(document)!!
      if (level != null) {
        HighlightLevelUtil.forceRootHighlighting(psiFile, level)
      }

      val editor = DiffUtil.createEditor(document, project, true)
      try {
        DiffUtil.configureEditor(editor, content, project)
        withContext(Dispatchers.Default) {
          CodeInsightTestFixtureImpl.instantiateAndRun(psiFile, editor, IntArray(0), false)
        }

        val scheme = EditorColorsManager.getInstance().globalScheme
        DocumentMarkupModel.forDocument(document, project, true).allHighlighters
          .filter { it.getErrorStripeMarkColor(scheme) != null }
          .mapNotNull { HighlightInfo.fromRangeHighlighter(it) }
          .map { "${it.severity.name}: ${it.description}" }
          .sorted()
      }
      finally {
        EditorFactory.getInstance().releaseEditor(editor)
      }
    }
}

private val TEXT = """
  class A {
    void f(int x) {
      x = x;
      x = ;
      Unknown z;
      int y = 1
    }
  }
""".trimIndent()

private val SYNTAX_ERRORS = listOf(
  "ERROR: ';' expected",
  "ERROR: Expression expected",
)

private val CONTEXT_ERRORS = listOf(
  "ERROR: Cannot resolve symbol 'Unknown'",
)

private val WARNINGS = listOf(
  "WARNING: Variable 'x' is assigned to itself",
)
