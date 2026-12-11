// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.impl

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

/**
 * The identity of one in-flight request: the [feature] that sends it, the file it is about, and the position or another parameter.
 * The document version is not part of the key: it is the stamp of the entry, see [LspInFlightRequests.getOrStart].
 */
internal data class LspInFlightKey(val feature: String, val fileUrl: String?, val param: Any?)

/**
 * One in-flight request per [LspInFlightKey], shared among the callers that ask the server for the same thing.
 *
 * A write action cancels a read action and with it the caller's wait, but not the shared request: the caller that
 * reruns after the write awaits the same request instead of asking the server again for the same document version.
 *
 * An entry leaves the map when its request completes, when a caller comes with a newer stamp (the old request is
 * cancelled), and when the client shuts down, see [cancelAll].
 */
internal class LspInFlightRequests {
  /**
   * One shared request. [future] is what the waiters await. [cancelUpstream] cancels the request on the wire;
   * for a request that collects partial results it cancels the source request, and [future] then completes with
   * the chunks that already arrived.
   */
  internal class SharedRequest<R>(
    val future: CompletableFuture<R>,
    private val cancelUpstream: (() -> Unit)? = null,
  ) {
    /** The time of the start or of the last partial-result chunk, for the idle timeout of the waiters. */
    @Volatile
    var lastProgressMs: Long = System.currentTimeMillis()

    fun touch() {
      lastProgressMs = System.currentTimeMillis()
    }

    fun cancel() {
      cancelUpstream?.invoke() ?: future.cancel(true)
    }
  }

  private class Entry(val stamp: Long, val request: SharedRequest<*>)

  private val entries = ConcurrentHashMap<LspInFlightKey, Entry>()

  /**
   * The shared request of [key]: the running one when its [stamp] matches, a new one from [start] otherwise.
   * A new stamp means the caller asks about a newer state, for example a newer document version:
   * the old request is cancelled and a new one starts.
   * [start] returns `null` when the client cannot send requests; the answer is then `null` and the stale entry is gone.
   */
  @Suppress("UNCHECKED_CAST")
  fun <R> getOrStart(key: LspInFlightKey, stamp: Long, start: () -> SharedRequest<R>?): SharedRequest<R>? {
    val entry = entries.compute(key) { _, existing ->
      if (existing != null && existing.stamp == stamp && !existing.request.future.isDone) {
        existing
      }
      else {
        existing?.request?.cancel()
        start()?.let { Entry(stamp, it) }
      }
    } ?: return null
    // the completed request leaves the map; the next caller asks the server again, and the response caches cover the repeat
    entry.request.future.whenComplete { _, _ -> entries.remove(key, entry) }
    return entry.request as SharedRequest<R>
  }

  /** Cancels every in-flight request. For the shutdown of the client. */
  fun cancelAll() {
    val all = entries.values.toList()
    entries.clear()
    all.forEach { it.request.cancel() }
  }
}
