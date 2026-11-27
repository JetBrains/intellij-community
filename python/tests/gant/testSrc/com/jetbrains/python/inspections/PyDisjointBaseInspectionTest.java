// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections;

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

import static com.jetbrains.python.fixtures.PyInspectionTestFixtures.pyInspectionFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyDisjointBaseInspection")
@Subsystems.Inspections
@Layers.Functional
public class PyDisjointBaseInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyInspectionTestFixture> inspection = pyInspectionFixture(moduleFixture, PyDisjointBaseInspection.class);

  // PY-89915
  @Test
  public void testFunction() {
    inspection.get().doTestByText("""
                   from typing_extensions import disjoint_base
                   
                   <warning descr="'disjoint_base' cannot be used on a function">@disjoint_base</warning>
                   def foo():
                       pass
                   """);
  }
  
  // PY-89915
  @Test
  public void testTypedDict() {
    inspection.get().doTestByText("""
                   from typing_extensions import disjoint_base
                   from typing import TypedDict
                   
                   <warning descr="'disjoint_base' cannot be used on a TypedDict">@disjoint_base</warning>
                   class Wrong(TypedDict):
                       pass
                   
                   
                   """);
  }

  // PY-89915
  @Test
  public void testProtocol() {
    inspection.get().doTestByText("""
                   from typing_extensions import disjoint_base
                   from typing import Protocol
                   
                   <warning descr="'disjoint_base' cannot be used on a protocol">@disjoint_base</warning>
                   class Wrong(Protocol):
                       pass
                   
                   """);
  }

  // PY-84827
  @Test
  public void testExplicitlySlottedBasesConflict() {
    inspection.get().doTestByText("""
                   class A:
                       __slots__ = ('x',)

                   class B:
                       __slots__ = ('y',)

                   class <warning descr="'A' and 'B' have incompatible disjoint base classes">C</warning>(A, B):
                       pass""");
  }

  // PY-84827
  @Test
  public void testSingleDisjointBaseDoesNotConflict() {
    inspection.get().doTestByText("""
                   class A:
                       __slots__ = ('x',)

                   class B:
                       pass

                   class C(A, B):
                       pass""");
  }

  // PY-84827
  @Test
  public void testEmptySlotsAreIgnored() {
    inspection.get().doTestByText("""
                   class A:
                       __slots__ = ()

                   class B:
                       __slots__ = ()

                   class C(A, B):
                       pass""");
  }

  // PY-84827
  @Test
  public void testSharedDisjointBaseDoesNotConflict() {
    inspection.get().doTestByText("""
                   class Base:
                       __slots__ = ('x',)

                   class A(Base):
                       pass

                   class B(Base):
                       pass

                   class C(A, B):
                       pass""");
  }

  // PY-84827
  @Test
  public void testSubclassOfOtherBaseDoesNotConflict() {
    inspection.get().doTestByText("""
                   class A:
                       __slots__ = ('x',)

                   class B(A):
                       __slots__ = ('y',)

                   class C(A, B):
                       pass""");
  }

  // PY-84827
  @Test
  public void testTypingExtensionsDisjointBaseDecoratorsConflict() {
    inspection.get().doTestByText("""
                   from typing_extensions import disjoint_base

                   @disjoint_base
                   class A:
                       pass

                   @disjoint_base
                   class B:
                       pass

                   class <warning descr="'A' and 'B' have incompatible disjoint base classes">C</warning>(A, B):
                       pass""");
  }

  // PY-84827
  @Test
  public void testDisjointBaseDecoratorHierarchyDoesNotConflict() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON315, () -> inspection.get().doTestByText("""
                   from typing import disjoint_base

                   @disjoint_base
                   class A:
                       pass

                   class B(A):
                       pass

                   class C(A, B):
                       pass"""));
  }

  // PY-84827
  @Test
  public void testBuiltinDisjointBases() {
    inspection.get().doTestByText("""
                   class <warning descr="'int' and 'str' have incompatible disjoint base classes">C</warning>(int, str):
                       pass""");
  }

  // PY-84827
  @Test
  public void testInheritedDisjointBasesConflict() {
    inspection.get().doTestByText("""
                   class Base1:
                       __slots__ = ('x',)

                   class Base2:
                       __slots__ = ('y',)

                   class A(Base1):
                       pass

                   class B(Base2):
                       pass

                   class <warning descr="'A' and 'B' have incompatible disjoint base classes">C</warning>(A, B):
                       pass""");
  }

  // PY-84827
  @Test
  public void testSlottedDataclassesConflict() {
    inspection.get().doTestByText("""
                   from dataclasses import dataclass

                   @dataclass(slots=True)
                   class A:
                       x: int

                   @dataclass(slots=True)
                   class B:
                       y: str

                   class <warning descr="'A' and 'B' have incompatible disjoint base classes">C</warning>(A, B):
                       pass""");
  }

  // PY-84827
  @Test
  public void testSlottedSubclassOfRegularBaseConflictsWithBuiltin() {
    inspection.get().doTestByText("""
                   class Base:
                       pass

                   class A(Base):
                       __slots__ = ('x',)

                   class <warning descr="'A' and 'str' have incompatible disjoint base classes">C</warning>(A, str):
                       pass""");
  }

  // PY-84827
  @Test
  public void testSlottedDataclassSiblingsWithSharedBaseDoNotConflict() {
    inspection.get().doTestByText("""
                   from dataclasses import dataclass

                   @dataclass(slots=True)
                   class Base:
                       x: int

                   @dataclass(slots=True)
                   class A(Base):
                       pass

                   @dataclass(slots=True)
                   class B(Base):
                       pass

                   class C(A, B):
                       pass""");
  }

  // PY-84827
  @Test
  public void testSlottedDataclassTransformClassesConflict() {
    inspection.get().doTestByText("""
                   from typing import dataclass_transform

                   @dataclass_transform()
                   def my_dataclass(**kwargs):
                       ...

                   @my_dataclass(slots=True)
                   class A:
                       x: int

                   @my_dataclass(slots=True)
                   class B:
                       y: str

                   class <warning descr="'A' and 'B' have incompatible disjoint base classes">C</warning>(A, B):
                       pass""");
  }

  // PY-84827
  @Test
  public void testDataclassTransformWithoutSlotsDoesNotConflict() {
    inspection.get().doTestByText("""
                   from typing import dataclass_transform

                   @dataclass_transform()
                   def my_dataclass(**kwargs):
                       ...

                   @my_dataclass
                   class A:
                       x: int

                   @my_dataclass
                   class B:
                       y: str

                   class C(A, B):
                       pass""");
  }
}
