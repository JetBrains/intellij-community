package com.intellij.completion.ml.personalization

import com.intellij.completion.ml.personalization.impl.DailyAggregatedDoubleFactor
import com.intellij.completion.ml.personalization.impl.MutableDoubleFactor
import com.intellij.completion.ml.personalization.impl.UserFactorStorageBase
import com.intellij.completion.ml.personalization.impl.aggregateAverage
import com.intellij.completion.ml.personalization.impl.aggregateMax
import com.intellij.completion.ml.personalization.impl.aggregateMin
import com.intellij.completion.ml.personalization.impl.aggregateSum
import com.intellij.completion.ml.personalization.impl.setOnDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Calendar

/**
 * @author Vitaliy.Bibaev
 */
class AggregatedFactorTest {
    private companion object {
        val DATE_1 = DateUtil.byDate(Calendar.Builder().setDate(2010, 0, 1).build().time)
        val DATE_2 = DATE_1.update(1)
        val DATE_3 = DATE_1.update(2)
        val DATE_4 = DATE_1.update(3)

        fun Day.update(count: Int): Day {
            return Calendar.getInstance().let {
                it.set(year, month - 1, dayOfMonth)
                it.add(Calendar.DATE, count)
                DateUtil.byDate(it.time)
            }
        }
    }

    @Test
    fun `test min is correct`() {
        val aggregateFactor: MutableDoubleFactor = UserFactorStorageBase.DailyAggregateFactor()

        aggregateFactor.setOnDate(DATE_1, "count", 10.0)
        aggregateFactor.setOnDate(DATE_3, "count", 20.0)
        aggregateFactor.setOnDate(DATE_4, "delay", 1000.0)

        val mins = createFactorForTests().aggregateMin()
        assertEquals(2, mins.size)
        assertEquals(10.0, mins["count"])
        assertEquals(1000.0, mins["delay"])
    }

    @Test
    fun `test max is correct`() {
        val maximums = createFactorForTests().aggregateMax()
        assertEquals(2, maximums.size)
        assertEquals(20.0, maximums["count"])
        assertEquals(1000.0, maximums["delay"])
    }

    @Test
    fun `test sum is correct`() {
        val maximums = createFactorForTests().aggregateSum()
        assertEquals(2, maximums.size)
        assertEquals(30.0, maximums["count"])
        assertEquals(1000.0, maximums["delay"])
    }

    @Test
    fun `test average is only on present`() {
        val maximums = createFactorForTests().aggregateAverage()
        assertEquals(2, maximums.size)
        assertEquals(15.0, maximums["count"]!!, 1e-10)
        assertEquals(1000.0, maximums["delay"]!!, 1e-10)
    }

    @Test
    fun `test average does not lose precision`() {
        val factor: MutableDoubleFactor = UserFactorStorageBase.DailyAggregateFactor()
        factor.setOnDate(DATE_1, "key1", Double.MAX_VALUE)
        factor.setOnDate(DATE_2, "key1", Double.MAX_VALUE)

        val avg = factor.aggregateAverage()
        assertEquals(1, avg.size)
        assertNotEquals(Double.POSITIVE_INFINITY, avg["key1"]!!)
    }

    @Test
    fun `test factor stores information only for the last 10 days`() {
        val fieldName = "count"
        val factor: MutableDoubleFactor = UserFactorStorageBase.DailyAggregateFactor()
        for (i in 0 until 10) {
            assertTrue(factor.updateOnDate(
              DATE_1.update(i)) {
                put(fieldName, i.toDouble())
            })
        }

        assertEquals(45.0, factor.aggregateSum()[fieldName]!!, 1e-10)
        assertNotNull(factor.onDate(
          DATE_1))
        assertFalse(factor.updateOnDate(
          DATE_1.update(-100)) { put(fieldName, 100.0) })
        assertEquals(9.0, factor.aggregateMax()[fieldName]!!, 1e-10)

        assertTrue(factor.updateOnDate(
          DATE_1.update(100)) { put(fieldName, 1.0) })
        assertEquals(46.0, factor.aggregateSum()[fieldName]!!, 1e-10)
    }

    private fun createFactorForTests(): DailyAggregatedDoubleFactor {
        val aggregateFactor: MutableDoubleFactor = UserFactorStorageBase.DailyAggregateFactor()

        aggregateFactor.setOnDate(DATE_1, "count", 10.0)
        aggregateFactor.setOnDate(DATE_3, "count", 20.0)
        aggregateFactor.setOnDate(DATE_4, "delay", 1000.0)

        return aggregateFactor
    }
}