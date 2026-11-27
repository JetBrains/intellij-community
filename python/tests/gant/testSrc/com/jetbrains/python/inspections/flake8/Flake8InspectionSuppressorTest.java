// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.inspections.flake8;

import com.intellij.codeInspection.LocalInspectionTool;
import com.intellij.grazie.spellcheck.GrazieSpellCheckingInspection;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PythonFileType;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.inspections.PyComparisonWithNoneInspection;
import com.jetbrains.python.inspections.unresolvedReference.PyUnresolvedReferencesInspection;
import com.jetbrains.python.inspections.unusedLocal.PyUnusedLocalVariableInspection;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Inspections
@Layers.Functional
public class Flake8InspectionSuppressorTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @Test
  public void testInlineComment() {
    doTestByText("def foo():\n" +
                 "    x = 1 # noqa",
                 PyUnusedLocalVariableInspection.class);
  }

  @Test
  public void testCaseInsensitiveness() {
    doTestByText("def foo():\n" +
                 "    x = 1 # NOQA",
                 PyUnusedLocalVariableInspection.class);
  }

  @Test
  public void testInlineCommentWithSuffix() {
    doTestByText("def foo():\n" +
                 "    x = 1 # noqa123   ",
                 PyUnusedLocalVariableInspection.class);
  }

  @Test
  public void testInlineCommentFollowedByPlainText() {
    doTestByText("def foo():\n" +
                 "    x = 1 # noqa # General purpose comment",
                 PyUnusedLocalVariableInspection.class);
  }

  @Test
  public void testSuppressingNonPythonSpecificInspections() {
    doTestByText("s = 'ipaddress' # noqa",
                 GrazieSpellCheckingInspection.class);
  }

  @Test
  public void testTopLevelCommentsIgnored() {
    doTestByText("""
                   # flake8: noqa
                   def foo():
                       <weak_warning descr="Local variable 'x' value is not used">x</weak_warning> = 1""",
                 PyUnusedLocalVariableInspection.class);
  }

  @Test
  public void testIncompleteInlineComment() {
    doTestByText("def foo():\n" +
                 "    <weak_warning descr=\"Local variable 'x' value is not used\">x</weak_warning> = 1 # noq",
                 PyUnusedLocalVariableInspection.class);
  }

  @Test
  public void testUnrelatedCommentContainingNoqa() {
    doTestByText("""
                   # noqa

                   def foo():
                       <weak_warning descr="Local variable 'x' value is not used">x</weak_warning> = 1
                   """,
                 PyUnusedLocalVariableInspection.class);
  }

  @Test
  public void testSingleErrorCode() {
    doTestByText("""
                   def func():
                       <weak_warning descr="Local variable 'x' value is not used">x</weak_warning> = unresolved  # noqa: F821
                   """,
                 PyUnusedLocalVariableInspection.class, PyUnresolvedReferencesInspection.class);
  }

  @Test
  public void testMultipleErrorCodes() {
    doTestByText("""
                   def func():
                       x = unresolved  # noqa: F821, F841
                   """,
                 PyUnusedLocalVariableInspection.class, PyUnresolvedReferencesInspection.class);
  }

  @Test
  public void testCommonErrorCodePrefix() {
    doTestByText("""
                   def func():
                       x = unresolved  # noqa: F8
                   """,
                 PyUnusedLocalVariableInspection.class, PyUnresolvedReferencesInspection.class);
  }

  @Test
  public void testUnrelatedErrorCode() {
    doTestByText("""
                   def func():
                       <weak_warning descr="Local variable 'x' value is not used">x</weak_warning> = <error descr="Unresolved reference 'unresolved'">unresolved</error>  # noqa: F631
                   """,
                 PyUnusedLocalVariableInspection.class, PyUnresolvedReferencesInspection.class);
  }

  @Test
  public void testUnusedImport() {
    py.get().getFixture().enableInspections(PyUnresolvedReferencesInspection.class);
    doTestByText("import sys  # noqa", PyUnusedLocalVariableInspection.class);
  }

  // PY-16067
  @Test
  public void testComparingWithNoneSuppressedByPycodestyleCode() {
    doTestByText("""
                   def func(p):
                       if p == None:  # noqa: E711
                           pass""",
                 PyComparisonWithNoneInspection.class);
  }

  private void doTestByText(@NotNull String text, @NotNull Class<? extends LocalInspectionTool>... inspections) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    for (Class<? extends LocalInspectionTool> inspection : inspections) {
      myFixture.enableInspections(inspection);
    }
    final PsiFile currentFile = myFixture.configureByText(PythonFileType.INSTANCE, text);
    myFixture.checkHighlighting();
    py.get().assertSdkRootsNotParsed(currentFile);
  }
}
