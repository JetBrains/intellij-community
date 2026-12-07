package fleet.fastutil.test

import fleet.fastutil.ints.Int2ObjectOpenHashMap
import fleet.fastutil.ints.IntMap
import fleet.fastutil.ints.filterNot
import org.quicktheories.QuickTheory
import org.quicktheories.generators.SourceDSL
import java.util.concurrent.TimeUnit
import kotlin.test.Test

class Int2ObjectOpenHashMapPropertyBasedTest {

  private val SEED_VALUE = 29678088851250

  private fun <V> mapsEqual(m1: IntMap<V>, m2: Map<Int, V>): Boolean {
    if (m1.size != m2.size) return false
    for (key in m2.keys) {
      if (m1[key] != m2[key]) return false
    }
    return true
  }

  @Test
  fun testPut() {
    QuickTheory.qt()
      .withFixedSeed(SEED_VALUE)
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(SourceDSL.integers().between(0, 1_000_000))
      .check {
        val myMap = Int2ObjectOpenHashMap<String>()
        val stdMap = mutableMapOf<Int, String>()
        val range = -it..it
        for (i in range) {
          myMap.put(i, i.toString())
          stdMap[i] = i.toString()
        }
        mapsEqual(myMap, stdMap)
      }
  }

  @Test
  fun testEquals() {
    QuickTheory.qt()
      .withFixedSeed(SEED_VALUE)
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(SourceDSL.integers().between(0, 100_000))
      .check {
        val m1 = Int2ObjectOpenHashMap<String>()
        val m2 = Int2ObjectOpenHashMap<String>()
        val range = it..it
        for (i in range) {
          m1.put(i, i.toString())
          m2.put(i, i.toString())
        }
        m1 == m2 && m2 == m1
      }
  }

  @Test
  fun testHashCode() {
    QuickTheory.qt()
      .withFixedSeed(SEED_VALUE)
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(SourceDSL.integers().between(0, 100_000))
      .check {
        val m1 = Int2ObjectOpenHashMap<String>()
        val m2 = Int2ObjectOpenHashMap<String>()
        val range = it..it
        for (i in range) {
          m1.put(i, i.toString())
          m2.put(i, i.toString())
        }
        m1.hashCode() == m2.hashCode()
      }
  }

  @Test
  fun testDelete() {
    QuickTheory.qt()
      .withFixedSeed(SEED_VALUE)
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(SourceDSL.integers().between(0, 1_000_000), SourceDSL.integers().all())
      .check { size, elem ->
        val myMap = Int2ObjectOpenHashMap<String>()
        val stdMap = mutableMapOf<Int, String>()
        val range = -size..size
        for (i in range) {
          myMap.put(i, i.toString())
          stdMap[i] = i.toString()
        }
        if (myMap.remove(elem) != stdMap.remove(elem)) return@check false
        mapsEqual(myMap, stdMap)
      }
  }

  @Test
  fun testGet() {
    QuickTheory.qt()
      .withFixedSeed(SEED_VALUE)
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(SourceDSL.integers().between(0, 1_000_000), SourceDSL.integers().all())
      .check { size, elemKey ->
        val myMap = Int2ObjectOpenHashMap<String>()
        val stdMap = mutableMapOf<Int, String>()
        val range = -size..size
        for (i in range) {
          myMap.put(i, i.toString())
          stdMap[i] = i.toString()
        }
        stdMap[elemKey] == myMap[elemKey]
      }
  }

  @Test
  fun testContainsKey() {
    QuickTheory.qt()
      .withFixedSeed(SEED_VALUE)
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(SourceDSL.integers().between(0, 1_000_000), SourceDSL.integers().all())
      .check { size, elemKey ->
        val myMap = Int2ObjectOpenHashMap<String>()
        val stdMap = mutableMapOf<Int, String>()
        val range = -size..size
        for (i in range) {
          myMap.put(i, i.toString())
          stdMap[i] = i.toString()
        }
        stdMap.containsKey(elemKey) == myMap.containsKey(elemKey)
      }
  }

  @Test
  fun testKeyIterator() {
    QuickTheory.qt()
      .withFixedSeed(SEED_VALUE)
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(SourceDSL.integers().between(0, 10_000))
      .check { size ->
        val myMap = Int2ObjectOpenHashMap<String>()
        val stdMap = mutableMapOf<Int, String>()
        val range = -size..size
        for (i in range) {
          myMap.put(i, i.toString())
          stdMap[i] = i.toString()
        }
        val myMapKeyIter = myMap.keys
        val myMapKeys = mutableListOf<Int>()
        val stdMapKeyIter = stdMap.keys.iterator()
        val stdMapKeys = mutableListOf<Int>()

        while (myMapKeyIter.hasNext()) {
          myMapKeys.add(myMapKeyIter.next())
          stdMapKeys.add(stdMapKeyIter.next())
        }
        if (myMapKeys.size != stdMapKeys.size) return@check false
        myMapKeys.containsAll(stdMapKeys)
      }
  }

  @Test
  fun testValueIterator() {
    QuickTheory.qt()
      .withFixedSeed(SEED_VALUE)
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(SourceDSL.integers().between(0, 10_000))
      .check { size ->
        val myMap = Int2ObjectOpenHashMap<String>()
        val stdMap = mutableMapOf<Int, String>()
        val range = -size..size
        for (i in range) {
          myMap.put(i, i.toString())
          stdMap[i] = i.toString()
        }
        val myMapValueIter = myMap.values
        val myMapValues = mutableListOf<String>()
        val stdMapValueIter = stdMap.values.iterator()
        val stdMapValues = mutableListOf<String>()

        while (myMapValueIter.hasNext()) {
          myMapValues.add(myMapValueIter.next())
          stdMapValues.add(stdMapValueIter.next())
        }
        if (myMapValues.size != stdMapValues.size) return@check false
        myMapValues.containsAll(stdMapValues)
      }
  }

  @Test
  fun testFilterNot() {
    val myFilter = { k: Int, _: String -> k % 3 == 0 }
    QuickTheory.qt()
      .withFixedSeed(SEED_VALUE)
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(SourceDSL.integers().between(0, 1_000_000))
      .check { size ->
        val myMap = Int2ObjectOpenHashMap<String>()
        val stdMap = mutableMapOf<Int, String>()
        val range = -size..size
        for (i in range) {
          myMap.put(i, i.toString())
          stdMap[i] = i.toString()
        }
        myMap.filterNot {myFilter(it.key, it.value)} ==  stdMap.filterNot {myFilter(it.key, it.value)}
      }
  }
}