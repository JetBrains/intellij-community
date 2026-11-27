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
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyMethodMayBeStaticInspection")
@Subsystems.Inspections
@Layers.Functional
public class PyMethodMayBeStaticInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture, LanguageLevel.PYTHON27);
  private final TestFixture<PyInspectionTestFixture> inspection = pyInspectionFixture(moduleFixture, PyMethodMayBeStaticInspection.class);

  @Test
  public void testTruePositive() {
    inspection.get().doTest();
  }

  @Test
  public void testTrueNegative() {
    inspection.get().doTest();
  }

  @Test
  public void testEmpty() {
    inspection.get().doTest();
  }

  @Test
  public void testInit() {
    inspection.get().doTest();
  }

  @Test
  public void testWithQualifier() {
    inspection.get().doTest();
  }

  @Test
  public void testStaticMethod() {
    inspection.get().doTest();
  }

  @Test
  public void testClassMethod() {
    inspection.get().doTest();
  }

  @Test
  public void testProperty() {
    inspection.get().doTest();
  }

  @Test
  public void testSelfName() {
    inspection.get().doTest();
  }

  @Test
  public void testNotImplemented() {
    inspection.get().doTest();
  }

  @Test
  public void testDecorated() {
    inspection.get().doTest();
  }

  @Test
  public void testOverwrittenMethod() {
    inspection.get().doTest();
  }

  @Test
  public void testSuperMethod() {
    inspection.get().doTest();
  }

  @Test
  public void testAbstractProperty() {
    inspection.get().doTest();
  }

  @Test
  public void testPropertyWithAlias() {
    inspection.get().doTest();
  }

  //PY-17671
  @Test
  public void testMethodWithAttributes() {
    inspection.get().doTest();
  }

  //PY-17824
  @Test
  public void testTestClasses() {
    inspection.get().doTest();
  }

  // PY-22091
  @Test
  public void testFString() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON36, () -> inspection.get().doTest());
  }

  // PY-18866
  @Test
  public void testSuperSamePy3() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON34, () -> inspection.get().doTest());
  }

  // PY-18866
  @Test
  public void testSuperNotSamePy3() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON34, () -> inspection.get().doTest());
  }

  // PY-24817
  @Test
  public void testDocumentedEmpty() {
    inspection.get().doTest();
  }

  // PY-25076
  @Test
  public void testAttributeNamedSelf() {
    inspection.get().doTest();
  }
}
