// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.documentation.PythonDocumentationProvider;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.AccessDirection;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyReferenceExpression;
import com.jetbrains.python.psi.PyTargetExpression;
import com.jetbrains.python.psi.impl.PyBuiltinCache;
import com.jetbrains.python.psi.impl.PyCallExpressionHelper;
import com.jetbrains.python.psi.resolve.PyResolveContext;
import com.jetbrains.python.psi.resolve.RatedResolveResult;
import com.jetbrains.python.psi.types.PyCallableArgument;
import com.jetbrains.python.psi.types.PyClassLikeType;
import com.jetbrains.python.psi.types.PyClassType;
import com.jetbrains.python.psi.types.PyType;
import com.jetbrains.python.psi.types.PyTypeUtil;
import com.jetbrains.python.psi.types.TypeEvalContext;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.function.Supplier;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Layers.Functional
public class PySyntheticCallTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  public static final String TEST_DIRECTORY = "/types/syntheticCallHelper/";

  @Test
  public void testSimpleFunctionOnTopLevel() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    doTest("int", """
      def foo(x) -> int:
        pass
      """, () -> {
      TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
      return ReadAction.computeBlocking(() -> getCallType(context.getType((PyFile)myFixture.getFile()), "foo",
                         List.of(PyBuiltinCache.getInstance(myFixture.getFile()).getNoneType()), context));
    });
  }

  @Test
  public void testSimpleFunctionOnTopLevelTooFewArguments() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    doTest("int", """
      def foo(x, y, z) -> int:
        pass
      """, () -> {
      TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
      return ReadAction.computeBlocking(() -> getCallType(context.getType((PyFile)myFixture.getFile()), "foo",
                         List.of(PyBuiltinCache.getInstance(myFixture.getFile()).getNoneType()), context));
    });
  }

  @Test
  public void testSimpleFunctionOnTopLevelTooManyArguments() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    doTest("int", """
      def foo(x) -> int:
        pass
      """, () -> {
      TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
      return ReadAction.computeBlocking(() -> getCallType(context.getType((PyFile)myFixture.getFile()), "foo",
                         List.of(PyBuiltinCache.getInstance(myFixture.getFile()).getNoneType(),
                                 PyBuiltinCache.getInstance(myFixture.getFile()).getStrType(),
                                 PyBuiltinCache.getInstance(myFixture.getFile()).getStrType()), context));
    });
  }

  @Test
  public void testSimpleFunctionWithOverloadsOnTopLevel() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    doTest("str", """
      from typing import overload, Any
      @overload
      def foo(x: str) -> str:
        pass
      @overload
      def foo(x: int) -> int:
        pass
      def foo(x: Any) -> Any:
        pass
      """, () -> {
      TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
      return ReadAction.computeBlocking(() -> getCallType(context.getType((PyFile)myFixture.getFile()), "foo",
                         List.of(PyBuiltinCache.getInstance(myFixture.getFile()).getStrType()), context));
    });
  }

  @Test
  public void testClassMethod() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    doTest("str", """
      class Clazz:
          def foo(self, x: str) -> str:
              pass
      """, () -> {
      TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
      PyClass clazz = ReadAction.computeBlocking(() -> myFixture.findElementByText("Clazz", PyClass.class));
      assertInstanceOf(PyClass.class, clazz);
      PyClassType classType = ReadAction.computeBlocking(() -> assertInstanceOf(PyClassType.class, context.getType(clazz)).toInstance());
      return ReadAction.computeBlocking(() -> getCallType(classType, "foo",
                         List.of(PyBuiltinCache.getInstance(myFixture.getFile()).getStrType()),
                         context));
    });
  }

  @Test
  public void testGenericMethod() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    doTest("str", """
      def foo[T](x: T) -> T:
          pass
      """, () -> {
      TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
      return ReadAction.computeBlocking(() -> getCallType(context.getType((PyFile)myFixture.getFile()), "foo",
                         List.of(PyBuiltinCache.getInstance(myFixture.getFile()).getStrType()), context));
    });
  }

  @Test
  public void testClassMethodWithOverloads() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    doTest("str", """
      from typing import overload, Any
      class Clazz:
          @overload
          def foo(self, x: str) -> str:
              pass
          @overload
          def foo(self, x: int) -> int:
              pass
          def foo(self, x: Any) -> Any:
              pass
      
      """, () -> {
      TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
      PyClass clazz = ReadAction.computeBlocking(() -> myFixture.findElementByText("Clazz", PyClass.class));
      assertInstanceOf(PyClass.class, clazz);
      PyClassType classType = ReadAction.computeBlocking(() -> assertInstanceOf(PyClassType.class, context.getType(clazz)).toInstance());
      return ReadAction.computeBlocking(() -> getCallType(classType, "foo",
                         List.of(PyBuiltinCache.getInstance(myFixture.getFile()).getStrType()),
                         context));
    });
  }

  @Test
  public void testClassMethodWithConditionalImpls() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    doTest("int", """
      from typing import overload, Any
      class Clazz:
          if input():
            def foo(self, x: str) -> str:
                pass
          else:
            def foo(self, x: str) -> int:
                pass
      """, () -> {
      TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
      PyClass clazz = ReadAction.computeBlocking(() -> myFixture.findElementByText("Clazz", PyClass.class));
      assertInstanceOf(PyClass.class, clazz);
      PyClassType classType = ReadAction.computeBlocking(() -> assertInstanceOf(PyClassType.class, context.getType(clazz)).toInstance());
      return ReadAction.computeBlocking(() -> getCallType(classType, "foo",
                         List.of(PyBuiltinCache.getInstance(myFixture.getFile()).getStrType()),
                         context));
    });
  }

  @Test
  public void testClassMethodWithOverloadsByInstance() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    doTest("str", """
      from typing import overload, Any
      class Clazz:
          @overload
          def foo(self, x: str) -> str:
              pass
          @overload
          def foo(self, x: int) -> int:
              pass
          def foo(self, x: Any) -> Any:
              pass
      clazz = Clazz()
      """, () -> {
      TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
      PyTargetExpression classRef = ReadAction.computeBlocking(() -> myFixture.findElementByText("clazz", PyTargetExpression.class));
      assertInstanceOf(PyTargetExpression.class, classRef);
      PyClassType classType = ReadAction.computeBlocking(() -> assertInstanceOf(PyClassType.class, context.getType(classRef)));
      return getCallType(classType, "foo",
                         List.of(PyBuiltinCache.getInstance(myFixture.getFile()).getStrType()),
                         context);
    });
  }

  @Test
  public void testGenericClassMethod() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    doTest("list[Unknown]", """
      class Clazz[T]:
        def foo(self) -> T:
          pass
      instance = Clazz[list]()
      """, () -> {
      TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
      PyTargetExpression instance = ReadAction.computeBlocking(() -> myFixture.findElementByText("instance", PyTargetExpression.class));
      assertInstanceOf(PyTargetExpression.class, instance);
      PyClassType classType = ReadAction.computeBlocking(() -> assertInstanceOf(PyClassType.class, context.getType(instance)));
      return getCallType(classType, "foo", List.of(), context);
    });
  }

  @Test
  public void testMethodInExternalFile() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    doMultiFileTest("int", """
      from lib import foo
      """, () -> {
      TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
      return ReadAction.computeBlocking(() -> getCallType(context.getType((PyFile)myFixture.getFile()), "foo",
                         List.of(PyBuiltinCache.getInstance(myFixture.getFile()).getNoneType()), context));
    });
  }

  @Test
  public void testClassMethodInExternalFile() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    doMultiFileTest("str", """
      from lib import Clazz
      """, () -> {
      TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
      PyReferenceExpression classRef = ReadAction.computeBlocking(() -> myFixture.findElementByText("Clazz", PyReferenceExpression.class));
      assertInstanceOf(PyReferenceExpression.class, classRef);
      PyClassType classType = ReadAction.computeBlocking(() -> assertInstanceOf(PyClassType.class, context.getType(classRef)).toInstance());
      return getCallType(classType, "foo", List.of(), context);
    });
  }

  @Test
  public void testGenericClassMethodInExternalFile() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    doMultiFileTest("list[Unknown]", """
      from lib import Clazz
      instance = Clazz[list]()
      """, () -> {
      TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
      PyTargetExpression instance = ReadAction.computeBlocking(() -> myFixture.findElementByText("instance", PyTargetExpression.class));
      assertInstanceOf(PyTargetExpression.class, instance);
      PyClassType classType = ReadAction.computeBlocking(() -> assertInstanceOf(PyClassType.class, context.getType(instance)));
      return getCallType(classType, "foo", List.of(), context);
    });
  }

  @Test
  public void testGenericClassMethodWithOverloadsInExternalFile() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    doMultiFileTest("float | int | list[Unknown]", """
      from lib import Clazz
      instance = Clazz[list]()
      """, () -> {
      TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
      PyTargetExpression instance = ReadAction.computeBlocking(() -> myFixture.findElementByText("instance", PyTargetExpression.class));
      assertInstanceOf(PyTargetExpression.class, instance);
      PyClassType classType = ReadAction.computeBlocking(() -> assertInstanceOf(PyClassType.class, context.getType(instance)));
      PyBuiltinCache builtinCache = PyBuiltinCache.getInstance(myFixture.getFile());
      List<PyType> argumentTypes = List.of(builtinCache.getStrType(), builtinCache.getIntType(), builtinCache.getBoolType());
      return getCallType(classType, "foo", argumentTypes, context);
    });
  }

  private static @Nullable PyType getCallType(@NotNull PyType type,
                                              @SuppressWarnings("SameParameterValue") @NotNull String functionName,
                                              @NotNull List<PyType> argumentTypes,
                                              @NotNull TypeEvalContext context) {
    return ReadAction.computeBlocking(() -> {
      List<? extends RatedResolveResult> resolveResults = type.resolveMember(functionName, null, AccessDirection.READ,
                                                                             PyResolveContext.defaultContext(context));
      PyType memberType = type instanceof PyClassLikeType classType
                          ? PyTypeUtil.getTypeOfBoundMember(classType, resolveResults, context)
                          : PyTypeUtil.getTypeOfMember(resolveResults, context);
      List<PyCallableArgument> arguments = ContainerUtil.map(argumentTypes, PyCallableArgument::new);
      return PyCallExpressionHelper.getCallType(memberType, arguments, context);
    });
  }

  private void doTest(@NotNull String expectedType, @NotNull String text, Supplier<PyType> actualType) {
    py.get().getFixture().configureByText(PythonFileType.INSTANCE, text);
    PyType type = actualType.get();
    assertExpressionType(expectedType, type);
  }

  private void doMultiFileTest(@NotNull String expectedType, @NotNull String text, Supplier<PyType> actualType) {
    py.get().getFixture().copyDirectoryToProject(TEST_DIRECTORY + py.get().getTestName(false), "");
    doTest(expectedType, text, actualType);
  }

  private void assertExpressionType(@NotNull String expectedType, @NotNull PyType actualType) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final Project project = myFixture.getProject();
    final PsiFile containingFile = myFixture.getFile();
    assertType(expectedType, actualType, TypeEvalContext.codeAnalysis(project, containingFile));
    py.get().assertProjectFilesNotParsed(containingFile);
    assertType(expectedType, actualType, TypeEvalContext.userInitiated(project, containingFile));
  }

  public static void assertType(@NotNull String expectedType, @NotNull PyType actualType, @NotNull TypeEvalContext context) {
    assertType("Failed in " + context + " context", expectedType, actualType, context);
  }

  public static void assertType(@NotNull String message,
                                @NotNull String expectedType,
                                @NotNull PyType actualType,
                                @NotNull TypeEvalContext context) {
    final String actualTypeName = PythonDocumentationProvider.getTypeName(actualType, context);
    assertEquals(expectedType, actualTypeName, message);
  }
}
