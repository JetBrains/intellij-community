/*
 * Copyright 2000-2014 JetBrains s.r.o.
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
package com.jetbrains.python;

import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.codeInspection.LocalInspectionTool;
import com.intellij.idea.TestFor;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataFile;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.inspections.PyAbstractClassInspection;
import com.jetbrains.python.inspections.PyMissingConstructorInspection;
import com.jetbrains.python.inspections.PyStatementEffectInspection;
import com.jetbrains.python.inspections.unresolvedReference.PyUnresolvedReferencesInspection;
import com.jetbrains.python.psi.LanguageLevel;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections")
@Subsystems.QuickFixes
@Layers.Functional
public class Py3QuickFixTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/inspections/");

  // PY-13685
  @Test
  public void testReplacePrintEnd() {
    doInspectionTest(PyStatementEffectInspection.class, PyPsiBundle.message("QFIX.statement.effect"), true, true);
  }

  // PY-13685
  @Test
  public void testReplacePrintComment() {
    doInspectionTest(PyStatementEffectInspection.class, PyPsiBundle.message("QFIX.statement.effect"), true, true);
  }

  // PY-13685
  @Test
  public void testReplaceExecComment() {
    doInspectionTest(PyStatementEffectInspection.class, PyPsiBundle.message("QFIX.statement.effect"), true, true);
  }

  // PY-15867
  @Test
  public void testAddCallSuperKeywordOnlyParamInSuperInit() {
    doInspectionTest(PyMissingConstructorInspection.class, PyPsiBundle.message("QFIX.add.super"), true, true);
  }

  // PY-15867
  @Test
  public void testAddCallSuperKeywordOnlyParamInInit() {
    doInspectionTest(PyMissingConstructorInspection.class, PyPsiBundle.message("QFIX.add.super"), true, true);
  }

  // PY-15867
  @Test
  public void testAddCallSuperSingleStarParamInSuperInit() {
    doInspectionTest(PyMissingConstructorInspection.class, PyPsiBundle.message("QFIX.add.super"), true, true);
  }

  // PY-15867
  @Test
  public void testAddCallSuperSingleStarParamInSuperInitAndVarargInInit() {
    doInspectionTest(PyMissingConstructorInspection.class, PyPsiBundle.message("QFIX.add.super"), true, true);
  }

  // PY-11561
  @Test
  public void testAddCallSuperTypeAnnotationsPreserved() {
    doInspectionTest(PyMissingConstructorInspection.class, PyPsiBundle.message("QFIX.add.super"), true, true);
  }

  // PY-16036, PY-11561
  @Test
  public void testAddCallSuperSelfNameAndAnnotationPreserved() {
    doInspectionTest(PyMissingConstructorInspection.class, PyPsiBundle.message("QFIX.add.super"), true, true);
  }

  // PY-15867
  @Test
  public void testAddCallSuperNoRequiredKeywordOnlyParamAfterSingleStarInSuperInit() {
    doInspectionTest(PyMissingConstructorInspection.class, PyPsiBundle.message("QFIX.add.super"), true, true);
  }

  // PY-16421
  @Test
  public void testAddCallSuperSingleStarParamPreserved() {
    doInspectionTest(PyMissingConstructorInspection.class, PyPsiBundle.message("QFIX.add.super"), true, true);
  }

  // PY-15867
  @Test
  public void testAddCallSuperRequiredKeywordOnlyParamAfterSingleStarInSuperInitIsMerged() {
    doInspectionTest(PyMissingConstructorInspection.class, PyPsiBundle.message("QFIX.add.super"), true, true);
  }

  // PY-16428 
  @Test
  public void testAddParameterNotAvailableInsideAnnotation() {
    doInspectionTest(PyUnresolvedReferencesInspection.class,
                     PyPsiBundle.message("QFIX.unresolved.reference.add.param", "unresolved"), false, false);
  }

  // PY-8991
  @Test
  public void testRemoveUnsupportedPrefixFromGluedStringNodesWithSlash() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON34, () -> {
      myFixture.configureByFile(py.get().getTestName(false) + ".py");
      myFixture.checkHighlighting(true, false, false);
      final IntentionAction intentionAction = myFixture.findSingleIntention(PyPsiBundle.message("QFIX.remove.string.prefix", "F"));
      assertNotNull(intentionAction);
      myFixture.launchAction(intentionAction);
      myFixture.checkResultByFile(py.get().getTestName(false) + "_after.py");
    });
  }

  // PY-8990
  @Test
  public void testRemoveUnsupportedPrefixFromGluedStringNodesInParenthesis() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON34, () -> {
      myFixture.configureByFile(py.get().getTestName(false) + ".py");
      myFixture.checkHighlighting(true, false, false);
      final IntentionAction intentionAction = myFixture.findSingleIntention(PyPsiBundle.message("QFIX.remove.string.prefix", "F"));
      assertNotNull(intentionAction);
      myFixture.launchAction(intentionAction);
      myFixture.checkResultByFile(py.get().getTestName(false) + "_after.py");
    });
  }

  // PY-30789
  @Test
  public void testAddABCToSuperclasses() {
    final String[] testFiles = {
      "PyAbstractClassInspection/quickFix/AddABCToSuperclasses/main.py",
      "PyAbstractClassInspection/quickFix/AddABCToSuperclasses/main_import.py"
    };

    doInspectionTest(testFiles,
                     PyAbstractClassInspection.class,
                     "Add '" + PyNames.ABC + "' as base class",
                     true,
                     true);
  }

  // PY-30789
  @Test
  public void testAddImportedABCToSuperclasses() {
    doInspectionTest("PyAbstractClassInspection/quickFix/AddImportedABCToSuperclasses/main.py",
                     PyAbstractClassInspection.class,
                     "Add '" + PyNames.ABC + "' as base class",
                     true,
                     true);
  }

  // PY-12132
  @Test
  public void testAddABCToSuperclassesCaretAtAbstractMethod() {
    doInspectionTest("PyAbstractClassInspection/quickFix/AddABCToSuperclassesCaretAtAbstractMethod/main.py",
                     PyAbstractClassInspection.class,
                     "Add '" + PyNames.ABC + "' as base class",
                     true,
                     true);
  }

  @TestFor(issues = "PY-84718")
  @Test
  public void testAddModuleImportedABCToSuperclasses() {
    doInspectionTest("PyAbstractClassInspection/quickFix/AddModuleImportedABCToSuperclasses/main.py",
                     PyAbstractClassInspection.class,
                     "Add '" + PyNames.ABC + "' as base class",
                     true,
                     true);
  }

  @TestFor(issues = "PY-84718")
  @Test
  public void testAddAliasedModuleImportedABCToSuperclasses() {
    doInspectionTest("PyAbstractClassInspection/quickFix/AddAliasedModuleImportedABCToSuperclasses/main.py",
                     PyAbstractClassInspection.class,
                     "Add '" + PyNames.ABC + "' as base class",
                     true,
                     true);
  }

  @TestFor(issues = "PY-84718")
  @Test
  public void testAddAliasedImportedABCToSuperclasses() {
    doInspectionTest("PyAbstractClassInspection/quickFix/AddAliasedImportedABCToSuperclasses/main.py",
                     PyAbstractClassInspection.class,
                     "Add '" + PyNames.ABC + "' as base class",
                     true,
                     true);
  }

  // PY-30789
  @Test
  public void testSetABCMetaAsMetaclassPy3() {
    final String[] testFiles = {
      "PyAbstractClassInspection/quickFix/SetABCMetaAsMetaclassPy3/main.py",
      "PyAbstractClassInspection/quickFix/SetABCMetaAsMetaclassPy3/main_import.py"
    };

    doInspectionTest(testFiles,
                     PyAbstractClassInspection.class,
                     "Set '" + PyNames.ABC_META + "' as metaclass",
                     true,
                     true);
  }

  // PY-30789
  @Test
  public void testSetImportedABCMetaAsMetaclassPy3() {
    doInspectionTest("PyAbstractClassInspection/quickFix/SetImportedABCMetaAsMetaclassPy3/main.py",
                     PyAbstractClassInspection.class,
                     "Set '" + PyNames.ABC_META + "' as metaclass",
                     true,
                     true);
  }

  // PY-12132
  @Test
  public void testSetABCMetaAsMetaclassPy3CaretAtAbstractMethod() {
    doInspectionTest("PyAbstractClassInspection/quickFix/SetABCMetaAsMetaclassPy3CaretAtAbstractMethod/main.py",
                     PyAbstractClassInspection.class,
                     "Set '" + PyNames.ABC_META + "' as metaclass",
                     true,
                     true);
  }

  private void doInspectionTest(@NotNull Class<? extends LocalInspectionTool> inspectionClass,
                                @NotNull String quickFixName,
                                boolean applyFix,
                                boolean available) {
    doInspectionTest(py.get().getTestName(false) + ".py", inspectionClass, quickFixName, applyFix, available);
  }

  protected void doInspectionTest(@TestDataFile @NonNls @NotNull String testFileName,
                                  @NotNull Class<? extends LocalInspectionTool> inspectionClass,
                                  @NonNls @NotNull String quickFixName,
                                  boolean applyFix,
                                  boolean available) {
    doInspectionTest(new String[]{testFileName}, inspectionClass, quickFixName, applyFix, available);
  }

  /**
   * Runs daemon passes and looks for given fix within infos.
   *
   * @param testFiles       names of files to participate; first is used for inspection and then for check by "_after".
   * @param inspectionClass what inspection to run
   * @param quickFixName    how the resulting fix should be named (the human-readable name users see)
   * @param applyFix        true if the fix needs to be applied
   * @param available       true if the fix should be available, false if it should be explicitly not available.
   */
  protected void doInspectionTest(@NonNls String @NotNull [] testFiles,
                                  @NotNull Class<? extends LocalInspectionTool> inspectionClass,
                                  @NonNls @NotNull String quickFixName,
                                  boolean applyFix,
                                  boolean available) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.enableInspections(inspectionClass);
    myFixture.configureByFiles(testFiles);
    myFixture.checkHighlighting(true, false, false);
    final List<IntentionAction> intentionActions = myFixture.filterAvailableIntentions(quickFixName);
    if (available) {
      if (intentionActions.isEmpty()) {
        throw new AssertionError("Quickfix \"" + quickFixName + "\" is not available. All quickfixes:\n"+myFixture.getAvailableIntentions());
      }
      if (intentionActions.size() > 1) {
        throw new AssertionError("There are more than one quickfix with the name \"" + quickFixName + "\". All quickfixes:\n"+myFixture.getAvailableIntentions());
      }
      if (applyFix) {
        myFixture.launchAction(intentionActions.get(0));
        myFixture.checkResultByFile(graftBeforeExt(testFiles[0], "_after"));
      }
    }
    else {
      assertThat(intentionActions).as("Quick fix \"" + quickFixName + "\" should not be available").isEmpty();
    }
  }

  // Turns "name.ext" to "name_insertion.ext"

  @NonNls
  private static String graftBeforeExt(String name, String insertion) {
    int dotpos = name.indexOf('.');
    if (dotpos < 0) dotpos = name.length();
    return name.substring(0, dotpos) + insertion + name.substring(dotpos);
  }
}
