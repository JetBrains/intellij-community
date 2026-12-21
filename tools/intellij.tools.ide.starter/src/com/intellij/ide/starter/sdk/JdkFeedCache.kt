package com.intellij.ide.starter.sdk

/**
 * Gives the answer of [fetch] for a key.
 */
internal class JdkFeedCache<K : Any, V>(private val fetch: (K) -> List<V>) {
  fun get(key: K): List<V> = fetch(key)
}
