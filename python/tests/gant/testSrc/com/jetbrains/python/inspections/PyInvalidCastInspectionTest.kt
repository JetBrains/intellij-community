// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections

import com.intellij.idea.TestFor
import com.intellij.openapi.util.registry.Registry
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.PythonFileType
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyTestFixture.Companion.fixme
import com.jetbrains.python.fixtures.pyInspectionFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import org.junit.ComparisonFailure
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/inspections/PyInvalidCastInspection")
@Subsystems.Inspections
@Layers.Functional
class PyInvalidCastInspectionTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val inspectionFixture by pyInspectionFixture(moduleFixture, PyInvalidCastInspection::class.java)

  @Test
  fun `test basic`() {
    inspectionFixture.doTestByText(
      """
        from typing import cast

        <warning descr="Cast of type 'Literal[\"a\"]' to type 'int' may be a mistake because they are not in the same inheritance hierarchy. If this was intentional, cast the expression to 'object' first.">cast(int, "a")</warning>
        <warning descr="Cast of type 'list[str]' to type 'list[int]' may be a mistake because they are not in the same inheritance hierarchy. If this was intentional, cast the expression to 'object' first.">cast(list[int], ["a"])</warning>

        cast(int, object())  # ok
        cast(object, 1)  # ok

        # variance of generic type arguments is ignored by default
        lint = [1, 2, 3]
        cast(list[object], lint)  # ok
      """.trimIndent()
    )
  }

  @Test
  fun `test Any`() {
    inspectionFixture.doTestByText(
      """
        from typing import cast
        
        cast(Any, 1)  # ok
        any: Any = 1
        cast(int, any)  # ok
      """.trimIndent()
    )
  }

  /**
   * test that the common super type is shown in the error message
   */
  @Test
  fun `test common super type`() {
    inspectionFixture.doTestByText(
      """
        from typing import cast
        
        class A: pass
        
        class B1(A): pass
        class B2(A): pass
        
        <warning descr="Cast of type 'B1' to type 'B2' may be a mistake because they are not in the same inheritance hierarchy. If this was intentional, cast the expression to 'A' first.">cast(B2, B1())</warning>
      """.trimIndent()
    )
  }

  @TestFor(issues = ["PY-83156"])
  @Test
  fun `test generic variance check enabled`() {
    Registry.get("python.subtypechecks.respect.variance").setValue(true, inspectionFixture.testRootDisposable)

    inspectionFixture.fixture.configureByText(
      PythonFileType.INSTANCE,
      """
        from typing import cast, Sequence

        lint = [1, 2, 3]
        <warning descr="Cast of type 'list[int]' to type 'list[object]' may be a mistake because they differ in invariant type arguments">cast(list[object], lint)</warning>

        cast(Sequence[object], lint)  # ok
      """.trimIndent()
    )
    val inspection = PyInvalidCastInspection()
    inspection.ignoreGenericVariance = false
    inspectionFixture.fixture.enableInspections(inspection)
    inspectionFixture.fixture.checkHighlighting(true, false, true)
  }

  /**
   * test that invariant generics are reported when the "ignore variance" option is disabled
   */
  @Test
  fun `test generic variance reported when option disabled`() {
    val inspection = PyInvalidCastInspection()
    inspection.ignoreGenericVariance = false
    inspectionFixture.fixture.configureByText(
      PythonFileType.INSTANCE,
      """
        from typing import cast, Sequence

        lint = [1, 2, 3]
        <warning descr="Cast of type 'list[int]' to type 'list[object]' may be a mistake because they are not in the same inheritance hierarchy. If this was intentional, cast the expression to 'object' first.">cast(list[object], lint)</warning>

        cast(Sequence[object], lint)  # ok
      """.trimIndent()
    )
    inspectionFixture.fixture.enableInspections(inspection)
    fixme("PY-89564", ComparisonFailure::class.java,
          "Cast of type 'list[int]' to type 'list[object]' may be a mistake because they are not in the same inheritance hierarchy. If this was intentional, cast the expression to 'object' first."
    ) {
      inspectionFixture.fixture.checkHighlighting(true, false, true)
    }
  }

  /**
   * test that a TypedDict is treated as a dict by default, so casts between a dict and a TypedDict are allowed
   */
  @Test
  fun `test typed dict treated as dict by default`() {
    inspectionFixture.doTestByText(
      """
        from typing import TypedDict, cast

        class TD(TypedDict):
            x: int

        def f(data: dict[str, object]):
            cast(TD, data)  # ok
            cast(dict[str, object], TD(x=1))  # ok
      """.trimIndent()
    )
  }

  /**
   * test that casting a dict to a TypedDict is reported when the "ignore TypedDict structure" option is disabled
   */
  @Test
  fun `test typed dict reported when option disabled`() {
    val inspection = PyInvalidCastInspection()
    inspection.ignoreTypedDictStructure = false
    inspectionFixture.fixture.configureByText(
      PythonFileType.INSTANCE,
      """
        from typing import TypedDict, cast

        class TD(TypedDict):
            x: int

        def f(data: dict[str, object]):
            <warning descr="Cast of type 'dict[str, object]' to type 'TD' may be a mistake because they are not in the same inheritance hierarchy. If this was intentional, cast the expression to 'object' first.">cast(TD, data)</warning>
      """.trimIndent()
    )
    inspectionFixture.fixture.enableInspections(inspection)
    inspectionFixture.fixture.checkHighlighting(true, false, true)
  }

  @Test
  fun `test quickfix add intermediate cast`() {
    val text = """
        from typing import cast
        
        class A: pass
        
        class B1(A): pass
        class B2(A): pass
        
        <warning descr="Cast of type 'B1' to type 'B2' may be a mistake because they are not in the same inheritance hierarchy. If this was intentional, cast the expression to 'A' first."><caret>cast(B2, B1())</warning>
      """.trimIndent()
    inspectionFixture.fixture.configureByText(PythonFileType.INSTANCE, text)
    inspectionFixture.configureInspection()
    val hint = PyPsiBundle.message("QFIX.add.intermediate.cast", "A")
    val action = inspectionFixture.fixture.findSingleIntention(hint)
    inspectionFixture.fixture.launchAction(action)
    inspectionFixture.fixture.checkResult(
      """
        from typing import cast
        
        class A: pass
        
        class B1(A): pass
        class B2(A): pass
        
        cast(B2, cast(A, B1()))
      """.trimIndent()
    )
  }

  @Test
  fun `test subtype-related unions`() {
    inspectionFixture.doTestByText("""
      from typing import cast, Literal
      
      type AB = Literal["a", "b"]
      type BC = Literal["b", "c"]
      
      def foo(x: AB):
        cast(BC, x)  # ok
        
      class A1: ...
      class A2(A1): ...
      
      def bar(a1: A1 | None, x2: a2 | None):
        cast(A2 | None, a1)  # ok
        cast(A1 | None, a2)  # ok
        
        <warning descr="Cast of type 'A1 | None' to type 'int | str' may be a mistake because they are not in the same inheritance hierarchy. If this was intentional, cast the expression to 'object' first.">cast(int | str, a1)</warning>
    """.trimIndent())
  }

  @TestFor(issues = ["PY-90323"])
  @Test
  fun `test union with the largest number of members`() {
    val classes = (1..100).joinToString("\n") { "class B$it: ..." }
    val actual = (1..100).joinToString(" | ") { "B$it" }
    inspectionFixture.doTestByText("""
      |from typing import cast
      |$classes
      |
      |def f(b: $actual):
      |    <warning descr="Cast of type '$actual' to type 'int' may be a mistake because they are not in the same inheritance hierarchy. If this was intentional, cast the expression to 'object' first.">cast(int, b)</warning>
    """.trimMargin())
  }

  @TestFor(issues = ["PY-90323"])
  @Test
  fun `test union with too many members is skipped`() {
    val classes = (1..101).joinToString("\n") { "class B$it: ..." }
    val actual = (1..101).joinToString(" | ") { "B$it" }
    inspectionFixture.doTestByText("""
      |from typing import cast
      |$classes
      |
      |def f(b: $actual):
      |    cast(int, b)
    """.trimMargin())
  }

  @TestFor(issues = ["PY-90323"])
  @Test
  fun `test unions with too many member pairs are skipped`() {
    val classes = (1..10).joinToString("\n") { "class A$it: ..." } + "\n" + (1..11).joinToString("\n") { "class B$it: ..." }
    val target = (1..10).joinToString(" | ") { "A$it" }
    val actual = (1..11).joinToString(" | ") { "B$it" }
    inspectionFixture.doTestByText("""
      |from typing import cast
      |$classes
      |
      |def f(b: $actual):
      |    cast($target, b)
    """.trimMargin())
  }
}
