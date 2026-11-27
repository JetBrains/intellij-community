// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections

import com.intellij.idea.TestFor
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyInspectionFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/inspections/PyAssertTypeInspection")
@Subsystems.Inspections
@Layers.Functional
class PyAssertTypeInspectionTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val inspection by pyInspectionFixture(moduleFixture, PyAssertTypeInspection::class.java)

  @Test
  fun `test basic`() {
    inspection.doTestByText(
      """
        from typing import assert_type

        def greet(name: str) -> None:
          assert_type(name, str)  # OK, inferred type of `name` is `str`
          assert_type(<warning descr="Expected type 'int', got 'str' instead">name</warning>, int)

          assert_type(<warning descr="Expected type 'Unknown', got 'str' instead">name</warning>, "")
          assert_type(<warning descr="Expected type 'Unknown', got 'str' instead">name</warning>, unresolved)
      """.trimIndent()
    )
  }

  // PY-81606
  @Test
  fun `test callable`() {
    inspection.doTestByText("""
      from typing import assert_type, Callable

      def func1(x: int, /) -> int:
          return 1

      assert_type(func1, Callable[[int], int])
      assert_type(<warning descr="Expected type '(int) -> str', got 'def func1(x: int, /) -> int' instead">func1</warning>, Callable[[int], str])
      assert_type(<warning descr="Expected type '(str) -> int', got 'def func1(x: int, /) -> int' instead">func1</warning>, Callable[[str], int])
      
      def func2(x: int) -> int:
          return 1

      assert_type(<warning descr="Expected type '(int) -> int', got 'def func2(x: int) -> int' instead">func2</warning>, Callable[[int], int])
    """.trimIndent())
  }

  // PY-76860
  @Test
  fun `test type Self in class methods`() {
    inspection.doTestByText("""
        from typing import Self, assert_type
        class Shape:
             @classmethod
             def from_config(cls, config: dict[str, float]) -> Self:
                 assert_type(cls, type[Self])
                 assert_type(<warning descr="Expected type 'Self@Shape', got 'type[Self@Shape]' instead">cls</warning>, Self) # E
                 ...
             
             def normal_method(self) -> Self:
                 assert_type(<warning descr="Expected type 'type[Self@Shape]', got 'Self@Shape' instead">self</warning>, type[Self]) # E
                 assert_type(self, Self) 
                 ...
    """.trimIndent())
  }

  /**
   * `Any` and `Unknown` are one gradual type, so `assert_type` must accept either spelling in a nested
   * position too. An omitted type argument gives `Unknown`, the way `ty` and `basedpyright` show it.
   */
  @TestFor(issues = ["PY-91107"])
  @Test
  fun `test Unknown matches Any in a nested position`() {
    inspection.doTestByText("""
      from typing import Any, Generic, TypeVar, assert_type

      T = TypeVar("T")

      class Node(Generic[T]):
          label: T
          def __init__(self, label: T | None = None) -> None: ...

      def func(p: list, q: dict, r: tuple) -> None:
          assert_type(p, list[Any])
          assert_type(q, dict[Any, Any])
          assert_type(r, tuple[Any, ...])
          assert_type(Node(), Node[Any])
          assert_type(Node().label, Any)

      def still_reports_a_real_mismatch(p: list[int]) -> None:
          assert_type(<warning descr="Expected type 'list[str]', got 'list[int]' instead">p</warning>, list[str])
    """.trimIndent())
  }

  @TestFor(issues = ["PY-92701"])
  @Test
  fun `test failed assert_type offers no replacement and reveal_type offers no intention to write it`() {
    inspection.doTestByText("""
      from typing import assert_type, reveal_type

      def f(x: int | None) -> None:
          assert_type(<warning descr="Expected type 'int', got 'int | None' instead">x</warning>, int)
          reveal_<caret>type(x)
      """.trimIndent())
    // FIXME: the fixes also have 'Replace with assert_type(x, int | None)'
    assertEquals(listOf("Inspection 'Violated 'typing.assert_type'' options"), inspection.fixture.getAllQuickFixes().map { it.text })
    // FIXME: an intention writes 'assert_type(x, int | None)'
    assertEquals(emptyList<String>(), inspection.fixture.availableIntentions.map { it.text }.filter { "assert_type(" in it })
  }
}
