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
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyInspectionTestFixtures.pyInspectionFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyPropertyAccessInspection")
@Subsystems.Inspections
@Layers.Functional
public class PyPropertyAccessInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyInspectionTestFixture> inspection = pyInspectionFixture(moduleFixture, PyPropertyAccessInspection.class);

  @Test
  public void testTest() {
    inspection.get().doTest();
  }

  // PY-2313
  @Test
  public void testOverrideAssignment() {
    inspection.get().doTest();
  }

  // PY-20322
  @Test
  public void testAbcAbstractProperty() {
    inspection.get().doTest();
  }

  // PY-28206
  @Test
  public void testSlotOverridesProperty() {
    inspection.get().doTestByText(
      """
        class A(object):
            @property
            def name(self):
                return 'a'

        class B(A):
            __slots__ = ('name',)

            def __init__(self, name):
                self.name = name"""
    );
  }

  @Test
  public void testCachedProperty() {
    inspection.get().doMultiFileTest();
  }

  @Test
  public void testDjangoCachedProperty() {
    inspection.get().doMultiFileTest();
  }

  @Test
  public void testKombuCachedProperty() {
    inspection.get().doMultiFileTest();
  }
}
