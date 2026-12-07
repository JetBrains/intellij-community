package fleet.fastutil.test

import fleet.fastutil.ints.IntOpenHashSet
import fleet.fastutil.ints.toIntArray
import org.quicktheories.QuickTheory
import org.quicktheories.generators.SourceDSL.integers
import java.util.concurrent.TimeUnit
import kotlin.test.Test

class IntOpenHashSetPropertyBasedTest {
  private fun setsEqual(s1: IntOpenHashSet, s2: Set<Int>): Boolean {
    if (s1.size != s2.size) return false
    return s2.containsAll(s1.toIntArray().toSet())
  }

  @Test
  fun testAddElement() {
    QuickTheory.qt()
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(integers().between(0, 1_000_000))
      .check {
        val mySet = IntOpenHashSet()
        val stdSet = mutableSetOf<Int>()
        val range = -it..it
        for (i in range) {
          mySet.add(i)
          stdSet.add(i)
        }
        setsEqual(mySet, stdSet)
      }
  }

  @Test
  fun testContains() {
    QuickTheory.qt()
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(integers().between(0, 1_000_000), integers().all())
      .check { size, elem ->
        val mySet = IntOpenHashSet()
        val stdSet = mutableSetOf<Int>()
        val range = -size..size
        for (i in range) {
          stdSet.add(i)
          mySet.add(i)
        }
        mySet.contains(elem) == stdSet.contains(elem)
      }
  }


  @Test
  fun testEquals() {
    QuickTheory.qt()
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(integers().between(0, 500_000))
      .check { size ->
        val l1 = IntOpenHashSet()
        val l2 = IntOpenHashSet()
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
        val l1 = IntOpenHashSet()
        val l2 = IntOpenHashSet()
        val range = -size..size
        for (i in range) {
          l1.add(i)
          l2.add(i)
        }
        l1.hashCode() == l2.hashCode()
      }
  }

  @Test
  fun testRemoveElement() {
    QuickTheory.qt()
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(integers().between(0, 1_000_000), integers().all())
      .check { size, removeElement ->
        val mySet = IntOpenHashSet()
        val stdSet = mutableSetOf<Int>()
        val range = -size..size
        for (i in range) {
          mySet.add(i)
          stdSet.add(i)
        }
        if (mySet.remove(removeElement) != stdSet.remove(removeElement)) return@check false
        setsEqual(mySet, stdSet)
      }
  }
}
