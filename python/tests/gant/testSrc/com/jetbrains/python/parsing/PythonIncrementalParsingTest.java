// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.parsing;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PythonIncrementalParsingTestFixture;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static com.jetbrains.python.fixtures.PythonIncrementalParsingTestFixtures.pythonIncrementalParsingFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/psi/incrementalParsing")
@Subsystems.Parsing
@Layers.Functional
public class PythonIncrementalParsingTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PythonIncrementalParsingTestFixture> parsing =
    pythonIncrementalParsingFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/psi/incrementalParsing");

  @Test
  public void testStatementListAddElement() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListRemoveElement() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListTypeInTryExcept() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListAddElementOnParentIndentationLevel() {
    parsing.get().doTest(true, false);
  }

  @Test
  public void testStatementListAddElementWithUnexpectedIndent() {
    parsing.get().doTest(true, false);
  }

  @Test
  public void testStatementListLeaveStatementListEmpty() {
    parsing.get().doTest(true, false);
  }

  @Test
  public void testStatementListNoReparseAfterRestoringIndentationLevel() {
    parsing.get().doTest(false, true);
  }

  @Test
  public void testStatementListOnTheSameLineAfterColon() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListReplaceMethodWithMultipleMethods() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListMoveMethodToParentIndentationLevel() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListMoveMethodToChildIndentationLevel() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListEditInNestedFunction() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListEditInNestedIfElse() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListEditIn3LevelNesting() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListAddInExceptBlock() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListAddInFinallyBlock() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListEditClassBody() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListAddMethodToClass() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListReplacePassWithStatement() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListEditInWithBody() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListEditInsideParentheses() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListAddCommentOnlyLine() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListEditSameLineIf() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListBackslashContinuation() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListEditMultilineString() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListEditInNestedClass() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListEditOuterWithNestedClass() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListEditInDeeplyNestedClassMethod() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListInsertEntireFunction() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListDeleteEntireFunction() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListInsertClassIntoClass() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListDeleteMultipleStatements() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListInsertMultipleFunctions() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListDeleteNestedFunctionBody() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListEditFunctionFirstStatement() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListEditFunctionLastStatement() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListEditBetweenMethods() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListAddEmptyLineInBlock() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListEditNearFunctionDef() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListEditAfterDecorator() {
    parsing.get().doTest();
  }

  @Test
  public void testStatementListDedentDeeplyNestedToZero() {
    parsing.get().doTest(true, false);
  }

  @Test
  public void testStatementListOverIndentDeeplyNested() {
    parsing.get().doTest(true, false);
  }

  @Test
  public void testStatementListDedentMiddleOfBlock() {
    parsing.get().doTest(true, false);
  }

  @Test
  public void testStatementListIndentEntireBlock() {
    parsing.get().doTest(true, false);
  }

  @Test
  public void testStatementListMoveStatementAcrossBlocks() {
    parsing.get().doTest(true, false);
  }
}
