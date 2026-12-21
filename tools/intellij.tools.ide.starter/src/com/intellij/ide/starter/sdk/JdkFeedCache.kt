package com.intellij.ide.starter.sdk

import com.intellij.tools.ide.util.common.logOutput
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps the first non-empty answer of [fetch] for each key for the life of the process.
 * An empty answer is not kept, so the next [get] for the key calls [fetch] again.
 */
internal class JdkFeedCache<K : Any, V>(private val fetch: (K) -> List<V>) {
  private val answers = ConcurrentHashMap<K, List<V>>()

  fun get(key: K): List<V> {
    answers[key]?.let { return it }

    val answer = fetch(key)
    if (answer.isEmpty()) {
      logOutput("The JDK feed gave an empty answer for $key. The answer is not cached.")
      return answer
    }
    return answers.putIfAbsent(key, answer) ?: answer
  }
}
