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
package com.jetbrains.python;

import com.intellij.codeInsight.editorActions.fillParagraph.FillParagraphAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.codeInsight.PyCodeInsightSettings;
import com.jetbrains.python.fixtures.PyTestFixture;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

/**
 * User : ktisha
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Editing
@Layers.Functional
public class PyFillParagraphTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @Test
  public void testDocstring() {
    doTest();
  }

  @Test
  public void testMultilineDocstring() {
    doTest();
  }

  @Test
  public void testDocstringOneParagraph() {
    doTest();
  }

  @Test
  public void testString() {
    doTestWithParenthesizeOnEnter(false, 120);
  }

  @Test
  public void testComment() {
    doTest();
  }

  @Test
  public void testCommentSecondParagraph() {
    doTest();
  }

  @Test
  public void testPrefixPostfix() {
    doTest();
  }

  @Test
  public void testSingleLine() {
    doTest();
  }

  @Test
  public void testEmptyMultilineString() {
    doTest();
  }

  @Test
  public void testEnter() {
    doTestWithMargin(80);
  }

  // PY-26422
  @Test
  public void testFString() {
    doTestWithParenthesizeOnEnter(false, 20);
  }

  private void doTest() {
    doTestWithMargin(120);
  }

  private void doTestWithMargin(int margin) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    py.get().getCodeStyleSettings().setRightMargin(PythonLanguage.INSTANCE, margin);
    String baseName = "/fillParagraph/" + py.get().getTestName(true);
    myFixture.configureByFile(baseName + ".py");
    EdtTestUtil.runInEdtAndWait(() -> myFixture.testAction(new FillParagraphAction()));
    myFixture.checkResultByFile(baseName + "_after.py", true);
  }

  private void doTestWithParenthesizeOnEnter(boolean enabled, int margin) {
    boolean initialValue = PyCodeInsightSettings.getInstance().PARENTHESISE_ON_ENTER;
    try {
      PyCodeInsightSettings.getInstance().PARENTHESISE_ON_ENTER = enabled;
      doTestWithMargin(margin);
    } finally {
      PyCodeInsightSettings.getInstance().PARENTHESISE_ON_ENTER = initialValue;
    }
  }
}
