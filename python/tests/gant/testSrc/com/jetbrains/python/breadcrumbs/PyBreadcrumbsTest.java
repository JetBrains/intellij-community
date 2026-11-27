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
package com.jetbrains.python.breadcrumbs;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.components.breadcrumbs.Crumb;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/breadcrumbs")
@Subsystems.CodeInsight
@Layers.Functional
public class PyBreadcrumbsTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/breadcrumbs");

  @Test
  public void testDictKey() {
    doTest();
  }

  @Test
  public void testLambda() {
    doTest();
  }

  @Test
  public void testLargeLambda() {
    doTest();
  }

  @Test
  public void testTry() {
    doTest();
  }

  @Test
  public void testExcept() {
    doTest();
  }

  @Test
  public void testExceptAll() {
    doTest();
  }

  @Test
  public void testExceptAs() {
    doTest();
  }

  @Test
  public void testFinally() {
    doTest();
  }

  @Test
  public void testTryElse() {
    doTest();
  }

  @Test
  public void testIf() {
    doTest();
  }

  @Test
  public void testElif() {
    doTest();
  }

  @Test
  public void testIfElse() {
    doTest();
  }

  @Test
  public void testFor() {
    doTest();
  }

  @Test
  public void testAsyncFor() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON35, this::doTest);
  }

  @Test
  public void testForElse() {
    doTest();
  }

  @Test
  public void testWhile() {
    doTest();
  }

  @Test
  public void testWhileElse() {
    doTest();
  }

  @Test
  public void testWith() {
    doTest();
  }

  @Test
  public void testWithAs() {
    doTest();
  }

  @Test
  public void testSeveralWith() {
    doTest();
  }

  @Test
  public void testSeveralWithAs() {
    doTest();
  }

  @Test
  public void testAsyncWith() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON35, this::doTest);
  }

  @Test
  public void testAsyncWithAs() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON35, this::doTest);
  }

  @Test
  public void testAsyncSeveralWith() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON35, this::doTest);
  }

  @Test
  public void testAsyncSeveralWithAs() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON35, this::doTest);
  }

  @Test
  public void testClass() {
    doTest();
  }

  @Test
  public void testMethod() {
    doTest();
  }

  @Test
  public void testFunction() {
    doTest();
  }

  @Test
  public void testFunctionBodySpaceCaret() {
    doTest();
  }

  @Test
  public void testFunctionBodyCaret() {
    doTest();
  }

  @Test
  public void testFunctionBodySpaceCaretNewLineFunction() {
    doTest();
  }

  @Test
  public void testFunctionNewLineSpaceCaretNewLineFunction() {
    doTest();
  }

  @Test
  public void testFunctionNewLineCaretNewLineFunction() {
    doTest();
  }

  @Test
  public void testFunctionNewLineSpaceCaretSpaceFunction() {
    doTest();
  }

  @Test
  public void testFunctionNewLineCaretSpaceFunction() {
    doTest();
  }

  @Test
  public void testMultiLineDictLiteralCaretAfterFirstKeyValueExpression() {
    doTest();
  }

  @Test
  public void testSingleLineDictLiteralCaretAfterFirstKeyValueExpression() {
    doTest();
  }

  @Test
  public void testSingleLineDictLiteralCaretAfterComma() {
    doTest();
  }

  @Test
  public void testSingleLineDictLiteralCaretAfterSecondKeyValueExpression() {
    doTest();
  }

  private void doTest() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String testName = py.get().getTestName(true);

    myFixture.configureByFile(testName + ".py");

    final String breadcrumbsAndTooltips = ReadAction.computeBlocking(() -> getBreadcrumbsAndTooltips(myFixture.getBreadcrumbsAtCaret()));

    PlatformTestUtil.assertSameLinesWithFile(py.get().getTestDataPath() + "/" + testName + "_crumbs.txt", breadcrumbsAndTooltips);
  }

  @NotNull
  private static String getBreadcrumbsAndTooltips(List<Crumb> crumbs) {
    return crumbs
      .stream()
      .flatMap(crumb -> Stream.of("Crumb:", crumb.getText(), "Tooltip:", crumb.getTooltip()))
      .collect(Collectors.joining("\n"));
  }
}