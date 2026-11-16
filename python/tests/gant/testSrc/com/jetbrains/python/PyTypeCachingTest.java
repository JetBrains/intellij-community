// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python;

import com.intellij.idea.TestFor;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.codeInsight.PyCodeInsightCounters;
import com.jetbrains.python.codeInsight.PyCodeInsightCounters.Counter;
import com.jetbrains.python.codeInsight.typing.PyTypingTypeProvider;
import com.jetbrains.python.documentation.PythonDocumentationProvider;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.inspections.PyTypeCheckerInspection;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyReferenceExpression;
import com.jetbrains.python.psi.PyTargetExpression;
import com.jetbrains.python.psi.PyUtil;
import com.jetbrains.python.psi.types.PyTypeChecker;
import com.jetbrains.python.psi.types.TypeEvalConstraints;
import com.jetbrains.python.psi.types.TypeEvalContext;
import com.jetbrains.python.psi.types.TypeEvalContextCache;
import kotlin.Unit;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static com.jetbrains.python.fixtures.PyTestFixture.assertType;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/caching")
@Subsystems.CodeInsight
@Layers.Functional
public final class PyTypeCachingTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/caching/");

  @Test
  public void testInspectionPassAfterUserInitiatedAction() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject("NonAnnotatedDefinitionInAnotherProjectFile", "");
    myFixture.configureFromTempProjectFile("a.py");

    // Here can be any action using TypeEvalContext with myAllowStubToAST==true
    PyTargetExpression argument = ReadAction.computeBlocking(() -> myFixture.findElementByText("x", PyTargetExpression.class));
    String argumentQuickDoc = ReadAction.computeBlocking(() -> new PythonDocumentationProvider().generateDoc(argument, argument));
    assertTrue(argumentQuickDoc.contains("<span style=\"color:#000000;\">Literal[\"foo\"]</span>"));

    myFixture.enableInspections(PyTypeCheckerInspection.class);
    myFixture.checkHighlighting();
  }

  @Test
  public void testUserInitiatedActionAfterInspectionPass() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject("NonAnnotatedDefinitionInAnotherProjectFile", "");
    myFixture.configureFromTempProjectFile("a.py");

    myFixture.enableInspections(PyTypeCheckerInspection.class);
    myFixture.checkHighlighting();

    PyTargetExpression argument = ReadAction.computeBlocking(() -> myFixture.findElementByText("x", PyTargetExpression.class));
    String argumentQuickDoc = ReadAction.computeBlocking(() -> new PythonDocumentationProvider().generateDoc(argument, argument));
    assertTrue(argumentQuickDoc.contains("</span><span style=\"color:#000000;\">Literal[\"foo\"]</span>"));
  }

  @Test
  public void testProjectPyiStubChangesLibraryType() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String libRootPath = py.get().getTestDataPath() + "/" + py.get().getTestName(false) + "/lib";
    final VirtualFile libRoot = StandardFileSystems.local().findFileByPath(libRootPath);
    py.get().runWithAdditionalClassEntryInSdkRoots(libRoot, () -> {
      myFixture.copyDirectoryToProject(py.get().getTestName(false) + "/user", "");
      myFixture.configureFromTempProjectFile("main.py");
      ReadAction.runBlocking(() -> {
        assertType("int", 
                   myFixture.findElementByText("expr", PyTargetExpression.class), 
                   TypeEvalContext.userInitiated(myFixture.getProject(), myFixture.getFile()));
      });

      // Change the return type annotation in the project .pyi stub
      PsiFile userPyiStub = myFixture.configureFromTempProjectFile("mylib2.pyi");
      PyReferenceExpression returnTypeHint = ReadAction.computeBlocking(() -> myFixture.findElementByText("int", PyReferenceExpression.class));
      WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
        PyUtil.updateDocumentUnblockedAndCommitted(userPyiStub, document -> {
          document.replaceString(returnTypeHint.getTextOffset(), returnTypeHint.getTextRange().getEndOffset(), "str");
        });  
      });
      PyFunction func = ReadAction.computeBlocking(() -> myFixture.findElementByText("func", PyFunction.class));
      assertType("def func() -> str", func, TypeEvalContext.userInitiated(myFixture.getProject(), myFixture.getFile()));

      myFixture.configureFromTempProjectFile("main.py");
      ReadAction.runBlocking(() -> {
        assertType("str",
                   myFixture.findElementByText("expr", PyTargetExpression.class),
                   TypeEvalContext.userInitiated(myFixture.getProject(), myFixture.getFile()));
      });
    });
  }

  @TestFor(issues = "PY-83189")
  @Test
  public void testRepeatedContextLookupBuildsNoContext() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText("a.py", "x = 1");
    final Project project = myFixture.getProject();
    final PsiFile file = myFixture.getFile();
    final List<Supplier<TypeEvalContext>> lookups = List.of(
      () -> TypeEvalContext.codeCompletion(project, file),
      () -> TypeEvalContext.userInitiated(project, file),
      () -> TypeEvalContext.codeAnalysis(project, file),
      () -> TypeEvalContext.codeInsightFallback(project),
      () -> TypeEvalContext.deepCodeInsight(project),
      // The constraints of codeAnalysis, which the library context takes without a context to carry them
      () -> project.getService(TypeEvalContextCache.class)
        .getLibraryContext(new TypeEvalConstraints(false, false, false, file)));
    for (Supplier<TypeEvalContext> lookup : lookups) {
      final TypeEvalContext first = lookup.get();
      final TypeEvalContext[] second = new TypeEvalContext[1];
      final Map<Counter, Long> counts = PyCodeInsightCounters.countOnCurrentThread(() -> {
        second[0] = lookup.get();
        return Unit.INSTANCE;
      });
      assertSame(first, second[0]);
      assertEquals(Long.valueOf(0), counts.get(Counter.CONTEXTS_CONSTRUCTED), "A cached context is found without building a new one");
    }
  }

  @TestFor(classes = PyTypingTypeProvider.class)
  @Test
  public void testTypeParametersOfClassAreCollectedOncePerContext() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    PyFile file = (PyFile)myFixture.configureByText("a.py", """
      from typing import Generic, TypeVar

      T = TypeVar("T")

      class A(Generic[T]): ...
      """);
    ReadAction.runBlocking(() -> {
      PyClass cls = file.findTopLevelClass("A");
      TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), file);
      assertNotNull(PyTypeChecker.findGenericDefinitionType(cls, context));
      Map<Counter, Long> counts = PyCodeInsightCounters.countOnCurrentThread(() -> {
        PyTypeChecker.findGenericDefinitionType(cls, context);
        PyTypeChecker.findGenericDefinitionType(cls, context);
        return Unit.INSTANCE;
      });
      assertEquals(Long.valueOf(0), counts.get(Counter.TYPE_PARAMETER_EVALUATIONS),
                   "A repeated query reads the type parameters from the cache");
    });
  }

  @TestFor(classes = PyTypingTypeProvider.class)
  @Test
  public void testTypeParametersFollowEditOfClass() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    PyFile file = (PyFile)myFixture.configureByText("a.py", """
      from typing import Generic, TypeVar

      T = TypeVar("T")
      S = TypeVar("S")

      class A(Generic[T]): ...
      """);
    Project project = myFixture.getProject();
    PyClass cls = ReadAction.computeBlocking(() -> {
      PyClass originalClass = file.findTopLevelClass("A");
      assertEquals(1, PyTypeChecker.findGenericDefinitionType(originalClass, TypeEvalContext.codeAnalysis(project, file))
        .getTypeArguments().size());
      return originalClass;
    });
    WriteCommandAction.runWriteCommandAction(project, () -> {
      PyUtil.updateDocumentUnblockedAndCommitted(file, document -> {
        int offset = document.getText().indexOf("Generic[T]") + "Generic[T".length();
        document.insertString(offset, ", S");
      });
    });
    ReadAction.runBlocking(() -> {
      // Reuse the class object to check cache invalidation
      assertTrue(cls.isValid());
      assertEquals(2, PyTypeChecker.findGenericDefinitionType(cls, TypeEvalContext.codeAnalysis(project, file))
        .getTypeArguments().size());
    });
  }
}
