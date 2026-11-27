// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.refactoring;

import com.intellij.codeInsight.codeFragment.CannotCreateCodeFragmentException;
import com.intellij.codeInsight.codeFragment.CodeFragment;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiElement;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.codeInsight.codeFragment.PyCodeFragmentUtil;
import com.jetbrains.python.codeInsight.controlflow.ScopeOwner;
import com.jetbrains.python.fixtures.PyMarkedTestFixture;
import com.jetbrains.python.psi.PyFile;
import org.junit.jupiter.api.Test;

import java.util.TreeSet;

import static com.jetbrains.python.fixtures.PyParameterInfoTestFixtures.pyMarkedFixture;
import static com.jetbrains.python.fixtures.PyTestFixture.getVirtualFileByName;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/codeInsight/codefragment")
@Subsystems.Refactoring
@Layers.Functional
public class PyCodeFragmentTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyMarkedTestFixture> marked =
    pyMarkedFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/codeInsight/codefragment/");

  static final private String BEGIN_MARKER = "<begin>";
  static final private String END_MARKER = "<end>";
  static final private String RESULT_MARKER = "<result>";

  private void doTest(Pair<String, String>... files2Create) throws Exception {
    CodeInsightTestFixture myFixture = marked.get().getFixture();
    final String testName = marked.get().getTestName(false).toLowerCase();
    final String fullPath = marked.get().getTestDataPath() + testName + ".test";

    final VirtualFile vFile = getVirtualFileByName(fullPath);
    String fileText = StringUtil.convertLineSeparators(VfsUtilCore.loadText(vFile), "\n");

    final int beginMarker = fileText.indexOf(BEGIN_MARKER);
    final int endMarker = fileText.indexOf(END_MARKER);
    final int resultMarker = fileText.indexOf(RESULT_MARKER);
    assertTrue(beginMarker != -1);
    assertTrue(endMarker != -1);
    assertTrue(resultMarker != -1);

    String content = fileText.substring(0, beginMarker) +
                     fileText.substring(beginMarker + BEGIN_MARKER.length(), endMarker) +
                     fileText.substring(endMarker + END_MARKER.length(), resultMarker);

    final String result = fileText.substring(resultMarker + RESULT_MARKER.length());

    // Create additional files
    for (Pair<String, String> pair : files2Create) {
      myFixture.addFileToProject(pair.first, pair.second);
    }

    final PyFile file = (PyFile)myFixture.addFileToProject(testName + ".py", content);
    check(file, beginMarker, endMarker, result);
  }

  private void check(final PyFile pyFile, final int beginMarker, final int endMarker, final String result) {
    ReadAction.runBlocking(() -> {
      final PsiElement startElement = pyFile.findElementAt(beginMarker);
      final PsiElement endElement = pyFile.findElementAt(endMarker - BEGIN_MARKER.length());
      PsiElement context = PsiTreeUtil.findCommonParent(startElement, endElement);
      if (!(context instanceof ScopeOwner)) {
        context = PsiTreeUtil.getParentOfType(context, ScopeOwner.class);
      }
      final StringBuilder buffer = new StringBuilder();
      try {
        final CodeFragment fragment = PyCodeFragmentUtil.createCodeFragment((ScopeOwner)context, startElement, endElement, null);
        if (fragment.isReturnInstructionInside()) {
          buffer.append("Return instruction inside found").append("\n");
        }
        buffer.append("In:\n");
        for (String inputVariable : new TreeSet<>(fragment.getInputVariables())) {
          buffer.append(inputVariable).append('\n');
        }
        buffer.append("Out:\n");
        for (String outputVariable : new TreeSet<>(fragment.getOutputVariables())) {
          buffer.append(outputVariable).append('\n');
        }
      }
      catch (CannotCreateCodeFragmentException e) {
        assertEquals(result.trim(), e.getMessage());
        return;
      }
      assertEquals(result.trim(), buffer.toString().trim());
    });
  }

  @Test
  public void testImportBefore() throws Exception {
    doTest(Pair.create("foo.py", ""));
  }

  @Test
  public void testImportBeforeUseInside() throws Exception {
    doTest(Pair.create("foo.py", ""));
  }

  @Test
  public void testImportInsideUseAfter() throws Exception {
    doTest(Pair.create("foo.py", ""));
  }

  @Test
  public void testImportAfter() throws Exception {
    doTest(Pair.create("foo.py", ""));
  }

  @Test
  public void testSimple() throws Exception {
    doTest();
  }

  @Test
  public void testWhile() throws Exception {
    doTest();
  }

  @Test
  public void testEmpty() throws Exception {
    doTest();
  }

  @Test
  public void testOut() throws Exception {
    doTest();
  }

  @Test
  public void testExpression() throws Exception {
    doTest();
  }

  @Test
  public void testParameters() throws Exception {
    doTest();
  }

  @Test
  public void testVariables() throws Exception {
    doTest();
  }

  @Test
  public void testVariablesEmptyOut() throws Exception {
    doTest();
  }

  @Test
  public void testVariablesEmptyIn() throws Exception {
    doTest();
  }

  @Test
  public void testExpression2() throws Exception {
    doTest();
  }

  @Test
  public void testAugAssignment() throws Exception {
    doTest();
  }

  @Test
  public void testClass() throws Exception {
    doTest();
  }

  @Test
  public void testForIfReturn() throws Exception {
    doTest();
  }

  @Test
  public void testRaise2102() throws Exception {
    doTest();
  }

}
