/*
 * Copyright 2000-2016 JetBrains s.r.o.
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
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyAugmentAssignmentInspection")
@Subsystems.Inspections
@Layers.Functional
public class PyAugmentAssignmentInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyInspectionTestFixture> inspection = pyInspectionFixture(moduleFixture, PyAugmentAssignmentInspection.class);

  @Test
  public void testMult() {
    inspection.get().doTest();
  }

  @Test
  public void testAdd() {
    inspection.get().doTest();
  }

  @Test
  public void testNegativeAssignment() {
    inspection.get().doTest();
  }

  @Test
  public void testNegativeName() {
    inspection.get().doTest();
  }

  @Test
  public void testNegative() {
    inspection.get().doTest();
  }

  @Test
  public void testNegativeMinus() {
    inspection.get().doTest();
  }

  @Test
  public void testNegativeString() {
    inspection.get().doTest();
  }

  @Test
  public void testString() {
    inspection.get().doTest();
  }

  @Test
  public void testNumeric() {
    inspection.get().doTest();
  }

  @Test
  public void testList() {
    inspection.get().doTest();
  }

  @Test
  public void testDifferentOperations() {
    inspection.get().doTest();
  }

  // PY-7605
  @Test
  public void testStrOrUnknownFirstArg() {
    inspection.get().doTest();
  }

  // PY-20244
  @Test
  public void testSequenceConcatenation() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON35, () -> inspection.get().doTest());
  }

  // PY-15985
  @Test
  public void testNotSuggestedForChainedTarget() { inspection.get().doTest(); }
}
