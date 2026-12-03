// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.containers;

import com.intellij.concurrency.ConcurrentCollectionFactory;
import com.intellij.openapi.util.Factory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@ParameterizedClass(name = "{0}")
@MethodSource("parameters")
public class MapInvariantsTestSuite {
  private final Factory<? extends Map<Object, Object>> factory;

  public MapInvariantsTestSuite(@SuppressWarnings("unused") String name, Factory<? extends Map<Object, Object>> fac) {
    factory = fac;
  }

  public static Iterable<Object[]> parameters() {
    return Arrays.asList(
      name("Our HashMap", HashMap::new),
      name("Our ConcurrentHashMap", () -> ConcurrentCollectionFactory.createConcurrentMap()),
      name("ConcurrentFactoryMap (on ConcurrentHashMap)", () -> ConcurrentFactoryMap.createMap(k -> "val_" + k))
    );
  }

  private static Object[] name(String name, Factory<Map<Object, Object>> fac) {
    return ContainerUtil.ar(name, fac);
  }

  @Test
  public void checkNullKeys() {
    Map<Object, Object> map = factory.create();
    String val = "val";
    assumeTrue(isSupported(() -> map.put(null, val)), "Does not support null keys");
    assertEquals(1, map.size());
    assertTrue(map.containsKey(null), "Null key not found");
    assertEquals(1, map.size());
    assertEquals(val, map.get(null), "Val differs");
    assertEquals(1, map.size());
    assertEquals(val, map.remove(null), "Removed val differs");
    assertEquals(0, map.size());
    map.put(null, val);
    assertTrue(map.remove(null, val), "Removed val differs");
    assertEquals(0, map.size());
  }

  @Test
  public void checkNullVals() {
    Map<Object, Object> map = factory.create();
    String key = "key";
    assumeTrue(isSupported(() -> map.put(key, null)), "Does not support null values");
    assertEquals(1, map.size());
    assertTrue(map.containsValue(null), "Null val not found");
    assertTrue(map.containsKey(key), "Null val not found by key");
    assertEquals(1, map.size());
    assertNull(map.get(key), "Val differs");
    assertEquals(1, map.size());
    assertNull(map.remove(key), "Removed val differs");
    assertEquals(0, map.size());
    map.put(key, null);
    assertTrue(map.remove(key, null), "Removed val differs");
    assertEquals(0, map.size());
  }

  @Test
  public void checkEntrySet() {
    checkEntrySetImpl("key", "val");
  }

  @Test
  public void checkEntrySetNullKey() {
    checkEntrySetImpl(null, "val");
  }

  @Test
  public void checkEntrySetNullValue() {
    checkEntrySetImpl("key", null);
  }

  private void checkEntrySetImpl(String key, String val) {
    Map<Object, Object> map = factory.create();
    assumeTrue(isSupported(() -> map.put(key, val)), "Adding (" + key + ", " + val + ") not supported");
    Set<Map.Entry<Object, Object>> entries = map.entrySet();
    assertEquals(1, entries.size());
    assumeTrue(isSupported(() -> entries.clear()), "Entry set is readonly");
    assertEquals(0, entries.size());
    assertEquals(0, map.size());
    map.put(key, val);
    assertEquals(1, entries.size());
    Iterator<Map.Entry<Object, Object>> it = entries.iterator();
    Map.Entry<Object, Object> o = it.next();
    assertEquals(key, o.getKey());
    assertEquals(val, o.getValue());
    it.remove();
    assertEquals(0, entries.size());
    assertEquals(0, map.size());
  }

  @Test
  public void checkKeySet() {
    checkKeySetImpl("key");
  }

  @Test
  public void checkKeySetNullKey() {
    checkKeySetImpl(null);
  }

  private void checkKeySetImpl(String key) {
    String val = "val";
    Map<Object, Object> map = factory.create();
    assumeTrue(isSupported(() -> map.put(key, val)), "Adding (" + key + ", " + val + ") not supported");
    Set<Object> keys = map.keySet();
    assertTrue(keys.contains(key), "Key not found");
    assertEquals(1, keys.size());
    assumeTrue(isSupported(() -> keys.clear()), "Key set is readonly");
    assertEquals(0, keys.size());
    assertEquals(0, map.size());
    map.put(key, val);
    assertEquals(1, keys.size());
    Iterator<?> it = keys.iterator();
    assertEquals(key, it.next());
    it.remove();
    assertEquals(0, keys.size());
    assertEquals(0, map.size());
    map.put(key, val);
    keys.remove(key);
    assertEquals(0, keys.size());
    assertEquals(0, map.size());
  }

  @Test
  public void checkValues() {
    checkValuesImpl("val");
  }

  @Test
  public void checkValuesNullValue() {
    checkValuesImpl(null);
  }

  private void checkValuesImpl(String val) {
    String key = "key";
    Map<Object, Object> map = factory.create();
    assumeTrue(isSupported(() -> map.put(key, val)), "Adding (" + key + ", " + val + ") not supported");
    Collection<Object> values = map.values();
    assertTrue(values.contains(val), "Value not found");
    assertEquals(1, values.size());
    assumeTrue(isSupported(() -> values.clear()), "Values is readonly");
    assertEquals(0, values.size());
    assertEquals(0, map.size());
    map.put(key, val);
    assertEquals(1, values.size());
    Iterator<?> it = values.iterator();
    assertEquals(val, it.next());
    it.remove();
    assertEquals(0, values.size());
    assertEquals(0, map.size());
    map.put(key, val);
    values.remove(val);
    assertEquals(0, values.size());
    assertEquals(0, map.size());
  }

  private static boolean isSupported(Runnable op) {
    try {
      op.run();
      return true;
    }
    catch (RuntimeException e) {
      return false;
    }
  }
}
