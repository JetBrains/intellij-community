// Copyright 2000-2017 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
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

/**
 * @author link
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyAssignmentToLoopOrWithParameterInspection")
@Subsystems.Inspections
@Layers.Functional
public class PyAssignmentToLoopOrWithParameterInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyInspectionTestFixture> inspection =
    pyInspectionFixture(moduleFixture, PyAssignmentToLoopOrWithParameterInspection.class);

  @Test
  public void testGood() {
    inspection.get().doTest();
  }

  @Test
  public void testBad() {
    inspection.get().doTest();
  }

  // PY-26137
  @Test
  public void testRedeclaredUnderscore() {
    inspection.get().doTest();
  }
}
