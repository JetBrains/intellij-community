// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections

import com.intellij.idea.TestFor
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.PythonFileType
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyInspectionFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/inspections/PyStringConversionWithoutDunderMethodInspection")
@Subsystems.Inspections
@Layers.Functional
class PyStringConversionWithoutDunderMethodInspectionTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val inspection by pyInspectionFixture(moduleFixture, PyStringConversionWithoutDunderMethodInspection::class.java)

  @Test
  fun `test None`(): Unit = inspection.doTestByText("""
    f"{None}"  
  """.trimIndent())

  @Test
  fun `test generator`(): Unit = inspection.doTestByText("""
    f"{<weak_warning descr="Type 'Generator[int, Unknown, None]' doesn't define '__str__', '__repr__', or '__format__', so the result might not be useful">(_ for _ in range(10))</weak_warning>}"
  """.trimIndent())

  @Test
  fun `test function`(): Unit = inspection.doTestByText("""
    def f(): ...
    f"{<weak_warning descr="Type 'FunctionType' string value might not be useful">f</weak_warning>}"
  """.trimIndent())

  @Test
  fun `test zip`(): Unit = inspection.doTestByText("""
    def f(): ...
    f"{<weak_warning descr="Type 'zip[Any]' doesn't define '__str__', '__repr__', or '__format__', so the result might not be useful">zip()</weak_warning>}"
  """.trimIndent())

  @Test
  fun `test super`(): Unit = inspection.doTestByText("""
    def f(): ...
    f"{super()}"
  """.trimIndent())

  @Test
  fun `test str call without dunder methods`(): Unit = inspection.doTestByText("""
    class A:
        pass

    str(<weak_warning descr="Type 'A' doesn't define '__str__' or '__repr__', so the result might not be useful">A()</weak_warning>)
    """.trimIndent())

  @Test
  fun `test str call with dunder str`(): Unit = inspection.doTestByText("""
    class A:
        def __str__(self):
            return "A instance"

    str(A())
    """.trimIndent())

  @Test
  fun `test str call with dunder repr`(): Unit = inspection.doTestByText("""
    class A:
        def __repr__(self):
            return "A()"

    str(A())
    """.trimIndent())

  @Test
  fun `test str call with dunder format`(): Unit = inspection.doTestByText("""
    class A:
        def __format__(self, format_spec):
            return f"A formatted with {format_spec}"

    str(<weak_warning descr="Type 'A' doesn't define '__str__' or '__repr__', so the result might not be useful">A()</weak_warning>)
    """.trimIndent())

  @Test
  fun `test format call without dunder methods`(): Unit = inspection.doTestByText("""
    class A:
        pass

    format(<weak_warning descr="Type 'A' doesn't define '__str__', '__repr__', or '__format__', so the result might not be useful">A()</weak_warning>)
    """.trimIndent())

  @Test
  fun `test format call with repr method`(): Unit = inspection.doTestByText("""
    class A:
        def __repr__(self): ...

    format(A())
    """.trimIndent())

  @Test
  fun `test format call with str method`(): Unit = inspection.doTestByText("""
    class A:
        def __str__(self): ...

    format(A())
    """.trimIndent())

  @Test
  fun `test inherited dunder methods`(): Unit = inspection.doTestByText("""
    class Base:
        def __str__(self):
            return "Base"

    class Derived(Base):
        pass

    str(Derived())
    """.trimIndent())

  @TestFor(issues = ["PY-91292"])
  @Test
  fun `test should not warn for builtin types`(): Unit = inspection.doTestByText("""
    repr(42)
    repr((1, 2, 3))
    repr([1, 2, 3])
    repr({"key": "value"})
    repr(None)
    repr(True)
    repr("asdf")
    """.trimIndent())

  @TestFor(issues = ["PY-89082"])
  @Test
  fun `test should not warn for pathlib`(): Unit = inspection.doTestByText("""
    from pathlib import PurePath

    repr(PurePath())
    str(PurePath())
    format(PurePath())
    """.trimIndent())

  @Test
  fun `test should warn for object`(): Unit = inspection.doTestByText("""
    repr(<weak_warning descr="Type 'object' string value might not be useful">object()</weak_warning>)
    """.trimIndent())

  @Test
  fun `test should warn for type`(): Unit = inspection.doTestByText("""
    str(<weak_warning descr="Type 'type' string value might not be useful">int</weak_warning>)
    """.trimIndent())

  @Test
  fun `test repr call without dunder methods`(): Unit = inspection.doTestByText("""
    class A:
        pass

    repr(<weak_warning descr="Type 'A' doesn't define '__repr__', so the result might not be useful">A()</weak_warning>)
    """.trimIndent())

  @Test
  fun `test repr call with dunder repr`(): Unit = inspection.doTestByText("""
    class A:
        def __repr__(self):
            return "A()"

    repr(A())
    """.trimIndent())

  @Test
  fun `test repr call with dunder str`(): Unit = inspection.doTestByText("""
    class A:
        def __str__(self):
            return "A instance"

    repr(<weak_warning descr="Type 'A' doesn't define '__repr__', so the result might not be useful">A()</weak_warning>)
    """.trimIndent())

  @Test
  fun `test f-string without dunder methods`(): Unit = inspection.doTestByText("""
    class A:
        pass

    f"{<weak_warning descr="Type 'A' doesn't define '__str__', '__repr__', or '__format__', so the result might not be useful">A()</weak_warning>}"
    """.trimIndent())

  @Test
  fun `test f-string string`(): Unit = inspection.doTestByText("""
    class A:
        def __format__(self, format_spec): ...

    f"{<weak_warning descr="Type 'A' doesn't define '__str__' or '__repr__', so the result might not be useful">A()</weak_warning>!s}"
    """.trimIndent())

  @Test
  fun `test f-string repr`(): Unit = inspection.doTestByText("""
    class A:
        def __str__(self): ...
        
        def __format__(self, format_spec): ...

    f"{<weak_warning descr="Type 'A' doesn't define '__repr__', so the result might not be useful">A()</weak_warning>!r}"
    """.trimIndent())

  @Test
  fun `test f-string debug`(): Unit = inspection.doTestByText("""
    class A:
        def __str__(self): ...
        
        def __format__(self, format_spec): ...

    f"{<weak_warning descr="Type 'A' doesn't define '__repr__', so the result might not be useful">A()</weak_warning>=}"
    """.trimIndent())

  @Test
  fun `test f-string with dunder str`(): Unit = inspection.doTestByText("""
    class A:
        def __str__(self):
            return "A instance"

    f"{A()}"
    """.trimIndent())

  @Test
  fun `test f-string with dunder repr`(): Unit = inspection.doTestByText("""
    class A:
        def __repr__(self):
            return "A()"

    f"{A()}"
    """.trimIndent())

  @Test
  fun `test f-string with dunder format`(): Unit = inspection.doTestByText("""
    class A:
        def __format__(self):
            return "A()"

    f"{A()}"
    """.trimIndent())

  @Test
  fun `test print call without dunder methods`(): Unit = inspection.doTestByText("""
    class A:
        pass

    print(<weak_warning descr="Type 'A' doesn't define '__str__' or '__repr__', so the result might not be useful">A()</weak_warning>, <weak_warning descr="Type 'A' doesn't define '__str__' or '__repr__', so the result might not be useful">A()</weak_warning>)
    """.trimIndent())

  @Test
  fun `test print call with dunder str`(): Unit = inspection.doTestByText("""
    class A:
        def __str__(self):
            return "A instance"

    print(A())
    """.trimIndent())

  @Test
  fun `test print with keyword arguments`(): Unit = inspection.doTestByText("""
    class A:
        pass

    print(
        <weak_warning descr="Type 'A' doesn't define '__str__' or '__repr__', so the result might not be useful">A()</weak_warning>,
        file=A(),
    )
    """.trimIndent())

  @Test
  fun `test union reports`(): Unit = inspection.doTestByText("""
    class A:
        def __str__(self): pass
    
    class B:
        pass
    
    def f(ab: A | B):
        str(<weak_warning descr="Type 'B' doesn't define '__str__' or '__repr__', so the result might not be useful">ab</weak_warning>)
    """.trimIndent())

  @Test
  fun `test union doesn't report`(): Unit = inspection.doTestByText("""
    class A:
        def __str__(self): pass
    
    class B:
        def __str__(self): pass
    
    def f(ab: A | B):
        str(ab)
    """.trimIndent())

  @Test
  fun `test intersection reports`(): Unit = inspection.doTestByText("""
    class A:
        pass
    
    class B:
        pass
    
    def f(ab: A & B):
        str(<weak_warning descr="Type 'A & B' doesn't define '__str__' or '__repr__', so the result might not be useful">ab</weak_warning>)
    """.trimIndent())

  @Test
  fun `test intersection doesn't report`(): Unit = inspection.doTestByText("""
    class A:
        def __str__(self): pass
    
    class B:
        pass
    
    def f(ab: A & B):
        str(ab)
    """.trimIndent())

  @Test
  fun `test derived from a builtin`(): Unit = inspection.doTestByText("""
    class A(int): ...
    
    str(A())    
    """.trimIndent())

  // The MRO puts a base of the subclass after `zip`, so the walk must not stop at `zip`.
  // A parameter gives the type `MyZip`, because `zip.__new__` in typeshed returns a plain `zip`.
  @TestFor(issues = ["PY-89986"])
  @Test
  fun `test derived from a reported type and a base with dunder str`(): Unit = inspection.doTestByText("""
    class Named:
        def __str__(self): ...

    class MyZip(zip, Named): ...

    class PlainZip(zip): ...

    def f(named: MyZip, plain: PlainZip):
        str(named)
        str(<weak_warning descr="Type 'PlainZip' doesn't define '__str__' or '__repr__', so the result might not be useful">plain</weak_warning>)
    """.trimIndent())

  @Test
  fun `test quickfix add to ignored types removes warning`() {
    inspection.fixture.configureByText(PythonFileType.INSTANCE, """
      class A: ...
      
      str(<caret>A())
    """.trimIndent())
    inspection.fixture.enableInspections(inspection.allInspectionClasses)

    val action = inspection.fixture.findSingleIntention(
      PyPsiBundle.message("INSP.string.conversion.add.to.ignored.types", "A"))
    inspection.fixture.launchAction(action)

    inspection.fixture.checkHighlighting(true, false, true)
  }

  @Test
  fun `test quickfix remove from reported types removes warning`() {
    inspection.fixture.configureByText(PythonFileType.INSTANCE, """
      def f(): ...
      f"{<caret>f}"
    """.trimIndent())
    inspection.fixture.enableInspections(inspection.allInspectionClasses)

    val action = inspection.fixture.findSingleIntention(
      PyPsiBundle.message("INSP.string.conversion.remove.from.reported.types", "FunctionType"))
    inspection.fixture.launchAction(action)

    inspection.fixture.checkHighlighting(true, false, true)
  }

  @Test
  fun `test dataclass reports`(): Unit = inspection.doTestByText("""
    from dataclasses import dataclass

    @dataclass(repr=False)
    class ReprFalse: ...

    print(<weak_warning descr="Type 'ReprFalse' doesn't define '__str__' or '__repr__', so the result might not be useful">ReprFalse()</weak_warning>)
    """.trimIndent())

  @Test
  fun `test dataclass doesn't report`(): Unit = inspection.doTestByText("""
    from dataclasses import dataclass

    @dataclass
    class ReprTrue: ...

    print(ReprTrue())
    """.trimIndent())

  @TestFor(issues = ["PY-91292"])
  @Test
  fun `test should not warn for a string literal`(): Unit = inspection.doTestByText("""
    print("hello world")
    str(123456)
    f"{1.5}"
    print([1, 2, 3])
    """.trimIndent())

  @TestFor(issues = ["PY-89218"])
  @Test
  fun `test should not warn for a regular expression`(): Unit = inspection.doTestByText("""
    import re

    regex = re.compile("")
    print(regex)
    print(regex.search(""))
    """.trimIndent())

  @TestFor(issues = ["PY-89986"])
  @Test
  fun `test should not warn for an ip address`(): Unit = inspection.doTestByText("""
    from ipaddress import IPv4Address, IPv6Address

    str(IPv4Address("127.0.0.1"))
    str(IPv6Address("::1"))
    """.trimIndent())

  @TestFor(issues = ["PY-89483"])
  @Test
  fun `test dunder new call is not a string conversion`(): Unit = inspection.doTestByText("""
    class A(str):
        def __new__(cls):
            return super().__new__(cls)

    str.__new__(A)
    """.trimIndent())

  // A class declared in a .pyi stub usually omits __str__/__repr__/__format__ that the runtime .py defines.
  @TestFor(issues = ["PY-89004"])
  @Test
  fun testStubMethodResolvedToImplementation(): Unit = inspection.doMultiFileTestByText("""
      from mod import A, B
    
      class C(B): ...
    
      str(A())
      str(B())
      str(C())
    """.trimIndent())

  // A .pyi stub often flattens a private base that only the runtime .py declares.
  @TestFor(issues = ["PY-89986"])
  @Test
  fun testStubHidesImplementationBase(): Unit = inspection.doMultiFileTestByText("""
      from mod import A

      str(A())
    """.trimIndent())

  @TestFor(issues = ["PY-89004"])
  @Test
  fun testStubMethodMissingInImplementation(): Unit = inspection.doMultiFileTestByText("""
    from mod import A, B
    
    class C(B): ...
    
    str(<weak_warning descr="Type 'A' doesn't define '__str__' or '__repr__', so the result might not be useful">A()</weak_warning>)
    str(<weak_warning descr="Type 'B' doesn't define '__str__' or '__repr__', so the result might not be useful">B()</weak_warning>)
    str(<weak_warning descr="Type 'C' doesn't define '__str__' or '__repr__', so the result might not be useful">C()</weak_warning>)
    """.trimIndent())

  @TestFor(issues = ["PY-92962"])
  @Test
  fun `test native stdlib types without skeletons`(): Unit = inspection.doTestByText("""
    import datetime
    import io
    import itertools

    class Tz(datetime.tzinfo):
        pass

    str(<weak_warning descr="Type 'BytesIO' doesn't define '__str__' or '__repr__', so the result might not be useful">io.BytesIO()</weak_warning>)
    str(<weak_warning descr="Type 'chain[Unknown]' doesn't define '__str__' or '__repr__', so the result might not be useful">itertools.chain()</weak_warning>)
    str(<weak_warning descr="Type 'Tz' doesn't define '__str__' or '__repr__', so the result might not be useful">Tz()</weak_warning>)
    str(open("f.txt"))
    str(datetime.date.today())
    str(io.StringIO().getvalue())
    """.trimIndent())
}
