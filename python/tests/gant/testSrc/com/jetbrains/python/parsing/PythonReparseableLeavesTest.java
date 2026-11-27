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
@TestDataPath("$PROJECT_ROOT/community/python/testData/psi/incrementalParsing/reparseableLeaves")
@Subsystems.Parsing
@Layers.Functional
public class PythonReparseableLeavesTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PythonIncrementalParsingTestFixture> parsing =
    pythonIncrementalParsingFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/psi/incrementalParsing/reparseableLeaves");

  @Test
  public void testIdentifierInClassName() {
    parsing.get().doTest();
  }

  @Test
  public void testIdentifierInMethodName() {
    parsing.get().doTest();
  }

  @Test
  public void testIdentifierKeywordInMethodName() {
    parsing.get().doTest(true, false);
  }

  @Test
  public void testEmptyIdentifier() {
    parsing.get().doTest(true, false);
  }

  @Test
  public void testIdentifierInAssignment() {
    parsing.get().doTest();
  }

  @Test
  public void testIdentifierInParameterList() {
    parsing.get().doTest();
  }

  @Test
  public void testIdentifierInParameterListChangedToKwarg() {
    parsing.get().doTest();
  }

  @Test
  public void testIdentifierInParameterListChangedToStarArg() {
    parsing.get().doTest();
  }

  @Test
  public void testIdentifierWhitespaceAfter() {
    parsing.get().doTest();
  }

  @Test
  public void testIdentifierWhitespaceBefore() {
    parsing.get().doTest();
  }

  @Test
  public void testIdentifierWhitespaceInTheMiddle() {
    parsing.get().doTest(true, false);
  }

  @Test
  public void testSingleQuotationMarksStringSimpleChange() {
    parsing.get().doTest();
  }

  @Test
  public void testDoubleQuotationMarksStringSimpleChange() {
    parsing.get().doTest();
  }

  @Test
  public void testDoubleQuotationMarksTripleQuotedStringSimpleChange() {
    parsing.get().doTest();
  }

  @Test
  public void testStringChangedToReference() {
    parsing.get().doTest();
  }

  @Test
  public void testSingleQuotedStringChangedToTripleQuoted() {
    parsing.get().doTest();
  }

  @Test
  public void testSingleQuotedStringChangedToTripleQuotedWithDoubleQuotationMarks() {
    parsing.get().doTest();
  }

  @Test
  public void testTripleQuotedStringChangedToSingleQuoted() {
    parsing.get().doTest();
  }

  @Test
  public void testSimpleEndOfLineComment() {
    parsing.get().doTest();
  }

  @Test
  public void testSingleLineCommentReplacedWithMultilineStringLiteral() {
    parsing.get().doTest();
  }

  @Test
  public void testSingleQuotedStringChangedToMultipleTokens() {
    parsing.get().doTest();
  }

  @Test
  public void testTripleQuotedStringChangedToMultipleTokens() {
    parsing.get().doTest();
  }

  @Test
  public void testSimpleDocstring() {
    parsing.get().doTest();
  }

  @Test
  public void testEndOfLineCommentWithNewExpressionOnTheNextLine() {
    parsing.get().doTest();
  }

  @Test
  public void testMultilineTripleQuotedStringChangedToSingleLineSingleQuoted() {
    parsing.get().doTest();
  }

  @Test
  public void testFStringNotReparsed() {
    parsing.get().doTest();
  }
  
  @Test
  public void testSingleQuotedStringReparsedInsideFString() {
    parsing.get().doTest();
  }
  
  @Test
  public void testIdentifierReparsedInsideFString() {
    parsing.get().doTest();
  }
  
  @Test
  public void testIdentifierBeforeFloatingPointFormatReparsedInFSting() {
    parsing.get().doTest();
  }

  @Test
  public void testTripleQuotedStringReparsedInsideFString() {
    parsing.get().doTest();
  }

  @Test
  public void testMultilineTripleQuotedStringReparsedInsideFString() {
    parsing.get().doTest();
  }

  @Test
  public void testNewQuoteBeforeSingleQuotedString() {
    parsing.get().doTest(true, false);
  }

  @Test
  public void testNewQuoteBeforeDoubleQuotedString() {
    parsing.get().doTest(true, false);
  }

  @Test
  public void testNewQuoteBeforeSingleQuotedStringRecovery() {
    parsing.get().doTest(false, true);
  }

  @Test
  public void testNewQuoteBeforeDoubleQuotedStringRecovery() {
    parsing.get().doTest(false, true);
  }

  @Test
  public void testTripleQuotedStringChangedToThreeQuotesSingleQuotationMarks() {
    parsing.get().doTest(true, false);
  }

  @Test
  public void testStringWithTwoQuotationMarksInTheBeginningChangedToTripleQuoted() {
    parsing.get().doTest(false, true);
  }

  // Checks if the identifier (e.g. `Noe`) correctly re-highlighted into the None keyword and transformed into the Py:NONE_KEYWORD
  @Test
  public void testNoneKeyWordHighlighted() {
    parsing.get().doTest();
  }

  @Test
  public void testTrueKeyWordHighlighted() {
    parsing.get().doTest();
  }
}