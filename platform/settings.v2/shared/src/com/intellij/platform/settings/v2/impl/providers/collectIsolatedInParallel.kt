// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.settings.v2.impl.providers

import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.diagnostic.rethrowControlFlowException
import com.intellij.openapi.project.Project
import com.intellij.platform.settings.v2.LayerData
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.jetbrains.annotations.ApiStatus

/**
 * Runs [collect] on every item of [items] concurrently and flattens the results. It isolates a failure: an item whose
 * [collect] throws goes to [onFailure] and contributes nothing, and its siblings go on. So one unreadable project,
 * directory or config does not stop the rest. A control-flow exception and a cancellation still propagate, because
 * they cancel the whole load. [collectFromProjects] uses it per project, and `FileLayerService` of the backend module
 * per directory.
 */
suspend fun <I, O> collectIsolatedInParallel(
  items: List<I>,
  onFailure: (I, Throwable) -> Unit,
  collect: suspend (I) -> List<O>,
): List<O> = coroutineScope {
  items.map { item ->
    async {
      try {
        collect(item)
      }
      catch (e: Exception) {
        rethrowControlFlowException(e)
        onFailure(item, e)
        emptyList()
      }
    }
  }.awaitAll().flatten()
}

/**
 * Requests the layer data of every project in [projects] concurrently and flattens the results. It is for a provider
 * whose data spans many per-project services, such as [ProjectLayerProvider] and `JsonFileLayerProvider` of the backend
 * module. See [collectIsolatedInParallel] for the isolation of a failure. A failed project is logged as an error.
 */
@ApiStatus.Internal
suspend fun collectFromProjects(projects: List<Project>, request: suspend (Project) -> List<LayerData>): List<LayerData> =
  collectIsolatedInParallel(projects, { project, e -> LOG.error("Failed to load settings for project '${project.name}'", e) }, request)

private val LOG = fileLogger()
