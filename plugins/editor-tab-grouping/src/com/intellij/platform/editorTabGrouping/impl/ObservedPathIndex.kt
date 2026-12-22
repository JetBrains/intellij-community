// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.editorTabGrouping.impl

import java.util.concurrent.ConcurrentHashMap

/**
 * Finds the tabs of a changed path without a walk over the tabs. It holds each observed path and each parent of it.
 *
 * Only the EDT changes the index. A listener on another thread can ask [isObserved].
 */
internal class ObservedPathIndex {
  private val keysByPath = ConcurrentHashMap<String, MutableSet<Any>>()
  private val pathsByKey = HashMap<Any, Set<String>>()

  val size: Int get() = keysByPath.size

  fun isObserved(path: String): Boolean = keysByPath.containsKey(path)

  /** The tabs with an observed path that is one of [paths] or lies below one. */
  fun keysOf(paths: Collection<String>): Set<Any> = paths.flatMapTo(HashSet()) { keysByPath[it].orEmpty() }

  fun observe(key: Any, paths: Set<String>) {
    if (pathsByKey[key].orEmpty() == paths) return
    remove(key)
    if (paths.isEmpty()) return
    pathsByKey[key] = paths
    for (path in paths) forEachAncestor(path) { keysByPath.computeIfAbsent(it) { ConcurrentHashMap.newKeySet() }.add(key) }
  }

  fun remove(key: Any) {
    for (path in pathsByKey.remove(key).orEmpty()) {
      forEachAncestor(path) { ancestor ->
        keysByPath.computeIfPresent(ancestor) { _, keys -> keys.apply { remove(key) }.takeIf { it.isNotEmpty() } }
      }
    }
  }

  fun clear() {
    keysByPath.clear()
    pathsByKey.clear()
  }

  private inline fun forEachAncestor(path: String, action: (String) -> Unit) {
    var end = path.length
    while (end > 0) {
      action(path.substring(0, end))
      end = path.lastIndexOf('/', end - 1)
    }
  }
}
