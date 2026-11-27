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
import com.jetbrains.python.inspections.PyAttributeOutsideInitInspection;
import com.jetbrains.python.psi.LanguageLevel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.List;

import static com.jetbrains.python.PyQuickFixTestFixtures.pyQuickFixFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/quickFixes/PyMoveAttributeToInitQuickFixTest")
@Subsystems.QuickFixes
@Layers.Functional
public class PyMoveAttributeToInitQuickFixTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyQuickFixTestFixture> quickFix = pyQuickFixFixture(moduleFixture);

  @Test
  public void testMoveToInit() {
    quickFix.get().doQuickFixTest(PyAttributeOutsideInitInspection.class, PyPsiBundle.message("QFIX.move.attribute"));
  }

  @Test
  public void testCreateInit() {
    quickFix.get().doQuickFixTest(PyAttributeOutsideInitInspection.class, PyPsiBundle.message("QFIX.move.attribute"));
  }

  @Test
  public void testAddPass() {
    quickFix.get().doQuickFixTest(PyAttributeOutsideInitInspection.class, PyPsiBundle.message("QFIX.move.attribute"));
  }

  @Test
  public void testRemovePass() {
    quickFix.get().doQuickFixTest(PyAttributeOutsideInitInspection.class, PyPsiBundle.message("QFIX.move.attribute"));
  }

  @Test
  public void testSkipDocstring() {
    quickFix.get().doQuickFixTest(PyAttributeOutsideInitInspection.class, PyPsiBundle.message("QFIX.move.attribute"));
  }

  @Test
  public void testAddSuperCall() {
    quickFix.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> {
      quickFix.get().doQuickFixTest(PyAttributeOutsideInitInspection.class, PyPsiBundle.message("QFIX.move.attribute"));
    });
  }

  @Test
  public void testAddSuperCallOldStyle() {
    quickFix.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> {
      quickFix.get().doQuickFixTest(PyAttributeOutsideInitInspection.class, PyPsiBundle.message("QFIX.move.attribute"));
    });
  }

  // PY-33055
  @Test
  public void testAddFieldButNotMoveIfParameterAssigned() {
    doCheckSuggestedQuickFixes(PyAttributeOutsideInitInspection.class,
                               List.of(PyPsiBundle.message("QFIX.add.field.to.class", "y", "Classifier")),
                               List.of(PyPsiBundle.message("QFIX.move.attribute")));
  }

  // PY-33055
  @Test
  public void testBothAddFieldAndMoveIfCallAssigned() {
    doCheckSuggestedQuickFixes(PyAttributeOutsideInitInspection.class,
                               List.of(PyPsiBundle.message("QFIX.move.attribute"),
                                       PyPsiBundle.message("QFIX.add.field.to.class", "x", "Clazz")),
                               List.of());
  }

  // PY-33055
  @Test
  public void testAddFieldButNotMoveIfLocalVariableAssigned() {
    doCheckSuggestedQuickFixes(PyAttributeOutsideInitInspection.class,
                               List.of(PyPsiBundle.message("QFIX.add.field.to.class", "x", "Clazz")),
                               List.of(PyPsiBundle.message("QFIX.move.attribute")));
  }

  // PY-33055
  @Test
  public void testAddFieldButNotMoveIfLocalFunctionAssigned() {
    doCheckSuggestedQuickFixes(PyAttributeOutsideInitInspection.class,
                               List.of(PyPsiBundle.message("QFIX.add.field.to.class", "x", "Clazz")),
                               List.of(PyPsiBundle.message("QFIX.move.attribute")));
  }

  // PY-33055
  @Test
  public void testBothAddFieldAndMoveIfAssignedValueHasReferenceToSelf() {
    doCheckSuggestedQuickFixes(PyAttributeOutsideInitInspection.class,
                               List.of(PyPsiBundle.message("QFIX.move.attribute"),
                                       PyPsiBundle.message("QFIX.add.field.to.class", "y", "Classifier")),
                               List.of());
  }

  // PY-33055
  @Test
  public void testBothAddFieldAndMoveIfTopLevelVarAssigned() {
    doCheckSuggestedQuickFixes(PyAttributeOutsideInitInspection.class,
                               List.of(PyPsiBundle.message("QFIX.move.attribute"),
                                       PyPsiBundle.message("QFIX.add.field.to.class", "x", "Clazz")),
                               List.of());
  }

  // PY-33055
  @Test
  public void testAddFieldButNotMoveIfImportInMethodBody() {
    doCheckSuggestedQuickFixes(PyAttributeOutsideInitInspection.class,
                               List.of(PyPsiBundle.message("QFIX.add.field.to.class", "attr", "C")),
                               List.of(PyPsiBundle.message("QFIX.move.attribute")));
  }

  protected void doCheckSuggestedQuickFixes(@NotNull Class inspectionClass,
                                            @NotNull Collection<String> presentHints,
                                            @NotNull Collection<String> absentHints) {
    CodeInsightTestFixture myFixture = quickFix.get().getFixture();
    final String testFileName = quickFix.get().getTestName(true);
    myFixture.enableInspections(inspectionClass);
    myFixture.configureByFile(testFileName + ".py");
    myFixture.checkHighlighting(true, false, false);
    for (String hint: presentHints) {
      myFixture.findSingleIntention(hint);
    }
    for (String hint: absentHints) {
      List<IntentionAction> ints = myFixture.filterAvailableIntentions(hint);
      assertThat(ints).isEmpty();
    }
  }

  @Test
  public void testPropertyNegative() {
    quickFix.get().doInspectionTest(PyAttributeOutsideInitInspection.class);
  }

  @Test
  public void testPy3K() {
    quickFix.get().doQuickFixTest(PyAttributeOutsideInitInspection.class, PyPsiBundle.message("QFIX.move.attribute"));
  }

}
