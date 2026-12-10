// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.mergerequest.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapLatest

internal object GitLabLocalRepositoryUtil {
  /**
   * The result of [query] on [repository], read again on each emission of [GitLabLocalRepository.changes].
   * A new change cancels a query that still runs.
   * The flow emits a result only when it is not equal to the last one.
   * Thus the result must hold each value that shows a change to the collector.
   */
  @OptIn(ExperimentalCoroutinesApi::class)
  fun <T> observe(repository: GitLabLocalRepository, query: suspend GitLabLocalRepository.() -> T): Flow<T> =
    repository.changes.mapLatest { repository.query() }.distinctUntilChanged()
}
