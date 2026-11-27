/*
 * Copyright 2000-2015 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.jetbrains.python.refactoring;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiReference;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.IncorrectOperationException;
import com.jetbrains.python.PyTokenTypes;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.impl.PyPsiUtils;
import com.jetbrains.python.refactoring.move.PyMoveSymbolDelegate;
import com.jetbrains.python.refactoring.move.makeFunctionTopLevel.PyMakeLocalFunctionTopLevelProcessor;
import com.jetbrains.python.refactoring.move.makeFunctionTopLevel.PyMakeMethodTopLevelProcessor;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static com.jetbrains.python.fixtures.PyTestFixture.getVirtualFileByName;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * @author Mikhail Golubev
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/refactoring/makeFunctionTopLevel")
@Subsystems.Refactoring
@Layers.Functional
public class PyMakeFunctionTopLevelTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py =
    pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/refactoring/makeFunctionTopLevel/");

  public void doTest(@Nullable String errorMessage) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile(py.get().getTestName(true) + ".py");
    runRefactoring(null, errorMessage);
    if (errorMessage == null) {
      myFixture.checkResultByFile(py.get().getTestName(true) + ".after.py");
    }
  }

  private void doTestSuccess() {
    doTest(null);
  }

  private void doTestFailure(@NotNull String message) {
    doTest(message);
  }

  private void runRefactoring(@Nullable String destination, @Nullable String errorMessage) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final PyFunction function = ReadAction.computeBlocking(() -> assertInstanceOf(PyFunction.class, myFixture.getElementAtCaret()));
    if (destination == null) {
      destination = ReadAction.computeBlocking(() -> PyPsiUtils.getContainingFilePath(function));
    }
    else {
      final VirtualFile srcRoot = ModuleRootManager.getInstance(myFixture.getModule()).getSourceRoots()[0];
      destination = FileUtil.join(srcRoot.getPath(), destination);
    }
    assertNotNull(destination);
    final String finalDestination = destination;
    EdtTestUtil.runInEdtAndWait(() -> {
      try {
        if (function.getContainingClass() != null) {
          new PyMakeMethodTopLevelProcessor(function, finalDestination).run();
        }
        else {
          new PyMakeLocalFunctionTopLevelProcessor(function, finalDestination).run();
        }
      }
      catch (IncorrectOperationException e) {
        if (errorMessage == null) {
          fail("Refactoring failed unexpectedly with message: " + e.getMessage());
        }
        assertEquals(errorMessage, e.getMessage());
      }
    });
  }


  private void doMultiFileTest(@Nullable String destination, @Nullable String errorMessage) throws IOException {
    doMultifileTest("main.py", destination, errorMessage);
  }

  private boolean isActionEnabled() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final int offset = myFixture.getCaretOffset();
    PsiElement element = myFixture.getFile().findElementAt(offset);

    // Duplicates the logic of MoveHandler#invoke(), since it doesn't allow to check
    // whether MoveHandlerDelegate#tryMove() returns true or false without actually
    // invoking it.
    while (element != null) {
      if (PyMoveSymbolDelegate.isMovableLocalFunctionOrMethod(element)) {
        return true;
      }
      final TextRange range = element.getTextRange();
      if (range != null) {
        final int relative = offset - range.getStartOffset();
        final PsiReference reference = element.findReferenceAt(relative);
        if (reference != null) {
          final PsiElement refElement = reference.resolve();
          if (refElement != null && PyMoveSymbolDelegate.isMovableLocalFunctionOrMethod(myFixture.getElementAtCaret())) {
            return true;
          }
        }
      }
      element = element.getParent();
    }
    return false;
  }

  private void doMultifileTest(@NotNull String pathToOriginFunction, @Nullable String destination, @Nullable String errorMessage) throws IOException {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String rootBeforePath = py.get().getTestName(true) + "/before";
    final String rootAfterPath = py.get().getTestName(true) + "/after";
    final VirtualFile copiedDirectory = myFixture.copyDirectoryToProject(rootBeforePath, "");
    myFixture.configureByFile(pathToOriginFunction);
    runRefactoring(destination, errorMessage);
    if (errorMessage == null) {
      final VirtualFile expectedDirectory = getVirtualFileByName(py.get().getTestDataPath() + rootAfterPath);
      EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.assertDirectoriesEqual(expectedDirectory, copiedDirectory));
    }
  }

  //PY-44858
  @Test
  public void testRefactoringNotCreateInitInAnotherDir() throws IOException {
    String pathToOriginFunction = "mypkg/a/main.py";
    String destination = "mypkg/b/other.py";
    doMultifileTest(pathToOriginFunction, destination, null);
  }

  //PY-44858
  @Test
  public void testRefactoringNotCreateInitInSameDir() throws IOException {
    String pathToOriginFunction = "mypkg/a/main.py";
    String destination = "mypkg/a/other.py";
    doMultifileTest(pathToOriginFunction, destination, null);
  }

  //PY-44858
  @Test
  public void testRefactoringNotCreateInitInParentDir() throws IOException {
    String pathToOriginFunction = "mypkg/a/b/main.py";
    String destination = "mypkg/a/other.py";
    doMultifileTest(pathToOriginFunction, destination, null);
  }

  //PY-44858
  @Test
  public void testRefactoringNotCreateInitInChildDir() throws IOException {
    String pathToOriginFunction = "mypkg/a/main.py";
    String destination = "mypkg/a/b/other.py";
    doMultifileTest(pathToOriginFunction, destination, null);
  }

  // PY-6637
  @Test
  public void testLocalFunctionSimple() {
    doTestSuccess();
  }

  // PY-6637
  @Test
  public void testRefactoringAvailability() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile(py.get().getTestName(true) + ".py");

    final PsiFile file = myFixture.getFile();
    EdtTestUtil.runInEdtAndWait(() -> {
      py.get().moveByText("func");
      assertFalse(isActionEnabled());
      py.get().moveByText("local");
      assertTrue(isActionEnabled());

      // move to "def" keyword
      myFixture.getEditor().getCaretModel().moveCaretRelatively(-3, 0, false, false, false);
      final PsiElement tokenAtCaret = file.findElementAt(myFixture.getCaretOffset());
      assertNotNull(tokenAtCaret);
      assertEquals(PyTokenTypes.DEF_KEYWORD, tokenAtCaret.getNode().getElementType());
      assertTrue(isActionEnabled());

      py.get().moveByText("method");
      assertTrue(isActionEnabled());

      py.get().moveByText("static_method");
      assertFalse(isActionEnabled());
      py.get().moveByText("class_method");
      assertFalse(isActionEnabled());

      // Overridden method
      py.get().moveByText("overridden_method");
      assertFalse(isActionEnabled());

      // Overriding method
      py.get().moveByText("upper");
      assertFalse(isActionEnabled());

      py.get().moveByText("property");
      assertFalse(isActionEnabled());
      py.get().moveByText("__magic__");
      assertFalse(isActionEnabled());
    });
  }

  // PY-6637
  @Test
  public void testLocalFunctionNonlocalReferenceToOuterScope() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON34,
                         () -> doTestFailure(PyRefactoringBundle.message("refactoring.make.function.top.level.error.nonlocal.writes")));
  }

  // PY-6637
  @Test
  public void testLocalFunctionNonlocalReferencesInInnerFunction() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON34, this::doTestSuccess);
  }

  // PY-6637
  @Test
  public void testLocalFunctionReferenceToSelf() {
    doTestFailure(PyRefactoringBundle.message("refactoring.make.function.top.level.error.self.reads"));
  }

  @Test
  public void testMethodNonlocalReferenceToOuterScope() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON34,
                         () -> doTestFailure(PyRefactoringBundle.message("refactoring.make.function.top.level.error.nonlocal.writes")));
  }

  @Test
  public void testMethodOuterScopeReads() {
    doTestFailure(PyRefactoringBundle.message("refactoring.make.function.top.level.error.outer.scope.reads"));
  }

  @Test
  public void testMethodOtherMethodCalls() {
    doTestFailure(PyRefactoringBundle.message("refactoring.make.function.top.level.error.method.calls"));
  }

  @Test
  public void testMethodAttributeWrites() {
    doTestFailure(PyRefactoringBundle.message("refactoring.make.function.top.level.error.attribute.writes"));
  }

  @Test
  public void testMethodReadPrivateAttributes() {
    doTestFailure(PyRefactoringBundle.message("refactoring.make.function.top.level.error.private.attributes"));
  }

  @Test
  public void testMethodSelfUsedAsOperand() {
    doTestFailure(PyRefactoringBundle.message("refactoring.make.function.top.level.error.special.usage.of.self"));
  }

  @Test
  public void testMethodOverriddenSelf() {
    doTestFailure(PyRefactoringBundle.message("refactoring.make.function.top.level.error.special.usage.of.self"));
  }

  @Test
  public void testMethodSingleAttributeRead() {
    doTestSuccess();
  }

  @Test
  public void testMethodMultipleAttributesReadReferenceQualifier() {
    doTestSuccess();
  }

  @Test
  public void testMethodMultipleAttributesConstructorQualifier() {
    doTestSuccess();
  }

  @Test
  public void testMethodImportUpdates() throws IOException {
    doMultiFileTest(null, null);
  }

  @Test
  public void testMethodMoveToOtherFile() throws IOException {
    doMultiFileTest("util.py", null);
  }

  @Test
  public void testLocalFunctionMoveToOtherFile() throws IOException {
    doMultiFileTest("util.py", null);
  }

  @Test
  public void testMethodCalledViaClass() {
    doTestSuccess();
  }

  @Test
  public void testMethodUniqueNameOfExtractedQualifier() {
    doTestSuccess();
  }

  @Test
  public void testMethodUniqueParamNames() {
    doTestSuccess();
  }

  @Test
  public void testRecursiveMethod() {
    doTestSuccess();
  }

  @Test
  public void testRecursiveLocalFunction() {
    doTestSuccess();
  }

  @Test
  public void testMethodNoNewParams() {
    doTestSuccess();
  }

  @Test
  public void testMethodNotImportableDestinationFile() throws IOException {
    doMultiFileTest("not-importable.py", PyRefactoringBundle.message("refactoring.move.error.cannot.use.module.name", "not-importable.py"));
  }

  @Test
  public void testLocalFunctionNameCollision() {
    doTestFailure(PyRefactoringBundle.message("refactoring.move.error.destination.file.contains.function", "nested"));
  }

  @Test
  public void testMethodInsertionPositionSameFileClassAndUsageNotTopLevel() {
    doTestSuccess();
  }

  @Test
  public void testMethodInsertionPositionUsageInAnotherFile() throws IOException {
    doMultiFileTest("other.py", null);
  }

  @Test
  public void testMethodInsertionPositionNoUsageInAnotherFile() throws IOException {
    doMultiFileTest("other.py", null);    
  }
}
