// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python;

import com.intellij.idea.TestFor;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.RecursionManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.RegistryKey;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.inspections.PyTypeCheckerInspectionTest;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.types.PyAnyType;
import com.jetbrains.python.psi.types.PyCallableType;
import com.jetbrains.python.psi.types.PyCallableTypeImpl;
import com.jetbrains.python.psi.types.PyClassType;
import com.jetbrains.python.psi.types.PyNarrowedType;
import com.jetbrains.python.psi.types.PyRecursiveTypeVisitor;
import com.jetbrains.python.psi.types.PyType;
import com.jetbrains.python.psi.types.PyTypeChecker;
import com.jetbrains.python.psi.types.PyTypeChecker.GenericSubstitutions;
import com.jetbrains.python.psi.types.PyTypeVarType;
import com.jetbrains.python.psi.types.PyTypeVarTypeImpl;
import com.jetbrains.python.psi.types.PyUnionType;
import com.jetbrains.python.psi.types.TypeEvalContext;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.opentest4j.AssertionFailedError;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;

import static com.jetbrains.python.fixtures.PyTestFixture.assertType;
import static com.jetbrains.python.fixtures.PyTestFixture.fixme;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * legacy, use a `PyCodeInsightTestCase` suite
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Layers.Functional
public class Py3TypeTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  public static final String TEST_DIRECTORY = "/types/";

  @TestFor(issues = "PY-76659")
  public void ignoreTestDeclareAfterUse() {
    // TODO
    doTest("int | Any",
           """
             from typing import Any, TypeGuard
             
             def is_positive_integer(value: Any) -> TypeGuard[int]:
                 return isinstance(value, int) and value > 0
             
             def bar() -> object:
                 return 321
             
             def foo():
                 for i in range(1, 100):
                     if i > 1:
                         expr = x
                     x = bar()
                     if not is_positive_integer(x):
                         break
             """);
  }

  @TestFor(issues = "PY-21655")
  @Test
  public void testUsageOfFunctionDecoratedWithAsyncioCoroutine() {
    doMultiFileTest("Literal[3]",
                    """
                      import asyncio
                      @asyncio.coroutine
                      def foo():
                          yield from asyncio.sleep(1)
                          return 3
                      async def bar():
                          expr = await foo()
                          return expr""");
  }

  @TestFor(issues = "PY-21655")
  @Test
  public void testUsageOfFunctionDecoratedWithTypesCoroutine() {
    doMultiFileTest("Literal[3]",
                    """
                      import asyncio
                      import types
                      @types.coroutine
                      def foo():
                          yield from asyncio.sleep(1)
                          return 3
                      async def bar():
                          expr = await foo()
                          return expr""");
  }

  @TestFor(issues = "PY-26847")
  @Test
  public void testAwaitOnImportedCoroutine() {
    doMultiFileTest("Any",
                    """
                      from mycoroutines import mycoroutine
                      
                      async def main():
                          expr = await mycoroutine()""");
  }

  /**
   * TODO: activate when return type information from :rtype: will be available in subclasses.
   * <p>
   * See {@code {@link com.jetbrains.python.codeInsight.typing.PyTypingTypeProvider#getReturnTypeFromSupertype}} javadoc.
   */
  public void ignoreTestReturnTypeInferenceInSubclassFromDocstring() {
    doTest("int",
           """
             class Base:
                 def test(self):        ""\"
                     :rtype: int
                     ""\"
                     pass
             
             class Subclass(Base):
                 def test(self): pass
             
             expr = Subclass().test()""");
  }

  /**
   * TODO: activate when return type information from :rtype: will be available in subclasses.
   * <p>
   * See {@code {@link com.jetbrains.python.codeInsight.typing.PyTypingTypeProvider#getReturnTypeFromSupertype}} javadoc.
   */
  public void ignoreTestReturnTypeInferenceInSubclassHierarchyFromDocstring() {
    doTest("int",
           """
             class Base:
                 def test(self):        ""\"
                     :rtype: int
                     ""\"
                     pass
             
             class Base1(Base):
                 pass
             
             class Subclass(Base1):
                 def test(self): pass
             
             expr = Subclass().test()""");
  }

  /**
   * @see #testRecursiveDictTopDown()
   * @see PyTypeCheckerInspectionTest#testRecursiveDictAttribute()
   */
  @Test
  public void testRecursiveDictBottomUp() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    String text = """
      class C:
          def f(self, x):
              self.foo = x
              self.foo = {'foo': self.foo}
              expr = self.foo
      """;
    myFixture.configureByText(PythonFileType.INSTANCE, text);
    PyExpression dict = ReadAction.computeBlocking(() -> myFixture.findElementByText("{'foo': self.foo}", PyExpression.class));
    assertExpressionType("dict[str, Unknown]", dict);
    final PyExpression expr = ReadAction.computeBlocking(() -> myFixture.findElementByText("expr", PyExpression.class));
    assertExpressionType("dict[str, Unknown]", expr);
  }

  @Test
  public void testRecursiveDictTopDown() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    String text = """
      class C:
          def f(self, x):
              self.foo = x
              self.foo = {'foo': self.foo}
              expr = self.foo
      """;
    myFixture.configureByText(PythonFileType.INSTANCE, text);
    final PyExpression expr = ReadAction.computeBlocking(() -> myFixture.findElementByText("expr", PyExpression.class));
    assertExpressionType("dict[str, Unknown]", expr);
    PyExpression dict = ReadAction.computeBlocking(() -> myFixture.findElementByText("{'foo': self.foo}", PyExpression.class));
    assertExpressionType("dict[str, Unknown]", dict);
  }

  @TestFor(issues = "PY-90122")
  @Test
  public void testLoopFixedPointAnalysisThreshold() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText(PythonFileType.INSTANCE, """
      def input_data_valid(levels: int):
          data = ["foo"]
          for _ in range(levels):
              data = [data for _ in range(levels)]
          expr = data
      """);
    PyExpression expr = ReadAction.computeBlocking(() -> myFixture.findElementByText("expr", PyExpression.class));
    TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
    PyType type = ReadAction.computeBlocking(() -> context.getType(expr));

    int[] classTypeCount = new int[]{0};
    PyRecursiveTypeVisitor.traverse(type, context, new PyRecursiveTypeVisitor.PyTypeTraverser() {
      @Override
      public PyRecursiveTypeVisitor.@NotNull Traversal visitPyClassType(@NotNull PyClassType classType) {
        classTypeCount[0]++;
        return PyRecursiveTypeVisitor.Traversal.CONTINUE;
      }
    });
    assertInstanceOf(PyUnionType.class, type);
    assertTrue(classTypeCount[0] < 100, "%d class types in the resulting union type".formatted(classTypeCount[0]));
  }

  @TestFor(issues = "PY-54336")
  @Test
  public void testCyclePreventionDuringGenericsSubstitution() {
    PyTypeVarType typeVarT = new PyTypeVarTypeImpl("T", PyAnyType.getUnknown());
    PyTypeVarType typeVarV = new PyTypeVarTypeImpl("V", PyAnyType.getUnknown());
    TypeEvalContext context = TypeEvalContext.codeInsightFallback(py.get().getFixture().getProject());
    PyType substituted;

    substituted = PyTypeChecker.substitute(typeVarT, new GenericSubstitutions(Map.of(typeVarT, typeVarT)), context);
    assertEquals(typeVarT, substituted);

    substituted = PyTypeChecker.substitute(typeVarT, new GenericSubstitutions(Map.of(typeVarT, typeVarV, typeVarV, typeVarT)), context);
    assertEquals(PyAnyType.getUnknown(), substituted);

    PyCallableType callable = new PyCallableTypeImpl(List.of(), typeVarT);
    substituted = PyTypeChecker.substitute(callable, new GenericSubstitutions(Map.of(typeVarT, typeVarV, typeVarV, callable)), context);
    PyCallableType substitutedCallable = assertInstanceOf(PyCallableType.class, substituted);
    assertEquals(PyAnyType.getUnknown(), substitutedCallable.getReturnType(context));

    // A cyclic substitution where each hop rebuilds the type variable in its `type[T]` (definition) form, so every
    // step produces a fresh-but-equal PyTypeVarType instance. PyCloningTypeVisitor's identity-based cycle guard
    // cannot see such a cycle, so substitution must stop via equality-based detection instead of overflowing the
    // stack with clone(substitution) calls.
    PyTypeVarType typeVarTClass = typeVarT.toClass();
    PyTypeVarType typeVarVClass = typeVarV.toClass();
    substituted = PyTypeChecker.substitute(typeVarTClass,
                                           new GenericSubstitutions(Map.of(typeVarTClass, typeVarV, typeVarVClass, typeVarT)),
                                           context);
    assertEquals(typeVarTClass, substituted);
  }

  @Test
  public void testTypeGuardCannotBeReturned() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText(PythonFileType.INSTANCE, """
      from typing import List
      from typing import TypeGuard
      
      def is_str_list(val: List[object]) -> TypeGuard[List[str]]:
          return all(isinstance(x, str) for x in val)
      
      
      def func1(val: List[object]):
          return is_str_list(val)
      
      def func2(val):
          expr = func1(val)                    
      """);
    final PyExpression expr = ReadAction.computeBlocking(() -> myFixture.findElementByText("expr", PyExpression.class));
    final Project project = ReadAction.computeBlocking(() -> expr.getProject());
    final PsiFile containingFile = ReadAction.computeBlocking(() -> expr.getContainingFile());
    final PyType type = ReadAction.computeBlocking(() -> TypeEvalContext.userInitiated(project, containingFile).getType(expr));
    assertFalse(type instanceof PyNarrowedType, "type is instance of PyNarrowedType ");
  }

  @TestFor(issues = "PY-62078")
  public void ignoreTestTypeGuardAnnotation() {
    doTest("list[str]",
           """
             from typing import List
             from typing import TypeGuard
             
             
             def is_str_list(val):
                 # type: (List[object]) -> TypeGuard[List[str]]
                 return all(isinstance(x, str) for x in val)
             
             
             def func1(val: List[object]):
                 if not is_str_list(val):
                     pass
                 else:
                     expr = val
             """);
  }

  @TestFor(issues = "PY-86928")
  @Test
  public void testProperlyImportedQualifiedNameInTypeHint() {
    doMultiFileTest("MyClass", """
      from lib import f
      
      expr = f()
      """);
  }

  @TestFor(issues = "PY-86928")
  @Test
  public void testProperlyImportedQualifiedNameFromNamespacePackageInTypeHint() {
    doMultiFileTest("MyClass", """
      from lib import f
      
      expr = f()
      """);
  }

  @TestFor(issues = "PY-83529")
  @Test
  public void testImportNestedBinarySubModule() {
    String testDir = TEST_DIRECTORY + py.get().getTestName(false);
    py.get().runWithAdditionalClassEntryInSdkRoots(testDir + "/site-packages", () -> {
      py.get().runWithAdditionalClassEntryInSdkRoots(testDir + "/python_stubs", () -> {
        doTest("pkg", """
          import pkg.subpkg
          expr = pkg
          """);
        VirtualFile firstFile = ReadAction.computeBlocking(() -> py.get().getFixture().getFile().getVirtualFile());
        try {
          WriteAction.runAndWait(() -> firstFile.delete(this));
        }
        catch (IOException e) {
          throw new UncheckedIOException(e);
        }
        doTest("pkg.subpkg", """
          import pkg.subpkg
          expr = pkg.subpkg
          """);
      });
    });
  }

  @TestFor(issues = "PY-88477")
  @Test
  public void testHeterogeneousEnumValues() {
    doTest("tuple[Literal[1, \"\"], Literal[1], Literal[\"\"]]",
           """
             from enum import Enum

             class MyEnum(Enum):
                 A = 1
                 B = ""

             def f(p: MyEnum):
                 expr = p.value, MyEnum.A.value, MyEnum.B.value""");
  }

  @TestFor(issues = "PY-79198")
  @Test
  public void testEnumNameLiteralValues() {
    py.get().runWithAdditionalFileInLibDir("mod.py", """
      from enum import Enum

      class E(Enum):
          a = 1
          b = 2
          c = 3
      """, (_) -> doTest(
      """
        tuple[Literal["a", "b", "c"], Literal["a", "b"], Literal["a"]]""",
      """
        from mod import E
        from typing import Literal

        def f(e1: E, e2: Literal[E.a, E.b]):
            expr = e1.name, e2.name, E.a.name
        """));
  }

  @TestFor(issues="PY-79204")
  @Test
  public void testInferParameterFromDecoratorNoReturnAnnotation() {
    RecursionManager.assertOnRecursionPrevention(py.get().getTestRootDisposable());
    doTest("int", """
      from typing import Callable

      def d(fn: Callable[[int], str]): ...

      @d
      def f(a):
          expr = a
      """);
  }

  @TestFor(issues="PY-79204")
  @Test
  public void testInferParameterFromDecoratorUntypedInnermostFallsBackToOuter() {
    RecursionManager.assertOnRecursionPrevention(py.get().getTestRootDisposable());
    doTest("int", """
      from collections.abc import Callable

      def transparent(fn): return fn

      def d(fn: Callable[[int], str]): ...

      @d
      @transparent
      def f(a):
          expr = a
      """);
  }

  @TestFor(issues="PY-79204")
  @Test
  public void testInferParameterFromDecoratorKnownDecoratorDoesNotOverrideSelf() {
    RecursionManager.assertOnRecursionPrevention(py.get().getTestRootDisposable());
    doTest("Self@A", """
      class A:
          @property
          def f(self):
              expr = self
      """);
  }

  @TestFor(issues="PY-12592")
  @Test
  public void testListLiteralSpreadType() {
    doTest("list[int]", """
      expr = [*[1]]
      """);
  }

  @TestFor(issues="PY-12592")
  @Test
  public void testStarTargetInTupleUnpackingType() {
    doTest("list[str]", """
      a = (1, "b")
      head, *tail = a
      expr = tail
      """);
  }

  @TestFor(issues="PY-12592")
  @Test
  public void testNestedTailTargetAfterStarInTupleUnpackingType() {
    doTest("Literal[\"b\"]", """
      a = (1, (2, "b"))
      head, *_, (_, end) = a
      expr = end
      """);
  }

  @TestFor(issues="PY-12592")
  @Test
  public void testNestedSequenceTargetInTupleUnpacking() {
    doTest("tuple[int, int]", """
      data = [[1, 2]]
      (x, y), = data
      expr = x, y
      """);
  }

  @TestFor(issues="PY-89352")
  @Test
  public void testHeadTypeInHomogeneousTupleStarTargetUnpacking() {
    doTest("int", """
      a: tuple[int, ...]
      head, *tail = a
      expr = head
      """);
  }

  @TestFor(issues="PY-89352")
  @Test
  public void testTailTypeInHomogeneousTupleStarTargetUnpacking() {
    doTest("list[int]", """
      a: tuple[int, ...]
      head, *tail = a
      expr = tail
      """);
  }

  @TestFor(issues = "PY-89956")
  @Test
  @RegistryKey(key = "python.use.better.control.flow.type.inference", value = "true")
  public void testLongDefUseChainStackOverflow() {
    String code = """
                  x = 0
                  """ + "x = x\n".repeat(3000) + """
                  expr = x
                  """;
    doTest("Literal[0]", code);
  }

  // PY-37275
  @TestFor(issues = "PY-37275")
  @Test
  public void testFunctoolsPartialPositionalBinding() {
    doTest("(b: str, c: float | int) -> bool", """
      import functools
      def foo(a: int, b: str, c: float) -> bool: ...
      expr = functools.partial(foo, 1)
      """);
  }

  // PY-37275
  @TestFor(issues = "PY-37275")
  @Test
  public void testFunctoolsPartialKeywordBinding() {
    doTest("(a: int, b: str) -> bool", """
      import functools
      def foo(a: int, b: str, c: float) -> bool: ...
      expr = functools.partial(foo, c=3.0)
      """);
  }

  // PY-37275
  @TestFor(issues = "PY-37275")
  @Test
  public void testFunctoolsPartialMixedBinding() {
    doTest("(b: str) -> bool", """
      import functools
      def foo(a: int, b: str, c: float) -> bool: ...
      expr = functools.partial(foo, 1, c=3.0)
      """);
  }

  // PY-37275
  @TestFor(issues = "PY-37275")
  @Test
  public void testFunctoolsPartialNoBoundArgs() {
    doTest("(a: int, b: str) -> bool", """
      import functools
      def foo(a: int, b: str) -> bool: ...
      expr = functools.partial(foo)
      """);
  }

  // PY-37275
  @TestFor(issues = "PY-37275")
  @Test
  public void testFunctoolsPartialAllBound() {
    doTest("() -> bool", """
      import functools
      def foo(a: int, b: str) -> bool: ...
      expr = functools.partial(foo, 1, "x")
      """);
  }

  // PY-37275
  @TestFor(issues = "PY-37275")
  @Test
  public void testFunctoolsPartialArgsPreservedAfterExplicitPositionalBinding() {
    doTest("(*args: int) -> None", """
      import functools
      def foo(*args: int) -> None: ...
      expr = functools.partial(foo, 1, 2)
      """);
  }

  // PY-37275
  @TestFor(issues = "PY-37275")
  @Test
  public void testFunctoolsPartialKwargsPreservedAfterExplicitKeywordBinding() {
    doTest("(**kwargs: str) -> None", """
      import functools
      def foo(**kwargs: str) -> None: ...
      expr = functools.partial(foo, a=1)
      """);
  }

  // PY-37275
  @TestFor(issues = "PY-37275")
  @Test
  public void testFunctoolsPartialOverBoundPositional() {
    doTest("() -> bool", """
      import functools
      def foo(a: int, b: str) -> bool: ...
      expr = functools.partial(foo, 1, "x", 99)
      """);
  }

  // PY-37275
  @TestFor(issues = "PY-37275")
  @Test
  public void testFunctoolsPartialExtraKeywordBound() {
    doTest("() -> bool", """
      import functools
      def foo(a: int, b: str) -> bool: ...
      expr = functools.partial(foo, a=1, b="x", extra="y")
      """);
  }

  // PY-37275
  @TestFor(issues = "PY-37275")
  @Test
  public void testFunctoolsPartialDoubleBinding() {
    doTest("(b: str) -> bool", """
      import functools
      def foo(a: int, b: str) -> bool: ...
      expr = functools.partial(foo, 1, a=5)
      """);
  }

  // PY-37275
  @TestFor(issues = "PY-37275")
  @Test
  public void testFunctoolsPartialKeywordOnly() {
    doTest("(*, k: bytes) -> None", """
      import functools
      def foo(s: str, *, k: bytes) -> None: ...
      expr = functools.partial(foo, "hello")
      """);
  }

  // PY-37275
  @TestFor(issues = "PY-37275")
  @Test
  public void testFunctoolsPartialKeywordOnlySeparatorCleanup() {
    doTest("() -> None", """
      import functools
      def foo(s: str, *, k: bytes) -> None: ...
      expr = functools.partial(foo, "hello", k=b"x")
      """);
  }

  // PY-37275
  @TestFor(issues = "PY-37275")
  @Test
  public void testFunctoolsPartialKwargsKeywordOnlySeparatorCleanup() {
    doTest("(**opts: str) -> None", """
      import functools
      def foo(*, k: bytes, **opts: str) -> None: ...
      expr = functools.partial(foo, k=b"x")
      """);
  }


  // PY-37275
  @TestFor(issues = "PY-37275")
  @Test
  public void testFunctoolsPartialPositionOnlySeparatorCleanup() {
    doTest("(s: str) -> None", """
      import functools
      def foo(x: int, /, s: str) -> None: ...
      expr = functools.partial(foo, 1)
      """);
  }

  // PY-37275
  @TestFor(issues = "PY-37275")
  @Test
  public void testFunctoolsPartialArgumentUnpackingDoesNotChangeSignature() {
    doTest("(x: int, /, s: str) -> None", """
      import functools
      def foo(x: int, /, s: str) -> None: ...
      def g(*args, **kwargs):
          expr = functools.partial(foo, *args, **kwargs)
      """);
  }

  // PY-37275 PY-89166
  @Test
  public void testFunctoolsPartialBindingImportedFromAnotherFile() {
    fixme("PY-89166 functools.partial is not supported in PSI stubs",
          AssertionFailedError.class,
          "Failed in TypeEvalContext(false, false, PyFile:aaa.py) context", () ->
            doMultiFileTest("(b: str) -> bool", """
              from mod import bound
              
              expr = bound
              """)
    );
  }

  // PY-37275
  @TestFor(issues = "PY-37275")
  @Test
  public void testFunctoolsPartialBoundMethod() {
    doTest("(y: str) -> bool", """
      import functools
      class Foo:
          def bar(self, x: int, y: str) -> bool: ...
      foo = Foo()
      expr = functools.partial(foo.bar, 1)
      """);
  }

  // PY-37275
  @TestFor(issues = "PY-37275")
  @Test
  public void testFunctoolsPartialUnboundMethod() {
    doTest("(y: str) -> bool", """
      import functools
      class Foo:
          def bar(self, x: int, y: str) -> bool: ...
      foo = Foo()
      expr = functools.partial(Foo.bar, foo, 1)
      """);
  }

  // PY-37275
  @TestFor(issues = "PY-37275")
  @Test
  public void testFunctoolsPartialClassMethod() {
    doTest("(y: str) -> bool", """
      import functools
      class Foo:
          @classmethod
          def bar(cls, x: int, y: str) -> bool: ...
      expr = functools.partial(Foo.bar, 1)
      """);
  }

  // PY-37275
  @TestFor(issues = "PY-37275")
  @Test
  public void testFunctoolsPartialClassMethodOnInstance() {
    doTest("(y: str) -> bool", """
      import functools
      class Foo:
          @classmethod
          def bar(cls, x: int, y: str) -> bool: ...
      foo = Foo()
      expr = functools.partial(foo.bar, 1)
      """);
  }


  // PY-37275
  @TestFor(issues = "PY-37275")
  @Test
  public void testFunctoolsPartialStaticMethod() {
    doTest("(y: str) -> bool", """
      import functools
      class Foo:
          @staticmethod
          def bar(x: int, y: str) -> bool: ...
      expr = functools.partial(Foo.bar, 1)
      """);
  }

  // PY-37275
  @TestFor(issues = "PY-37275")
  @Test
  public void testFunctoolsPartialStaticMethodOnInstance() {
    doTest("(y: str) -> bool", """
      import functools
      class Foo:
          @staticmethod
          def bar(x: int, y: str) -> bool: ...
      foo = Foo()
      expr = functools.partial(foo.bar, 1)
      """);
  }

  private void doTest(final String expectedType, final String text) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText(PythonFileType.INSTANCE, text);
    final PyExpression expr = ReadAction.computeBlocking(() -> myFixture.findElementByText("expr", PyExpression.class));
    assertExpressionType(expectedType, expr);
  }

  private void assertExpressionType(@NotNull String expectedType, @NotNull PyExpression expr) {
    final Project project = ReadAction.computeBlocking(() -> expr.getProject());
    final PsiFile containingFile = ReadAction.computeBlocking(() -> expr.getContainingFile());
    assertType(expectedType, expr, TypeEvalContext.codeAnalysis(project, containingFile));
    py.get().assertProjectFilesNotParsed(containingFile);
    assertType(expectedType, expr, TypeEvalContext.userInitiated(project, containingFile));
  }

  private void doMultiFileTest(@NotNull String expectedType, @NotNull String text) {
    py.get().getFixture().copyDirectoryToProject(TEST_DIRECTORY + py.get().getTestName(false), "");
    doTest(expectedType, text);
  }
}
