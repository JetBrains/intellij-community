/*
 * Copyright 2000-2017 JetBrains s.r.o.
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

import static com.jetbrains.python.fixtures.PyInspectionTestFixtures.pyInspectionFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyRedeclarationInspection")
@Subsystems.Inspections
@Layers.Functional
public class PyRedeclarationInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyInspectionTestFixture> inspection = pyInspectionFixture(moduleFixture, PyRedeclarationInspection.class);

  @Test
  public void testRedeclaredClass() {
    inspection.get().doTest();
  }

  @Test
  public void testRedeclaredFunction() {
    inspection.get().doTest();
  }

  @Test
  public void testRedeclaredTopLevel() {
    inspection.get().doTest();
  }

  @Test
  public void testDecoratedFunction() {
    inspection.get().doTest();
  }

  @Test
  public void testLocalVariable() {
    inspection.get().doTest();
  }

  @Test
  public void testConditional() {
    inspection.get().doTest();
  }

  @Test
  public void testWhile() {
    inspection.get().doTest();
  }

  @Test
  public void testFor() {
    inspection.get().doTest();
  }

  @Test
  public void testForAndFunctionBefore() {
    inspection.get().doTest();
  }

  @Test
  public void testForBody() {
    inspection.get().doTest();
  }

  @Test
  public void testNestedComprehension() {
    inspection.get().doTest();
  }

  // PY-22971
  @Test
  public void testTopLevelOverloadsAndImplementation() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON36, () -> inspection.get().doTest());
  }

  // PY-22971
  @Test
  public void testOverloadsAndImplementationInClass() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON36, () -> inspection.get().doTest());
  }

  // PY-22971
  @Test
  public void testTopLevelOverloadsAndImplementations() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON36, () -> inspection.get().doTest());
  }

  // PY-22971
  @Test
  public void testOverloadsAndImplementationsInClass() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON36, () -> inspection.get().doTest());
  }

  // PY-22971
  @Test
  public void testTopLevelOverloadImplementationOverloadImplementation() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON36, () -> inspection.get().doTest());
  }

  // PY-22971
  @Test
  public void testOverloadImplementationOverloadImplementationInClass() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON36, () -> inspection.get().doTest());
  }

  // PY-18375, PY-24408
  @Test
  public void testSingleUnderscore() {
    inspection.get().doTest();
  }

  // PY-3996
  @Test
  public void testUnderscorePrefixed() {
    inspection.get().doTest();
  }

  // PY-23552
  @Test
  public void testStaticMethodRedeclaresInstanceMethod() {
    inspection.get().doTest();
  }

  // PY-23552
  @Test
  public void testClassMethodRedeclaresInstanceMethod() {
    inspection.get().doTest();
  }

  // PY-23552
  @Test
  public void testStaticMethodRedeclaresAnotherStaticMethod() {
    inspection.get().doTest();
  }

  // PY-23552
  @Test
  public void testClassMethodRedeclaresAnotherClassMethod() {
    inspection.get().doTest();
  }

  // PY-26591
  @Test
  public void testQualifiedTarget() {
    inspection.get().doTest();
  }

  // PY-19856
  @Test
  public void testPossiblyEmptyFor() {
    inspection.get().doTest();
  }

  // PY-19856
  @Test
  public void testPossiblyEmptyWhile() {
    inspection.get().doTest();
  }

  @Test
  public void testIfFalseElse() {
    inspection.get().doTest();
  }

  @Test
  public void testIfTrue() {
    inspection.get().doTest();
  }

  @Test
  public void testPossiblyFalseIf() {
    inspection.get().doTest();
  }

  @Test
  public void testPossiblyTrueIf() {
    inspection.get().doTest();
  }

  @Test
  public void testAfterIfTrueElse() {
    inspection.get().doTest();
  }

  @Test
  public void testConditionalExpression() {
    inspection.get().doTest();
  }

  // PY-28593
  @Test
  public void testRedeclarationInExcept() {
    inspection.get().doTest();
  }

  // PY-23003
  @Test
  public void testVariableUsedInElIf() {
    inspection.get().doTestByText(
      """
        for file in ['test_file']:
            block = False
            if a:
                block = True
            elif block and b:
                block = False
            else:
                print(c)"""
    );
  }

  // PY-22117
  @Test
  public void testForwardTypeDeclaration() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON36, () -> inspection.get().doTest());
  }

  // PY-22117
  @Test
  public void testTypeDeclarationAfterDefinition() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON36, () -> inspection.get().doTest());
  }

  // PY-22117
  @Test
  public void testTypeDeclarationPrecedesRedeclaredDefinition() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON36, () -> inspection.get().doTest());
  }

  // PY-48760
  @Test
  public void testNotReportedForNameRedeclarationInOrPattern() {
    inspection.get().doTest();
  }

  // PY-48760
  @Test
  public void testPatternBindsAndRepeatsName() {
    inspection.get().doTest();
  }
}
