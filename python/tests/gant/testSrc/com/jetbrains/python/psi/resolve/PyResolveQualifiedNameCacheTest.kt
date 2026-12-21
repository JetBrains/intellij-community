// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.resolve

import com.intellij.idea.TestFor
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.util.RecursionManager
import com.intellij.psi.util.QualifiedName
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.psi.impl.PyImportResolver
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The path cache entries of [resolveQualifiedName] when a recursion guard cuts one step of the resolve. */
@TestFor(classes = [PythonPathCache::class], issues = ["PY-92765"])
@Subsystems.CodeInsight
@Layers.Functional
class PyResolveQualifiedNameCacheTest : PyCodeInsightTestCase() {
  private val guard = RecursionManager.createGuard<String>("PyResolveQualifiedNameCacheTest")

  @Test
  @TestCaseOptions(assertRecursionPrevention = false, assertMissedCache = false)
  fun `a cut in the foreign results keeps the result from the roots`() {
    val file = myFixture.addFileToProject("cut_in_foreign.py", "")
    val name = QualifiedName.fromComponents("cut_in_foreign")
    var cut = false
    val resolver = PyImportResolver { importName, _, _ ->
      if (importName == name) {
        cut = guard.doPreventingRecursion("outer", false) {} == null
      }
      null
    }
    PyImportResolver.EP_NAME.point.registerExtension(resolver, myFixture.testRootDisposable)

    runTestBody {
      runReadActionBlocking {
        val results = guard.doPreventingRecursion("outer", false) { resolveQualifiedName(name, fromModule(myFixture.module)) }
        assertTrue(cut, "the foreign resolver must cut the resolve")
        assertEquals(listOf(file), results)
        assertEquals(listOf(file), PythonPathCache.getInstance(myFixture.module).get(name))
      }
    }
  }
}
