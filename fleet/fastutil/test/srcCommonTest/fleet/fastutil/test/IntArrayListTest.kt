package fleet.fastutil.test

import fleet.fastutil.ints.IntArrayList
import fleet.fastutil.ints.IntArrayList.Companion.DEFAULT_INITIAL_CAPACITY
import fleet.fastutil.ints.IntArrays
import fleet.fastutil.ints.addElements
import fleet.fastutil.ints.forEach
import fleet.fastutil.ints.isEmpty
import fleet.fastutil.ints.removeIf
import fleet.fastutil.ints.sum
import fleet.fastutil.ints.toArray
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

class IntArrayListTest {
  @Test
  fun testDefaultConstructors() {
    var l = IntArrayList()
    (0 until DEFAULT_INITIAL_CAPACITY + 2).forEach { _ ->
      l.add(0)
    }

    l = IntArrayList()
    l.addElements(
      0,
      IntArray(DEFAULT_INITIAL_CAPACITY),
      0,
      DEFAULT_INITIAL_CAPACITY
    )

    l = IntArrayList()
    l.addElements(
      0,
      IntArray(2 * DEFAULT_INITIAL_CAPACITY),
      0,
      2 * DEFAULT_INITIAL_CAPACITY
    )

    l = IntArrayList(0)
    (0 until DEFAULT_INITIAL_CAPACITY + 2).forEach { _ ->
      l.add(0)
    }

    l = IntArrayList(0)
    l.addElements(
      0,
      IntArray(DEFAULT_INITIAL_CAPACITY),
      0,
      DEFAULT_INITIAL_CAPACITY
    )

    l = IntArrayList(0)
    l.addElements(
      0,
      IntArray(2 * DEFAULT_INITIAL_CAPACITY),
      0,
      2 * DEFAULT_INITIAL_CAPACITY
    )

    l =
      IntArrayList(2 * DEFAULT_INITIAL_CAPACITY)
    (0 until 3 * DEFAULT_INITIAL_CAPACITY).forEach { _ ->
      l.add(0)
    }

    l =
      IntArrayList(2 * DEFAULT_INITIAL_CAPACITY)
    l.addElements(0, IntArray(3 * DEFAULT_INITIAL_CAPACITY))

    l =
      IntArrayList(2 * DEFAULT_INITIAL_CAPACITY)
    l.addElements(0, IntArray(3 * DEFAULT_INITIAL_CAPACITY))

    // Test lazy allocation
    l = IntArrayList()
    l.ensureCapacity(1)
    assertSame(IntArrays.DEFAULT_EMPTY_ARRAY, l.backingArray())
    l.ensureCapacity(4)
    assertSame(IntArrays.DEFAULT_EMPTY_ARRAY, l.backingArray())

    l = IntArrayList()
    l.ensureCapacity(1000000)
    assertNotSame(IntArrays.DEFAULT_EMPTY_ARRAY, l.backingArray())
    assertEquals(1000000, l.backingArray().size.toLong())

    l = IntArrayList(0)
    l.ensureCapacity(1)
    assertNotSame(IntArrays.DEFAULT_EMPTY_ARRAY, l.backingArray())

    l = IntArrayList(0)
    l.ensureCapacity(1)
    assertNotSame(IntArrays.DEFAULT_EMPTY_ARRAY, l.backingArray())
    l.ensureCapacity(1)
  }

  @Test
  fun testSizeOnDefaultInstance() {
    val l = IntArrayList()
    l.resize(100)
  }

  @Test
  fun testEquals_AnotherArrayList() {
    val baseList = IntArrayList.of(2, 380, 1297)
    assertEquals(IntArrayList.of(2, 380, 1297), baseList)
    assertNotEquals(IntArrayList.of(42, 420, 1337), baseList)
  }

  @Test
  fun testCompareTo_AnotherArrayList() {
    val baseList = IntArrayList.of(2, 380, 1297)
    val lessThenList = IntArrayList.of(2, 365, 1297)
    val greaterThenList = IntArrayList.of(2, 380, 1300)
    val lessBecauseItIsSmaller = IntArrayList.of(2, 380)
    val greaterBecauseItIsLarger = IntArrayList.of(2, 380, 1297, 1)
    val equalList = IntArrayList.of(2, 380, 1297)
    assertTrue(baseList > lessThenList)
    assertTrue(baseList < greaterThenList)
    assertTrue(baseList > lessBecauseItIsSmaller)
    assertTrue(baseList < greaterBecauseItIsLarger)
    assertEquals(baseList.compareTo(equalList), 0)
  }

  @Test
  fun testForEach() {
    val l = IntArrayList.of(1, 2, 3, 4, 5, 6)
    // A hackish loop testing forEach, in real code you would use intStream to compute the sum.
    val forEachSum = IntArray(1)
    l.forEach { i: Int -> forEachSum[0] += i }
    val realSum = l.sum()
    assertEquals(realSum.toLong(), forEachSum[0].toLong())
  }

  @Test
  fun testRemoveIf() {
    val l = IntArrayList.of(1, 2, 3, 4, 5, 6)
    l.removeIf { i: Int -> i % 2 == 0 }
    assertEquals(IntArrayList.of(1, 3, 5), l)
  }

  @Test
  fun testOf() {
    val l = IntArrayList.of(0, 1, 2)
    assertEquals(IntArrayList.wrap(intArrayOf(0, 1, 2)), l)
  }

  @Test
  fun testOfEmpty() {
    val l = IntArrayList.of()
    assertTrue(l.isEmpty())
  }

  @Test
  fun testOfSingleton() {
    val l = IntArrayList.of(0)
    assertEquals(IntArrayList.wrap(intArrayOf(0)), l)
  }

  @Test
  fun testCompareTo() {
    val l1 = IntArrayList.of(-3, -2, -1, 0, 1, 2, 3)
    val l2 = listOf(-3, -2, -1, 0, 1, 2, 3)
    assertContentEquals(l1.toArray(), l2.toIntArray())
  }


  @Test
  fun testZeroLengthToArray() {
    assertEquals(0, IntArrayList().toArray().size)
  }
}