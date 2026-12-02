// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.idea.TestFor
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.validation.UnsupportedFeatures
import org.junit.jupiter.api.Test

@TestFor(issues = ["PY-52994"], classes = [PyCompatibilityInspection::class, UnsupportedFeatures::class])
@Subsystems.Inspections
@Layers.Functional
class PyCompatibilityParameterizedBuiltinTest : PyCodeInsightTestCase() {
  override val defaultInspections: Set<Class<out LocalInspectionTool>> = setOf(PyCompatibilityInspection::class.java)

  @Test
  fun `evaluated parameterized builtins`() = test("""
    import builtins
    #^^^^^^^^^^^^^^ WARNING Python version 2.7 does not have module 'builtins'

    a: list[str] = []
    #│ ^^^^^^^^^ WARNING Python versions 2.7, 3.7, 3.8 do not support parameterizing the builtin 'list'
    #^^^^^^^^^^^ WARNING Python version 2.7 does not support variable annotations

    def f(x: dict[str, int]) -> tuple[int, ...]:
    #        │                  ^^^^^^^^^^^^^^^ WARNING Python versions 2.7, 3.7, 3.8 do not support parameterizing the builtin 'tuple'
    #        ^^^^^^^^^^^^^^ WARNING Python versions 2.7, 3.7, 3.8 do not support parameterizing the builtin 'dict'
        return ()

    class C:
        attr: set[int]
    #       │ ^^^^^^^^ WARNING Python versions 2.7, 3.7, 3.8 do not support parameterizing the builtin 'set'
    #       ^^^^^^^^^^ WARNING Python version 2.7 does not support variable annotations

    b: list[frozenset[int]] = []
    #│ │    ^^^^^^^^^^^^^^ WARNING Python versions 2.7, 3.7, 3.8 do not support parameterizing the builtin 'frozenset'
    #│ ^^^^^^^^^^^^^^^^^^^^ WARNING Python versions 2.7, 3.7, 3.8 do not support parameterizing the builtin 'list'
    #^^^^^^^^^^^^^^^^^^^^^^ WARNING Python version 2.7 does not support variable annotations
    c = type[int]
    #   ^^^^^^^^^ WARNING Python versions 2.7, 3.7, 3.8 do not support parameterizing the builtin 'type'
    d = builtins.list[int]
    #   ^^^^^^^^^^^^^^^^^^ WARNING Python versions 2.7, 3.7, 3.8 do not support parameterizing the builtin 'list'

    def outer():
        class Inner:
            attr: dict[str, int]
    #           │ ^^^^^^^^^^^^^^ WARNING Python versions 2.7, 3.7, 3.8 do not support parameterizing the builtin 'dict'
    #           ^^^^^^^^^^^^^^^^ WARNING Python version 2.7 does not support variable annotations
    """.trimIndent())

  @Test
  fun `parameterized standard library classes`() = test("""
    import collections
    import collections.abc
    #      ^^^^^^^^^^^^^^^ WARNING Python version 2.7 does not have module collections.abc
    import contextlib as cl
    import re
    from collections import deque, OrderedDict
    from collections.abc import Iterable, Set as AbstractSet
    #    ^^^^^^^^^^^^^^^ WARNING Python version 2.7 does not have module collections.abc

    a = collections.defaultdict[str, int]
    #   ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ WARNING Python versions 2.7, 3.7, 3.8 do not support parameterizing 'collections.defaultdict'
    b = collections.abc.Mapping[str, int]
    #   ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ WARNING Python versions 2.7, 3.7, 3.8 do not support parameterizing 'collections.abc.Mapping'
    c = cl.AbstractContextManager[int]
    #   ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ WARNING Python versions 2.7, 3.7, 3.8 do not support parameterizing 'contextlib.AbstractContextManager'
    d = re.Pattern[str]
    #   ^^^^^^^^^^^^^^^ WARNING Python versions 2.7, 3.7, 3.8 do not support parameterizing 're.Pattern'
    e = deque[int]
    #   ^^^^^^^^^^ WARNING Python versions 2.7, 3.7, 3.8 do not support parameterizing 'collections.deque'
    f = OrderedDict[str, int]
    #   ^^^^^^^^^^^^^^^^^^^^^ WARNING Python versions 2.7, 3.7, 3.8 do not support parameterizing 'collections.OrderedDict'
    g = Iterable[int]
    #   ^^^^^^^^^^^^^ WARNING Python versions 2.7, 3.7, 3.8 do not support parameterizing 'collections.abc.Iterable'
    h = AbstractSet[int]
    #   ^^^^^^^^^^^^^^^^ WARNING Python versions 2.7, 3.7, 3.8 do not support parameterizing 'collections.abc.Set'

    def func(x: collections.abc.Callable[[int], str]) -> collections.Counter[str]:
    #           │                                        ^^^^^^^^^^^^^^^^^^^^^^^^ WARNING Python versions 2.7, 3.7, 3.8 do not support parameterizing 'collections.Counter'
    #           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ WARNING Python versions 2.7, 3.7, 3.8 do not support parameterizing 'collections.abc.Callable'
        pass
    """.trimIndent())

  @Test
  fun `typing aliases of the standard library classes`() = test("""
    import typing
    from typing import Deque, Iterable, Pattern

    a = typing.Mapping[str, int]
    b = Deque[int]
    c = Iterable[int]
    d = Pattern[str]
    """.trimIndent())

  @Test
  fun `subscription of a class that shadows a standard library class`() = test("""
    from typing import Generic, TypeVar

    T = TypeVar("T")

    class deque(Generic[T]):
        pass

    a = deque[int]
    """.trimIndent())

  @Test
  fun `parameterized builtins that the interpreter does not evaluate`() = test("""
    def f():
        local: list[int] = []
    #        ^^^^^^^^^^^ WARNING Python version 2.7 does not support variable annotations

    a: "list[str]" = []
    #^^^^^^^^^^^^^ WARNING Python version 2.7 does not support variable annotations
    b = []  # type: list[int]

    def g(x):
        # type: (dict[str, int]) -> None
        pass
    """.trimIndent())

  @Test
  fun `parameterized builtins with postponed evaluation of annotations`() = test("""
    from __future__ import annotations

    a: list[str] = []
    #^^^^^^^^^^^ WARNING Python version 2.7 does not support variable annotations

    def f(x: dict[str, int]) -> tuple[int, ...]:
        return ()

    b = list[int]
    #   ^^^^^^^^^ WARNING Python versions 2.7, 3.7, 3.8 do not support parameterizing the builtin 'list'
    """.trimIndent())

  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON38, testFileName = "aaa.pyi")
  fun `parameterized builtins in a stub`() = test("""
    a: list[str]

    def f(x: dict[str, int]) -> tuple[int, ...]: ...
    """.trimIndent())

  @Test
  fun `subscription of a class that shadows a builtin`() = test("""
    from typing import Generic, TypeVar

    T = TypeVar("T")

    class list(Generic[T]):
        pass

    a: list[str] = []
    #^^^^^^^^^^^ WARNING Python version 2.7 does not support variable annotations
    """.trimIndent())

  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON38)
  fun `parameterized builtin at the language level of the file`() = test("""
    a: list[str] = []
    #│ ^^^^^^^^^ ERROR Python version 3.8 does not support parameterizing the builtin 'list'
    #│ ^^^^^^^^^ WARNING Python versions 2.7, 3.7 do not support parameterizing the builtin 'list'
    #^^^^^^^^^^^ WARNING Python version 2.7 does not support variable annotations
    """.trimIndent())

  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON39)
  @TestInspections(disableInspections = [PyCompatibilityInspection::class])
  fun `parameterized builtin at the first language level that supports it`() = test("""
    a: list[str] = []
    """.trimIndent())

  @Test
  fun `replace with the typing alias`() = testQuickFix(
    """
    def func(xs: li<caret>st[int]):
        pass
    """.trimIndent(),
    PyPsiBundle.message("QFIX.replace.with.typing.alias"),
    """
    from typing import List


    def func(xs: List[int]):
        pass
    """.trimIndent())

  @Test
  fun `add the future import of annotations`() = testQuickFix(
    """
    def func(xs: li<caret>st[int]):
        pass
    """.trimIndent(),
    PyPsiBundle.message("QFIX.add.from.future.import.annotations"),
    """
    from __future__ import annotations


    def func(xs: list[int]):
        pass
    """.trimIndent())

  @Test
  fun `replace a standard library class with the typing alias`() = testQuickFix(
    """
    import collections.abc


    def func(xs: collections.abc.Se<caret>t[int]):
        pass
    """.trimIndent(),
    PyPsiBundle.message("QFIX.replace.with.typing.alias"),
    """
    import collections.abc

    from typing import AbstractSet


    def func(xs: AbstractSet[int]):
        pass
    """.trimIndent())

  @Test
  fun `no typing alias with the name of the imported class`() = assertNoQuickFix(
    """
    from collections.abc import Iterable


    def func(xs: Iter<caret>able[int]):
        pass
    """.trimIndent(),
    PyPsiBundle.message("QFIX.replace.with.typing.alias"))

  @Test
  fun `no future import of annotations outside an annotation`() = assertNoQuickFix(
    """
    xs = li<caret>st[int]
    """.trimIndent(),
    PyPsiBundle.message("QFIX.add.from.future.import.annotations"))
}
