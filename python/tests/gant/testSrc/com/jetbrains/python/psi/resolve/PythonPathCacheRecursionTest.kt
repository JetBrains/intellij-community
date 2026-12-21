// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.resolve

import com.intellij.idea.TestFor
import com.intellij.openapi.Disposable
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.RecursionManager
import com.intellij.psi.util.QualifiedName
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** [PythonPathCache.getOrCompute] keeps no result that a recursion guard cut short during the computation. */
@TestFor(classes = [PythonPathCache::class], issues = ["PY-92765"])
@Subsystems.CodeInsight
@Layers.Functional
internal class PythonPathCacheRecursionTest {
  private val guard = RecursionManager.createGuard<String>("PythonPathCacheRecursionTest")
  private val cache = PythonPathCache()
  private val name = QualifiedName.fromComponents("cached")
  private lateinit var disposable: Disposable

  @BeforeEach
  fun setUp() {
    disposable = Disposer.newDisposable()
    RecursionManager.disableAssertOnRecursionPrevention(disposable)
    RecursionManager.disableMissedCacheAssertions(disposable)
  }

  @AfterEach
  fun tearDown() {
    Disposer.dispose(disposable)
  }

  @Test
  fun `a cut before the computation keeps the result`() {
    guard.doPreventingRecursion("outer", false) {
      cut("outer")
      cache.getOrCompute(name) { emptyList() }
      assertNotNull(cache.get(name))
    }
  }

  @Test
  fun `a cut during the computation drops the result`() {
    guard.doPreventingRecursion("outer", false) {
      cache.getOrCompute(name) {
        cut("outer")
        emptyList()
      }
      assertNull(cache.get(name))
    }
  }

  @Test
  fun `a cycle that ends during the computation keeps the result`() {
    guard.doPreventingRecursion("outer", false) {
      cache.getOrCompute(name) {
        guard.doPreventingRecursion("inner", false) { cut("inner") }
        emptyList()
      }
      assertNotNull(cache.get(name))
    }
  }

  private fun cut(key: String) {
    assertNull(guard.doPreventingRecursion(key, false) { "unreachable" })
  }
}
