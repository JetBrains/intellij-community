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

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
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
 * Checks auto-unindenting of 'else' and friends.
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Editing
@Layers.Functional
public class PyAutoUnindentTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @Test
  public void testSingleElse() {
    doTypingTest();
  }

  @Test
  public void testNestedElse() {
    doTypingTest();
  }

  @Test
  public void testMisplacedElse() {
    doTypingTest();
  }

  @Test
  public void testSimpleElif() {
    doTypingTest();
  }

  @Test
  public void testInnerElif() {
    doTypingTest();
  }

  @Test
  public void testSimpleExcept() {
    doTypingTest();
  }

  @Test
  public void testSimpleFinally() {
    doTypingTest();
  }

  @Test
  public void testNestedFinally() {
    doTypingTest();
  }

  /* does not complete keywords
  public void testNestedFinallyCompleted() throws Exception{
    doCompletionTest();
  }
  */



  private void doTypingTest() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String testName = "editing/" + py.get().getTestName(true);
    myFixture.configureByFile(testName + ".py");
    myFixture.type(':');
    myFixture.checkResultByFile(testName + ".after.py");
  }
}
