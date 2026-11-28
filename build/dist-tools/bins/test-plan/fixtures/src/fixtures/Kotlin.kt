// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package fixtures

/** A unit: a test method and a non-static inner class. */
class KotlinTest {
  @Test
  fun plain() {
  }

  inner class InnerTests {
    @Test
    fun inner() {
    }
  }

  object Holder {
    fun helper(): Int = 1
  }

  companion object {
    fun create(): KotlinTest = KotlinTest()
  }
}

/** The top-level function makes the facade `KotlinKt`. */
fun topLevelHelper(): Int = 1

/** An interface with a default method, for `$DefaultImpls`. */
interface WithDefault {
  fun describe(): String = "default"
}

/** An enum entry with a body. */
enum class Mode {
  PLAIN,
  SPECIAL {
    override fun value(): Int = 2
  };

  open fun value(): Int = 1
}

/** A `when` over an enum, for `$WhenMappings`. */
class Describer {
  fun describe(mode: Mode): Int = when (mode) {
    Mode.PLAIN -> 1
    Mode.SPECIAL -> 2
  }
}

/** A local class in a lambda and an anonymous object. */
class Lambdas {
  fun make(): () -> Int = {
    class LocalInLambda {
      fun one(): Int = 1
    }
    LocalInLambda().one()
  }

  val anonymous: Runnable = object : Runnable {
    override fun run() {
    }
  }
}

@JvmInline
value class Meters(val value: Int)

sealed class Shape {
  class Circle : Shape()
  object Square : Shape()
}

/** The member class `fixtures.1$1`, a unit. */
class `1` {
  class `1` {
    @Test
    fun digits() {
    }
  }
}

/** A unit: its only test comes from a base in the jar. */
class InheritsTest : AbstractBase()

/** A unit: its base is in another module. */
class OutsideBaseTest : org.example.OtherModuleBase()

/** A unit: a JUnit 3 class. */
class JUnit3Test : junit.framework.TestCase() {
  fun testIt() {
  }
}

/** A unit: a suite without methods. */
@Suite
class AllTests

/** No unit: a production class of a platform interface. */
class Task : Runnable {
  override fun run() {
  }
}

/** No unit: only `kotlin.Metadata`. */
data class Point(val x: Int)

/** An interface in the jar whose default method is a test. */
interface WithTests {
  @Test
  fun fromInterface() {
  }
}

/** A unit: its only test comes from an interface in the jar. */
class ImplementsTests : WithTests

/** No unit, and its local class and anonymous object with tests are no units either. */
class KotlinLocalHolder {
  fun make(): Any {
    class LocalTest {
      @Test
      fun local() {
      }
    }
    LocalTest().local()
    return object {
      @Test
      fun anonymous() {
      }
    }
  }
}
