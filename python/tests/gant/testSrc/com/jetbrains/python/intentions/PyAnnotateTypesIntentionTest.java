// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.intentions;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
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
import static org.assertj.core.api.Assertions.assertThat;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/intentions/PyAnnotateTypesIntentionTest")
@Subsystems.CodeInsight
@Components.Intentions
@Layers.Functional
public class PyAnnotateTypesIntentionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyIntentionTestFixture> intention = pyIntentionFixture(moduleFixture);

  @Test
  public void testCaretOnDefinition() {
    doTest();
  }

  @Test
  public void testCaretOnInvocation() {
    doTest();
  }

  @Test
  public void testCaretOnImportedInvocation() {
    intention.get().doIntentionTest(PyPsiBundle.message("INTN.NAME.add.type.hints.for.function"), intention.get().getTestName(true) + ".py", "foo_decl.py");
    intention.get().getFixture().checkResultByFile("foo_decl.py", "foo_decl_after.py", false);
  }

  @Test
  public void testTypeComment() {
    intention.get().doTest(PyPsiBundle.message("INTN.NAME.add.type.hints.for.function"), LanguageLevel.PYTHON27);
  }

  @Test
  public void testLibraryDefinition() {
    CodeInsightTestFixture myFixture = intention.get().getFixture();
    final String testDir = intention.get().getTestName(false);
    myFixture.copyDirectoryToProject(testDir, "");
    intention.get().runWithAdditionalClassEntryInSdkRoots(testDir + "/lib", () -> {
      myFixture.configureByFile(testDir + "/main.py");
      assertThat(myFixture.filterAvailableIntentions(PyPsiBundle.message("INTN.NAME.add.type.hints.for.function"))).isEmpty();
    });
  }

  // PY-30713
  @Test
  public void testResolveAmbiguity() {
    doNegativeTest();
  }

  // PY-30825
  @Test
  public void testMethodAfterConstructorCall() {
    intention.get().doTest(PyPsiBundle.message("INTN.add.type.hints.for.function", "method"), LanguageLevel.PYTHON27);
  }

  // PY-31369
  @Test
  public void testFunctionParameterTypeAnnotationsNotChanged() {
    doTest();
  }

  // PY-31369
  @Test
  public void testFunctionReturnValueAndFirstParameterTypeAnnotationsNotChanged() {
    doTest();
  }

  // PY-31369
  @Test
  public void testFunctionReturnValueAndSecondParameterTypeAnnotationsNotChanged() {
    doTest();
  }

  // PY-31369
  @Test
  public void testFunctionReturnValueTypeAnnotationNotChanged() {
    doTest();
  }

  // PY-31369
  @Test
  public void testFunctionReturnValueComplexTypeAnnotationNotChanged() {
    doTest();
  }

  // PY-31369
  @Test
  public void testFunctionAllTypeAnnotationsNoIntention() {
    doNegativeTest();
  }

  // PY-31369
  @Test
  public void testFunctionHasTypeCommentNoIntention() {
    doNegativeTest();
  }

  // PY-31369
  @Test
  public void testFunctionHasSameLineTypeCommentNoIntention() {
    doNegativeTest();
  }

  // PY-31369
  @Test
  public void testFunctionSameLineNotTypeCommentNotBreakNextTypeComment() {
    doNegativeTest();
  }

  // PY-31369
  @Test
  public void testFunctionSplitTypeCommentNoIntention() {
    doNegativeTest();
  }

  private void doNegativeTest() {
    intention.get().doNegativeTest(PyPsiBundle.message("INTN.NAME.add.type.hints.for.function"));
  }

  // PY-41976
  @Test
  public void testFunctionKeywordContainerParameter() {
    doTest();
  }

  // PY-41976
  @Test
  public void testFunctionPositionalAndKeywordContainerParameter() {
    doTest();
  }

  private void doTest() {
    intention.get().doIntentionTest(PyPsiBundle.message("INTN.NAME.add.type.hints.for.function"));
  }
}
