/*
 * Copyright 2000-2015 JetBrains s.r.o.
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

import com.intellij.idea.TestFor;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.documentation.PyDocumentationSettings;
import com.jetbrains.python.documentation.docstrings.DocStringFormat;
import com.jetbrains.python.fixtures.PyTestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Inspections
@Layers.Functional
public class PyNumpyTypeTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  public static final String TEST_DIRECTORY = "inspections/PyNumpyType/";

  @BeforeEach
  void setUp() {
    py.get().getFixture().copyDirectoryToProject(TEST_DIRECTORY, "");
  }

  private void doTest() {
    doTest(true);
  }

  private void doTest(boolean enableNumpyDocStringFormat) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    PyDocumentationSettings settings = PyDocumentationSettings.getInstance(myFixture.getModule());
    DocStringFormat originalFormat = settings.getFormat();
    try {
      if (enableNumpyDocStringFormat) {
        settings.setFormat(DocStringFormat.NUMPY);
      }
      myFixture.configureByFile(TEST_DIRECTORY + py.get().getTestName(false) + ".py");
      myFixture.enableInspections(PyTypeCheckerInspection.class, PyAssertTypeInspection.class);
      myFixture.checkHighlighting(true, false, true);
    }
    finally {
      settings.setFormat(originalFormat);
    }
  }

  @Test
  public void testNominalType() {
    doTest();
  }

  @Test
  public void testDtype() {
    doTest();
  }

  @Test
  public void testEmpty() {
    doTest();
  }

  @Test
  public void testTranspose() {
    doTest();
  }

  @Test
  public void testArgSort() {
    doTest();
  }

  @Test
  public void testVectorize() {
    doTest();
  }

  @Test
  public void testDefaultValue() {
    doTest();
  }

  @Test
  public void testDefaultValueKeyword() {
    doTest();
  }

  @TestFor(issues = "PY-88579")
  @Test
  public void testDefaultNone() {
    doTest();
  }

  @TestFor(issues = "PY-88579")
  @Test
  public void testDefaultValueVariants() {
    doTest();
  }

  @Test
  public void testSort() {
    doTest();
  }

  @Test
  public void testArrayLike() {
    doTest();
  }

  @TestFor(issues = "PY-88579")
  @Test
  public void testTypeHintHasPriority() {
    doTest();
  }

  @TestFor(issues = "PY-32793")
  @Test
  public void testReturnTypeHintHasPriority() {
    doTest();
  }

  @TestFor(issues = {"PY-32793", "PY-89314"})
  @Test
  public void testReturnTypeWithBrackets() {
    doTest();
  }

  @TestFor(issues = {"PY-32793", "PY-89314"})
  @Test
  public void testReturnTypeUnion() {
    doTest();
  }

  @Test
  public void testUFunc() {
    doTest(false);
  }

  @Test
  public void testUFuncMixedWithNumber() {
    doTest();
  }

  @Test
  public void testReturnOptional() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile(TEST_DIRECTORY + py.get().getTestName(false) + ".py");
    myFixture.enableInspections(PyTypeCheckerInspection.class);
    myFixture.checkHighlighting(true, false, true);
  }

  @Test
  public void testReturnTuple() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile(TEST_DIRECTORY + py.get().getTestName(false) + ".py");
    myFixture.enableInspections(PyTypeCheckerInspection.class);
    myFixture.checkHighlighting(true, false, true);
  }

  @Test
  public void testSlogdet() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile(TEST_DIRECTORY + py.get().getTestName(false) + ".py");
    myFixture.enableInspections(PyTypeCheckerInspection.class);
    myFixture.checkHighlighting(true, false, true);
  }
}
