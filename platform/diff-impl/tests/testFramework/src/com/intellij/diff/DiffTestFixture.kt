// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diff

import com.intellij.diff.comparison.iterables.DiffIterableUtil
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.annotations.TestOnly
import java.util.Random
import java.util.concurrent.atomic.AtomicLong

/**
 * The JUnit 6 replacement of [DiffTestCase].
 *
 * The fixture turns on the verification of [DiffIterableUtil] for the test, as `DiffTestCase.setUp` did.
 * Declare it in each test class, also when the class uses no member of it:
 * `private val diff by diffTestFixture()`.
 *
 * The static helpers of [DiffTestCase] are in [DiffTestUtil].
 * A class that replaces [HeavyDiffTestCase] also declares `projectFixture(openAfterCreation = true)` as an instance property.
 * [HeavyDiffTestCase] gave each test a new opened project and ran the test on the EDT.
 * Run the creation, the use and the disposal of a diff viewer in one `withContext(Dispatchers.EDT)` block.
 * `DocumentFragmentContent.onAssigned` also needs the EDT. Off the EDT, it only logs an error, and the test fails later.
 */
@TestOnly
fun diffTestFixture(): TestFixture<DiffTestFixture> = testFixture {
  DiffIterableUtil.setVerifyEnabled(true)
  initialized(DiffTestFixture()) {
    DiffIterableUtil.setVerifyEnabled(false)
  }
}

/**
 * The random generator of the diff auto tests. Get it from [diffTestFixture].
 */
@TestOnly
class DiffTestFixture internal constructor() {
  private val DEFAULT_CHAR_COUNT = 12
  private val DEFAULT_CHAR_TABLE: List<String> = listOf("\n", "\n", "\t", " ", " ", ".", "<", "!")

  val RNG: Random = Random()
  private var gotSeedException = false

  /**
   * Runs [test] [runs] times with [RNG] seeded from [seed].
   * On a failure, prints the seed, the run number, the seed of the failed run, and the [DebugData] of the run.
   */
  fun doAutoTest(seed: Long, runs: Int, test: (DebugData) -> Unit) {
    RNG.setSeed(seed)

    var lastSeed: Long = -1
    val debugData = DebugData()

    for (i in 1..runs) {
      if (i % 1000 == 0 && !IS_UNDER_TEAMCITY) println("Completed $i runs")

      try {
        lastSeed = getCurrentSeed()

        test(debugData)
        debugData.reset()
      }
      catch (e: Throwable) {
        println("Seed: $seed")
        println("Runs: $runs")
        println("I: $i")
        println("Current seed: $lastSeed")
        debugData.dump()
        throw e
      }
    }
  }

  fun generateText(maxLength: Int, charCount: Int, predefinedChars: List<String>): String {
    val length = RNG.nextInt(maxLength + 1)
    val builder = StringBuilder(length)

    for (i in 1..length) {
      val rnd = RNG.nextInt(charCount)
      val char = predefinedChars.getOrElse(rnd) { (rnd + 97).toChar() }
      builder.append(char)
    }
    return builder.toString()
  }

  fun generateText(maxLength: Int, useHighSurrogates: Boolean = false): String {
    var count = DEFAULT_CHAR_COUNT
    var table = DEFAULT_CHAR_TABLE
    if (useHighSurrogates) {
      count += 4
      table += listOf(DiffTestUtil.chSmile, DiffTestUtil.chFace, DiffTestUtil.chGun, DiffTestUtil.chMan)
    }
    return generateText(maxLength, count, table)
  }

  fun getCurrentSeed(): Long {
    if (gotSeedException) return -1
    try {
      val seedField = RNG.javaClass.getDeclaredField("seed")
      seedField.isAccessible = true
      val seedFieldValue = seedField.get(RNG) as AtomicLong
      return seedFieldValue.get() xor 0x5DEECE66DL
    }
    catch (e: Exception) {
      gotSeedException = true
      System.err.println("Can't get random seed: " + e.message)
      return -1
    }
  }

  class DebugData {
    private val data: MutableList<Pair<String, Any>> = ArrayList()

    fun put(key: String, value: Any) {
      data.add(Pair(key, value))
    }

    fun reset() {
      data.clear()
    }

    fun dump() {
      data.forEach { println(it.first + ": " + it.second) }
    }
  }

  private companion object {
    val IS_UNDER_TEAMCITY: Boolean = System.getenv("TEAMCITY_VERSION") != null
  }
}
