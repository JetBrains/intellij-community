// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.validation

import com.intellij.codeHighlighting.HighlightDisplayLevel
import com.intellij.codeInsight.daemon.impl.AnnotationHolderImpl
import com.intellij.codeInsight.daemon.impl.AnnotationSessionImpl
import com.intellij.idea.TestFor
import com.intellij.modcommand.ModCommandExecutor
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.command.CommandProcessor
import com.intellij.profile.codeInspection.InspectionProfileManager
import com.intellij.testFramework.runInEdtAndWait
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.inspections.PyPep8Inspection
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test

/**
 * The pycodestyle fix "Ignore errors like this" adds the code of the problem to the ignored errors of [PyPep8Inspection].
 * The test gives the annotator its results directly, so it needs no pycodestyle.
 */
@Subsystems.Inspections
@Layers.Functional
@TestFor(classes = [Pep8ExternalAnnotator::class], issues = ["PY-94465"])
class Pep8IgnoreErrorFixTest : PyCodeInsightTestCase() {

  @Test
  @TestInspections(enableInspections = [PyPep8Inspection::class])
  fun `a second ignored error keeps the first`() = runInEdtAndWait {
    withInspections {
      ignoreError("E501", "line too long (130 > 120 characters)")
      ignoreError("E225", "missing whitespace around operator")

      val profile = InspectionProfileManager.getInstance(myFixture.project).currentProfile
      val tool = profile.getUnwrappedTool(PyPep8Inspection.INSPECTION_SHORT_NAME, myFixture.file) as PyPep8Inspection
      assertThat(tool.ignoredErrors).containsExactly("E501", "E225")
    }
  }

  private fun ignoreError(code: String, description: String) {
    val psiFile = myFixture.configureByText("a.py", "x = 1\n")
    val results = Pep8ExternalAnnotator.Results(HighlightDisplayLevel.WEAK_WARNING)
    results.problems.add(Pep8ExternalAnnotator.Problem(1, 1, code, description))
    val annotator = Pep8ExternalAnnotator()
    val fixes = AnnotationSessionImpl.computeWithSession(psiFile, false, annotator) { holder ->
      (holder as AnnotationHolderImpl).applyExternalAnnotatorWithContext(psiFile, results)
      holder.flatMap { it.quickFixes.orEmpty() }.map { it.quickFix }
    }
    val fixName = PyPsiBundle.message("ANN.ignore.errors.like.this")
    val fix = fixes.mapNotNull { it.asModCommandAction() }.singleOrNull { it.familyName == fixName }
              ?: fail("Expected one fix '$fixName', got ${fixes.map { it.familyName }}")
    assertThat(fix.availableInBatchMode()).isFalse()
    val context = myFixture.actionContext
    val command = runReadAction { fix.perform(context) }
    CommandProcessor.getInstance().executeCommand(myFixture.project, {
      ModCommandExecutor.getInstance().executeInteractively(context, command, myFixture.editor)
    }, null, null)
  }
}
