// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.refactoring;

import com.google.common.collect.Lists;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.ex.ActionUtil;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiNamedElement;
import com.intellij.refactoring.actions.InvertBooleanAction;
import com.intellij.refactoring.invertBoolean.InvertBooleanProcessor;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ArrayUtilRt;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * User : ktisha
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Refactoring
@Layers.Functional
public class PyInvertBooleanTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @Test
  public void testSimple() { doTest(); }

  @Test
  public void testNegate() { doTest(); }

  @Test
  public void testParameter() { doTest(); }

  @Test
  public void testImport() { doTest(Lists.newArrayList("refactoring/invertBoolean/my_file.py")); }

  private void doTest() {
    doTest(new ArrayList<>());
  }

  private void doTest(List<String> files) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    files.add(0, "refactoring/invertBoolean/" + py.get().getTestName(true) + ".before.py");
    myFixture.configureByFiles(ArrayUtilRt.toStringArray(files));
    EdtTestUtil.runInEdtAndWait(() -> {
      final PsiElement element = myFixture.getElementAtCaret();
      assertTrue(element instanceof PsiNamedElement);

      final InvertBooleanAction action = new InvertBooleanAction();
      final AnActionEvent event = TestActionEvent.createTestEvent(action);
      ActionUtil.updateAction(action, event);
      assertTrue(event.getPresentation().isEnabledAndVisible());

      final PsiNamedElement target = (PsiNamedElement)element;
      final String name = target.getName();
      assertNotNull(name);
      new InvertBooleanProcessor(target, "not" + StringUtil.toTitleCase(name)).run();
    });
    myFixture.checkResultByFile("refactoring/invertBoolean/" + py.get().getTestName(true) + ".after.py");
  }
}
