package fleet.fastutil.test

import fleet.fastutil.Hash
import fleet.fastutil.longs.LongList
import fleet.fastutil.longs.LongOpenHashSet
import fleet.fastutil.longs.forEach
import fleet.fastutil.longs.isEmpty
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LongOpenHashSetTest {
  // FastUtil tests
  @Test
  fun testEqualsSameType() {
    val s = LongOpenHashSet(LongList.of(1, 2, 3))
    assertEquals(s, LongOpenHashSet(LongList.of(1, 2, 3)))
  }


  @Test
  fun testInfiniteLoop1() {
    val set = LongOpenHashSet()
    set.add(1)
    set.add(2)
    set.add(3)
    set.trim(1)
  }

  @Test
  fun testSmallExpectedValuesWeirdLoadFactors() {
    (0..4).forEach { _ ->
      for (loadFactor in floatArrayOf(Float.MIN_VALUE, .25f, .5f, .75f, 0.9999999f)) {
        val s = LongOpenHashSet(0, loadFactor)
        assertTrue(s.add(2))
        assertTrue(s.add(3))
        assertFalse(s.add(2))
        assertFalse(s.add(3))
      }
    }
  }

  @Test
  fun testRemove() {
    val s = LongOpenHashSet(Hash.DEFAULT_INITIAL_SIZE)
    for (i in 0L..99L) assertTrue(s.add(i))
    for (i in 0L..99L) assertFalse(s.remove(100 + i))
    for (i in 50L..149L) assertTrue(message = (i % 100).toString(), actual = s.remove(i % 100))
  }

  @Test
  fun testRemove0() {
    var s = LongOpenHashSet(Hash.DEFAULT_INITIAL_SIZE)
    for (i in -1L..1L) assertTrue(s.add(i))
    assertTrue(s.remove(0))
    var iterator = s.values
    val z = LongOpenHashSet()
    z.add(iterator.next())
    z.add(iterator.next())
    assertFalse(iterator.hasNext())
    assertEquals(LongOpenHashSet(LongList.of(-1, 1)), z)

    s = LongOpenHashSet(Hash.DEFAULT_INITIAL_SIZE)
    for (i in -1L..1L) assertTrue(s.add(i))
    iterator = s.values
    while (iterator.hasNext()) if (iterator.next() == 0L) iterator.remove()

    assertFalse(s.contains(0))

    iterator = s.values
    val content = LongArray(2)
    content[0] = iterator.next()
    content[1] = iterator.next()
    assertFalse(iterator.hasNext())
    content.sort()
    assertContentEquals(longArrayOf(-1, 1), content)
  }

  @Test
  fun testOf() {
    val s = LongOpenHashSet.of(0, 1, 2)
    assertEquals(LongOpenHashSet(LongList.of(0, 1, 2)), s)
  }

  @Test
  fun testOfEmpty() {
    val s = LongOpenHashSet.of()
    assertTrue(s.isEmpty())
  }

  @Test
  fun testOfSingleton() {
    val s = LongOpenHashSet.of(0)
    assertEquals(LongOpenHashSet(LongList.of(0)), s)
  }


  @Test
  fun testForEach() {
    val s = LongOpenHashSet()
    for (i in 0L..99L) s.add(i)
    val c = LongArray(1)
    s.forEach { x: Long -> c[0] += x }
    assertEquals(((100 * 99) / 2).toLong(), c[0])
  }

  @Test
  fun testOfDuplicateThrows() {
    assertFailsWith<IllegalArgumentException> {
      LongOpenHashSet.of(0, 0)
    }
  }
}