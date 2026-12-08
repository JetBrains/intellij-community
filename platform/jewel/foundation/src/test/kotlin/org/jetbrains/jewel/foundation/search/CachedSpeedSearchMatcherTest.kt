// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.foundation.search

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

public class CachedSpeedSearchMatcherTest {
    private fun countingMatcher(invocations: IntArray): SpeedSearchMatcher = SpeedSearchMatcher { text ->
        invocations[0]++
        if (text?.contains("foo") == true) {
            SpeedSearchMatcher.MatchResult.Match(listOf(0..2))
        } else {
            SpeedSearchMatcher.MatchResult.NoMatch
        }
    }

    @Test
    public fun `should not return a stale result after the text is mutated`() {
        val matcher = SpeedSearchMatcher.patternMatcher("foo").cached()
        val text = StringBuilder("foobar")

        val before = matcher.matches(text)
        assertTrue(before is SpeedSearchMatcher.MatchResult.Match, "expected a match for 'foobar', got $before")

        text.setLength(0)
        text.append("zzz")

        val after = matcher.matches(text)
        assertTrue(after is SpeedSearchMatcher.MatchResult.NoMatch, "expected no match for 'zzz', got $after")
    }

    @Test
    public fun `should reuse the cached result for equal text from different instances`() {
        val invocations = intArrayOf(0)
        val matcher = countingMatcher(invocations).cached()

        matcher.matches(StringBuilder("foobar"))
        matcher.matches(StringBuilder("foobar"))

        assertEquals(1, invocations[0], "the delegate should only be consulted once for equal text")
    }

    @Test
    public fun `should reuse the cached result for equal strings`() {
        val invocations = intArrayOf(0)
        val matcher = countingMatcher(invocations).cached()

        matcher.matches("foobar")
        matcher.matches("foobar")

        assertEquals(1, invocations[0])
    }

    @Test
    public fun `should not cache null or blank text`() {
        val invocations = intArrayOf(0)
        val matcher = countingMatcher(invocations).cached()

        matcher.matches(null)
        matcher.matches(null)
        matcher.matches("  ")
        matcher.matches("  ")

        assertEquals(4, invocations[0], "blank and null text should always be delegated")
    }
}
