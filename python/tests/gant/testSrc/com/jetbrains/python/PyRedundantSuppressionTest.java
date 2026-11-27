// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python;

import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.codeInspection.InspectionProfileEntry;
import com.intellij.codeInspection.RedundantSuppressInspection;
import com.intellij.idea.TestFor;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.inspections.PyStatementEffectInspection;
import com.jetbrains.python.inspections.unusedLocal.PyUnusedLocalVariableInspection;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Inspections
@Layers.Functional
@TestFor(issues = "PY-45308")
public class PyRedundantSuppressionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  // A function-level suppression that mutes nothing is reported and removed completely.
  @Test
  public void testRedundantForFunction() {
    doFixTest("PyUnusedLocal", new RedundantSuppressInspection(), new PyUnusedLocalVariableInspection());
  }

  // A statement-level suppression that mutes nothing is reported and removed completely.
  @Test
  public void testRedundantForStatement() {
    doFixTest("PyUnusedLocal", new RedundantSuppressInspection(), new PyUnusedLocalVariableInspection());
  }

  // Only the redundant id is removed; the one that still suppresses a warning is kept.
  @Test
  public void testRedundantOneOfMultiple() {
    doFixTest("PyStatementEffect", new RedundantSuppressInspection(), new PyUnusedLocalVariableInspection(), new PyStatementEffectInspection());
  }

  // A suppression that still mutes a warning must not be reported as redundant.
  @Test
  public void testActiveSuppressionNotReported() {
    doHighlightTest(new RedundantSuppressInspection(), new PyUnusedLocalVariableInspection());
  }

  private void doHighlightTest(InspectionProfileEntry... inspections) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("inspections/redundantSuppression/" + py.get().getTestName(true) + ".py");
    myFixture.enableInspections(inspections);
    myFixture.checkHighlighting(true, false, true);
  }

  private void doFixTest(String toolId, InspectionProfileEntry... inspections) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("inspections/redundantSuppression/" + py.get().getTestName(true) + ".py");
    myFixture.enableInspections(inspections);
    myFixture.checkHighlighting(true, false, true);
    final IntentionAction intention =
      myFixture.findSingleIntention(PyPsiBundle.message("INSP.redundant.suppression.remove.quickfix.name", toolId));
    myFixture.launchAction(intention);
    myFixture.checkResultByFile("inspections/redundantSuppression/" + py.get().getTestName(true) + ".after.py");
  }
}
