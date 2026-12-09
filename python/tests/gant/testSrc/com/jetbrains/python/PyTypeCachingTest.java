// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python;

import com.intellij.idea.TestFor;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Computable;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.testFramework.DumbModeTestUtils;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.RegistryKey;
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
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyElementGenerator;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyReferenceExpression;
import com.jetbrains.python.psi.PyStatement;
import com.jetbrains.python.psi.PyStatementList;
import com.jetbrains.python.psi.PyTargetExpression;
import com.jetbrains.python.psi.PyUtil;
import com.jetbrains.python.psi.impl.PyBuiltinCache;
import com.jetbrains.python.psi.types.PyBodyLocalFunctions;
import com.jetbrains.python.psi.types.PyType;
import com.jetbrains.python.psi.types.PyTypeChecker;
import com.jetbrains.python.psi.types.TaintTrackingCache;
import com.jetbrains.python.psi.types.TypeEvalConstraints;
import com.jetbrains.python.psi.types.TypeEvalContext;
import com.jetbrains.python.psi.types.TypeEvalContextCache;
import com.jetbrains.python.psi.types.TypeEvalContextCacheImpl;
import com.jetbrains.python.psi.types.TypeEvalContextImpl;
import kotlin.Unit;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import static com.jetbrains.python.fixtures.PyTestFixture.assertType;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/caching")
@Subsystems.CodeInsight
@Layers.Functional
public final class PyTypeCachingTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private static final TaintTrackingCache.CacheKey<String> TEST_CACHE_KEY =
    TaintTrackingCache.CacheKey.scoped("test", TaintTrackingCache.ElementRetention.WEAK);
  private static final TaintTrackingCache.CacheKey<String> OTHER_TEST_CACHE_KEY =
    new TaintTrackingCache.CacheKey<>("other test", TaintTrackingCache.ElementRetention.WEAK);
  private static final TaintTrackingCache.CacheKey<String> STATIC_TEST_CACHE_KEY =
    new TaintTrackingCache.CacheKey<>("static test", TaintTrackingCache.ElementRetention.WEAK);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/caching/");

  @Test
  public void testInspectionPassAfterUserInitiatedAction() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject("NonAnnotatedDefinitionInAnotherProjectFile", "");
    myFixture.configureFromTempProjectFile("a.py");

    // Here can be any action using TypeEvalContext with myAllowStubToAST==true
    PyTargetExpression argument = ReadAction.computeBlocking(() -> myFixture.findElementByText("x", PyTargetExpression.class));
    String argumentQuickDoc = ReadAction.computeBlocking(() -> new PythonDocumentationProvider().generateDoc(argument, argument));
    assertTrue(argumentQuickDoc.contains("<span style=\"color:#000000;\">Literal[&quot;foo&quot;]</span>"));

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
    assertTrue(argumentQuickDoc.contains("</span><span style=\"color:#000000;\">Literal[&quot;foo&quot;]</span>"));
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

  @TestFor(issues = "PY-80103")
  @Test
  public void testBodyLocalFunctionBodyChangeKeepsContextAndDropsBodyTypes() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    PsiFile file = myFixture.configureByText(PythonFileType.INSTANCE, """
      def function() -> int:
          value = 1
          return value
      """);
    PyTargetExpression value = ReadAction.computeBlocking(() -> myFixture.findElementByText("value", PyTargetExpression.class));
    PyExpression literal = ReadAction.computeBlocking(() -> myFixture.findElementByText("1", PyExpression.class));
    TypeEvalContext context = TypeEvalContext.userInitiated(myFixture.getProject(), file);
    assertType("Literal[1]", value, context);

    // The listener of the context cache counts on the thread of the write action
    Map<Counter, Long> counts = EdtTestUtil.runInEdtAndGet(() -> countOnCurrentThread(() -> replaceExpression(file, literal, "'changed'")));

    TypeEvalContext contextAfterChange = TypeEvalContext.userInitiated(myFixture.getProject(), file);
    assertSame(context, contextAfterChange);
    assertType("Literal[\"changed\"]", ReadAction.computeBlocking(() -> myFixture.findElementByText("value", PyTargetExpression.class)),
               contextAfterChange);
    assertEquals(Long.valueOf(0), counts.get(Counter.CONTEXT_FULL_INVALIDATIONS));
    assertTrue(counts.get(Counter.CONTEXT_SCOPED_INVALIDATIONS) > 0);
    assertTrue(counts.get(Counter.CONTEXT_DROPPED_ENTRIES) > 0);
  }

  @TestFor(issues = "PY-80103")
  @Test
  public void testOuterFunctionBodyChangeDropsNestedFunctionTypes() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    PsiFile file = myFixture.configureByText(PythonFileType.INSTANCE, """
      def outer() -> int:
          def inner() -> int:
              value = 1
              return value
          marker = 0
          return inner()
      """);
    PyTargetExpression value = ReadAction.computeBlocking(() -> myFixture.findElementByText("value", PyTargetExpression.class));
    PyExpression marker = ReadAction.computeBlocking(() -> myFixture.findElementByText("0", PyExpression.class));
    TypeEvalContext context = TypeEvalContext.userInitiated(myFixture.getProject(), file);
    assertType("Literal[1]", value, context);
    assertNotNull(ReadAction.computeBlocking(() -> context.getKnownType(value)));

    replaceExpressionPsi(myFixture.getProject(), marker, "2");

    assertSame(context, TypeEvalContext.userInitiated(myFixture.getProject(), file));
    assertNull(ReadAction.computeBlocking(() -> context.getKnownType(value)), "The type of the nested function is dropped");
  }

  @TestFor(issues = "PY-80103")
  @Test
  public void testChangeInOtherFunctionKeepsTypesOfBodyLocalFunction() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    PsiFile file = myFixture.configureByText(PythonFileType.INSTANCE, """
      def f() -> int:
          value = 1
          return value

      def g() -> int:
          return 2
      """);
    PyTargetExpression value = ReadAction.computeBlocking(() -> myFixture.findElementByText("value", PyTargetExpression.class));
    PyExpression literal = ReadAction.computeBlocking(() -> myFixture.findElementByText("2", PyExpression.class));
    TypeEvalContext context = TypeEvalContext.userInitiated(myFixture.getProject(), file);
    assertType("Literal[1]", value, context);

    replaceExpressionPsi(myFixture.getProject(), literal, "3");

    assertSame(context, TypeEvalContext.userInitiated(myFixture.getProject(), file));
    assertNotNull(ReadAction.computeBlocking(() -> context.getKnownType(value)), "The types of another function stay");
  }

  @TestFor(issues = "PY-80103")
  @Test
  public void testBodyLocalFunctionBodyChangeDropsContextWhenOptimizationIsDisabled() {
    Registry.get("python.type.eval.context.reuse.for.body.local.function.changes").setValue(false, py.get().getTestRootDisposable());
    assertContextDroppedAfterBodyEdit("""
      def function() -> int:
          value = 1
          return value
      """);
  }

  @TestFor(issues = "PY-80103")
  @Test
  public void testUnannotatedFunctionBodyChangeDropsContext() {
    assertContextDroppedAfterBodyEdit("""
      def function():
          return int(1)
      """);
  }

  @TestFor(issues = "PY-80103")
  @Test
  public void testNestedFunctionBodyChangeInUnannotatedOuterFunctionDropsContext() {
    assertContextDroppedAfterBodyEdit("""
      def outer():
          def inner() -> int:
              return 1
          return inner
      """);
  }

  @TestFor(issues = "PY-80103")
  @Test
  public void testAnnotatedMethodUsingAnnotatedSelfAttributeKeepsContext() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    PsiFile file = myFixture.configureByText(PythonFileType.INSTANCE, """
      class C:
          value: int = 0

          def method(self) -> int:
              return self.value + 1
    """);
    PyExpression literal = ReadAction.computeBlocking(() -> myFixture.findElementByText("1", PyExpression.class));
    TypeEvalContext context = TypeEvalContext.userInitiated(myFixture.getProject(), file);
    assertType("Literal[1]", literal, context);

    replaceExpression(file, literal, "2");

    assertSame(context, TypeEvalContext.userInitiated(myFixture.getProject(), file));
    assertType("Literal[2]", ReadAction.computeBlocking(() -> myFixture.findElementByText("2", PyExpression.class)), context);
  }

  @TestFor(issues = "PY-80103")
  @Test
  public void testMethodReadingUnannotatedSelfAttributeKeepsContext() {
    assertContextKeptAfterBodyEdit("""
      class C:
          def __init__(self) -> None:
              self.value = 0

          def method(self) -> int:
              return self.value + 1
      """);
  }

  @TestFor(issues = "PY-80103")
  @Test
  public void testMethodWritingInstanceAttributeDefinedInInitKeepsContext() {
    assertContextKeptAfterBodyEdit("""
      class C:
          def __init__(self) -> None:
              self.value = 0

          def method(instance) -> int:
              instance.value = 1
              return instance.value
      """);
  }

  @TestFor(issues = "PY-80103")
  @Test
  public void testMethodWritingInstanceAttributeDefinedInNewKeepsContext() {
    assertContextKeptAfterBodyEdit("""
      class C:
          def __new__(cls):
              cls.value = 0
              return super().__new__(cls)

          def method(self) -> int:
              self.value = 1
              return self.value
      """);
  }

  @TestFor(issues = "PY-80103")
  @Test
  public void testMethodWritingInferredInstanceAttributeDropsContext() {
    assertContextDroppedAfterBodyEdit("""
      class C:
          def method(self) -> int:
              self.value = 1
              return self.value
      """);
  }

  @TestFor(issues = "PY-80103")
  @Test
  public void testAnnotatedInstanceAttributeChangeInBodyLocalMethodMatchesFreshType() {
    assertTrue(assertReusedTypeMatchesFresh("""
      class C:
          def __init__(self) -> None:
              self.value = 0

          def method(self) -> None:
              self.value: int = 1

      def use(c: C) -> None:
          result = c.value
      """, "result", "self.value: int = 1", "self.value: str = 'a'", false), "The edit keeps the context");
  }

  @TestFor(issues = "PY-80103")
  @Test
  public void testAnnotatedInstanceAttributeChangeInBodyLocalMethodMatchesFreshTypeOfAnnotatedConstructorAttribute() {
    assertTrue(assertReusedTypeMatchesFresh("""
      class C:
          def __init__(self) -> None:
              self.value: int = 0

          def method(self) -> None:
              self.value: int = 1

      def use(c: C) -> None:
          result = c.value
      """, "result", "self.value: int = 1", "self.value: str = 'a'", false), "The edit keeps the context");
  }

  @TestFor(issues = "PY-80103")
  @Test
  public void testDecoratedFunctionBodyChangeMatchesFreshType() {
    assertTrue(assertReusedTypeMatchesFresh("""
      import functools

      @functools.cache
      def f() -> int:
          return 1

      def use() -> None:
          result = f()
      """, "result", "return 1", "return 'a'", false), "The edit keeps the context");
  }

  @TestFor(issues = "PY-80103")
  @Test
  public void testStaticMethodBodyChangeKeepsContext() {
    assertContextKeptAfterBodyEdit("""
      class C:
          @staticmethod
          def method() -> int:
              value = 1
              return value
      """);
  }

  @TestFor(issues = "PY-80103")
  @Test
  public void testSpecialMethodBodyChangeDropsContext() {
    assertContextDroppedAfterBodyEdit("""
      class C:
          def __str__(self) -> str:
              return str(1)
      """);
  }

  @TestFor(issues = "PY-80103")
  @Test
  public void testGlobalStatementInFunctionBodyDropsContext() {
    assertContextDroppedAfterBodyEdit("""
      def function() -> int:
          global value
          value = 1
          return value
      """);
  }

  @TestFor(issues = "PY-80103")
  @Test
  public void testAddedGlobalStatementDropsContext() {
    assertContextDroppedAfterAddingStatement("""
      value = 0

      def function() -> int:
          return 1
      """, "function", "global value");
  }

  @TestFor(issues = "PY-80103")
  @Test
  public void testAddedInstanceAttributeDropsContext() {
    assertContextDroppedAfterAddingStatement("""
      class C:
          def method(self) -> int:
              return 1
      """, "method", "self.added = 'changed'");
  }

  @TestFor(issues = "PY-80103")
  @Test
  public void testTypeCommentChangeUpdatesCallerType() {
    assertReusedTypeMatchesFresh("""
      def f():
          # type: () -> int
          return 1

      def g() -> None:
          result = f()
      """, "result", "-> int", "-> str", true);
  }

  @TestFor(issues = "PY-80103")
  @Test
  public void testBodyChangeOfFunctionWithUnannotatedParameterUpdatesForwardedParameterType() {
    assertReusedTypeMatchesFresh("""
      def g(y) -> None:
          y.foo()

      def f(x) -> None:
          g(x)
          result = x
      """, "result", "y.foo()", "str(y)", true);
  }

  @TestFor(issues = "PY-80103")
  @Test
  public void testAddedYieldUpdatesCallerTypeOfAsyncFunction() {
    assertReusedTypeMatchesFresh("""
      from typing import AsyncIterator

      async def ticks() -> AsyncIterator[int]:
          pass

      async def use() -> None:
          result = ticks()
      """, "result", "    pass", "    yield 1", true);
  }

  @TestFor(issues = "PY-80103")
  @Test
  public void testClassAttributeChangeInClassMethodUpdatesItsType() {
    assertReusedTypeMatchesFresh("""
      class C:
          def __init__(self) -> None:
              self.counter = 0

          @classmethod
          def reset(cls) -> None:
              cls.counter = 0

      def use() -> None:
          result = C.counter
      """, "result", "cls.counter = 0", "cls.counter = 'a'", true);
  }

  /**
   * On master, the type of an instance attribute comes from `__init__` when `__init__` assigns it. A body-local method that
   * assigns the attribute again relies on that rule. If the type becomes the union of all assignments (PY-89614), this
   * test fails and shows that the rule of {@link PyBodyLocalFunctions} must change too.
   */
  @TestFor(issues = {"PY-80103", "PY-89614"})
  @Test
  public void testInstanceAttributeChangeInBodyLocalMethodMatchesFreshType() {
    assertReusedTypeMatchesFresh("""
      class C:
          def __init__(self) -> None:
              self.x = 0

          def update(self) -> None:
              self.x = 1

      def use(c: C) -> None:
          result = c.x
      """, "result", "self.x = 1", "self.x = 'a'", false);
  }

  @TestFor(issues = "PY-80103")
  @Test
  public void testBodyLocalFunctionBodyChangeDropsCompletionContexts() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    PsiFile file = myFixture.configureByText(PythonFileType.INSTANCE, """
      def function() -> int:
          return 1
      """);
    TypeEvalContext completion =
      TypeEvalContext.codeCompletion(myFixture.getProject(), ReadAction.computeBlocking(() -> (PsiFile)file.copy()));
    TypeEvalContextCacheImpl cache = (TypeEvalContextCacheImpl)myFixture.getProject().getService(TypeEvalContextCache.class);
    assertTrue(cache.getCachedContexts().get("user").contains(completion));

    replaceExpression(file, ReadAction.computeBlocking(() -> myFixture.findElementByText("1", PyExpression.class)), "2");

    assertFalse(cache.getCachedContexts().get("user").contains(completion));
  }

  @TestFor(issues = "PY-80103")
  @Test
  public void testTopLevelPsiChangeDropsContext() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    PsiFile file = myFixture.configureByText(PythonFileType.INSTANCE, "value = 1\n");
    TypeEvalContext context = TypeEvalContext.userInitiated(myFixture.getProject(), file);
    PyStatement added = ReadAction.computeBlocking(() -> PyElementGenerator.getInstance(myFixture.getProject())
      .createFromText(LanguageLevel.getLatest(), PyStatement.class, "other = 2"));

    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
      file.add(added);
    });

    assertNotSame(context, TypeEvalContext.userInitiated(myFixture.getProject(), file));
  }

  @TestFor(issues = "PY-80103")
  @Test
  public void testTopLevelChangeInAnotherFileDropsContext() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    PsiFile file = myFixture.configureByText(PythonFileType.INSTANCE, "value = 1");
    TypeEvalContext context = TypeEvalContext.userInitiated(myFixture.getProject(), file);

    myFixture.addFileToProject("other.py", "other = 1");

    assertNotSame(context, TypeEvalContext.userInitiated(myFixture.getProject(), file));
  }

  @TestFor(issues = "PY-80103")
  @Test
  public void testDumbModeDropsContext() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    PsiFile file = myFixture.configureByText(PythonFileType.INSTANCE, "value = 1");
    TypeEvalContext context = TypeEvalContext.userInitiated(myFixture.getProject(), file);

    DumbModeTestUtils.runInDumbModeSynchronously(myFixture.getProject(), () -> {});

    assertNotSame(context, TypeEvalContext.userInitiated(myFixture.getProject(), file));
  }

  @TestFor(issues = "PY-80103")
  @Test
  public void testCachedValueSurvivesEditToUnrelatedFunctionButInvalidatesOnOwnAndGlobalEdits() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    // findElementByText finds the first match in the file, so the literals have one digit and are all different.
    PsiFile file = myFixture.configureByText(PythonFileType.INSTANCE, """
      top_level = 5

      def f() -> int:
          value = 7
          return value

      def g() -> int:
          marker = 9
          return marker
      """);
    PyStatementList body = ReadAction.computeBlocking(() -> myFixture.findElementByText("f", PyFunction.class).getStatementList());
    TypeEvalContext context = TypeEvalContext.userInitiated(myFixture.getProject(), file);
    int[] callCount = {0};
    Computable<String> computation = () -> {
      callCount[0]++;
      return "result";
    };

    assertEquals("result", cacheReturn(context, TEST_CACHE_KEY, body, computation));
    assertEquals(1, callCount[0]);
    assertEquals("result", cacheReturn(context, TEST_CACHE_KEY, body, computation));
    assertEquals(1, callCount[0]);

    // An edit in the body of g keeps the result of f.
    replaceExpression(file, ReadAction.computeBlocking(() -> myFixture.findElementByText("9", PyExpression.class)), "90");
    assertSame(context, TypeEvalContext.userInitiated(myFixture.getProject(), file));
    assertEquals("result", cacheReturn(context, TEST_CACHE_KEY, body, computation));
    assertEquals(1, callCount[0]);

    // An edit in the body of f drops the result of f.
    replaceExpression(file, ReadAction.computeBlocking(() -> myFixture.findElementByText("7", PyExpression.class)), "8");
    assertEquals("result", cacheReturn(context, TEST_CACHE_KEY, body, computation));
    assertEquals(2, callCount[0]);

    // An edit at the top level drops the context, and the new context computes the result again.
    replaceExpression(file, ReadAction.computeBlocking(() -> myFixture.findElementByText("5", PyExpression.class)), "6");
    TypeEvalContext newContext = TypeEvalContext.userInitiated(myFixture.getProject(), file);
    assertNotSame(context, newContext);
    assertEquals("result", cacheReturn(newContext, TEST_CACHE_KEY, body, computation));
    assertEquals(3, callCount[0]);
  }

  @TestFor(issues = "PY-80103")
  @Test
  public void testStaticCacheKeyIsDroppedOnBodyLocalFunctionChange() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    PsiFile file = myFixture.configureByText(PythonFileType.INSTANCE, """
      def function() -> int:
          value = 1
          return value
      """);
    PyStatementList body = ReadAction.computeBlocking(() -> myFixture.findElementByText("function", PyFunction.class).getStatementList());
    PyExpression literal = ReadAction.computeBlocking(() -> myFixture.findElementByText("1", PyExpression.class));
    TypeEvalContext context = TypeEvalContext.userInitiated(myFixture.getProject(), file);
    int[] callCount = {0};
    Computable<String> computation = () -> {
      callCount[0]++;
      return "result";
    };

    assertEquals("result", cacheReturn(context, STATIC_TEST_CACHE_KEY, body, computation));
    assertEquals(1, callCount[0]);

    replaceExpression(file, literal, "2");

    assertSame(context, TypeEvalContext.userInitiated(myFixture.getProject(), file));
    assertEquals("result", cacheReturn(context, STATIC_TEST_CACHE_KEY, body, computation));
    assertEquals(2, callCount[0]);
  }

  @TestFor(issues = "PY-80103")
  @Test
  public void testCachedValueOfLibraryAnchorGoesWithItsContext() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    PsiFile file = myFixture.configureByText(PythonFileType.INSTANCE, """
      top_level = 5
      """);
    PyClass intClass = ReadAction.computeBlocking(() -> PyBuiltinCache.getInstance(file).getClass("int"));
    assertNotNull(intClass);
    TypeEvalContext context = TypeEvalContext.userInitiated(myFixture.getProject(), file);
    int[] callCount = {0};
    Computable<String> computation = () -> {
      callCount[0]++;
      return "result";
    };

    assertEquals("result", cacheReturn(context, TEST_CACHE_KEY, intClass, computation));
    assertEquals(1, callCount[0]);

    // The new context is equal to the old one, but it must not see the result of the old one.
    replaceExpression(file, ReadAction.computeBlocking(() -> myFixture.findElementByText("5", PyExpression.class)), "6");
    TypeEvalContext newContext = TypeEvalContext.userInitiated(myFixture.getProject(), file);
    assertNotSame(context, newContext);
    assertEquals("result", cacheReturn(newContext, TEST_CACHE_KEY, intClass, computation));
    assertEquals(2, callCount[0]);
  }

  @TestFor(issues = "PY-80103")
  @Test
  public void testCachedValuesDoNotCollideAcrossDifferentKeys() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    PsiFile file = myFixture.configureByText(PythonFileType.INSTANCE, """
      def f():
          pass
      """);
    TypeEvalContext context = TypeEvalContext.userInitiated(myFixture.getProject(), file);
    PyFunction f = ReadAction.computeBlocking(() -> myFixture.findElementByText("f", PyFunction.class));
    int[] firstCallCount = {0};
    int[] secondCallCount = {0};
    Computable<String> firstComputation = () -> {
      firstCallCount[0]++;
      return "computed-A";
    };
    Computable<String> secondComputation = () -> {
      secondCallCount[0]++;
      return "computed-B";
    };

    assertEquals("computed-A", cacheReturn(context, TEST_CACHE_KEY, f, firstComputation));
    assertEquals("computed-B", cacheReturn(context, OTHER_TEST_CACHE_KEY, f, secondComputation));
    assertEquals("computed-A", cacheReturn(context, TEST_CACHE_KEY, f, firstComputation));
    assertEquals(1, firstCallCount[0]);
    assertEquals(1, secondCallCount[0]);
  }

  @TestFor(issues = "PY-80103")
  @Test
  public void testCachedValueAnchoredOnBodyLocalFunctionInvalidatesOnItsBodyEdit() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    PsiFile file = myFixture.configureByText(PythonFileType.INSTANCE, """
      def f() -> int:
          value = 7
          return value
      """);
    PyFunction f = ReadAction.computeBlocking(() -> myFixture.findElementByText("f", PyFunction.class));
    TypeEvalContext context = TypeEvalContext.userInitiated(myFixture.getProject(), file);
    int[] callCount = {0};
    Computable<String> computation = () -> {
      callCount[0]++;
      return "result";
    };

    assertEquals("result", cacheReturn(context, TEST_CACHE_KEY, f, computation));
    assertEquals(1, callCount[0]);

    replaceExpression(file, ReadAction.computeBlocking(() -> myFixture.findElementByText("7", PyExpression.class)), "8");
    assertSame(context, TypeEvalContext.userInitiated(myFixture.getProject(), file));
    assertEquals("result", cacheReturn(context, TEST_CACHE_KEY, f, computation));
    assertEquals(2, callCount[0]);
  }

  private static String cacheReturn(@NotNull TypeEvalContext context,
                                    @NotNull TaintTrackingCache.CacheKey<String> key,
                                    @NotNull PsiElement anchor,
                                    @NotNull Computable<String> computation) {
    return ReadAction.computeBlocking(() -> context.cacheReturn(key, anchor, "fallback", computation));
  }

  /**
   * Computes the type of the target [targetName] outside the edited function, makes the edit, and compares the type in the
   * reused context with the type in a fresh context.
   *
   * @return whether the edit keeps the context of the file
   */
  private boolean assertReusedTypeMatchesFresh(@NotNull String code, @NotNull String targetName, @NotNull String oldText,
                                               @NotNull String newText, boolean editChangesType) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    PsiFile file = myFixture.configureByText(PythonFileType.INSTANCE, code);
    String before = typeOfTarget(targetName, file);
    TypeEvalContext context = TypeEvalContext.userInitiated(myFixture.getProject(), file);

    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
      PyUtil.updateDocumentUnblockedAndCommitted(file, document -> {
        int offset = document.getText().indexOf(oldText);
        assertTrue(offset >= 0);
        document.replaceString(offset, offset + oldText.length(), newText);
      });
    });

    boolean contextKept = context == TypeEvalContext.userInitiated(myFixture.getProject(), file);
    String reused = typeOfTarget(targetName, file);
    EdtTestUtil.runInEdtAndWait(() -> PsiManager.getInstance(myFixture.getProject()).dropPsiCaches());
    String fresh = typeOfTarget(targetName, file);
    assertEquals(fresh, reused, "The reused context gives the type of a fresh context");
    if (editChangesType) {
      assertNotEquals(before, fresh, "The edit changes the type, else the test checks nothing");
    }
    return contextKept;
  }

  private @NotNull String typeOfTarget(@NotNull String targetName, @NotNull PsiFile file) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    return ReadAction.computeBlocking(() -> {
      TypeEvalContext context = TypeEvalContext.userInitiated(myFixture.getProject(), file);
      PyTargetExpression target = myFixture.findElementByText(targetName, PyTargetExpression.class);
      return PythonDocumentationProvider.getTypeName(context.getType(target), context);
    });
  }

  private void assertContextKeptAfterBodyEdit(@NotNull String code) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    PsiFile file = myFixture.configureByText(PythonFileType.INSTANCE, code);
    PyExpression literal = ReadAction.computeBlocking(() -> myFixture.findElementByText("1", PyExpression.class));
    TypeEvalContext context = TypeEvalContext.userInitiated(myFixture.getProject(), file);

    replaceExpression(file, literal, "2");

    assertSame(context, TypeEvalContext.userInitiated(myFixture.getProject(), file));
  }

  private void assertContextDroppedAfterBodyEdit(@NotNull String code) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    PsiFile file = myFixture.configureByText(PythonFileType.INSTANCE, code);
    PyExpression literal = ReadAction.computeBlocking(() -> myFixture.findElementByText("1", PyExpression.class));
    TypeEvalContext context = TypeEvalContext.userInitiated(myFixture.getProject(), file);

    replaceExpression(file, literal, "2");

    assertNotSame(context, TypeEvalContext.userInitiated(myFixture.getProject(), file));
  }

  /**
   * Adds [statement] at the end of the body of [functionName] as one PSI change. The function is body-local before the change,
   * so only the check after the change can see the static side effect that the statement adds.
   */
  private void assertContextDroppedAfterAddingStatement(@NotNull String code, @NotNull String functionName, @NotNull String statement) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    PsiFile file = myFixture.configureByText(PythonFileType.INSTANCE, code);
    PyFunction function = ReadAction.computeBlocking(() -> myFixture.findElementByText(functionName, PyFunction.class));
    assertTrue(ReadAction.computeBlocking(() -> PyBodyLocalFunctions.isBodyLocal(function)));
    TypeEvalContext context = TypeEvalContext.userInitiated(myFixture.getProject(), file);
    PyStatement added = ReadAction.computeBlocking(() -> PyElementGenerator.getInstance(myFixture.getProject())
      .createFromText(LanguageLevel.getLatest(), PyStatement.class, statement));

    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
      function.getStatementList().add(added);
    });

    assertFalse(ReadAction.computeBlocking(() -> PyBodyLocalFunctions.isBodyLocal(function)));
    assertNotSame(context, TypeEvalContext.userInitiated(myFixture.getProject(), file));
  }

  private static void replaceExpression(PsiFile file, PyExpression expression, String replacement) {
    WriteCommandAction.runWriteCommandAction(file.getProject(), () -> {
      PyUtil.updateDocumentUnblockedAndCommitted(file, document -> {
        document.replaceString(expression.getTextOffset(), expression.getTextRange().getEndOffset(), replacement);
      });
    });
  }

  /** Replaces [expression] as one PSI change, so the PSI of the rest of the file stays valid. */
  private static void replaceExpressionPsi(Project project, PyExpression expression, String replacement) {
    PyExpression newExpression = ReadAction.computeBlocking(
      () -> PyElementGenerator.getInstance(project).createExpressionFromText(LanguageLevel.getLatest(), replacement));
    WriteCommandAction.runWriteCommandAction(project, () -> {
      expression.replace(newExpression);
    });
  }

  private static @NotNull Map<Counter, Long> countOnCurrentThread(@NotNull Runnable action) {
    return PyCodeInsightCounters.countOnCurrentThread(() -> {
      action.run();
      return Unit.INSTANCE;
    });
  }

  // A cache keyed by a context, such as PyUtil.getParameterizedCachedValue, puts the contexts of one hash code in one bin
  @TestFor(issues = "PY-91903", classes = TypeEvalContextImpl.AssumptionContext.class)
  @Test
  @RegistryKey(key = "python.use.better.control.flow.type.inference", value = "true")
  public void testAssumptionContextsWithSameConstraintsHaveDistinctHashCodes() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final PyFile file = (PyFile)myFixture.configureByText("a.py", "x = 1");
    ReadAction.runBlocking(() -> {
      final PyTargetExpression x = file.findTopLevelAttribute("x");
      final TypeEvalContextImpl context = (TypeEvalContextImpl)TypeEvalContext.codeAnalysis(file.getProject(), file);
      final PyType type = context.getType(x);
      final List<TypeEvalContext> assumptionContexts = IntStream.range(0, 16)
        .mapToObj(i -> context.assumeType(x, type, assumptionContext -> assumptionContext))
        .toList();
      for (TypeEvalContext assumptionContext : assumptionContexts) {
        assertInstanceOf(TypeEvalContextImpl.AssumptionContext.class, assumptionContext);
        assertEquals(context.getConstraints(), ((TypeEvalContextImpl)assumptionContext).getConstraints());
      }
      assertEquals(assumptionContexts.size(), Set.copyOf(assumptionContexts).size(), "Each assumption context equals only itself");
      assertEquals(assumptionContexts.size(), assumptionContexts.stream().map(Object::hashCode).distinct().count(),
                   "Each assumption context has its own hash code");
    });
  }
}
