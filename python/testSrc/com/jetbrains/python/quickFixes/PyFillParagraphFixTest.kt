// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.quickFixes

import com.intellij.codeHighlighting.HighlightDisplayLevel
import com.intellij.codeInsight.daemon.impl.AnnotationHolderImpl
import com.intellij.codeInsight.daemon.impl.AnnotationSessionImpl
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.codeInsight.intention.PriorityAction
import com.intellij.idea.TestFor
import com.intellij.psi.PsiFile
import com.intellij.testFramework.PlatformTestUtil
import com.jetbrains.python.PyBundle
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.inspections.PyPep8Inspection
import com.jetbrains.python.inspections.quickfix.PyFillParagraphFix
import com.jetbrains.python.validation.Pep8ExternalAnnotator
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test

/**
 * The fix "Fill the paragraph" of the pycodestyle problem E501.
 * The tests give [Pep8ExternalAnnotator] its results directly, so they need no pycodestyle.
 */
@Subsystems.QuickFixes
@Layers.Functional
@TestFor(classes = [PyFillParagraphFix::class], issues = ["PY-94660"])
class PyFillParagraphFixTest : PyCodeInsightTestCase() {

  @Test
  @TestInspections(enableInspections = [PyPep8Inspection::class])
  fun `the preview names the fill paragraph action`() {
    withCaret(LONG_COMMENT) { psiFile ->
      withInspections {
        val fix = fillParagraphFix(psiFile)
        assertThat((fix as PriorityAction).priority).isEqualTo(PriorityAction.Priority.HIGH)
        myFixture.checkIntentionPreviewHtml(fix, "Execute action &quot;Fill Paragraph&quot;")
      }
    }
  }

  @Test
  @TestInspections(enableInspections = [PyPep8Inspection::class])
  fun `the fix fills the comment at the caret`() {
    withCaret(LONG_COMMENT) { psiFile ->
      withInspections {
        myFixture.launchAction(fillParagraphFix(psiFile))
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        myFixture.checkResult("""
          # The first line of the paragraph is too long, so the fix moves the words after the right margin to a new line of the
          # comment.
        """.trimIndent())
      }
    }
  }

  private fun fillParagraphFix(psiFile: PsiFile): IntentionAction {
    val results = Pep8ExternalAnnotator.Results(HighlightDisplayLevel.WEAK_WARNING)
    results.problems.add(Pep8ExternalAnnotator.Problem(1, 121, "E501", "line too long (126 > 120 characters)"))
    val annotator = Pep8ExternalAnnotator()
    val fixes = AnnotationSessionImpl.computeWithSession(psiFile, false, annotator) { holder ->
      (holder as AnnotationHolderImpl).applyExternalAnnotatorWithContext(psiFile, results)
      holder.flatMap { it.quickFixes.orEmpty() }.map { it.quickFix }
    }
    val fixName = PyBundle.message("QFIX.fill.paragraph")
    val fix = fixes.singleOrNull { it.familyName == fixName } ?: fail("Expected one fix '$fixName', got ${fixes.map { it.familyName }}")
    assertThat(fix.isAvailable(myFixture.project, myFixture.editor, psiFile)).isTrue()
    return fix
  }

  private companion object {
    const val LONG_COMMENT = """
      # The first line of the paragraph is too long, so the fix moves the words after the right margin to a new line of the comment.
      #          └ CARET
    """
  }
}
