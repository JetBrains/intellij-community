// Copyright 2000-2017 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.refactoring;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.refactoring.util.CommonRefactoringUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PyPsiBundle;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyIntroduceTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.refactoring.introduce.parameter.PyIntroduceParameterHandler;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyIntroduceTestFixtures.pyIntroduceFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/refactoring/introduceParameter")
@Subsystems.Refactoring
@Layers.Functional
public class PyIntroduceParameterTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyIntroduceTestFixture> introduce =
    pyIntroduceFixture(moduleFixture, () -> new PyIntroduceParameterHandler(), PythonTestUtil.getTestDataPath() + "/refactoring/introduceParameter");

  @Test
  public void testSimple() {
    introduce.get().doTest();
  }

  @Test
  public void testReferencedParameter() {
    doTestCannotPerform(PyPsiBundle.message("refactoring.introduce.selection.error"));
  }

  @Test
  public void testParameter() {
    introduce.get().doTest();
  }

  @Test
  public void testKwParameter() {
    introduce.get().doTest();
  }

  @Test
  public void testLastStatement() {
    introduce.get().doTest();
  }

  @Test
  public void testLocalVariable() {
    doTestCannotPerform(PyPsiBundle.message("refactoring.introduce.selection.error"));
  }

  @Test
  public void testLocalVariable1() {
    doTestCannotPerform(PyPsiBundle.message("refactoring.introduce.selection.error"));
  }

  @Test
  public void testLocalVariableParam() {
    doTestCannotPerform(PyPsiBundle.message("refactoring.introduce.selection.error"));
  }

  @Test
  public void testNonLocal() {
    doTestCannotPerform(PyPsiBundle.message("refactoring.introduce.selection.error"), LanguageLevel.PYTHON34);
  }

  @Test
  public void testGlobal() {
    doTestCannotPerform(PyPsiBundle.message("refactoring.introduce.selection.error"));
  }

  @Test
  public void testFunctionDef() {
    doTestCannotPerform(PyPsiBundle.message("refactoring.introduce.selection.error"));
  }

  private void doTestCannotPerform(String expected) {
    try {
      introduce.get().doTest();
    }
    catch (CommonRefactoringUtil.RefactoringErrorHintException e) {
      assertEquals(expected, e.getMessage());
    }
  }

  private void doTestCannotPerform(String expected, LanguageLevel languageLevel) {
    introduce.get().runWithLanguageLevel(languageLevel, () -> doTestCannotPerform(expected));
  }
}
