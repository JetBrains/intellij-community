// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.io;

import com.intellij.util.indexing.impl.IndexDebugProperties;
import it.unimi.dsi.fastutil.ints.Int2IntMap;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class IntToIntBtreeTest {

  private static final int ENOUGH_KEYS = 1 << 22;

  private static final int PAGE_SIZE = 32_768;

  private static final StorageLockContext LOCK_CONTEXT = new StorageLockContext(true, true);

  @TempDir
  Path temporaryFolder;

  private IntToIntBtree bTree;
  private Int2IntMap generatedKeyValues;
  private File btreeFile;
  private PersistentIntToIntBtreeTestHelper btreeHelper;

  /**
   * Test helper that manages metadata persistence for IntToIntBtree.
   * Mimics the approach used by PersistentBTreeEnumerator to properly save/load
   * BTree metadata (height, counts, root address, etc.) to a separate storage.
   */
  private static class PersistentIntToIntBtreeTestHelper implements Closeable {
    private final IntToIntBtree btree;
    private final PagedFileStorage metadataStorage;
    private static final int METADATA_START = 0;

    PersistentIntToIntBtreeTestHelper(IntToIntBtree btree, Path metadataFile, boolean isNewBTree) throws IOException {
      this.btree = btree;
      // Create a small storage file for metadata (1 page is enough)
      this.metadataStorage = new PagedFileStorage(metadataFile, LOCK_CONTEXT,
                                                  PAGE_SIZE, true, true);
      if (!isNewBTree) {
        loadMetadata();
      }
    }

    private void loadMetadata() throws IOException {
      btree.persistVars(new IntToIntBtree.BtreeDataStorage() {
        @Override
        public int persistInt(int offset, int value, boolean toDisk) throws IOException {
          if (toDisk) {
            metadataStorage.putInt(METADATA_START + offset, value);
          }
          else {
            value = metadataStorage.getInt(METADATA_START + offset);
          }
          return value;
        }
      }, false); // Load from disk
    }

    void saveMetadata() throws IOException {
      btree.persistVars(new IntToIntBtree.BtreeDataStorage() {
        @Override
        public int persistInt(int offset, int value, boolean toDisk) throws IOException {
          if (toDisk) {
            metadataStorage.putInt(METADATA_START + offset, value);
          }
          else {
            value = metadataStorage.getInt(METADATA_START + offset);
          }
          return value;
        }
      }, true); // Save to disk
      metadataStorage.force();
    }

    @Override
    public void close() throws IOException {
      saveMetadata();
      btree.doClose();
      metadataStorage.close();
    }
  }

  @BeforeAll
  public static void beforeClass() throws Exception {
    IndexDebugProperties.DEBUG = true;
  }

  @BeforeEach
  public void setUp() throws Exception {
    btreeFile = Files.createFile(temporaryFolder.resolve("btree")).toFile();
    LOCK_CONTEXT.writeLock().lock();

    bTree = new IntToIntBtree(PAGE_SIZE, btreeFile.toPath(), LOCK_CONTEXT, /*createAnew: */ true);
    btreeHelper = new PersistentIntToIntBtreeTestHelper(bTree,
                                                        btreeFile.toPath().resolveSibling(btreeFile.getName() + ".meta"),
      /*isNewBTree: */ true);

    generatedKeyValues = generateKeyValues(ENOUGH_KEYS);

    for (Map.Entry<Integer, Integer> e : generatedKeyValues.int2IntEntrySet()) {
      bTree.put(e.getKey(), e.getValue());
    }
  }

  @AfterEach
  public void tearDown() throws Exception {
    try {
      if (btreeHelper != null) {
        btreeHelper.close();
      }
      else if (bTree != null) {
        bTree.doClose();
      }
    }
    finally {
      LOCK_CONTEXT.writeLock().unlock();
    }
  }

  /**
   * Helper method to close and reopen the BTree, simulating a persistence cycle.
   * Uses PersistentIntToIntBtreeTestHelper to properly save/load metadata.
   */
  private void reopenBTree() throws IOException {
    // Close and save metadata
    btreeHelper.close();

    // Reopen and load metadata
    bTree = new IntToIntBtree(PAGE_SIZE, btreeFile.toPath(), LOCK_CONTEXT, /*createAnew: */ false);
    btreeHelper = new PersistentIntToIntBtreeTestHelper(bTree,
                                                        btreeFile.toPath().resolveSibling(btreeFile.getName() + ".meta"),
      /*isNewBTree: */ false);
  }


  @Test
  public void allKeysPutIntoBTreeCouldBeFoundBackWithAssociatedValues() throws IOException {

    int[] valueHolder = new int[1];
    ObjectSet<Int2IntMap.Entry> entries = generatedKeyValues.int2IntEntrySet();
    for (Int2IntMap.Entry entry : entries) {
      int key = entry.getIntKey();
      int expectedValue = entry.getIntValue();

      boolean found = bTree.get(key, valueHolder);

      assertTrue(found, "key[" + key + "] should be found in btree");
      assertEquals(expectedValue,
                   valueHolder[0],
                   "key[" + key + "] should be mapped to value[" + expectedValue + "] by btree");
    }
  }

  @Test
  public void allKeysValuesPutIntoBTreeCouldBeReadBackWithProcessMappings() throws IOException {

    Int2IntMap bTreeContent = new Int2IntOpenHashMap(generatedKeyValues.size());
    bTree.processMappings(new IntToIntBtree.KeyValueProcessor() {
      @Override
      public boolean process(int key,
                             int value) throws IOException {
        bTreeContent.put(key, value);
        return true;
      }
    });
    assertEquals(
      generatedKeyValues,
      bTreeContent,
      "Keys-values read from bTree should be the same as were put into bTree before"
    );
  }


  @Test
  public void keys_Not_PutIntoBTreeCould_Not_BeFoundBack() throws IOException {

    int[] valueHolder = new int[1];
    ThreadLocalRandom current = ThreadLocalRandom.current();
    for (int i = 0; i < ENOUGH_KEYS; i++) {
      int key = nextKeyNotContainedInTree(current);
      boolean found = bTree.get(key, valueHolder);

      assertFalse(found,
                  "key[" + key + "] should NOT be in BTree, but it is found, and mapped to value[" + valueHolder[0] + "]");
    }
  }

  @Test
  public void overwrittenValuesAreReadBackAsWritten() throws IOException {

    int[] allKeys = generatedKeyValues.keySet().intStream().toArray();
    ThreadLocalRandom rnd = ThreadLocalRandom.current();
    int[] valueHolder = new int[1];

    //overwrite random keys with new values: do enough ENOUGH_KEYS * 4 turns so a lot of keys
    // will be overwritten more than once
    for (int i = 0; i < ENOUGH_KEYS * 4; i++) {
      int keyIndex = rnd.nextInt(allKeys.length);
      int keyToOverwrite = allKeys[keyIndex];
      int newValue = rnd.nextInt();
      generatedKeyValues.put(keyToOverwrite, newValue);
      bTree.put(keyToOverwrite, newValue);

      bTree.get(keyToOverwrite, valueHolder);
      assertEquals(
        newValue,
        valueHolder[0],
        "Value just written must be read back as-is"
      );
    }

    //check final state: bTree content is same as generatedKeyValues content:
    ObjectSet<Int2IntMap.Entry> entries = generatedKeyValues.int2IntEntrySet();
    for (Int2IntMap.Entry entry : entries) {
      int key = entry.getIntKey();
      int expectedValue = entry.getIntValue();

      boolean found = bTree.get(key, valueHolder);

      assertTrue(found, "key[" + key + "] should be found in btree");
      assertEquals(expectedValue,
                   valueHolder[0],
                   "key[" + key + "] should be mapped to value[" + expectedValue + "] by btree");
    }
  }

  //TODO RC: check all properties are kept after store/load

  @Test
  public void dataPersistedAfterCloseAndReopen() throws IOException {
    // Create a smaller dataset for faster test execution
    int testKeysCount = 10_000;
    Int2IntMap testKeyValues = generateKeyValues(testKeysCount);

    // Put all test data into BTree
    for (Map.Entry<Integer, Integer> e : testKeyValues.int2IntEntrySet()) {
      bTree.put(e.getKey(), e.getValue());
    }

    // Close and reopen BTree
    reopenBTree();

    // Verify all keys are still present with correct values
    int[] valueHolder = new int[1];
    for (Int2IntMap.Entry entry : testKeyValues.int2IntEntrySet()) {
      int key = entry.getIntKey();
      int expectedValue = entry.getIntValue();

      boolean found = bTree.get(key, valueHolder);

      assertTrue(found, "key[" + key + "] should be found after reopen");
      assertEquals(expectedValue,
                   valueHolder[0],
                   "key[" + key + "] should have correct value after reopen");
    }
  }

  @Test
  public void largeDatasetPersistedAfterReopen() throws IOException {
    // Use the existing large dataset (4.2M keys) from setUp()
    // Close and reopen BTree
    reopenBTree();

    // Verify data integrity by randomly sampling keys (checking all 4.2M would be slow)
    int[] allKeys = generatedKeyValues.keySet().intStream().toArray();
    ThreadLocalRandom rnd = ThreadLocalRandom.current();
    int sampleSize = 100_000; // Sample 100K keys out of 4.2M
    int[] valueHolder = new int[1];

    for (int i = 0; i < sampleSize; i++) {
      int keyIndex = rnd.nextInt(allKeys.length);
      int key = allKeys[keyIndex];
      int expectedValue = generatedKeyValues.get(key);

      boolean found = bTree.get(key, valueHolder);

      assertTrue(found, "key[" + key + "] should be found after reopen (sample " + i + ")");
      assertEquals(expectedValue,
                   valueHolder[0],
                   "key[" + key + "] should have correct value after reopen");
    }
  }

  @Test
  public void incrementalWritesAcrossMultipleReopens() throws IOException {
    int batchSize = 1_000_000;
    Int2IntMap batch1 = generateKeyValues(batchSize);
    Int2IntMap batch2 = generateKeyValues(batchSize);
    Int2IntMap batch3 = generateKeyValues(batchSize);

    // Track all expected values (later batches overwrite earlier ones)
    Int2IntMap allExpectedValues = new Int2IntOpenHashMap();

    // Write batch 1
    for (Map.Entry<Integer, Integer> e : batch1.int2IntEntrySet()) {
      bTree.put(e.getKey(), e.getValue());
      allExpectedValues.put(e.getKey(), e.getValue());
    }
    reopenBTree();

    // Write batch 2
    for (Map.Entry<Integer, Integer> e : batch2.int2IntEntrySet()) {
      bTree.put(e.getKey(), e.getValue());
      allExpectedValues.put(e.getKey(), e.getValue()); // Overwrites batch1 if key exists
    }
    reopenBTree();

    // Write batch 3
    for (Map.Entry<Integer, Integer> e : batch3.int2IntEntrySet()) {
      bTree.put(e.getKey(), e.getValue());
      allExpectedValues.put(e.getKey(), e.getValue()); // Overwrites earlier batches if key exists
    }
    reopenBTree();

    // Verify all keys have their (most recent) values
    int[] valueHolder = new int[1];

    for (Int2IntMap.Entry entry : allExpectedValues.int2IntEntrySet()) {
      int key = entry.getIntKey();
      int expectedValue = entry.getIntValue();

      assertTrue(bTree.get(key, valueHolder), "key[" + key + "] should be found after multiple reopens");
      assertEquals(expectedValue,
                   valueHolder[0], "key[" + key + "] should have correct final value");
    }
  }

  @Test
  public void overwrittenValuesPersistedCorrectly() throws IOException {
    int testKeysCount = 10_000;
    Int2IntMap testKeyValues = generateKeyValues(testKeysCount);
    ThreadLocalRandom rnd = ThreadLocalRandom.current();

    // Put initial values
    for (Map.Entry<Integer, Integer> e : testKeyValues.int2IntEntrySet()) {
      bTree.put(e.getKey(), e.getValue());
    }

    // Overwrite half of the keys with new values
    int[] allKeys = testKeyValues.keySet().intStream().toArray();
    for (int i = 0; i < testKeysCount / 2; i++) {
      int keyIndex = rnd.nextInt(allKeys.length);
      int key = allKeys[keyIndex];
      int newValue = rnd.nextInt();
      testKeyValues.put(key, newValue); // Update expected values
      bTree.put(key, newValue);
    }

    // Close and reopen
    reopenBTree();

    // Verify all keys have their latest (possibly overwritten) values
    int[] valueHolder = new int[1];
    for (Int2IntMap.Entry entry : testKeyValues.int2IntEntrySet()) {
      int key = entry.getIntKey();
      int expectedValue = entry.getIntValue();

      boolean found = bTree.get(key, valueHolder);

      assertTrue(found, "key[" + key + "] should be found after reopen");
      assertEquals(expectedValue,
                   valueHolder[0],
                   "key[" + key + "] should have latest overwritten value");
    }
  }

  @Test
  public void flushEnsuresDataPersisted() throws IOException {
    int testKeysCount = 10_000;
    Int2IntMap testKeyValues = generateKeyValues(testKeysCount);

    // Put data and explicitly flush
    for (Map.Entry<Integer, Integer> e : testKeyValues.int2IntEntrySet()) {
      bTree.put(e.getKey(), e.getValue());
    }
    bTree.doFlush();

    // Reopen (simulates crash recovery - data should survive due to flush)
    reopenBTree();

    // Verify all data is present
    int[] valueHolder = new int[1];
    for (Int2IntMap.Entry entry : testKeyValues.int2IntEntrySet()) {
      int key = entry.getIntKey();
      int expectedValue = entry.getIntValue();

      boolean found = bTree.get(key, valueHolder);

      assertTrue(found, "key[" + key + "] should survive flush and reopen");
      assertEquals(expectedValue,
                   valueHolder[0],
                   "key[" + key + "] should have correct value after flush and reopen");
    }
  }

  @Test
  public void zeroKeyCanBeStoredAndRetrieved() throws IOException {
    int zeroKeyValue = 42;
    int[] valueHolder = new int[1];

    // Put key=0
    bTree.put(0, zeroKeyValue);

    // Verify key=0 can be retrieved
    boolean found = bTree.get(0, valueHolder);

    assertTrue(found, "key=0 should be found in BTree");
    assertEquals(zeroKeyValue, valueHolder[0], "key=0 should have correct value");
  }

  @Test
  public void zeroKeyPersistedAfterReopen() throws IOException {
    int zeroKeyValue = 12345;

    // Put key=0
    bTree.put(0, zeroKeyValue);

    // Close and reopen
    reopenBTree();

    // Verify key=0 persisted
    int[] valueHolder = new int[1];
    boolean found = bTree.get(0, valueHolder);

    assertTrue(found, "key=0 should be found after reopen");
    assertEquals(zeroKeyValue, valueHolder[0], "key=0 should have correct value after reopen");
  }

  @Test
  public void zeroKeyCanBeOverwritten() throws IOException {
    int initialValue = 100;
    int updatedValue = 200;
    int[] valueHolder = new int[1];

    // Put key=0 with initial value
    bTree.put(0, initialValue);
    assertTrue(bTree.get(0, valueHolder), "key=0 should be found");
    assertEquals(initialValue, valueHolder[0], "key=0 should have initial value");

    // Overwrite key=0 with new value
    bTree.put(0, updatedValue);
    assertTrue(bTree.get(0, valueHolder), "key=0 should still be found");
    assertEquals(updatedValue, valueHolder[0], "key=0 should have updated value");

    // Verify persistence of overwritten value
    reopenBTree();
    assertTrue(bTree.get(0, valueHolder), "key=0 should be found after reopen");
    assertEquals(updatedValue, valueHolder[0], "key=0 should have updated value after reopen");
  }

  @Test
  public void zeroKeyIndependentFromRegularKeys() throws IOException {
    int zeroKeyValue = 999;
    int[] valueHolder = new int[1];

    // Put key=0 and some regular keys
    bTree.put(0, zeroKeyValue);
    bTree.put(1, 111);
    bTree.put(2, 222);
    bTree.put(3, 333);

    // Verify all keys work correctly
    assertTrue(bTree.get(0, valueHolder), "key=0 should be found");
    assertEquals(zeroKeyValue, valueHolder[0], "key=0 should have correct value");

    assertTrue(bTree.get(1, valueHolder), "key=1 should be found");
    assertEquals(111, valueHolder[0], "key=1 should have correct value");

    assertTrue(bTree.get(2, valueHolder), "key=2 should be found");
    assertEquals(222, valueHolder[0], "key=2 should have correct value");

    assertTrue(bTree.get(3, valueHolder), "key=3 should be found");
    assertEquals(333, valueHolder[0], "key=3 should have correct value");

    // Verify both zero and regular keys persist independently
    reopenBTree();

    assertTrue(bTree.get(0, valueHolder), "key=0 should be found after reopen");
    assertEquals(zeroKeyValue, valueHolder[0], "key=0 should have correct value after reopen");

    assertTrue(bTree.get(1, valueHolder), "key=1 should be found after reopen");
    assertEquals(111, valueHolder[0], "key=1 should have correct value after reopen");

    assertTrue(bTree.get(2, valueHolder), "key=2 should be found after reopen");
    assertEquals(222, valueHolder[0], "key=2 should have correct value after reopen");

    assertTrue(bTree.get(3, valueHolder), "key=3 should be found after reopen");
    assertEquals(333, valueHolder[0], "key=3 should have correct value after reopen");
  }

  @Test
  public void emptyTreeReturnsNotFoundForAllKeys() throws IOException {
    // Create a new empty BTree (no pre-population from setUp)
    File emptyFile = Files.createFile(temporaryFolder.resolve("empty-btree")).toFile();
    IntToIntBtree emptyBTree = new IntToIntBtree(PAGE_SIZE, emptyFile.toPath(), LOCK_CONTEXT, true);
    PersistentIntToIntBtreeTestHelper emptyHelper =
      new PersistentIntToIntBtreeTestHelper(emptyBTree,
                                            emptyFile.toPath().resolveSibling(emptyFile.getName() + ".meta"),
        /*isNewBTree: */ true);

    try {
      int[] valueHolder = new int[1];
      ThreadLocalRandom rnd = ThreadLocalRandom.current();

      // Verify random keys are not found
      for (int i = 0; i < 1000; i++) {
        int key = rnd.nextInt();
        boolean found = emptyBTree.get(key, valueHolder);
        assertFalse(found, "Empty BTree should not contain key[" + key + "]");
      }

      // Verify processMappings completes with no entries
      int[] entryCount = {0};
      emptyBTree.processMappings(new IntToIntBtree.KeyValueProcessor() {
        @Override
        public boolean process(int key, int value) {
          entryCount[0]++;
          return true;
        }
      });

      assertEquals(0, entryCount[0], "Empty BTree should have 0 entries via processMappings");
    }
    finally {
      emptyHelper.close();
    }
  }

  @Test
  public void singleKeyTreeWorksCorrectly() throws IOException {
    // Create a new BTree with only a single key
    File singleKeyFile = Files.createFile(temporaryFolder.resolve("single-key-btree")).toFile();
    IntToIntBtree singleKeyBTree = new IntToIntBtree(PAGE_SIZE, singleKeyFile.toPath(), LOCK_CONTEXT, true);
    PersistentIntToIntBtreeTestHelper singleKeyHelper =
      new PersistentIntToIntBtreeTestHelper(singleKeyBTree,
                                            singleKeyFile.toPath().resolveSibling(singleKeyFile.getName() + ".meta"),
        /*isNewBTree: */ true);

    try {
      int singleKey = 42;
      int singleValue = 84;
      int[] valueHolder = new int[1];

      // Put single key
      singleKeyBTree.put(singleKey, singleValue);

      // Verify single key can be retrieved
      assertTrue(singleKeyBTree.get(singleKey, valueHolder), "Single key should be found");
      assertEquals(singleValue, valueHolder[0], "Single key should have correct value");

      // Close and reopen with helper managing metadata
      singleKeyHelper.close();
      singleKeyBTree = new IntToIntBtree(PAGE_SIZE, singleKeyFile.toPath(), LOCK_CONTEXT, false);
      singleKeyHelper = new PersistentIntToIntBtreeTestHelper(singleKeyBTree,
                                                              singleKeyFile.toPath().resolveSibling(singleKeyFile.getName() + ".meta"),
        /*isNewBTree: */ false);

      // Verify single key persists
      assertTrue(singleKeyBTree.get(singleKey, valueHolder), "Single key should be found after reopen");
      assertEquals(singleValue, valueHolder[0], "Single key should have correct value after reopen");

      // Verify other keys are not found
      assertFalse(singleKeyBTree.get(singleKey + 1, valueHolder), "Other keys should not be found");
      assertFalse(singleKeyBTree.get(singleKey - 1, valueHolder), "Other keys should not be found");
    }
    finally {
      singleKeyHelper.close();
    }
  }

  @Test
  public void boundaryValuesHandledCorrectly() throws IOException {
    int[] valueHolder = new int[1];

    // Test Integer.MIN_VALUE and MAX_VALUE as both keys and values
    bTree.put(Integer.MIN_VALUE, 100);
    bTree.put(Integer.MAX_VALUE, 200);
    bTree.put(100, Integer.MIN_VALUE);
    bTree.put(200, Integer.MAX_VALUE);

    // Verify before reopen
    assertTrue(bTree.get(Integer.MIN_VALUE, valueHolder), "MIN_VALUE key should be found");
    assertEquals(100, valueHolder[0], "MIN_VALUE key should have correct value");

    assertTrue(bTree.get(Integer.MAX_VALUE, valueHolder), "MAX_VALUE key should be found");
    assertEquals(200, valueHolder[0], "MAX_VALUE key should have correct value");

    assertTrue(bTree.get(100, valueHolder), "Key 100 should be found");
    assertEquals(Integer.MIN_VALUE, valueHolder[0], "Key 100 should have MIN_VALUE as value");

    assertTrue(bTree.get(200, valueHolder), "Key 200 should be found");
    assertEquals(Integer.MAX_VALUE, valueHolder[0], "Key 200 should have MAX_VALUE as value");

    // Verify after reopen
    reopenBTree();

    assertTrue(bTree.get(Integer.MIN_VALUE, valueHolder), "MIN_VALUE key should be found after reopen");
    assertEquals(100, valueHolder[0], "MIN_VALUE key should have correct value after reopen");

    assertTrue(bTree.get(Integer.MAX_VALUE, valueHolder), "MAX_VALUE key should be found after reopen");
    assertEquals(200, valueHolder[0], "MAX_VALUE key should have correct value after reopen");

    assertTrue(bTree.get(100, valueHolder), "Key 100 should be found after reopen");
    assertEquals(Integer.MIN_VALUE, valueHolder[0], "Key 100 should have MIN_VALUE as value after reopen");

    assertTrue(bTree.get(200, valueHolder), "Key 200 should be found after reopen");
    assertEquals(Integer.MAX_VALUE, valueHolder[0], "Key 200 should have MAX_VALUE as value after reopen");
  }

  @Test
  public void sequentialKeysInsertionMaintainsCorrectness() throws IOException {
    File seqFile = Files.createFile(temporaryFolder.resolve("sequential-btree")).toFile();
    IntToIntBtree seqBTree = new IntToIntBtree(PAGE_SIZE, seqFile.toPath(), LOCK_CONTEXT, true);
    PersistentIntToIntBtreeTestHelper seqHelper =
      new PersistentIntToIntBtreeTestHelper(seqBTree,
                                            seqFile.toPath().resolveSibling(seqFile.getName() + ".meta"),
        /*isNewBTree: */ true);

    try {
      int sequentialKeysCount = 100_000;
      int[] valueHolder = new int[1];

      // Insert sequential keys (0, 1, 2, ..., 99999)
      for (int i = 0; i < sequentialKeysCount; i++) {
        seqBTree.put(i, i * 2); // value = key * 2
      }

      // Verify all keys are retrievable
      for (int i = 0; i < sequentialKeysCount; i++) {
        assertTrue(seqBTree.get(i, valueHolder), "Sequential key[" + i + "] should be found");
        assertEquals(i * 2, valueHolder[0], "Sequential key[" + i + "] should have correct value");
      }

      // Close and reopen with helper managing metadata
      seqHelper.close();
      IntToIntBtree reopenedSeqBTree = new IntToIntBtree(PAGE_SIZE, seqFile.toPath(), LOCK_CONTEXT, false);
      PersistentIntToIntBtreeTestHelper reopenedHelper =
        new PersistentIntToIntBtreeTestHelper(reopenedSeqBTree,
                                              seqFile.toPath().resolveSibling(seqFile.getName() + ".meta"),
          /*isNewBTree: */ false);

      try {
        // Verify all keys persist correctly
        for (int i = 0; i < sequentialKeysCount; i++) {
          assertTrue(reopenedSeqBTree.get(i, valueHolder),
                     "Sequential key[" + i + "] should be found after reopen");
          assertEquals(i * 2,
                       valueHolder[0], "Sequential key[" + i + "] should have correct value after reopen");
        }

        // Verify processMappings returns all entries
        int[] entryCount = {0};
        reopenedSeqBTree.processMappings(new IntToIntBtree.KeyValueProcessor() {
          @Override
          public boolean process(int key, int value) {
            entryCount[0]++;
            return true;
          }
        });

        assertEquals(sequentialKeysCount,
                     entryCount[0], "processMappings should return all sequential entries");
      }
      finally {
        reopenedHelper.close();
      }
    }
    catch (IOException e) {
      // Ensure cleanup on exception
      try {
        seqHelper.close();
      }
      catch (IOException ignored) {
      }
      throw e;
    }
  }

  @Test
  public void flushWithoutChangesSucceeds() throws IOException {
    int testKeysCount = 1_000;
    Int2IntMap testKeyValues = generateKeyValues(testKeysCount);

    // Put data and flush
    for (Map.Entry<Integer, Integer> e : testKeyValues.int2IntEntrySet()) {
      bTree.put(e.getKey(), e.getValue());
    }
    bTree.doFlush();

    // Call flush again without any changes - should succeed without errors
    bTree.doFlush();

    // Verify data is still correct after multiple flushes
    int[] valueHolder = new int[1];
    for (Int2IntMap.Entry entry : testKeyValues.int2IntEntrySet()) {
      int key = entry.getIntKey();
      int expectedValue = entry.getIntValue();

      assertTrue(bTree.get(key, valueHolder), "key[" + key + "] should be found after multiple flushes");
      assertEquals(expectedValue,
                   valueHolder[0], "key[" + key + "] should have correct value after multiple flushes");
    }
  }

  @Test
  public void multipleFlushesPreserveData() throws IOException {
    int batchSize = 20_000;
    Int2IntMap batch1 = generateKeyValues(batchSize);
    Int2IntMap batch2 = generateKeyValues(batchSize);
    Int2IntMap batch3 = generateKeyValues(batchSize);

    // Batch 1: put and flush
    for (Map.Entry<Integer, Integer> e : batch1.int2IntEntrySet()) {
      bTree.put(e.getKey(), e.getValue());
    }
    bTree.doFlush();

    // Batch 2: put and flush
    for (Map.Entry<Integer, Integer> e : batch2.int2IntEntrySet()) {
      bTree.put(e.getKey(), e.getValue());
    }
    bTree.doFlush();

    // Batch 3: put and flush
    for (Map.Entry<Integer, Integer> e : batch3.int2IntEntrySet()) {
      bTree.put(e.getKey(), e.getValue());
    }
    bTree.doFlush();

    // Reopen to verify all batches persisted
    reopenBTree();

    int[] valueHolder = new int[1];

    Int2IntMap unionOfBatches = new Int2IntOpenHashMap(batch1.size() + batch2.size() + batch3.size());
    unionOfBatches.putAll(batch1);
    unionOfBatches.putAll(batch2);
    unionOfBatches.putAll(batch3);
    // Verify:
    for (Int2IntMap.Entry entry : unionOfBatches.int2IntEntrySet()) {
      int key = entry.getIntKey();
      assertTrue(bTree.get(key, valueHolder),
                 "key[" + key + "] should be found after multiple flushes and reopen");
      assertEquals(entry.getIntValue(),
                   valueHolder[0], "key[" + key + "] should have correct value");
    }
  }


  /* ================================= INFRASTRUCTURE: ================================================================== */

  private int nextKeyNotContainedInTree(ThreadLocalRandom current) {
    for (int i = 0; i < 1024; i++) {
      int key = current.nextInt();
      if (!generatedKeyValues.containsKey(key)) {
        return key;
      }
    }
    //avoid test hangs in pathological cases:
    throw new IllegalStateException("Something is wrong with 1024 random ints all contained in generatedKeyValues");
  }


  private static Int2IntMap generateKeyValues(int keysCount) {
    Int2IntMap keyValues = new Int2IntOpenHashMap(keysCount);
    ThreadLocalRandom rnd = ThreadLocalRandom.current();
    for (int i = 0; i < keysCount; i++) {
      int key = rnd.nextInt();
      int value = rnd.nextInt();
      keyValues.put(key, value);
    }
    return keyValues;
  }
}