// Copyright 2000-2017 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.refactoring;

import com.intellij.codeInsight.unwrap.UnwrapHandler;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.codeInsight.PyCodeInsightBundle;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * User : ktisha
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Refactoring
@Layers.Functional
public class PyUnwrapperTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture, LanguageLevel.PYTHON27);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @Test
  public void testIfUnwrap() {doTest();}
  @Test
  public void testIfUnwrapEmpty() {doNegativeTest();}
  @Test
  public void testIfUnwrapMultipleStatements() {doTest();}
  @Test
  public void testWhileUnwrap() {doTest();}
  @Test
  public void testWhileUnwrapEmpty() {doNegativeTest();}
  @Test
  public void testWhileUnwrapMultipleStatements() {doTest();}
  @Test
  public void testWhileElseUnwrap() {doTest();}

  @Test
  public void testIfWithElseUnwrap() {doTest();}
  @Test
  public void testIfInWhileUnwrap() {doTest();}
  @Test
  public void testWhileInIfUnwrap() {doTest();}
  @Test
  public void testIfInIfUnwrap() {doTest();}
  @Test
  public void testWhileInWhileUnwrap() {doTest();}

  @Test
  public void testElseInIfUnwrap() {doTest(1);}
  @Test
  public void testElseInIfDelete() {doTest();}
  @Test
  public void testInnerElseUnwrap() {doTest(1);}

  @Test
  public void testElIfUnwrap() {doTest();}
  @Test
  public void testElIfDelete() {doTest(1);}

  @Test
  public void testTryUnwrap() {doTest();}
  @Test
  public void testTryFinallyUnwrap() {doTest();}
  @Test
  public void testTryElseFinallyUnwrap() {doTest();}

  @Test
  public void testForUnwrap() {doTest();}
  @Test
  public void testForElseUnwrap() {doTest();}

  @Test
  public void testWithUnwrap() {doTest(LanguageLevel.PYTHON34);}

  @Test
  public void testEndOfStatementUnwrap() {doTest();}
  @Test
  public void testEndOfStatementNextLineUnwrap() {doNegativeTest();}

  @Test
  public void testIfInElifBranchUnwrap() {doNegativeTest(PyCodeInsightBundle.message("unwrap.if"));}

  @Test
  public void testWhitespaceAtCaretUnwrap() {doTest();}
  @Test
  public void testEmptyLineAtCaretUnwrap() {doTest();}

  private void doTest() {
    doTest(0);
  }

  private void doTest(LanguageLevel languageLevel) {
    py.get().runWithLanguageLevel(languageLevel, this::doTest);
  }

  private void doTest(final int option) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    String before = "refactoring/unwrap/" + py.get().getTestName(true) + "_before.py";
    String after = "refactoring/unwrap/" + py.get().getTestName(true) + "_after.py";
    myFixture.configureByFile(before);
    UnwrapHandler h = new UnwrapHandler() {
      @Override
      protected void selectOption(List<? extends MyUnwrapAction> options, Editor editor, PsiFile file) {
        assertTrue(!options.isEmpty(), "No available options to unwrap");
        options.get(option).perform();
      }
    };
    EdtTestUtil.runInEdtAndWait(() -> h.invoke(myFixture.getProject(), myFixture.getEditor(), myFixture.getFile()));

    myFixture.checkResultByFile(after, true);
   }

  private void doNegativeTest() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    String before = "refactoring/unwrap/" + py.get().getTestName(true) + "_before.py";
    myFixture.configureByFile(before);
    UnwrapHandler h = new UnwrapHandler() {
      @Override
      protected void selectOption(List<? extends MyUnwrapAction> options, Editor editor, PsiFile file) {
        assertThat(options).isEmpty();
      }
    };
    EdtTestUtil.runInEdtAndWait(() -> h.invoke(myFixture.getProject(), myFixture.getEditor(), myFixture.getFile()));
  }

  private void doNegativeTest(final String optionName) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    String before = "refactoring/unwrap/" + py.get().getTestName(true) + "_before.py";
    myFixture.configureByFile(before);
    UnwrapHandler h = new UnwrapHandler() {
      @Override
      protected void selectOption(List<? extends MyUnwrapAction> options, Editor editor, PsiFile file) {
        for (AnAction option : options) {
          assertFalse(option.toString().contains(optionName), "\"" + optionName  + "\" is available to unwrap ");
        }
      }
    };
    EdtTestUtil.runInEdtAndWait(() -> h.invoke(myFixture.getProject(), myFixture.getEditor(), myFixture.getFile()));
  }

}
