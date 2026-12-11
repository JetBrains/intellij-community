// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.codeInsight.documentation.DocumentationManager;
import com.intellij.codeInsight.navigation.actions.GotoDeclarationAction;
import com.intellij.lang.documentation.DocumentationProvider;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiManager;
import com.intellij.psi.ResolveResult;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.python.sdk.backend.PythonInterpreter;
import com.intellij.python.sdk.backend.PythonInterpreterDetails;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PerformanceUnitTest;
import com.intellij.testFramework.SkipSlowTestLocally;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.StressTestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.tools.ide.metrics.benchmark.Benchmark;
import com.intellij.util.ThrowableRunnable;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.documentation.PythonDocumentationProvider;
import com.jetbrains.python.fixtures.PyProjectStructureTestUtilKt;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.inspections.PyArgumentListInspection;
import com.jetbrains.python.inspections.unresolvedReference.PyUnresolvedReferencesInspection;
import com.jetbrains.python.psi.PyCallExpression;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyReferenceExpression;
import com.jetbrains.python.psi.types.TypeEvalContext;
import com.jetbrains.python.pyi.PyiUtil;
import com.jetbrains.python.tools.sdkTools.PythonInterpreterFactsForTests;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@StressTestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/performance/overloads")
@SkipSlowTestLocally
@PerformanceUnitTest
@Subsystems.CodeInsight
@Layers.Functional
public class PyOverloadsProcessingPerformanceTest {
  private static final int NUMBER_OF_OVERLOADS = 1000;

  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py =
    pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/performance/overloads/");

  private VirtualFile myRoot;
  private List<Path> myAddedPathsBefore;

  @BeforeEach
  void setUp() {
    myRoot = StandardFileSystems.local().refreshAndFindFileByPath(py.get().getTestDataPath() + "/fixture");
    // A class root of the interpreter is a path that the user added to it.
    final PythonInterpreter interpreter = interpreter();
    myAddedPathsBefore = PythonInterpreterDetails.getInstance(py.get().getProject()).facts(interpreter).getAddedPaths();
    final List<Path> addedPaths = new ArrayList<>(myAddedPathsBefore);
    addedPaths.add(myRoot.toNioPath());
    PythonInterpreterFactsForTests.writeAddedPathsForTests(py.get().getProject(), interpreter, addedPaths);
    PyProjectStructureTestUtilKt.syncPythonInterpreterLibraries(py.get().getProject());
  }

  @AfterEach
  void tearDown() {
    // The next test of the class gets the same interpreter.
    if (myAddedPathsBefore != null) {
      PythonInterpreterFactsForTests.writeAddedPathsForTests(py.get().getProject(), interpreter(), myAddedPathsBefore);
      PyProjectStructureTestUtilKt.syncPythonInterpreterLibraries(py.get().getProject());
    }
  }

  @Test
  public void testComputingResultTypeWithCodeAnalysisContext() {
    PyCallExpression call = configureAndGetCallExprUnderCaret("mainQualified.py");
    doPerformanceTestResettingCaches("Computing result type with code analysis context", () -> {
      TypeEvalContext context = TypeEvalContext.codeAnalysis(py.get().getFixture().getProject(), py.get().getFixture().getFile());
      PyTestFixture.assertType("int", call, context);
    });
  }

  @Test
  public void testComputingResultTypeWithUserInitiatedContext() {
    PyCallExpression call = configureAndGetCallExprUnderCaret("mainQualified.py");
    doPerformanceTestResettingCaches("Computing result type with user initiated context", () -> {
      TypeEvalContext context = TypeEvalContext.userInitiated(py.get().getFixture().getProject(), py.get().getFixture().getFile());
      PyTestFixture.assertType("int", call, context);
    });
  }

  @Test
  public void testNavigatingToDefinition() {
    configureAndGetCallExprUnderCaret("mainQualified.py");
    Project project = py.get().getFixture().getProject();
    doPerformanceTestResettingCaches("Navigating to definition", () -> ReadAction.runBlocking(() -> {
      TypeEvalContext context = TypeEvalContext.userInitiated(project, py.get().getFixture().getFile());
      PsiElement target = GotoDeclarationAction.findTargetElement(project, py.get().getFixture().getEditor(), py.get().getFixture().getCaretOffset());
      assertNotNull(target);
      PyFunction function = assertInstanceOf(PyFunction.class, target.getNavigationElement());
      assertFalse(PyiUtil.isOverload(function, context));
    }));
  }

  @Test
  public void testQuickDocumentationRendering() {
    configureAndGetCallExprUnderCaret("mainQualified.py");
    DocumentationProvider docProvider = new PythonDocumentationProvider();
    PsiElement leaf = ReadAction.computeBlocking(() -> py.get().getFixture().getFile().findElementAt(py.get().getFixture().getCaretOffset()));
    DocumentationManager docManager = DocumentationManager.getInstance(py.get().getFixture().getProject());
    PsiElement docTarget = ReadAction.computeBlocking(
      () -> docManager.findTargetElement(py.get().getFixture().getEditor(), leaf.getTextOffset(), py.get().getFixture().getFile(), leaf));
    doPerformanceTestResettingCaches("Rendering Quick Documentation", () -> {
      String doc = ReadAction.computeBlocking(() -> docProvider.generateDoc(docTarget, leaf));
      // Smoke test that it's the right documentation.
      assertTrue(doc.replaceAll("<[^>]+>", "").contains("def func(x"), doc);
    });
  }

  @Test
  public void testUnresolvedReferencesInspectionPass() {
    py.get().getFixture().copyDirectoryToProject("", "");
    py.get().getFixture().enableInspections(PyUnresolvedReferencesInspection.class);
    doPerformanceTestResettingCaches("Pass of Unresolved References inspection", () -> {
      py.get().getFixture().configureByFile("mainQualified.py");
      py.get().getFixture().checkHighlighting();
    });
  }

  @Test
  public void testArgumentListInspectionPass() {
    py.get().getFixture().copyDirectoryToProject("", "");
    py.get().getFixture().enableInspections(PyArgumentListInspection.class);
    doPerformanceTestResettingCaches("Pass of Incorrect Call Arguments inspection", () -> {
      py.get().getFixture().configureByFile("mainQualified.py");
      py.get().getFixture().checkHighlighting();
    });
  }

  @Test
  public void testOverloadsNotDuplicatedInReferenceMultiResolveResults() {
    PyCallExpression call = configureAndGetCallExprUnderCaret("mainUnqualified.py");
    ResolveResult[] resolveResults = ReadAction.computeBlocking(() -> {
      PyReferenceExpression refExpr = assertInstanceOf(PyReferenceExpression.class, call.getCallee());
      return refExpr.getReference().multiResolve(false);
    });
    // Overloads and the lower-priority imported name. The runtime function itself is shadowed by the
    // complete (non-partial) stub package per PEP 561 (see PY-55589).
    assertEquals(NUMBER_OF_OVERLOADS + 1, resolveResults.length);
  }

  @Test
  public void testOverloadsNotDuplicatedInQualifiedReferenceMultiResolveResults() {
    PyCallExpression call = configureAndGetCallExprUnderCaret("mainQualified.py");
    ResolveResult[] resolveResults = ReadAction.computeBlocking(() -> {
      PyReferenceExpression expr = assertInstanceOf(PyReferenceExpression.class, call.getCallee());
      return expr.getReference().multiResolve(false);
    });
    // Overloads only.
    assertEquals(NUMBER_OF_OVERLOADS, resolveResults.length);
  }

  private void doPerformanceTestResettingCaches(@NotNull String text, ThrowableRunnable<Throwable> runnable) {
    PsiManager psiManager = py.get().getFixture().getPsiManager();
    Benchmark.newBenchmark(text, runnable)
      .setup(() -> EdtTestUtil.runInEdtAndWait(() -> {
        // PsiManager.dropPsiCaches needs the EDT or a write action.
        psiManager.dropPsiCaches();
        psiManager.dropResolveCaches();
      }))
      .start();
  }

  @NotNull
  private PyCallExpression configureAndGetCallExprUnderCaret(@NotNull String fileName) {
    py.get().getFixture().configureByFile(fileName);
    return ReadAction.computeBlocking(() -> {
      PsiElement underCaret = py.get().getFixture().getFile().findElementAt(py.get().getFixture().getCaretOffset());
      assertNotNull(underCaret);
      PyCallExpression call = PsiTreeUtil.getParentOfType(underCaret, PyCallExpression.class);
      assertNotNull(call);
      return call;
    });
  }

  private @NotNull PythonInterpreter interpreter() {
    final PythonInterpreter interpreter = PyProjectStructureTestUtilKt.findPythonInterpreterForTests(py.get().getModule());
    assertNotNull(interpreter);
    return interpreter;
  }
}
