// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.documentation.PythonDocumentationProvider;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.types.PyClassType;
import com.jetbrains.python.psi.types.PyType;
import com.jetbrains.python.psi.types.PyTypeUtil;
import com.jetbrains.python.psi.types.TypeEvalContext;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Layers.Functional
public final class PyTypeConversionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @Test
  public void testCustomIterableClassToTypingIterable() {
    doTest("typing.Iterable", "Iterable[str]", """
      from typing import Iterator
      
      class Class:
          def __next__(self) -> str:
              return "foo"
          def __iter__(self) -> Iterator[str]:
              return self
      
      expr = Class()
      """);
  }

  @Test
  public void testDictToTypingMapping() {
    doTest("typing.Mapping", "Mapping[str, int]", """
      expr = {"foo": 42}
      """);
  }

  @Test
  public void testTupleToTypingIterable() {
    doTest("typing.Iterable", "Iterable[Literal[1, \"foo\"]]", """
      expr = (1, "foo")
      """);
  }

  @Test
  public void testCustomContextManagerClassToContextlibAbstractContextManager() {
    doTest("contextlib.AbstractContextManager", "AbstractContextManager[int, bool | None]", """
      class CustomManager:
          def __enter__(self) -> int:
              return 42
      
          def __exit__(self, exc_type, exc_val, exc_tb) -> bool | None:
              pass
      
      expr = CustomManager()
      """);
  }

  @Test
  public void testContextManagerGeneratorToContextlibAbstractContextManager() {
    doTest("contextlib.AbstractContextManager", "AbstractContextManager[Literal[\"foo\"], bool | None]", """
      import contextlib
      
      @contextlib.contextmanager
      def f():
          yield "foo"
      
      expr = f()
      """);
  }

  public void doTest(@NotNull String superTypeFqn, @NotNull String expectedResultType, @NotNull String text) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText(PythonFileType.INSTANCE, text);
    PyExpression expr = ReadAction.computeBlocking(() -> myFixture.findElementByText("expr", PyExpression.class));
    TypeEvalContext context = ReadAction.computeBlocking(() -> TypeEvalContext.codeAnalysis(expr.getProject(), expr.getContainingFile()));
    PyType classType = ReadAction.computeBlocking(() -> assertInstanceOf(PyClassType.class, context.getType(expr)));
    PyType converted = ReadAction.computeBlocking(() -> PyTypeUtil.convertToType(classType, superTypeFqn, expr, context));
    String actualType = PythonDocumentationProvider.getTypeName(converted, context);
    assertEquals(expectedResultType, actualType);
  }
}
