// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.impl

import com.intellij.idea.TestFor
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.RecursionManager
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.codeInsight.PyCodeInsightCounters
import com.jetbrains.python.codeInsight.PyCodeInsightCounters.Counter
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.performance.PyGrowth
import com.jetbrains.python.performance.assertGrowth
import com.jetbrains.python.psi.PyFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Resolve of a name through a cycle of star imports. Module `a` star-imports `b` and `c`, and `b` star-imports `a`.
 */
@TestFor(classes = [PyFileImpl::class, PyStarImportElementImpl::class])
@Subsystems.CodeInsight
@Layers.Functional
class PyStarImportCycleResolveTest : PyCodeInsightTestCase() {

  private val modules = arrayOf(
    "a.py" to """
      from b import *
      from c import *
    """,
    "b.py" to """
      from a import *
    """,
    "c.py" to """
      NAME = 1
    """,
  )

  @Test
  @TestCaseOptions(assertRecursionPrevention = false)
  fun `name from a star import cycle resolves in the second module alone`() = test("""
    from b import NAME
    """, *modules)

  @Test
  @TestCaseOptions(assertRecursionPrevention = false, assertMissedCache = false)
  fun `mutual star imports keep the names of both modules`() = test("""
    from mod_a import A_NAME, B_NAME

    res_a = A_NAME
    # └ TYPE int
    res_b = B_NAME
    # └ TYPE str
    """.trimIndent(),
    "mod_a.py" to """
    from mod_b import *
    A_NAME: int = 1
    """.trimIndent(),
    "mod_b.py" to """
    from mod_a import *
    B_NAME: str = 's'
    """.trimIndent())

  @Test
  fun `module level resolve in the second module alone`() {
    assertEquals(listOf(1), resolveCounts("b"))
  }

  @Test
  @TestFor(issues = ["PY-92765"])
  fun `module level resolve in the second module after the cycle was entered from the first module`() {
    assertEquals(listOf(1, 1), resolveCounts("a", "b"))
  }

  @Test
  @TestFor(issues = ["PY-92765"])
  fun `absent name in a ring of star imports resolves each star import once`() {
    assertGrowth("star import ring/star import resolves", listOf(6, 12, 24), PyGrowth.LINEAR) { size ->
      val names = List(size) { "g${size}_m$it" }
      for ((index, name) in names.withIndex()) {
        myFixture.addFileToProject("$name.py", "from ${names[(index + 1) % size]} import *\nfrom ${names[(index + 2) % size]} import *")
      }
      withoutRecursionAssertions {
        PyCodeInsightCounters.countOnCurrentThread {
          runReadActionBlocking { module(names.first()).multiResolveName("ABSENT") }
        }.getValue(Counter.STAR_IMPORT_RESOLVES)
      }
    }
  }

  private fun resolveCounts(vararg moduleNames: String): List<Int> {
    for ((name, text) in modules) myFixture.addFileToProject(name, text.trimIndent())
    return withoutRecursionAssertions {
      runReadActionBlocking { moduleNames.map { module(it).multiResolveName("NAME").size } }
    }
  }

  private fun module(name: String): PyFile = myFixture.psiManager.findFile(myFixture.findFileInTempDir("$name.py"))!! as PyFile

  private fun <T> withoutRecursionAssertions(action: () -> T): T {
    val disposable = Disposer.newDisposable()
    RecursionManager.disableAssertOnRecursionPrevention(disposable)
    RecursionManager.disableMissedCacheAssertions(disposable)
    try {
      return action()
    }
    finally {
      Disposer.dispose(disposable)
    }
  }
}
