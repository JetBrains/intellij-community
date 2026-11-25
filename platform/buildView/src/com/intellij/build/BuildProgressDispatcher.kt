// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.build

import com.intellij.build.events.BuildEvent
import com.intellij.build.events.BuildId
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.withEachExtensionSafe
import com.intellij.openapi.project.Project
import com.intellij.util.containers.DisposableWrapperList
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.annotations.ApiStatus
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Merges the build events of several sources into one sequence.
 *
 * The events of different builds come from different threads, such as the output parsers of parallel tasks.
 * The build tool must report the events of one build in order: an event of a build happens before the next event of the same build.
 * The dispatcher does not rely on it and accepts the events of one build from different threads too.
 * The dispatcher passes each event to the listeners, one event at a time and in the order of arrival.
 * So the processing of an event happens before the processing of the next one, and the listeners need no locks
 * for the events of this dispatcher. A listener that fails does not stop the other listeners, but a control flow exception,
 * such as a cancellation, goes to the caller of [notifyBuildEvent].
 *
 * The [BuildProgressListenerRegistrar] extensions get the events of all dispatchers of the project as one sequence:
 * the dispatcher passes each event to them after its own listeners, and the events of different dispatchers
 * reach them one at a time too.
 *
 * The delivery runs under the lock of the dispatcher, before [notifyBuildEvent] returns.
 * A listener that waits for a thread which reports an event to the same dispatcher deadlocks.
 */
@ApiStatus.Internal
class BuildProgressDispatcher(project: Project) {

  private val lock = ReentrantLock()
  private val listeners = DisposableWrapperList<BuildProgressListener>()
  private val projectListeners = project.service<ProjectBuildProgressListeners>()

  fun addListener(disposable: Disposable, listener: BuildProgressListener) {
    listeners.add(listener, disposable)
  }

  fun notifyBuildEvent(buildId: BuildId, event: BuildEvent) {
    lock.withLock {
      notifyBuildEvent(listeners, buildId, event)
      projectListeners.notifyEventAvailable(buildId, event)
    }
  }
}

/**
 * The listeners of the [BuildProgressListenerRegistrar] extensions, common for all dispatchers of the project.
 * Its lock is always taken under the lock of a dispatcher, so the two locks cannot deadlock each other.
 */
@Service(Service.Level.PROJECT)
private class ProjectBuildProgressListeners(
  project: Project,
  coroutineScope: CoroutineScope,
) {

  private val lock = ReentrantLock()
  private val listeners = DisposableWrapperList<BuildProgressListener>()

  init {
    BuildProgressListenerRegistrar.EP_NAME.withEachExtensionSafe(coroutineScope) { registrar ->
      registrar.register(project, listeners::add)
    }
  }

  fun notifyEventAvailable(buildId: BuildId, event: BuildEvent) {
    lock.withLock {
      notifyBuildEvent(listeners, buildId, event)
    }
  }
}

private fun notifyBuildEvent(listeners: List<BuildProgressListener>, buildId: BuildId, event: BuildEvent) {
  for (listener in listeners) {
    try {
      listener.onEvent(buildId, event)
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      LOG.warn(e)
    }
  }
}

private val LOG = logger<BuildProgressDispatcher>()
