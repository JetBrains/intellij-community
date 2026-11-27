// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.inspections;

import com.intellij.idea.TestFor;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyInspectionTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.pyi.PyiFileType;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyInspectionTestFixtures.pyInspectionFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyFinalInspection")
@Subsystems.Inspections
@Layers.Functional
public class PyFinalInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyInspectionTestFixture> inspection = pyInspectionFixture(moduleFixture, PyFinalInspection.class);

  // PY-79743
  @Test
  public void testImportedVariableFinalReassignment() {
    inspection.get().doMultiFileTest();
  }

  // PY-34945
  @Test
  public void testSubclassingFinalClass() {
    inspection.get().doMultiFileTest();

    inspection.get().doTestByText("""
                   from typing_extensions import final
                   @final
                   class A:
                       pass
                   class <warning descr="'A' is marked as '@final' and should not be subclassed">B</warning>(A):
                       pass""");

    inspection.get().doTestByText("""
                   from typing_extensions import final
                   @final
                   class A:
                       pass
                   @final
                   class B:
                       pass
                   class <warning descr="'A', 'B' are marked as '@final' and should not be subclassed">C</warning>(A, B):
                       pass""");
  }

  // PY-34945
  @Test
  public void testFinalClassAsMetaclass() {
    inspection.get().runWithLanguageLevel(
      LanguageLevel.PYTHON30,
      () -> inspection.get().doTestByText("""
                           from typing_extensions import final

                           @final
                           class MT(type):
                               pass

                           class A(metaclass=MT):
                               pass""")
    );
  }

  // PY-34945
  @Test
  public void testOverridingFinalMethod() {
    inspection.get().doMultiFileTest();

    inspection.get().doTestByText("""
                   from typing_extensions import final
                   class C:
                       @final
                       def method(self):
                           pass
                   class D(C):
                       def <warning descr="'aaa.C.method' is marked as '@final' and should not be overridden">method</warning>(self):
                           pass""");
  }

  // PY-34945
  @Test
  public void testOverridingFinalMethodWithoutQualifiedName() {
    inspection.get().doTestByText("""
                   from typing_extensions import final
                   def output():
                       class Output:
                           @final
                           def foo(self):
                               pass
                       return Output
                   r = output()
                   class SubClass(r):
                       def <warning descr="'Output.foo' is marked as '@final' and should not be overridden">foo</warning>(self):
                           pass""");
  }

  // PY-34945
  @Test
  public void testOverridingOverloadedFinalMethod() {
    inspection.get().doMultiFileTest();

    inspection.get().runWithLanguageLevel(
      LanguageLevel.PYTHON35,
      () -> inspection.get().doTestByText("""
                           from typing_extensions import final
                           from typing import overload

                           class A:
                               @overload
                               def foo(self, a: int) -> int: ...

                               @overload
                               def foo(self, a: str) -> str: ...

                               @final
                               def foo(self, a):
                                   return a

                           class B(A):
                               def <warning descr="'aaa.A.foo' is marked as '@final' and should not be overridden">foo</warning>(self, a):
                                   return super().foo(a)""")
    );
  }

  @Test
  public void testOverridingOverloadedFinalMethod2() {
    inspection.get().doTestByText("""
                   from typing import final, overload
      
                   class Base:
                       @overload
                       def foo(self, x: int) -> int: ...
                   
                       @overload
                       def foo(self, x: str) -> str: ...
                   
                       @final
                       def foo(self, x: int | str) -> int | str:
                           pass
                   
                   class Derived(Base):
                       @overload
                       def foo(self, x: int) -> int: ...
                   
                       @overload
                       def foo(self, x: str) -> str: ...
                   
                       def <warning descr="'aaa.Base.foo' is marked as '@final' and should not be overridden">foo</warning>(self, x: int | str) -> int | str:
                           pass""");
  }

  @Test
  public void testOverridingOverloadedFinalMethodNoImplementation() {
    final PsiFile currentFile = inspection.get().getFixture().configureByText(PyiFileType.INSTANCE, """
      from typing import final, overload
      
      class Base:
          @overload
          @final
          def foo(self, x: int) -> int: ...
      
          @overload
          def foo(self, x: str) -> str: ...
      
      class Derived(Base):
          @overload
          def <warning descr="'aaa.Base.foo' is marked as '@final' and should not be overridden">foo</warning>(self, x: int) -> int: ...
      
          @overload
          def foo(self, x: str) -> str: ..."""
    );
    inspection.get().configureInspection();
    inspection.get().assertSdkRootsNotParsed(currentFile);
  }

  // PY-34945
  @Test
  public void testFinalNonMethodFunction() {
    inspection.get().doTestByText("""
                   from typing_extensions import final
                   @final
                   def <warning descr="Non-method function cannot be marked as '@final'">foo</warning>():
                       pass""");
  }

  // PY-34945
  @Test
  public void testOmittedAssignedValueOnModuleLevel() {
    inspection.get().runWithLanguageLevel(
      LanguageLevel.PYTHON36,
      () -> inspection.get().doTestByText("""
                           from typing_extensions import Final

                           <warning descr="'Final' name should be initialized with a value">a</warning>: Final[int]
                           <warning descr="'Final' name should be initialized with a value">b</warning>: Final
                           <warning descr="'b' is 'Final' and cannot be reassigned">b</warning> = "10"
                           c: Final[str] = "10"
                           d: int
                           """)
    );
  }

  // PY-34945
  @Test
  public void testOmittedAssignedValueOnClassLevel() {
    inspection.get().runWithLanguageLevel(
      LanguageLevel.PYTHON36,
      () -> inspection.get().doTestByText("""
                           from typing_extensions import Final

                           class A:
                               <warning descr="'Final' name should be initialized with a value">a</warning>: <warning descr="If the assigned value is omitted, an explicit type argument for 'Final' is required">Final</warning>
                               <warning descr="'Final' name should be initialized with a value">b</warning>: Final[int]
                               c: int
                               d: Final[int]

                               def __init__(self):
                                   self.d = 10""")
    );
  }

  // PY-34945
  @Test
  public void testOmittedAssignedValueOnFunctionLevel() {
    inspection.get().runWithLanguageLevel(
      LanguageLevel.PYTHON36,
      () -> inspection.get().doTestByText("""
                           from typing_extensions import Final

                           def foo(self):
                               <warning descr="'Final' name should be initialized with a value">a</warning>: Final[int]
                               <warning descr="'Final' name should be initialized with a value">b</warning>: Final
                               c: Final[str] = "10"
                           """)
    );
  }

  // PY-34945
  @Test
  public void testOmittedAssignedValueInStubOnModuleLevel() {
    final PsiFile currentFile = inspection.get().getFixture().configureByFile(inspection.get().getTestFilePath() + "i");
    inspection.get().configureInspection();
    inspection.get().assertSdkRootsNotParsed(currentFile);
  }

  // PY-34945
  @Test
  public void testOmittedAssignedValueInStubOnClassLevel() {
    final PsiFile currentFile = inspection.get().getFixture().configureByFile(inspection.get().getTestFilePath() + "i");
    inspection.get().configureInspection();
    inspection.get().assertSdkRootsNotParsed(currentFile);
  }

  // PY-34945
  @Test
  public void testFinalParameter() {
    inspection.get().runWithLanguageLevel(
      LanguageLevel.PYTHON35,
      () -> inspection.get().doTestByText("""
                           from typing_extensions import Final

                           def foo(a: <warning descr="'Final' cannot be used in function parameter annotations">Final</warning>) -> None:
                               pass

                           def bar(a, <warning descr="'Final' cannot be used in function parameter annotations"># type: Final[str]</warning>
                                   ):
                               pass

                           def baz(a):
                               <warning descr="'Final' cannot be used in function parameter annotations"># type: (Final[int]) -> None</warning>
                               pass""")
    );
  }

  // PY-34945
  @Test
  public void testOuterMostFinal() {
    inspection.get().doTestByText("""
                   from typing_extensions import Final, TypeAlias

                   a1: Final[int] = 10
                   b1: List[<warning descr="'Final' can only be used as the outermost type">Final</warning>[int]] = []

                   a2 = 10  # type: Final[int]
                   b2 = []  # type: List[<warning descr="'Final' can only be used as the outermost type">Final</warning>[int]]

                   a3: Final = 10
                   b3: List[<warning descr="'Final' can only be used as the outermost type">Final</warning>] = []

                   a4 = 10  # type: Final
                   b4 = []  # type: List[<warning descr="'Final' can only be used as the outermost type">Final</warning>]

                   A1: TypeAlias = List[<warning descr="'Final' can only be used as the outermost type">Final</warning>[int]]
                   A2: TypeAlias = 'List[<warning descr="'Final' can only be used as the outermost type">Final</warning>[int]]'
                   A3 = List[<warning descr="'Final' can only be used as the outermost type">Final</warning>[int]]  # type: TypeAlias
                   A4 = 'List[<warning descr="'Final' can only be used as the outermost type">Final</warning>[int]]'  # type: TypeAlias""");
  }

  // PY-34945
  @Test
  public void testRedeclarationOnModuleLevel() {
    inspection.get().runWithLanguageLevel(
      LanguageLevel.PYTHON36,
      () -> inspection.get().doTestByText("""
                           from typing_extensions import Final

                           a: Final[int] = 10
                           print(a)
                           <warning descr="Already declared name cannot be redefined as 'Final'">a</warning>: Final[str] = "10"

                           b = 10  # type: int
                           print(b)
                           <warning descr="Already declared name cannot be redefined as 'Final'">b</warning> = "10"  # type: Final[str]

                           c: Final[int] = 10
                           print(c)
                           <warning descr="'c' is 'Final' and cannot be reassigned">c</warning>: str = "10\"""")
    );
  }

  // PY-34945
  @Test
  public void testRedeclarationOnClassLevel() {
    inspection.get().runWithLanguageLevel(
      LanguageLevel.PYTHON36,
      () -> inspection.get().doTestByText("""
                           from typing_extensions import Final

                           class A:
                               a: Final[int] = 10
                               print(a)
                               <warning descr="Already declared name cannot be redefined as 'Final'">a</warning>: Final[str] = "10"

                               b = 10  # type: int
                               print(b)
                               <warning descr="Already declared name cannot be redefined as 'Final'">b</warning> = "10"  # type: Final[str]

                               c: Final[int] = 10
                               print(c)
                               <warning descr="'c' is 'Final' and cannot be reassigned">c</warning>: str = "10\"""")
    );
  }

  // PY-34945
  @Test
  public void testRedeclarationOnFunctionLevel() {
    inspection.get().runWithLanguageLevel(
      LanguageLevel.PYTHON36,
      () -> inspection.get().doTestByText("""
                           from typing_extensions import Final

                           def foo():
                               a: Final[int] = 10
                               print(a)
                               <warning descr="Already declared name cannot be redefined as 'Final'">a</warning>: Final[str] = "10"

                               b = 10  # type: int
                               print(b)
                               <warning descr="Already declared name cannot be redefined as 'Final'">b</warning> = "10"  # type: Final[str]

                               c: Final[int] = 10
                               print(c)
                               <warning descr="'c' is 'Final' and cannot be reassigned">c</warning>: str = "10\"""")
    );
  }

  // PY-34945
  @Test
  public void testFinalInstanceAttributes() {
    inspection.get().runWithLanguageLevel(
      LanguageLevel.PYTHON36,
      () -> inspection.get().doTestByText("""
                           from typing_extensions import Final

                           class A:
                               def __init__(self):
                                   self.a: Final[str] = "str"

                               def method(self):
                                   <warning descr="'Final' attribute should be declared in the class body or '__init__'"><warning descr="Already declared name cannot be redefined as 'Final'">self.a</warning></warning>: Final[int] = 10
                                   <warning descr="'Final' attribute should be declared in the class body or '__init__'">self.b</warning>: Final[int] = 10""")
    );
  }

  // PY-34945
  @Test
  public void testSameNameClassAndInstanceLevelFinals() {
    inspection.get().runWithLanguageLevel(
      LanguageLevel.PYTHON36,
      () -> inspection.get().doTestByText(
        """
          from typing_extensions import Final

          class A:
              a: Final[int] = 1
              b: Final[str] = "1"
              <warning descr="Either instance attribute or class attribute can be type-hinted as 'Final'">c</warning>: Final[int]

              def __init__(self):
                  <warning descr="Already declared name cannot be redefined as 'Final'">self.a</warning>: Final[int] = 2
                  <warning descr="'b' is 'Final' and cannot be reassigned">self.b</warning> = "2"
                  <warning descr="Either instance attribute or class attribute can be type-hinted as 'Final'">self.c</warning>: Final[int] = 2""")
    );
  }

  // PY-34945
  @Test
  public void testModuleFinalReassignment() {
    inspection.get().runWithLanguageLevel(
      LanguageLevel.PYTHON36,
      () -> inspection.get().doTestByText("""
                           from typing_extensions import Final

                           a: Final[int] = 1
                           <warning descr="'a' is 'Final' and cannot be reassigned">a</warning> = 2

                           b: Final[str] = "3"
                           <warning descr="'b' is 'Final' and cannot be reassigned">b</warning> += "4"

                           c: Final[int] = 5
                           <warning descr="'c' is 'Final' and cannot be reassigned">c</warning> += 6""")
    );
  }

  // PY-34945
  @Test
  public void testImportedModuleFinalReassignment() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON36, () -> inspection.get().doMultiFileTest());
  }

  // PY-34945
  @Test
  public void testClassFinalReassignment() {
    inspection.get().runWithLanguageLevel(
      LanguageLevel.PYTHON36,
      () -> inspection.get().doTestByText("""
                           from typing_extensions import Final

                           class A:
                               a: Final[int] = 1

                               def __init__(self):
                                   <warning descr="'a' is 'Final' and cannot be reassigned">self.a</warning> = 2
                                   <warning descr="'a' is 'Final' and cannot be reassigned">self.a</warning> += 2

                               def method(self):
                                   <warning descr="'a' is 'Final' and cannot be reassigned">self.a</warning> = 3
                                   <warning descr="'a' is 'Final' and cannot be reassigned">self.a</warning> += 3

                               @classmethod
                               def cls_method(cls):
                                   <warning descr="'a' is 'Final' and cannot be reassigned">cls.a</warning> = 5
                                   <warning descr="'a' is 'Final' and cannot be reassigned">cls.a</warning> += 5

                           <warning descr="'a' is 'Final' and cannot be reassigned">A.a</warning> = 4
                           <warning descr="'a' is 'Final' and cannot be reassigned">A.a</warning> += 4

                           class B(A):

                               @classmethod
                               def my_cls_method(cls):
                                   <warning descr="'a' is 'Final' and cannot be reassigned">cls.a</warning> = 6
                                   <warning descr="'a' is 'Final' and cannot be reassigned">cls.a</warning> += 6

                           <warning descr="'a' is 'Final' and cannot be reassigned">B.a</warning> = 7
                           <warning descr="'a' is 'Final' and cannot be reassigned">B.a</warning> += 7

                           class C(A):
                               <warning descr="'A.a' is 'Final' and cannot be reassigned">a</warning> = 8
                           """)
    );
  }

  // PY-34945
  @Test
  public void testImportedClassFinalReassignment() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON36, () -> inspection.get().doMultiFileTest());
  }

  // PY-34945
  @Test
  public void testInstanceFinalReassignment() {
    inspection.get().runWithLanguageLevel(
      LanguageLevel.PYTHON36,
      () -> inspection.get().doTestByText("""
                           from typing_extensions import Final

                           class A:
                               def __init__(self):
                                   self.a: Final[int] = 1
                                   <warning descr="'a' is 'Final' and cannot be reassigned">self.a</warning> += 1

                               def method(self):
                                   <warning descr="'a' is 'Final' and cannot be reassigned">self.a</warning> = 2
                                   <warning descr="'a' is 'Final' and cannot be reassigned">self.a</warning> = +2

                           <warning descr="'a' is 'Final' and cannot be reassigned">A().a</warning> = 3
                           <warning descr="'a' is 'Final' and cannot be reassigned">A().a</warning> = +3

                           class B:
                               b: Final[int]

                               def __init__(self):
                                   self.b = 1
                                   <warning descr="'b' is 'Final' and cannot be reassigned">self.b</warning> += 1

                               def method(self):
                                   <warning descr="'b' is 'Final' and cannot be reassigned">self.b</warning> = 2
                                   <warning descr="'b' is 'Final' and cannot be reassigned">self.b</warning> += 2

                           <warning descr="'b' is 'Final' and cannot be reassigned">B().b</warning> = 3
                           <warning descr="'b' is 'Final' and cannot be reassigned">B().b</warning> += 3

                           class C(B):
                               def __init__(self):
                                   super().__init__()
                                   <warning descr="'B.b' is 'Final' and cannot be reassigned">self.b</warning> = 4
                                   <warning descr="'B.b' is 'Final' and cannot be reassigned">self.b</warning> += 4

                               def my_method(self):
                                   <warning descr="'B.b' is 'Final' and cannot be reassigned">self.b</warning> = 5
                                   <warning descr="'B.b' is 'Final' and cannot be reassigned">self.b</warning> += 5

                           <warning descr="'B.b' is 'Final' and cannot be reassigned">C().b</warning> = 6
                           <warning descr="'B.b' is 'Final' and cannot be reassigned">C().b</warning> += 6""")
    );
  }

  // PY-34945
  @Test
  public void testImportedInstanceFinalReassignment() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON36, () -> inspection.get().doMultiFileTest());
  }

  // PY-34945
  @Test
  public void testFunctionLevelFinalReassignment() {
    inspection.get().runWithLanguageLevel(
      LanguageLevel.PYTHON36,
      () -> inspection.get().doTestByText("""
                           from typing_extensions import Final

                           def foo():
                               a: Final[int] = 1
                               <warning descr="'a' is 'Final' and cannot be reassigned">a</warning> = 2

                           def bar():
                               b: Final[int] = 3
                               <warning descr="'b' is 'Final' and cannot be reassigned">b</warning> += 4""")
    );
  }

  // PY-34945
  @Test
  public void testNonLocalReassignment() {
    inspection.get().runWithLanguageLevel(
      LanguageLevel.PYTHON36,
      () -> inspection.get().doTestByText("""
                           from typing import List
                           from typing_extensions import Final

                           def outer():
                               x: Final[List[int]] = [1, 2, 3]

                               def inner():
                                   nonlocal x
                                   <warning descr="'x' is 'Final' and cannot be reassigned">x</warning> = [4, 5]

                               inner()""")
    );
  }

  // PY-34945
  @Test
  public void testGlobalReassignment() {
    inspection.get().runWithLanguageLevel(
      LanguageLevel.PYTHON36,
      () -> inspection.get().doTestByText("""
                           from typing import List
                           from typing_extensions import Final

                           y: Final[List[int]] = [0, 1]

                           def foo():
                               global y
                               <warning descr="'y' is 'Final' and cannot be reassigned">y</warning> = [4, 5]
                           """)
    );
  }

  // PY-34945
  @Test
  public void testMutableReassignment() {
    inspection.get().runWithLanguageLevel(
      LanguageLevel.PYTHON36,
      () -> inspection.get().doTestByText("""
                           from typing import List
                           from typing_extensions import Final

                           y: Final[List[int]] = [0, 1]
                           <warning descr="'y' is 'Final' and cannot be reassigned">y</warning> += [4, 5]
                           """)
    );
  }

  // PY-34945
  @Test
  public void testClassFinalOverriding() {
    inspection.get().runWithLanguageLevel(
      LanguageLevel.PYTHON36,
      () -> inspection.get().doTestByText("""
                           from typing_extensions import Final

                           class A:
                               a: Final[int] = 1

                           class B(A):
                               <warning descr="'A.a' is 'Final' and cannot be overridden">a</warning>: Final[str] = "3"
                           """)
    );
  }

  // PY-34945
  @Test
  public void testImportedClassFinalOverriding() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON36, () -> inspection.get().doMultiFileTest());
  }

  @TestFor(issues = "PY-88933")
  @Test
  public void testCanNotOverrideClassVarWithFinal() {
    inspection.get().runWithLanguageLevel(
      LanguageLevel.getLatest(),
      () -> inspection.get().doTestByText("""
                           from typing import ClassVar, Final

                           class A:
                               x: ClassVar[int]

                           class B(A):
                               <warning descr="Cannot override non-final attribute 'x' (previously declared in base class 'A') with a final attribute">x</warning>: Final[int] = 1
                           """)
    );
  }

  @TestFor(issues = "PY-88933")
  @Test
  public void testCanNotOverrideNonFinalAttributeWithFinal() {
    inspection.get().runWithLanguageLevel(
      LanguageLevel.getLatest(),
      () -> inspection.get().doTestByText("""
                           from typing import Final

                           class A:
                               a: int

                           class B(A):
                               <warning descr="Cannot override non-final attribute 'a' (previously declared in base class 'A') with a final attribute">a</warning>: Final[int] = 1
                           """)
    );
  }

  @TestFor(issues = "PY-88933")
  @Test
  public void testCanOverrideNonFinalUntypedAttributeWithFinal() {
    inspection.get().runWithLanguageLevel(
      LanguageLevel.getLatest(),
      () -> inspection.get().doTestByText("""
                           from typing import Final

                           class A:
                               a = 1

                           class B(A):
                               a: Final[int] = 2
                           """)
    );
  }

  // PY-34945
  @Test
  public void testInstanceFinalOverriding() {
    inspection.get().runWithLanguageLevel(
      LanguageLevel.PYTHON36,
      () -> inspection.get().doTestByText("""
                           from typing_extensions import Final

                           class A:
                               a: Final[int]

                               def __init__(self):
                                   self.a = 1

                           class B(A):
                               def __init__(self):
                                   super().__init__()
                                   <warning descr="'A.a' is 'Final' and cannot be overridden">self.a</warning>: Final[str] = "2"

                           class C(A):
                               <warning descr="'A.a' is 'Final' and cannot be overridden">a</warning>: Final[str]

                               def __init__(self):
                                   super().__init__()
                                   self.a = "3\"""")
    );
  }

  // PY-34945
  @Test
  public void testImportedInstanceFinalOverriding() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON36, () -> inspection.get().doMultiFileTest());
  }

  // PY-34945
  @Test
  public void testFinalInsideLoop() {
    inspection.get().runWithLanguageLevel(
      LanguageLevel.PYTHON36,
      () -> inspection.get().doTestByText("""
                           from typing_extensions import Final

                           for i in undefined:
                               if undefined:
                                   <warning descr="'Final' cannot be used inside a loop">x</warning>: Final[int] = 1
                           while undefined:
                               <warning descr="'Final' cannot be used inside a loop">y</warning>: Final[str] = '1'
                              \s
                           def foo():
                               for i in undefined:
                                   if undefined:
                                       <warning descr="'Final' cannot be used inside a loop">x</warning>: Final[int] = 1
                               while undefined:
                                   <warning descr="'Final' cannot be used inside a loop">y</warning>: Final[str] = '1'""")
    );
  }

  // PY-34945
  @Test
  public void testFinalReturnValue() {
    inspection.get().runWithLanguageLevel(
      LanguageLevel.PYTHON35,
      () -> inspection.get().doTestByText("""
                           from typing_extensions import Final

                           def foo1() <warning descr="'Final' cannot be used in a function return type annotation">-> Final[int]</warning>:
                               pass

                           def foo2():
                               <warning descr="'Final' cannot be used in a function return type annotation"># type: () -> Final[int]</warning>
                               pass""")
    );
  }

  // PY-34945
  @Test
  public void testMixingFinalAndAbstractDecorators() {
    inspection.get().doTestByText("""
                   from typing_extensions import final
                   from abc import ABC, abstractmethod

                   @final
                   class <warning descr="'Final' class cannot contain abstract methods">A</warning>(ABC):
                       @abstractmethod
                       def <warning descr="'Final' class cannot contain abstract methods">method</warning>(self):
                           pass
                          \s
                   class B(ABC):
                       @final
                       def method(self):
                           pass
                          \s
                   class C(ABC):
                       @final
                       @abstractmethod
                       def <warning descr="'Final' cannot be mixed with abstract decorators">method</warning>(self):
                           pass""");
  }

  // PY-34945
  @Test
  public void testMixingFinalMethodAndClass() {
    inspection.get().doTestByText("""
                   from typing_extensions import final

                   @final
                   class A:
                       @final
                       def <weak_warning descr="No need to mark a method in the 'Final' class as '@final'">method</weak_warning>(self):
                           pass""");
  }

  // PY-85519
  @Test
  public void testImportAsFinal() {
    inspection.get().doMultiFileTest();
  }

  @TestFor(classes = PyFinalInspection.class)
  @Test
  public void testFinalMethodOfSecondBaseOverridden() {
    inspection.get().doTestByText("""
                   from typing import final

                   class BaseA:
                       def meth(self) -> int: ...

                   class BaseB:
                       @final
                       def meth(self) -> int: ...

                   class Child(BaseA, BaseB):
                       def meth(self) -> int: ...  # FIXME: 'BaseB.meth' is marked as '@final' and should not be overridden
                   """);
  }
}
