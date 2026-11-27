// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.grazie.spellcheck.GrazieSpellCheckingInspection;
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
import com.jetbrains.python.psi.LanguageLevel;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.IDE
@Layers.Functional
public class PySpellCheckerTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @Test
  public void testPlainTextSplitter() {
    doTest();
  }

  @Test
  public void testPlainTextSplitter2() {
    doTest();
  }

  @Test
  public void testPlainTextSplitter3() {
    doTest();
  }

  @Test
  public void testTypoAfterEscapeSequence() {  // PY-4440
    doTest();
  }

  @Test
  public void testIgnoreEscapeSequence() {  // PY-6794
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON27, this::doTest);
  }

  @TestFor(issues = "PY-94130")
  public void testIgnoreNamedUnicodeEscape() {
    doTest();
  }

  // PY-20824
  @Test
  public void testFStringPrefix() {
    doTest();
  }

  @Test
  public void testFStringExpression() {
    doTest();
  }

  @Test
  public void testRawFString() {
    doTest();
  }

  // PY-34873
  @Test
  public void testFStringsWithApostrophe() {
    doTest();
  }

  // PY-20987
  @Test
  public void testEscapesInRawAndNormalGluedStringElements() {
    doTest();
  }

  // PY-20987
  @Test
  public void testGluedStringNodesAfterFirstWithPrefix() {
    doTest();
  }

  @Test
  public void testTyposInInjectedPythonStringsReportedOnce() {
    doTest();
  }

  // PY-36912
  @Test
  public void testTyposInDoctestsReportedOnce() {
    doTest();
  }

  // PY-7711
  @Test
  public void testTyposInRegexIgnored() {
    doTest();
  }

  @TestFor(issues="PY-27635")
  @Test
  public void testSphinxRoleInDocstring() {
    doTest();
  }

  @TestFor(issues="PY-27635")
  @Test
  public void testSphinxRoleInComment() {
    doTest();
  }

  private void doTest() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.enableInspections(GrazieSpellCheckingInspection.class);
    myFixture.configureByFile("inspections/spelling/" + py.get().getTestName(true) + ".py");
    myFixture.checkHighlighting(true, false, true);
  }
}
