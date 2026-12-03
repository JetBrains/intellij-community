// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.containers;

import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.util.Condition;
import com.intellij.openapi.util.Conditions;
import com.intellij.openapi.util.Couple;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.Segment;
import com.intellij.openapi.util.UnfairTextRange;
import com.intellij.testFramework.PerformanceUnitTest;
import com.intellij.tools.ide.metrics.benchmark.Benchmark;
import com.intellij.util.ArrayUtil;
import com.intellij.util.ReflectionUtil;
import com.intellij.util.concurrency.AppExecutorUtil;
import org.assertj.core.api.Assertions;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.ConcurrentModificationException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.ListIterator;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.SequencedCollection;
import java.util.Set;
import java.util.StringTokenizer;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@SuppressWarnings("SSBasedInspection")
public class ContainerUtilTest {
  private static final Logger LOG = Logger.getInstance(ContainerUtilTest.class);

  @Test
  public void testFindInstanceWorks() {
    Iterator<Object> iterator = Arrays.<Object>asList(1, new ArrayList<>(), "1").iterator();
    String string = ContainerUtil.findInstance(iterator, String.class);
    assertEquals("1", string);
  }

  @Test
  public void testConcatTwoListsMustSupportListContracts() {
    Iterable<Object> concat = ContainerUtil.concat(Collections.emptySet(), Collections.emptySet());
    assertFalse(concat.iterator().hasNext());
    Iterable<Object> foo = ContainerUtil.concat(Collections.emptySet(), Collections.singletonList("foo"));
    Iterator<Object> iterator = foo.iterator();
    assertTrue(iterator.hasNext());
    assertEquals("foo", iterator.next());
    assertFalse(iterator.hasNext());
    foo = ContainerUtil.concat(Collections.singletonList("foo"), Collections.emptySet());
    iterator = foo.iterator();
    assertTrue(iterator.hasNext());
    assertEquals("foo", iterator.next());
    assertFalse(iterator.hasNext());
    foo = ContainerUtil.concat(Collections.singletonList("foo"), Collections.singleton("bar"));
    iterator = foo.iterator();
    assertTrue(iterator.hasNext());
    assertEquals("foo", iterator.next());
    assertTrue(iterator.hasNext());
    assertEquals("bar", iterator.next());
    assertFalse(iterator.hasNext());
  }

  @Test
  public void testConcatMultipleListsWorks() {
    List<Integer> l = ContainerUtil.concat(Arrays.asList(1, 2), Collections.emptyList(), Arrays.asList(3, 4));
    assertEquals(4, l.size());
    assertEquals(1, (int)l.get(0));
    assertEquals(2, (int)l.get(1));
    assertEquals(3, (int)l.get(2));
    assertEquals(4, (int)l.get(3));

    try {
      //noinspection ResultOfMethodCallIgnored
      l.get(-1);
      fail();
    }
    catch (IndexOutOfBoundsException ignore) {
    }

    try {
      //noinspection ResultOfMethodCallIgnored
      l.get(4);
      fail();
    }
    catch (IndexOutOfBoundsException ignore) {
    }
  }

  @Test
  public void testConcatenatedListsAfterModificationMustThrowCME() {
    List<Integer> a1 = new ArrayList<>(Arrays.asList(0, 1));
    List<Integer> l = ContainerUtil.concat(a1, Arrays.asList(2, 3), ContainerUtil.emptyList());
    assertEquals(4, l.size());
    for (int i = 0; i < l.size(); i++) {
      int at = l.get(i);
      assertEquals(i, at);
    }

    try {
      a1.clear();
      //noinspection ResultOfMethodCallIgnored
      l.get(3);
      fail();
    }
    catch (ConcurrentModificationException ignore) {
    }
  }

  private static Future<?> modifyListUntilStopped(List<Integer> list, AtomicBoolean stopped) {
    return AppExecutorUtil.getAppExecutorService().submit(()-> {
       // simple random generator (may overflow)
       for (int seed = 13; !stopped.get(); seed += 907) {
         // random [0-31] (sign clipped)
         int rand = (seed^(seed>>5)) & 0x1f;

         // grow or shrink the list randomly.
         if (rand < list.size()) {
           list.remove(rand);
         }
         else {
           list.add(seed);
         }
       }
     });
  }

  private static List<Integer> createSequentialList(@SuppressWarnings("SameParameterValue") int size) {
    return ContainerUtil.createLockFreeCopyOnWriteList(IntStream.range(0, size).boxed().toList());
  }

  @Test
  public void testConcatenatedDynamicListsAreIterableEvenWhenTheyAreChangingDuringIteration() throws Exception {
    List<Integer> list1 = createSequentialList(32);
    List<Integer> list2 = createSequentialList(32);
    List<Integer> concat = ContainerUtil.concat(list1, list2);

    AtomicBoolean stop = new AtomicBoolean(false);
    Future<?> future1 = modifyListUntilStopped(list1, stop);
    Future<?> future2 = modifyListUntilStopped(list2, stop);
    try {
      long count = 0;
      long until = System.currentTimeMillis() + 1000;
      while (System.currentTimeMillis() < until) {
        for (Integer value : concat) {
           count += value;
        }
        // must work on streams (even parallel), too.
        count += concat.parallelStream().count();
      }
      System.out.println("count: " + count);
    }
    finally {
      stop.set(true); // finally stop even in case of an error
      future1.get();
      future2.get();
    }
  }

  @Test
  public void testIterateWithCondition() {
    Condition<Integer> cond = integer -> integer > 2;

    assertIterating(Arrays.asList(1, 4, 2, 5), cond, 4, 5);
    assertIterating(Arrays.asList(1, 2), cond);
    assertIterating(Collections.emptyList(), cond);
    assertIterating(Collections.singletonList(4), cond, 4);
  }

  private static void assertIterating(List<Integer> collection, Condition<? super Integer> condition, Integer... expected) {
    List<Integer> actual = ContainerUtil.filter(collection, condition);
    assertEquals(Arrays.asList(expected), actual);
  }

  @Test
  public void testIteratingBackward() {
    List<String> ss = new ArrayList<>();
    ss.add("a");
    ss.add("b");
    ss.add("c");

    StringBuilder log = new StringBuilder();
    for (String s : ss) {
      log.append(s);
    }

    for (String s : ContainerUtil.iterateBackward(ss)) {
      log.append(s);
    }

    //noinspection SpellCheckingInspection
    assertEquals("abccba", log.toString());
  }

  @PerformanceUnitTest
  @Test
  public void testLockFreeSingleThreadPerformance() {
    List<Object> stock = new CopyOnWriteArrayList<>();
    measure(stock);
    List<Object> my = ContainerUtil.createLockFreeCopyOnWriteList();
    measure(my);
    measure(stock);
    measure(my); // warm up
    for (int i = 0; i < 5; i++) {
      long stockElapsed = measure(stock);
      long myElapsed = measure(my);

      LOG.debug("LockFree my: " + myElapsed + "; stock: " + stockElapsed);
      assertTrue((myElapsed - stockElapsed + 0.0) / myElapsed < 0.1, "lockFree: " + myElapsed + "; stock: " + stockElapsed);
    }
  }

  private long measure(List<Object> list) {
    long start = System.currentTimeMillis();
    for (int n = 0; n < 10000000; n++) {
      list.add(this);
      list.remove(this);
      list.add(this);
      //noinspection SequencedCollectionMethodCanBeUsed
      list.remove(0);
    }
    long finish = System.currentTimeMillis();
    assertTrue(list.isEmpty());
    return finish - start;
  }

  @Test
  public void testLockFreeCOWDoesNotCreateEmptyArrays() {
    List<Object> my = ContainerUtil.createLockFreeCopyOnWriteList();

    for (int i = 0; i < 2; i++) {
      Object[] array = ReflectionUtil.getField(my.getClass(), my, Object[].class, "array");
      assertSame(ArrayUtil.EMPTY_OBJECT_ARRAY, array);
      assertReallyEmpty(my);
      my.add(this);
      my.remove(this);
      assertReallyEmpty(my);
      my.add(this);
      //noinspection SequencedCollectionMethodCanBeUsed
      my.remove(0);
      assertReallyEmpty(my);
      my.add(this);
      my.clear();
      assertReallyEmpty(my);
    }
  }

  @PerformanceUnitTest
  @Test
  public void testCOWListPerformanceAdd() {
    List<Object> list = ContainerUtil.createLockFreeCopyOnWriteList();
    int count = 15000;
    List<Integer> ints = IntStream.range(0, count).boxed().toList();
    Benchmark.newBenchmark("COWList add", () -> {
      for (int it = 0; it < 10; it++) {
        list.clear();
        for (int i = 0; i < count; i++) {
          list.add(ints.get(i));
        }
      }
    }).start();
    for (int i = 0; i < list.size(); i++) {
      assertEquals(i, list.get(i));
    }
  }

  private static void assertReallyEmpty(List<?> my) {
    assertEquals(0, my.size());

    Object[] objects = my.toArray();
    assertSame(ArrayUtil.EMPTY_OBJECT_ARRAY, objects);

    Iterator<?> iterator = my.iterator();
    assertSame(Collections.emptyIterator(), iterator);
  }

  @Test
  public void testIdenticalItemsInLockFreeCOW() {
    List<String> list = ContainerUtil.createLockFreeCopyOnWriteList(Arrays.asList("a", "b"));
    list.add("a");
    assertEquals(3, list.size());
    list.remove("a");
    assertEquals(2, list.size());
    list.remove("a");
    assertEquals(1, list.size());
  }

  @Test
  public void testLockFreeCOWIteratorRemove() {
    List<String> seq = Arrays.asList("0", "1", "2", "3", "4");
    List<String> my = ContainerUtil.createLockFreeCopyOnWriteList(seq);
    {
      Iterator<String> iterator = my.iterator();
      try {
        iterator.remove();
        fail("must not be able to remove before next() call");
      }
      catch (NoSuchElementException ignore) {
      }
    }
    int size = my.size();
    Iterator<String> iterator = my.iterator();
    for (int i = 0; i < size; i++) {
      assertTrue(iterator.hasNext());
      String next = iterator.next();
      assertEquals(next, String.valueOf(i));
      iterator.remove();
      assertEquals(my.size(), size - i - 1);
      if (i == size - 1) {
        assertTrue(my.isEmpty());
      }
      else {
        assertEquals(my.toArray()[0], String.valueOf(i + 1));
        assertEquals(my.toString(), seq.subList(i + 1, seq.size()).toString());
      }
    }

    try {
      iterator.remove();
      fail("must not be able to double remove()");
    }
    catch (NoSuchElementException ignore) {
    }
  }

  @Test
  public void testLockFreeCOWReplaceAll_Stress() {
    int N = 500 * ForkJoinPool.getCommonPoolParallelism();
    List<Integer> list = ContainerUtil.createLockFreeCopyOnWriteList(IntStream.range(0, N).mapToObj(_->0).toList());
    list.stream().parallel().forEach(_->list.replaceAll(i-> i + 1));
    assertEquals(N*N, list.stream().mapToInt(i -> i).sum());
  }

  @Test
  public void testLockFreeListStreamMustNotCMEOnParallelModifications() throws Exception {
    List<String> list = ContainerUtil.createLockFreeCopyOnWriteList();
    Future<?> future = AppExecutorUtil.getAppExecutorService().submit(
      () -> {
        for (int i = 0; i < 100_000_000; i++) {
          list.add("");
          list.remove("");
        }
      });
    for (int i = 0; i < 100_000_000; i++) {
      assertNotNull(list.stream().findFirst());
    }
    future.get();
    assertReallyEmpty(list);
  }

  @Test
  public void testImmutableListEquals() {
    String value = "stringValue";
    List<String> expected = Collections.singletonList(value);
    List<String> actual = List.of(value);
    assertEquals(expected, actual);
  }

  @Test
  public void testMergeSortedLists() {
    List<Segment> target = new ArrayList<>(Arrays.asList(
      range(0, 0),
      range(2, 2),
      range(4, 4),
      range(6, 6)
    ));
    List<Segment> source = Arrays.asList(
      range(1, 1),
      range(2, 2),
      range(2, 3)
    );
    target = mergeSegmentLists(target, source);
    assertEquals(Arrays.asList(
      range(0, 0),
      range(1, 1),
      range(2, 2),
      range(2, 3),
      range(4, 4),
      range(6, 6)
    ), target);
    target = mergeSegmentLists(target, source);
    assertEquals(Arrays.asList(
      range(0, 0),
      range(1, 1),
      range(2, 2),
      range(2, 3),
      range(4, 4),
      range(6, 6)
    ), target);
    target = mergeSegmentLists(target, Arrays.asList(
      range(-2, -3),
      range(-1, -2),
      range(-1, -1)
    ));
    assertEquals(Arrays.asList(
      range(-2, -3),
      range(-1, -2),
      range(-1, -1),
      range(0, 0),
      range(1, 1),
      range(2, 2),
      range(2, 3),
      range(4, 4),
      range(6, 6)
    ), target);
  }

  private static Segment range(int start, int end) {
    return new UnfairTextRange(start, end);
  }

  private static List<Segment> mergeSegmentLists(List<? extends Segment> list1, List<? extends Segment> list2) {
    return ContainerUtil.mergeSortedLists(list1, list2, Segment.BY_START_OFFSET_THEN_END_OFFSET, true);
  }

  @Test
  public void testMergeSortedArrays() {
    List<Integer> list1 = Collections.singletonList(0);
    List<Integer> list2 = Collections.singletonList(4);
    List<Integer> m = ContainerUtil.mergeSortedLists(list1, list2, Comparator.naturalOrder(), true);
    assertEquals(Arrays.asList(0, 4), m);
    m = ContainerUtil.mergeSortedLists(list2, list1, Comparator.naturalOrder(), true);
    assertEquals(Arrays.asList(0, 4), m);
  }
  @Test
  public void testWhenMergeSortedArraysButTheyAreActuallyUnsortedTheExceptionMustBeThrown() {
    List<Integer> list1 = Arrays.asList(5, 4);
    List<Integer> list2 = Arrays.asList(4, 5);
    assertThrows(IllegalArgumentException.class, ()->ContainerUtil.mergeSortedLists(list1, list2, Comparator.naturalOrder(), true));
    assertThrows(IllegalArgumentException.class, ()->ContainerUtil.mergeSortedLists(list2, list1, Comparator.naturalOrder(), true));
    assertThrows(IllegalArgumentException.class, ()->ContainerUtil.mergeSortedLists(list1, List.of(), Comparator.naturalOrder(), true));
    assertThrows(IllegalArgumentException.class, ()->ContainerUtil.mergeSortedLists(List.of(), list1, Comparator.naturalOrder(), true));
  }

  @Test
  public void testMergeSortedArrays2() {
    int[] a1 = {0, 4};
    int[] a2 = {4};
    int[] m = ArrayUtil.mergeSortedArrays(a1, a2, true);
    assertArrayEquals(new int[]{0, 4}, m);
    m = ArrayUtil.mergeSortedArrays(a2, a1, true);
    assertArrayEquals(new int[]{0, 4}, m);
  }

  @Test
  public void testFlatMap() {
    List<Integer> list = ContainerUtil.flatMap(List.of(0, 1), i->List.of(i,i));
    assertEquals(List.of(0,0,1,1), list);
  }

  @Test
  public void testCOWRemoveIf() {
    {
      List<String> list = ContainerUtil.createLockFreeCopyOnWriteList(Arrays.asList("a", "b"));
      assertTrue(list.removeIf(e -> e.length() == 1));
      assertReallyEmpty(list);
    }

    {
      List<String> list = ContainerUtil.createLockFreeCopyOnWriteList(Arrays.asList("a", "bb"));
      assertTrue(list.removeIf(e -> e.length() == 1));
      Assertions.assertThat(list).containsExactly("bb");
    }
    {
      List<String> list = ContainerUtil.createLockFreeCopyOnWriteList(Arrays.asList("aa", "b"));
      assertTrue(list.removeIf(e -> e.length() == 1));
      Assertions.assertThat(list).containsExactly("aa");
    }
    {
      List<String> list = ContainerUtil.createLockFreeCopyOnWriteList(Arrays.asList("aa", "bb"));
      assertFalse(list.removeIf(e -> e.length() == 1));
      assertEquals(2, list.size());
    }
  }

  @Test
  public void testAggregateFunctionsReallyWorkAndReturnReallyUnmodifiableCollections() {
    ContainerUtil.Options.RETURN_REALLY_UNMODIFIABLE_COLLECTION_FROM_METHODS_MARKED_UNMODIFIABLE = true; // in case the test was started without ApplicationImpl init
    assertUnmodifiable(ContainerUtil.append(new ArrayList<>(Arrays.asList(1, 2)), 3), 1, 2, 3);
    assertUnmodifiable(ContainerUtil.append(new ArrayList<>(Arrays.asList(1, 2)), 3, 4), 1, 2,3,4);
    assertUnmodifiable(ContainerUtil.classify(List.of("a", "b").iterator(), s-> s), "a", Set.of("a"), "b", Set.of("b"));
    assertUnmodifiable(ContainerUtil.collect(new ArrayList<>(Arrays.asList("a", "b")).iterator()), "a", "b");
    assertUnmodifiable(ContainerUtil.collect(new ArrayList<>(Arrays.asList("a", "b")).iterator(), Conditions.alwaysTrue()),"a", "b");
    assertUnmodifiable(ContainerUtil.collect(new ArrayList<>(Arrays.asList("a", "b")).iterator(), new FilteringIterator.InstanceOf<>(String.class)),"a", "b");
    assertUnmodifiable(ContainerUtil.concat(new ArrayList<>(Arrays.asList(1, 2)), new ArrayList<>(Arrays.asList(1, 2))),1,2,1,2);
    assertUnmodifiable(ContainerUtil.concat(new ArrayList<>(Arrays.asList(1, 2)), new ArrayList<>(Arrays.asList(1, 2)), new ArrayList<>(Arrays.asList(1, 2))),1,2,1,2,1,2);
    assertUnmodifiable(ContainerUtil.concat(List.of(new ArrayList<>(Arrays.asList(1, 2)), new ArrayList<>(Arrays.asList(1, 2)), new ArrayList<>(Arrays.asList(1, 2)))),1,2,1,2,1,2);
    assertUnmodifiable(ContainerUtil.concat(new String[]{"a","b"}, s->List.of(s, s)),"a","a","b","b");
    assertUnmodifiable(ContainerUtil.copyList(new ArrayList<>(Arrays.asList("a", "b"))),"a","b");
    assertUnmodifiable(ContainerUtil.diff(new HashMap<>(Map.of("a", "b")), new HashMap<>(Map.of("f", "c"))), "a", Couple.of("b",null), "f", Couple.of(null, "c"));
    assertUnmodifiable(ContainerUtil.diff(Map.of("a", "b"), Map.of("f", "c")), "a", Couple.of("b",null), "f", Couple.of(null, "c"));
    assertUnmodifiable(ContainerUtil.diff(Map.of("a", "b"), Map.of("a", "c")),"a", Couple.of("b","c"));
    assertUnmodifiable(ContainerUtil.emptyList());
    assertUnmodifiable(ContainerUtil.findAll(new String[]{"a","b"}, s->!s.isEmpty()),"a","b");
    assertUnmodifiable(ContainerUtil.findAll(new ArrayList<>(Arrays.asList("a", "b")), s->!s.isEmpty()),"a","b");
    assertUnmodifiable(ContainerUtil.findAll(new ArrayList<>(Arrays.asList("a", "b")), String.class),"a","b");
    assertUnmodifiable(ContainerUtil.findAll(new String[]{"a","b"}, String.class),"a","b");
    assertUnmodifiable(List.of(ContainerUtil.findAllAsArray(new String[]{"a","b"}, s->s.length()<2)),"a","b");
    assertUnmodifiable(List.of(ContainerUtil.findAllAsArray(new String[]{"a","bb"}, s->s.length()<2)),"a");
    assertUnmodifiable(List.of(ContainerUtil.findAllAsArray(new String[]{"aa","bb"}, s->s.length()<2)));
    assertUnmodifiable(ContainerUtil.filter(new String[]{"a","b"}, s->!s.isEmpty()),"a","b");
    assertUnmodifiable(ContainerUtil.filter(new ArrayList<>(Arrays.asList("a", "b")), s->!s.isEmpty()),"a","b");
    assertUnmodifiable(ContainerUtil.filter(new HashMap<>(Map.of("a", "b")), s-> !s.equals("xxx")), "a", "b");
    assertUnmodifiable(ContainerUtil.filter(new HashMap<>(Map.of("a", "b","aa","b")), s-> s.length() > 1),"aa","b");
    assertUnmodifiable(ContainerUtil.filter(new HashMap<>(Map.of("a", "b")), s-> s.length() > 1));
    assertUnmodifiable(ContainerUtil.filterIsInstance(new String[]{"a","b"}, String.class),"a","b");
    assertUnmodifiable(ContainerUtil.filterIsInstance(new ArrayList<>(Arrays.asList("a", "b")), String.class),"a","b");
    assertUnmodifiable(ContainerUtil.flatMap(List.of(1, 2, 3 ), t->List.of(t, t)),1,1,2,2,3,3);
    //noinspection unchecked,RedundantArrayCreation
    assertUnmodifiable(ContainerUtil.flatten(new Collection[]{new ArrayList<>(Arrays.asList("a", "b")), new ArrayList<>(Arrays.asList("a", "b"))}),"a","b","a","b");
    assertUnmodifiable(ContainerUtil.flatten(List.of(new ArrayList<>(Arrays.asList("a", "b")), new ArrayList<>(Arrays.asList("a", "b")))),"a","b","a","b");
    assertUnmodifiable(ContainerUtil.intersection(new ArrayList<>(Arrays.asList("a", "b")), new ArrayList<>(Arrays.asList("a", "b"))),"a","b");
    assertUnmodifiable(ContainerUtil.intersection(new HashMap<>(Map.of("a", "b")), new HashMap<>(Map.of("a", "b"))),"a","b");
    assertUnmodifiable(ContainerUtil.mergeSortedLists(new ArrayList<>(Arrays.asList("a", "b")), new ArrayList<>(Arrays.asList("a", "b")), String::compareTo, true),"a","b");
    assertUnmodifiable(ContainerUtil.mergeSortedLists(new ArrayList<>(Arrays.asList("a", "b")), new ArrayList<>(Arrays.asList("c", "d")), String::compareTo, true),"a","b","c","d");
    assertUnmodifiable(ContainerUtil.mergeSortedLists(new ArrayList<>(Arrays.asList("a", "c")), new ArrayList<>(Arrays.asList("b", "d")), String::compareTo, true),"a","b","c","d");
    assertUnmodifiable(ContainerUtil.mergeSortedLists(new ArrayList<>(Arrays.asList("a", "b","c","d")), new ArrayList<>(Arrays.asList("b", "d")), String::compareTo, true),"a","b","c","d");
    assertUnmodifiable(ContainerUtil.mergeSortedLists(new ArrayList<>(Arrays.asList("a", "b","c","d")), new ArrayList<>(Arrays.asList("b", "d")), String::compareTo, false),"a","b","b","c","d","d");
    assertUnmodifiable(ContainerUtil.mergeSortedLists(List.of(), List.of("b", "d"), String::compareTo, false),"b","d");
    assertUnmodifiable(ContainerUtil.mergeSortedLists(List.of(), List.of("b"), String::compareTo, false),"b");
    assertUnmodifiable(ContainerUtil.mergeSortedLists(List.of(), List.of(), String::compareTo, false));
    assertUnmodifiable(ContainerUtil.map(new ArrayList<>(Arrays.asList("a", "b")), s->s+s),"aa","bb");
    assertUnmodifiable(ContainerUtil.map((Iterable<String>)new ArrayList<>(Arrays.asList("a", "b")), s->s+s),"aa","bb");
    assertUnmodifiable(ContainerUtil.map(new ArrayList<>(Arrays.asList("a", "b")).iterator(), s->s+s),"aa","bb");
    assertUnmodifiable(ContainerUtil.map(new String[]{"a","b"}, s->s+s),"aa","bb");
    assertUnmodifiable(ContainerUtil.map2LinkedSet(new ArrayList<>(Arrays.asList("a", "b")), t->t+t),"aa","bb");
    assertUnmodifiable(ContainerUtil.map2Map(List.of("a", "b"), s-> Pair.create(s, s)),"a","a","b","b");
    assertUnmodifiable(ContainerUtil.map2Map(List.of(Pair.create("a", "b"), Pair.create("c", "e"))),"a","b","c","e");
    assertUnmodifiable(ContainerUtil.map2Map(new String[]{"a", "b"}, s-> Pair.create(s, s)),"a","a","b","b");
    assertUnmodifiable(ContainerUtil.map2MapNotNull(List.of("a", "b"), s-> Pair.create(s, s)),"a","a","b","b");
    assertUnmodifiable(ContainerUtil.map2MapNotNull(new String[]{"a", "b"}, s-> Pair.create(s, s)),"a","a","b","b");
    assertUnmodifiable(ContainerUtil.map2Set(new ArrayList<>(Arrays.asList("a", "b")), t->t),"a","b");
    assertUnmodifiable(ContainerUtil.map2Set(new String[]{"a","b"}, t->t),"a","b");
    assertUnmodifiable(ContainerUtil.map2Set(new String[]{"a","b"}, t->t+t),"bb","aa");
    assertUnmodifiable(ContainerUtil.map2SetNotNull(new ArrayList<>(Arrays.asList("a", "b")), t->t),"a","b");
    assertUnmodifiable(ContainerUtil.mapNotNull(new ArrayList<>(Arrays.asList("a", "b")), s->s+s),"aa","bb");
    assertUnmodifiable(ContainerUtil.mapNotNull((Iterable<String>)new ArrayList<>(Arrays.asList("a", "b")), s->s),"a","b");
    assertUnmodifiable(ContainerUtil.mapNotNull(new String[]{"a","b"}, s->s),"a","b");
    assertUnmodifiable(ContainerUtil.newMapFromKeys(Arrays.asList("a", "b").iterator(), k->k+k),"a","aa","b","bb");
    assertUnmodifiable(ContainerUtil.newMapFromValues(Arrays.asList("a", "b").iterator(), k->k),"a","a","b","b");
    assertUnmodifiable(ContainerUtil.notNullize(new HashSet<>(Arrays.asList("a", "b"))),"a","b");
    assertUnmodifiable(ContainerUtil.notNullize(new ArrayList<>(Arrays.asList("a", "b"))),"a","b");
    assertUnmodifiable(ContainerUtil.notNullize(new HashMap<>(Map.of("a", "b"))),"a","b");
    assertUnmodifiable(ContainerUtil.packNullables("a", "b"),"a","b");
    assertUnmodifiable(ContainerUtil.packNullables("a", null),"a");
    assertUnmodifiable(ContainerUtil.packNullables(null, null));
    assertUnmodifiable(ContainerUtil.packNullables(new Object[]{null}));
    assertUnmodifiable(ContainerUtil.prepend(new ArrayList<>(Arrays.asList("a", "b")), "c"),"c","a","b");
    assertUnmodifiable(ContainerUtil.reverse(new ArrayList<>(Arrays.asList("a", "b"))),"b","a");
    assertUnmodifiable(ContainerUtil.skipNulls(new ArrayList<>(Arrays.asList(1, 2))),1,2);
    assertUnmodifiable(ContainerUtil.skipNulls(new ArrayList<>(Arrays.asList(1, 2, null))),1,2);
    assertUnmodifiable(ContainerUtil.sorted(new ArrayList<>(Arrays.asList(1, 2))),1,2);
    assertUnmodifiable(ContainerUtil.sorted(new ArrayList<>(Arrays.asList(2, 1))),1,2);
    assertUnmodifiable(ContainerUtil.sorted(new ArrayList<>(Arrays.asList(1, 2)), Comparator.comparingInt(t -> t.hashCode())),1,2);
    assertUnmodifiable(ContainerUtil.sorted(new ArrayList<>(Arrays.asList(2, 1)), Comparator.comparingInt(t -> t.hashCode())),1,2);
    assertUnmodifiable(ContainerUtil.sorted((Iterable<Integer>)new ArrayList<>(Arrays.asList(1, 2)), Comparator.comparingInt(t -> t.hashCode())),1,2);
    assertUnmodifiable(ContainerUtil.subArrayAsList(new String[]{"a","b"}, 0, 1), "a");
    assertUnmodifiable(ContainerUtil.toList(new StringTokenizer("xxx")),"xxx");
    assertUnmodifiable(ContainerUtil.toList(new StringTokenizer("xxx yyy")),"xxx", "yyy");
    assertUnmodifiable(ContainerUtil.union(new HashSet<>(Arrays.asList("a", "b")), new HashSet<>(Arrays.asList("a", "b"))),"a","b");
    assertUnmodifiable(ContainerUtil.union(new ArrayList<>(Arrays.asList("a", "b")), new ArrayList<>(Arrays.asList("a", "b"))),"a","b");
    assertUnmodifiable(ContainerUtil.union(new HashMap<>(Map.of("a", "b")), new HashMap<>(Map.of("a", "b"))),"a","b");
    assertUnmodifiable(ContainerUtil.unmodifiableOrEmptyList(new ArrayList<>(Arrays.asList("a", "b"))),"a","b");
    assertUnmodifiable(ContainerUtil.unmodifiableOrEmptySet(new HashSet<>(Arrays.asList("a", "b"))),"a","b");
    assertUnmodifiable(ContainerUtil.unmodifiableOrEmptyMap(new HashMap<>(Map.of("a", "b"))),"a","b");
    assertUnmodifiable(ContainerUtil.remove(List.of("x","y"), 0),"y");
    assertUnmodifiable(ContainerUtil.remove(List.of("x","y"), "x"),"y");
    assertUnmodifiable(ContainerUtil.remove(List.of("x","y"), "z"),"x","y");
  }

  private static <K, V> void assertUnmodifiable(Map<K, V> map, Object... expectedPairs) {
    Map<Object, Object> expectedMap = ContainerUtil.map2Map(IntStream.range(0, expectedPairs.length / 2).mapToObj(i -> Pair.create(expectedPairs[2 * i], expectedPairs[2 * i + 1])).toList());
    assertEquals(expectedMap, map);
    // for some reason Collections.emptyMap() does not throw for some noop modifications
    if (map != Collections.emptyMap()) {
      assertThrowsUOE(map, ()->map.clear());
      assertThrowsUOE(map, ()->map.putAll(new HashMap<>(map)));
      assertThrowsUOE(map, ()->map.remove(null));
      assertThrowsUOE(map, ()->map.remove(null, null));
      assertThrowsUOE(map, ()->map.replaceAll((_, _)->null));
      assertThrowsUOE(map, ()->map.merge(null, map.values().iterator().next(), (_, _)->null));
      assertThrowsUOE(map, ()->map.merge(map.keySet().iterator().next(), map.values().iterator().next(), (_, _)->null));
      //noinspection RedundantCollectionOperation
      assertThrowsUOE(map, ()-> map.keySet().clear());
      //noinspection RedundantCollectionOperation
      assertThrowsUOE(map, ()-> map.values().clear());
      //noinspection RedundantCollectionOperation
      assertThrowsUOE(map, ()-> map.entrySet().clear());
      //noinspection RedundantCollectionOperation
      assertThrowsUOE(map, ()-> map.keySet().remove(map.keySet().iterator().next()));
      assertThrowsUOE(map, ()-> map.values().remove(map.values().iterator().next()));
      assertThrowsUOE(map, ()-> {
        Iterator<Map.Entry<K, V>> iterator = map.entrySet().iterator();
        iterator.next();
        iterator.remove();
      });
    }
    //noinspection DataFlowIssue
    assertThrowsUOE(map, ()->map.put(null, null));
    //noinspection DataFlowIssue
    assertThrowsUOE(map, ()->map.putIfAbsent(null, null));
    assertThrowsUOE(map, ()->map.computeIfAbsent(null, _->null));
    assertThrowsUOE(map, ()->map.compute(null, (_, _)->null));
    assertThrowsUOE(map, ()->map.computeIfPresent(null, (_, _)->null));
    assertThrowsUOE(map, ()->map.computeIfAbsent(null, _->null));
    //noinspection DataFlowIssue
    assertThrowsUOE(map, ()->map.replace(null, null));
    //noinspection DataFlowIssue
    assertThrowsUOE(map, ()->map.replace(null, null, null));
    //noinspection DataFlowIssue
    assertThrowsUOE(map, ()->map.merge(null, null, (_, _)->null));
  }

  private static void assertThrowsUOE(Collection<?> collection, Executable runnable) {
    int sizeBefore = collection.size();
    assertThrows(UnsupportedOperationException.class, runnable);
    assertEquals(sizeBefore, collection.size());
  }

  private static void assertThrowsUOE(@NotNull Map<?, ?> collection, Executable runnable) {
    int sizeBefore = collection.size();
    assertThrows(UnsupportedOperationException.class, runnable);
    assertEquals(sizeBefore, collection.size());
  }

  @SafeVarargs
  private static <T> void assertUnmodifiable(Collection<T> collection, T... expected) {
    if (collection instanceof SequencedCollection) {
      assertEquals(Arrays.asList(expected), new ArrayList<>(collection));
    }
    else {
      assertEquals(Set.of(expected), new HashSet<>(collection));
    }
    //noinspection SizeReplaceableByIsEmpty
    assertEquals(collection.size() ==0, collection.isEmpty());
    assertThrowsUOE(collection, ()->collection.add(null));
    assertThrowsUOE(collection, ()->collection.add(collection.isEmpty() ? null : collection.iterator().next()));
    assertThrowsUOE(collection, ()->collection.addAll(Arrays.asList(null, null)));
    assertThrowsUOE(collection, ()->collection.clear());
    if (!collection.isEmpty()) {
      assertThrowsUOE(collection, () -> {
        Iterator<T> iterator = collection.iterator();
        iterator.next();
        iterator.remove();
      });
    }
    assertThrowsUOE(collection, ()->collection.remove(collection.isEmpty() ? null : collection.iterator().next()));
    assertThrowsUOE(collection, ()->collection.removeAll(new ArrayList<>(collection)));
    assertThrowsUOE(collection, ()->collection.removeIf(_->true));
    assertThrowsUOE(collection, ()->collection.retainAll(Collections.<T>emptyList()));
    assertThrowsUOE(collection, ()->collection.retainAll(Arrays.<T>asList(null, null)));
    if (collection instanceof List<T> list) {
      //noinspection SequencedCollectionMethodCanBeUsed
      assertThrowsUOE(collection, ()->list.add(0, null));
      assertThrowsUOE(collection, ()->list.addAll(0, new ArrayList<>(collection)));
      if (!list.isEmpty()) {
        assertThrowsUOE(collection, ()->{
          ListIterator<T> iterator = list.listIterator();
          iterator.next();
          iterator.remove();
          iterator.add(collection.isEmpty() ? null : collection.iterator().next());
          iterator.set(collection.isEmpty() ? null : collection.iterator().next());
        });
      }
      if (list.getClass() != Collections.singletonList(1).getClass()) { //Collections.singletonList() does not throw for some reason
        assertThrowsUOE(collection, ()->list.sort(null));
      }
      assertThrowsUOE(collection, ()->list.replaceAll(t->t));
      assertThrowsUOE(collection, ()->list.set(0, null));
    }
  }

  @Test
  public void testRemove() {
    assertEquals(List.of("y"), ContainerUtil.remove(List.of("x","y"), 0));
    assertEquals(List.of("y"), ContainerUtil.remove(List.of("x","y"), "x"));
    assertEquals(List.of("x","y"), ContainerUtil.remove(List.of("x","y"), "z"));
    assertEquals(List.of(), ContainerUtil.remove(List.of(), "z"));
    assertEquals(List.of("x","z"), ContainerUtil.remove(List.of("x","y", "z"), "y"));
    assertEquals(List.of("y","z"), ContainerUtil.remove(List.of("x","y", "z"), "x"));
    assertEquals(List.of("x","y"), ContainerUtil.remove(List.of("x","y", "z"), "z"));
  }
}
