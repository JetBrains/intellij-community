/*
 * Copyright 2000-2013 JetBrains s.r.o.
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

import com.intellij.idea.TestFor;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyInspectionTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.jetbrains.python.fixtures.PyInspectionTestFixtures.pyInspectionFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyUnreachableCodeInspection")
@Subsystems.Inspections
@Layers.Functional
public class PyUnreachableCodeInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyInspectionTestFixture> inspection =
    pyInspectionFixture(moduleFixture, PyUnreachableCodeInspection.class, List.of(), false);

  // All previous unreachable tests, feel free to split them
  @Test
  public void testUnreachable() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON26, () -> inspection.get().doTest());
  }
  
  // PY-83237
  @Test
  public void testIrrefutablePatternWithGuardCondition() {
    inspection.get().doTestByText("""
def foo(x):
    match x:
        case _ if x.isdigit():
            print(2)
        case _:
            print("reachable")
    print("reachable")
                   """);
  }

  // PY-81676
  @Test
  public void testUnreachableBranchesAreStillConnected() {
    // This test ensures that the unreachable branch still
    // has some edges to and from the main CFG, which allows us
    // to make an exception for assert_never or assert False
    inspection.get().doTestByText("""
from typing import assert_never

if False:
    <warning descr="This code is unreachable">print("actually unreachable")
    print("actually unreachable")</warning>

if False:
    assert False
    <warning descr="This code is unreachable">print("actually unreachable")</warning>
    <warning descr="This code is unreachable">print("actually unreachable")</warning>

def f(obj: int) -> None:
    match scalar:
        case <error descr="Pattern makes remaining case clauses unreachable">x</error>:
            print("everything")
        case <error descr="Pattern makes remaining case clauses unreachable">_</error>:
            <warning descr="This code is unreachable">print("actually unreachable")
            print("actually unreachable")</warning>
        case _ as unreachable:
            assert_never(unreachable)
            <warning descr="This code is unreachable">print("actually unreachable")</warning>
            <warning descr="This code is unreachable">print("actually unreachable")</warning>
                   """);
  }

  // PY-82712
  @Test
  public void testIfInsideTryExcept() {
    inspection.get().doTestByText("""
try:
    if a==1:
        print(0)
    else:
        print(1)
finally:
    print(2)
print("Reachable")
                   """);
  }

  // PY-81608
  @Test
  public void testWhileInsideTryExcept() {
    inspection.get().doTestByText("""
try:
    x = True
    while x and not condition():
        print('a')
        x = False
finally:
    print('b')
print('Reachable')
                   """);
  }

  // PY-81482
  @Test
  public void testTryAssertFinally() {
    inspection.get().doTestByText("""
try:
    assert True
finally:
    pass
print('Reachable')
                   """);
  }

  // PY-83344
  @Test
  public void testUnreachableWithLangLevel() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON310, () -> inspection.get().doTestByText(
      """
        import sys

        if sys.version_info < (2, 7):
            print("Unreachable")
        
        if sys.version_info > (3, 11):
            print("Unreachable")
        
        if sys.version_info < (3,) or sys.version_info >= (3, 11):
            print("Unreachable")
        """
    ));
  }

  // PY-81947
  @Test
  public void testAnyOrNoneAfterIsNotNoneCast(){
    inspection.get().doTestByText("""
def func(x: Any | None = None):
    if x is not None:
        print("foo")
                   """);
  }
  
  // PY-82707
  @Test
  public void testClassInheritingFromAny() {
    inspection.get().doTestByText("""
from typing import Any

class A(Any): ...

a = A()
if a is not None:
    print("hi")  # reachable

match a:
    case int():
        print()
    case str():
        print()  # reachable
                   """);
  }

  // PY-81729
  @Test
  public void testTypeVarOrNoneAfterIsNotNoneCast(){
    inspection.get().doTestByText("""
def func[T](x: T | None = None) -> T | None:
    if x is not None:
        print("foo")
    return x
                   """);
  }

  // PY-81674
  @Test
  public void testFinallyEarlyExit() {
    inspection.get().doTestByText("""
def f():
    try:
        print("Hello, world!")
    finally:
        assert False
        <warning descr="This code is unreachable">print("Goodbye, world!")</warning>
        
    <warning descr="This code is unreachable">print("This is unreachable")</warning>
                   """);
  }
  
  // PY-81676
  @Test
  public void testTerminatingInBranch() {
    inspection.get().doTestByText("""
from enum import Enum
from typing import assert_never

class Foo(Enum):
    A = 0
    B = 1

def f1(foo: Foo) -> None:
    if foo is Foo.A:
        ...
    elif foo is Foo.B:
        ...
    else:
        assert_never(foo)
        <warning descr="This code is unreachable">print("unreachable");</warning>

def f2(foo: Foo) -> None:
    match foo:
        case Foo.A:
            ...
        case Foo.B:
            ...
        case _:
            assert_never(foo)
            <warning descr="This code is unreachable">print("unreachable");</warning>
                   """);
  }
  
  // PY-81674
  @Test
  public void testConsecutiveTerminating() {
    inspection.get().doTestByText("""
def f1():
    exit()
    <warning descr="This code is unreachable">raise Exception()</warning>
    <warning descr="This code is unreachable">print("unreachable")</warning>
    <warning descr="This code is unreachable">assert False</warning>
    
def f2():
    raise Exception()
    <warning descr="This code is unreachable">assert False</warning>
    <warning descr="This code is unreachable">print("unreachable")</warning>
    <warning descr="This code is unreachable">exit()</warning>
    
def f3():
    assert False
    <warning descr="This code is unreachable">exit()</warning>
    <warning descr="This code is unreachable">print("unreachable")</warning>
    <warning descr="This code is unreachable">raise Exception()</warning>
                   """);
  }

  // PY-81674
  @Test
  public void testNoNestedWarnings() {
    inspection.get().doTestByText("""
from enum import Enum

class Foo(Enum):
    A = 0
    B = 1

print(exit())

<warning descr="This code is unreachable">def unreachable(foo: Foo) -> None:
    if foo is Foo.A:
        ...
    elif foo is Foo.B:
        ...
    else:
        print("also unreachable")</warning>
                   """);
  }

  // PY-81593
  @Test
  public void testReachabilityLogicalOperatorChaining() {
    inspection.get().doTestByText("""
def react(char1: str, char2: str) -> bool:
    return char1 != char2 and char1.lower() == char2.lower()
    #                         ^^^^^ Reachable
                   """);
  }

  // PY-81593
  @Test
  public void testReachabilityInLoopWithImplicitTypeNarrowing() {
    inspection.get().doTestByText("""
class Dot:
    def __init__(self):
        self.closest: int | None = None

def largest_area(dots: list[Dot]) -> int:
    for dot in dots:
        if dot.closest is None:
            continue
        print("reachable")

    return 42
                   """);
  }
  
  // PY-79986
  @Test
  public void testForInsideFinally() {
    inspection.get().doTestByText("""
def bar():
    try:
        return
    finally:
        for i in range(10):
            print("reachable")
                   """);
  }

  // TODO: Test pattern matching more when we have Never type
  // PY-79770
  @Test
  public void testBasicPatternMatching() {
    inspection.get().doTestByText("""
def foo(param: int) -> int:
    match param:
        case _:
            return 41
                   """);
  }
  
  // PY-80471
  @Test
  public void testIfTrueForLoop() {
    inspection.get().doTestByText("""
if True:
    for i in []:
        pass
else:
    <warning descr="This code is unreachable">print("unreachable")</warning>
                   """);
  }

  // PY-80471
  @Test
  public void testIfTrueWhileLoop() {
    inspection.get().doTestByText("""
if True:
    while expr:
        break
else:
    <warning descr="This code is unreachable">print("unreachable")</warning>
                   """);
  }

  // PY-51564
  @Test
  public void testWithNotContext() {
    inspection.get().doTestByText("""
class NotContext:
    pass

def no_context():
    with NotContext():
        raise ValueError("Something went wrong")
    <warning descr="This code is unreachable">print("unreachable")</warning>
    """);
  }

  // PY-51564
  @Test
  public void testWithContextlibUnittest() {
    inspection.get().doTestByText("""
import contextlib
from contextlib import suppress
from unittest import TestCase

def cl():
    with suppress(Exception):
        raise ValueError("Something went wrong")
    print("reachable")
    
class A(TestCase):
    def f(self):
        with self.assertRaises(Exception):
            raise ValueError("Something went wrong")
        print("reachable")
    """);
  }

  // PY-51564
  @Test
  public void testWith() {
    inspection.get().doTestByText(
      """
from typing import Literal

class Suppress:
    def __enter__(self): ...
    def __exit__(self, exc_type, exc_value, traceback) -> bool: ...

class Suppress2:
    def __enter__(self): ...
    def __exit__(self, exc_type, exc_value, traceback) -> Literal[True]: ...

class NoSuppress:
    def __enter__(self): ...
    def __exit__(self, exc_type, exc_value, traceback) -> bool | None: ...

class NoSuppress2:
    def __enter__(self): ...
    def __exit__(self, exc_type, exc_value, traceback) -> Literal[False]: ...

def sup(b):
    with Suppress():
        a = 42
        raise ValueError("Something went wrong")
    print("reachable")
    
    with Suppress():
        assert b
        a = 42
        assert False
    print("reachable")

def sup2(b):
    with Suppress2():
        a = 42
        raise ValueError("Something went wrong")
    print("reachable")
    
    with Suppress2():
        assert b
        a = 42
        assert False
    print("reachable")

def nosupRaise(b):
    with NoSuppress():
        a = 42
        raise ValueError("Something went wrong")
    <warning descr="This code is unreachable">print("unreachable")</warning>
    
def nosupAssert(b):
    with NoSuppress():
        assert b
        a = 42
        assert False
    <warning descr="This code is unreachable">print("unreachable")</warning>

def nosup2Raise(b):
    with NoSuppress2():
        a = 42
        raise ValueError("Something went wrong")
    <warning descr="This code is unreachable">print("unreachable")</warning>
    
def nosup2Assert(b):
    with NoSuppress2():
        assert b
        a = 42
        assert False
    <warning descr="This code is unreachable">print("unreachable")</warning>
        """
    );
  }

  // PY-51564
  @Test
  public void testMiltipleWith() {
    inspection.get().doTestByText("""
import contextlib

@contextlib.contextmanager
def raising_exception_in_enter(p):
    if p:
        raise Exception
    yield


def f():
    with contextlib.suppress(Exception):
        return
    <warning descr="This code is unreachable">print("Unreachable")</warning>

def f2(p):
    with contextlib.suppress(Exception):
        with raising_exception_in_enter(p):
            return
    print("Reachable")


def f3(p):
    with contextlib.suppress(Exception), raising_exception_in_enter(p):
        return
    print("Reachable")
                   """);
  }

  // PY-51564
  @Test
  public void testAsyncWith() {
    inspection.get().doTestByText("""
class AsyncSuppress:
    async def __aenter__(self): ...
    async def __aexit__(self, exc_type, exc_value, traceback) -> bool: ...

class AsyncNoSuppress:
    async def __aenter__(self): ...
    async def __aexit__(self, exc_type, exc_value, traceback) -> bool | None: ...

async def sup(b):
    async with AsyncSuppress():
        a = 42
        raise ValueError("Something went wrong")
    print("reachable")
    
    async with AsyncSuppress():
        assert b
        a = 42
        assert False
    print("reachable")

async def nosupRaise(b):
    async with AsyncNoSuppress():
        a = 42
        raise ValueError("Something went wrong")
    <warning descr="This code is unreachable">print("unreachable")</warning>
    
async def nosupAssertFalse(b):
    async with AsyncNoSuppress():
        assert b
        a = 42
        assert False
    <warning descr="This code is unreachable">print("unreachable")</warning>
    """);
  }

  // PY-25974
  @Test
  public void testExprOrSysExitAssignedToVar() {
    inspection.get().doTest();
  }

  @Test
  public void testWhileTrue() {
    inspection.get().doTestByText(
      """
        while True:
            pass
        <warning descr="This code is unreachable">print()</warning>
        """
    );
  }

  // PY-22184
  @Test
  public void testWhileTrueTryBreakFinally() {
    inspection.get().doTest();
  }

  // PY-24750
  @Test
  public void testIfFalse() {
    inspection.get().doTestByText(
      """
        if False:
            <warning descr="This code is unreachable">a = 1
            a1 = 1</warning>

        if False:
            <warning descr="This code is unreachable">b = 1
            b1 = 1</warning>
        else:
            pass

        if False:
            <warning descr="This code is unreachable">c = 1
            c1 = 1</warning>
        elif d:
            pass
        else:
            pass
        """
    );
  }

  // PY-24750
  @Test
  public void testIfTrue() {
    inspection.get().doTestByText(
      """
        if True:
            pass

        if True:
            pass
        else:
            <warning descr="This code is unreachable">b = 1
            b1 = 1</warning>

        if True:
            pass
        elif c:
            <warning descr="This code is unreachable">d = 1
            d1 = 1</warning>
        else:
            <warning descr="This code is unreachable">e = 1
            e1 = 1</warning>
        """
    );
  }

  // PY-24750
  @Test
  public void testIfElifTrue() {
    inspection.get().doTestByText(
      """
        if c:
            pass
        elif True:
            pass

        if d:
            pass
        elif True:
            pass
        else:
            <warning descr="This code is unreachable">e = 1
            f = 2</warning>
        """
    );
  }

  // PY-24750
  @Test
  public void testIfElifFalse() {
    inspection.get().doTestByText(
      """
        if c:
            pass
        elif False:
            <warning descr="This code is unreachable">a = 1
            a1 = 1</warning>

        if d:
            pass
        elif False:
            <warning descr="This code is unreachable">b = 1
            b1 = 1</warning>
        else:
            pass"""
    );
  }

  // PY-28972
  @Test
  public void testWhileTrueElse() {
    inspection.get().doTestByText(
      """
        while True:
            pass
        else:
            <warning descr="This code is unreachable">print("ok")</warning>"""
    );
  }

  // PY-29435
  @Test
  public void testNoInspectionIfDunderDebug() {
    inspection.get().doTestByText(
      """
        if __debug__:
            print('why not?')
        else:
            x = 42"""
    );
  }

  // PY-29767
  @Test
  public void testContinueInPositiveIterationWithExitPoint() {
    inspection.get().doTestByText(
      """
        import sys

        for s in "abc":
            if len(s) == 1:
                continue
            sys.exit(0)
        raise Exception("the end")"""
    );
  }

  // PY-83625
  @Test
  public void testNoUnreachableAfterIsBetweenLiteralUnionVariables() {
    inspection.get().doTestByText(
      """
        from typing import Literal

        Value = Literal[1, 2]

        def f(t: Value, data: list[Value]):
            for item in data:
                if item is t:
                    return
                print("reachable")"""
    );
  }

  // PY-48760
  @Test
  public void testContinueInCaseClause() {
    inspection.get().doTest();
  }

  // PY-48760
  @Test
  public void testBreakInCaseClause() {
    inspection.get().doTest();
  }

  // PY-48760
  @Test
  public void testReturnInCaseClause() {
    inspection.get().doTest();
  }

  // PY-48760
  @Test
  public void testUnreachablePatternAfterIrrefutableCaseClause() {
    inspection.get().doTest();
  }

  // PY-48760
  @Test
  public void testUnreachablePatternAfterIrrefutableOrPatternAlternative() {
    inspection.get().doTest();
  }

  // PY-7758
  @Test
  public void testUnreachableCodeReportedAfterBuiltinExit() {
    inspection.get().doTest();
  }

  // PY-23859
  @Test
  public void testUnreachableCodeReportedAfterSelfFail() {
    inspection.get().doTest();
  }

  // PY-24273
  @Test
  public void testUnreachableCodeReportedAfterNoReturnFunction() {
    inspection.get().doTest();
  }

  @Test
  public void testUnreachableCodeReportedAfterNoReturnWithQuotesFunction() {
    inspection.get().doTest();
  }

  // PY-24273
  @Test
  public void testUnreachableCodeReportedAfterImportedNoReturnFunction() {
    inspection.get().doMultiFileTest();
  }

  @Test
  public void testUnreachableCodeReportedNoReturnInClassMember() {
    inspection.get().doMultiFileTest();
  }

  // PY-53703
  @Test
  public void testUnreachableCodeReportedAfterNever() {
    inspection.get().runWithLanguageLevel(LanguageLevel.getLatest(), () -> {
      inspection.get().doTest();
    });
  }

  @TestFor(issues = "PY-72253")
  @Test
  public void testUnreachableCodeReportedAfterUnannotatedAlwaysRaisingFunction() {
    inspection.get().doTestByText(
      """
        import sys

        def raise_error():
            raise ValueError()

        def exit_program():
            print("exiting")
            sys.exit(1)

        def loop_forever():
            while True:
                pass

        def f1():
            raise_error()
            <warning descr="This code is unreachable">print("unreachable")</warning>

        def f2():
            exit_program()
            <warning descr="This code is unreachable">print("unreachable")</warning>

        def f3():
            loop_forever()
            <warning descr="This code is unreachable">print("unreachable")</warning>"""
    );
  }

  @TestFor(issues = "PY-72253")
  @Test
  public void testNoUnreachableCodeAfterUnannotatedFunctionThatCanReturn() {
    inspection.get().doTestByText(
      """
        def raise_conditionally(x):
            if x:
                raise ValueError()

        def raise_and_catch():
            try:
                raise ValueError()
            except ValueError:
                pass

        def f1(x):
            raise_conditionally(x)
            print("reachable")

        def f2():
            raise_and_catch()
            print("reachable")"""
    );
  }

  @TestFor(issues = "PY-72253")
  @Test
  public void testNoUnreachableCodeAfterCallThatDoesNotRunRaisingBody() {
    inspection.get().doTestByText(
      """
        import abc

        def generator():
            raise ValueError()
            <warning descr="This code is unreachable">yield 1</warning>

        async def coroutine():
            raise ValueError()

        def decorator(func):
            return func

        @decorator
        def decorated():
            raise ValueError()

        class Base(abc.ABC):
            def not_implemented(self):
                \"""Subclasses override it.\"""
                raise NotImplementedError()

            @abc.abstractmethod
            def abstract(self):
                raise ValueError()

            def f(self):
                self.not_implemented()
                self.abstract()
                print("reachable")

        def f():
            generator()
            coroutine()
            decorated()
            print("reachable")"""
    );
  }

  // Only the body of a direct callee is inspected, so recursion between functions does not make the analysis loop.
  @TestFor(issues = "PY-72253")
  @Test
  public void testNoUnreachableCodeAfterIndirectlyRaisingFunction() {
    inspection.get().doTestByText(
      """
        def raise_error():
            raise ValueError()

        def call_raise_error():
            raise_error()

        def ping():
            pong()

        def pong():
            ping()

        def f():
            call_raise_error()
            ping()
            print("reachable")"""
    );
  }

  // PY-50642
  @Test
  public void testTypeChecking() {
    inspection.get().doTestByText(
      """
        from typing import TYPE_CHECKING
        
        if TYPE_CHECKING:
            x: int = 1
        else:
            x: str = "ab"
        
        if not TYPE_CHECKING:
            y: list[int] = [1, 2]
        else:
            y: list[str] = ['a', 'b']"""
    );
  }

  /**
   * The suppression half, and on its own it asserts nothing: before the fix the compound condition could not be
   * evaluated at all, so nothing was unreachable and no warning was reported either. Keep it paired with
   * {@link #testShortCircuitedConditionIsReportedUnreachable()}, which is the half that discriminates.
   */
  @TestFor(issues="PY-85200")
  @Test
  public void testTypeCheckingCompoundCondition() {
    inspection.get().doTestByText(
      """
        from typing import TYPE_CHECKING

        def use_extensions() -> bool: ...

        if TYPE_CHECKING or not use_extensions():
            x: int = 1
        else:
            x: str = "ab"

        if not TYPE_CHECKING and use_extensions():
            y: list[int] = [1, 2]
        else:
            y: list[str] = ['a', 'b']"""
    );
  }

  /**
   * The reporting half: the same short-circuit with no {@code TYPE_CHECKING}, so the dead branch is dead for
   * everyone and the warning is owed. Fails without the fix. {@code PyEvaluatorTest} (`boolean short circuit`)
   * covers the evaluator; this covers the inspection consuming its result.
   */
  @TestFor(issues="PY-85200")
  @Test
  public void testShortCircuitedConditionIsReportedUnreachable() {
    inspection.get().doTestByText(
      """
        def use_extensions() -> bool: ...

        if False and use_extensions():
            <warning descr="This code is unreachable">print("never runs")</warning>

        if True or use_extensions():
            print("always runs")
        else:
            <warning descr="This code is unreachable">print("never runs either")</warning>"""
    );
  }

  @TestFor(issues = "PY-93846")
  @Test
  public void testFloorDivisionByZeroInCondition() {
    inspection.get().doTestByText(
      """
        if 1 // 0:
            print("maybe")
        print("always")"""
    );
  }

  @TestFor(issues = "PY-93846")
  @Test
  public void testFloorDivisionOfNegativeNumberInCondition() {
    inspection.get().doTestByText(
      """
        if -7 // 2 == -4:
            print("always")
        else:
            <warning descr="This code is unreachable">print("never")</warning>"""
    );
  }

  @TestFor(issues = "PY-93848")
  @Test
  public void testStrMethodInCondition() {
    inspection.get().doTestByText(
      """
        if "abc".upper() == "ABC":
            print("always")
        else:
            <warning descr="This code is unreachable">print("never")</warning>"""
    );
  }

  @TestFor(issues = "PY-93848")
  @Test
  public void testChainedComparisonInCondition() {
    inspection.get().doTestByText(
      """
        if 3 > 2 > 1:
            print("always")
        else:
            <warning descr="This code is unreachable">print("never")</warning>"""
    );
  }

  @TestFor(issues = "PY-93846")
  @Test
  public void testInterpolatedFStringInCondition() {
    inspection.get().doTestByText(
      """
        def f(x: str):
            if f"{x}":
                print("maybe")
            else:
                print("maybe not")"""
    );
  }

  // PY-90011
  @Test
  public void testIsInstanceIntWithIntEnumAnnotatedClassObject() {
    inspection.get().doTestByText(
      """
        from enum import IntEnum, Enum


        def test_enum(x: type[Enum]):
            if isinstance(x, int):
                print("first")
            else:
                print("second")


        def test_int_enum(x: type[IntEnum]):
            if isinstance(x, int):
                print("first")
            else:
                print("second")"""
    );
  }

  // PY-83726
  @Test
  public void testInspectionSuppressInElseBlock() {
    inspection.get().doTestByText("""
      import typing as _tp

      def foo(v: _tp.Literal["foo", "bar"]):
          if v == "foo":
              raise Exception()
          elif v == "bar":
              raise Exception()
          else:
              # noinspection PyUnreachableCode
              return False
                   """);
  }

  // PY-83726
  @Test
  public void testInspectionSuppressInMatchCaseBlock() {
    inspection.get().doTestByText("""
      def foo(error: ArithmeticError):
          match error:
              case OverflowError():
                  return "foo"

              case ArithmeticError():
                  return "bar"

              case _:
                  # noinspection PyUnreachableCode
                  err: str = f"Expected ArithmeticError, got {type(error).__name__}: {error}"
                  raise TypeError(err)
                   """);
  }
}
