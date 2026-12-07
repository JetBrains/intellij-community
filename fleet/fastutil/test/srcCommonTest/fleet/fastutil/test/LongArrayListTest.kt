package fleet.fastutil.test

import fleet.fastutil.longs.LongArrayList
import fleet.fastutil.longs.LongArrayList.Companion.DEFAULT_INITIAL_CAPACITY
import fleet.fastutil.longs.LongArrayList.Companion.wrap
import fleet.fastutil.longs.LongArrays
import fleet.fastutil.longs.addElements
import fleet.fastutil.longs.forEach
import fleet.fastutil.longs.isEmpty
import fleet.fastutil.longs.removeIf
import fleet.fastutil.longs.sum
import fleet.fastutil.longs.toArray
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue


class LongArrayListTest {
  // Tests copied from FastUtil library
  @Test
  fun testDefaultConstructors() {
    var l = LongArrayList()
    (0 until DEFAULT_INITIAL_CAPACITY + 2).forEach { _ ->
      l.add(0)
    }

    l = LongArrayList()
    l.addElements(
      0,
      LongArray(DEFAULT_INITIAL_CAPACITY),
      0,
      DEFAULT_INITIAL_CAPACITY
    )

    l = LongArrayList()
    l.addElements(
      0,
      LongArray(2 * DEFAULT_INITIAL_CAPACITY),
      0,
      2 * DEFAULT_INITIAL_CAPACITY
    )

    l = LongArrayList(0)
    (0 until DEFAULT_INITIAL_CAPACITY + 2).forEach { _ ->
      l.add(0)
    }

    l = LongArrayList(0)
    l.addElements(
      0,
      LongArray(DEFAULT_INITIAL_CAPACITY),
      0,
      DEFAULT_INITIAL_CAPACITY
    )

    l = LongArrayList(0)
    l.addElements(
      0,
      LongArray(2 * DEFAULT_INITIAL_CAPACITY),
      0,
      2 * DEFAULT_INITIAL_CAPACITY
    )

    l =
      LongArrayList(2 * DEFAULT_INITIAL_CAPACITY)
    (0 until 3 * DEFAULT_INITIAL_CAPACITY).forEach { _ ->
      l.add(0)
    }

    l =
      LongArrayList(2 * DEFAULT_INITIAL_CAPACITY)
    l.addElements(0, LongArray(3 * DEFAULT_INITIAL_CAPACITY))

    l =
      LongArrayList(2 * DEFAULT_INITIAL_CAPACITY)
    l.addElements(0, LongArray(3 * DEFAULT_INITIAL_CAPACITY))

    // Test lazy allocation
    l = LongArrayList()
    l.ensureCapacity(1)
    assertSame(LongArrays.DEFAULT_EMPTY_ARRAY, l.elements())
    l.ensureCapacity(4)
    assertSame(LongArrays.DEFAULT_EMPTY_ARRAY, l.elements())

    l = LongArrayList()
    l.ensureCapacity(1000000)
    assertNotSame(LongArrays.DEFAULT_EMPTY_ARRAY, l.elements())
    assertEquals(1000000, l.elements().size.toLong())

    l = LongArrayList(0)
    l.ensureCapacity(1)
    assertNotSame(LongArrays.DEFAULT_EMPTY_ARRAY, l.elements())

    l = LongArrayList(0)
    l.ensureCapacity(1)
    assertNotSame(LongArrays.DEFAULT_EMPTY_ARRAY, l.elements())
    l.ensureCapacity(1)
  }

  @Test
  fun testSizeOnDefaultInstance() {
    val l = LongArrayList()
    l.resize(100)
  }

  @Test
  fun testEquals_AnotherArrayList() {
    val baseList = LongArrayList.of(2, 380, 1297)
    assertEquals(LongArrayList.of(2, 380, 1297), baseList)
    assertNotEquals(LongArrayList.of(42, 420, 1337), baseList)
  }

  @Test
  fun testCompareTo_AnotherArrayList() {
    val baseList = LongArrayList.of(2, 380, 1297)
    val lessThenList = LongArrayList.of(2, 365, 1297)
    val greaterThenList = LongArrayList.of(2, 380, 1300)
    val lessBecauseItIsSmaller = LongArrayList.of(2, 380)
    val greaterBecauseItIsLarger = LongArrayList.of(2, 380, 1297, 1)
    val equalList = LongArrayList.of(2, 380, 1297)
    assertTrue(baseList > lessThenList)
    assertTrue(baseList < greaterThenList)
    assertTrue(baseList > lessBecauseItIsSmaller)
    assertTrue(baseList < greaterBecauseItIsLarger)
    assertEquals(baseList.compareTo(equalList), 0)
  }

  @Test
  fun testForEach() {
    val l = LongArrayList.of(1, 2, 3, 4, 5, 6)
    // A hackish loop testing forEach, in real code you would use intStream to compute the sum.
    val forEachSum = LongArray(1)
    l.forEach{ i: Long -> forEachSum[0] += i }
    val realSum = l.sum()
    assertEquals(realSum, forEachSum[0])
  }

  @Test
  fun testRemoveIf() {
    val l = LongArrayList.of(1, 2, 3, 4, 5, 6)
    l.removeIf{ i: Long -> i % 2 == 0L }
    assertEquals(LongArrayList.of(1, 3, 5), l)
  }

  @Test
  fun testOf() {
    val l = LongArrayList.of(0, 1, 2)
    assertEquals(wrap(longArrayOf(0, 1, 2)), l)
  }

  @Test
  fun testOfEmpty() {
    val l = LongArrayList.of()
    assertTrue(l.isEmpty())
  }

  @Test
  fun testOfSingleton() {
    val l = LongArrayList.of(0)
    assertEquals(wrap(longArrayOf(0)), l)
  }

  @Test
  fun testCompareTo() {
    val l1 = LongArrayList.of(-3, -2, -1, 0, 1, 2, 3)
    val l2 = listOf(-3L, -2L, -1L, 0L, 1L, 2L, 3L)
    assertContentEquals(l1.toArray(), l2.toLongArray())
  }


  @Test
  fun testZeroLengthToArray() {
    assertEquals(0, LongArrayList().toArray().size)
  }
}