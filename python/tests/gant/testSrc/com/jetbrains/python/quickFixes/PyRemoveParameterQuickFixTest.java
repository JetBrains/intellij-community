// Copyright 2000-2017 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.quickFixes;

import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PyPsiBundle;
import com.jetbrains.python.PyQuickFixTestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.documentation.docstrings.DocStringFormat;
import com.jetbrains.python.inspections.unusedLocal.PyUnusedParameterInspection;
import com.jetbrains.python.psi.LanguageLevel;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.PyQuickFixTestFixtures.pyQuickFixFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertNull;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/quickFixes/PyRemoveParameterQuickFixTest")
@Subsystems.QuickFixes
@Layers.Functional
public class PyRemoveParameterQuickFixTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyQuickFixTestFixture> quickFix = pyQuickFixFixture(moduleFixture);

  @Test
  public void testParam() {
    quickFix.get().doQuickFixTest(PyUnusedParameterInspection.class, PyPsiBundle.message("QFIX.NAME.remove.parameter"));
  }

  @Test
  public void testKwParam() {
    quickFix.get().doQuickFixTest(PyUnusedParameterInspection.class, PyPsiBundle.message("QFIX.NAME.remove.parameter"));
  }

  @Test
  public void testDocstring() {
    quickFix.get().runWithDocStringFormat(DocStringFormat.REST, () ->
      quickFix.get().doQuickFixTest(PyUnusedParameterInspection.class, PyPsiBundle.message("QFIX.NAME.remove.parameter"))
    );
  }

  @Test
  public void testUsage() {
    quickFix.get().doQuickFixTest(PyUnusedParameterInspection.class, PyPsiBundle.message("QFIX.NAME.remove.parameter"));
  }

  @Test
  public void testSingleStarTwoParam() {
    quickFix.get().runWithDocStringFormat(DocStringFormat.REST, () ->
      quickFix.get().doQuickFixTest(PyUnusedParameterInspection.class, PyPsiBundle.message("QFIX.NAME.remove.parameter"), LanguageLevel.PYTHON34)
    );
  }

  @Test
  public void testSingleStar() {
    CodeInsightTestFixture myFixture = quickFix.get().getFixture();
    quickFix.get().runWithLanguageLevel(
      LanguageLevel.PYTHON34,
      () -> {
        final String testFileName = quickFix.get().getTestName(true);
        myFixture.enableInspections(PyUnusedParameterInspection.class);
        myFixture.configureByFile(testFileName + ".py");
        myFixture.checkHighlighting(true, false, false);
        final IntentionAction intentionAction = myFixture.getAvailableIntention(PyPsiBundle.message("QFIX.NAME.remove.parameter"));
        assertNull(intentionAction);
      }
    );
  }

  // PY-22971
  @Test
  public void testTopLevelOverloadsAndImplementation() {
    quickFix.get().doQuickFixTest(PyUnusedParameterInspection.class, PyPsiBundle.message("QFIX.NAME.remove.parameter"), LanguageLevel.PYTHON35);
  }

  // PY-22971
  @Test
  public void testOverloadsAndImplementationInClass() {
    quickFix.get().doQuickFixTest(PyUnusedParameterInspection.class, PyPsiBundle.message("QFIX.NAME.remove.parameter"), LanguageLevel.PYTHON35);
  }
}
