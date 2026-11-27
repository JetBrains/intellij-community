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

import com.intellij.application.options.CodeStyle;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.codeStyle.CodeStyleSettings;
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

/**
 * Tests the "Join lines" handler.
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Editing
@Layers.Functional
public class PyJoinLinesTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  private void doTest() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("joinLines/" + py.get().getTestName(false) + ".py");
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_JOIN_LINES);
    myFixture.checkResultByFile("joinLines/" + py.get().getTestName(false) + "-after.py");
  }

  private void doTestWithCodeStyleSettings() {
    CodeStyleSettings settings = CodeStyle.getSettings(py.get().getFixture().getProject());
    settings.setRightMargin(PythonLanguage.getInstance(), 79);

    doTest();
  }

  @Test
  public void testBinaryOpBelow() {
    doTest();
  }

  @Test
  public void testBinaryOp() {
    doTest();
  }

  @Test
  public void testDictLCurly() {
    doTest();
  }

  @Test
  public void testDictRCurly() {
    doTest();
  }

  @Test
  public void testListLBracket() {
    doTest();
  }

  @Test
  public void testList() {
    doTest();
  }

  @Test
  public void testListRBracket() {
    doTest();
  }

  @Test
  public void testStatementColon() {
    doTest();
  }

  @Test
  public void testStatementComment() {
    doTest();
  }

  @Test
  public void testStatementCommentStatement() {
    doTest();
  }

  @Test
  public void testStringDifferentOneQuotes() {
    doTest();
  }

  @Test
  public void testStringDifferentOneQuotesBelow() {
    doTest();
  }

  @Test
  public void testStringOneQuoteEscEOL() {
    doTest();
  }

  @Test
  public void testStringOneQuotePlainRaw() {
    doTest();
  }

  @Test
  public void testStringOneQuotePlainU() {
    doTest();
  }

  @Test
  public void testStringTripleQuotesDifferent() {
    doTest();
  }

  @Test
  public void testStringTripleQuotes() {
    doTest();
  }

  @Test
  public void testTupleLPar() {
    doTest();
  }

  @Test
  public void testTuple() {
    doTest();
  }

  @Test
  public void testTupleRPar() {
    doTest();
  }

  @Test
  public void testTwoComments() {
    doTest();
  }

  // PY-7286
  @Test
  public void testTwoComments2() {
    doTest();
  }

  @Test
  public void testTwoStatements() {
    doTest();
  }

  @Test
  public void testStringWithSlash() {
    doTest();
  }

  @Test
  public void testListOfStrings() {
    doTest();
  }

  @Test
  public void testLongExpression() {
    doTest();
  }

  @Test
  public void testListComprehension() {
    doTest();
  }

  //PY-12205
  @Test
  public void testStringsProducesTooLongLineAfterJoin() {
    doTestWithCodeStyleSettings();
  }

  //PY-12205
  @Test
  public void testStringsWithDifferentQuotesTooLongToJoin() {
    doTestWithCodeStyleSettings();
  }

  //PY-12205
  @Test
  public void testStringsWithTripleQuotesTooLongToJoin() {
    doTestWithCodeStyleSettings();
  }

  //PY-12205
  @Test
  public void testCommentProducesTooLongLineAfterJoin() {

    doTestWithCodeStyleSettings();
  }

  // PY-15564
  @Test
  public void testBackslashBetweenTargetsInImport() {
    doTest();
  }

  // PY-15564
  @Test
  public void testBackslashBetweenTargetsInFromImport() {
    doTest();
  }

  @Test
  public void testFStrings() {
    doTest();
  }
  
  @Test
  public void testFStringAndPlainLiteral() {
    doTest();
  }

  @Test
  public void testSlashAtFirstLine() {
    doTest();
  }
}
