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
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyAttributeOutsideInitInspection")
@Subsystems.Inspections
@Layers.Functional
public class PyAttributeOutsideInitInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyInspectionTestFixture> inspection =
    pyInspectionFixture(moduleFixture, PyAttributeOutsideInitInspection.class);

  @Test
  public void testTruePositive() {
    inspection.get().doTest();
  }

  @Test
  public void testTrueNegative() {
    inspection.get().doTest();
  }

  @Test
  public void testDefinedInSuperClass() {
    inspection.get().doTest();
  }

  @Test
  public void testTestClass() {
    inspection.get().getFixture().configureByFile("packages/unittest/unittest.py");
    inspection.get().doTest();
  }

  @Test
  public void testUnitTest() {
    inspection.get().getFixture().configureByFile("packages/unittest/unittest.py");
    inspection.get().doTest();
  }

  @Test
  public void testFromSuperClassWithoutInit() {
    inspection.get().doTest();
  }

  @Test
  public void testFromSuperHierarchy() {
    inspection.get().doTest();
  }

  @Test
  public void testClassAttrs() {
    inspection.get().doTest();
  }

  @Test
  public void testBaseClassAttrs() {
    inspection.get().doTest();
  }

  @Test
  public void testInnerClass() {
    inspection.get().doTest();
  }

  @Test
  public void testStaticMethod() {
    inspection.get().doTest();
  }

  @Test
  public void testPrivateMethod() {
    inspection.get().doTest();
  }

  // PY-25263
  @Test
  public void testProperty() {
    inspection.get().doTest();
  }

  // PY-25263
  @Test
  public void testPropertyAnnotation() {
    inspection.get().doTest();
  }

  // PY-25263
  @Test
  public void testPropertyNotSetInInit() {
    inspection.get().doTest();
  }

  // PY-32585
  @Test
  public void testUpdatingInheritedProperty() {
    inspection.get().doTestByText("""
                   class Foo:
                       def __init__(self):
                           self._test = None

                       @property
                       def test(self):
                           return self._test

                       @test.setter
                       def test(self, value):
                           self._test = value

                   class Bar(Foo):
                       @property
                       def another_test(self):
                           return self.test

                       @another_test.setter
                       def another_test(self, value):
                           self.test = value""");
  }

  // PY-31049
  @Test
  public void testAttributesOfProperty() {
    inspection.get().doTest();
  }

  // PY-31376
  @Test
  public void testLocalVarInProperty() {
    inspection.get().doTest();
  }
}
