package fleet.fastutil.test

import fleet.fastutil.longs.Long2ObjectOpenHashMap
import fleet.fastutil.longs.LongMap
import fleet.fastutil.longs.filterNot
import org.quicktheories.QuickTheory
import org.quicktheories.generators.SourceDSL
import java.util.concurrent.TimeUnit
import kotlin.test.Test

class Long2ObjectOpenHashMapPropertyBasedTest {

  private fun <V> mapsEqual(m1: LongMap<V>, m2: Map<Long, V>): Boolean {
    if (m1.size != m2.size) return false
    for (key in m2.keys) {
      if (m1[key] != m2[key]) return false
    }
    return true
  }

  @Test
  fun testPut() {
    QuickTheory.qt()
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(SourceDSL.longs().between(0, 1_000_000))
      .check {
        val myMap = Long2ObjectOpenHashMap<String>()
        val stdMap = mutableMapOf<Long, String>()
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
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(SourceDSL.longs().between(0, 100_000))
      .check {
        val m1 = Long2ObjectOpenHashMap<String>()
        val m2 = Long2ObjectOpenHashMap<String>()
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
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(SourceDSL.longs().between(0, 100_000))
      .check {
        val m1 = Long2ObjectOpenHashMap<String>()
        val m2 = Long2ObjectOpenHashMap<String>()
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
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(SourceDSL.longs().between(0, 1_000_000), SourceDSL.longs().all())
      .check { size, elem ->
        val myMap = Long2ObjectOpenHashMap<String>()
        val stdMap = mutableMapOf<Long, String>()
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
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(SourceDSL.longs().between(0, 1_000_000), SourceDSL.longs().all())
      .check { size, elemKey ->
        val myMap = Long2ObjectOpenHashMap<String>()
        val stdMap = mutableMapOf<Long, String>()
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
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(SourceDSL.longs().between(0, 1_000_000), SourceDSL.longs().all())
      .check { size, elemKey ->
        val myMap = Long2ObjectOpenHashMap<String>()
        val stdMap = mutableMapOf<Long, String>()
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
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(SourceDSL.longs().between(0, 50_000))
      .check { size ->
        val myMap = Long2ObjectOpenHashMap<String>()
        val stdMap = mutableMapOf<Long, String>()
        val range = -size..size
        for (i in range) {
          myMap.put(i, i.toString())
          stdMap[i] = i.toString()
        }
        val myMapKeyIter = myMap.keys
        val myMapKeys = mutableListOf<Long>()
        val stdMapKeyIter = stdMap.keys.iterator()
        val stdMapKeys = mutableListOf<Long>()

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
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(SourceDSL.longs().between(0, 10_000))
      .check { size ->
        val myMap = Long2ObjectOpenHashMap<String>()
        val stdMap = mutableMapOf<Long, String>()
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
    val myFilter = { k: Long, _: String -> k % 3 == 0L }
    QuickTheory.qt()
      .withTestingTime(1, TimeUnit.SECONDS)
      .withShrinkCycles(10)
      .forAll(SourceDSL.longs().between(0, 1_000_000))
      .check { size ->
        val myMap = Long2ObjectOpenHashMap<String>()
        val stdMap = mutableMapOf<Long, String>()
        val range = -size..size
        for (i in range) {
          myMap.put(i, i.toString())
          stdMap[i] = i.toString()
        }
        myMap.filterNot {myFilter(it.key, it.value)} ==  stdMap.filterNot {myFilter(it.key, it.value)}
      }
  }
}