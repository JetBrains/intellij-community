package fleet.fastutil.test

import fleet.fastutil.Hash
import fleet.fastutil.ints.IntList
import fleet.fastutil.ints.IntOpenHashSet
import fleet.fastutil.ints.forEach
import fleet.fastutil.ints.isEmpty
import kotlin.test.DefaultAsserter.assertTrue
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IntOpenHashSetTest {
  // FastUtil tests
  @Test
  fun testEqualsSameType() {
    val s = IntOpenHashSet(IntList.of(1, 2, 3))
    assertEquals(s, IntOpenHashSet(IntList.of(1, 2, 3)))
  }


  @Test
  fun testInfiniteLoop1() {
    val set = IntOpenHashSet()
    set.add(1)
    set.add(2)
    set.add(3)
    set.trim(1)
  }

  @Test
  fun testSmallExpectedValuesWeirdLoadFactors() {
    (0..4).forEach { _ ->
      for (loadFactor in floatArrayOf(Float.MIN_VALUE, .25f, .5f, .75f, 0.9999999f)) {
        val s = IntOpenHashSet(0, loadFactor)
        assertTrue(s.add(2))
        assertTrue(s.add(3))
        assertFalse(s.add(2))
        assertFalse(s.add(3))
      }
    }
  }

  @Test
  fun testRemove() {
    val s = IntOpenHashSet(Hash.DEFAULT_INITIAL_SIZE)
    for (i in 0..99) assertTrue(s.add(i))
    for (i in 0..99) assertFalse(s.remove(100 + i))
    for (i in 50..149) assertTrue((i % 100).toString(), s.remove(i % 100))
  }

  @Test
  fun testRemove0() {
    var s = IntOpenHashSet(Hash.DEFAULT_INITIAL_SIZE)
    for (i in -1..1) assertTrue(s.add(i))
    assertTrue(s.remove(0))
    var iterator = s.values
    val z = IntOpenHashSet()
    z.add(iterator.next())
    z.add(iterator.next())
    assertFalse(iterator.hasNext())
    assertEquals(IntOpenHashSet(IntList.of(-1, 1)), z)

    s = IntOpenHashSet(Hash.DEFAULT_INITIAL_SIZE)
    for (i in -1..1) assertTrue(s.add(i))
    iterator = s.values
    while (iterator.hasNext()) if (iterator.next() == 0) iterator.remove()

    assertFalse(s.contains(0))

    iterator = s.values
    val content = IntArray(2)
    content[0] = iterator.next()
    content[1] = iterator.next()
    assertFalse(iterator.hasNext())
    content.sort()
    assertContentEquals(intArrayOf(-1, 1), content)
  }

  @Test
  fun testOf() {
    val s = IntOpenHashSet.of(0, 1, 2)
    assertEquals(IntOpenHashSet(IntList.of(0, 1, 2)), s)
  }

  @Test
  fun testOfEmpty() {
    val s = IntOpenHashSet.of()
    assertTrue(s.isEmpty())
  }

  @Test
  fun testOfSingleton() {
    val s = IntOpenHashSet.of(0)
    assertEquals(IntOpenHashSet(IntList.of(0)), s)
  }


  @Test
  fun testForEach() {
    val s = IntOpenHashSet()
    for (i in 0..99) s.add(i)
    val c = IntArray(1)
    s.forEach { x: Int -> c[0] += x }
    assertEquals(((100 * 99) / 2).toLong(), c[0].toLong())
  }

  @Test
  fun testOfDuplicateThrows() {
    assertFailsWith<IllegalArgumentException> {
      IntOpenHashSet.of(0, 0)
    }
  }
}