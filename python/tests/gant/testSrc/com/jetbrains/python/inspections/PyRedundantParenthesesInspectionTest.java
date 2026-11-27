// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.inspections;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyInspectionTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.jetbrains.python.fixtures.PyInspectionTestFixtures.pyInspectionFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyRedundantParenthesesInspection")
@Subsystems.Inspections
@Layers.Functional
public class PyRedundantParenthesesInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyInspectionTestFixture> inspection =
    pyInspectionFixture(moduleFixture, PyRedundantParenthesesInspection.class, List.of(), false);

  @Test
  public void testBooleanMultiline() {
    inspection.get().doTest();
  }

  @Test
  public void testFormatting() {
    inspection.get().doTest();
  }

  @Test
  public void testIfElif() {
    inspection.get().doTest();
  }

  @Test
  public void testIfMultiline() {
    inspection.get().doTest();
  }

  @Test
  public void testStringMultiline() {
    inspection.get().doTest();
  }

  @Test
  public void testTryExcept() {
    inspection.get().doTest();
  }

  @Test
  public void testTryExceptNegate() {
    inspection.get().doTest();
  }

  @Test
  public void testWhile() {
    inspection.get().doTest();
  }

  @Test
  public void testYieldFrom() {       //PY-7410
    inspection.get().doTest();
  }

  @Test
  public void testYieldExpression() {       //PY-10420
    inspection.get().doTest();
  }

  @Test
  public void testBinaryInBinary() {       //PY-10420
    inspection.get().doTest();
  }

  // PY-31795
  @Test
  public void testSyntaxErrorInside() {
    inspection.get().doTest();
  }

  // PY-31795
  @Test
  public void testSingleLeftParenthesis() {
    inspection.get().doTest();
  }

  @Test
  public void testParenthesizedTupleInReturn() {
    inspection.get().doTest();
  }

  @Test
  public void testParenthesizedTupleInYield() {
    inspection.get().doTest();
  }

  // PY-33266
  @Test
  public void testNestedParentheses() {
    inspection.get().doTest();
  }

  // PY-21530
  @Test
  public void testReferenceExpression() {
    inspection.get().doTest();
  }

  // PY-20324
  @Test
  public void testParenthesizedTupleWithUnpackingInReturnBefore38() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON37, () -> inspection.get().doTest());
  }

  // PY-35961
  @Test
  public void testParenthesizedTupleWithUnpackingInReturn() {
    inspection.get().doTest();
  }

  // PY-20324
  @Test
  public void testParenthesizedTupleWithUnpackingInYieldBefore38() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON37, () -> inspection.get().doTest());
  }

  // PY-35961
  @Test
  public void testParenthesizedTupleWithUnpackingInYield() {
    inspection.get().doTest();
  }

  // PY-35961
  @Test
  public void testParenthesizedTupleWithUnpackingInYieldFrom() {
    inspection.get().doTest();
  }

  // PY-34262
  @Test
  public void testReturnOneElementTuple() {
    inspection.get().doTestByText("def foo():\n" +
                 "  return (1, )");
  }

  // PY-45143
  @Test
  public void testNoInspectionWithYieldFrom() {
    inspection.get().doTest();
  }
}
