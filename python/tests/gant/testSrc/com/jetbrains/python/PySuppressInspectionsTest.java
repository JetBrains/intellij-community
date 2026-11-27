// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python;

import com.intellij.codeInsight.intention.IntentionAction;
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
import com.jetbrains.python.inspections.PyInspection;
import com.jetbrains.python.inspections.unresolvedReference.PyUnresolvedReferencesInspection;
import com.jetbrains.python.inspections.unusedLocal.PyUnusedLocalVariableInspection;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Inspections
@Layers.Functional
public class PySuppressInspectionsTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @Test
  public void testSuppressedForStatement() {
    doTestHighlighting(PyUnresolvedReferencesInspection.class);
  }

  @Test
  public void testSuppressedForMethod() {
    doTestHighlighting(PyUnresolvedReferencesInspection.class);
  }

  @Test
  public void testSuppressedForClass() {
    doTestHighlighting(PyUnresolvedReferencesInspection.class);
  }

  @Test
  public void testSuppressedUnusedLocal() {
    doTestHighlighting(PyUnusedLocalVariableInspection.class);
  }

  @Test
  public void testSuppressForImport() {  // PY-2240
    doTestHighlighting(PyUnresolvedReferencesInspection.class);
  }
  
  @Test
  public void testSuppressInsideInjection() {
    doTestHighlighting(PyUnresolvedReferencesInspection.class);
  }

  @Test
  public void testSuppressOutsideInjection() {
    doTestHighlighting(PyUnresolvedReferencesInspection.class);
  }
  
  private void doTestHighlighting(final Class<? extends PyInspection> inspectionClass) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("inspections/suppress/" + py.get().getTestName(true) + ".py");
    myFixture.enableInspections(inspectionClass);
    myFixture.checkHighlighting(true, false, true);
  }

  @Test
  public void testSuppressForStatement() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("inspections/suppress/suppressForStatement.py");
    myFixture.enableInspections(PyUnresolvedReferencesInspection.class);
    final List<IntentionAction> intentions = myFixture.filterAvailableIntentions("Suppress for this statement");
    // Rename reference, Ignore unresolved references, Ignore all unresolved attributes of
    assertEquals(3, intentions.size());
    final IntentionAction suppressAction = intentions.get(0);
    myFixture.launchAction(suppressAction);
    myFixture.checkResultByFile("inspections/suppress/suppressForStatement.after.py");
  }

  // the kebab-case alias (`PyUnresolvedReferences` -> `unresolved-references`) suppresses too.
  @TestFor(issues = "PY-90265")
  @Test
  public void testSuppressedByKebabAlias() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText("a.py", "# noinspection unresolved-references\nprint(xxx)");
    myFixture.enableInspections(PyUnresolvedReferencesInspection.class);
    myFixture.checkHighlighting(true, false, true);
  }

  // The suppress actions name the enclosing function/class (like Kotlin), instead of a bare "a function"/"a class".
  @TestFor(issues="PY-90285")
  @Test
  public void testSuppressActionNamesFunction() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText("a.py", "def f():\n    print(x<caret>xx)");
    myFixture.enableInspections(PyUnresolvedReferencesInspection.class);
    assertFalse(myFixture.filterAvailableIntentions("Suppress for function 'f'").isEmpty());
  }

  @TestFor(issues="PY-90285")
  @Test
  public void testSuppressActionNamesClassAndMethod() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText("a.py", "class C:\n    def m(self):\n        print(x<caret>xx)");
    myFixture.enableInspections(PyUnresolvedReferencesInspection.class);
    assertFalse(myFixture.filterAvailableIntentions("Suppress for class 'C'").isEmpty());
    assertFalse(myFixture.filterAvailableIntentions("Suppress for function 'm'").isEmpty());
  }
}
