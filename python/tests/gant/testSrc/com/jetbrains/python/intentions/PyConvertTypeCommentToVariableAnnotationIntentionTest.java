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

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/intentions/PyConvertTypeCommentToVariableAnnotationIntentionTest")
@Subsystems.CodeInsight
@Components.Intentions
@Layers.Functional
public class PyConvertTypeCommentToVariableAnnotationIntentionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyIntentionTestFixture> intention = pyIntentionFixture(moduleFixture);

  private void doPositiveTest() {
    intention.get().doTest(PyPsiBundle.message("INTN.convert.type.comment.to.variable.annotation"), LanguageLevel.PYTHON36);
  }

  private void doNegativeTest() {
    intention.get().runWithLanguageLevel(LanguageLevel.PYTHON36, () -> intention.get().doNegativeTest(PyPsiBundle.message(
      "INTN.convert.type.comment.to.variable.annotation")));
  }

  @Test
  public void testSimpleAssignment() {
    doPositiveTest();
  }

  @Test
  public void testBadLanguageLevel() {
    intention.get().runWithLanguageLevel(LanguageLevel.PYTHON35, () -> intention.get().doNegativeTest(PyPsiBundle.message(
      "INTN.convert.type.comment.to.variable.annotation")));
  }

  @Test
  public void testChainedAssignment() {
    doNegativeTest();
  }

  @Test
  public void testAssignmentWithUnpacking() {
    doPositiveTest();
  }

  @Test
  public void testAssignmentWithComplexUnpacking() {
    doPositiveTest();
  }

  @Test
  public void testMultilineAssignment() {
    doPositiveTest();
  }

  @Test
  public void testSimpleForLoop() {
    doPositiveTest();
  }

  @Test
  public void testSimpleWithStatement() {
    doPositiveTest();
  }

  @Test
  public void testForLoopWithUnpacking() {
    doPositiveTest();
  }

  @Test
  public void testForLoopWithComplexUnpacking() {
    doPositiveTest();
  }

  @Test
  public void testWithStatementWithUnpacking() {
    doPositiveTest();
  }

  @Test
  public void testWithStatementWithComplexUnpacking() {
    doPositiveTest();
  }

  @Test
  public void testWithStatementWithMultipleWithItems() {
    doNegativeTest();
  }

  // EA-116787
  @Test
  public void testIllegalTypeHint() {
    doPositiveTest();
  }

  // PY-21195 EA-116787
  @Test
  public void testTypeHintFollowedByComment() {
    doPositiveTest();
  }

  // EA-117868
  @Test
  public void testIllegalTypeHintInAssignmentWithUnpacking() {
    doNegativeTest();
  }
}
