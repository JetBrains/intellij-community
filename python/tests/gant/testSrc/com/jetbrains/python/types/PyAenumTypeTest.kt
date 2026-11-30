// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.types

import com.intellij.idea.TestFor
import com.intellij.testFramework.RunAll
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.codeInsight.PyAenumMemberDeclarationProvider
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.fixtures.installPackagesWithBundledStubsForTests
import com.jetbrains.python.inspections.PyEnumInspection
import com.jetbrains.python.inspections.PyThirdPartyInspectionExtension
import com.jetbrains.python.packaging.common.PythonPackage
import com.jetbrains.python.psi.LanguageLevel
import org.junit.jupiter.api.Test

/**
 * Type tests for the enums of the [aenum](https://pypi.org/project/aenum/) package. The fixture installs `aenum` in
 * the test package manager, so the bundled `aenum` stubs become a class root through the production path.
 */
@Subsystems.Typing
@Components.TypeInference
@Layers.Functional
@TestFor(issues = ["PY-93009"])
class PyAenumTypeTest : PyCodeInsightTestCase() {

  private var packagesRestore: Runnable? = null

  override fun createFixture(testCaseOptions: TestCaseOptions): CodeInsightTestFixture {
    val fixture = super.createFixture(testCaseOptions)
    try {
      packagesRestore = installPackagesWithBundledStubsForTests(fixture.module, listOf(PythonPackage("aenum", "3.1.17", false)))
    }
    catch (e: Throwable) {
      runCatching { super.disposeFixture(fixture) }.exceptionOrNull()?.let(e::addSuppressed)
      throw e
    }
    return fixture
  }

  override fun disposeFixture(fixture: CodeInsightTestFixture) {
    RunAll.runAll(
      { packagesRestore?.run() },
      { super.disposeFixture(fixture) },
    )
  }

  @Test
  fun `members, iteration and properties of an aenum enum`() = test("""
    import aenum

    class Color(aenum.Enum):
        _settings_ = aenum.NoAlias

        RED = 'value'
        GREEN = 'value'

        @property
        def label(self) -> str:
            return self.name.lower()

    expr = Color.RED
    #└ TYPE Literal[Color.RED]
    expr = Color.RED.value
    #└ TYPE Literal["value"]
    expr = Color.RED.name
    #└ TYPE Literal["RED"]
    expr = Color.RED.label
    #└ TYPE str
    expr = Color['GREEN']
    #└ TYPE Color
    expr = len(Color)
    #└ TYPE int

    for expr in Color:
    #   └ TYPE Color
        pass

    Color.BLUE
    #     ^^^^ WARNING Unresolved attribute reference 'BLUE' for class 'Color'
    """.trimIndent())

  @Test
  fun `value types of the aenum enum bases`() = test("""
    from aenum import Flag, IntEnum, IntFlag, StrEnum, auto

    class Number(IntEnum):
        ONE = 1

    class Name(StrEnum):
        FIRST = auto()

    class Permission(Flag):
        READ = auto()
        WRITE = auto()

    class Mode(IntFlag):
        X = 1

    expr = Number.ONE.value
    #└ TYPE Literal[1]
    expr = Number.ONE + 1
    #└ TYPE int
    expr = Name.FIRST.value
    #└ TYPE str
    expr = Permission.READ | Permission.WRITE
    #└ TYPE Permission
    expr = Mode.X | 2
    #└ TYPE Mode
    """.trimIndent())

  @Test
  @TestFor(classes = [PyEnumInspection::class])
  fun `aenum enum accepts the sunder names of aenum`() = test("""
    from aenum import Enum, NoAlias

    class Planet(Enum):
        _init_ = 'value mass'
        _settings_ = NoAlias
        _start_ = 1
        _boundary_ = None
        _foo_ = 2
    #   ^^^^^ ERROR The name '_foo_' is reserved for future Enum use
        _repr_html_ = None
    #   ^^^^^^^^^^^ ERROR The name '_repr_html_' is reserved for future Enum use

        EARTH = 1, 5.97
    """.trimIndent())

  @Test
  @TestFor(classes = [PyThirdPartyInspectionExtension::class])
  fun `members of an aenum enum have the attributes that init names`() = test("""
    from aenum import Enum

    class Planet(Enum):
        _init_ = 'value mass, radius'

        EARTH = 1, 5.97, 6371

    class Moon(Enum, init='value mass'):
        LUNA = 1, 0.07

    class Star(Enum):
        _init_ = 'value,mass'

        SUN = 1, 1.99

    def weight(planet: Planet) -> None:
        planet.mass
        planet.color
    #          ^^^^^ WARNING Unresolved attribute reference 'color' for class 'Planet'

    Planet.EARTH.radius
    Moon.LUNA.mass
    Star.SUN.mass
    Planet.mass
    #      ^^^^ WARNING Unresolved attribute reference 'mass' for class 'Planet'
    """.trimIndent())

  @Test
  @TestFor(classes = [PyThirdPartyInspectionExtension::class, PyAenumMemberDeclarationProvider::class])
  fun `init attribute of a stdlib enum gives its members no attributes`() = test("""
    from enum import Enum

    class Planet(Enum):
        _init_ = 'value mass'
    #   ^^^^^^ ERROR The name '_init_' is reserved for future Enum use

        EARTH = 1, 5.97

    expr = Planet.EARTH.value
    #└ TYPE tuple[Literal[1], float | int]
    Planet.EARTH.mass
    #            ^^^^ WARNING Unresolved attribute reference 'mass' for class 'Literal[Planet.EARTH]'
    """.trimIndent())

  @Test
  @TestFor(classes = [PyThirdPartyInspectionExtension::class])
  fun `members of an aenum enum from another file have the attributes that init names`() = test("""
    from planets import Moon, Planet

    Planet.EARTH.mass
    Planet.EARTH.radius
    Moon.LUNA.mass
    Planet.EARTH.color
    #            ^^^^^ WARNING Unresolved attribute reference 'color' for class 'Literal[Planet.EARTH]'
    """.trimIndent(),
    "planets.py" to """
      from aenum import Enum

      class Body(Enum):
          _init_ = 'value mass radius'

      class Planet(Body):
          EARTH = 1, 5.97, 6371

      class Moon(Enum, init='value mass'):
          LUNA = 1, 0.07
      """.trimIndent())

  @Test
  @TestFor(classes = [PyAenumMemberDeclarationProvider::class])
  fun `value of an aenum enum member that is assigned a tuple`() = test("""
    from aenum import AutoNumberEnum, Enum, MultiValue, MultiValueEnum

    class Planet(Enum):
        _init_ = 'value mass'
        EARTH = 1, 5.97

    class Moon(Enum, init='mass radius'):
        LUNA = 0.07, 1737

    class Star(Enum):
        _init_ = 'value,mass'
        SUN = 1, 1.99

    class Color(MultiValueEnum):
        RED = 1, 'red'

    class Shade(Enum):
        _settings_ = MultiValue
        DARK = 'dark', 'black'

    class Label(str, Enum):
        _init_ = 'value label'
        RED = 'r', 'Red'
        BLUE = 2, 'Blue'
    #          ^^^^^^^^^ WARNING Expected type 'str', got 'Literal[2]' instead

    class Number(AutoNumberEnum):
        ONE = ()

    expr = Planet.EARTH.value
    #└ TYPE Literal[1]
    expr = Moon.LUNA.value
    #└ TYPE tuple[float | int, Literal[1737]]
    expr = Star.SUN.value
    #└ TYPE Literal[1]
    expr = Color.RED.value
    #└ TYPE Literal[1]
    expr = Shade.DARK.value
    #└ TYPE Literal["dark"]
    """.trimIndent())

  @Test
  fun `aenum enum functions keep the enum type`() = test("""
    from aenum import Enum, extend_enum, unique

    @unique
    class Color(Enum):
        RED = 1

    expr = Color
    #└ TYPE type[Color]
    expr = extend_enum(Color, 'BLUE', 2)
    #└ TYPE Color
    """.trimIndent())

  @Test
  fun `aenum enum from another file`() = test("""
    from color import Color

    expr = Color.RED
    #└ TYPE Literal[Color.RED]

    for expr in Color:
    #   └ TYPE Color
        pass
    """.trimIndent(),
    "color.py" to """
      from aenum import Enum

      class Color(Enum):
          RED = 1
      """.trimIndent())

  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON310)
  fun `aenum enum before Python 3_11`() = test("""
    from aenum import STRICT, Enum, FlagBoundary, StrEnum, skip

    class Color(Enum):
        RED = 1
        limit = skip(3)

    class Name(StrEnum):
        FIRST = 'first'

    expr = Color.RED
    #└ TYPE Literal[Color.RED]
    expr = Color.limit
    #└ TYPE int
    expr = Name.FIRST.value
    #└ TYPE Literal["first"]
    expr = STRICT
    #└ TYPE Literal[FlagBoundary.STRICT]
    """.trimIndent())
}
