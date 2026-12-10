// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python;

import com.google.common.collect.ImmutableList;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.RecursionManager;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.RegistryKey;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.impl.PyBuiltinCache;
import com.jetbrains.python.psi.types.PyClassLikeType;
import com.jetbrains.python.psi.types.PyClassType;
import com.jetbrains.python.psi.types.PyClassTypeImpl;
import com.jetbrains.python.psi.types.PyNamedTupleType;
import com.jetbrains.python.psi.types.PyType;
import com.jetbrains.python.psi.types.PyTypingNewType;
import com.jetbrains.python.psi.types.PyTypingNewTypeFactoryType;
import com.jetbrains.python.psi.types.TypeEvalContext;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixture.assertType;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * legacy, use a `PyCodeInsightTestCase` suite
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/types")
@Subsystems.CodeInsight
@Layers.Functional
public class Py2TypeTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture, LanguageLevel.PYTHON27);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @Test
  public void testParameterFromUsages() {
    RecursionManager.assertOnRecursionPrevention(py.get().getTestRootDisposable());
    final String text = """
      def foo(bar):
          expr = bar
      def use_foo(x):
          foo(x)
          foo(3)
          foo('bar')
      """;
    final PyExpression expr = parseExpr(text);
    assertNotNull(expr);
    ReadAction.runBlocking(() -> doTest("UnsafeUnion[Union[Literal[3], str], Unknown]", expr, TypeEvalContext.codeCompletion(expr.getProject(), expr.getContainingFile())));
  }

  // PY-91387
  @Test
  @RegistryKey(key = "python.use.better.control.flow.type.inference", value = "true")
  public void testMutuallyRecursiveFunctionsWithUnannotatedParameters() {
    RecursionManager.assertOnRecursionPrevention(py.get().getTestRootDisposable());
    final String text = """
      def _comma_texts_first_val(self, kind, source_name):
          _decode_kind(self, kind, source_name)

      def _split_comma_texts(self, commatexts, kind, source_name):
          _split_comma_texts_int(self, commatexts, kind, source_name)

      def _split_comma_texts_int(self, commatexts, kind, source_name):
          _comma_texts_first_val(self, kind, source_name)
          _split_comma_texts_rest(self, None, kind, source_name)

      def _split_comma_texts_rest(self, after_comma_text, kind, source_name):
          _split_comma_texts_int(self, after_comma_text, kind, source_name)

      def _decode_enc(self, kind, rhscont, sourcename):
          _split_comma_texts(self, rhscont, kind, sourcename)

      def _decode_kind(self, kind, sourcename):
          _decode_enc(self, kind, None, sourcename)
          expr = kind
      """;
    final PyExpression expr = parseExpr(text);
    assertNotNull(expr);
    ReadAction.runBlocking(() -> {
      doTest("Unknown", expr, TypeEvalContext.codeAnalysis(expr.getProject(), expr.getContainingFile()));
      doTest("Unknown", expr, TypeEvalContext.userInitiated(expr.getProject(), expr.getContainingFile()));
      doTest("Unknown", expr, TypeEvalContext.codeCompletion(expr.getProject(), expr.getContainingFile()));
    });
  }

  // PY-91387
  @Test
  @RegistryKey(key = "python.use.better.control.flow.type.inference", value = "true")
  public void testSelfRecursiveFunctionWithUnannotatedParameter() {
    RecursionManager.assertOnRecursionPrevention(py.get().getTestRootDisposable());
    final String text = """
      def f(x):
          f(x)
          expr = x
      """;
    final PyExpression expr = parseExpr(text);
    assertNotNull(expr);
    ReadAction.runBlocking(() -> {
      doTest("Unknown", expr, TypeEvalContext.codeAnalysis(expr.getProject(), expr.getContainingFile()));
      doTest("Unknown", expr, TypeEvalContext.userInitiated(expr.getProject(), expr.getContainingFile()));
      doTest("Unknown", expr, TypeEvalContext.codeCompletion(expr.getProject(), expr.getContainingFile()));
    });
  }

  // TODO: enable this test when properties will be calculated with TypeEvalContext
  public void ignoredTestAbsAbstractPropertyWithAs() {
    doTest("str",
           """
             from abc import abstractproperty as ap
             class D:
                 @ap
                 def foo(self):
                     return 'foo'
             expr = D().foo""");
  }

  @Test
  public void testTypingNTInheritor() {
    py.get().runWithLanguageLevel(
      LanguageLevel.PYTHON36,
      () -> {
        final PyExpression definition = parseExpr("""
                                                    from typing import NamedTuple
                                                    class User(NamedTuple):
                                                        name: str
                                                        level: int = 0
                                                    expr = User""");

        ReadAction.runBlocking(() -> {
          for (TypeEvalContext context : getTypeEvalContexts(definition)) {
            final PyType type = context.getType(definition);
            assertInstanceOf(PyClassType.class, type);

            final List<PyClassLikeType> superClassTypes = ((PyClassType)type).getSuperClassTypes(context);
            assertEquals(1, superClassTypes.size());

            assertInstanceOf(PyClassType.class, superClassTypes.get(0));
          }
        });

        final PyExpression instance = parseExpr("""
                                                  from typing import NamedTuple
                                                  class User(NamedTuple):
                                                      name: str
                                                      level: int = 0
                                                  expr = User("name")""");

        ReadAction.runBlocking(() -> {
          for (TypeEvalContext context : getTypeEvalContexts(instance)) {
            final PyType type = context.getType(instance);
            assertInstanceOf(PyClassType.class, type);

            final List<PyClassLikeType> superClassTypes = ((PyClassType)type).getSuperClassTypes(context);
            assertEquals(1, superClassTypes.size());

            assertInstanceOf(PyClassType.class, superClassTypes.get(0));
          }
        });
      }
    );
  }

  @Test
  public void testTypingNTTarget() {
    py.get().runWithLanguageLevel(
      LanguageLevel.PYTHON36,
      () -> {
        final PyExpression definition = parseExpr("""
                                                    from typing import NamedTuple
                                                    User = NamedTuple("User", name=str, level=int)
                                                    expr = User""");

        ReadAction.runBlocking(() -> {
          for (TypeEvalContext context : getTypeEvalContexts(definition)) {
            assertInstanceOf(PyNamedTupleType.class, context.getType(definition));
          }
        });

        final PyExpression instance = parseExpr("""
                                                  from typing import NamedTuple
                                                  User = NamedTuple("User", name=str, level=int)
                                                  expr = User("name")""");

        ReadAction.runBlocking(() -> {
          for (TypeEvalContext context : getTypeEvalContexts(instance)) {
            assertInstanceOf(PyNamedTupleType.class, context.getType(instance));
          }
        });
      }
    );
  }

  @Test
  public void testCollectionsNTInheritor() {
    py.get().runWithLanguageLevel(
      LanguageLevel.PYTHON36,
      () -> {
        final PyExpression definition = parseExpr("""
                                                    from collections import namedtuple
                                                    class User(namedtuple("User", "name level")):
                                                        pass
                                                    expr = User""");

        ReadAction.runBlocking(() -> {
          for (TypeEvalContext context : getTypeEvalContexts(definition)) {
            final PyType type = context.getType(definition);
            assertInstanceOf(PyClassType.class, type);

            final List<PyClassLikeType> superClassTypes = ((PyClassType)type).getSuperClassTypes(context);
            assertEquals(1, superClassTypes.size());

            assertInstanceOf(PyNamedTupleType.class, superClassTypes.get(0));
          }
        });

        final PyExpression instance = parseExpr("""
                                                  from collections import namedtuple
                                                  class User(namedtuple("User", "name level")):
                                                      pass
                                                  expr = User('MrRobot')""");

        ReadAction.runBlocking(() -> {
          for (TypeEvalContext context : getTypeEvalContexts(instance)) {
            final PyType type = context.getType(instance);
            assertInstanceOf(PyClassType.class, type);

            final List<PyClassLikeType> superClassTypes = ((PyClassType)type).getSuperClassTypes(context);
            assertEquals(1, superClassTypes.size());

            assertInstanceOf(PyClassTypeImpl.class, superClassTypes.get(0));
          }
        });
      }
    );
  }

  @Test
  public void testCollectionsNTTarget() {
    py.get().runWithLanguageLevel(
      LanguageLevel.PYTHON36,
      () -> {
        final PyExpression definition = parseExpr("""
                                                    from collections import namedtuple
                                                    User = namedtuple("User", "name level")
                                                    expr = User""");

        ReadAction.runBlocking(() -> {
          for (TypeEvalContext context : getTypeEvalContexts(definition)) {
            assertInstanceOf(PyNamedTupleType.class, context.getType(definition));
          }
        });

        final PyExpression instance = parseExpr("""
                                                  from collections import namedtuple
                                                  User = namedtuple("User", "name level")
                                                  expr = User('MrRobot')""");

        ReadAction.runBlocking(() -> {
          for (TypeEvalContext context : getTypeEvalContexts(instance)) {
            assertInstanceOf(PyNamedTupleType.class, context.getType(instance));
          }
        });
      }
    );
  }

  // PY-24960
  // TODO Re-enable once PY-61090 is fixed
  public void _testOperatorReturnsAny() {
    py.get().runWithLanguageLevel(
      LanguageLevel.PYTHON35,
      () -> doTest("Union[bool, Any]",
                   """
                     from typing import Any
                     class Bar:
                         def __eq__(self, other) -> Any:
                             pass
                     expr = (Bar() == 2)""")
    );
  }

  // PY-24240
  @Test
  public void testImplicitSuper() {
    py.get().runWithLanguageLevel(
      LanguageLevel.PYTHON34,
      () -> {
        final PyExpression expression = parseExpr("""
                                                    class A:
                                                        pass
                                                    expr = A""");

        ReadAction.runBlocking(() -> {
          for (TypeEvalContext context : getTypeEvalContexts(expression)) {
            final PyType type = context.getType(expression);
            assertInstanceOf(PyClassType.class, type);

            final PyClassType objectType = PyBuiltinCache.getInstance(expression).getObjectType();
            assertNotNull(objectType);

            assertEquals(Collections.singletonList(objectType.toClass()), ((PyClassType)type).getSuperClassTypes(context));
          }
        });
      }
    );
  }

  // PY-25751
  @Test
  public void testNotImportedModuleInDunderAll() {
    doMultiFileTest("Union[pkg.aaa, Unknown]",
                    "from pkg import *\n" +
                    "expr = aaa");
  }

  // PY-25751
  @Test
  public void testNotImportedPackageInDunderAll() {
    doMultiFileTest("Union[pkg.aaa, Unknown]",
                    "from pkg import *\n" +
                    "expr = aaa");
  }

  // PY-21302
  @Test
  public void testNewTypeReferenceTarget() {
    py.get().runWithLanguageLevel(
      LanguageLevel.PYTHON36,
      () -> {
        final PyExpression definition = parseExpr("""
                                                    from typing import NewType
                                                    UserId = NewType('UserId', int)
                                                    expr = UserId""");

        ReadAction.runBlocking(() -> {
          for (TypeEvalContext context : getTypeEvalContexts(definition)) {
            assertInstanceOf(PyTypingNewTypeFactoryType.class, context.getType(definition));
          }
        });

        final PyExpression instance = parseExpr("""
                                                  from typing import NewType
                                                  UserId = NewType('UserId', int)
                                                  expr = UserId(12)""");

        ReadAction.runBlocking(() -> {
          for (TypeEvalContext context : getTypeEvalContexts(instance)) {
            assertInstanceOf(PyTypingNewType.class, context.getType(instance));
          }
        });
      }
    );
  }

  // PY-28227
  @Test
  public void testTypeVarTargetStub() {
    doMultiFileTest("TypeVar",
                    "from a import T\n" +
                    "expr = T");
  }

  @Test
  public void testGeneratorNextType() {
    doTest("Literal[10]", """
      def f():
          yield 10
      expr = f().next()
      """);
  }

  private static List<TypeEvalContext> getTypeEvalContexts(@NotNull PyExpression element) {
    return ReadAction.computeBlocking(
      () -> ImmutableList.of(TypeEvalContext.codeAnalysis(element.getProject(), element.getContainingFile()).withTracing(),
                             TypeEvalContext.userInitiated(element.getProject(), element.getContainingFile()).withTracing()));
  }

  @Nullable
  private PyExpression parseExpr(@NotNull String text) {
    py.get().getFixture().configureByText(PythonFileType.INSTANCE, text);
    return ReadAction.computeBlocking(() -> py.get().getFixture().findElementByText("expr", PyExpression.class));
  }

  private static void doTest(final String expectedType, final PyExpression expr, final TypeEvalContext context) {
    assertType(expectedType, expr, context);
  }

  private void doTest(@NotNull final String expectedType, @NotNull final String text) {
    checkTypes(expectedType, parseExpr(text));
  }

  private void checkTypes(@NotNull String expectedType, @Nullable PyExpression expr) {
    assertNotNull(expr);
    for (TypeEvalContext context : getTypeEvalContexts(expr)) {
      assertType(expectedType, expr, context);
      py.get().assertProjectFilesNotParsed(context);
    }
  }

  public static final String TEST_DIRECTORY = "/types/";

  private void doMultiFileTest(@NotNull final String expectedType, @NotNull final String text) {
    py.get().getFixture().copyDirectoryToProject(TEST_DIRECTORY + py.get().getTestName(false), "");
    checkTypes(expectedType, parseExpr(text));
  }
}
