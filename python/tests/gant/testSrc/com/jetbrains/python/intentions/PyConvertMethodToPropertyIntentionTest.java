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
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyIntentionTestFixtures.pyIntentionFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

/**
 * User : ktisha
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/intentions/PyConvertMethodToPropertyIntentionTest")
@Subsystems.CodeInsight
@Components.Intentions
@Layers.Functional
public class PyConvertMethodToPropertyIntentionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyIntentionTestFixture> intention = pyIntentionFixture(moduleFixture);

  @Test
  public void testParamList() {
    intention.get().doNegativeTest(PyPsiBundle.message("INTN.convert.method.to.property"));
  }

  @Test
  public void testSimple() {
    intention.get().doIntentionTest(PyPsiBundle.message("INTN.convert.method.to.property"));
  }

  @Test
  public void testProperty() {
    intention.get().doNegativeTest(PyPsiBundle.message("INTN.convert.method.to.property"));
  }

  @Test
  public void testEmptyReturn() {
    intention.get().doNegativeTest(PyPsiBundle.message("INTN.convert.method.to.property"));
  }

  @Test
  public void testYield() {
    intention.get().doIntentionTest(PyPsiBundle.message("INTN.convert.method.to.property"));
  }

  @Test
  public void testNoReturn() {
    intention.get().doNegativeTest(PyPsiBundle.message("INTN.convert.method.to.property"));
  }

}
