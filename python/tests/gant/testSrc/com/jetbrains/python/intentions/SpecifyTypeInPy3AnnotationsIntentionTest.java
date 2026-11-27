// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.intentions;

import com.intellij.idea.TestFor;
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

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/intentions/SpecifyTypeInPy3AnnotationsIntentionTest")
@Subsystems.CodeInsight
@Components.Intentions
@Layers.Functional
public class SpecifyTypeInPy3AnnotationsIntentionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyIntentionTestFixture> intention = pyIntentionFixture(moduleFixture);

  @Test
  public void testCaretOnDefinition() {
    doTestReturnType();
  }

  @Test
  public void testCaretOnInvocation() {
    doTestReturnType();
  }

  @Test
  public void testCaretOnImportedInvocation() {
    intention.get().doIntentionTest(PyPsiBundle.message("INTN.specify.return.type.in.annotation"), intention.get().getTestName(true) + ".py", "foo_decl.py");
    intention.get().getFixture().checkResultByFile("foo_decl.py", "foo_decl_after.py", false);
  }

  @Test
  public void testCaretOnParamUsage() {
    doTestParam();
  }

  // PY-55548
  @Test
  public void testUnwrapsTypesInAsyncFunctions() {
    doTestReturnType();
  }

  // PY-55548
  @Test
  public void testAddsImportsWhenNeeded() {
    doTestReturnType();
  }

  @TestFor(issues = "PY-94135")
  @Test
  public void testAddsImportForNoReturn() {
    doTestReturnType();
  }

  // PY-31369
  @Test
  public void testAnnotatedParameterNoIntention() {
    intention.get().doNegativeTest(PyPsiBundle.message("INTN.specify.type.in.annotation"));
  }

  // PY-31369
  @Test
  public void testAnnotatedReturnTypeNoIntention() {
    intention.get().doNegativeTest(PyPsiBundle.message("INTN.specify.return.type.in.annotation"));
  }

  // PY-31369
  @Test
  public void testTypeCommentedParameterNoIntention() {
    intention.get().doNegativeTest(PyPsiBundle.message("INTN.specify.type.in.annotation"));
  }

  // PY-31369
  @Test
  public void testTypeCommentedReturnTypeNoIntention() {
    intention.get().doNegativeTest(PyPsiBundle.message("INTN.specify.return.type.in.annotation"));
  }

  private void doTestReturnType() {
    intention.get().doIntentionTest(PyPsiBundle.message("INTN.specify.return.type.in.annotation"));
  }

  private void doTestParam() {
    intention.get().doIntentionTest(PyPsiBundle.message("INTN.specify.type.in.annotation"));
  }
}
