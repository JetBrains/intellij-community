/*
 * Copyright 2000-2016 JetBrains s.r.o.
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
package com.jetbrains.python.intentions;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PyPsiBundle;
import com.jetbrains.python.allure.Components;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyIntentionTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyIntentionTestFixtures.pyIntentionFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

/**
 * @author Mikhail Golubev
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/intentions/PyConvertToFStringIntentionTest")
@Subsystems.CodeInsight
@Components.Intentions
@Layers.Functional
public class PyConvertToFStringIntentionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyIntentionTestFixture> intention = pyIntentionFixture(moduleFixture);

  private void doTest() {
    intention.get().doTest(PyPsiBundle.message("INTN.convert.to.fstring.literal"), LanguageLevel.PYTHON36);
  }

  private void doNegativeTest() {
    intention.get().runWithLanguageLevel(LanguageLevel.PYTHON36, () -> intention.get().doNegativeTest(PyPsiBundle.message("INTN.convert.to.fstring.literal")));
  }
  
  @Test
  public void testFormatMethodByteString() {
    doNegativeTest();
  }

  @Test
  public void testFormatMethodGluedString() {
    doNegativeTest();
  }

  @Test
  public void testPercentOperatorDynamicWidth() {
    doNegativeTest();
  }

  @Test
  public void testPercentOperatorDynamicPrecision() {
    doNegativeTest();
  }
  
  // PY-21243
  @Test
  public void testPercentOperatorFallbackResolveResultForNamedChunk() {
    doNegativeTest();
  }

  // PY-21243
  @Test
  public void testPercentOperatorFallbackResolveResultForPositionalChunk() {
    doNegativeTest();
  }

  @Test
  public void testPercentOperatorSingleExpression() {
    doTest();
  }

  @Test
  public void testPercentOperatorSimpleTuple() {
    doTest();
  }

  @Test
  public void testPercentOperatorSimpleDictLiteral() {
    doTest();
  }

  @Test
  public void testPercentOperatorSimpleDictConstructorCall() {
    doTest();
  }

  @Test
  public void testPercentOperatorQuotesInsideInlinedExpressions() {
    doTest();
  }

  @Test
  public void testPercentOperatorMultilineExpression() {
    doNegativeTest();
  }

  @Test
  public void testPercentOperatorExpressionWithBackslash() {
    doNegativeTest();    
  }

  @Test
  public void testPercentOperatorExpressionContainsOriginalHostQuote() {
    doNegativeTest();
  }

  @Test
  public void testPercentOperatorExpressionContainsAlternativeHostQuote() {
    doNegativeTest();
  }

  // PY-24232
  @Test
  public void testPercentOperatorRemovingEscapingFromPercentSigns() {
    doTest();
  }

  // PY-38319
  @Test
  public void testPercentOperatorAddingEscapingToCurlyBraces() {
    doTest();
  }

  @Test
  public void testFormatMethodSimple() {
    doTest();
  }

  @Test
  public void testFormatMethodAttributeReferences() {
    doTest();
  }

  @Test
  public void testFormatMethodItemAccess() {
    doTest();
  }
  
  // PY-21245
  @Test
  public void testFormatMethodIndexContainsHostAlternativeQuote() {
    doTest();
  }
  
  // PY-21245
  @Test
  public void testFormatMethodIndexContainsQuoteOfMultilineHost() {
    doTest();    
  }
  
  // PY-21245
  @Test
  public void testFormatMethodIndexContainsAlternativeQuoteOfMultilineHost() {
    doTest();    
  }

  // PY-21245
  @Test
  public void testFormatMethodIndexContainsBothTypesOfQuotesInsideMultilineHost() {
    doTest();
  }

  @Test
  public void testFormatMethodIndexContainsBackslash() {
    doTest();
  }

  @Test
  public void testPercentOperatorWidthAndPrecision() {
    doTest();
  }

  @Test
  public void testFormatMethodWrongStringMethod() {
    doNegativeTest();
  }

  @Test
  public void testPercentOperatorInlineMultilineTripleQuotedString() {
    doNegativeTest();
  }

  @Test
  public void testPercentOperatorInlineOneLineTripleQuotedString() {
    doTest();
  }

  @Test
  public void testPercentOperatorInlineSingleQuotedStringInsideTripleQuotedString() {
    doTest();
  }

  // PY-21244
  @Test
  public void testFormatMethodNestedFields() {
    doTest();
  }
  
  // PY-21244
  @Test
  public void testFormatMethodNestedFields2() {
    doTest();
  }

  // PY-21244
  @Test
  public void testFormatMethodNestedFields3() {
    doTest();
  }

  // PY-21244
  @Test
  public void testFormatMethodParentFieldUnresolved() {
    doNegativeTest();
  }

  // PY-21246
  @Test
  public void testFormatMethodWrapExpressionsInParentheses() {
    doTest();
  }

  // PY-21246
  @Test
  public void testPercentOperatorWrapLambdaInParentheses() {
    doTest();
  }
}
