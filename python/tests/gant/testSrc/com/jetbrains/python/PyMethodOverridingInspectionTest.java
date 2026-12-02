/*
 * Copyright 2000-2017 JetBrains s.r.o.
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
package com.jetbrains.python;

import com.intellij.idea.TestFor;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyInspectionTestFixture;
import com.jetbrains.python.inspections.PyMethodOverridingInspection;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.jetbrains.python.fixtures.PyInspectionTestFixtures.pyInspectionFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyMethodOverridingInspection")
@Subsystems.Inspections
@Layers.Functional
public class PyMethodOverridingInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyInspectionTestFixture> inspection =
    pyInspectionFixture(moduleFixture, PyMethodOverridingInspection.class, List.of(), false);

  @Test
  public void testArgsKwargsOverrideArg() {
    inspection.get().doTest();
  }

  @Test
  public void testNotOverridingMethod() {
    inspection.get().doTest();
  }

  @Test
  public void testInitNew() {
    inspection.get().doTest();
  }

  @Test
  public void testArgsKwargsAsAllowAnything() {
    inspection.get().doTest();
  }

  // PY-1083
  @Test
  public void testExtraKwargs() {
    inspection.get().doTest();
  }

  // PY-6700
  @Test
  public void testBothArgsKwargs() {
    inspection.get().doTest();
  }

  // PY-6700
  @Test
  public void testArgAndKwargs() {
    inspection.get().doTest();
  }

  // PY-7157
  @Test
  public void testDefaultArgument() {
    inspection.get().doTest();
  }

  // PY-7162
  @Test
  public void testLessArgumentsPlusDefaults() {
    inspection.get().doTest();
  }

  @Test
  public void testLessParametersAndKwargs() {
    inspection.get().doTest();
  }

  // PY-7159
  @Test
  public void testRequiredParameterAndKwargs() {
    inspection.get().doTest();
  }

  // PY-7725
  @Test
  public void testPropertySetter() {
    inspection.get().doTest();
  }

  // PY-10229
  @Test
  public void testInstanceCheck() {
    inspection.get().doTest();
  }

  // PY-23513
  @Test
  public void testOverriddingAbstractStaticMethodWithExpandedArguments() {
    inspection.get().doTest();
  }

  // PY-32556
  @Test
  public void testOverriddingWithDecorator() {
    inspection.get().doTestByText("""
                   class BaseClass():
                       def method(self, arg1):
                           pass

                   def my_decorator(func):
                       pass

                   class Child(BaseClass):
                       @my_decorator
                       def method(self, arg1, arg2):
                           pass
                   """);
  }

  @TestFor(issues = "PY-94681")
  @Test
  public void testBaseMethodWithSignatureChangingDecorator() {
    inspection.get().doTestByText("""
                   from typing import overload
                   from unittest import mock

                   class Host:
                       def check(self): pass

                   def my_decorator(func):
                       pass

                   class Base:
                       @mock.patch.object(Host, "check")
                       def test_x(self, mock_check): pass

                       @mock.patch("os.getcwd")
                       def test_y(self, getcwd_mock): pass

                       @my_decorator
                       def method(self, arg1, arg2): pass

                   class Child(Base):
                       def test_x(self): pass

                       def test_y(self): pass

                       def method(self, arg1): pass

                   class OverloadedChild(Base):
                       @overload
                       def test_x(self) -> None: ...
                       @overload
                       def test_x(self, arg: int) -> None: ...
                       def test_x(self, arg=None): pass
                   """);
  }

  // PY-28506
  @Test
  public void testDunderPostInitInDataclassHierarchy() {
    inspection.get().doMultiFileTest();
  }

  // PY-35512
  @Test
  public void testPositionalOnlyParameters() {
    inspection.get().doTest();
  }

  // PY-17828
  @Test
  public void testDunderPrepare() {
    inspection.get().doTest();
  }

  // PY-33917
  @Test
  public void testInitSubclass() {
    inspection.get().doTest();
  }

  // PY-87372
  @Test
  public void testIncompatibleTypeInSignature() {
    inspection.get().doTestByText("""
                   class Base():
                       def method(self, arg1: int):
                           pass
                   
                   class Child(Base):
                       def method<warning descr="Signature of method 'Child.method()' does not match signature of the base method in class 'Base'">(self, arg1: str)</warning>:
                           pass
                   """);
  }

  // PY-87372
  @Test
  public void testIncompatibleReturnType() {
    inspection.get().doTestByText("""
                   class Base():
                       def method(self, arg1: int) -> float:
                           pass
                   
                   class Child(Base):
                       def method(self, arg1: int) -> <warning descr="Return type of method 'Child.method()' does not match return type the base method in class 'Base'">str</warning>:
                           pass
                   
                   class Child1(Base):
                       def method(self, arg1: int) -> int:
                           pass
                   """);
  }

  // PY-87372
  @Test
  public void testIncompatiblePosContainer() {
    inspection.get().doTestByText("""
                   class Base():
                       def method(self, *args: int):
                           pass
                   
                   class Child(Base):
                       def method<warning descr="Signature of method 'Child.method()' does not match signature of the base method in class 'Base'">(self, *args: str)</warning>:
                           pass
                   """);
  }

  // PY-87372
  @Test
  public void testOptionalVsNonOptionalParamType() {
    inspection.get().doTestByText("""
                   class Base():
                       def method(self, a: int | None):
                           pass
                   
                   class Child(Base):
                       def method<warning descr="Signature of method 'Child.method()' does not match signature of the base method in class 'Base'">(self, a: int)</warning>:
                           pass
                   """);
  }

  // PY-87372
  @Test
  public void testParamWithDefaultValue() {
    inspection.get().doTestByText("""
                   class Base:
                       def foo(self, x: int):
                           pass
                   
                   class Derived(Base):
                       def foo(self, x: int = 1):
                           pass
                   
                   class Base1:
                       def foo(self, x: int = 1):
                           pass
                   
                   class Derived1(Base1):
                       def foo<warning descr="Signature of method 'Derived1.foo()' does not match signature of the base method in class 'Base1'">(self, x: int)</warning>:
                           pass
                   """);
  }

  // PY-87372
  @Test
  public void testCovariantReturnType() {
    inspection.get().doTestByText("""
                   class Base():
                       def method(self) -> "Base":
                           pass
                   
                   class Child(Base):
                       def method(self) -> "Child":
                           pass
                   """);
  }

  // PY-87372
  @Test
  public void testClassmethodIncompatibility() {
    inspection.get().doTestByText("""
                   class Base():
                       @classmethod
                       def method(cls, x: int):
                           pass
                   
                   class Child(Base):
                       @classmethod
                       def method<warning descr="Signature of method 'Child.method()' does not match signature of the base method in class 'Base'">(cls, x: str)</warning>:
                           pass
                   """);
  }

  // PY-87372
  @Test
  public void testNoReturnTypeAnnotationNotReported() {
    inspection.get().doTestByText("""
                   class Base():
                       def method(self, x: int): ...
                   
                   class Child(Base):
                       def method(self, x: int) -> str: ...
                   """);
  }

  // PY-76896
  @Test
  public void testIncompatibleConstructorsWithOverrideDecorator() {
    inspection.get().doTestByText("""
                   from typing import override

                   class Base:
                       def __init__(self, x: int) -> None: ...
                       def __new__(cls, x: int) -> "Base": ...

                   class Child(Base):
                       @override
                       def __init__<warning descr="Signature of method 'Child.__init__()' does not match signature of the base method in class 'Base'">(self, x: str)</warning> -> None: ...
                       @override
                       def __new__<warning descr="Signature of method 'Child.__new__()' does not match signature of the base method in class 'Base'">(cls, x: str)</warning> -> "Child": ...
                   """);
  }

  // PY-76896
  @Test
  public void testIncompatibleConstructorsWithoutOverrideDecorator() {
    inspection.get().doTestByText("""
                   class Base:
                       def __init__(self, x: int) -> None: ...
                       def __new__(cls, x: int) -> "Base": ...

                   class Child(Base):
                       def __init__(self, x: str) -> None: ...
                       def __new__(cls, x: str) -> "Child": ...
                   """);
  }

  // PY-76896
  // We only inspect `self`/`cls` if Base declares an explicit receiver contract.
  //
  // 1. Unconstrained Base e.g., Base.method(self) or Base.method(self: Self):
  //    Base defines no special receiver requirements beyond standard subclassing.
  //    - If Child uses standard `Self`: Valid by construction (`Child` is a subclass of `Base`).
  //    - If Child adds a custom annotation (`self: Custom`): Child restricts calling on its own type. 
  //      Whether Child satisfies `Custom` is a class-self-consistency check, not an override violation.
  //
  // 2. Constrained Base e.g., Base.method(self: MixinProtocol):
  //    Base explicitly restricts its receiver (e.g., in mixins). Child overrides MUST honor this 
  //    contract, so we keep the receiver in the override compatibility check.
  @Test
  public void testExplicitReceiverDomainNotHonored() {
    inspection.get().doTestByText("""
                   from typing import Protocol

                   class HasValue(Protocol):
                       value: int

                   class Base:
                       def method(self: HasValue) -> None: ...

                   class Child(Base):
                       def method<warning descr="Signature of method 'Child.method()' does not match signature of the base method in class 'Base'">(self)</warning> -> None: ...
                   """);
  }

  // PY-76896
  @Test
  public void testExplicitReceiverDomainHonored() {
    inspection.get().doTestByText("""
                   from typing import Protocol

                   class HasValue(Protocol):
                       value: int

                   class Base:
                       def method(self: HasValue) -> None: ...

                   class Child(Base):
                       value: int

                       def method(self) -> None: ...
                   """);
  }

  // PY-76896
  @Test
  public void testChildOnlyNarrowingReceiverIsNotThisInspectionsJob() {
    inspection.get().doTestByText("""
                   from typing import Protocol

                   class HasValue(Protocol):
                       value: int

                   class Base:
                       def method(self) -> None: ...

                   class Child(Base):
                       def method(self: HasValue) -> None: ...
                   """);
  }

  // PY-76896
  @Test
  public void testImplicitReceiverStillDroppedForGenericMetaclassCall() {
    inspection.get().doTestByText("""
                   from typing import TypeVar

                   T = TypeVar("T")

                   class Meta(type):
                       def __call__(cls: type[T], *args, **kwargs) -> T:
                           return type.__call__(cls, *args, **kwargs)
                   """);
  }

  @TestFor(classes = PyMethodOverridingInspection.class)
  @Test
  public void testIncompatibleOverrideOfSecondBase() {
    inspection.get().doTestByText("""
                   class BaseA:
                       def meth(self, x: int) -> int: ...

                   class BaseB:
                       def meth(self, x: int, y: int) -> int: ...

                   class Child(BaseA, BaseB):
                       def meth(self, x: int) -> int: ...  # FIXME: Signature of method 'Child.meth()' does not match signature of the base method in class 'BaseB'
                   """);
  }

  @TestFor(issues = "PY-57603")
  @Test
  public void testAsyncMismatch() {
    inspection.get().doTestByText("""
                   class Base:
                       async def do_async(self):
                           ...

                       def do(self):
                           ...

                   class Child(Base):
                       def <warning descr="Method 'Child.do_async()' is not async, but the base method in class 'Base' is async">do_async</warning>(self):
                           ...

                       async def <warning descr="Method 'Child.do()' is async, but the base method in class 'Base' is not">do</warning>(self):
                           ...
                   """);
  }

  @TestFor(issues = "PY-57603")
  @Test
  public void testAsyncMismatchWithCompatibleReturnType() {
    inspection.get().doTestByText("""
                   from typing import Awaitable

                   async def fetch_value():
                       ...

                   class Base:
                       async def fetch(self):
                           ...

                       def load(self) -> Awaitable[int]:
                           ...

                   class Child(Base):
                       def fetch(self):
                           return fetch_value()

                       async def load(self) -> int:
                           ...
                   """);
  }

  @TestFor(issues = "PY-57603")
  @Test
  public void testAsyncMismatchWithReturnAnnotationsReportedOnce() {
    inspection.get().doTestByText("""
                   class Base:
                       def run(self) -> None:
                           ...

                   class Child(Base):
                       async def <warning descr="Method 'Child.run()' is async, but the base method in class 'Base' is not">run</warning>(self) -> None:
                           ...
                   """);
  }

  @TestFor(issues = "PY-57603")
  @Test
  public void testAsyncMismatchIgnoresPlaceholdersAndGenerators() {
    inspection.get().doTestByText("""
                   from contextlib import asynccontextmanager

                   class Base:
                       def run(self):
                           raise NotImplementedError

                       async def items(self):
                           yield 1

                       @asynccontextmanager
                       async def session(self):
                           yield self

                   class Child(Base):
                       async def run(self):
                           ...

                       def items(self):
                           return iter([1])

                       def session(self):
                           return super().session()
                   """);
  }
}
