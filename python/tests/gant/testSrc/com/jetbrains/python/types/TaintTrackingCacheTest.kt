// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.types

import com.intellij.idea.TestFor
import com.intellij.openapi.Disposable
import com.intellij.openapi.util.RecursionManager
import com.intellij.psi.PsiElement
import com.intellij.psi.impl.FakePsiElement
import com.intellij.testFramework.junit5.TestDisposable
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.psi.types.TaintTrackingCache
import com.jetbrains.python.psi.types.TaintTrackingCache.CachedValue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestFor(classes = [TaintTrackingCache::class])
@Subsystems.CodeInsight
@Layers.Functional
class TaintTrackingCacheTest {
  @TestDisposable
  private lateinit var disposable: Disposable

  private val cache = TaintTrackingCache()
  private val key = TaintTrackingCache.CacheKey<String?>("value", TaintTrackingCache.ElementRetention.STRONG)
  private val resolveGuard = RecursionManager.createGuard<Any>("TaintTrackingCacheTest")

  @Test
  fun `keys are static unless opted in`() {
    val scopedKey = TaintTrackingCache.CacheKey.scoped<String?>("scoped", TaintTrackingCache.ElementRetention.STRONG)

    assertFalse(key.isScoped)
    assertTrue(scopedKey.isScoped)
  }

  @BeforeEach
  fun disableMissedCacheAssertions() {
    RecursionManager.disableMissedCacheAssertions(disposable)
  }

  @Test
  fun `qualified keys are interned by their qualifier`() {
    val firstQualifier = psiElement()
    val secondQualifier = psiElement()

    assertSame(key.qualifiedBy(firstQualifier), key.qualifiedBy(firstQualifier))
    assertNotSame(key.qualifiedBy(firstQualifier), key.qualifiedBy(secondQualifier))
  }

  @Test
  fun `qualified keys use separate storages`() {
    val firstKey = key.qualifiedBy(psiElement())
    val secondKey = key.qualifiedBy(psiElement())
    cache.cacheValue(key, "element", "static")
    cache.cacheValue(firstKey, "element", "first")
    cache.cacheValue(secondKey, "element", "second")

    assertEquals(CachedValue.Hit("static"), cache.get(key, "element"))
    assertEquals(CachedValue.Hit("first"), cache.get(firstKey, "element"))
    assertEquals(CachedValue.Hit("second"), cache.get(secondKey, "element"))
  }

  @Test
  fun `qualified keys preserve recursion behavior`() {
    val qualifiedKey = key.qualifiedBy(psiElement())
    val result = cache.cacheReturn(qualifiedKey, "element", "outer fallback") {
      assertEquals("fallback", cache.cacheReturn(qualifiedKey, "element", "fallback") {
        error("Active computation should not run")
      })
      "result"
    }

    assertEquals("result", result)
    assertEquals(CachedValue.Hit("result"), cache.get(qualifiedKey, "element"))
  }

  @Test
  fun `a qualified key cannot be qualified again`() {
    assertThrows(IllegalStateException::class.java) {
      key.qualifiedBy(psiElement()).qualifiedBy(psiElement())
    }
  }

  @Test
  fun `clear removes values from qualified storage`() {
    val qualifiedKey = key.qualifiedBy(psiElement())
    cache.cacheValue(qualifiedKey, "element", "value")

    cache.clear()

    assertEquals(CachedValue.Miss, cache.get(qualifiedKey, "element"))
    assertEquals(0, cache.size(qualifiedKey))
  }

  @Test
  fun `clear removes values for one qualifier only`() {
    val firstQualifier = psiElement()
    val firstKey = key.qualifiedBy(firstQualifier)
    val secondKey = key.qualifiedBy(psiElement())
    cache.cacheValue(firstKey, "element", "first")
    cache.cacheValue(secondKey, "element", "second")

    assertEquals(2, cache.size(key))
    assertEquals(1, cache.clear(firstQualifier))

    assertEquals(CachedValue.Miss, cache.get(firstKey, "element"))
    assertEquals(CachedValue.Hit("second"), cache.get(secondKey, "element"))
    assertEquals(1, cache.size(key))
  }

  @Test
  fun `clear for a qualifier also removes values of static keys`() {
    val qualifier = psiElement()
    val qualifiedKey = key.qualifiedBy(qualifier)
    val otherKey = key.qualifiedBy(psiElement())
    cache.cacheValue(key, "element", "static")
    cache.cacheValue(qualifiedKey, "element", "qualified")
    cache.cacheValue(otherKey, "element", "other")

    assertEquals(2, cache.clear(qualifier))

    assertEquals(CachedValue.Miss, cache.get(key, "element"))
    assertEquals(CachedValue.Miss, cache.get(qualifiedKey, "element"))
    assertEquals(CachedValue.Hit("other"), cache.get(otherKey, "element"))
  }

  @Test
  fun `clear for a qualifier without a static storage removes the qualified values`() {
    val otherKey = TaintTrackingCache.CacheKey<String>("other", TaintTrackingCache.ElementRetention.STRONG)
    val qualifier = psiElement()
    cache.cacheValue(key.qualifiedBy(qualifier), "element", "first")
    cache.cacheValue(otherKey.qualifiedBy(qualifier), "element", "second")
    cache.cacheValue(otherKey.qualifiedBy(psiElement()), "element", "third")

    assertEquals(2, cache.clear(qualifier))

    assertEquals(0, cache.size(key))
    assertEquals(1, cache.size(otherKey))
  }

  @Test
  fun `recursion fallback prevents caching in an enclosing computation`() {
    var resolveCanCache = true
    val ownerStamp = RecursionManager.markStack()

    cache.cacheReturn(key, "owner", "outer fallback") {
      resolveGuard.computePreventingRecursion<Unit, RuntimeException>("resolve", false) {
        val resolveStamp = RecursionManager.markStack()
        assertEquals("fallback", cache.cacheReturn(key, "owner", "fallback") {
          error("Active computation should not run")
        })
        resolveCanCache = resolveStamp.mayCacheNow()
      }
      "done"
    }

    assertFalse(resolveCanCache)
    assertTrue(ownerStamp.mayCacheNow())
  }

  @Test
  fun `provisional read prevents caching in an enclosing computation`() {
    var resolveCanCache = true

    cache.cacheReturn(key, "owner", "outer fallback") {
      resolveGuard.computePreventingRecursion<Unit, RuntimeException>("resolve", false) {
        val resolveStamp = RecursionManager.markStack()
        cache.cacheReturn(key, "dependent", null) {
          cache.cacheReturn(key, "owner", "fallback") { error("Active computation should not run") }
          "dependent"
        }
        assertEquals(CachedValue.Hit("dependent"), cache.get(key, "dependent"))
        resolveCanCache = resolveStamp.mayCacheNow()
      }
      "done"
    }

    assertFalse(resolveCanCache)
  }

  @Test
  fun `clean computations and their owner remain cacheable`() {
    val cleanStamp = RecursionManager.markStack()
    cache.cacheReturn(key, "clean", null) { "clean" }
    val cleanCanCache = cleanStamp.mayCacheNow()

    val ownerStamp = RecursionManager.markStack()
    cache.cacheReturn(key, "owner", "outer fallback") {
      resolveGuard.computePreventingRecursion<Unit, RuntimeException>("resolve", false) {
        val resolveStamp = RecursionManager.markStack()
        cache.cacheReturn(key, "owner", "fallback") { error("Active computation should not run") }
        assertFalse(resolveStamp.mayCacheNow())
      }
      "done"
    }

    assertTrue(cleanCanCache)
    assertTrue(ownerStamp.mayCacheNow())
  }

  @Test
  fun `guardRecursion reports dependencies to an enclosing computation`() {
    var resolveCanCache = true

    cache.cacheReturn(key, "owner", "outer fallback") {
      resolveGuard.computePreventingRecursion<Unit, RuntimeException>("resolve", false) {
        val resolveStamp = RecursionManager.markStack()
        assertEquals("fallback", cache.guardRecursion(key, "inner", null) {
          cache.guardRecursion(key, "owner", "fallback") { error("Active computation should not run") }
        })
        resolveCanCache = resolveStamp.mayCacheNow()
      }
      "done"
    }

    assertFalse(resolveCanCache)
  }

  @Test
  fun `each guess recomputes a dependent value`() {
    cache.cacheValue(key, "anchor", "original")
    for (guess in listOf("a", "abc")) {
      val length = cache.assumeValue(key, "anchor", guess, recursionFallback = -1) {
        cache.cacheReturn(key, "dependent", null) {
          cache.cacheReturn(key, "anchor", null) { error("Missing assumption") }
        }!!.length
      }
      assertEquals(guess.length, length)
      assertEquals(CachedValue.Miss, cache.get(key, "dependent"))
    }
    assertEquals(CachedValue.Hit("original"), cache.get(key, "anchor"))
  }

  @Test
  fun `a failed assumption restores the outer provisional value`() {
    cache.cacheReturn(key, "owner", null) {
      cache.cacheValue(key, "anchor", "outer", tainted = true)
      assertThrows(IllegalStateException::class.java) {
        cache.assumeValue(key, "anchor", null, recursionFallback = "recursive") {
          assertEquals(CachedValue.Hit(null), cache.get(key, "anchor"))
          error("Stop computation")
        }
      }
      assertEquals(CachedValue.Hit("outer"), cache.get(key, "anchor"))
      "done"
    }
    assertEquals(CachedValue.Miss, cache.get(key, "anchor"))
  }

  @Test
  fun `a recursive assumption returns its fallback`() {
    var innerComputationCalled = false
    val result = cache.assumeValue(key, "anchor", "guess", recursionFallback = -1) {
      val recursiveResult = cache.assumeValue(key, "anchor", "nested guess", recursionFallback = 42) {
        innerComputationCalled = true
        0
      }
      assertEquals(CachedValue.Hit("guess"), cache.get(key, "anchor"))
      recursiveResult
    }

    assertEquals(42, result)
    assertFalse(innerComputationCalled)
    assertEquals(CachedValue.Miss, cache.get(key, "anchor"))
  }

  @Test
  fun `guardRecursion reads no stored value and stores no clean result`() {
    var computations = 0
    repeat(2) {
      assertEquals("result", cache.guardRecursion(key, "anchor", null) { computations++; "result" })
    }
    assertEquals(2, computations)
    assertEquals(CachedValue.Miss, cache.get(key, "anchor"))

    cache.cacheValue(key, "anchor", "stored")
    assertEquals("result", cache.guardRecursion(key, "anchor", null) { computations++; "result" })
    assertEquals(3, computations)
    assertEquals(CachedValue.Hit("stored"), cache.get(key, "anchor"))
  }

  @Test
  fun `guardRecursion stores no recursion fallback`() {
    val result = cache.guardRecursion(key, "anchor", "fallback") {
      assertEquals("fallback", cache.guardRecursion(key, "anchor", "fallback") { error("Active computation should not run") })
      assertEquals(CachedValue.Miss, cache.get(key, "anchor"))
      "done"
    }
    assertEquals("done", result)
    assertEquals(CachedValue.Miss, cache.get(key, "anchor"))
  }

  @Test
  fun `guardRecursion keeps the recursion and the taint`() {
    cache.cacheReturn(key, "owner", null) {
      val inner = cache.guardRecursion(key, "inner", null) {
        cache.cacheReturn(key, "owner", "fallback") { error("Active computation should not run") }
      }
      assertEquals("fallback", inner)
      assertEquals(CachedValue.Miss, cache.get(key, "inner"))
      // The calling frame has the dependency of the inner result. Thus, its value is provisional.
      cache.cacheValue(key, "derived", "tainted")
      "done"
    }
    assertEquals(CachedValue.Miss, cache.get(key, "derived"))
    assertEquals(CachedValue.Hit("done"), cache.get(key, "owner"))
    assertEquals("fallback", cache.guardRecursion(key, "anchor", "fallback") {
      cache.guardRecursion(key, "anchor", "fallback") { error("Active computation should not run") }
    })
  }

  @Test
  fun `an assumption can override an active cacheReturn value`() {
    var assumptionComputationCalled = false
    val result = cache.cacheReturn(key, "anchor", null) {
      val assumed = cache.assumeValue(key, "anchor", "guess", recursionFallback = "assumption recursion") {
        assumptionComputationCalled = true
        assertEquals(CachedValue.Hit("guess"), cache.get(key, "anchor"))
        cache.cacheReturn(key, "anchor", "cached recursion") { error("Active computation should not run") }
      }
      assertEquals("guess", assumed)
      cache.cacheReturn(key, "anchor", "outer recursion") { error("Active computation should not run") }
    }

    assertEquals("outer recursion", result)
    assertTrue(assumptionComputationCalled)
  }

  private fun psiElement(): PsiElement = object : FakePsiElement() {
    override fun getParent(): PsiElement? = null
  }
}