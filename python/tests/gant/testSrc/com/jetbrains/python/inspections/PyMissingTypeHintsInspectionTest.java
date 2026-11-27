// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.inspections;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyInspectionTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.jetbrains.python.fixtures.PyInspectionTestFixtures.pyInspectionFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyMissingTypeHintsInspection")
@Subsystems.Inspections
@Layers.Functional
public class PyMissingTypeHintsInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyInspectionTestFixture> inspectionFixture =
    pyInspectionFixture(moduleFixture, PyMissingTypeHintsInspection.class, List.of(), true, "inspections/PyMissingTypeHintsInspection/",
                        PythonTestUtil.getTestDataPath(), ".py", true, PyMissingTypeHintsInspectionTest::configureInspection);

  @Test
  public void testPy3kAnnotations() {
    doTest(LanguageLevel.PYTHON35);
  }

  @Test
  public void testNoAnnotations() {
    doTest(LanguageLevel.PYTHON35);
  }

  @Test
  public void testTypeComment() {
    doTest(LanguageLevel.PYTHON27);
  }

  // PY-18877
  @Test
  public void testTypeCommentOnTheSameLine() {
    doTest(LanguageLevel.PYTHON27);
  }

  // PY-39556
  @Test
  public void testOverloads() {
    inspectionFixture.get().doTestByText("""
                   from typing import overload
                   @overload
                   def test(value: int) -> int:
                       ...
                   @overload
                   def test(value: float) -> float:
                       ...
                   def test(value):
                       return value""");
  }

  private void doTest(LanguageLevel languageLevel) {
    inspectionFixture.get().runWithLanguageLevel(languageLevel, () -> inspectionFixture.get().doTest());
  }

  private static void configureInspection(@NotNull PyInspectionTestFixture fixture) {
    CodeInsightTestFixture myFixture = fixture.getFixture();
    PyMissingTypeHintsInspection inspection = new PyMissingTypeHintsInspection();
    inspection.m_onlyWhenTypesAreKnown = false;
    myFixture.enableInspections(inspection);
    myFixture.checkHighlighting(false, false, true);
  }
}
