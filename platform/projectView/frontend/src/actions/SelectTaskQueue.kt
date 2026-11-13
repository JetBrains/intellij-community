// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.projectView.frontend.actions

import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.platform.projectView.runSafelyCancellable
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlin.time.Duration

/**
 * A task that selects a node in the Project View.
 */
internal fun interface SelectTask {
  suspend fun select()
}

/**
 * Runs the selection tasks of the Project View one at a time.
 *
 * One coroutine reads all the messages from a channel, and makes all the decisions in the order of the messages:
 * - An explicit task cancels the current task, and starts after the current task completes.
 * - The queue collects the triggers of Always Select Opened File until no trigger comes for [debounceDelay].
 *   Then it cancels the current task, and starts the task that [createAutomaticTask] makes from the triggers.
 * - The queue drops a trigger that comes before or during an explicit task.
 *   An explicit task drops the collected triggers, and the queue drops each trigger that comes while the current task is explicit.
 *
 * A new automatic task also gets the triggers of the automatic task that it cancels.
 * Thus, the work of the cancelled task is not lost if its triggers are still valid and the new triggers are not.
 */
internal class SelectTaskQueue(
  private val coroutineScope: CoroutineScope,
  private val debounceDelay: Duration,
  private val createAutomaticTask: (triggers: Set<AutoSelectTrigger>) -> SelectTask,
) {
  private val messages = Channel<Message>(Channel.UNLIMITED)

  init {
    coroutineScope.launch(CoroutineName("Project View selection queue")) {
      processMessages()
    }
  }

  /**
   * Submits an explicit task.
   *
   * @return a job that completes when the task completes, or is cancelled when the task is cancelled
   */
  fun submitExplicit(task: SelectTask): Job {
    // A child of the scope, so that it is cancelled if the queue stops before the task completes.
    val done = Job(coroutineScope.coroutineContext.job)
    messages.trySend(Message.Explicit(task, done))
    return done
  }

  /**
   * Gives the queue a trigger of Always Select Opened File.
   *
   * Call it when the event happens, not later.
   * Otherwise, the trigger can come after the end of the explicit task that caused the event, and the queue does not drop it.
   */
  fun trigger(trigger: AutoSelectTrigger) {
    messages.trySend(Message.Trigger(trigger))
  }

  private suspend fun processMessages() {
    coroutineScope {
      var current: RunningTask? = null
      var timer: Job? = null
      val triggers = HashSet<AutoSelectTrigger>()
      try {
        for (message in messages) {
          when (message) {
            is Message.Explicit -> {
              if (triggers.isNotEmpty()) {
                LOG.debug { "Dropping the triggers $triggers, because of the explicit task ${message.task}" }
              }
              triggers.clear()
              timer?.cancel()
              timer = null
              current?.job?.cancelAndJoin()
              current = RunningTask(launchTask(message.task, message.done), automaticTriggers = null)
            }
            is Message.Trigger -> {
              if (current?.isExplicit == true) {
                LOG.debug { "Dropping the trigger ${message.trigger}, because the current task is explicit" }
                continue
              }
              triggers += message.trigger
              timer?.cancel()
              timer = launchTimer()
            }
            is Message.DebounceEnded -> {
              if (message.timer !== timer) continue // a cancelled timer sent it
              timer = null
              val cancelledTriggers = current?.takeIf { it.job.isActive }?.automaticTriggers.orEmpty()
              val automaticTriggers = cancelledTriggers + triggers
              triggers.clear()
              val task = createAutomaticTask(automaticTriggers)
              LOG.debug { "Starting the automatic task $task" }
              current?.job?.cancelAndJoin()
              current = RunningTask(launchTask(task, done = null), automaticTriggers)
            }
            is Message.Completed -> {
              if (message.job === current?.job) {
                current = null
              }
            }
          }
        }
      }
      finally {
        messages.cancel()
      }
    }
  }

  private fun CoroutineScope.launchTask(task: SelectTask, done: CompletableJob?): Job {
    val job = launch(CoroutineName("Project View selection")) {
      runSafelyCancellable(LOG, taskDescription = { "the selection task $task" }) {
        LOG.debug { "Executing the selection task $task" }
        task.select()
        LOG.debug { "Executed the selection task $task" }
      }
    }
    job.invokeOnCompletion { cause ->
      if (done != null) {
        if (cause == null) {
          done.complete()
        }
        else {
          done.cancel()
        }
      }
      messages.trySend(Message.Completed(job))
    }
    return job
  }

  private fun CoroutineScope.launchTimer(): Job {
    return launch(CoroutineName("Always Select Opened File debounce")) {
      delay(debounceDelay)
      messages.trySend(Message.DebounceEnded(coroutineContext.job))
    }
  }

  private class RunningTask(
    val job: Job,
    /**
     * The triggers of an automatic task, or `null` for an explicit task.
     */
    val automaticTriggers: Set<AutoSelectTrigger>?,
  ) {
    val isExplicit: Boolean
      get() = automaticTriggers == null
  }

  private sealed interface Message {
    class Explicit(val task: SelectTask, val done: CompletableJob) : Message

    class Trigger(val trigger: AutoSelectTrigger) : Message

    /**
     * The debounce of the triggers ended. The queue ignores the message from a [timer] that it cancelled.
     */
    class DebounceEnded(val timer: Job) : Message

    /**
     * The [job] of a task completed. The queue ignores the message if another task replaced the job.
     */
    class Completed(val job: Job) : Message
  }
}

private val LOG = logger<SelectTaskQueue>()
