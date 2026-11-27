// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.codeInsight.generation.surroundWith.SurroundWithHandler;
import com.intellij.lang.folding.CustomFoldingSurroundDescriptor;
import com.intellij.lang.surroundWith.Surrounder;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.refactoring.surround.surrounders.statements.PyWithIfSurrounder;
import com.jetbrains.python.refactoring.surround.surrounders.statements.PyWithTryExceptSurrounder;
import com.jetbrains.python.refactoring.surround.surrounders.statements.PyWithWhileSurrounder;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Refactoring
@Layers.Functional
public class PySurroundWithTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @Test
  public void testSurroundWithIf() {
    doTest(new PyWithIfSurrounder());
  }

  @Test
  public void testSurroundWithWhile() {
    doTest(new PyWithWhileSurrounder());
  }

  @Test
  public void testSurroundWithTryExcept() {
    doTest(new PyWithTryExceptSurrounder());
  }

  // PY-11357
  @Test
  public void testCustomFoldingRegionFirstMethod() {
    doTestSurroundWithCustomFoldingRegion();
  }

  // PY-11357
  @Test
  public void testCustomFoldingRegionLastMethod() {
    doTestSurroundWithCustomFoldingRegion();
  }

  // PY-14261
  @Test
  public void testCustomFoldingRegionPreservesIndentation() {
    doTestSurroundWithCustomFoldingRegion();
  }

  @Test
  public void testCustomFoldingRegionSingleCharacter() {
    doTestSurroundWithCustomFoldingRegion();
  }

  @Test
  public void testCustomFoldingRegionSingleStatementInFile() {
    doTestSurroundWithCustomFoldingRegion();
  }

  @Test
  public void testCustomFoldingRegionIllegalSelection() {
    doTestSurroundWithCustomFoldingRegion();
  }

  @Test
  public void testCustomFoldingRegionSeveralMethods() {
    doTestSurroundWithCustomFoldingRegion();
  }

  private void doTestSurroundWithCustomFoldingRegion() {
    final Surrounder surrounder = ContainerUtil.find(CustomFoldingSurroundDescriptor.getAllSurrounders(),
                                                     surrounder1 -> surrounder1.getTemplateDescription().contains("<editor-fold"));
    assertNotNull(surrounder);
    doTest(surrounder);
  }

  @Test
  public void testSurroundCommentAtStart() {
    doTest(new PyWithIfSurrounder());
  }

  @Test
  public void testSurroundCommentAtEnd() {
    doTest(new PyWithIfSurrounder());
  }

  @Test
  public void testSurroundNewline() {
    doTest(new PyWithIfSurrounder());
  }

  private void doTest(final Surrounder surrounder) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    String baseName = "/surround/" + py.get().getTestName(false);
    myFixture.configureByFile(baseName + ".py");
    EdtTestUtil.runInEdtAndWait(() -> SurroundWithHandler.invoke(myFixture.getProject(), myFixture.getEditor(), myFixture.getFile(), surrounder));
    myFixture.checkResultByFile(baseName + "_after.py", true);
  }
}
