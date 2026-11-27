// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.types

import com.intellij.idea.TestFor
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.readActionBlocking
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.psi.PyAssignmentStatement
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyTargetExpression
import com.jetbrains.python.psi.impl.PyBuiltinCache
import com.jetbrains.python.psi.types.PyAnyType
import com.jetbrains.python.psi.types.PyTypedDictType
import com.jetbrains.python.psi.types.TypeEvalContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * What the laziness of [PyTypedDictType] is worth, asserted on observable state: whether an item
 * type has been evaluated in a context is visible through [TypeEvalContext.getKnownType].
 *
 * Every test here except [testItemsAreEvaluatedOnce], which guards the memoization the laziness needs to not cost anything,
 * fails on the eager implementation, where building the type of one TypedDict evaluated the item types of its whole hierarchy —
 * [testAskingForOneItemDoesNotEvaluateTheWholeHierarchy] counted 25 evaluated items instead of 3.
 */
@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
@Subsystems.Typing
@Components.TypeInference
@Layers.Functional
@TestFor(issues = ["PY-85440"], classes = [PyTypedDictType::class])
class PyTypedDictLazyEvaluationTest {
  private val py by pyTestFixture(moduleFixture)

  private companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
    const val DEPTH = 8
    const val FAN_OUT = 3
  }

  @Test
  fun testItemTypesAreNotEvaluatedWhileTheTypeIsBuilt(): Unit = timeoutRunBlocking {
    val file = configure("""
      from typing import TypedDict


      class Movie(TypedDict):
          name: str
          year: int


      def f(m: Movie):
          pass
      """.trimIndent())
    val context = TypeEvalContext.codeAnalysis(py.fixture.project, file)
    val typedDictType = parameterTypeOf(file, "f", context)
    val items = itemsOf(file, "Movie")

    readAction {
      assertThat(items.filter { context.getKnownType(it) != null }).isEmpty()

      assertEquals(setOf("name", "year"), typedDictType.fields(context).keys)
      assertThat(items.filter { context.getKnownType(it) == null }).isEmpty()
    }
  }

  @Test
  fun testTheExtraItemsTypeIsNotEvaluatedWhileTheTypeIsBuilt(): Unit = timeoutRunBlocking {
    val file = configure("""
      from typing_extensions import TypedDict


      class Extra(TypedDict, extra_items=int):
          name: str


      def f(e: Extra):
          pass
      """.trimIndent())
    val context = TypeEvalContext.codeAnalysis(py.fixture.project, file)
    val typedDictType = parameterTypeOf(file, "f", context)
    val name = itemsOf(file, "Extra").single()

    readAction {
      assertNull(context.getKnownType(name))
      assertEquals("int", typedDictType.extraItemsType(context)?.name)
    }
    readAction { assertNull(context.getKnownType(name), "Asking for the extra items type must not evaluate the declared items") }
  }

  @Test
  fun testOneTypeInstancePerDeclaration(): Unit = timeoutRunBlocking {
    val references = (0 until 20).joinToString("\n\n") { "def f$it(m: Movie):\n    pass" }
    val file = configure("""
      from typing import TypedDict


      class Movie(TypedDict):
          name: str


      $references
      """.trimIndent())
    val context = TypeEvalContext.codeAnalysis(py.fixture.project, file)

    val types = (0 until 20).map { parameterTypeOf(file, "f$it", context) }
    assertThat(types.distinctBy { System.identityHashCode(it) }).hasSize(1)
  }

  @Test
  fun testTheSameNestedDeclarationIsNotRebuiltPerPath(): Unit = timeoutRunBlocking {
    val file = configure(hierarchy() + """

      def f(t: T0):
          first = t["f0"]
          second = t["f1"]
      """.trimIndent())
    val context = TypeEvalContext.codeAnalysis(py.fixture.project, file)

    val parameterType = parameterTypeOf(file, "f", context)
    val itemTypes = readAction { parameterType.fields(context).values }

    // Every item of T0 is a T1, and T1 is one type, not one per item: this is the DAG the eager implementation used to expand
    // into a tree of its own instances.
    assertThat(itemTypes.map { System.identityHashCode(it.type) }.distinct()).hasSize(1)
  }

  @Test
  fun testItemsAreEvaluatedOnce(): Unit = timeoutRunBlocking {
    val file = configure("""
      from typing import TypedDict


      class Movie(TypedDict):
          name: str


      def f(m: Movie):
          pass
      """.trimIndent())
    val context = TypeEvalContext.codeAnalysis(py.fixture.project, file)
    val typedDictType = parameterTypeOf(file, "f", context)

    readAction { assertSame(typedDictType.fields(context), typedDictType.fields(context)) }
  }

  @Test
  fun testConcurrentAccessPublishesOneValue(): Unit = timeoutRunBlocking {
    val file = configure("""
      from typing import TypedDict


      class Movie(TypedDict):
          name: str
      """.trimIndent())
    val context = TypeEvalContext.codeAnalysis(py.fixture.project, file)
    val declaration = readAction { file.findTopLevelClass("Movie") as PyClass }
    val evaluationsStarted = CountDownLatch(2)
    val evaluationsMayFinish = CountDownLatch(1)
    val evaluationCount = AtomicInteger()
    val dictClass = readAction { PyBuiltinCache.getInstance(declaration).dictType!!.pyClass }
    val typedDictType = PyTypedDictType(
      "Movie",
      fieldsProvider = {
        val evaluation = evaluationCount.incrementAndGet()
        evaluationsStarted.countDown()
        evaluationsMayFinish.await(10, TimeUnit.SECONDS)
        mapOf("field-$evaluation" to PyTypedDictType.FieldTypeAndTotality(null, PyAnyType.unknown))
      },
      dictClass,
      false,
      declaration,
    )
    val executor = Executors.newFixedThreadPool(2)

    try {
      val first = executor.submit<Map<String, PyTypedDictType.FieldTypeAndTotality>> { typedDictType.fields(context) }
      val second = executor.submit<Map<String, PyTypedDictType.FieldTypeAndTotality>> { typedDictType.fields(context) }

      assertTrue(evaluationsStarted.await(10, TimeUnit.SECONDS), "Both evaluations must start")
      evaluationsMayFinish.countDown()

      assertSame(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS))
    }
    finally {
      evaluationsMayFinish.countDown()
      executor.shutdownNow()
    }
  }

  @Test
  fun testAskingForOneItemDoesNotEvaluateTheWholeHierarchy(): Unit = timeoutRunBlocking {
    val file = configure(hierarchy() + """

      def f(t: T0):
          expr = t["f0"]
      """.trimIndent())
    val context = TypeEvalContext.codeAnalysis(py.fixture.project, file)

    val expr = readAction {
      file.findTopLevelFunction("f")!!.statementList.statements
        .filterIsInstance<PyAssignmentStatement>()
        .single()
        .assignedValue!!
    }
    readAction { assertInstanceOf(PyTypedDictType::class.java, context.getType(expr)) }

    // Only the items of the TypedDict that was actually subscripted. Evaluating them yields the type of the next TypedDict in
    // the chain, and building that type does not evaluate its items, which is what keeps this from being DEPTH * FAN_OUT.
    assertEquals(FAN_OUT, evaluatedItemCount(file, context))
  }

  /** A chain of [DEPTH] TypedDicts, each declaring [FAN_OUT] items of the next one. */
  @Test
  fun testSubstitutingATypedDictIntoAGenericDoesNotEvaluateItsItems(): Unit = timeoutRunBlocking {
    val file = configure("""
      from typing import TypedDict


      class Box[T](TypedDict):
          value: T
          other: str


      def wrap[U](x: U) -> list[U]: ...


      def f(b: Box[int]):
          expr = wrap(b)
      """.trimIndent())
    val context = TypeEvalContext.codeAnalysis(py.fixture.project, file)
    val items = itemsOf(file, "Box")

    readActionBlocking {
      // `wrap(b)` is `list[Box[int]]`, so the TypedDict is cloned while U is substituted.
      val call = file.findTopLevelFunction("f")!!.statementList.statements
        .filterIsInstance<PyAssignmentStatement>().single().assignedValue!!
      context.getType(call)
    }

    readAction { assertThat(items.filter { context.getKnownType(it) != null }).describedAs("Cloning a TypedDict must not evaluate its items").isEmpty() }
  }

  private fun hierarchy(): String {
    val declarations = (0 until DEPTH).joinToString("\n\n\n") { level ->
      val items = (0 until FAN_OUT).joinToString("\n") { "    f$it: \"T${level + 1}\"" }
      "class T$level(TypedDict):\n$items"
    }
    return "from typing import TypedDict\n\n\n$declarations\n\n\nclass T$DEPTH(TypedDict):\n    x: int\n"
  }

  private suspend fun evaluatedItemCount(file: PyFile, context: TypeEvalContext): Int = readAction {
    file.topLevelClasses.sumOf { pyClass -> pyClass.classAttributes.count { context.getKnownType(it) != null } }
  }

  private fun configure(text: String): PyFile {
    py.fixture.configureByText("mod.py", text)
    return py.fixture.file as PyFile
  }

  private suspend fun parameterTypeOf(file: PyFile, functionName: String, context: TypeEvalContext): PyTypedDictType = readAction {
    val function = file.findTopLevelFunction(functionName) as PyFunction
    val parameter = function.parameterList.parameters.single().asNamed!!
    return@readAction assertInstanceOf(PyTypedDictType::class.java, context.getType(parameter))
  }

  private suspend fun itemsOf(file: PyFile, className: String): List<PyTargetExpression> = readAction {
    val pyClass = file.findTopLevelClass(className) as PyClass
    return@readAction pyClass.classAttributes
  }
}
