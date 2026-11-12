// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("IjentNioFileSystemUtil")
@file:ApiStatus.Internal

package com.intellij.platform.ijent.community.impl.nio

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.CeProcessCanceledException
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.prepareThreadContext
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelOwnedBuilder
import com.intellij.platform.eel.EelResult
import com.intellij.platform.eel.EelUnavailableException
import com.intellij.platform.eel.fs.EelFileSystemApi
import com.intellij.platform.eel.fs.EelFsError
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.provider.utils.getOrThrowFileSystemException
import com.intellij.platform.ijent.EelDescriptorWithIjentTransport
import com.intellij.platform.ijent.IjentCallerContextElement
import com.intellij.platform.ijent.IjentCallerContext
import com.intellij.platform.ijent.allowCancellableNio
import com.intellij.platform.ijent.spi.IjentThreadPool
import com.intellij.platform.util.annotations.VisibleToClasses
import com.intellij.util.IntelliJCoroutinesFacade
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.jetbrains.annotations.ApiStatus
import java.nio.file.Path
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.milliseconds

@VisibleToClasses(
  "com.intellij.platform.ijent.community.impl.nio.AbsoluteIjentNioPath",
  "com.intellij.platform.ijent.community.impl.nio.IjentNioWatchService",
)
internal fun Path.toEelPath(): EelPath =
  when {
    this is AbsoluteIjentNioPath -> eelPath
    else -> throw IllegalArgumentException("$this is not absolute IjentNioPath")
  }

@ApiStatus.Internal
@VisibleToClasses(
  "com.intellij.platform.ijent.community.impl.IjentFsBlockingFailFastSimulationTest",
)
fun <F : EelFileSystemApi, T> F.fsBlocking(body: suspend F.() -> T): T {
  return descriptor.fsBlocking {
    body()
  }
}

@ApiStatus.Internal
@VisibleToClasses(
  "com.intellij.openapi.vfs.impl.local.LocalFileSystemEelUtil",
)
fun <T> EelPath.fsBlocking(body: suspend () -> T): T {
  return descriptor.fsBlocking {
    body()
  }
}


@VisibleToClasses(
  "com.intellij.platform.ijent.community.impl.nio.IjentNioFileChannel",
  "com.intellij.platform.ijent.community.impl.nio.IjentNioFileSystemProvider",
)
internal fun <T, E : EelFsError, O : EelOwnedBuilder<EelResult<T, E>>> O.getOrThrowFileSystemExceptionBlocking(): T {
  return eelDescriptor.fsBlocking { getOrThrowFileSystemException() }
}

/**
 * Bridges synchronous NIO into IJent coroutines using [runBlocking].
 *
 * Has the following features:
 * - The coroutine is processed in-place in a caller thread.
 * - Creates a fresh isolated event loop instead of reusing the caller's thread-local one
 *    (avoids stealing tasks from an outer event loop in case of nested runBlocking).
 * - Shows a modal dialog if ijent is not responding long, but only when the EDT is free to display it;
 *   when fsBlocking blocks the EDT itself no dialog is shown and the thread just waits (see IJPL-245001).
 * - Is ready for being called in all reasonable contexts:
 *   - blocking context or coroutine context,
 *   - read actions, write actions,
 *   - background or event dispatch thread,
 *   - inside runBlocking or runBlockingCancellable
 * - But fsBlocking itself should never form nested calls (only ijent calls inside or ijent deployment, nothing else).
 *
 * Should be used only for adapting EEL operations into nio-style api.
 * Should be used instead of plain [runBlocking] or [com.intellij.openapi.progress.runBlockingMaybeCancellable] for all ijent operation
 * `...Blocking()` wrappers because here timeouts and modal dialog are integrated.
 *
 * [runAndCompensateParallelism] is a last-resort safety net against [Dispatchers.Default] starvation:
 * if all pool threads block here simultaneously while body() dispatches work to [Dispatchers.Default]
 * internally, no thread remains to run it — extra workers are spawned after 500 ms.
 * If without the compensation there are still deadlocks, that indicates a bug:
 * body() should never dispatch to [Dispatchers.Default] or await coroutines from there.
 */
@ApiStatus.Internal
@VisibleToClasses(
  "com.intellij.openapi.vfs.impl.local.LocalFileSystemEelUtil",
  "com.intellij.platform.ijent.community.impl.IjentFsBlockingTransportDownTest",
  "com.intellij.platform.ijent.community.ui.actions.dashboard.EmulateIjentFreezeAction",
  "com.intellij.platform.ijent.functional.IjentRestartTest",
  "com.intellij.platform.ijent.functional.fs.IjentNioCancellableReadTest",
)
fun <T> EelDescriptor.fsBlocking(body: suspend () -> T): T {
  // Block the calling thread directly; intentionally do NOT pump the event queue while waiting for Eel.
  //
  // IJPL-246172 tried to free the EDT here via runWithModalProgressBlocking so that remote file systems (e.g. SSH) could show dialogs.
  // Pumping the event queue on the EDT is re-entrant, though: a queued Settings-tree repaint instantiates a Configurable whose blocking
  // service initialization parks the EDT, freezing the IDE (IJPL-247000). Reverted until a non-re-entrant way to free the EDT exists.
  //
  // Trade-off: while a remote FS is slow or wants to show UI the EDT stays blocked (the original IJPL-245001 problem).
  // That is preferable to the hard freeze and is tracked in IJPL-245001.
  // Deployers that may need user interaction (SSH) fail fast when triggered from inside this call
  // instead of deadlocking: see com.intellij.platform.ijent.throwIfInsideIjentFsBlocking.
  //
  // A live session whose transport is down (EelDescriptorWithIjentTransport) fails fast as well, before and during the call:
  // the reconnect layer would park the call until the transport is back, with no time limit.
  val descriptor = this
  val transportConnected = (descriptor as? EelDescriptorWithIjentTransport)?.ijentTransportConnected
  if (transportConnected?.value == false) {
    throw transportDownError(descriptor)
  }
  return IntelliJCoroutinesFacade.runAndCompensateParallelism(500.milliseconds) {
    val callerContext = IjentCallerContext.computeCallerContext()
    fsBlockingWithoutParallelismCompensation(callerContext) {
      failWhenTransportDrops(descriptor, transportConnected) {
        showModalDialogOnTimeout(descriptor, callerContext, body)
      }
    }
  }
}

/**
 * Runs [body] in the current coroutine and cancels it when [transportConnected] turns `false`;
 * then the call throws [transportDownError]: the watcher's failure is the root cause of the scope,
 * whatever the cancelled body throws. With no flow, just runs [body].
 */
private suspend fun <T> failWhenTransportDrops(
  descriptor: EelDescriptor,
  transportConnected: StateFlow<Boolean>?,
  body: suspend () -> T,
): T {
  if (transportConnected == null) {
    return body()
  }
  return coroutineScope {
    val watcher = launch {
      transportConnected.first { !it }
      throw transportDownError(descriptor)
    }
    try {
      body()
    }
    finally {
      watcher.cancel()
    }
  }
}

/**
 * [fsBlocking] for a call that releases a remote resource, for example the close of an opened file.
 *
 * The Java caller has already dropped its handle (`FileChannel.close` marks the channel closed first), so nothing retries
 * a failed release, and the remote resource would live until the session ends.
 * So for a descriptor with a live transport state ([EelDescriptorWithIjentTransport]), [body] runs in its own coroutine
 * from the start, and the bridge only awaits it. When the transport is down, before or during the call, the bridge fails fast
 * as usual, but [body] is not cancelled: it stays parked like any suspending IJent call, and it finishes after the reconnect
 * or fails when the session ends (the reconnect layer gives up the parked calls with the session).
 * Then this function returns normally: the release is not lost, only late. Any other failure reaches the caller as before.
 *
 * [body] must not be cancelled in flight because a cancelled release may never be sent again:
 * `GrpcIjentOpenedFile.close` marks the file closed before its RPC, and a second close does nothing.
 *
 * [body] runs with a background [IjentCallerContextElement], so a deployment that needs user interaction fails fast
 * inside it (see [com.intellij.platform.ijent.throwIfInsideIjentFsBlocking]) instead of prompting in the background.
 * Without the transport state, it is plain [fsBlocking].
 */
@ApiStatus.Internal
@VisibleToClasses(
  "com.intellij.platform.ijent.community.impl.IjentFsBlockingTransportDownTest",
)
fun EelDescriptor.fsBlockingRelease(body: suspend () -> Unit) {
  if ((this as? EelDescriptorWithIjentTransport)?.ijentTransportConnected == null) {
    fsBlocking(body)
    return
  }
  val release = deferredReleaseScope.async(IjentCallerContextElement(backgroundCallerContext())) { body() }
  try {
    fsBlocking { release.await() }
  }
  catch (err: EelUnavailableException.CommunicationFailure) {
    // Active: the bridge failed fast while the transport is down, and the release goes on.
    // Completed with no error: the release won a race with the fail-fast. A failed deferred is also `isCancelled`.
    val releaseNotLost = release.isActive || release.isCompleted && !release.isCancelled
    if (!releaseNotLost) {
      throw err
    }
    LOG.info("The release on $name is left to finish after the reconnect: ${err.message}")
    release.invokeOnCompletion { releaseErr ->
      if (releaseErr != null) {
        LOG.info("The late release on $name failed", releaseErr)
      }
    }
  }
}

/**
 * The scope of [fsBlockingRelease]. It never ends: each coroutine there ends with its IJent call, and the reconnect layer
 * ends a parked call with the session at the latest.
 * The session scope itself is not reachable from the nio bridge: it is private to the gRPC implementation.
 */
private val deferredReleaseScope: CoroutineScope =
  CoroutineScope(SupervisorJob() + IjentThreadPool.coroutineContext + CoroutineName("IJent deferred release"))

private fun backgroundCallerContext(): IjentCallerContext =
  IjentCallerContext(isRead = false, isWrite = false, isDispatchThread = false, reconnectUi = ReconnectUiHandleImpl())

private val LOG = logger<IjentNioFileSystem>()

private fun transportDownError(descriptor: EelDescriptor): EelUnavailableException.CommunicationFailure =
  EelUnavailableException.CommunicationFailure(
    "The connection to ${descriptor.name} is down and is being restored. " +
    "A blocking file system call fails fast instead of blocking its thread until the connection is back."
  )

@VisibleToClasses(
    "com.intellij.platform.ijent.functional.IjentRestartTest",
)
fun IjentCallerContext.Companion.computeCallerContext(): IjentCallerContext {
  val application = ApplicationManager.getApplication()
  return IjentCallerContext(
    isRead = application.isReadAccessAllowed,
    isWrite = application.isWriteAccessAllowed,
    isDispatchThread = application.isDispatchThread,
    reconnectUi = ReconnectUiHandleImpl(),
  )
}

@Suppress("RAW_RUN_BLOCKING")
@ApiStatus.Internal
@VisibleToClasses(
  "com.intellij.platform.ijent.community.impl.IjentFsBlockingFailFastSimulationTest",
  "com.intellij.platform.ijent.functional.IjentRestartTest",
)
fun <T> fsBlockingWithoutParallelismCompensation(callerContext: IjentCallerContext, body: suspend (IjentCallerContext) -> T): T {
  if (callerContext.allowCancellableNio()) {
    try {
      return prepareThreadContext { ctx ->
        resetThreadLocalEventLoop {
          runBlocking(ctx + IjentCallerContextElement(callerContext)) {
            body(callerContext)
          }
        }
      }
    }
    catch (pce: ProcessCanceledException) {
      throw pce
    }
    catch (ce: CancellationException) {
      throw CeProcessCanceledException(ce)
    }
  }
  return resetThreadLocalEventLoop {
    runBlocking(IjentCallerContextElement(callerContext)) {
      body(callerContext)
    }
  }
}

/**
 * See `resetThreadLocalEventLoop` in `com.intellij.serviceContainer.ComponentManagerImpl`
 */
@Suppress("INVISIBLE_REFERENCE")
private inline fun <T> resetThreadLocalEventLoop(action: () -> T): T {
  val existingEventLoop = kotlinx.coroutines.ThreadLocalEventLoop.currentOrNull()
  kotlinx.coroutines.ThreadLocalEventLoop.resetEventLoop()
  try {
    return action()
  }
  finally {
    if (existingEventLoop != null) {
      kotlinx.coroutines.ThreadLocalEventLoop.setEventLoop(existingEventLoop)
    }
  }
}