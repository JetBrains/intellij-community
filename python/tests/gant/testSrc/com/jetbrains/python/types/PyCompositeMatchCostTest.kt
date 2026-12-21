// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.types

import com.intellij.idea.TestFor
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.Registry
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.codeInsight.PyCodeInsightCounters
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.inspections.PyTypeCheckerInspection
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyTypedElement
import com.jetbrains.python.psi.impl.PyBuiltinCache
import com.jetbrains.python.psi.types.PyClassTypeImpl
import com.jetbrains.python.psi.types.PyIntersectionType
import com.jetbrains.python.psi.types.PyType
import com.jetbrains.python.psi.types.PyTypeChecker
import com.jetbrains.python.psi.types.PyTypeVarType
import com.jetbrains.python.psi.types.PyUnionType
import com.jetbrains.python.psi.types.TaintTrackingCache.Outcome
import com.jetbrains.python.psi.types.TypeEvalContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Guards what a composite type costs to match and to explain (PY-91327).
 *
 * [PyCodeInsightCounters.Counter.MATCH_STEPS] counts each uncached matching step. Direct calls use a thread-local
 * count, while highlighting uses a snapshot delta because it can run on other threads.
 *
 * The expected counts are closed forms, not magic numbers. See each test.
 */
@Subsystems.Typing
@Components.TypeInference
@Layers.Functional
@TestFor(issues = ["PY-91327"], classes = [PyTypeChecker::class])
class PyCompositeMatchCostTest : PyCodeInsightTestCase() {

  /** `n+1`, because the walk records as it goes. It was `2n+1`: each failing member was matched twice. */
  @Test
  fun `explaining a union costs one match per member`() = withBound(0) {
    withCounter { fixture ->
      for (width in WIDTHS) {
        val union = PyUnionType.unionOrUnknown(fixture.actualMembers(width))!!
        val cost = count { PyTypeChecker.explainMismatch(fixture.int, union, fixture.context) }
        assertEquals(width + 1L, cost, "A union of $width members must be explained in one walk")
      }
    }
  }

  /**
   * Provided side only: it records one summary frame, so the walk is the same either way. A required-side
   * intersection costs more to explain, because every unmet member earns its own frame.
   */
  @Test
  fun `explaining a provided-side intersection costs what deciding it costs`() = withBound(0) {
    withCounter { fixture ->
      for (width in WIDTHS) {
        val intersection = PyIntersectionType.intersectionOrTop(fixture.actualMembers(width))!!
        val verdict = count { PyTypeChecker.matchUncached(fixture.int, intersection, fixture.context) }
        val breakdown = count { PyTypeChecker.explainMismatch(fixture.int, intersection, fixture.context) }
        assertEquals(verdict, breakdown, "Recording an intersection breakdown of $width members must be free")
      }
    }
  }

  /**
   * Union against union is the one quadratic shape, because both sides are walked. The assertion is an upper
   * bound, not the exact `n^2+n+1`, so a later improvement does not fail it.
   */
  @Test
  fun `explaining a union against a union stays within the pairwise bound`() = withBound(0) {
    withCounter { fixture ->
      for (width in WIDTHS) {
        val actual = PyUnionType.unionOrUnknown(fixture.actualMembers(width))!!
        val expected = PyUnionType.unionOrUnknown(fixture.expectedMembers(width))!!
        val cost = count { PyTypeChecker.explainMismatch(expected, actual, fixture.context) }
        val bound = width.toLong() * width + width + 1
        assertTrue(cost <= bound, "Explaining union($width) against union($width) took $cost, over the $bound bound")
      }
    }
  }

  /** A union wider than the bound costs the same to explain as to decide; one at the bound keeps its detail. */
  @Test
  fun `the breakdown bound follows its registry value`() {
    val bound = 3
    withBound(bound) {
      withCounter { fixture ->
        val wide = PyUnionType.unionOrUnknown(fixture.actualMembers(bound + 1))!!
        assertEquals(count { PyTypeChecker.matchUncached(fixture.int, wide, fixture.context) },
                     count { PyTypeChecker.explainMismatch(fixture.int, wide, fixture.context) },
                     "A union past the bound must not be broken down member by member")

        val atBound = PyUnionType.unionOrUnknown(fixture.actualMembers(bound))!!
        val verdict = count { PyTypeChecker.matchUncached(fixture.int, atBound, fixture.context) }
        val breakdown = count { PyTypeChecker.explainMismatch(fixture.int, atBound, fixture.context) }
        assertTrue(breakdown > verdict, "A union at the bound must keep its per-member breakdown")
      }
    }
  }

  /** `0` means no bound, so even a wide union keeps its per-member breakdown. */
  @Test
  fun `an unbounded union keeps its breakdown`() {
    withBound(0) {
      withCounter { fixture ->
        val union = PyUnionType.unionOrUnknown(fixture.actualMembers(WIDTHS.max()))!!
        val verdict = count { PyTypeChecker.matchUncached(fixture.int, union, fixture.context) }
        val breakdown = count { PyTypeChecker.explainMismatch(fixture.int, union, fixture.context) }
        assertTrue(breakdown > verdict, "Without a bound a wide union must still be explained member by member")
      }
    }
  }

  @Test
  fun `cached matching reuses nested pairs`() = withCounter { fixture ->
    val expectedMembers = fixture.expectedMembers(2)
    val actualMembers = fixture.actualMembers(2)
    val expected = PyUnionType.unionOrUnknown(expectedMembers)!!
    val actual = PyUnionType.unionOrUnknown(actualMembers)!!

    val coldCost = count { assertFalse(PyTypeChecker.match(expected, actual, fixture.context)) }
    assertTrue(coldCost > 0, "The first match must visit the matcher")
    val nestedCounts = PyCodeInsightCounters.countOnCurrentThread {
      assertFalse(PyTypeChecker.match(expectedMembers.first(), actualMembers.first(), fixture.context))
    }

    assertEquals(1L, nestedCounts.getValue(PyCodeInsightCounters.Counter.MATCH_STEPS), "The cached request still enters the matcher")
    assertEquals(1L, nestedCounts["typeMatch", Outcome.HIT], "The nested pair must come from the context cache")
  }

  @Test
  fun `cached generic matching replays substitutions`() {
    val file = myFixture.configureByText(
      "a.py",
      """
        from typing import Callable, TypeVar

        T = TypeVar("T")

        def callable_expected(value: Callable[[T], int]):
            pass

        def callable_actual(value: Callable[[int], int]):
            pass

        def pair_expected(value: tuple[Callable[[T], int], T]):
            pass

        def pair_actual(value: tuple[Callable[[int], int], str]):
            pass
      """.trimIndent(),
    ) as PyFile

    runReadActionBlocking {
      val context = TypeEvalContext.codeAnalysis(file.project, file)
      fun parameterType(functionName: String): PyType {
        val parameter = file.topLevelFunctions.single { it.name == functionName }.parameterList.parameters.single() as PyTypedElement
        return context.getType(parameter)!!
      }

      val expectedCallable = parameterType("callable_expected")
      val actualCallable = parameterType("callable_actual")
      val expectedPair = parameterType("pair_expected")
      val actualPair = parameterType("pair_actual")

      assertFalse(PyTypeChecker.matchUncached(expectedPair, actualPair, context))
      assertTrue(PyTypeChecker.match(expectedCallable, actualCallable, context))
      assertFalse(PyTypeChecker.match(expectedPair, actualPair, context))
    }
  }

  /** A rigid type variable accepts no other known type, so the cached result of the free match must not answer the rigid one. */
  @Test
  fun `cached matching separates rigid and free type variables`() {
    val file = myFixture.configureByText(
      "a.py",
      """
        from typing import TypeVar

        T = TypeVar("T")

        def f(x: T) -> T:
            return x
      """.trimIndent(),
    ) as PyFile

    runReadActionBlocking {
      val context = TypeEvalContext.codeAnalysis(file.project, file)
      val typeVar = context.getType(file.topLevelFunctions.single().parameterList.parameters.single() as PyTypedElement) as PyTypeVarType
      val int = PyBuiltinCache.getInstance(file).intType!!

      assertTrue(PyTypeChecker.match(typeVar, int, context))
      assertFalse(PyTypeChecker.match(typeVar, int, context, PyTypeChecker.rigidSubstitutions(setOf(typeVar))))
    }
  }

  private fun withBound(members: Int, body: () -> Unit) {
    val disposable = Disposer.newDisposable("PY-91327 breakdown bound")
    try {
      Registry.get("python.typing.composite.breakdown.max.members").setValue(members, disposable)
      body()
    }
    finally {
      Disposer.dispose(disposable)
    }
  }

  /**
   * Highlighting `def f(u: C1 | ... | Cn) -> None` costs at most one match, whatever the width of the union.
   * That match belongs to `-> None`: [PyTypeCheckerInspection] compares the return type `None` with `None`.
   * The union annotation of `u` adds no match, because it is a union form, not a chain of `__or__` calls.
   */
  @Test
  fun `declaring a pep604 union annotation adds no match`() {
    val width = WIDTHS.max()
    val classes = (1..width).joinToString("\n") { "class C$it: pass" }
    val pipe = (1..width).joinToString(" | ") { "C$it" }
    val disposable = Disposer.newDisposable("PY-91327 match counter")
    try {
      PyCodeInsightCounters.enable(disposable)
      myFixture.enableInspections(PyTypeCheckerInspection())
      myFixture.configureByText("a.py", "$classes\ndef f(u: $pipe) -> None:\n    pass")
      val cost = countAllThreads { myFixture.doHighlighting() }
      assertTrue(cost <= 1L, "A PEP 604 annotation of $width members must not be type-checked as a chain of `__or__` calls")
    }
    finally {
      Disposer.dispose(disposable)
    }
  }

  /** Runs [body] and returns how many match steps it took. */
  private fun count(body: () -> Unit): Long =
    PyCodeInsightCounters.countOnCurrentThread(body).getValue(PyCodeInsightCounters.Counter.MATCH_STEPS)

  private fun countAllThreads(body: () -> Unit): Long {
    val before = PyCodeInsightCounters.snapshot()
    body()
    return (PyCodeInsightCounters.snapshot() - before)[PyCodeInsightCounters.Counter.MATCH_STEPS]
  }

  private class Fixture(val context: TypeEvalContext, val int: PyType, private val byPrefix: Map<Char, List<PyType>>) {
    /** Members for the provided side. They are distinct classes, because equal members would collapse. */
    fun actualMembers(width: Int): List<PyType> = byPrefix.getValue('A').take(width)

    /** Members for the required side, disjoint from [actualMembers] so no pair matches. */
    fun expectedMembers(width: Int): List<PyType> = byPrefix.getValue('E').take(width)
  }

  private fun withCounter(body: (Fixture) -> Unit) {
    val widest = WIDTHS.max()
    val classes = (1..widest).joinToString("\n") { "class A$it: pass\nclass E$it: pass" }
    myFixture.configureByText("a.py", classes)
    val disposable = Disposer.newDisposable("PY-91327 match counter")
    try {
      PyCodeInsightCounters.enable(disposable)
      runReadActionBlocking {
        val file = myFixture.file as PyFile
        val byPrefix = file.topLevelClasses
          .map { PyClassTypeImpl(it, false) as PyType }
          .groupBy { it.name!!.first() }
        body(Fixture(TypeEvalContext.codeAnalysis(myFixture.project, file),
                     PyBuiltinCache.getInstance(file).intType!!,
                     byPrefix))
      }
    }
    finally {
      Disposer.dispose(disposable)
    }
  }

  private companion object {
    val WIDTHS = listOf(2, 3, 5, 8, 12, 20)
  }
}
