// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.types

import com.intellij.idea.TestFor
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.util.Disposer
import com.intellij.psi.util.PsiTreeUtil
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyTargetExpression
import com.jetbrains.python.psi.types.TaintTrackingCache
import com.jetbrains.python.psi.types.TypeEvalContext
import com.jetbrains.python.psi.types.TypeEvalContextImpl
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestFor(classes = [TypeEvalContext::class])
@Subsystems.CodeInsight
@Layers.Functional
class PyAssumptionContextCacheTest : PyCodeInsightTestCase() {
  private lateinit var registryDisposable: Disposable

  @BeforeEach
  fun enableControlFlowInference() {
    registryDisposable = Disposer.newDisposable("PyAssumptionContextCacheTest registry")
    setRegistryKeys(arrayOf("python.use.better.control.flow.type.inference"), emptyArray(), registryDisposable)
  }

  @AfterEach
  fun resetControlFlowInference() {
    Disposer.dispose(registryDisposable)
  }

  @Test
  @TestCaseOptions(enableRegistryKeys = ["python.use.better.control.flow.type.inference"])
  fun `assumption context reads a cached parent value`() {
    val (parent, elements) = createContextAndElements()
    parent.taintTrackingCache.cacheValue(CACHE_KEY, CACHE_ELEMENT, "parent")

    val result = runReadActionBlocking {
      parent.assumeType(elements.first(), parent.getType(elements.first())) { context ->
        context!!.cacheReturn(CACHE_KEY, CACHE_ELEMENT, "fallback") {
          error("The parent value should be returned")
        }
      }
    }

    assertEquals("parent", result)
  }

  @Test
  fun `nested assumption context reads a cached root value`() {
    val (root, elements) = createContextAndElements()
    root.taintTrackingCache.cacheValue(CACHE_KEY, CACHE_ELEMENT, "root")

    val result = runReadActionBlocking {
      root.assumeType(elements[0], root.getType(elements[0])) { outerContext ->
        val outer = outerContext!!
        outer.assumeType(elements[1], outer.getType(elements[1])) { innerContext ->
          innerContext!!.cacheReturn(CACHE_KEY, CACHE_ELEMENT, "fallback") {
            error("The root value should be returned")
          }
        }
      }
    }

    assertEquals("root", result)
  }

  @Test
  fun `assumption context value takes priority over its parent`() {
    val (parent, elements) = createContextAndElements()
    parent.taintTrackingCache.cacheValue(CACHE_KEY, CACHE_ELEMENT, "parent")

    val result = runReadActionBlocking {
      parent.assumeType(elements.first(), parent.getType(elements.first())) { context ->
        context!!.taintTrackingCache.cacheValue(CACHE_KEY, CACHE_ELEMENT, "assumption")
        context.cacheReturn(CACHE_KEY, CACHE_ELEMENT, "fallback") {
          error("The assumption value should be returned")
        }
      }
    }

    assertEquals("assumption", result)
  }

  @Test
  fun `cacheValue in assumption context is stored in parent context`() {
    val (parent, elements) = createContextAndElements()

    val result = runReadActionBlocking {
      parent.assumeType(elements.first(), parent.getType(elements.first())) { context ->
        context!!.cacheValue(CACHE_KEY, CACHE_ELEMENT, "assumption")
        parent.get(CACHE_KEY, CACHE_ELEMENT)
      }
    }

    assertEquals(TaintTrackingCache.CachedValue.Hit("assumption"), result)
  }

  @Test
  fun `value computed in assumption context is not stored in parent`() {
    val (parent, elements) = createContextAndElements()

    val result = runReadActionBlocking {
      parent.assumeType(elements.first(), parent.getType(elements.first())) { context ->
        context!!.cacheReturn(CACHE_KEY, CACHE_ELEMENT, "fallback") { "assumption" }
      }
    }

    assertEquals("assumption", result)
    assertFalse(parent.taintTrackingCache.get(CACHE_KEY, CACHE_ELEMENT) is TaintTrackingCache.CachedValue.Hit)
  }

  private fun createContextAndElements(): Pair<TypeEvalContextImpl, List<PyTargetExpression>> {
    val file = myFixture.configureByText("a.py", "x = 1\ny = 2") as PyFile
    val elements = PsiTreeUtil.findChildrenOfType(file, PyTargetExpression::class.java).toList()
    val context = TypeEvalContext.codeAnalysis(file.project, file) as TypeEvalContextImpl
    return context to elements
  }

  companion object {
    private val CACHE_KEY = TaintTrackingCache.CacheKey<String>("assumptionContextTest", TaintTrackingCache.ElementRetention.STRONG)
    private const val CACHE_ELEMENT = "entry"
  }
}