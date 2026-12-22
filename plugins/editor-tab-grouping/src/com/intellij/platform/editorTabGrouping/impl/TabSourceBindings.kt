// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.editorTabGrouping.impl

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.diagnostic.fileLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

private val LOG = fileLogger()

/** Follows the sources of tabs. EDT only. */
internal class TabSourceBindings(
  private val scope: CoroutineScope,
  private val sourceChanged: (key: Any, source: TabSource) -> Unit,
) {
  private val jobs = HashMap<Any, Job>()

  /** The first of [sources] for the tab [key]. A later source goes to [sourceChanged]. After a failure the tab has no source. */
  fun bind(key: Any, sources: Flow<TabSource>): TabSource {
    var current: TabSource = TabSource.Loading
    var bound = false
    val modality = ModalityState.defaultModalityState()
    jobs.put(key, scope.launch(Dispatchers.EDT + modality.asContextElement(), start = CoroutineStart.UNDISPATCHED) {
      sources.catch { error ->
        rethrowControlFlowException(error)
        LOG.error("Cannot follow the source of a tab", error)
        emit(TabSource.Unavailable)
      }.collect { source ->
        if (source == current) return@collect
        current = source
        if (bound) sourceChanged(key, source)
      }
    })?.cancel()
    bound = true
    return current
  }

  fun release(key: Any) {
    jobs.remove(key)?.cancel()
  }

  fun releaseAll() {
    jobs.values.forEach { it.cancel() }
    jobs.clear()
  }
}
