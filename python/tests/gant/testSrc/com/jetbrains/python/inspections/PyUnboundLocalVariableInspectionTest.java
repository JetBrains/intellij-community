/*
 * Copyright 2000-2016 JetBrains s.r.o.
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
package com.jetbrains.python.inspections;

import com.intellij.codeInsight.dataflow.DFALimitExceededException;
import com.intellij.idea.TestFor;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.PythonFileType;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.codeInsight.controlflow.ControlFlowCache;
import com.jetbrains.python.codeInsight.dataflow.scope.Scope;
import com.jetbrains.python.codeInsight.dataflow.scope.impl.ScopeImpl;
import com.jetbrains.python.fixtures.PyInspectionTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyReferenceExpression;
import com.jetbrains.python.psi.types.TypeEvalContext;
import org.junit.jupiter.api.Test;

import java.lang.ref.Reference;
import java.util.List;

import static com.jetbrains.python.fixtures.PyInspectionTestFixtures.pyInspectionFixture;
import static com.jetbrains.python.fixtures.PyTestFixture.fixme;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyUnboundLocalVariableInspection")
@Subsystems.Inspections
@Layers.Functional
public class PyUnboundLocalVariableInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyInspectionTestFixture> inspection =
    pyInspectionFixture(moduleFixture, PyUnboundLocalVariableInspection.class, List.of(), false);

  @Test
  public void testSimple() {
    inspection.get().doTest();
  }

  // PY-1138
  @Test
  public void testControlFlowInAssert() {
    inspection.get().doTest();
  }

  // PY-1176
  @Test
  public void testLocalFunctionAndVariable() {
    inspection.get().doTest();
  }

  // PY-1359
  @Test
  public void testUnboundLoopVariable() {
    inspection.get().doTest();
  }

  // PY-1408
  @Test
  public void testUnboundExceptAs() {
    inspection.get().doTest();
  }

  // PY-1434
  @Test
  public void testClassLevelSameName() {
    inspection.get().doTest();
  }

  // PY-1435
  @Test
  public void testInstanceFieldAndGlobal() {
    inspection.get().doTest();
  }

  // PY-3343
  @Test
  public void testUnboundVariableFunctionCall() {
    inspection.get().doTest();
  }

  // PY-3407
  @Test
  public void testUnboundNestedComprehension() {
    inspection.get().doTest();
  }

  // PY-3503
  @Test
  public void testControlFlowInTryExceptFinally() {
    inspection.get().doTest();
  }

  // PY-3550
  @Test
  public void testDefaultArgument() {
    inspection.get().doTest();
  }

  // PY-3583
  @Test
  public void testUnboundConditionalImport() {
    inspection.get().doTest();
  }

  // PY-3603
  @Test
  public void testUnboundNonLocal() {
    inspection.get().doTest();
  }

  // PY-3671
  @Test
  public void testUnboundConditionalImportAlias() {
    inspection.get().doTest();
  }

  // PY-3665
  @Test
  public void testUnboundConditionalImportQualified() {
    inspection.get().doTest();
  }

  // PY-3651
  @Test
  public void testUnboundAugmentedAssignment() {
    inspection.get().doTest();
  }

  // PY-3702
  @Test
  public void testSysExit() {
    inspection.get().doTest();
  }

  // PY-3895
  @Test
  public void testDecoratorAndParameter() {
    inspection.get().doTest();
  }

  // PY-4102
  @Test
  public void testDefinedInTryUsedAfter() {
    inspection.get().doTest();
  }

  // PY-4150
  @Test
  public void testParamAfterTryExcept() {
    inspection.get().doTest();
  }

  // PY-4151
  @Test
  public void testUnboundDefinedInTryUsedAfterExcept() {
    inspection.get().doTest();
  }

  // PY-4152
  @Test
  public void testDefinedInTryAndExcept() {
    inspection.get().doTest();
  }

  // PY-4157
  @Test
  public void testDefinedInTryElse() {
    inspection.get().doTest();
  }

  // PY-4197
  @Test
  public void testUnboundSwapStrUnicode() {
    inspection.get().doTest();
  }

  // PY-4229
  @Test
  public void testInstanceAttributeOutsideClass() {
    inspection.get().doTest();
  }

  // PY-4297
  @Test
  public void testOuterFunctionsAndSelfAttributes() {
    inspection.get().doTest();
  }

  // PY-4623
  @Test
  public void testBuiltinAndSelfAttribute() {
    inspection.get().doTest();
  }

  // PY-4609
  @Test
  public void testImplicitIfNotNone() {
    inspection.get().doTest();
  }

  // PY-4239
  @Test
  public void testForBreakElse() {
    inspection.get().doTest();
  }

  // PY-5592
  @Test
  public void testStarImportTopLevel() {
    inspection.get().doTest();
  }

  // PY-7966
  @Test
  public void testUseAfterWithAndRaise() {
    inspection.get().doTest();
  }

  // PY-13919
  @Test
  public void testRaiseInsideWith() {
    inspection.get().doTest();
  }

  // PY-16419, PY-26417
  @Test
  public void testExitPointInsideWith() {
    inspection.get().doTestByText(
      """
        class C(object):
            def __enter__(self):
                return self

            def __exit__(self, exc, value, traceback):
                return undefined

        def g1():
            raise Exception()

        def f1():
            with C():
                if undefined:
                    return g1()
                x = 2
            print(x) #pass

        def f2():
            with C():
                if undefined:
                    g1()
                x = 2
            print(x) #pass

        import contextlib
        from unittest import TestCase

        def f1():
            with contextlib.suppress(Exception):
                if undefined:
                    return g1()
                x = 2
            print(x) #pass

        class A(TestCase):
            def f2(self):
                with self.assertRaises(Exception):
                    if undefined:
                        g1()
                    x = 2
                print(x) #pass"""
    );
  }

  // PY-6114
  @Test
  public void testUnboundUnreachable() {
    inspection.get().doTest();
  }

  // PY-1177
  @Test
  public void testWhileTrueBreak() {
    inspection.get().doTest();
  }

  @Test
  public void testWhileOneBreak() {
    inspection.get().doTest();
  }

  // PY-14840
  // PY-22003
  @Test
  public void testPositiveIteration() {
    inspection.get().doTest();
  }

  @Test
  public void testTooLargeToAnalyze() {
    inspection.get().doTest();
  }

  @Test
  public void testForwardReferenceInAnnotationsWithFromFutureImportAnnotationsBefore314() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON313, () -> inspection.get().doTest());
  }

  // PY-80002
  @Test
  public void testForwardReferenceInAnnotationsInPython314() {
    inspection.get().doTest();
  }

  // PY-23003
  @Test
  public void testAccessInNestedLoop() {
    inspection.get().doTestByText(
      """
        for file in ['test_file']:
            for line in f:
                if a:
                    block = True
                elif <warning descr="Name 'block' can be undefined">block</warning> and b:
                    block = False
                else:
                    print(line)
            print(block)"""
    );
  }

  // PY-31834
  @Test
  public void testTargetIsTypeHintNotDefinition() {
    inspection.get().doTestByText("a: int\n" +
                 "print(<warning descr=\"Name 'a' can be undefined\">a</warning>)");
  }

  // PY-31834
  @Test
  public void testTargetWithoutAssignedValueButInitialized() {
    inspection.get().doTestByText("""
                   for var in range(10):
                       print(var)

                   with undefined as val:
                       print(val)""");
  }

  // PY-33886
  @Test
  public void testAssignmentExpressions() {
    inspection.get().doTestByText(
      """
        def foo():
            if any((comment := line).startswith('#') for line in lines):
                print("First comment:", comment)
            else:
                print("There are no comments")

            if all((nonblank := line).strip() == '' for line in lines):
                print("All lines are blank")
            else:
                print("First non-blank line:", nonblank)


        def bar():
            [(comment := line).startswith('#') for line in lines]
            print(<warning descr="Local variable 'comment' might be referenced before assignment">comment</warning>)


        def baz():
            while (line := input()) and any((first_digit := c).isdigit() for c in line):
                print(line, first_digit)


        def more():
            if (x := True) or (y := 'spam'):
                print(<warning descr="Local variable 'y' might be referenced before assignment">y</warning>)
        """
    );
  }
  
  // PY-46592
  @Test
  public void testUseParameterAfterDeletingAttribute() {
    inspection.get().doTestByText("""
        def func(foo, bar):
            del foo.bar
            print(bar)  # false positive
        """);
  }

  // PY-4537
  @Test
  public void testReferencedAfterDeletion() {
    inspection.get().doTest();
  }

  // PY-4537
  @Test
  public void testAfterDeletionByIndex() {
    inspection.get().doTest();
  }

  // PY-4537
  @Test
  public void testAfterDeletionBySlice() {
    inspection.get().doTest();
  }

  // PY-4537
  @Test
  public void testAfterDeletionGlobal() {
    inspection.get().doTest();
  }

  // PY-4537
  @Test
  public void testAfterDeletionNonLocal() {
    inspection.get().doTest();
  }

  // PY-4537
  @Test
  public void testConditionallyDeleted() {
    inspection.get().doTest();
  }

  // PY-39262
  @Test
  public void testAssignmentExpressionInsideAndInIf() {
    inspection.get().doTestByText("if undefined1 and (r := undefined2()):\n" +
                 "    print(r)");
  }

  // PY-39262
  @Test
  public void testAssignmentExpressionInsideBinaryInWhile() {
    inspection.get().doTestByText("while undefined1 and (r := undefined2()):\n" +
                 "    print(r)");

    inspection.get().doTestByText("while undefined1 or (r := undefined2()):\n" +
                 "    print(<warning descr=\"Name 'r' can be undefined\">r</warning>)");
  }

  // PY-48760
  @Test
  public void testCapturePatternNameUsedAfterMatchStatement() {
    inspection.get().doTest();
  }

  // PY-48760
  @Test
  public void testOrPatternAlternativesDefineDifferentNames() {
    inspection.get().doTest();
  }

  // PY-48760
  @Test
  public void testNameDefinedInCaseClauseBodyUsedAfterMatchStatement() {
    inspection.get().doTest();
  }

  // PY-7758
  @Test
  public void testVariableNotReportedAfterBuiltinExit() {
    inspection.get().doTest();
  }

  @Test
  public void testVariableReportedAfterNotBuiltinExit() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(), () -> {
      inspection.get().doTestByText("""
                     def foo(x):
                       exit = lambda : 1
                       if x:
                          y = 1
                       else:
                         exit()
                       print(<warning descr="Local variable 'y' might be referenced before assignment">y</warning>)
                     """);
    });
  }

  @Test
  public void testDoReportInFakeExit() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(), () -> {
      inspection.get().doTestByText("""
                     def foo(x):
                       exit = lambda : 1
                       if x:
                          y = 1
                       if not x:
                         exit()
                         print(<warning descr="Local variable 'y' might be referenced before assignment">y</warning>)
                     """);
    });
  }

  @Test
  public void testDoNoReportInUnreachableCode() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(), () -> {
      inspection.get().doTestByText("""
                     def foo(x):
                       if x:
                          y = 1
                       if not x:
                         exit()
                         print(y)
                     """);
    });
  }

  // PY-63357
  @Test
  public void testFunctionParameterAnnotatedWithReferenceToTypeParameter() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON312, () -> {
      inspection.get().doTestByText("""
                   def foo[T](x: T):
                       pass
                   """);
    });
  }

  // PY-80733
  @Test
  public void testTryExceptDoesNotRedirectBreak() {
    inspection.get().doTestByText("""
      while True:
          try:
              foo = could_raise()
          except IndexError:
              break
      
          print(foo)""");
  }

  // PY-80828
  @Test
  public void testNoUnboundTryWith() {
    inspection.get().doTestByText("""
      def check_access(test: str):
          try:
              with open(test, 'w+'):
                  pass
          except PermissionError:
              print(f"{test}")""");
  }

  // PY-83501
  @Test
  public void testExhaustiveIsInstanceChainNoUnboundWarning() {
    inspection.get().doTestByText("""
      def f(value: int | str) -> int:
          if isinstance(value, str):
              out = 1
          elif isinstance(value, int):
              out = 2
          return out
      """);
  }

  // PY-82876
  @Test
  public void testExhaustivePatternAssertNever() {
    inspection.get().doTestByText("""
      from enum import Enum
      from typing import assert_never

      class Direction(Enum):
          N = 0
          S = 1

      def foo(d: Direction):
          match d:
              case Direction.N:
                  y = 1
              case Direction.S:
                  y = 3
              case _:
                  assert_never(d)
          print(y)
      """);
  }

  // PY-82876
  @Test
  public void testExhaustivePatternAssertNeverMissingAssignmentInBranchWarns() {
    inspection.get().doTestByText("""
      from enum import Enum
      from typing import assert_never

      class D(Enum):
          A = 1
          B = 2

      def f(d: D):
          match d:
              case D.A:
                  y = 1
              case D.B:
                  pass
              case _:
                  assert_never(d)
          print(<warning descr="Local variable 'y' might be referenced before assignment">y</warning>)
      """);
  }

  // PY-82876
  @Test
  public void testExhaustivePatternDefaultBranchNoAssertNeverNoWarning() {
    inspection.get().doTestByText("""
      from enum import Enum

      class D(Enum):
          A = 1
          B = 2

      def f(d: D):
          match d:
              case D.A:
                  y = 1
              case D.B:
                  y = 2
              case _:
                  pass
          print(y)
      """);
  }

  // PY-82876
  @Test
  public void testExhaustivePatternAssertNeverUnionAlternativeNoWarning() {
    inspection.get().doTestByText("""
      from enum import Enum
      from typing import assert_never

      class D(Enum):
          A = 1
          B = 2

      def f(d: D):
          match d:
              case D.A | D.B:
                  y = 1
              case _:
                  assert_never(d)
          print(y)
      """);
  }

  @TestFor(issues = "PY-72253")
  @Test
  public void testExceptPartCallsAlwaysRaisingFunction() {
    inspection.get().doTestByText("""
      def handle_error():
          raise ValueError()

      def f(arg):
          try:
              result = int(arg)
          except ValueError:
              handle_error()
          print(result)
      """);
  }

  @TestFor(issues = "PY-92729")
  @Test
  public void testCallOfRaisingFunctionFromOtherFile() {
    inspection.get().getFixture().addFileToProject("other.py", RAISING_FUNCTION);
    inspection.get().doTestByText("""
      from other import fail

      def func(flag: bool) -> None:
          if flag:
              val = 1
          else:
              fail()
          print(<warning descr="Local variable 'val' might be referenced before assignment">val</warning>)
      """);
  }

  @SuppressWarnings("deprecation")
  @TestFor(issues = "PY-92729", classes = ScopeImpl.class)
  @Test
  public void testCallOfRaisingFunctionFromOtherFileAfterUserInitiatedQuery() throws DFALimitExceededException {
    CodeInsightTestFixture myFixture = inspection.get().getFixture();
    myFixture.addFileToProject("other.py", RAISING_FUNCTION);
    PyFile file = (PyFile)myFixture.configureByText(PythonFileType.INSTANCE, """
      from other import fail

      def func(flag: bool) -> None:
          if flag:
              val = 1
          else:
              fail()
          print(<caret>val)
      """);
    PyReferenceExpression read = ReadAction.computeBlocking(() -> PsiTreeUtil.getParentOfType(file.findElementAt(myFixture.getCaretOffset()), PyReferenceExpression.class));
    Scope scope = ReadAction.computeBlocking(() -> ControlFlowCache.getScope(file.findTopLevelFunction("func")));
    ReadAction.runBlocking(() -> scope.getDeclaredVariable(read, "val", TypeEvalContext.userInitiated(myFixture.getProject(), file)));

    myFixture.enableInspections(inspection.get().getInspectionClass());
    // javac cannot load the members of HighlightInfo in this module, so an info is matched by its text
    List<?> infos = myFixture.doHighlighting();
    // ControlFlowCache holds the scope by a soft reference
    Reference.reachabilityFence(scope);
    fixme("PY-92729 ScopeImpl caches the reaching definitions of the first context", AssertionError.class, "Highlighting: ", () -> {
      assertTrue(ContainerUtil.exists(
        infos, info -> info.toString().contains("Local variable 'val' might be referenced before assignment")), "Highlighting: " + infos);
    });
  }

  private static final String RAISING_FUNCTION = """
    def fail():
        raise RuntimeError()
    """;
}
