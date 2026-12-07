package fleet.fastutil.test

import fleet.fastutil.ints.IntArrayList
import fleet.fastutil.ints.contains
import fleet.fastutil.ints.indices
import fleet.fastutil.ints.pop
import org.quicktheories.QuickTheory
import org.quicktheories.generators.SourceDSL.integers
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class IntArrayListPropertyBasedTest {
  @Test
  fun testGetNonExistingElement() {
    QuickTheory.qt()
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(integers().between(-100_000, 100_000))
      .checkAssert {
        val myList = IntArrayList()
        val stdList = ArrayList<Int>()

        val exception1 = assertFailsWith<IndexOutOfBoundsException> { myList[it] }
        val exception2 = assertFailsWith<IndexOutOfBoundsException> { stdList[it] }

        assertEquals(exception2::class, exception1::class)
        assertEquals(exception2.message, exception1.message)
      }
  }

  @Test
  fun testContains() {
    QuickTheory.qt()
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(integers().between(0, 500_000), integers().all())
      .check { size, elem ->
        val myList = IntArrayList()
        val stdList = ArrayList<Int>()
        val range = -size..size
        for (i in range) {
          stdList.add(i)
          myList.add(i)
        }
        myList.contains(elem) == stdList.contains(elem)
      }
  }

  @Test
  fun testEquals() {
    QuickTheory.qt()
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(integers().between(0, 500_000))
      .check { size ->
        val l1 = IntArrayList()
        val l2 = IntArrayList()
        val range = -size..size
        for (i in range) {
          l1.add(i)
          l2.add(i)
        }
        l1 == l2
      }
  }

  @Test
  fun testHashCode() {
    QuickTheory.qt()
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(integers().between(0, 500_000))
      .check { size ->
        val l1 = IntArrayList()
        val l2 = IntArrayList()
        val range = -size..size
        for (i in range) {
          l1.add(i)
          l2.add(i)
        }
        l1.hashCode() == l2.hashCode()
      }
  }

  @Test
  fun testIteration() {
    QuickTheory.qt()
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(integers().between(0, 1_000_000))
      .check { size ->
        val myList = IntArrayList()
        val stdList = ArrayList<Int>()
        val range = -size..size

        // Populate both lists
        for (i in range) {
          stdList.add(i)
          myList.add(i)
        }

        var curIndex = myList.indices.first
        val iter = stdList.iterator()
        while (curIndex < myList.size) {
          if (iter.next() != myList[curIndex++]) return@check false
        }
        !iter.hasNext() && curIndex == myList.size
      }
  }

  @Test
  fun testAddElement() {
    QuickTheory.qt()
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(integers().between(0, 500_000))
      .check {
        val myList = IntArrayList()
        val stdList = ArrayList<Int>()
        val range = -it..it
        for (i in range) {
          stdList.add(i)
          myList.add(i)
        }
        listsEqual(myList, stdList)
      }
  }

  @Test
  fun testPop() {
    QuickTheory.qt()
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(integers().between(0, 500_000))
      .check {
        val myList = IntArrayList()
        val stdList = ArrayList<Int>()
        val range = -it..it
        for (i in range) {
          stdList.add(i)
          myList.add(i)
        }
        if (myList.pop() != stdList.removeAt(stdList.size - 1)) return@check false
        listsEqual(myList, stdList)
      }
  }

  @Test
  fun testClear() {
    QuickTheory.qt()
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(integers().between(0, 100_000))
      .check {
        val myList = IntArrayList()
        val stdList = ArrayList<Int>()
        val range = -it..it
        for (i in range) {
          stdList.add(i)
          myList.add(i)
        }
        stdList.clear()
        myList.clear()
        listsEqual(myList, stdList)
      }
  }

  @Test
  fun testSort() {
    QuickTheory.qt()
      .withTestingTime(10, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(integers().between(0, 100_000))
      .check {
        val myList = IntArrayList()
        val stdList = ArrayList<Int>()
        val range = -it..it
        for (i in range) {
          stdList.add(i)
          myList.add(i)
        }
        stdList.sort()
        myList.sort()
        listsEqual(myList, stdList)
      }
  }

  @Test
  fun testSetElement() {
    QuickTheory.qt()
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(integers().between(1, 500_000), integers().between(0, 999_999), integers().all())
      .check { size, setIndex, value ->
        val myList = IntArrayList()
        val stdList = ArrayList<Int>()
        val setAt = min(setIndex, size * 2 - 1)
        val range = -size..size
        for (i in range) {
          stdList.add(i)
          myList.add(i)
        }
        stdList[setAt] = value
        myList[setAt] = value
        listsEqual(myList, stdList)
      }
  }

  @Test
  fun testRemoveElement() {
    QuickTheory.qt()
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(integers().between(1, 500_000), integers().between(0, 199_999))
      .check { size, removeIndex ->
        val myList = IntArrayList()
        val stdList = ArrayList<Int>()
        val removeAt = min(removeIndex, size * 2 - 1)
        val range = -size..size
        for (i in range) {
          stdList.add(i)
          myList.add(i)
        }
        assertEquals(stdList.removeAt(removeAt), myList.removeAt(removeAt))
        listsEqual(myList, stdList)
      }
  }

  private fun listsEqual(l1: IntArrayList, l2: List<Int>): Boolean {
    if (l1.size != l2.size) return false
    for (i in 0 until l1.size) {
      if (l1[i] != l2[i]) return false
    }
    return true
  }
}
