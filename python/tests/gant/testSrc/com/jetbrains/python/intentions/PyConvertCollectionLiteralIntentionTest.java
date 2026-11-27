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
@TestDataPath("$PROJECT_ROOT/community/python/testData/intentions/PyConvertCollectionLiteralIntentionTest")
@Subsystems.CodeInsight
@Components.Intentions
@Layers.Functional
public class PyConvertCollectionLiteralIntentionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyIntentionTestFixture> intention = pyIntentionFixture(moduleFixture);

  // PY-9419
  @Test
  public void testConvertParenthesizedTupleToList() {
    intention.get().doIntentionTest(getConvertTupleToList());
  }

  // PY-9419
  @Test
  public void testConvertTupleWithoutParenthesesToList() {
    intention.get().doIntentionTest(getConvertTupleToList());
  }

  // PY-9419
  @Test
  public void testConvertTupleWithoutClosingParenthesisToList() {
    intention.get().doIntentionTest(getConvertTupleToList());
  }

  // PY-9419
  @Test
  public void testConvertParenthesizedTupleToSet() {
    intention.get().doIntentionTest(getConvertTupleToSet());
  }

  // PY-9419
  @Test
  public void testConvertTupleToSetNotAvailableWithoutSetLiterals() {
    intention.get().runWithLanguageLevel(LanguageLevel.PYTHON26, () -> intention.get().doNegativeTest(getConvertTupleToSet()));
  }

  // PY-9419
  @Test
  public void testConvertTupleToSetNotAvailableInAssignmentTarget() {
    intention.get().doNegativeTest(getConvertTupleToSet());
  }

  // PY-9419
  @Test
  public void testConvertTupleToSetNotAvailableInForLoop() {
    intention.get().doNegativeTest(getConvertTupleToSet());
  }

  // PY-9419
  @Test
  public void testConvertTupleToSetNotAvailableInComprehension() {
    intention.get().doNegativeTest(getConvertTupleToSet());
  }

  // PY-9419
  @Test
  public void testConvertListToTuple() {
    intention.get().doIntentionTest(getConvertListToTuple());
  }

  // PY-9419
  @Test
  public void testConvertListWithoutClosingBracketToTuple() {
    intention.get().doIntentionTest(getConvertListToTuple());
  }

  // PY-9419
  @Test
  public void testConvertListToSet() {
    intention.get().doIntentionTest(getConvertListToSet());
  }

  // PY-9419
  @Test
  public void testConvertSetToTuple() {
    intention.get().doIntentionTest(getConvertSetToTuple());
  }

  // PY-9419
  @Test
  public void testConvertSetWithoutClosingBraceToTuple() {
    intention.get().doIntentionTest(getConvertSetToTuple());
  }

  // PY-9419
  @Test
  public void testConvertSetToList() {
    intention.get().doIntentionTest(getConvertSetToList());
  }

  // PY-16335
  @Test
  public void testConvertLiteralPreservesFormattingAndComments() {
    intention.get().doIntentionTest(getConvertTupleToList());
  }

  // PY-16553
  @Test
  public void testConvertOneElementListToTuple() {
    intention.get().doIntentionTest(getConvertListToTuple());
  }
  
  // PY-16553
  @Test
  public void testConvertOneElementIncompleteListToTuple() {
    intention.get().doIntentionTest(getConvertListToTuple());
  }

  // PY-16553
  @Test
  public void testConvertOneElementListWithCommentToTuple() {
    intention.get().doIntentionTest(getConvertListToTuple());
  }
  
  // PY-16553
  @Test
  public void testConvertOneElementListWithCommaAfterCommentToTuple() {
    intention.get().doIntentionTest(getConvertListToTuple());
  }

  // PY-16553
  @Test
  public void testConvertOneElementTupleToList() {
    intention.get().doIntentionTest(getConvertTupleToList());
  }

  // PY-16553
  @Test
  public void testConvertOneElementTupleWithoutParenthesesToSet() {
    intention.get().doIntentionTest(getConvertTupleToSet());
  }

  // PY-16553
  @Test
  public void testConvertOneElementTupleWithCommentToList() {
    intention.get().doIntentionTest(getConvertTupleToList());
  }

  // PY-19399
  @Test
  public void testCannotConvertEmptyTupleToSet() {
    intention.get().doNegativeTest(getConvertTupleToSet());
  }
  
  // PY-19399
  @Test
  public void testCannotConvertEmptyListToSet() {
    intention.get().doNegativeTest(getConvertListToSet());
  }

  // PY-49288
  @Test
  public void testCannotConvertTupleInAnnotationToList() {
    intention.get().doNegativeTest(getConvertTupleToList());
  }

  // PY-49288
  @Test
  public void testCannotConvertTupleInTypeCommentToSet() {
    intention.get().doNegativeTest(getConvertTupleToSet());
  }

  // PY-49288
  @Test
  public void testCannotConvertTupleInFunctionTypeCommentToSet() {
    intention.get().doNegativeTest(getConvertTupleToSet());
  }

  // PY-49288
  @Test
  public void testCannotConvertTupleInTypeAliasToSet() {
    intention.get().doNegativeTest(getConvertTupleToSet());
  }

  private static String getConvertTupleToList() {
    return PyPsiBundle.message("INTN.convert.collection.literal", "tuple", "list");
  }

  private static String getConvertTupleToSet() {
    return PyPsiBundle.message("INTN.convert.collection.literal", "tuple", "set");
  }

  private static String getConvertListToTuple() {
    return PyPsiBundle.message("INTN.convert.collection.literal", "list", "tuple");
  }

  private static String getConvertListToSet() {
    return PyPsiBundle.message("INTN.convert.collection.literal", "list", "set");
  }

  private static String getConvertSetToTuple() {
    return PyPsiBundle.message("INTN.convert.collection.literal", "set", "tuple");
  }

  private static String getConvertSetToList() {
    return PyPsiBundle.message("INTN.convert.collection.literal", "set", "list");
  }
}
