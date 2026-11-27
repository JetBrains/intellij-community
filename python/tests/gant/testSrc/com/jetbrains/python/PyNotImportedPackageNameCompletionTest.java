// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/completion/notImportedPackageName")
@Subsystems.CodeCompletion
@Layers.Functional
public class PyNotImportedPackageNameCompletionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py =
    pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/completion/notImportedPackageName/");

  @Test
  public void testPackageNameBasicCompletion() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String testName = py.get().getTestName(false);
    myFixture.copyDirectoryToProject(testName, "");
    myFixture.configureByFile("main.py");
    myFixture.completeBasic();
    myFixture.checkResultByFile(testName + "/main.after.py");
  }

  @Test
  public void testPackageNameNotSuggestedForAssignmentTarget() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String testName = py.get().getTestName(false);
    myFixture.copyDirectoryToProject(testName, "");
    myFixture.configureByFile("main.py");
    myFixture.completeBasic();
    assertThat(myFixture.getLookupElementStrings()).doesNotContain("foobar");
  }
}
