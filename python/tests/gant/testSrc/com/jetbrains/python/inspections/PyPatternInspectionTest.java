// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyInspectionTestFixture;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyInspectionTestFixtures.pyInspectionFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyPatternInspection")
@Subsystems.Inspections
@Layers.Functional
public class PyPatternInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyInspectionTestFixture> inspection = pyInspectionFixture(moduleFixture, PyPatternInspection.class);

  @Test
  public void testNoMatchArgsPositional() {
    inspection.get().doTestByText("""
class C:
    def __init__(self, a, b):
        self.a = a
        self.b = b

obj = C(1, 2)

match obj:
    case C(<warning descr="Class C does not support pattern matching with positional arguments">1</warning>, <warning descr="Class C does not support pattern matching with positional arguments">2</warning>):
        pass
        """);
  }

  @Test
  public void testTooManyPositional() {
    inspection.get().doTestByText("""
class Point:
    __match_args__ = ("x", "y")
    def __init__(self, x, y, z=0):
        self.x = x
        self.y = y
        self.z = z

def f(p):
    match p:
        case Point(x, y, <warning descr="Too many positional patterns, expected 2">z</warning>):
            pass
        """);
  }

  @Test
  public void testPositionalKeywordConflict() {
    inspection.get().doTestByText("""
class Point:
    __match_args__ = ("x", "y")
    def __init__(self, x, y):
        self.x = x
        self.y = y

def f(p):
    match p:
        case Point(0, <warning descr="Attribute 'x' is already specified as positional pattern at position 1">x=0</warning>):
            pass
        """);
  }

  @Test
  public void testInvalidMatchArgsType() {
    inspection.get().doTestByText("""
class D:
    __match_args__ = <warning descr="Expected type 'tuple[str, ...]', got 'Literal[42]' instead">42</warning>
        """);
  }

  @Test
  public void testSimplifyAsPattern() {
    inspection.get().doTestByText("""
x = []

match x:
    case <weak_warning descr="Pattern can be simplified">list() as xs</weak_warning>:
        pass
        """);
  }

  @Test
  public void testKeywordsOnlyNoMatchArgsShouldNotWarn() {
    inspection.get().doTestByText("""
class C:
    def __init__(self, a, b):
        self.a = a
        self.b = b

def f(obj):
    match obj:
        case C(a=1, b=2):
            pass
    """);
  }

  @Test
  public void testBuiltinClassPatternNoWarnings() {
    inspection.get().doTestByText("""
x = []

match x:
    case list():
        pass
    """);
  }

  @Test
  public void testZeroLengthMatchArgsAndTooMany() {
    inspection.get().doTestByText("""
class Z:
    __match_args__ = ()

def f(z):
    match z:
        case Z():
            pass
        case Z(<warning descr="Too many positional patterns, expected 0">1</warning>):
            pass
    """);
  }

  @Test
  public void testConflictOnSecondPositional() {
    inspection.get().doTestByText("""
class Point:
    __match_args__ = ("x", "y")
    def __init__(self, x, y):
        self.x = x
        self.y = y

def f(p):
    match p:
        case Point(0, 0, <warning descr="Attribute 'y' is already specified as positional pattern at position 2">y=0</warning>):
            pass
    """);
  }

  @Test
  public void testMultipleExtraPositionals() {
    inspection.get().doTestByText("""
class A:
    __match_args__ = ("x",)
    def __init__(self, x):
        self.x = x

def f(a):
    match a:
        case A(x, <warning descr="Too many positional patterns, expected 1">y</warning>, <warning descr="Too many positional patterns, expected 1">z</warning>):
            pass
    """);
  }

  @Test
  public void testNonStringElementInSequenceNoTypeError() {
    inspection.get().doTestByText("""
class D:
    def __init__(self):
        self.x = 0
    __match_args__ = (<warning descr="Expected type 'tuple[str, ...]', got 'tuple[Literal[\\"x\\"], Literal[1]]' instead">"x", 1</warning>)
    """);
  }

  @Test
  public void testMatchArgsInheritedFromBase() {
    inspection.get().doTestByText("""
class Base:
    __match_args__ = ("x",)
    def __init__(self, x):
        self.x = x

class Derived(Base):
    __match_args__ = ("x",)

def f(d):
    match d:
        case Derived(1):
            pass
    """);
  }

  @Test
  public void testSimplifyAsPatternNoTarget() {
    inspection.get().doTestByText("""
x = []

match x:
    case list():
        pass
    """);
  }

  @Test
  public void testSimplifyAsPatternNonBuiltinNoWarning() {
    inspection.get().doTestByText("""
class C:
    pass

c = C()
match c:
    case C() as cc:
        pass
    """);
  }

  @Test
  public void testKeywordNotInMatchArgsWithExtraPositionalNoConflict() {
    inspection.get().doTestByText("""
class P:
    __match_args__ = ("x", "y")
    def __init__(self, x, y):
        self.x = x
        self.y = y

def f(p):
    match p:
        case P(1, 2, <warning descr="Too many positional patterns, expected 2">3</warning>, z=0):
            pass
    """);
  }

  @Test
  public void testExactPositionalCountNoWarning() {
    inspection.get().doTestByText("""
class P:
    __match_args__ = ("x", "y")
    def __init__(self, x, y):
        self.x = x
        self.y = y

def f(p):
    match p:
        case P(1, 2):
            pass
    """);
  }

  @Test
  public void testAllAttributesKnownInMatchArgs() {
    inspection.get().doTestByText("""
class E:
    def __init__(self):
        self.x = 0
        self.y = 0
    __match_args__ = ("x", "y")
    """);
  }

  @Test
  public void testSimplifyAsPatternInt() {
    inspection.get().doTestByText("""
x = 42

match x:
    case <weak_warning descr="Pattern can be simplified">int() as n</weak_warning>:
        pass
        """);
  }

  @Test
  public void testSimplifyAsPatternDict() {
    inspection.get().doTestByText("""
x = {}

match x:
    case <weak_warning descr="Pattern can be simplified">dict() as d</weak_warning>:
        pass
        """);
  }

  @Test
  public void testSimplifyAsPatternWithArgumentsNoWarning() {
    inspection.get().doTestByText("""
x = []

match x:
    case list(1, 2) as xs:
        pass
    """);
  }

  @Test
  public void testMatchArgsInvalidTypeList() {
    inspection.get().doTestByText("""
class D:
    __match_args__ = <warning descr="Expected type 'tuple[str, ...]', got 'list[str]' instead">["x", "y"]</warning>
    """);
  }

  @Test
  public void testMatchArgsInvalidTypeSet() {
    inspection.get().doTestByText("""
class D:
    __match_args__ = <warning descr="Expected type 'tuple[str, ...]', got 'set[str]' instead">{"x", "y"}</warning>
    """);
  }

  @Test
  public void testMatchArgsInvalidTypeNone() {
    inspection.get().doTestByText("""
class D:
    __match_args__ = <warning descr="Expected type 'tuple[str, ...]', got 'None' instead">None</warning>
    """);
  }

  @Test
  public void testMatchArgsInvalidTupleOfInts() {
    inspection.get().doTestByText("""
class D:
    __match_args__ = (<warning descr="Expected type 'tuple[str, ...]', got 'tuple[Literal[1], Literal[2], Literal[3]]' instead">1, 2, 3</warning>)
    """);
  }

  @Test
  public void testInheritedMatchArgsFromBase() {
    inspection.get().doTestByText("""
class Base:
    __match_args__ = ("x",)
    def __init__(self, x):
        self.x = x

class Derived(Base):
    pass

def f(d):
    match d:
        case Derived(1):
            pass
    """);
  }

  @Test
  public void testClassWithoutInitNoWarning() {
    inspection.get().doTestByText("""
class C:
    pass

def f(c):
    match c:
        case C(a=1):
            pass
    """);
  }

  @Test
  public void testEmptyClassWithPositionalPatternWarning() {
    inspection.get().doTestByText("""
class C:
    pass

def f(c):
    match c:
        case C(<warning descr="Class C does not support pattern matching with positional arguments">1</warning>):
            pass
    """);
  }

  // PY-86019
  @Test
  public void testFunctionPattern() {
    inspection.get().doTestByText("""
                   def f():
                       pass
                   
                   match 1:
                       case <warning descr="Class pattern requires a class, but 'f' can be 'def f() -> None'">f</warning>():
                           pass
                   """);
  }

  // PY-86019
  @Test
  public void testInstancePattern() {
    inspection.get().doTestByText("""
                   x = 1
                   match 1:
                       case <warning descr="Class pattern requires a class, but 'x' can be 'Literal[1]'">x</warning>():
                           pass
                   """);
  }

  // PY-86019
  @Test
  public void testUnionOfClassesPattern() {
    inspection.get().doTestByText("""
                   class A: pass
                   class B: pass
                   
                   def g(cond):
                       if cond:
                           c = A
                       else:
                           c = B
                       match 1:
                           case c():
                               pass
                   """);
  }

  // PY-86019
  @Test
  public void testUnionOfClassAndFunctionPattern() {
    inspection.get().doTestByText("""
                   class A: pass
                   def f(): pass
                   
                   def g(cond):
                       c = A if cond else f
                       match 1:
                           case <warning descr="Class pattern requires a class, but 'c' can be 'def f() -> None'">c</warning>():
                               pass
                   """);
  }

  // PY-86019
  @Test
  public void testAnyPattern() {
    inspection.get().doTestByText("""
                   from typing import Any
                   def g(c: Any):
                       match 1:
                           case c():
                               pass
                   """);
  }
}
