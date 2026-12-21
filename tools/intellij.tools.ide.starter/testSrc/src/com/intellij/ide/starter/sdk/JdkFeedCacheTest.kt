package com.intellij.ide.starter.sdk

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class JdkFeedCacheTest {
  @Test
  fun testLostRequestAfterSuccessReusesFirstAnswer() {
    val answers = ArrayDeque(listOf(listOf("corretto-11"), emptyList()))
    var fetches = 0
    val cache = JdkFeedCache<String, String> {
      fetches++
      answers.removeFirst()
    }

    val first = cache.get("linux-x86_64")
    val second = cache.get("linux-x86_64")

    assertEquals(listOf("corretto-11"), first)
    assertEquals(first, second)
    assertEquals(1, fetches)
  }

  @Test
  fun testEmptyAnswerIsNotCached() {
    val answers = ArrayDeque(listOf(emptyList(), listOf("corretto-11")))
    var fetches = 0
    val cache = JdkFeedCache<String, String> {
      fetches++
      answers.removeFirst()
    }

    val first = cache.get("linux-x86_64")
    val second = cache.get("linux-x86_64")

    assertEquals(emptyList<String>(), first)
    assertEquals(listOf("corretto-11"), second)
    assertEquals(2, fetches)
  }

  @Test
  fun testAnswerIsCachedPerKey() {
    var fetches = 0
    val cache = JdkFeedCache<String, String> { key ->
      fetches++
      listOf("corretto-11-$key")
    }

    assertEquals(listOf("corretto-11-linux"), cache.get("linux"))
    assertEquals(listOf("corretto-11-mac"), cache.get("mac"))
    assertEquals(listOf("corretto-11-linux"), cache.get("linux"))
    assertEquals(2, fetches)
  }
}
