// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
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
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyProtocolInspection")
@Subsystems.Inspections
@Layers.Functional
public class PyProtocolInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyInspectionTestFixture> inspection = pyInspectionFixture(moduleFixture, PyProtocolInspection.class);

  // PY-26628
  @Test
  public void testValidProtocolSubclass() {
    doTest();
  }

  // PY-26628
  @Test
  public void testIncompatibleProtocolSubclass() {
    doTest();
  }

  // PY-26628
  @Test
  public void testProtocolBases() {
    doTest();
  }

  // PY-26628
  @Test
  public void testNewTypeBasedOnProtocol() {
    doTest();
  }

  // PY-26628
  @Test
  public void testInstanceAndClassChecksOnProtocol() {
    doTest();
  }

  // PY-26628
  @Test
  public void testProtocolExtBases() {
    doTest();
  }

  // PY-76822
  @Test
  public void testProtocolWithPropertyAndConcreteWithAttribute() {
    inspection.get().doTestByText("""
                   from typing import Protocol
                   
                   class Template(Protocol):
                       @property
                       def val1(self) -> int:
                           ...
                   
                   
                   class Concrete(Template):
                       val1: int = 0
                   """);
  }

  // PY-76822
  @Test
  public void testProtocolWithPropertyAndConcreteWithProperty() {
    inspection.get().doTestByText("""
                   from typing import Protocol
                   
                   class Template(Protocol):
                       @property
                       def val1(self) -> int:
                           ...
                   
                   
                   class Concrete(Template):
                       @property
                       def val1(self) -> int:
                           ...
                   """);
  }

  // PY-76822
  @Test
  public void testProtocolWithMutablePropertyAndClassAttribute() {
    inspection.get().doTestByText("""
                   from typing import Protocol, Sequence
                   
                   class Template(Protocol):
                       @property
                       def val(self) -> Sequence[float]:
                           ...
                   
                       @val.setter
                       def val(self, val: Sequence[float]) -> None:
                           ...
                   
                   
                   class Concrete(Template):
                       val: Sequence[float] = [0]
                   """);
  }

  // PY-76822
  @Test
  public void testProtocolAndFrozenDataclass() {
    inspection.get().doTestByText("""
                   from typing import Protocol
                   from dataclasses import dataclass
                   
                   class Template(Protocol):
                       @property
                       def val(self) -> int:
                           ...
                   
                       @val.setter
                       def val(self, val: int) -> None:
                           ...
                   
                   
                   @dataclass(frozen=True)
                   class Concrete(Template):
                       <warning descr="'val' is writable in protocol 'Template'">val</warning>: int = 0
                   """);
  }

  // PY-61857
  @Test
  public void testClassWithTypeParameterListNotReported() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON312, () -> {
      inspection.get().doTest();
    });
  }

  // PY-76903
  @Test
  public void testProtocolCannotBeInstantiated() {
    inspection.get().doTestByText("""
                   from typing import Protocol
                   
                   class P(Protocol):
                           ...
                   
                   p = <warning descr="Cannot instantiate protocol class 'P'">P()</warning>
                   """);
  }

  // PY-76903
  @Test
  public void testProtocolSubclassCanBeInstantiated() {
    inspection.get().doTestByText("""
                   from typing import Protocol
                   
                   class P(Protocol):
                       ...
                   
                   
                   class C(P):
                       ...
                   
                   c = C()
                   """);
  }

  // PY-76903
  @Test
  public void testProtocolFunctionCall() {
    inspection.get().doTestByText("""
                   from typing import Protocol
                   
                   class P(Protocol):
                       def foo(self) -> None: ...
                   
                   
                   def f(p: P):
                       p.foo()
                   """);
  }

  // PY-76903
  @Test
  public void testProtocolTypeButConcreteValue() {
    inspection.get().doTestByText("""
                   from typing import Protocol, reveal_type
                   
                   class P(Protocol):
                       def foo(self) -> None: ...
                   
                   
                   class I(P):
                       def foo(self) -> None: ...
                   
                   
                   def f() -> type[P]:
                       return I
                   
                   t = f()
                   t()
                   """);
  }

  // PY-86249
  @Test
  public void testProtocolAndFrozenDataclassWithMethod() {
    inspection.get().doTestByText("""
                   import abc
                   import dataclasses
                   from typing import Protocol
                   
                   
                   class Proto(Protocol):
                       @abc.abstractmethod
                       def to_kwargs(self) -> dict:
                           pass
                   
                   
                   @dataclasses.dataclass(frozen=True)
                   class Impl(Proto):
                       name: str
                   
                       def to_kwargs(self) -> dict:
                           return {"name": self.name}
                   """);
  }

  private void doTest() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON37, () -> inspection.get().doTest());
  }
}
