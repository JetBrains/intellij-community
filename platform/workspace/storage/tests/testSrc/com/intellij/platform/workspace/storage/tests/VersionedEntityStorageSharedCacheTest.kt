// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.workspace.storage.tests

import com.intellij.platform.workspace.storage.CachedValue
import com.intellij.platform.workspace.storage.CachedValueWithParameter
import com.intellij.platform.workspace.storage.EntityStorage
import com.intellij.platform.workspace.storage.ImmutableEntityStorage
import com.intellij.platform.workspace.storage.impl.ValuesCache
import com.intellij.platform.workspace.storage.impl.VersionedEntityStorageImpl
import com.intellij.platform.workspace.storage.testEntities.entities.MySource
import com.intellij.platform.workspace.storage.testEntities.entities.SourceEntity
import org.junit.jupiter.api.Test
import kotlin.test.assertSame

/**
 * Several [VersionedEntityStorageImpl] objects can read one [ValuesCache] of their initial storage.
 * A value in that cache must be a value of the initial storage, also when one of the objects gets a new storage during a read.
 */
class VersionedEntityStorageSharedCacheTest {
  @Test
  fun `cached value of a shared cache is computed for the storage of the cache`() {
    val (initial, changed) = twoStorages()
    val sharedCache = ValuesCache()
    val storageOfValue = CachedValue<EntityStorage> { it }

    val replacedDuringRead = ReplacedDuringRead(initial, changed, sharedCache)
    replacedDuringRead.cachedValue(storageOfValue)

    val other = VersionedEntityStorageImpl(initial, sharedCache)
    assertSame(initial, other.cachedValue(storageOfValue))
  }

  @Test
  fun `cached value with a parameter of a shared cache is computed for the storage of the cache`() {
    val (initial, changed) = twoStorages()
    val sharedCache = ValuesCache()
    val storageOfValue = CachedValueWithParameter<String, EntityStorage> { storage, _ -> storage }

    val replacedDuringRead = ReplacedDuringRead(initial, changed, sharedCache)
    replacedDuringRead.cachedValue(storageOfValue, "parameter")

    val other = VersionedEntityStorageImpl(initial, sharedCache)
    assertSame(initial, other.cachedValue(storageOfValue, "parameter"))
  }

  private fun twoStorages(): Pair<ImmutableEntityStorage, ImmutableEntityStorage> {
    val initial = createEmptyBuilder().toSnapshot()
    val builder = createBuilderFrom(initial)
    builder addEntity SourceEntity("hello", MySource)
    return initial to builder.toSnapshot()
  }

  /**
   * A storage that a writer replaces at the first read of [current].
   * This is the order of a reader that chose the cache, and then lost the processor to the writer before it read the storage.
   */
  private class ReplacedDuringRead(
    initial: ImmutableEntityStorage,
    private val changed: ImmutableEntityStorage,
    sharedCache: ValuesCache,
  ) : VersionedEntityStorageImpl(initial, sharedCache) {
    private var replaced = false

    override val current: ImmutableEntityStorage
      get() {
        if (!replaced) {
          replaced = true
          replace(changed, emptyMap(), emptySet(), {}, {})
        }
        return super.current
      }
  }
}
