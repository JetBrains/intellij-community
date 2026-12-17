// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk.add.v2

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import java.nio.file.Path

/**
 * What a tool lists for one project folder, asked once in the dialog. The page of the tool and Select existing share it,
 * so the dialog asks the tool once. [reset] drops it when the executable of the tool changes.
 */
internal class ProjectToolListing<T>(private val load: suspend (projectPath: Path) -> T) {
  private var scope: CoroutineScope? = null
  private var last: Pair<Path, Deferred<T>>? = null

  /** Starts the listings in [scope]. A listing of an earlier scope is dropped, as that scope may have cancelled it. */
  @Synchronized
  fun initialize(scope: CoroutineScope) {
    this.scope = scope
    last = null
  }

  /**
   * The listing for [projectPath], loaded in the background on the first call, and again after a cancel. Before
   * [initialize] there is no listing, so the result is cancelled.
   */
  @Synchronized
  fun of(projectPath: Path): Deferred<T> {
    last?.takeIf { (path, listing) -> path == projectPath && !listing.isCancelled }?.let { (_, listing) -> return listing }
    val scope = scope ?: return CompletableDeferred<T>().apply { cancel() }
    return scope.async(Dispatchers.IO) { load(projectPath) }.also { last = projectPath to it }
  }

  /** Drops the listing. A caller that waits for it still gets it. */
  @Synchronized
  fun reset() {
    last = null
  }
}
