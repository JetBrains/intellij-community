// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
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
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyAsyncCallInspection")
@Subsystems.Inspections
@Layers.Functional
public class PyAsyncCallInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyInspectionTestFixture> inspection = pyInspectionFixture(moduleFixture, PyAsyncCallInspection.class);

  // PY-17292
  @Test
  public void testAsyncFromAsyncCall() {
    inspection.get().doTest();
  }

  // PY-17292
  @Test
  public void testCorrectAsyncioCorCall() {
    inspection.get().doMultiFileTest("a.py");
  }

  // PY-17292
  @Test
  public void testTypesCorFromAsyncCall() {
    inspection.get().doMultiFileTest("a.py");
  }

  // PY-17292
  @Test
  public void testAsyncioCorFromAsyncioCorCall() {
    inspection.get().doMultiFileTest("a.py");
  }

  // PY-17292
  @Test
  public void testFutureLikeFromAsyncCall() {
    inspection.get().doTest();
  }

  // PY-17292
  @Test
  public void testCorrectCalls() {
    inspection.get().doTest();
  }

  // PY-31598
  @Test
  public void testScheduleFutureBuiltin() {
    inspection.get().doMultiFileTest("a.py");
  }

  // PY-31598
  @Test
  public void testScheduleTask37() {
    inspection.get().doMultiFileTest("a.py");
  }

  // PY-84027
  @Test
  public void testCreateTaskIsOk() {
    inspection.get().doTest();
  }
}
