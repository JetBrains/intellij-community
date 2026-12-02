// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.openapi.util.NlsContexts.ModalProgressTitle
import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.TaskCancellation
import com.intellij.platform.ide.progress.withModalProgress
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The progress of a slow operation on a container, such as a deployment of IJent.
 * Production code uses [PlatformContainerProgress]. A test gives a fake.
 */
internal fun interface ContainerProgress {
  /**
   * Runs [task] for the container [containerName].
   *
   * @return true when [task] ends, and false when the user cancels the progress. A cancel by the user cancels [task].
   * @throws Exception the failure of [task].
   */
  suspend fun run(containerName: @NlsSafe String, task: suspend () -> Unit): Boolean
}

/**
 * Runs the task at once and shows no progress for a fast task.
 * When the task lasts longer than [delay], [show] shows a cancellable progress with the title [title] until the task ends.
 *
 * [show] gets a function that waits for the end of the task. [show] returns when the task ends.
 * When the user cancels the progress, [show] ends before the task, and the task gets the cancellation.
 * Only this class shows a progress for the task, so the user never sees two progress indicators for one operation.
 */
internal class DelayedContainerProgress(
  private val delay: Duration,
  private val title: (containerName: @NlsSafe String) -> @ModalProgressTitle String,
  private val show: suspend (title: @ModalProgressTitle String, awaitTask: suspend () -> Unit) -> Unit,
) : ContainerProgress {
  override suspend fun run(containerName: @NlsSafe String, task: suspend () -> Unit): Boolean = supervisorScope {
    val work = async { task() }
    withTimeoutOrNull(delay) { work.join() }
    if (!work.isCompleted) {
      launch { show(title(containerName)) { work.join() } }.join()
      if (!work.isCompleted) {
        // The progress ended before the task: the user cancelled it.
        work.cancelAndJoin()
        return@supervisorScope false
      }
    }
    work.await()
    true
  }
}

/**
 * The time after which [PlatformContainerProgress] shows a progress.
 *
 * A deployment of IJent in a local container takes about one second. A cold engine or a remote context can take some seconds.
 * We chose two seconds, so a usual deployment shows no progress. No benchmark backs this value, so you can change it freely.
 */
internal val CONTAINER_PROGRESS_DELAY: Duration = 2.seconds

/** Shows a cancellable modal progress after [CONTAINER_PROGRESS_DELAY], over the window that has the focus. */
internal val PlatformContainerProgress: ContainerProgress = DelayedContainerProgress(
  delay = CONTAINER_PROGRESS_DELAY,
  title = { containerName -> ContainerEngineEelBundle.message("modal.progress.title.connecting.to.container", containerName) },
  show = { title, awaitTask ->
    withModalProgress(ModalTaskOwner.guess(), title, TaskCancellation.cancellable()) { awaitTask() }
  },
)
