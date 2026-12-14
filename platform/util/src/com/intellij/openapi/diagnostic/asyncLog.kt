// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.diagnostic

import com.intellij.openapi.util.coroutines.runSuspend
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.Async
import org.jetbrains.annotations.TestOnly
import org.jetbrains.annotations.VisibleForTesting
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume

@Internal
sealed interface LogQueueItem

@Internal
data class LogEvent @Async.Schedule constructor(
  val julLogger: java.util.logging.Logger,
  val level: LogLevel,
  val message: String?,
  val throwable: Throwable?,
  /** See [IdeaLogRecord.unhandledExceptionKind]. */
  val unhandledExceptionKind: UnhandledExceptionKind,
) : LogQueueItem

/** [continuation] gets `true` when the queue processes the event, and `false` when the queue is closed. */
private class AwaitQueueEvent(
  val continuation: Continuation<Boolean>,
) : LogQueueItem

internal fun LogEvent.log() {
  if (asyncLog != null) {
    asyncLog.log(this)
  }
  else {
    logNow(this)
  }
}

// It should not be an extension function, it's a workaround for IDEA-373525.
private fun logNow(@Async.Execute event: LogEvent) {
  val (julLogger, level, message, throwable, unhandledExceptionKind) = event
  val unhandled = when (unhandledExceptionKind) {
    UnhandledExceptionKind.INTERACTIVE, UnhandledExceptionKind.BACKGROUND -> true
    UnhandledExceptionKind.HANDLED -> false
  }
  if (unhandled) {
    // `LogRecord` has no field for the kind, so build an `IdeaLogRecord`. See IJPL-254578.
    // `Logger.log(LogRecord)` sets no name, so set it here.
    val record = IdeaLogRecord(level.level, message, unhandledExceptionKind)
    record.loggerName = julLogger.name
    record.thrown = throwable
    julLogger.log(record)
  }
  else if (throwable != null) {
    julLogger.log(level.level, message, throwable)
  }
  else {
    julLogger.log(level.level, message)
  }
}

private val asyncLog: AsyncLog? = run {
  if (java.lang.Boolean.getBoolean("intellij.platform.log.sync")) {
    null
  }
  else {
    try {
      AsyncLog()
    }
    catch (_: Throwable) {
      // coroutines are not available in JPS
      null
    }
  }
}

@TestOnly
@Internal
fun awaitLogQueueProcessed() {
  asyncLog?.awaitQueueProcessed()
}

internal fun shutdownLogProcessing() {
  asyncLog?.shutdown()
}

/**
 * Writes each [LogEvent] in one background coroutine, in the order of [log].
 * After [shutdown], [log] writes the event at once in the thread of the caller. A call of a logger never throws.
 */
@Internal
@VisibleForTesting
class AsyncLog {

  private val queue: Channel<LogQueueItem> = Channel(capacity = Channel.UNLIMITED)

  private val job: Job = run {
    // separate dispatcher which is outside the 64-thread limit
    @OptIn(ExperimentalCoroutinesApi::class)
    val dispatcher = Dispatchers.IO.limitedParallelism(1)
    @OptIn(DelicateCoroutinesApi::class)
    GlobalScope.launch(dispatcher + CoroutineName("AsyncLog")) {
      for (event in queue) {
        when (event) {
          is LogEvent -> try {
            logNow(event)
          }
          catch (t: Throwable) {
            System.err.println("Logger failure while trying to log $event")
            t.printStackTrace()
          }
          is AwaitQueueEvent -> event.continuation.resume(true)
        }
      }
    }
  }

  fun log(event: LogEvent) {
    // The queue is unlimited, so `trySend` fails only after `shutdown`.
    if (queue.trySend(event).isClosed) {
      logNow(event)
    }
  }

  fun awaitQueueProcessed() {
    runSuspend {
      val processed = suspendCancellableCoroutine { continuation ->
        if (queue.trySend(AwaitQueueEvent(continuation)).isClosed) {
          continuation.resume(false)
        }
      }
      if (!processed) {
        // A closed queue still writes the events that it holds, until the job ends.
        job.join()
      }
    }
  }

  fun shutdown() {
    queue.close()
    runSuspend {
      job.join()
    }
  }
}
