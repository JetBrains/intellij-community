// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.containers;

import com.intellij.concurrency.ConcurrentCollectionFactory;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.testFramework.LeakHunter;
import com.intellij.util.ref.GCUtil;
import com.intellij.util.ref.GCWatcher;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.lang.ref.Reference;
import java.lang.ref.SoftReference;
import java.util.AbstractMap;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * tests various
 * {@link ContainerUtil}.create*,
 * {@link ContainerUtil}.new*,
 * {@link CollectionFactory}.create*,
 * {@link ConcurrentCollectionFactory}.create*
 * collections for being really weak/soft/concurrent
 */
public class ContainerUtilCollectionsTest {
  private static final long TIMEOUT = 5 * 60 * 1000;  // 5 minutes

  private static final HashingStrategy<String> IGNORE_CASE_WITH_CRAZY_HASH_STRATEGY = new HashingStrategy<>() {
    @Override
    public int hashCode(String object) {
      return Character.toLowerCase(object.charAt(object.length() - 1));
    }

    @Override
    public boolean equals(String o1, String o2) {
      return StringUtil.equalsIgnoreCase(o1, o2);
    }
  };

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testConcurrentWeakMapTossedEvenWithIdentityStrategy() {
    ConcurrentMap<Object, Object> map = CollectionFactory.createConcurrentWeakIdentityMap();
    checkKeyTossedEventually(map);
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testConcurrentSoftMapTossedEvenWithIdentityStrategy() {
    ConcurrentMap<Object, Object> map = CollectionFactory.createConcurrentSoftMap(10, 0.5f, 8, HashingStrategy.identity());
    checkKeyTossedEventually(map);
  }

  private void checkKeyTossedEventually(Map<Object, Object> map) {
    checkClearsEventuallyAfterGCPressure(map, () -> map.put(new Object(), new Object()));
    checkClearsEventuallyAfterGCPressure(map, () -> map.put(new Object(), this));
  }

  private void checkKeyTossedEventually(ObjectIntMap<Object> map) {
    checkClearsEventuallyAfterGCPressure(map, () -> map.put(new Object(), 0));
  }

  private void checkValueTossedEventually(IntObjectMap<Object> map) {
    checkClearsEventuallyAfterGCPressure(map, () -> map.put(0, new Object()));
  }

  private void checkValueTossedEventually(Map<Object, Object> map) {
    checkClearsEventuallyAfterGCPressure(map, () -> map.put(new Object(), new Object()));
    checkClearsEventuallyAfterGCPressure(map, () -> map.put(this, new Object()));
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testConcurrentWeakKeyWeakValueTossedEvenWithIdentityStrategy() {
    ConcurrentMap<Object, Object> map = CollectionFactory.createConcurrentWeakKeyWeakValueIdentityMap();
    checkKeyTossedEventually(map);
    checkValueTossedEventually(map);
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testConcurrentSoftKeySoftValueTossedEvenWithIdentityStrategy() {
    ConcurrentMap<Object, Object> map = CollectionFactory.createConcurrentSoftKeySoftValueIdentityMap(10, 0.5f, 8);
    checkKeyTossedEventually(map);
    checkValueTossedEventually(map);
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testConcurrentWeakKeySoftValueTossedEvenWithIdentityStrategy() {
    ConcurrentMap<Object, Object> map = CollectionFactory.createConcurrentWeakKeySoftValueIdentityMap(10, 0.5f, 8);
    checkKeyTossedEventually(map);
    checkValueTossedEventually(map);
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testWeakMapTossedEvenWithIdentityStrategy() {
    Map<Object, Object> map = CollectionFactory.createWeakIdentityMap(10, 0.5f);
    checkKeyTossedEventually(map);
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testSoftMapTossedEvenWithIdentityStrategy() {
    Map<Object, Object> map = CollectionFactory.createSoftMap(HashingStrategy.identity());
    checkKeyTossedEventually(map);
  }
  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testSoftMapSizeIsConstant() {
    Map<Object, Boolean> map = CollectionFactory.createSoftMap();
    checkSizeMethodIsConstantEvenThoughItMightReturnSlightlyBiggerValue(Collections.newSetFromMap(map));
  }
  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testSoftMapIdentitySizeIsConstant() {
    Map<Object, Boolean> map = CollectionFactory.createSoftMap(HashingStrategy.identity());
    checkSizeMethodIsConstantEvenThoughItMightReturnSlightlyBiggerValue(Collections.newSetFromMap(map));
  }
  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testWeakMapSizeIsConstant() {
    Map<Object, Boolean> map = CollectionFactory.createWeakMap();
    checkSizeMethodIsConstantEvenThoughItMightReturnSlightlyBiggerValue(Collections.newSetFromMap(map));
  }
  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testWeakMapIdentitySizeIsConstant() {
    Map<Object, Boolean> map = CollectionFactory.createWeakMap(100, 0.5f, HashingStrategy.identity());
    checkSizeMethodIsConstantEvenThoughItMightReturnSlightlyBiggerValue(Collections.newSetFromMap(map));
  }
  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testSoftMapTossedEvenWithCustomStrategy() {
    Map<Object, Object> map = CollectionFactory.createSoftMap(new HashingStrategy<>() {
      @Override
      public int hashCode(Object object) {
        return 0;
      }

      @Override
      public boolean equals(Object o1, Object o2) {
        return o1.equals(o2);
      }
    }, (_, _, _) -> {
    });
    checkKeyTossedEventually(map);
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testRemoveFromSoftEntrySet() {
    ConcurrentMap<Object, Object> map = CollectionFactory.createConcurrentSoftMap();
    map.put(this, this);
    Set<Map.Entry<Object, Object>> entries = map.entrySet();
    assertEquals(1, entries.size());
    Map.Entry<Object, Object> entry = entries.iterator().next();
    entries.remove(entry);

    assertTrue(map.isEmpty());
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testRemoveFromWeakEntrySet() {
    ConcurrentMap<Object, Object> map = ContainerUtil.createConcurrentWeakMap();
    map.put(this, this);
    Set<Map.Entry<Object, Object>> entries = map.entrySet();
    assertEquals(1, entries.size());
    Map.Entry<Object, Object> entry = entries.iterator().next();
    entries.remove(entry);

    assertTrue(map.isEmpty());
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testConcurrentWeakMapTossed() {
    ConcurrentMap<Object, Object> map = ContainerUtil.createConcurrentWeakMap();
    checkKeyTossedEventually(map);
  }
  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testConcurrentWeakMapWithStrategyTossed() {
    ConcurrentMap<Object, Object> map = CollectionFactory.createConcurrentWeakMap(HashingStrategy.identity());
    checkKeyTossedEventually(map);
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testConcurrentWeakMapDoesntRetainOldValueKeyAfterPutWithTheSameKeyButDifferentValue() {
    checkMapDoesntLeakOldValueAfterPutWithTheSameKeyButDifferentValue(ContainerUtil.createConcurrentWeakMap());
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testConcurrentSoftMapDoesntRetainOldValueKeyAfterPutWithTheSameKeyButDifferentValue() {
    checkMapDoesntLeakOldValueAfterPutWithTheSameKeyButDifferentValue(CollectionFactory.createConcurrentSoftMap());
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testConcurrentWKWVMapDoesntRetainOldValueKeyAfterPutWithTheSameKeyButDifferentValue() {
    checkMapDoesntLeakOldValueAfterPutWithTheSameKeyButDifferentValue(CollectionFactory.createConcurrentWeakKeyWeakValueMap());
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testConcurrentWKSVMapDoesntRetainOldValueKeyAfterPutWithTheSameKeyButDifferentValue() {
    checkMapDoesntLeakOldValueAfterPutWithTheSameKeyButDifferentValue(CollectionFactory.createConcurrentWeakKeySoftValueMap());
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testConcurrentSKSVMapDoesntRetainOldValueKeyAfterPutWithTheSameKeyButDifferentValue() {
    checkMapDoesntLeakOldValueAfterPutWithTheSameKeyButDifferentValue(CollectionFactory.createConcurrentSoftKeySoftValueMap(1, 1, 1));
  }

  @SuppressWarnings("OverwrittenKey")
  private void checkMapDoesntLeakOldValueAfterPutWithTheSameKeyButDifferentValue(Map<Object, Object> map) {
    Object key = new Object();
    class MyValue_ {}
    map.put(key, strong = new MyValue_());
    map.put(key, this);
    strong = null;
    LeakHunter.checkLeak(map, MyValue_.class);
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testConcurrentSoftMapTossed() {
    ConcurrentMap<Object, Object> map = CollectionFactory.createConcurrentSoftMap();
    checkKeyTossedEventually(map);
  }
  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testConcurrentSoftMapWithStrategyAndListenerTossed() {
    AtomicReference<Map<Object, Object>> map = new AtomicReference<>();
    map.set(CollectionFactory.createConcurrentSoftMap(HashingStrategy.identity(), (thisMap,_, _) ->
      assertSame(map.get(), thisMap)
    ));
    checkKeyTossedEventually(map.get());
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testConcurrentWeakValueMapTossed() {
    ConcurrentMap<Object, Object> map = CollectionFactory.createConcurrentWeakValueMap();
    checkValueTossedEventually(map);
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testConcurrentSoftValueMapTossed() {
    ConcurrentMap<Object, Object> map = ContainerUtil.createConcurrentSoftValueMap();
    checkValueTossedEventually(map);
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testValueTossedEvenInCaseOfSuccessfulPutIfAbsentInConcurrentSoftValueMap() {
    ConcurrentMap<Object, Object> map = CollectionFactory.createConcurrentSoftValueMap();
    Object value = new Object();
    Reference<Object> ref = new SoftReference<>(value);
    map.put(1, value);
    assertEquals(1, map.size());
    //Help GC, even in interpreter mode
    //noinspection UnusedAssignment
    value = null;

    do {
      GCUtil.tryGcSoftlyReachableObjects();
    }
    while (ref.get() != null);
    Object old = map.putIfAbsent(2, new Object());
    assertNull(old);
    assertFalse(((ConcurrentRefValueHashMap<?, ?>)map).processQueue());
  }

  @SuppressWarnings("ConstantValue") // Map contract is tested, not implied here
  private void checkClearsEventuallyAfterGCPressure(Map<Object, Object> map, @NotNull Runnable putKey) {
    assertTrue(map.isEmpty());
    assertEquals(0, map.size());
    putKey.run();

    Object strong = new Object();
    //noinspection SizeReplaceableByIsEmpty
    do {
      map.put(strong, strong);  // to run processQueues();
      assertFalse(map.isEmpty());
      map.remove(strong);
      assertNull(map.get(strong));

      GCUtil.tryGcSoftlyReachableObjects(() -> map.isEmpty());
    }
    while (map.size() != 0);
    assertTrue(map.isEmpty());
    assertEquals(0, map.size());
    map.put(this, this);
    assertEquals(1, map.size());
    map.clear();
    assertEquals(0, map.size());
    assertNull(map.get(strong));
  }

  private static final int RANDOM_INT = 987654321;

  private void checkClearsEventuallyAfterGCPressure(ObjectIntMap<Object> map, @NotNull Runnable put) {
    assertTrue(map.isEmpty());
    assertEquals(0, map.size());
    put.run();
    strong = new Object();
    //noinspection SizeReplaceableByIsEmpty
    do {
      map.put(strong, RANDOM_INT);  // to run processQueues();
      assertFalse(map.isEmpty());
      map.remove(strong);
      assertEquals(0, map.get(strong));

      GCUtil.tryGcSoftlyReachableObjects(() -> map.isEmpty());
    }
    while (map.size() != 0);
    assertTrue(map.isEmpty());
    assertEquals(0, map.size());
    map.put(this, RANDOM_INT);
    assertEquals(1, map.size());
    map.clear();
    assertEquals(0, map.size());
    assertEquals(0, map.get(strong));
  }

  private void checkClearsEventuallyAfterGCPressure(IntObjectMap<Object> map, @NotNull Runnable put) {
    assertTrue(map.isEmpty());
    assertEquals(0, map.size());
    put.run();

    strong = new Object();
    //noinspection SizeReplaceableByIsEmpty
    do {
      map.put(RANDOM_INT, strong);  // to run processQueues();
      assertFalse(map.isEmpty());
      map.remove(RANDOM_INT);
      assertNull(map.get(RANDOM_INT));

      GCUtil.tryGcSoftlyReachableObjects(() -> map.isEmpty());
    }
    while (map.size() != 0);
    assertTrue(map.isEmpty());
    assertEquals(0, map.size());
    map.put(RANDOM_INT, this);
    assertEquals(1, map.size());
    map.clear();
    assertEquals(0, map.size());
    assertNull(map.get(RANDOM_INT));
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testSoftMapCustomStrategy() {
    Map<String, String> map = CollectionFactory.createSoftMap(IGNORE_CASE_WITH_CRAZY_HASH_STRATEGY);

    map.put("ab", "ab");
    map.put("cb", "cb");
    map.put("db", null);
    assertEquals("ab", map.get("AB"));
    assertEquals("cb", map.get("CB"));
    assertTrue(map.containsKey("DB"));
    String removed = map.remove("aB");
    assertEquals("ab", removed);
    assertEquals("cb", map.get("CB"));
    assertTrue(map.containsKey("DB"));
    assertTrue(map.entrySet().remove(new AbstractMap.SimpleEntry<>("cB", "cb")));
    assertFalse(map.containsKey("CB"));
    assertTrue(map.containsKey("DB"));
    assertNull(map.remove("dB"));
    assertFalse(map.containsKey("DB"));
    assertTrue(map.isEmpty());
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testWeakMapCustomStrategy() {
    Map<String, String> map = CollectionFactory.createWeakMap(10, 0.5f, IGNORE_CASE_WITH_CRAZY_HASH_STRATEGY);

    String keyL = "ab";
    String keyU = StringUtil.toUpperCase(keyL);
    String value = "asdfab";
    map.put(keyL, value);
    assertSame(value, map.get(keyU));
    assertSame(value, map.get(keyL));
    String removed = map.remove("aB");
    assertSame(value, removed);
    assertTrue(map.isEmpty());
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testWeakNativeHashCodeDoesNotGetCalledWhenCustomStrategyIsSpecified() {
    Map<Object, Object> map = CollectionFactory.createWeakIdentityMap(10, 0.5f);

    checkHashCodeDoesntCalledFor(map);
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testSoftNativeHashCodeDoesNotGetCalledWhenCustomStrategyIsSpecified() {
    Map<Object, Object> map = CollectionFactory.createSoftMap(HashingStrategy.identity());

    checkHashCodeDoesntCalledFor(map);
  }

  private void checkHashCodeDoesntCalledFor(Map<Object, Object> map) {
    Object key = new Object() {
      @Override
      public int hashCode() {
        fail("must not be called");
        return super.hashCode();
      }
    };
    map.put(key, "ab");
    assertSame("ab", map.get(key));
    map.remove(key);
    assertTrue(map.isEmpty());
  }


  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testConcurrentSoftCustomStrategy() {
    ConcurrentMap<String, String> map = CollectionFactory.createConcurrentSoftMap(10, 0.7f, 16, IGNORE_CASE_WITH_CRAZY_HASH_STRATEGY);

    map.put("ab", "ab");
    assertEquals(1, map.size());
    assertSame("ab", map.get("AB"));
    String removed = map.remove("aB");
    assertEquals("ab", removed);
    assertTrue(map.isEmpty());
  }

  @Test
  public void testConcurrentSoftMapMustNotAcceptNullKeyOrValue() {
    Map<String, String> map = CollectionFactory.createConcurrentSoftMap();

    assertNullKeysMustThrow(map);
    assertNullValuesMustThrow(map);
  }

  @Test
  public void testConcurrentWeakMapMustNotAcceptNullKeyOrValue() {
    Map<String, String> map = ContainerUtil.createConcurrentWeakMap();

    assertNullKeysMustThrow(map);
    assertNullValuesMustThrow(map);
  }

  @Test
  public void testConcurrentWeakKeySoftValueMapMustNotAcceptNullKeyOrValue() {
    Map<String, String> map = CollectionFactory.createConcurrentWeakKeySoftValueMap(1, 1, 1, IGNORE_CASE_WITH_CRAZY_HASH_STRATEGY);

    assertNullKeysMustThrow(map);
    assertNullValuesMustThrow(map);
  }

  @Test
  public void testConcurrentWeakKeyWeakValueMustNotAcceptNullKeyOrValue() {
    Map<String, String> map = ContainerUtil.createConcurrentWeakKeyWeakValueMap(IGNORE_CASE_WITH_CRAZY_HASH_STRATEGY);

    assertNullKeysMustThrow(map);
    assertNullValuesMustThrow(map);
  }

  @Test
  public void testWeakMapMustNotAcceptNullKey() {
    assertNullKeysMustThrow(CollectionFactory.createWeakMap(11, 0.5f, HashingStrategy.canonical()));
  }

  @Test
  public void testSoftMapMustNotAcceptNullKey() {
    assertNullKeysMustThrow(CollectionFactory.createSoftMap());
  }

  @Test
  public void testWeakKeySoftValueMapMustNotAcceptNullKey() {
    assertNullKeysMustThrow(ContainerUtil.createWeakKeySoftValueMap());
  }

  @Test
  public void testWeakKeyWeakValueMapMustNotAcceptNullKey() {
    assertNullKeysMustThrow(ContainerUtil.createWeakKeyWeakValueMap());
  }

  @Test
  public void testSoftKeySoftValueMapMustNotAcceptNullKey() {
    assertNullKeysMustThrow(CollectionFactory.createSoftKeySoftValueMap());
  }

  @Test
  public void testSoftValueMapMustNotAcceptNullKey() {
    assertNullKeysMustThrow(ContainerUtil.createSoftValueMap());
  }

  @Test
  public void testWeakValueMapMustNotAcceptNullKey() {
    assertNullKeysMustThrow(ContainerUtil.createWeakValueMap());
  }

  private static void assertNullKeysMustThrow(Map<String, ? super String> map) {
    assertThrows(IllegalArgumentException.class, () -> map.put(null, "ab"));
    assertEquals(0, map.size());
    assertThrows(IllegalArgumentException.class, () -> map.get(null));
    assertThrows(IllegalArgumentException.class, () -> map.remove(null));
    assertTrue(map.isEmpty());
  }

  private static void assertNullValuesMustThrow(Map<? super String, String> map) {
    assertThrows(IllegalArgumentException.class, () -> map.put("ab", null));
    assertEquals(0, map.size());
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testConcurrentWeakSoftCustomStrategy() {
    Map<String, String> map = CollectionFactory.createConcurrentWeakKeySoftValueMap(1, 1, 1, IGNORE_CASE_WITH_CRAZY_HASH_STRATEGY);

    map.put("ab", "ab");
    assertEquals(1, map.size());
    assertSame("ab", map.get("AB"));
    String removed = map.remove("aB");
    assertEquals("ab", removed);
    assertTrue(map.isEmpty());
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testConcurrentLongObjectHashMap() {
    ConcurrentLongObjectMap<Object> map = ConcurrentCollectionFactory.createConcurrentLongObjectMap();
    for (long i = Long.MAX_VALUE - 1000; i != Long.MIN_VALUE + 1000; i++) {
      Object prev = map.put(i, i);
      assertNull(prev);
      Object ret = map.get(i);
      assertTrue(ret instanceof Long);
      assertEquals(i, ret);

      if (map.size() > 1) {
        Object remove = map.remove(i - 1);
        assertTrue(remove instanceof Long);
        assertEquals(i - 1, remove);
      }
      assertEquals(1, map.size());
    }
    map.clear();
    assertEquals(0, map.size());
    assertTrue(map.isEmpty());
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testConcurrentIntObjectHashMap() {
    IntObjectMap<Object> map = ConcurrentCollectionFactory.createConcurrentIntObjectMap();
    for (int i = 0; i < 1000; i++) {
      Object prev = map.put(i, i);
      assertNull(prev);
      Object ret = map.get(i);
      assertTrue(ret instanceof Integer);
      assertEquals(i, ret);

      if (i != 0) {
        Object remove = map.remove(i - 1);
        assertTrue(remove instanceof Integer);
        assertEquals(i - 1, remove);
      }
      assertEquals(1, map.size());
    }
    map.clear();
    assertEquals(0, map.size());
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testConcurrentWeakKeyWeakValueMapTossed() {
    ConcurrentMap<Object, Object> map = CollectionFactory.createConcurrentWeakKeyWeakValueMap();

    checkKeyTossedEventually(map);
    checkValueTossedEventually(map);
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testSoftKeySoftValueMapTossed() {
    Map<Object, Object> map = CollectionFactory.createSoftKeySoftValueMap();
    checkKeyTossedEventually(map);
    checkValueTossedEventually(map);
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testWeakKeySoftValueMapTossed() {
    Map<Object, Object> map = ContainerUtil.createWeakKeySoftValueMap();
    checkKeyTossedEventually(map);
    checkValueTossedEventually(map);
  }

  private volatile Object strong;

  @Test
  public void testConcurrentWeakValueSize() {
    Map<String, Object> map = CollectionFactory.createConcurrentWeakValueMap();
    Ref<Object> ref1 = Ref.create(new Object());
    Ref<Object> ref2 = Ref.create(new Object());

    map.put("a", ref1.get());
    map.put("b", ref2.get());

    GCWatcher gcwRef2 = GCWatcher.fromClearedRef(ref2);
    gcwRef2.ensureCollected();

    gcwRef2.waitForReferenceQueue(); // map.size() will only be updated after gc-ed objects are processed by the ReferenceQueue
    assertEquals(1, map.size());

    GCWatcher gcw1 = GCWatcher.fromClearedRef(ref1);
    gcw1.ensureCollected();

    gcw1.waitForReferenceQueue(); // map.size() will only be updated after gc-ed objects are processed by the ReferenceQueue
    assertTrue(map.isEmpty(), map.toString());
  }

  @Test
  public void testConcurrentWeakValuePutIfAbsentMustActuallyPutNewValueIfTheOldWasGced() {
    Map<String, Object> map = CollectionFactory.createConcurrentWeakValueMap();
    checkPutIfAbsent(map);
  }

  @Test
  public void testConcurrentSoftValuePutIfAbsentMustActuallyPutNewValueIfTheOldWasGced() {
    Map<String, Object> map = ContainerUtil.createConcurrentSoftValueMap();
    checkPutIfAbsent(map);
  }

  @Test
  public void testConcurrentIntKeySoftValuePutIfAbsentMustActuallyPutNewValueIfTheOldWasGced() {
    ConcurrentIntObjectMap<Object> map = ConcurrentCollectionFactory.createConcurrentIntObjectSoftValueMap();
    checkPutIfAbsent(map);
  }

  @Test
  public void testConcurrentIntKeyWeakValuePutIfAbsentMustActuallyPutNewValueIfTheOldWasGced() {
    ConcurrentIntObjectMap<Object> map = ConcurrentCollectionFactory.createConcurrentIntObjectWeakValueMap();
    checkPutIfAbsent(map);
  }

  private static void checkPutIfAbsent(Map<? super String, Object> map) {
    String key = "a";
    map.put(key, new Object());
    String newVal = "xxx";
    int i;
    int N = 1_000_000;
    for (i = 0; i < N; i++) {
      Object prev = map.putIfAbsent(key, newVal);
      if (prev == null) {
        assertSame(newVal, map.get(key));
        break;
      }
      assertEquals(Object.class, prev.getClass());
      Object actual = map.get(key);
      assertNotNull(actual);
      if (actual == newVal) {
        break; // gced, replaced
      }
      assertEquals(Object.class, actual.getClass()); // still not gced, put failed. repeat
    }
    if (i == N) {
      GCUtil.tryGcSoftlyReachableObjects(() -> map.get(key) == null);
      Object prev = map.putIfAbsent(key, newVal);
      assertNull(prev);
      assertSame(newVal, map.get(key));
    }
  }

  private static void checkPutIfAbsent(ConcurrentIntObjectMap<Object> map) {
    int key = 4;
    map.put(key, new Object());
    String newVal = "xxx";
    int i;
    int N = 1_000_000;
    for (i = 0; i < N; i++) {
      Object prev = map.putIfAbsent(key, newVal);
      if (prev == null) {
        assertSame(newVal, map.get(key));
        break;
      }
      assertEquals(Object.class, prev.getClass());
      Object actual = map.get(key);
      assertNotNull(actual);
      if (actual == newVal) {
        break; // gced, replaced
      }
      assertEquals(Object.class, actual.getClass()); // still not gced, put failed. repeat
    }
    if (i == N) {
      GCUtil.tryGcSoftlyReachableObjects(() -> map.get(key) == null);
      Object prev = map.putIfAbsent(key, newVal);
      assertNull(prev);
      assertSame(newVal, map.get(key));
    }
  }

  @Test
  public void testConcurrentHashMapTreeBinifiesItself() {
    class AwfulHashCode {
      @Override
      public int hashCode() {
        return 0;
      }
    }

    ConcurrentMap<Object, Object> map = ConcurrentCollectionFactory.createConcurrentMap(new HashingStrategy<>() {
      @Override
      public int hashCode(Object object) {
        return 0;
      }

      @Override
      public boolean equals(Object o1, Object o2) {
        return o1 == o2;
      }
    });
    int N = 1000;
    for (int i = 0; i < N; i++) {
      map.put(new AwfulHashCode(), 0);
    }
    assertEquals(N, map.size());
  }


  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void weakSetTossed() {
    Set<Object> set = ContainerUtil.createWeakSet();
    checkStandardSetOperations(set);
    checkSizeMethodIsConstantEvenThoughItMightReturnSlightlyBiggerValue(set);
    checkClearsEventuallyAfterGCPressure(set);
  }
  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void concurrentWeakSetCreatedUsingSetFromMapTrickDoesWork() {
    Set<Object> set = Collections.newSetFromMap(CollectionFactory.createConcurrentWeakMap());
    checkStandardSetOperations(set);
    checkSizeMethodIsConstantEvenThoughItMightReturnSlightlyBiggerValue(set);
    checkClearsEventuallyAfterGCPressure(set);
  }
  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void concurrentSet() {
    Set<Object> set = ConcurrentCollectionFactory.createConcurrentSet();
    checkStandardSetOperations(set);
    checkSizeMethodIsConstantEvenThoughItMightReturnSlightlyBiggerValue(set);
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testWeakSet() {
    Set<Object> set = ContainerUtil.createWeakSet();
    checkStandardSetOperations(set);
    checkSizeMethodIsConstantEvenThoughItMightReturnSlightlyBiggerValue(set);
  }

  private static void checkStandardSetOperations(Set<Object> set) {
    //noinspection OverwrittenKey
    set.add("");
    //noinspection OverwrittenKey
    set.add("");
    assertEquals(1, set.size());
    assertTrue(set.remove(""));
    assertEquals(0, set.size());
    assertTrue(set.isEmpty());
  }

  private static void checkSizeMethodIsConstantEvenThoughItMightReturnSlightlyBiggerValue(Set<Object> set) {
    set.clear();
    //noinspection ConstantValue
    assertEquals(0, set.size());
    int N = 1_000_000;
    List<?> hardRetained = IntStream.range(0, N).boxed().toList();
    set.addAll(hardRetained);
    for (int i = 0; i < N; i++) {
      assertEquals(N, set.size());
    }
    set.clear();
    Reference.reachabilityFence(hardRetained);
  }

  private void checkClearsEventuallyAfterGCPressure(Set<Object> set) {
    assertTrue(set.isEmpty());
    Ref<Object> ref = Ref.create(new Object());
    set.add(ref.get());

    GCWatcher watcher = GCWatcher.fromClearedRef(ref);
    watcher.ensureCollected();
    watcher.waitForReferenceQueue();
    assertFalse(set.remove(this)); // to run processQueue
    assertTrue(set.isEmpty());

    assertTrue(set.add(this));  // to run processQueues();
    //noinspection ConstantValue
    assertFalse(set.isEmpty());
    assertTrue(set.remove(this));

    assertTrue(set.isEmpty());
    //noinspection ConstantConditions
    assertEquals(0, set.size());
    assertTrue(set.add(this));
    assertEquals(1, set.size());
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testWeakKeyMapsKeySetIsIterable() {
    //noinspection ResultOfMethodCallIgnored
    assertThrows(IllegalArgumentException.class, () -> CollectionFactory.createWeakMap(11, 1, HashingStrategy.canonical()));
    checkKeySetIterable(CollectionFactory.createWeakMap(11, 0.5f, HashingStrategy.canonical()));
    checkKeySetIterable(ContainerUtil.createWeakKeySoftValueMap());
    checkKeySetIterable(ContainerUtil.createWeakKeyWeakValueMap());
    checkKeySetIterable(ContainerUtil.createConcurrentWeakMap());
  }

  private static void checkKeySetIterable(@NotNull Map<Object, Object> map) {
    for (int i = 0; i < 10; i++) {
      for (int k = 0; k < i; k++) {
        map.put(new Object(), new Object());
      }
      checkKeySetIterable(map.keySet());
    }
  }

  private static void checkKeySetIterable(@NotNull Set<Object> set) {
    boolean found;
    do {
      found = false;
      for (Object o : set) {
        found = true;
        assertNotNull(o);
      }
      GCUtil.tryGcSoftlyReachableObjects(() -> set.isEmpty());
    }
    while (found);
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testWeakKeyIntValueMapTossed() {
    ObjectIntMap<Object> map = ContainerUtil.createWeakKeyIntValueMap();
    checkKeyTossedEventually(map);
  }

  @Test
  @Timeout(value = TIMEOUT, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  public void testIntKeyWeakValueMapTossed() {
    IntObjectMap<Object> map = ContainerUtil.createIntKeyWeakValueMap();
    checkValueTossedEventually(map);
  }

  @Test
  public void testEntrySet() {
    checkEntrySetIterator(ConcurrentCollectionFactory.createConcurrentIntObjectMap());
    checkEntrySetIterator(ConcurrentCollectionFactory.createConcurrentIntObjectSoftValueMap());
    checkEntrySetIterator(ConcurrentCollectionFactory.createConcurrentIntObjectWeakValueMap());
    checkEntrySetIterator(ContainerUtil.createIntKeyWeakValueMap());

    checkEntrySetIterator(ConcurrentCollectionFactory.createConcurrentLongObjectMap());
  }

  @Test
  public void testEntrySetTossesValue() {
    checkEntrySetIteratorTossesValue(ConcurrentCollectionFactory.createConcurrentIntObjectSoftValueMap());
    checkEntrySetIteratorTossesValue(ConcurrentCollectionFactory.createConcurrentIntObjectWeakValueMap());
    checkEntrySetIteratorTossesValue(ContainerUtil.createIntKeyWeakValueMap());
  }

  private void checkEntrySetIteratorTossesValue(@NotNull IntObjectMap<Object> map) {
    map.put(1, this);
    map.put(2, this);
    map.put(3, strong = new Object());
    map.put(4, this);

    Iterator<IntObjectMap.Entry<Object>> iterator = map.entrySet().iterator();
    assertTrue(iterator.hasNext());
    strong = null;
    for (int i = 0; i < 10; i++) {
      if (map.get(3) == null) break;
      GCUtil.tryGcSoftlyReachableObjects(() -> map.get(3) == null);
    }
    if (map.get(3) == null) {
      List<Integer> keys = ContainerUtil.map(ContainerUtil.collect(iterator), e -> e.getKey());
      assertFalse(keys.contains(3));
    }
    else {
      // bad luck - iterator has started with 3
      assertEquals(3, iterator.next().getKey());
    }
  }

  private void checkEntrySetIterator(IntObjectMap<Object> map) {
    map.clear();
    int K1 = 1;
    map.put(K1, this);
    int K2 = 2;
    map.put(K2, map);

    assertEquals(2, ContainerUtil.collect(map.entrySet().iterator()).size());
    assertEquals(2, ContainerUtil.collect(map.entrySet().iterator()).size());

    Iterator<IntObjectMap.Entry<Object>> iterator = map.entrySet().iterator();
    assertTrue(iterator.hasNext());
    IntObjectMap.Entry<Object> next = iterator.next();
    int key = next.getKey();
    assertTrue(key == K1 || key == K2);
    iterator.remove();

    assertEquals(1, ContainerUtil.collect(map.entrySet().iterator()).size());
    Iterator<IntObjectMap.Entry<Object>> it2 = map.entrySet().iterator();
    int otherKey = K1 + K2 - key;
    assertEquals(otherKey, it2.next().getKey());
    assertFalse(it2.hasNext());
    try {
      it2.next();
      fail("must throw");
    }
    catch (NoSuchElementException ignored) {
    }

    assertTrue(iterator.hasNext());
    assertEquals(otherKey, iterator.next().getKey());
    iterator.remove();
    assertThat(ContainerUtil.collect(map.entrySet().iterator())).isEmpty();
    assertTrue(map.isEmpty());
  }

  private void checkEntrySetIterator(ConcurrentLongObjectMap<Object> map) {
    map.clear();
    int K1 = 1;
    map.put(K1, this);
    int K2 = 2;
    map.put(K2, map);

    assertEquals(2, ContainerUtil.collect(map.entries().iterator()).size());
    assertEquals(2, ContainerUtil.collect(map.entries().iterator()).size());

    Iterator<ConcurrentLongObjectMap.LongEntry<Object>> iterator = map.entries().iterator();
    assertTrue(iterator.hasNext());
    ConcurrentLongObjectMap.LongEntry<Object> next = iterator.next();
    long key = next.getKey();
    assertTrue(key == K1 || key == K2);
    iterator.remove();

    assertEquals(1, ContainerUtil.collect(map.entries().iterator()).size());
    Iterator<ConcurrentLongObjectMap.LongEntry<Object>> it2 = map.entries().iterator();
    long otherKey = K1 + K2 - key;
    assertEquals(otherKey, it2.next().getKey());
    assertFalse(it2.hasNext());
    try {
      it2.next();
      fail("must throw");
    }
    catch (NoSuchElementException ignored) {
    }

    assertTrue(iterator.hasNext());
    assertEquals(otherKey, iterator.next().getKey());
    iterator.remove();
    assertThat(ContainerUtil.collect(map.entries().iterator())).isEmpty();
    assertTrue(map.isEmpty());
  }

  @Test
  public void testKeyEvictionListenerWorksInConcurrentWeakIdentityMap() {
    assertKeyEvictionListenerWorks(HashingStrategy.identity(), CollectionFactory::createConcurrentWeakIdentityMap);
  }

  @Test
  public void testKeyEvictionListenerWorksInConcurrentSoftMap() {
    // canonical strategy in createConcurrentSoftMap slightly differs from Object.hashCode()
    assertKeyEvictionListenerWorks((HashingStrategy<Object>)CollectionFactory.createConcurrentSoftMap(), evictionListener -> CollectionFactory.createConcurrentSoftMap(evictionListener));
  }
  @Test
  public void testKeyEvictionListenerWorksInConcurrentSoftMapWithHashingStrategy() {
    assertKeyEvictionListenerWorks(HashingStrategy.identity(), evictionListener -> CollectionFactory.createConcurrentSoftMap(HashingStrategy.identity(),evictionListener));
  }

  @Test
  public void testKeyEvictionListenerWorksInSoftMap() {
    assertKeyEvictionListenerWorks(HashingStrategy.canonical(), evictionListener-> CollectionFactory.createSoftMap(evictionListener));
  }
  @Test
  public void testKeyEvictionListenerWorksInSoftMapWithCustomStrategy() {
    assertKeyEvictionListenerWorks(HashingStrategy.identity(), evictionListener-> CollectionFactory.createSoftMap(HashingStrategy.identity(), evictionListener));
  }

  private static void assertKeyEvictionListenerWorks(@NotNull HashingStrategy<Object> hashingStrategy,
                                                     @NotNull Function<? super CollectionFactory.EvictionListener<Object, Object, Object>, ? extends Map<Object, Object>> mapCreator) {
    AtomicReference<Object> evicted = new AtomicReference<>();
    AtomicReference<Map<Object, Object>> map = new AtomicReference<>();
    AtomicReference<Object> key = new AtomicReference<>(new Object());
    int keyHashCode = hashingStrategy.hashCode(key.get());
    CollectionFactory.EvictionListener<Object, Object, Object> evictionListener = (thisMap, hash, value) -> {
      assertTrue(evicted.compareAndSet(null, value));
      assertSame(map.get(), thisMap);
      assertEquals(hash, keyHashCode);
    };
    map.set(mapCreator.apply(evictionListener));
    Object value = new Object();
    map.get().put(key.get(), value);
    key.set(null);

    GCUtil.tryGcSoftlyReachableObjects();
    while (!((ReferenceQueueable)map.get()).processQueue()) {
      Thread.yield();
    }
    assertSame(value, evicted.get());
  }

  @Test
  public void testValueEvictionListenerWorks() {
    AtomicReference<Object> evicted = new AtomicReference<>();
    AtomicReference<Map<Object, Object>> map = new AtomicReference<>();
    Object key = new Object();
    int keyHashCode = System.identityHashCode(key);
    map.set(CollectionFactory.createConcurrentSoftValueMap((thisMap,hash, keyForEvictedValue) -> {
      assertTrue(evicted.compareAndSet(null, keyForEvictedValue));
      assertSame(map.get(), thisMap);
      assertEquals(hash, keyHashCode);
    }));
    map.get().put(key, new Object());

    GCUtil.tryGcSoftlyReachableObjects(() -> ((ReferenceQueueable)map.get()).processQueue());
    ((ReferenceQueueable)map.get()).processQueue();
    assertSame(key, evicted.get());
  }
}
