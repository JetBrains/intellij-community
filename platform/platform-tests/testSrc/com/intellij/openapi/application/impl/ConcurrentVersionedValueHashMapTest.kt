// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.backgroundWriteAction
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.components.service
import com.intellij.openapi.util.Ref
import com.intellij.psi.impl.source.tree.mvcc.ConcurrentVersionedValueHashMap
import com.intellij.psi.impl.source.tree.mvcc.ConcurrentVersionedValueHashMap.ValueStrength
import com.intellij.psi.impl.source.tree.mvcc.InternalPsiVersioning
import com.intellij.psi.impl.source.tree.mvcc.InternalPsiVersioning.PsiVersioningLockingListener
import com.intellij.psi.impl.source.tree.mvcc.PsiVersioningGarbageCollector
import com.intellij.psi.util.PsiVersioningService
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.util.application
import com.intellij.util.ref.GCWatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.future.asCompletableFuture
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.lang.ref.Reference
import java.util.function.BiConsumer
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@TestApplication
internal class ConcurrentVersionedValueHashMapTest {

  @ParameterizedTest
  @EnumSource
  fun `removed mapping stays reachable while psi version is frozen`(
    valueStrength: ValueStrength,
    @TestDisposable disposable: Disposable,
  ): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    installVersioningListeners(disposable)

    val map = ConcurrentVersionedValueHashMap<String, Payload>(valueStrength)
    val initialPayload = Payload("initial")

    runWriteAction {
      assertNull(map.put(KEY, initialPayload))
    }

    PsiVersioningService.freezePsiVersion {
      assertSingleKeyMapping(map, initialPayload)

      async(Dispatchers.Default) {
        backgroundWriteAction {
          assertSame(initialPayload, map.remove(KEY))
        }
      }.asCompletableFuture().get()

      assertSingleKeyMapping(map, initialPayload)
    }

    assertNoKeyMapping(map, initialPayload)
  }

  @ParameterizedTest
  @EnumSource
  fun `reinserted key keeps old value for frozen psi version`(
    valueStrength: ValueStrength,
    @TestDisposable disposable: Disposable,
  ): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    installVersioningListeners(disposable)

    val map = ConcurrentVersionedValueHashMap<String, Payload>(valueStrength)
    val initialPayload = Payload("initial")
    val replacementPayload = Payload("replacement")

    runWriteAction {
      assertNull(map.put(KEY, initialPayload))
    }

    PsiVersioningService.freezePsiVersion {
      async(Dispatchers.Default) {
        backgroundWriteAction {
          assertSame(initialPayload, map.remove(KEY))
        }
      }.asCompletableFuture().get()

      assertSingleKeyMapping(map, initialPayload)

      async(Dispatchers.Default) {
        backgroundWriteAction {
          assertNull(map.putIfAbsent(KEY, replacementPayload))
        }
      }.asCompletableFuture().get()

      assertSingleKeyMapping(map, initialPayload)
    }

    assertSingleKeyMapping(map, replacementPayload)
  }

  @ParameterizedTest
  @EnumSource
  fun `clear keeps mappings reachable while psi version is frozen`(
    valueStrength: ValueStrength,
    @TestDisposable disposable: Disposable,
  ): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    installVersioningListeners(disposable)

    val map = ConcurrentVersionedValueHashMap<String, Payload>(valueStrength)
    val firstPayload = Payload("first")
    val secondPayload = Payload("second")

    runWriteAction {
      map[FIRST_KEY] = firstPayload
      map[SECOND_KEY] = secondPayload
    }

    PsiVersioningService.freezePsiVersion {
      async(Dispatchers.Default) {
        backgroundWriteAction {
          map.clear()
        }
      }.asCompletableFuture().get()

      assertEquals(mapOf(FIRST_KEY to firstPayload, SECOND_KEY to secondPayload), map.snapshot())
      assertEquals(setOf(FIRST_KEY, SECOND_KEY), map.keys)
      assertEquals(2, map.size)
      assertFalse(map.isEmpty())
    }

    assertTrue(map.isEmpty())
    assertTrue(map.keys.isEmpty())
    assertTrue(map.values.isEmpty())
    assertTrue(map.entries.isEmpty())
  }

  @ParameterizedTest
  @EnumSource
  fun `forked timeline writes stay isolated from main timeline`(
    valueStrength: ValueStrength,
    @TestDisposable disposable: Disposable,
  ): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    installVersioningListeners(disposable)

    val map = ConcurrentVersionedValueHashMap<String, Payload>(valueStrength)
    val mainPayload = Payload("main")
    val forkedPayload = Payload("forked")
    val forkedOnlyPayload = Payload("forkedOnly")

    runWriteAction {
      map[FIRST_KEY] = mainPayload
    }

    val timeline = PsiVersioningService.forkTimeline()
    try {
      PsiVersioningService.executeWithTimeline(timeline) {
        assertSame(mainPayload, map[FIRST_KEY])
        assertNull(map[SECOND_KEY])

        assertSame(mainPayload, map.put(FIRST_KEY, forkedPayload))
        assertNull(map.putIfAbsent(SECOND_KEY, forkedOnlyPayload))

        assertSame(forkedPayload, map[FIRST_KEY])
        assertSame(forkedOnlyPayload, map[SECOND_KEY])
      }
    }
    finally {
      PsiVersioningService.forgetForkedTimeline(timeline)
    }

    assertSame(mainPayload, map[FIRST_KEY])
    assertNull(map[SECOND_KEY])
    assertEquals(mapOf(FIRST_KEY to mainPayload), map.snapshot())
  }

  @Test
  fun `value written only in forked timeline is released after timeline ends`(
    @TestDisposable disposable: Disposable,
  ): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    installVersioningListeners(disposable)

    // only a strong map shows whether the entry is still there, because a weak map does not retain its values
    val map = ConcurrentVersionedValueHashMap<String, Payload>(ValueStrength.STRONG)
    val timeline = PsiVersioningService.forkTimeline()
    val watcher = try {
      PsiVersioningService.executeWithTimeline(timeline) {
        storeCollectableValue(map)
      }
    }
    finally {
      PsiVersioningService.forgetForkedTimeline(timeline)
    }

    // the main timeline must advance past the forked version, and no other write must touch the map
    backgroundWriteAction { }
    application.service<PsiVersioningGarbageCollector>().awaitCleanup()

    watcher.ensureCollected()
    // the map must stay reachable, otherwise the value is collected together with it
    Reference.reachabilityFence(map)
  }

  @ParameterizedTest
  @EnumSource
  fun `entry iterator remove updates current version without affecting frozen snapshot`(
    valueStrength: ValueStrength,
    @TestDisposable disposable: Disposable,
  ): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    installVersioningListeners(disposable)

    val map = ConcurrentVersionedValueHashMap<String, Payload>(valueStrength)
    val firstPayload = Payload("first")
    val secondPayload = Payload("second")

    runWriteAction {
      map[FIRST_KEY] = firstPayload
      map[SECOND_KEY] = secondPayload
    }

    PsiVersioningService.freezePsiVersion {
      async(Dispatchers.Default) {
        backgroundWriteAction {
          val iterator = map.entries.iterator()
          while (iterator.hasNext()) {
            if (iterator.next().key == FIRST_KEY) {
              iterator.remove()
            }
          }
        }
      }.asCompletableFuture().get()

      assertEquals(mapOf(FIRST_KEY to firstPayload, SECOND_KEY to secondPayload), map.snapshot())
    }

    assertEquals(mapOf(SECOND_KEY to secondPayload), map.snapshot())
  }

  @ParameterizedTest
  @EnumSource
  fun `cleanup keeps mapping stored by a running write action`(
    valueStrength: ValueStrength,
    @TestDisposable disposable: Disposable,
  ): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    installVersioningListeners(disposable)

    val map = ConcurrentVersionedValueHashMap<String, Payload>(valueStrength)
    val payload = Payload("initial")

    backgroundWriteAction {
      map[KEY] = payload
      // a plain thread has no PSI version of the write action, like the garbage collector
      thread {
        map.liveVersionChanged(InternalPsiVersioning.PsiVersionRegistry.instance.minVersionForCleaning())
      }.join()
      assertSame(payload, map[KEY])
    }

    assertSingleKeyMapping(map, payload)
  }

  @Test
  fun `cleanup tolerates concurrent publication of psi versions`(
    @TestDisposable disposable: Disposable,
  ): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    installVersioningListeners(disposable)

    val map = ConcurrentVersionedValueHashMap<String, Payload>(ValueStrength.STRONG)
    val payload = Payload("initial")
    backgroundWriteAction {
      map[KEY] = payload
    }

    // each write action replaces the published version in the registry of the frozen versions
    val publisher = launch {
      repeat(PUBLICATION_COUNT) {
        backgroundWriteAction { }
      }
    }
    // the race window is small, so the cleanup runs during all publications
    while (publisher.isActive) {
      map.liveVersionChanged(InternalPsiVersioning.PsiVersionRegistry.instance.minVersionForCleaning())
    }

    assertSingleKeyMapping(map, payload)
  }

  @ParameterizedTest
  @EnumSource
  fun `concurrent map mutators use currently visible values`(valueStrength: ValueStrength) {
    val map = ConcurrentVersionedValueHashMap<String, Payload>(valueStrength)
    val one = Payload("one")
    val two = Payload("two")
    val three = Payload("three")
    val four = Payload("four")
    val five = Payload("five")
    val six = Payload("six")
    val seven = Payload("seven")
    val merged = Payload("merged")
    val putAllValue = Payload("putAll")
    val replacementB = Payload("replacementB")
    val replacementD = Payload("replacementD")

    assertNull(map.putIfAbsent("a", one))
    assertSame(one, map.putIfAbsent("a", two))
    assertFalse(map.remove("a", two))
    assertTrue(map.replace("a", one, two))
    assertSame(two, map.replace("a", three))
    assertSame(four, map.computeIfPresent("a") { _, value ->
      assertSame(three, value)
      four
    })
    assertNull(map.computeIfPresent("missing") { _, _ -> error("must not be called") })
    assertSame(five, map.computeIfAbsent("b") { five })
    assertNull(map.computeIfAbsent("missing") { null })
    assertFalse(map.containsKey("missing"))
    assertSame(six, map.compute("c") { _, value ->
      assertNull(value)
      six
    })
    assertSame(merged, map.merge("a", seven) { oldValue, newValue ->
      assertSame(four, oldValue)
      assertSame(seven, newValue)
      merged
    })
    assertNull(map.compute("a") { _, value ->
      assertSame(merged, value)
      null
    })
    assertFalse(map.containsKey("a"))

    map.putAll(mapOf("d" to putAllValue))
    val replacements = mapOf("b" to replacementB, "d" to replacementD)
    map.replaceAll { key, _ -> replacements[key] }

    assertEquals(replacements, map.snapshot())

    map.clear()
    assertTrue(map.isEmpty())
  }

  @Test
  fun `collected weak value disappears from visible views`() {
    val map = ConcurrentVersionedValueHashMap<String, Payload>(ValueStrength.WEAK)
    val watcher = storeCollectableValue(map)

    watcher.ensureCollected()

    assertNoKeyMapping(map)
  }

  @Test
  fun `put if absent stores new value when previous weak value was collected`() {
    val map = ConcurrentVersionedValueHashMap<String, Payload>(ValueStrength.WEAK)
    val watcher = storeCollectableValue(map)

    watcher.ensureCollected()

    val replacementPayload = Payload("replacement")

    assertNull(map.putIfAbsent(KEY, replacementPayload))
    assertSingleKeyMapping(map, replacementPayload)
  }

  @Test
  fun `strong value survives garbage collection`() {
    val strongMap = ConcurrentVersionedValueHashMap<String, Payload>(ValueStrength.STRONG)
    strongMap[KEY] = Payload("retained")
    // the collection of a weak value proves that the garbage collector ran
    val watcher = storeCollectableValue(ConcurrentVersionedValueHashMap(ValueStrength.WEAK))

    watcher.ensureCollected()

    assertEquals("retained", strongMap[KEY].toString())
  }

  private fun installVersioningListeners(disposable: Disposable) {
    val listener = PsiVersioningLockingListener()
    ApplicationManagerEx.getApplicationEx().addWriteActionListener(listener, disposable)
    ApplicationManagerEx.getApplicationEx().addReadActionListener(listener, disposable)
    ApplicationManagerEx.getApplicationEx().addWriteIntentReadActionListener(listener, disposable)
    ApplicationManagerEx.getApplicationEx().addSuspendingWriteActionListener(listener, disposable)
    ApplicationManagerEx.getApplicationEx().addTransferredWriteActionListener(listener, disposable)
  }

  private fun assertSingleKeyMapping(map: ConcurrentVersionedValueHashMap<String, Payload>, value: Payload) {
    assertEquals(1, map.size)
    assertFalse(map.isEmpty())
    assertTrue(map.containsKey(KEY))
    assertTrue(map.containsValue(value))
    assertEquals(setOf(KEY), map.keys)
    assertEquals(listOf(value), map.values.toList())

    val entry = map.entries.single()
    assertEquals(KEY, entry.key)
    assertSame(value, entry.value)

    var forEachInvocations = 0
    map.forEach(BiConsumer { entryKey, entryValue ->
      assertEquals(KEY, entryKey)
      assertSame(value, entryValue)
      forEachInvocations++
    })
    assertEquals(1, forEachInvocations)
  }

  private fun assertNoKeyMapping(map: ConcurrentVersionedValueHashMap<String, Payload>, value: Payload? = null) {
    assertNull(map[KEY])
    assertFalse(map.containsKey(KEY))
    if (value != null) {
      assertFalse(map.containsValue(value))
    }
    assertEquals(0, map.size)
    assertTrue(map.isEmpty())
    assertTrue(map.keys.isEmpty())
    assertTrue(map.values.isEmpty())
    assertTrue(map.entries.isEmpty())
  }

  private fun ConcurrentVersionedValueHashMap<String, Payload>.snapshot(): Map<String, Payload> {
    return entries.associate { it.key to it.value }
  }

  private fun storeCollectableValue(map: ConcurrentVersionedValueHashMap<String, Payload>): GCWatcher {
    val ref = Ref.create(Payload("collected"))
    map[KEY] = ref.get()!!
    return GCWatcher.fromClearedRef(ref)
  }

  private class Payload(private val name: String) {
    override fun toString(): String {
      return name
    }
  }

  companion object {
    private const val KEY = "key"
    private const val FIRST_KEY = "first"
    private const val SECOND_KEY = "second"
    private const val PUBLICATION_COUNT = 50_000
  }
}
