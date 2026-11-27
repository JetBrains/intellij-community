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
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Inspections
@Layers.Functional
public class PyPep8NamingInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @Test
  public void testFunctionVariable() {
    doTest();
  }

  @Test
  public void testClassName() {
    doTest();
  }

  @Test
  public void testArgumentName() {
    doTest();
  }

  @Test
  public void testFunctionName() {
    doTest();
  }

  @Test
  public void testImportConstant() {
    doTest();
  }

  @Test
  public void testImportCamelAsLower() {
    doTest();
  }

  @Test
  public void testImportLowerAsNonLower() {
    doTest();
  }

  @Test
  public void testOverridden() {
    doTest();
  }

  @Test
  public void testGlobals() {
    doTest();
  }

  @Test
  public void testClassAttributes() {
    doTest();
  }
  @Test
  public void testScandinavian() {
    doTest();
  }

  // PY-13537
  @Test
  public void testDescendantOfStandardClass() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("inspections/PyPep8NamingInspection/" + py.get().getTestName(true) + ".py");
    final PyPep8NamingInspection inspection = new PyPep8NamingInspection();
    inspection.ignoredBaseClasses.add("collections.OrderedDict");
    myFixture.enableInspections(inspection);
    myFixture.checkHighlighting(false, false, true);
  }

  @Test
  public void testTest() {
    doMultiFileTest();
  }

  @Test
  public void testIgnoreN801() {
    doIgnoredErrorsTest("N801");
  }

  @Test
  public void testIgnoreN802() {
    doIgnoredErrorsTest("N802");
  }

  @Test
  public void testIgnoreN803() {
    doIgnoredErrorsTest("N803");
  }

  @Test
  public void testIgnoreN806() {
    doIgnoredErrorsTest("N806");
  }

  @Test
  public void testIgnoreOnlyOneError() {
    doIgnoredErrorsTest("N806");
  }

  // PY-17429
  @Test
  public void testContextManager() {
    doTest();
  }

  @Test
  public void testClassNameWithTwoUnderscores() {
    doTest();
  }
  
  // PY-19096
  @Test
  public void testContentManagerWithCamelCaseName() {
    doTest();
  }

  @Test
  public void testNamedTupleInsideFunction() {
    doTest();
  }

  @Test
  public void testOverrideFromModule() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFiles("inspections/PyPep8NamingInspection/" + py.get().getTestName(true) + ".py",
                               "inspections/PyPep8NamingInspection/tmp1.py");
    myFixture.enableInspections(PyPep8NamingInspection.class);
    myFixture.checkHighlighting(false, false, true);
  }

  private void doTest() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("inspections/PyPep8NamingInspection/" + py.get().getTestName(true) + ".py");
    myFixture.enableInspections(PyPep8NamingInspection.class);
    myFixture.checkHighlighting(false, false, true);
  }

  private void doMultiFileTest() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject("inspections/PyPep8NamingInspection/" + py.get().getTestName(true), "");
    myFixture.configureByFile("a.py");
    myFixture.enableInspections(PyPep8NamingInspection.class);
    myFixture.checkHighlighting(false, false, true);
  }

  private void doIgnoredErrorsTest(String errorCode) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFiles("inspections/PyPep8NamingInspection/ignored/" + py.get().getTestName(true) + ".py");
    final PyPep8NamingInspection inspection = new PyPep8NamingInspection();
    inspection.ignoredErrors.add(errorCode);
    myFixture.enableInspections(inspection);
    myFixture.checkHighlighting(false, false, true);
  }
}
