// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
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
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyPostfixTemplateTestFixtures.pyPostfixTemplateFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/postfix/itere")
@Subsystems.CodeCompletion
@Components.Postfix
@Layers.Functional
public class PyIterEnumeratePostfixTemplateTest{
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyPostfixTemplateTestFixture> postfix = pyPostfixTemplateFixture(moduleFixture, "itere/");

  @Test
  public void testTopLevel() {
    postfix.get().doTest();
  }

  @Test
  public void testFunction() {
    postfix.get().doTest();
  }

  @Test
  public void testComplexExpression() {
    postfix.get().doTest();
  }
}
