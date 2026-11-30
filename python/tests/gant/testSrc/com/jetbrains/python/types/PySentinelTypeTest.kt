// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.types

import com.intellij.idea.TestFor
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.psi.types.PySentinelType
import org.junit.jupiter.api.Test

/**
 * Type and type-checker tests for the sentinel values of [PEP 661](https://peps.python.org/pep-0661/).
 */
@Subsystems.Typing
@Components.TypeInference
@Layers.Functional
@TestFor(classes = [PySentinelType::class])
class PySentinelTypeTest : PyCodeInsightTestCase() {

  @Test
  @TestFor(issues = ["PY-88701"])
  fun `builtin sentinel in annotations`() = test("""
    MISSING = sentinel("MISSING")
    OTHER = sentinel("OTHER")

    expr = MISSING
    # └ TYPE MISSING

    def func(arg: int | MISSING = MISSING) -> None:
        expr = arg
        #      └ TYPE int | MISSING

    def bad_default(arg: int = MISSING) -> None: ... # WARNING Expected type 'int', got 'MISSING' instead

    func(1)
    func(MISSING)
    func(OTHER) # WARNING Expected type 'int | MISSING', got 'OTHER' instead

    a: object = MISSING
    b: sentinel = MISSING
    c: MISSING = MISSING
    d: int = MISSING # WARNING Expected type 'int', got 'MISSING' instead
    e: MISSING = OTHER # WARNING Expected type 'MISSING', got 'OTHER' instead
    f: MISSING = object() # WARNING Expected type 'MISSING', got 'object' instead
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-88701"])
  fun `builtin sentinel narrowing`() = test("""
    from typing import assert_type

    MISSING = sentinel("MISSING")

    def func(arg: int | MISSING = MISSING) -> None:
        if arg is MISSING:
            assert_type(arg, MISSING)
        else:
            assert_type(arg, int)
        if arg is not MISSING:
            assert_type(arg, int)
        if arg in (MISSING,):
            assert_type(arg, MISSING)
        if arg not in (MISSING,):
            assert_type(arg, int)

    def from_object(arg: object) -> None:
        if arg is MISSING:
            assert_type(arg, MISSING)
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-88701"])
  fun `typing_extensions Sentinel`() = test("""
    from typing_extensions import Sentinel, assert_type

    MISSING = Sentinel('MISSING')

    def func(arg: int | MISSING = MISSING) -> None:
        if arg is MISSING:
            assert_type(arg, MISSING)
        else:
            assert_type(arg, int)

    func(MISSING)
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-88701"])
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON314)
  fun `typing_extensions sentinel before Python 3_15`() = test("""
    import typing_extensions as te
    from typing_extensions import Sentinel

    MISSING = te.sentinel("MISSING")
    OTHER = Sentinel("OTHER")

    def func(arg: int | MISSING | OTHER = MISSING) -> None:
        if arg is MISSING:
            te.assert_type(arg, MISSING)
        elif arg is OTHER:
            te.assert_type(arg, OTHER)
        else:
            te.assert_type(arg, int)

    expr = OTHER
    # └ TYPE OTHER
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-88701"])
  fun `sentinel name need not match the variable`() = test("""
    from typing_extensions import Sentinel, assert_type

    MISSING = Sentinel("<MISSING>")
    OTHER = sentinel("SOMETHING_ELSE")

    def func(arg: int | MISSING | OTHER = MISSING) -> None:
        if arg is MISSING:
            assert_type(arg, MISSING)
        else:
            assert_type(arg, int | OTHER)

    func(OTHER)
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-88701"])
  fun `sentinel from another file`() = test("""
    from mod import MISSING, func

    def local(arg: str | MISSING = MISSING) -> None:
        if arg is not MISSING:
            expr = arg
            #      └ TYPE str

    func(MISSING)
    func("a") # WARNING Expected type 'int | MISSING', got 'Literal["a"]' instead
    expr = func
    #└ TYPE def func(arg: int | MISSING = ...) -> None
    """.trimIndent(), "mod.py" to """
    MISSING = sentinel("MISSING")

    def func(arg: int | MISSING = MISSING) -> None: ...
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-88701"])
  fun `sentinel in a class body`() = test("""
    from typing import assert_type

    class MyClass:
        NotGiven = sentinel("MyClass.NotGiven")
        Plain = sentinel("Plain")
        Other = sentinel("Other.Name")

        class Inner:
            Nested = sentinel("MyClass.Inner.Nested")

        def method(self, arg: int | NotGiven = NotGiven) -> None:
            if arg is MyClass.NotGiven:
                assert_type(arg, MyClass.NotGiven)
            else:
                assert_type(arg, int)

    expr = MyClass.Plain
    #└ TYPE Plain
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-88701"])
  fun `sentinel in a function`() = test("""
    from typing import assert_type

    def outer() -> None:
        LOCAL = sentinel("LOCAL")
        OTHER = sentinel("OTHER")

        def inner(arg: int | LOCAL = LOCAL) -> None:
            if arg is not LOCAL:
                assert_type(arg, int)

        inner(LOCAL)
        inner(OTHER) # WARNING Expected type 'int | LOCAL', got 'OTHER' instead
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-88701"])
  fun `annotated sentinel is not a type`() = test("""
    from typing import Final

    FIN: Final = sentinel("FIN")

    def func(arg: int | FIN = FIN) -> None: ...
    #             ^^^^^^^^^ WARNING Invalid type annotation
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-88701"])
  fun `a user class named Sentinel creates no sentinel`() = test("""
    class Sentinel:
        def __init__(self, name: str) -> None: ...

    MISSING = Sentinel("OTHER")

    expr = MISSING
    # └ TYPE Sentinel
    """.trimIndent())
}
