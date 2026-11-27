// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.idea.TestFor;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestUtil;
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
@Subsystems.Editing
@Layers.Functional
public class PySelectWordTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @Test
  public void testWord() {
    doTest();
  }

  @Test
  public void testSlice() {   // PY-288
    doTest();
  }

  @Test
  public void testLiteral() {   // PY-1489
    doTest();
  }

  @Test
  public void testList() {   // PY-1686
    doTest();
  }

  @Test
  public void testComma() {   // PY-1378  
    doTest();
  }

  @Test
  public void testEscapeSequence() {  // PY-9014
    doTest();
  }

  @Test
  public void testEscapeSequenceRaw() {  // PY-10322
    doTest();
  }

  @Test
  public void testInsideEscapeSequence() {  // PY-9014
    doTest();
  }

  // PY-83580
  @Test
  public void testFStringFragmentExpressionTypeConversionAndFormatSelection() {
    doTest();
  }

  @TestFor(issues = "PY-88398")
  @Test
  public void testFStringQuote() {
    doTest();
  }

  @TestFor(issues = "PY-88398")
  @Test
  public void testRfStringQuote() {
    doTest();
  }

  @TestFor(issues = "PY-88398")
  @Test
  public void testTStringQuote() {
    doTest();
  }

  @TestFor(issues = "PY-88398")
  @Test
  public void testRtStringQuote() {
    doTest();
  }

  private void doTest() {
    CodeInsightTestUtil.doWordSelectionTestOnDirectory(py.get().getFixture(), "selectWord/" + py.get().getTestName(true), "py");
  }
}
