/*
 * Copyright 2000-2013 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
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
import com.jetbrains.python.inspections.unusedLocal.PyUnusedLocalVariableInspection;
import com.jetbrains.python.psi.LanguageLevel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.PyQuickFixTestFixtures.pyQuickFixFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/quickFixes/PyRemoveUnusedLocalQuickFixTest")
@Subsystems.QuickFixes
@Layers.Functional
public class PyRemoveUnusedLocalQuickFixTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyQuickFixTestFixture> quickFix = pyQuickFixFixture(moduleFixture);

  // PY-20893
  @Test
  public void testExcept() {
    quickFix.get().doQuickFixTest(PyUnusedLocalVariableInspection.class, PyPsiBundle.message("QFIX.NAME.remove.exception.target"));
  }

  // PY-20893
  @Test
  public void testExcept2() {
    quickFix.get().runWithLanguageLevel(LanguageLevel.PYTHON27,
                         () -> quickFix.get().doQuickFixTest(PyUnusedLocalVariableInspection.class, PyPsiBundle.message("QFIX.NAME.remove.exception.target")));
  }

  // PY-26418
  @Test
  public void testWithOneTarget() {
    quickFix.get().doQuickFixTest(PyUnusedLocalVariableInspection.class, PyPsiBundle.message("QFIX.NAME.remove.with.target"));
  }

  // PY-26418
  @Test
  public void testWithTwoTargets() {
    quickFix.get().doQuickFixTest(PyUnusedLocalVariableInspection.class, PyPsiBundle.message("INSP.unused.locals.replace.with.wildcard"));
  }

  // PY-26418
  @Test
  public void testTwoWithItemsFirstUnused() {
    quickFix.get().doQuickFixTest(PyUnusedLocalVariableInspection.class, PyPsiBundle.message("QFIX.NAME.remove.with.target"));
  }

  // PY-26418
  @Test
  public void testTwoWithItemsSecondUnused() {
    quickFix.get().doQuickFixTest(PyUnusedLocalVariableInspection.class, PyPsiBundle.message("QFIX.NAME.remove.with.target"));
  }

  // PY-17901
  @Test
  public void testRemoveAssignmentStatementTarget() {
    quickFix.get().doQuickFixTest(PyUnusedLocalVariableInspection.class, PyPsiBundle.message("QFIX.NAME.remove.assignment.target"));
  }

  // PY-28782
  @Test
  public void testRemoveChainedAssignmentStatementFirstTarget() {
    quickFix.get().doQuickFixTest(PyUnusedLocalVariableInspection.class, PyPsiBundle.message("QFIX.NAME.remove.assignment.target"));
  }

  // PY-28782
  @Test
  public void testRemoveChainedAssignmentStatementSecondTarget() {
    quickFix.get().doQuickFixTest(PyUnusedLocalVariableInspection.class, PyPsiBundle.message("QFIX.NAME.remove.assignment.target"));
  }

  // PY-28782
  @Test
  public void testRemoveChainedAssignmentStatementUnpackingFirstTarget() {
    doTestNotIgnoreTupleUnpacking(PyPsiBundle.message("INSP.unused.locals.replace.with.wildcard"));
  }

  // PY-28782
  @Test
  public void testRemoveChainedAssignmentStatementUnpackingSecondTarget() {
    doTestNotIgnoreTupleUnpacking(PyPsiBundle.message("INSP.unused.locals.replace.with.wildcard"));
  }

  private void doTestNotIgnoreTupleUnpacking(@NotNull String hint) {
    CodeInsightTestFixture myFixture = quickFix.get().getFixture();
    final String testFileName = quickFix.get().getTestName(true);
    final PyUnusedLocalVariableInspection inspection = new PyUnusedLocalVariableInspection();
    inspection.ignoreTupleUnpacking = false;
    myFixture.configureByFile(testFileName + ".py");
    myFixture.enableInspections(inspection);
    myFixture.checkHighlighting(true, false, false);
    final IntentionAction intentionAction = myFixture.findSingleIntention(hint);
    assertNotNull(intentionAction);
    myFixture.launchAction(intentionAction);
    myFixture.checkResultByFile(testFileName + "_after.py", true);
  }

  // PY-32037
  @Test
  public void testGeneratorIterator() {
    quickFix.get().doQuickFixTest(PyUnusedLocalVariableInspection.class, PyPsiBundle.message("INSP.unused.locals.replace.with.wildcard"));
  }

  // PY-32037
  @Test
  public void testComprehensionIterator() {
    quickFix.get().doQuickFixTest(PyUnusedLocalVariableInspection.class, PyPsiBundle.message("INSP.unused.locals.replace.with.wildcard"));
  }

  // PY-85080
  @Test
  public void testRemoveUnusedTypeParameterInFunction() {
    quickFix.get().runWithLanguageLevel(LanguageLevel.PYTHON312,
                         () -> quickFix.get().doQuickFixTest(PyUnusedLocalVariableInspection.class, PyPsiBundle.message("QFIX.NAME.remove.type.parameter")));
  }

  // PY-85080
  @Test
  public void testRemoveUnusedTypeParameterInTypeAlias() {
    quickFix.get().runWithLanguageLevel(LanguageLevel.PYTHON312,
                         () -> quickFix.get().doQuickFixTest(PyUnusedLocalVariableInspection.class, PyPsiBundle.message("QFIX.NAME.remove.type.parameter")));
  }
}
