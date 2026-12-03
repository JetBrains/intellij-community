// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.util.io.storages.intmultimaps;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.ThreadLocalRandom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

public class Int2IntMultimapTest {

  public static final int ENOUGH_ENTRIES = 100_000;


  private Int2IntMultimap multimap;

  @BeforeEach
  public void setUp() throws Exception {
    multimap = new Int2IntMultimap();
  }

  @AfterEach
  public void tearDown() throws Exception {
    assertInvariant_ValuesForEachKeysAreUnique(multimap);
  }

  @Test
  public void emptyMultimapHasSizeZero() {
    assertEquals(
      multimap.size(),
      0
    );
  }

  @Test
  public void manyKeyValuesInserted_AreAllExistInTheMap() {
    final long[] packedKeysValues = generateKeyValues(ENOUGH_ENTRIES);

    final Int2IntMultimap multimap = new Int2IntMultimap();
    for (final long packedKeyValue : packedKeysValues) {
      final int key = key(packedKeyValue);
      final int value = value(packedKeyValue);

      multimap.put(key, value);

      assertTrue(
        multimap.has(key, value),
        "Multimap must have (key,value) just added"
      );
    }

    assertEquals(
      multimap.size(),
      new LongOpenHashSet(packedKeysValues).size(),
      "Multimap size must be == number of unique (key,value) pairs"
    );
  }

  @Test
  public void manyKeyValuesInserted_AndRemoved_NoneExistInTheMap() {
    final long[] packedKeysValues = generateKeyValues(ENOUGH_ENTRIES);

    final Int2IntMultimap multimap = new Int2IntMultimap();
    for (final long packedKeyValue : packedKeysValues) {
      final int key = key(packedKeyValue);
      final int value = value(packedKeyValue);

      multimap.put(key, value);

      assertTrue(
        multimap.has(key, value),
        "Multimap must have (key,value) just added"
      );
    }

    for (final long packedKeyValue : packedKeysValues) {
      final int key = key(packedKeyValue);
      final int value = value(packedKeyValue);

      multimap.remove(key, value);

      assertFalse(
        multimap.has(key, value),
        "Multimap must NOT have (key, value) just removed"
      );
    }

    assertEquals(
      multimap.size(),
      0,
      "Multimap size must be 0 after all entries are removed"
    );
  }

  @Test
  public void afterManyKeyValues_InsertedAndRemovedRandomly_MultimapContentIsSameAsEtalon() {
    final long[] packedKeysValues = generateKeyValues(ENOUGH_ENTRIES);

    final Int2IntMultimap multimap = new Int2IntMultimap();
    //Use Map[int -> Set[int]] as 'etalon' multimap implementation to compare against:
    final Int2ObjectMap<IntSet> etalon = new Int2ObjectOpenHashMap<>();

    for (final long packedKeyValue : packedKeysValues) {
      final int key = key(packedKeyValue);
      final int value = value(packedKeyValue);

      multimap.put(key, value);
      etalon.computeIfAbsent(key, _k -> new IntOpenHashSet()).add(value);
    }

    final ThreadLocalRandom rnd = ThreadLocalRandom.current();
    for (int i = 0; i < ENOUGH_ENTRIES; i++) {
      final int randomIndex = rnd.nextInt(packedKeysValues.length);
      final long packedKeyValue = packedKeysValues[randomIndex];
      final int key = key(packedKeyValue);
      final int value = value(packedKeyValue);

      if (rnd.nextBoolean()) {
        multimap.put(key, value);
        etalon.computeIfAbsent(key, _k -> new IntOpenHashSet()).add(value);
      }
      else {
        multimap.remove(key, value);
        etalon.computeIfAbsent(key, _k -> new IntOpenHashSet()).remove(value);
      }
    }

    //now check content against etalon:
    for (final Int2ObjectMap.Entry<IntSet> e : etalon.int2ObjectEntrySet()) {
      final int key = e.getIntKey();
      final IntSet etalonValues = e.getValue();
      final IntOpenHashSet multimapValues = getValues(multimap, key);

      assertEquals(
        etalonValues,
        multimapValues,
        "key[" + key + "] values must be the same "
      );
    }

    assertEquals(
      multimap.size(),
      etalon.values().stream().mapToInt(values -> values.size()).sum(),
      "Multimap size must be == number of unique (key,value) pairs"
    );
  }


  /* ======================== infrastructure: ================================================================ */

  private static void assertInvariant_ValuesForEachKeysAreUnique(final Int2IntMultimap multimap) {
    final IntOpenHashSet keys = new IntOpenHashSet();
    multimap.forEach((key, value) -> keys.add(key));
    for (final int key : keys) {
      final IntOpenHashSet values = new IntOpenHashSet();
      multimap.lookup(key, value -> {
        if (!values.add(value)) {
          fail("get(" + key + ") values are non-unique: value[" + value + "] was already reported " + values);
        }
        return true;
      });
    }
  }

  @NotNull
  private static IntOpenHashSet getValues(final Int2IntMultimap multimap,
                                          final int key) {
    final IntOpenHashSet values = new IntOpenHashSet();
    multimap.lookup(key, value -> {
      values.add(value);
      return true;
    });
    return values;
  }

  private static long pack(final int key,
                           final int value) {
    return Integer.toUnsignedLong(key) << Integer.SIZE | Integer.toUnsignedLong(value);
  }

  private static int key(final long packedKeyValue) {
    return (int)(packedKeyValue >> 32);
  }

  private static int value(final long packedKeyValue) {
    return (int)packedKeyValue;
  }

  private static long[] generateKeyValues(final int size) {
    return ThreadLocalRandom.current().longs()
      .filter(v -> key(v) != Int2IntMultimap.NO_VALUE
                   && value(v) != Int2IntMultimap.NO_VALUE)
      .limit(size)
      .toArray();
  }
}