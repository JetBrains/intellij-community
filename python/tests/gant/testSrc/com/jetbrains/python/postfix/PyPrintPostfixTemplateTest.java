// Copyright 2000-2017 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.postfix;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Components;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyPostfixTemplateTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyPostfixTemplateTestFixtures.pyPostfixTemplateFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/postfix/print")
@Subsystems.CodeCompletion
@Components.Postfix
@Layers.Functional
public class PyPrintPostfixTemplateTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyPostfixTemplateTestFixture> postfix = pyPostfixTemplateFixture(moduleFixture, "print/");

  @Test
  public void testNumber2() {
    postfix.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> postfix.get().doTest());
  }

  @Test
  public void testNumber3() {
    postfix.get().runWithLanguageLevel(LanguageLevel.PYTHON35, () -> postfix.get().doTest());
  }

  @Test
  public void testTuple() {
    postfix.get().runWithLanguageLevel(LanguageLevel.PYTHON35, () -> postfix.get().doTest());
  }
}
