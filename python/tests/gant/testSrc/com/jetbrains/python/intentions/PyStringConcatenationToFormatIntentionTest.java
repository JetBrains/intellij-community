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
 * User : ktisha
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/intentions/PyStringConcatenationToFormatIntentionTest")
@Subsystems.CodeInsight
@Components.Intentions
@Layers.Functional
public class PyStringConcatenationToFormatIntentionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture, LanguageLevel.PYTHON27);
  private final TestFixture<PyIntentionTestFixture> intention = pyIntentionFixture(moduleFixture);

  @Test
  public void testSimple() {
    intention.get().doTest(PyPsiBundle.message("INTN.replace.plus.with.format.operator"), LanguageLevel.PYTHON26);
  }

  @Test
  public void testAugmentAssignment() {   //PY-5226
    intention.get().doTest(PyPsiBundle.message("INTN.replace.plus.with.format.operator"), LanguageLevel.PYTHON26);
  }

  @Test
  public void testNegative() {   //PY-6505
    intention.get().runWithLanguageLevel(LanguageLevel.PYTHON26, () -> intention.get().doNegativeTest(PyPsiBundle.message("INTN.replace.plus.with.format.operator")));
  }

  @Test
  public void testTwoStrings() {   //PY-6505
    intention.get().doTest(PyPsiBundle.message("INTN.replace.plus.with.format.operator"), LanguageLevel.PYTHON26);
  }

  @Test
  public void testUnknownType() {   //PY-7969
    intention.get().doNegativeTest(PyPsiBundle.message("INTN.replace.plus.with.format.operator"));
  }

  @Test
  public void testEmptyStrings() {   //PY-7968
    intention.get().doNegativeTest(PyPsiBundle.message("INTN.replace.plus.with.format.operator"));
  }

  @Test
  public void testUnicodeString() { //PY-7463
    intention.get().doTest(PyPsiBundle.message("INTN.replace.plus.with.format.operator"), LanguageLevel.PYTHON26);
  }

  @Test
  public void testUnicodeSecondString() { //PY-7463
    intention.get().doTest(PyPsiBundle.message("INTN.replace.plus.with.format.operator"), LanguageLevel.PYTHON26);
  }

  // PY-8366
  @Test
  public void testEscapingPy3() {
    intention.get().doTest(PyPsiBundle.message("INTN.replace.plus.with.str.format"), LanguageLevel.PYTHON34);
  }

  // PY-8588
  @Test
  public void testEscaping() {
    intention.get().doTest(PyPsiBundle.message("INTN.replace.plus.with.format.operator"), LanguageLevel.PYTHON26);
  }

  @Test
  public void testPy3() {   //PY-4706
    intention.get().doTest(PyPsiBundle.message("INTN.replace.plus.with.str.format"), LanguageLevel.PYTHON34);
  }

  @Test
  public void testPy3Unicode() {
    intention.get().doTest(PyPsiBundle.message("INTN.replace.plus.with.str.format"), LanguageLevel.PYTHON34);
  }

  @Test
  public void testEnclosingConcatenationWithIntermediateCall() {
    intention.get().doTest(PyPsiBundle.message("INTN.replace.plus.with.str.format"), LanguageLevel.getLatest());
  }
}
