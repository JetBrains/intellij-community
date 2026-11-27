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
package com.jetbrains.python.inspections;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyInspectionTestFixture;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyInspectionTestFixtures.pyInspectionFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyGlobalUndefinedInspection")
@Subsystems.Inspections
@Layers.Functional
public class PyGlobalUndefinedInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyInspectionTestFixture> inspection = pyInspectionFixture(moduleFixture, PyGlobalUndefinedInspection.class);

  @Test
  public void testTruePositive() {
    inspection.get().doTest();
  }

  @Test
  public void testTrueNegative() {
    inspection.get().doTest();
  }

  // PY-37415
  @Test
  public void testReassignedAndAbsent() {
    inspection.get().doTest();
  }

  // PY-37415
  @Test
  public void testReassignedAndPresent() {
    inspection.get().doTest();
  }

  // PY-37623
  @Test
  public void testSeveralGlobals() {
    inspection.get().doTest();
  }

  // PY-37755
  @Test
  public void testSameNameMiddleTrueNegative() {
    inspection.get().doTest();
  }
}
