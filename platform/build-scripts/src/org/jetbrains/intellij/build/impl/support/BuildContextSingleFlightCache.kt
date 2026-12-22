// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl.support

import com.intellij.platform.buildScripts.concurrency.SharedCache
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.intellij.build.BuildContext
import java.util.WeakHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Shares one value per build context. The context lifetime owns the load; this cache holds its context keys weakly. */
@ApiStatus.Internal
class BuildContextSingleFlightCache<V>(private val operationName: String, private val loader: (BuildContext) -> V) {
  private val lock = ReentrantLock()
  private val cache = WeakHashMap<BuildContext, SharedCache<String, V>>()

  fun getOrLoad(context: BuildContext): V {
    val entry = lock.withLock {
      cache[context] ?: SharedCache<String, V>(context.lifetime.sharedTasks).also { cache[context] = it }
    }
    return entry.getOrPut(operationName) { loader(context) }
  }
}
