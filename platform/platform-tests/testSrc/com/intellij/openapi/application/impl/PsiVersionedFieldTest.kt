// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.backgroundWriteAction
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.components.service
import com.intellij.psi.impl.source.tree.CompositeElement
import com.intellij.psi.impl.source.tree.LeafPsiElement
import com.intellij.psi.impl.source.tree.mvcc.InternalPsiVersioning
import com.intellij.psi.impl.source.tree.mvcc.InternalPsiVersioning.PsiVersioningLockingListener
import com.intellij.psi.impl.source.tree.mvcc.PsiVersionCleanable
import com.intellij.psi.impl.source.tree.mvcc.PsiVersionedField
import com.intellij.psi.impl.source.tree.mvcc.PsiVersioningGarbageCollector
import com.intellij.psi.impl.source.tree.mvcc.VersionedPayloadMap
import com.intellij.psi.tree.IElementType
import com.intellij.psi.util.PsiVersioningService
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.util.application
import com.intellij.util.containers.VarHandleWrapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.future.asCompletableFuture
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@TestApplication
@RegistryKey(key = "psi.enable.persistent.syntax.tree", value = "true")
internal class PsiVersionedFieldTest {

  @Test
  fun `a value of the owner version is stored without a map and is visible from the owner version on`() {
    val value = Value("value")
    val stored = PsiVersionedField.craftNewValue(null, 10, 10, value)

    assertSame(value, stored)
    assertFalse(PsiVersionedField.needsCleanup(stored))
    assertNull(PsiVersionedField.get<Value>(stored, 10, 8))
    assertSame(value, PsiVersionedField.get<Value>(stored, 10, 10))
    assertSame(value, PsiVersionedField.get<Value>(stored, 10, 11))
    assertSame(value, PsiVersionedField.get<Value>(stored, 10, 20))
  }

  @Test
  fun `a value of a forked owner version is visible in that version only`() {
    val forked = Value("forked")
    val stored = PsiVersionedField.craftNewValue(null, 11, 11, forked)

    assertSame(forked, PsiVersionedField.get<Value>(stored, 11, 11))
    assertNull(PsiVersionedField.get<Value>(stored, 11, 12))
  }

  @Test
  fun `a value of the owner version replaces the stored value`() {
    val first = Value("first")
    val second = Value("second")
    val stored = PsiVersionedField.craftNewValue(PsiVersionedField.craftNewValue(null, 10, 10, first), 10, 10, second)

    assertSame(second, stored)
    assertNull(PsiVersionedField.craftNewValue(stored, 10, 10, null))
  }

  @Test
  fun `the same value in a reachable version changes nothing`() {
    val value = Value("value")
    val stored = PsiVersionedField.craftNewValue(null, 10, 10, value)

    assertSame(stored, PsiVersionedField.craftNewValue(stored, 10, 12, value))
    assertSame(stored, PsiVersionedField.craftNewValue(stored, 10, 11, value))
  }

  @Test
  fun `null in a version that is not the owner version is stored explicitly`() {
    val stored = PsiVersionedField.craftNewValue(null, 10, 12, null)

    assertIs<VersionedPayloadMap>(stored)
    assertTrue(PsiVersionedField.isErasedFor(stored, 10, 12))
    assertNull(PsiVersionedField.craftNewValue(null, 10, 10, null))
  }

  @Test
  fun `a value of an older version stays invisible after null in a newer version`() {
    // a reader at version 12 computes the value while a writer at version 14 erases it
    val erased = PsiVersionedField.craftNewValue(null, 10, 14, null)
    val stored = PsiVersionedField.craftNewValue(erased, 10, 12, Value("stale"))

    assertNull(PsiVersionedField.get<Value>(stored, 10, 14))
    assertNull(PsiVersionedField.get<Value>(stored, 10, 16))
    assertTrue(PsiVersionedField.isErasedFor(stored, 10, 14))
  }

  @Test
  fun `a value of the owner version stays invisible after null in a newer version`() {
    val erased = PsiVersionedField.craftNewValue(null, 10, 12, null)
    val stored = PsiVersionedField.craftNewValue(erased, 10, 10, Value("stale"))

    assertNull(PsiVersionedField.get<Value>(stored, 10, 12))
  }

  @Test
  fun `direct null is erased only for the owner version`() {
    assertTrue(PsiVersionedField.isErasedFor(null, 10, 10))
    assertFalse(PsiVersionedField.isErasedFor(null, 10, 12))
    assertFalse(PsiVersionedField.isErasedFor(Value("value"), 10, 10))
    assertFalse(PsiVersionedField.isErasedFor(PsiVersionedField.craftNewValue(null, 10, 12, Value("value")), 10, 12))
  }

  @Test
  fun `a value of a newer version keeps the older value for the older versions`() {
    val older = Value("older")
    val newer = Value("newer")
    val stored = PsiVersionedField.craftNewValue(PsiVersionedField.craftNewValue(null, 10, 10, older), 10, 12, newer)

    assertIs<VersionedPayloadMap>(stored)
    assertTrue(PsiVersionedField.needsCleanup(stored))
    assertSame(older, PsiVersionedField.get<Value>(stored, 10, 10))
    assertSame(older, PsiVersionedField.get<Value>(stored, 10, 11))
    assertSame(newer, PsiVersionedField.get<Value>(stored, 10, 12))
  }

  @Test
  fun `a value of a version that is not the owner version needs a map`() {
    val value = Value("value")
    val stored = PsiVersionedField.craftNewValue(null, 10, 12, value)

    assertIs<VersionedPayloadMap>(stored)
    assertNull(PsiVersionedField.get<Value>(stored, 10, 10))
    assertSame(value, PsiVersionedField.get<Value>(stored, 10, 12))
  }

  @Test
  fun `null in a newer version hides the value from the newer versions only`() {
    val older = Value("older")
    val stored = PsiVersionedField.craftNewValue(PsiVersionedField.craftNewValue(null, 10, 10, older), 10, 12, null)

    assertSame(older, PsiVersionedField.get<Value>(stored, 10, 10))
    assertNull(PsiVersionedField.get<Value>(stored, 10, 12))
  }

  @Test
  fun `the cleanup gives back the value itself when one version stays`() {
    val older = Value("older")
    val newer = Value("newer")
    val stored = PsiVersionedField.craftNewValue(PsiVersionedField.craftNewValue(null, 10, 10, older), 10, 12, newer)

    assertSame(stored, PsiVersionedField.craftCleanedUp(stored, 10, 10))
    val cleaned = PsiVersionedField.craftCleanedUp(stored, 10, 12)
    assertSame(newer, cleaned)
    assertSame(newer, PsiVersionedField.get<Value>(cleaned, 10, 12))
    assertSame(newer, PsiVersionedField.get<Value>(cleaned, 10, 14))
  }

  @Test
  fun `the cleanup keeps a map when the owner version is forked`() {
    val forked = Value("forked")
    val newer = Value("newer")
    val stored = PsiVersionedField.craftNewValue(PsiVersionedField.craftNewValue(null, 11, 11, forked), 11, 12, newer)

    val cleaned = PsiVersionedField.craftCleanedUp(stored, 11, 12)
    assertIs<VersionedPayloadMap>(cleaned)
    assertSame(newer, PsiVersionedField.get<Value>(cleaned, 11, 12))
  }

  @Test
  fun `the cleanup keeps a map when the remaining version is newer than the barrier`() {
    val older = Value("older")
    val newer = Value("newer")
    val stored = PsiVersionedField.craftNewValue(PsiVersionedField.craftNewValue(null, 10, 10, older), 10, 14, newer)

    val cleaned = PsiVersionedField.craftCleanedUp(stored, 10, 12)
    assertSame(stored, cleaned)
    assertSame(older, PsiVersionedField.get<Value>(cleaned, 10, 12))
  }

  @Test
  fun `the cleanup gives back null when the newest version stores null`() {
    val older = Value("older")
    val stored = PsiVersionedField.craftNewValue(PsiVersionedField.craftNewValue(null, 10, 10, older), 10, 12, null)

    assertNull(PsiVersionedField.craftCleanedUp(stored, 10, 12))
  }

  @Test
  fun `the cleanup keeps a value without a map`() {
    val value = Value("value")

    assertSame(value, PsiVersionedField.craftCleanedUp(value, 10, 20))
    assertNull(PsiVersionedField.craftCleanedUp(null, 10, 20))
  }

  @Test
  fun `craftNewValue with minVersion stores directly when minVersion covers the write version`() {
    val first = Value("first")
    val second = Value("second")

    val stored = PsiVersionedField.craftNewValue(null, 10, 12, first, 12)
    assertSame(first, stored)
    assertFalse(PsiVersionedField.needsCleanup(stored))

    val replaced = PsiVersionedField.craftNewValue(first, 10, 14, second, 14)
    assertSame(second, replaced)
    assertFalse(PsiVersionedField.needsCleanup(replaced))
  }

  @Test
  fun `craftNewValue with minVersion compacts an obsolete map before storing`() {
    val first = Value("first")
    val second = Value("second")
    val third = Value("third")
    val map = PsiVersionedField.craftNewValue(first, 10, 12, second)
    assertIs<VersionedPayloadMap>(map)

    val stored = PsiVersionedField.craftNewValue(map, 10, 14, third, 14)
    assertSame(third, stored)
    assertFalse(PsiVersionedField.needsCleanup(stored))
  }

  @Test
  fun `craftNewValue with minVersion keeps a map when write is ahead, forked, or null`() {
    val value = Value("value")

    assertIs<VersionedPayloadMap>(PsiVersionedField.craftNewValue(null, 10, 14, value, 12))
    assertIs<VersionedPayloadMap>(PsiVersionedField.craftNewValue(null, 10, 13, value, 12))
    assertIs<VersionedPayloadMap>(PsiVersionedField.craftNewValue(null, 11, 12, value, 12))

    val erased = PsiVersionedField.craftNewValue(null, 10, 12, null, 12)
    assertIs<VersionedPayloadMap>(erased)
    assertTrue(PsiVersionedField.isErasedFor(erased, 10, 12))
  }

  @Test
  fun `set compacts a map back to a direct value after async cleanup`(@TestDisposable disposable: Disposable): Unit =
    timeoutRunBlocking(context = Dispatchers.Default) {
      installVersioningListeners(disposable)
      val initial = Value("initial")
      val updated = Value("updated")
      val owner = CleanableOwner(initial)

      runWriteAction {
        assertSame(initial, owner.set(updated))
        assertIs<VersionedPayloadMap>(owner.rawField)
      }

      System.gc()
      application.service<PsiVersioningGarbageCollector>().awaitCleanup()

      assertSame(updated, owner.rawField)
      assertSame(updated, owner.get())
    }

  @Test
  fun `read-time writes skip map allocation when no older version is frozen`(@TestDisposable disposable: Disposable): Unit =
    timeoutRunBlocking(context = Dispatchers.Default) {
      installVersioningListeners(disposable)
      val initial = Value("initial")
      val lazyValue = Value("lazy")
      val owner = CleanableOwner(null)

      runWriteAction { }

      runReadActionBlocking {
        assertSame(lazyValue, owner.getOrPut(lazyValue))
        assertSame(lazyValue, owner.rawField)
        assertSame(lazyValue, owner.set(initial))
        assertSame(initial, owner.rawField)
      }
    }

  @Test
  fun `frozen version keeps old value until released and then compacts`(@TestDisposable disposable: Disposable): Unit =
    timeoutRunBlocking(context = Dispatchers.Default) {
      installVersioningListeners(disposable)
      val initial = Value("initial")
      val updated = Value("updated")
      val owner = CleanableOwner(initial)

      PsiVersioningService.freezePsiVersion {
        assertSame(initial, owner.get())

        async(Dispatchers.Default) {
          backgroundWriteAction {
            assertSame(initial, owner.set(updated))
          }
        }.asCompletableFuture().get()

        application.service<PsiVersioningGarbageCollector>().cleanupNow()
        assertIs<VersionedPayloadMap>(owner.rawField)
        assertSame(initial, owner.get())
      }

      application.service<PsiVersioningGarbageCollector>().awaitCleanup()
      assertSame(updated, owner.rawField)
      assertSame(updated, owner.get())
    }

  @Test
  fun `TreeElement fields compact without async cleanup`(@TestDisposable disposable: Disposable): Unit =
    timeoutRunBlocking(context = Dispatchers.Default) {
      installVersioningListeners(disposable)
      val compositeType = object : IElementType("TEST_COMPOSITE", null, false) {}
      val leafType = object : IElementType("TEST_LEAF", null, false) {}

      val composite = runWriteAction {
        InternalPsiVersioning.inVersionedEnvironment(true) {
          val parent = CompositeElement(compositeType)
          parent.rawAddChildrenWithoutNotifications(LeafPsiElement(leafType, "abc"))
          parent
        }
      }

      runWriteAction {
        InternalPsiVersioning.inVersionedEnvironment(true) {
          composite.rawAddChildrenWithoutNotifications(LeafPsiElement(leafType, "defg"))
        }
      }
      assertEquals(7, composite.textLength)

      val lastChildField = CompositeElement::class.java.getDeclaredField("lastChild").apply { isAccessible = true }
      val cachedLengthField = CompositeElement::class.java.getDeclaredField("myCachedLength").apply { isAccessible = true }
      assertIs<VersionedPayloadMap>(lastChildField.get(composite))

      application.service<PsiVersioningGarbageCollector>().awaitCleanup()

      assertIs<VersionedPayloadMap>(lastChildField.get(composite))
      assertEquals(7, composite.textLength)

      // A read-time lazy cache write stores the current value directly when no older version is frozen.
      runWriteAction {
        composite.clearCaches()
      }
      runReadActionBlocking {
        assertEquals(7, composite.textLength)
        assertFalse(PsiVersionedField.needsCleanup(cachedLengthField.get(composite)))
      }

      // Subsequent structural writes drop stale versions and keep the map bounded.
      repeat(5) {
        runWriteAction {
          InternalPsiVersioning.inVersionedEnvironment(true) {
            composite.rawAddChildrenWithoutNotifications(LeafPsiElement(leafType, "x"))
          }
        }
        val lastChildMap = lastChildField.get(composite) as VersionedPayloadMap
        assertTrue(lastChildMap.size() <= 2)
      }
      runWriteAction {
        composite.clearCaches()
      }
      assertEquals(12, composite.textLength)
    }

  private fun installVersioningListeners(disposable: Disposable) {
    val listener = PsiVersioningLockingListener()
    ApplicationManagerEx.getApplicationEx().addWriteActionListener(listener, disposable)
    ApplicationManagerEx.getApplicationEx().addReadActionListener(listener, disposable)
    ApplicationManagerEx.getApplicationEx().addWriteIntentReadActionListener(listener, disposable)
    ApplicationManagerEx.getApplicationEx().addSuspendingWriteActionListener(listener, disposable)
  }

  private class CleanableOwner(initial: Value?) : PsiVersionCleanable {
    companion object {
      private val STORED: VarHandleWrapper = VarHandleWrapper.getFactory().create(CleanableOwner::class.java, "stored", Any::class.java)
    }

    private val creationVersion: Long = InternalPsiVersioning.getCurrentPsiVersion()

    @Volatile
    private var stored: Any? = initial

    val rawField: Any?
      get() = stored

    fun get(): Value? = PsiVersionedField.get(stored, creationVersion)

    fun set(value: Value?): Value? = PsiVersionedField.set(STORED, this, creationVersion, value)

    fun getOrPut(value: Value): Value = PsiVersionedField.getOrPut(STORED, this, creationVersion, value)

    override fun liveVersionChanged(minVersion: Long) {
      PsiVersionedField.cleanUp(STORED, this, creationVersion, minVersion)
    }
  }

  private class Value(private val name: String) {
    override fun toString(): String = name
  }
}
