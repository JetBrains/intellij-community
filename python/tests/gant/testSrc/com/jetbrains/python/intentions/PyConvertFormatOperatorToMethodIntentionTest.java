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
@TestDataPath("$PROJECT_ROOT/community/python/testData/intentions/PyConvertFormatOperatorToMethodIntentionTest")
@Subsystems.CodeInsight
@Components.Intentions
@Layers.Functional
public class PyConvertFormatOperatorToMethodIntentionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture, LanguageLevel.PYTHON27);
  private final TestFixture<PyIntentionTestFixture> intention = pyIntentionFixture(moduleFixture);

  @Test
  public void testSimple() {
    intention.get().doTest(PyPsiBundle.message("INTN.replace.with.method"), LanguageLevel.PYTHON26);
  }

  @Test
  public void testMulti() {
    intention.get().doTest(PyPsiBundle.message("INTN.replace.with.method"), LanguageLevel.PYTHON26);
  }

  @Test
  public void testEscaped() {
    intention.get().doTest(PyPsiBundle.message("INTN.replace.with.method"), LanguageLevel.PYTHON26);
  }

  @Test
  public void testUnicode() {
    intention.get().doTest(PyPsiBundle.message("INTN.replace.with.method"), LanguageLevel.PYTHON26);
  }

  // PY-9176
  @Test
  public void testConcatenated() {
    intention.get().doTest(PyPsiBundle.message("INTN.replace.with.method"), LanguageLevel.PYTHON26);
  }
  
  // PY-20752
  @Test
  public void testTupleReference() {
    intention.get().doTest(PyPsiBundle.message("INTN.replace.with.method"), LanguageLevel.PYTHON26);
  }
  
  // PY-20798
  @Test
  public void testDictReference() {
    intention.get().doTest(PyPsiBundle.message("INTN.replace.with.method"), LanguageLevel.PYTHON26);    
  }

  // PY-20798
  @Test
  public void testDictCallReference() {
    intention.get().doTest(PyPsiBundle.message("INTN.replace.with.method"), LanguageLevel.PYTHON26);
  }
  
  // PY-20754
  @Test
  public void testBytes() {
    intention.get().doNegativeTest(PyPsiBundle.message("INTN.replace.with.method"));
  }

  // PY-20800
  @Test
  public void testRepr() {
    intention.get().doTest(PyPsiBundle.message("INTN.replace.with.method"), LanguageLevel.PYTHON26);
  }
  
  // PY-20803
  @Test
  public void testStarWidth() {
    intention.get().doNegativeTest(PyPsiBundle.message("INTN.replace.with.method"));
  }
  
  // PY-20803
  @Test
  public void testStarPrecision() {
    intention.get().doNegativeTest(PyPsiBundle.message("INTN.replace.with.method"));
  }

  // PY-20803
  @Test
  public void testStarWidthPrecision() {
    intention.get().doNegativeTest(PyPsiBundle.message("INTN.replace.with.method"));    
  }
  
  // PY-20876
  @Test
  public void testSet() {
    intention.get().doTest(PyPsiBundle.message("INTN.replace.with.method"), LanguageLevel.PYTHON26);
  }
  
  // PY-20917
  @Test
  public void testSetCall() {
    intention.get().doTest(PyPsiBundle.message("INTN.replace.with.method"), LanguageLevel.PYTHON26);    
  }

  // PY-20917
  @Test
  public void testCallWithNoneReturnType() {
    intention.get().doTest(PyPsiBundle.message("INTN.replace.with.method"), LanguageLevel.PYTHON26);
  }
  
  @Test
  public void testDictSubclass() {
    intention.get().doTest(PyPsiBundle.message("INTN.replace.with.method"), LanguageLevel.PYTHON26);    
  }
}
