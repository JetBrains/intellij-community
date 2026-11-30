// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixture.PythonCommonCodeInsightTestFixture;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.fixtures.PythonPlatformCodeInsightTestFixture;
import com.jetbrains.python.psi.LanguageLevel;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/completion")
@Subsystems.CodeCompletion
@Layers.Functional
public class PythonCompletionTest extends PythonCommonCompletionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture, LanguageLevel.PYTHON27);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @Override
  protected PythonCommonCodeInsightTestFixture getFixture() {
    return new PythonPlatformCodeInsightTestFixture(py.get());
  }
}
