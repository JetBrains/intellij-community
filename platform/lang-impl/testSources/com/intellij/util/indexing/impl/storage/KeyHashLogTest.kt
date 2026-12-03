// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.util.indexing.impl.storage

import com.intellij.openapi.Disposable
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.roots.ProjectRootModificationTracker
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.registerOrReplaceServiceInstance
import com.intellij.util.indexing.IdFilter
import com.intellij.util.indexing.IdFilter.FilterScopeType
import com.intellij.util.io.ChannelsAccessor
import com.intellij.util.io.EnumeratorStringDescriptor
import com.intellij.util.io.ResizeableMappedFile
import com.intellij.util.io.StorageLockContext
import com.intellij.util.io.keyStorage.AppendableStorageBackedByResizableMappedFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import org.junit.jupiter.api.io.TempDir
import java.lang.ref.SoftReference
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.function.IntPredicate

@TestApplication
class KeyHashLogTest {
  @TempDir
  lateinit var temporaryDirectory: Path

  @TestDisposable
  lateinit var disposable: Disposable

  @Test
  fun testAdd() {
    val dir = Files.createTempDirectory(temporaryDirectory, "")
    openFileKeyHashLog(dir.resolve("keyHashLog")).use {
      it.addKeyHashToVirtualFileMapping("qwe", 1)
      it.addKeyHashToVirtualFileMapping("qwe", 2)
      it.addKeyHashToVirtualFileMapping("asd", 2)

      val hashes = it.getSuitableKeyHashes(setOf(1, 2).toFilter(), project)
      assertAcceptsExactly(setOf("qwe", "asd"), setOf("qwe", "asd"), hashes)
    }
  }

  @Test
  fun testGetSuitableKeyHashesIncludesMappingsFromAppendBuffer() {
    val dir = Files.createTempDirectory(temporaryDirectory, "")
    openFileKeyHashLog(dir.resolve("keyHashLog")).use { keyHashLog ->
      val mapping = keyHashLog.getFileMapping()

      keyHashLog.addKeyHashToVirtualFileMapping("qwe", 1)

      assertTrue(mapping.isDirty, "The test mapping must contain changes that were not forced explicitly")
      assertNotNull(mapping.getFieldValue<Any?>("appendBuffer"), "The test entry must remain in the append buffer")

      val hashes = keyHashLog.getSuitableKeyHashes(setOf(1).toFilter())
      assertEquals(setOf("qwe").toHashes(), hashes, "The scan must include entries that it flushes from the append buffer")
    }
  }

  @Test
  fun testAddRemove() {
    val dir = Files.createTempDirectory(temporaryDirectory, "")
    openFileKeyHashLog(dir.resolve("keyHashLog")).use {
      it.addKeyHashToVirtualFileMapping("qwe", 1)
      it.removeKeyHashToVirtualFileMapping("qwe", 1)
      it.removeKeyHashToVirtualFileMapping("asd", 2)
      it.addKeyHashToVirtualFileMapping("zxc", 3)
      it.removeKeyHashToVirtualFileMapping("zxc", 3)

      val hashes = it.getSuitableKeyHashes(setOf(1, 2, 3).toFilter(), project)
      assertAcceptsExactly(emptySet(), setOf("qwe", "asd", "zxc"), hashes)
    }
  }

  @Test
  fun testAddRemoveAdd() {
    val dir = Files.createTempDirectory(temporaryDirectory, "")
    openFileKeyHashLog(dir.resolve("keyHashLog")).use {
      it.addKeyHashToVirtualFileMapping("qwe", 1)
      it.removeKeyHashToVirtualFileMapping("qwe", 1)
      it.addKeyHashToVirtualFileMapping("qwe", 1)

      val hashes = it.getSuitableKeyHashes(setOf(1).toFilter(), project)
      assertAcceptsExactly(setOf("qwe"), setOf("qwe"), hashes)
    }
  }

  @Test
  fun testIdFilterIntersection() {
    val dir = Files.createTempDirectory(temporaryDirectory, "")
    openFileKeyHashLog(dir.resolve("keyHashLog")).use {
      it.addKeyHashToVirtualFileMapping("qwe", 1)

      val hashes = it.getSuitableKeyHashes(setOf(2).toFilter(), project)
      assertAcceptsExactly(emptySet(), setOf("qwe"), hashes)
    }
  }

  @Test
  fun testKeyMovedToAnotherFile() {
    val dir = Files.createTempDirectory(temporaryDirectory, "")
    openFileKeyHashLog(dir.resolve("keyHashLog")).use {
      it.addKeyHashToVirtualFileMapping("qwe", 1)
      it.addKeyHashToVirtualFileMapping("qwe", 2)
      it.addKeyHashToVirtualFileMapping("qwe", -1)

      val hashes = it.getSuitableKeyHashes(setOf(2, 1).toFilter(), project)
      assertAcceptsExactly(setOf("qwe"), setOf("qwe"), hashes)

      val hashes1 = it.getSuitableKeyHashes(setOf(2).toFilter(), project)
      assertAcceptsExactly(setOf("qwe"), setOf("qwe"), hashes1)
    }
  }

  @Test
  fun testCompaction() {
    val dir = Files.createTempDirectory(temporaryDirectory, "")
    openFileKeyHashLog(dir.resolve("keyHashLog")).use {
      it.addKeyHashToVirtualFileMapping("qwe", 1)
      it.removeKeyHashToVirtualFileMapping("qwe", 1)
      it.addKeyHashToVirtualFileMapping("qwe", 1)

      assertFalse(it.isRequiresCompaction)
      val hashes = it.getSuitableKeyHashes(setOf(1).toFilter(), project)
      assertTrue(it.isRequiresCompaction)

      assertAcceptsExactly(setOf("qwe"), setOf("qwe"), hashes)
    }

    openFileKeyHashLog(dir.resolve("keyHashLog")).use {
      assertFalse(it.isRequiresCompaction)
      val hashes = it.getSuitableKeyHashes(setOf(1).toFilter(), project)
      assertAcceptsExactly(setOf("qwe"), setOf("qwe"), hashes)
    }
  }

  @Test
  fun testCompactionSwapsAllFiles() {
    val dir = Files.createTempDirectory(temporaryDirectory, "")
    openFileKeyHashLog(dir.resolve("keyHashLog")).use {
      it.addKeyHashToVirtualFileMapping("qwe", 1)
      it.removeKeyHashToVirtualFileMapping("qwe", 1)
      it.addKeyHashToVirtualFileMapping("qwe", 1)

      it.getSuitableKeyHashes(setOf(1).toFilter(), project)
      assertTrue(it.isRequiresCompaction)
    }

    val beforeCompactionMainFileBytes: ByteArray
    val beforeCompactionLenFileBytes: ByteArray

    Files.newDirectoryStream(dir).use {
      val dirMap = it.groupBy { p -> p.fileName.toString() }
      assertEquals(3, dirMap.entries.size)

      beforeCompactionMainFileBytes = Files.readAllBytes(dirMap["keyHashLog.project"]!!.first())
      beforeCompactionLenFileBytes = Files.readAllBytes(dirMap["keyHashLog.project.len"]!!.first())
      assertTrue(dirMap.containsKey("keyHashLog.project.require.compaction"))
    }

    openFileKeyHashLog(dir.resolve("keyHashLog")).use {
      assertFalse(it.isRequiresCompaction)
      val hashes = it.getSuitableKeyHashes(setOf(1).toFilter(), project)
      assertAcceptsExactly(setOf("qwe"), setOf("qwe"), hashes)
    }

    Files.newDirectoryStream(dir).use {
      val dirMap = it.groupBy { p -> p.fileName.toString() }
      assertEquals(2, dirMap.entries.size)

      val afterCompactionMainFileBytes = Files.readAllBytes(dirMap["keyHashLog.project"]!!.first())
      val afterCompactionLenFileBytes = Files.readAllBytes(dirMap["keyHashLog.project.len"]!!.first())

      assertFalse(beforeCompactionMainFileBytes.contentEquals(afterCompactionMainFileBytes))
      assertFalse(beforeCompactionLenFileBytes.contentEquals(afterCompactionLenFileBytes))
    }
  }

  @Test
  fun testDoNotCacheResultsForNonProjectFilters() {
    val dir = Files.createTempDirectory(temporaryDirectory, "")
    openFileKeyHashLog(dir.resolve("keyHashLog")).use {
      it.addKeyHashToVirtualFileMapping("qwe", 1)
      it.addKeyHashToVirtualFileMapping("asd", 2)

      val resultForSubProjectFilterNotCached = it.getSuitableKeyHashes(setOf(1).toFilter(FilterScopeType.OTHER), project)
      assertAcceptsExactly(setOf("qwe"), setOf("qwe", "asd"), resultForSubProjectFilterNotCached)

      val resultForProjectAndLibraryFilter = it.getSuitableKeyHashes(setOf(1, 2).toFilter(FilterScopeType.PROJECT_AND_LIBRARIES), project)
      assertAcceptsExactly(setOf("qwe", "asd"), setOf("qwe", "asd"), resultForProjectAndLibraryFilter)

      val resultForSubProjectFilterCached = it.getSuitableKeyHashes(setOf(1).toFilter(FilterScopeType.OTHER), project)
      assertAcceptsExactly(setOf("qwe"), setOf("qwe", "asd"), resultForSubProjectFilterCached)

      val resultForProjectFilter = it.getSuitableKeyHashes(setOf(1).toFilter(FilterScopeType.PROJECT), project)
      assertAcceptsExactly(setOf("qwe"), setOf("qwe", "asd"), resultForProjectFilter)
    }
  }

  @Test
  fun testProjectAndLibrariesCacheReadsAppendedTail() {
    assumeProjectAndLibrariesCacheEnabled()

    val dir = Files.createTempDirectory(temporaryDirectory, "")
    openFileKeyHashLog(dir.resolve("keyHashLog")).use { keyHashLog ->
      val filter = setOf(1, 2).toFilter(FilterScopeType.PROJECT_AND_LIBRARIES)
      keyHashLog.addKeyHashToVirtualFileMapping("qwe", 1)
      keyHashLog.addKeyHashToVirtualFileMapping("asd", 2)

      val initialHashes = keyHashLog.getSuitableKeyHashes(filter, project)
      assertAcceptsExactly(
        setOf("qwe", "asd"),
        setOf("qwe", "asd"),
        initialHashes,
        "The initial scan must return an exact hash set",
      )

      val initialCache = keyHashLog.getCachedProjectKeyHashes()
      keyHashLog.removeKeyHashToVirtualFileMapping("qwe", 1)
      keyHashLog.addKeyHashToVirtualFileMapping("zxc", 1)

      val updatedHashes = keyHashLog.getSuitableKeyHashes(filter, project)
      assertAcceptsExactly(
        setOf("qwe", "asd", "zxc"),
        setOf("qwe", "asd", "zxc"),
        updatedHashes,
        "The incremental cache must add hashes from the tail and can retain a removed hash",
      )

      val updatedCache = keyHashLog.getCachedProjectKeyHashes()
      assertSame(initialCache, updatedCache, "The tail scan must update the existing cache")
      val removesUnaccountedFor: Int = updatedCache.getFieldValue("removesUnaccountedFor")
      assertEquals(
        1,
        removesUnaccountedFor,
        "The cache must account for one removal that it could not apply exactly",
      )

      val storage = keyHashLog.getFieldValue<KeyHashLogStorage>("myStorage")
      val scannedUpTo = updatedCache.getFieldValue<KeyHashLogStorage.Position>("scannedUpTo")
      assertEquals(
        storage.endPosition(),
        scannedUpTo,
        "The cache position must advance to the end of the appended tail",
      )
    }
  }

  @Test
  fun testProjectAndLibrariesCacheIsRebuiltAfterProjectRootsChange() {
    assumeProjectAndLibrariesCacheEnabled()

    val rootsTracker = TestProjectRootModificationTracker()
    project.registerOrReplaceServiceInstance(ProjectRootModificationTracker::class.java, rootsTracker, disposable)

    val dir = Files.createTempDirectory(temporaryDirectory, "")
    openFileKeyHashLog(dir.resolve("keyHashLog")).use { keyHashLog ->
      keyHashLog.addKeyHashToVirtualFileMapping("qwe", 1)
      keyHashLog.addKeyHashToVirtualFileMapping("asd", 2)

      val initialHashes = keyHashLog.getSuitableKeyHashes(setOf(1).toFilter(FilterScopeType.PROJECT_AND_LIBRARIES), project)
      assertAcceptsExactly(setOf("qwe"), setOf("qwe", "asd"), initialHashes)
      val initialCache = keyHashLog.getCachedProjectKeyHashes()

      rootsTracker.incModificationCount()

      val rebuiltHashes = keyHashLog.getSuitableKeyHashes(setOf(1, 2).toFilter(FilterScopeType.PROJECT_AND_LIBRARIES), project)
      assertAcceptsExactly(
        setOf("qwe", "asd"),
        setOf("qwe", "asd"),
        rebuiltHashes,
        "The cache must include mappings that became project mappings after the roots changed",
      )
      assertNotSame(initialCache, keyHashLog.getCachedProjectKeyHashes(), "A roots change must replace the cache state")
    }
  }

  @Test
  fun testProjectAndLibrariesCacheRestoresCheckpointAfterSoftReferenceIsCleared() {
    assumeProjectAndLibrariesCacheEnabled()

    val dir = Files.createTempDirectory(temporaryDirectory, "")
    openFileKeyHashLog(dir.resolve("keyHashLog")).use { keyHashLog ->
      val filter = setOf(1, 2, 3).toFilter(FilterScopeType.PROJECT_AND_LIBRARIES)
      keyHashLog.addKeyHashToVirtualFileMapping("qwe", 1)
      keyHashLog.addKeyHashToVirtualFileMapping("asd", 2)
      keyHashLog.addKeyHashToVirtualFileMapping("zxc", 3)
      keyHashLog.getSuitableKeyHashes(filter, project)

      keyHashLog.removeKeyHashToVirtualFileMapping("qwe", 1)
      keyHashLog.addKeyHashToVirtualFileMapping("new", 1)
      val updatedHashes = keyHashLog.getSuitableKeyHashes(filter, project)
      val checkedKeys = setOf("qwe", "asd", "zxc", "new")
      assertAcceptsExactly(
        checkedKeys,
        checkedKeys,
        updatedHashes,
        "The weakly actual cache must retain the removed hash",
      )

      val reference = keyHashLog.getCachedProjectKeyHashesReference()
      val cacheBeforeClear = requireNotNull(reference.get()) { "The project key hashes cache must exist before it is cleared" }
      reference.clear()

      val restoredHashes = keyHashLog.getSuitableKeyHashes(filter, project)
      assertAcceptsExactly(
        checkedKeys,
        checkedKeys,
        restoredHashes,
        "The disk checkpoint must restore the weakly actual hash set",
      )

      val cacheAfterClear = keyHashLog.getCachedProjectKeyHashes()
      assertNotSame(cacheBeforeClear, cacheAfterClear, "A cleared soft reference must load a new cache object")
      val removesUnaccountedFor: Int = cacheAfterClear.getFieldValue("removesUnaccountedFor")
      assertEquals(
        1,
        removesUnaccountedFor,
        "The disk checkpoint must restore the removal counter",
      )
    }
  }

  @Test
  fun testParallelTailScansUseOneCacheState() {
    assumeProjectAndLibrariesCacheEnabled()

    val dir = Files.createTempDirectory(temporaryDirectory, "")
    openFileKeyHashLog(dir.resolve("keyHashLog")).use { keyHashLog ->
      val filter = setOf(1).toFilter(FilterScopeType.PROJECT_AND_LIBRARIES)
      keyHashLog.addKeyHashToVirtualFileMapping("initial", 1)
      keyHashLog.getSuitableKeyHashes(filter, project)

      val appendedKeys = (0 until 500).map { "appended-$it" }
      appendedKeys.forEach { keyHashLog.addKeyHashToVirtualFileMapping(it, 1) }
      val expectedHashes = (appendedKeys + "initial").toSet().toHashes()

      val executor = Executors.newFixedThreadPool(8)
      try {
        val start = CountDownLatch(1)
        val results = List(8) {
          executor.submit<Boolean> {
            start.await()
            val predicate = keyHashLog.getSuitableKeyHashes(filter, project)
            expectedHashes.all(predicate::test) && !predicate.test("absent".hashCode())
          }
        }
        start.countDown()

        results.forEach { future ->
          assertTrue(future.get(30, TimeUnit.SECONDS), "Each query must use one cache state")
        }
      }
      finally {
        executor.shutdownNow()
        assertTrue(executor.awaitTermination(30, TimeUnit.SECONDS), "The cache test executor must stop")
      }

      keyHashLog.getCachedProjectKeyHashesReference().clear()
      val restoredPredicate = keyHashLog.getSuitableKeyHashes(filter, project)
      assertTrue(expectedHashes.all(restoredPredicate::test), "The checkpoint must contain all expected hashes")
      assertFalse(restoredPredicate.test("absent".hashCode()), "The checkpoint must reject an absent hash")
    }
  }

  @Test
  fun testVfsAwareStoragePropagatesStorageLockContextToKeyHashMapping() {
    val dir = Files.createTempDirectory(temporaryDirectory, "")
    val storageLockContext = StorageLockContext(false)
    val enumeratorStringDescriptor = EnumeratorStringDescriptor.INSTANCE

    VfsAwareMapIndexStorage(
      dir.resolve("index"),
      enumeratorStringDescriptor,
      enumeratorStringDescriptor,
      16,
      false,
      true,
      storageLockContext,
    ).use { storage ->
      val keyHashLog = storage.getFieldValue<KeyHashLog<String>>("myKeyHashToVirtualFileMapping")
      when (val keyHashLogStorage = keyHashLog.getFieldValue<KeyHashLogStorage>("myStorage")) {
        is FileChannelKeyHashLogStorage -> {
          val channelsAccessor = keyHashLogStorage.getFieldValue<ChannelsAccessor>("channelsAccessor")
          assertSame(storageLockContext.getChannelsAccessor(false), channelsAccessor)
        }
        is FileKeyHashLogStorage -> {
          val mapping = keyHashLogStorage.getFieldValue<AppendableStorageBackedByResizableMappedFile<IntArray>>("mapping")
          val mappedFile = mapping.getFieldValue<ResizeableMappedFile>("storage")
          assertSame(storageLockContext, mappedFile.storageLockContext)
        }
        else -> fail("Unexpected key hash log storage: ${keyHashLogStorage.javaClass.name}")
      }
    }
  }

  @Test
  fun testPackedAndPerKeyCollectionsAgree() {
    val dir = Files.createTempDirectory(temporaryDirectory, "")
    openFileKeyHashLog(dir.resolve("keyHashLog")).use {
      it.addKeyHashToVirtualFileMapping("qwe", 1)
      it.addKeyHashToVirtualFileMapping("qwe", 1)
      it.addKeyHashToVirtualFileMapping("qwe", 2)
      it.removeKeyHashToVirtualFileMapping("qwe", 1)
      //"Aa" and "BB" have the same hash: the hash must stay while one file still has it
      it.addKeyHashToVirtualFileMapping("Aa", 3)
      it.addKeyHashToVirtualFileMapping("BB", 4)
      it.removeKeyHashToVirtualFileMapping("Aa", 3)
      it.addKeyHashToVirtualFileMapping("zxc", 5)
      it.removeKeyHashToVirtualFileMapping("zxc", 5)
      it.removeKeyHashToVirtualFileMapping("asd", 6)
      it.addKeyHashToVirtualFileMapping("filtered", 7)

      val allFiles = setOf(1, 2, 3, 4, 5, 6).toFilter()
      val expectedForAllFiles = setOf("qwe", "BB").toHashes()
      assertEquals(expectedForAllFiles,
                            it.getSuitableKeyHashes(allFiles, true), "The packed collection must keep the hashes of the files that still have them")
      assertEquals(expectedForAllFiles,
                            it.getSuitableKeyHashes(allFiles, false), "The per-key collection must keep the hashes of the files that still have them")

      //The file 4 is outside the filter, so the shared hash of "Aa" and "BB" must go
      val someFiles = setOf(1, 2, 3).toFilter()
      val expectedForSomeFiles = setOf("qwe").toHashes()
      assertEquals(expectedForSomeFiles,
                            it.getSuitableKeyHashes(someFiles, true), "The packed collection must skip the files outside the filter")
      assertEquals(expectedForSomeFiles,
                            it.getSuitableKeyHashes(someFiles, false), "The per-key collection must skip the files outside the filter")
    }
  }

  @Test
  fun testBothCollectionsReturnOwnedMutableSet() {
    val dir = Files.createTempDirectory(temporaryDirectory, "")
    openFileKeyHashLog(dir.resolve("keyHashLog")).use {
      it.addKeyHashToVirtualFileMapping("qwe", 1)
      val filter = setOf(1).toFilter()

      for (packedCollection in listOf(true, false)) {
        //The cached project state updates the set with `addAll` on a tail replay, so `add` must work
        val keyHashes = it.getSuitableKeyHashes(filter, packedCollection)
        assertTrue(keyHashes.add("added".hashCode()),
                            "The set must accept a new hash (packedCollection = $packedCollection)")

        //A key view of an internal map would share the change with the next scan, or reject it
        assertEquals(setOf("qwe").toHashes(),
                              it.getSuitableKeyHashes(filter, packedCollection), "The next scan must not see the change of a previous result (packedCollection = $packedCollection)")
      }
    }
  }

  private val project = ProjectManager.getInstance().defaultProject

  private fun openFileKeyHashLog(baseStorageFile: Path): KeyHashLog<String> {
    return KeyHashLog(
      EnumeratorStringDescriptor.INSTANCE,
      FileKeyHashLogStorage(baseStorageFile, null),
      FileKeyHashLogCheckpointStore(baseStorageFile),
    )
  }

  private fun assumeProjectAndLibrariesCacheEnabled() {
    assumeTrue(
      KeyHashLog.ENABLE_CACHED_HASH_IDS,
      "The project and libraries cache is disabled",
    )
  }

  private class TestProjectRootModificationTracker : ProjectRootModificationTracker() {
    private var modificationCount = 0L

    override fun getModificationCount(): Long = modificationCount

    fun incModificationCount() {
      modificationCount++
    }
  }

  private fun Set<Int>.toFilter(type: FilterScopeType = FilterScopeType.PROJECT): IdFilter = object : IdFilter() {
    override fun containsFileId(id: Int): Boolean {
      return contains(id)
    }

    override fun getFilteringScopeType(): FilterScopeType {
      return type
    }
  }

  private fun Set<String>.toHashes(): Set<Int> {
    return map { it.hashCode() }.toSet()
  }

  private fun assertAcceptsExactly(
    expectedKeys: Set<String>,
    checkedKeys: Set<String>,
    predicate: IntPredicate,
    message: String = "The predicate result must match the expected result",
  ) {
    checkedKeys.forEach { key ->
      assertEquals(key in expectedKeys, predicate.test(key.hashCode()), "$message: $key")
    }
  }

  private fun KeyHashLog<*>.getCachedProjectKeyHashes(): Any {
    return requireNotNull(getCachedProjectKeyHashesReference().get()) { "The project key hashes cache must be available" }
  }

  private fun KeyHashLog<*>.getFileMapping(): AppendableStorageBackedByResizableMappedFile<IntArray> {
    return getFieldValue<FileKeyHashLogStorage>("myStorage").getFieldValue("mapping")
  }

  private fun KeyHashLog<*>.getCachedProjectKeyHashesReference(): SoftReference<*> {
    val cache = getFieldValue<Any>("myPerProjectKeyHashes")
    return cache.getFieldValue("stateRef")
  }

  @Suppress("UNCHECKED_CAST")
  private fun <T> Any.getFieldValue(fieldName: String): T {
    var currentClass: Class<*>? = javaClass
    while (currentClass != null) {
      try {
        return currentClass.getDeclaredField(fieldName).also { it.isAccessible = true }.get(this) as T
      }
      catch (_: NoSuchFieldException) {
        currentClass = currentClass.superclass
      }
    }
    throw NoSuchFieldException(fieldName)
  }
}
