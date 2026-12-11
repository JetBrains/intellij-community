package com.intellij.platform.lsp.impl

import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.platform.lsp.api.Lsp4jServer
import com.intellij.platform.lsp.api.LspClient.Companion.DEFAULT_REQUEST_TIMEOUT_MS
import com.intellij.platform.lsp.api.LspServerState
import com.intellij.util.ConcurrencyUtil
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import kotlinx.coroutines.future.await
import org.eclipse.lsp4j.ProgressParams
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.jetbrains.annotations.ApiStatus
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference

@ApiStatus.Internal
abstract class LspRequestExecutorBase(private val lspClient: LspClientImpl) {
  private val executorService = AppExecutorUtil.createBoundedApplicationPoolExecutor("LSP Executor: " + lspClient.descriptor, 1)

  private val inFlightRequests = LspInFlightRequests()

  internal fun sendNotification(lsp4jSender: (Lsp4jServer) -> Unit) {
    if (lspClient.state != LspServerState.Running) {
      lspClient.logDebug("Server is not running, skipping notification ${lsp4jSender.javaClass.name}")
      return
    }

    synchronized(executorService) {
      if (!executorService.isShutdown) {
        executorService.execute { lsp4jSender(lspClient.lsp4jServer) }
      }
    }
  }

  internal suspend fun <Lsp4jResponse> sendRequest(lsp4jSender: (Lsp4jServer) -> CompletableFuture<Lsp4jResponse>): Lsp4jResponse? {
    return doSendRequestAsync(lsp4jSender)
      ?.await()
  }

  /**
   * Registers [partialResultConsumer] for a new token, and then sends the request that [lsp4jSender] builds around that token.
   * The `finally` covers every end of the request: the response, an error, and a cancellation of the calling coroutine.
   *
   * @see com.intellij.platform.lsp.api.LspClient.sendRequestWithPartialResults
   */
  internal suspend fun <Lsp4jResponse> sendRequestWithPartialResults(
    partialResultConsumer: (ProgressParams) -> Unit,
    lsp4jSender: (Lsp4jServer, Either<String, Int>) -> CompletableFuture<Lsp4jResponse>,
  ): Lsp4jResponse? {
    val partialResults = lspClient.partialResults
    val token = partialResults.newToken()
    partialResults.register(token, partialResultConsumer)
    try {
      return doSendRequestAsync { lsp4jSender(it, Either.forLeft(token)) }
        ?.await()
    }
    finally {
      partialResults.unregister(token)
    }
  }

  /**
   * The sync sibling of [sendRequestWithPartialResults] for a caller that cannot suspend, for example a query under a read lock.
   *
   * The listener thread of the server only enqueues the `$/progress` notifications of the request's token.
   * This function gives them to [chunkConsumer] on the calling thread, in wire order, between the cancellation polls.
   * Every chunk that the server sent before the response reaches [chunkConsumer] before this function returns.
   * [chunkConsumer] returns `false` to stop the request. The server then gets `$/cancelRequest`, and this function returns `null`.
   *
   * A chunk or the response must arrive within [idleTimeoutMs], and every chunk resets that limit.
   * With `null` there is no limit. The wait then ends only with the response, an error, a stop from [chunkConsumer],
   * or a cancellation of the calling progress. A caller without a limit holds its read lock for as long as the server works.
   */
  // generateAssertion = false: the structure view model builds on the EDT and reaches this through the documentSymbol path
  @RequiresBackgroundThread(generateAssertion = false)
  internal fun <Lsp4jResponse> sendRequestWithPartialResultsSync(
    idleTimeoutMs: Int? = null,
    chunkConsumer: (List<ProgressParams>) -> Boolean,
    lsp4jSender: (Lsp4jServer, partialResultToken: Either<String, Int>) -> CompletableFuture<Lsp4jResponse>,
  ): Lsp4jResponse? {
    val partialResults = lspClient.partialResults
    val queue = ConcurrentLinkedQueue<ProgressParams>()
    val token = partialResults.newToken()
    partialResults.register(token) { queue.add(it) }
    try {
      return doSendRequestAsync { lsp4jSender(it, Either.forLeft(token)) }
        ?.awaitDrainingChunks(queue, chunkConsumer, lsp4jSender.javaClass.name, idleTimeoutMs)
    }
    finally {
      partialResults.unregister(token)
    }
  }

  /**
   * Sends a request with a `partialResultToken`, decodes every chunk with [chunkDecoder] on the calling thread,
   * and collects the items. Use it for a caller that needs the complete result: the chunks and the final
   * response of the server together. See [sendRequestWithPartialResultsSync] for the wait and the timeout contract.
   */
  // generateAssertion = false: the structure view model builds on the EDT and reaches this through the documentSymbol path
  @RequiresBackgroundThread(generateAssertion = false)
  internal fun <Lsp4jResponse, T : Any> collectPartialResultsSync(
    idleTimeoutMs: Int? = null,
    chunkDecoder: (ProgressParams) -> List<T>,
    lsp4jSender: (Lsp4jServer, partialResultToken: Either<String, Int>) -> CompletableFuture<Lsp4jResponse>,
  ): ChunksAndResponse<T, Lsp4jResponse> {
    val chunkItems = ArrayList<T>()
    val response = sendRequestWithPartialResultsSync(
      idleTimeoutMs = idleTimeoutMs,
      chunkConsumer = { chunks ->
        chunks.flatMapTo(chunkItems, chunkDecoder)
        true
      },
      lsp4jSender = lsp4jSender,
    )
    return ChunksAndResponse(chunkItems, response)
  }

  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  internal fun <Lsp4jResponse> sendRequestSync(
    timeoutMs: Int = DEFAULT_REQUEST_TIMEOUT_MS,
    lsp4jSender: (Lsp4jServer) -> CompletableFuture<Lsp4jResponse>,
  ): Lsp4jResponse? {
    return doSendRequestAsync(lsp4jSender)
      ?.awaitWithCheckCanceled(cancelOnPCE = true, lsp4jSender.javaClass.name, timeoutMs)
  }

  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  protected fun <T> CompletableFuture<T?>.awaitSync(timeoutMs: Int = DEFAULT_REQUEST_TIMEOUT_MS): T? {
    return awaitWithCheckCanceled(cancelOnPCE = true, "awaitSync", timeoutMs)
  }

  /**
   * This function sends a request to the LSP server and tries to wait for the response synchronously. If synchronous waiting gets
   * canceled, the function switches to the asynchronous mode. In more detail:
   *  - Sends a request to the LSP server and waits for the response for no more than [DEFAULT_REQUEST_TIMEOUT_MS] ms.
   *    Waiting is cancelable (thanks to regular [ProgressManager.checkCanceled] calls)
   *  - If synchronous waiting is canceled, this function returns immediately, but keeps waiting for the response in background
   *  - Once a response is received, it's passed to the [lsp4jResponseConsumer]
   *  - In several cases the `lsp4jResponseConsumer` may receive null:
   *    - this `LspServer` is not running or not initialized yet
   *    - server returns `null` response
   *    - server responds with an error (the error will appear in IDE logs)
   *
   *  The use case is the following: even if waiting for the response is canceled, later the client will need the response anyway.
   *  So this function, which switches to async mode, helps not to send the same request once again.
   */
  internal fun <Lsp4jResponse> sendRequestAsyncButWaitForResponseWithCheckCanceled(
    lsp4jSender: (Lsp4jServer) -> CompletableFuture<Lsp4jResponse>,
    lsp4jResponseConsumer: (Lsp4jResponse?) -> Unit,
  ) {
    doSendRequestAsyncAndConsumeResponse(lsp4jSender, lsp4jResponseConsumer)
      ?.awaitWithCheckCanceled(cancelOnPCE = false, lsp4jSender.javaClass.name, DEFAULT_REQUEST_TIMEOUT_MS)
  }

  /**
   * Calls [doSendRequestAsync] and passes the result of the [CompletableFuture] to the [lsp4jResponseConsumer].
   *
   * *Note:* don't expose [CompletableFuture] as a return type to the public API.
   */
  private fun <Lsp4jResponse> doSendRequestAsyncAndConsumeResponse(
    lsp4jSender: (Lsp4jServer) -> CompletableFuture<Lsp4jResponse>,
    lsp4jResponseConsumer: (Lsp4jResponse?) -> Unit,
  ): CompletableFuture<Lsp4jResponse?>? {
    val future: CompletableFuture<Lsp4jResponse?>? = doSendRequestAsync(lsp4jSender)
    if (future == null) {
      lsp4jResponseConsumer(null)
      return null
    }
    return future.whenComplete { result: Lsp4jResponse?, _: Throwable? -> lsp4jResponseConsumer(result) }
  }

  /**
   * Sends a request to the LSP server asynchronously. Note that `null` is a valid response from the server, so
   * [CompletableFuture.get] may return `null`.
   *
   * *Note:* don't expose [CompletableFuture] as a return type to the public API.
   *
   * @return `null` if the current state of this `LspServer` doesn't allow sending requests.
   */
  protected fun <Lsp4jResponse> doSendRequestAsync(
    lsp4jSender: (Lsp4jServer) -> CompletableFuture<Lsp4jResponse>,
  ): CompletableFuture<Lsp4jResponse?>? {
    if (lspClient.state != LspServerState.Running) {
      lspClient.logDebug("Server not initialized yet, skipping request ${lsp4jSender.javaClass.name}")
      return null
    }

    synchronized(executorService) {
      if (executorService.isShutdown) return null

      val resultFuture = CompletableFuture<Lsp4jResponse?>()

      executorService.execute {
        val lsp4jResponseFuture = lsp4jSender(lspClient.lsp4jServer)

        lsp4jResponseFuture.whenComplete { lsp4jResponse: Lsp4jResponse?, th: Throwable? ->
          if (th == null) {
            resultFuture.complete(lsp4jResponse)
          }
          else {
            resultFuture.completeExceptionally(th)
          }
        }

        // Propagate cancellation of the outer `resultFuture` to the inner `lsp4jResponseFuture`
        resultFuture.whenComplete { _, _ ->
          if (resultFuture.isCancelled) sendCancelRequest(lsp4jResponseFuture)
        }
      }

      return resultFuture
    }
  }

  /**
   * Sends [$/cancelRequest](https://microsoft.github.io/language-server-protocol/specification/#cancelRequest)
   * notification to the LSP server
   *
   * @param lsp4jResponseFuture [CompletableFuture] returned by one of the functions of the [Lsp4jServer] class
   */
  private fun sendCancelRequest(lsp4jResponseFuture: CompletableFuture<*>) = synchronized(executorService) {
    if (!executorService.isShutdown) {
      executorService.execute {
        lsp4jResponseFuture.cancel(true)
      }
    }
  }

  /**
   * Waits for the [this] future completion for up to [timeoutMs] ms and returns its result.
   * Calls [ProgressManager.checkCanceled] every 10 ms.
   *  - returns `null` if `future` doesn't complete in [timeoutMs] ms
   *  - returns `null` if `future` completes exceptionally, writes the exception to the log file
   *  - other exceptions are not handled, so thrown as is
   *
   *  @param cancelOnPCE whether [future.cancel()][Future.cancel] should be called if [ProcessCanceledException] happens
   *                     while waiting for the server response
   */
  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  private fun <T> Future<T?>.awaitWithCheckCanceled(cancelOnPCE: Boolean, debugName: String, timeoutMs: Int): T? {
    val future = this
    val t0 = System.currentTimeMillis()

    while (System.currentTimeMillis() - t0 < timeoutMs) {
      try {
        ProgressManager.checkCanceled()
      }
      catch (pce: ProcessCanceledException) {
        if (cancelOnPCE) {
          future.cancel(true)
        }
        throw pce
      }

      if (yieldsToPendingWriteAction()) {
        if (cancelOnPCE) {
          future.cancel(true)
        }
        lspClient.logInfo("Wait for the server yielded to a pending write action for: $debugName")
        return null
      }

      try {
        return future.get(ConcurrencyUtil.DEFAULT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
      }
      catch (_: TimeoutException) { /* ok */
      }
      catch (e: ExecutionException) {
        lspClient.logWarn("Error response from server: ${e.cause}")
        return null
      }
      catch (e: InterruptedException) {
        throw RuntimeException(e)
      }
    }

    lspClient.logInfo("No response from the server in ${timeoutMs}ms for: $debugName")
    future.cancel(true)
    return null
  }

  /**
   * The variant of [awaitWithCheckCanceled] for [sendRequestWithPartialResultsSync]: between the polls it drains [queue]
   * and gives the chunks to [chunkConsumer]. See that function for the contract.
   *
   * The reader thread of the server dispatches the `$/progress` notifications of a request before its response and
   * enqueues each one synchronously. So every chunk is in [queue] before [CompletableFuture.get] returns, and the
   * drain after a successful `get` catches the chunks of the last poll interval.
   */
  // generateAssertion = false: the structure view model builds on the EDT and reaches this through the documentSymbol path
  @RequiresBackgroundThread(generateAssertion = false)
  private fun <T> CompletableFuture<T?>.awaitDrainingChunks(
    queue: ConcurrentLinkedQueue<ProgressParams>,
    chunkConsumer: (List<ProgressParams>) -> Boolean,
    debugName: String,
    idleTimeoutMs: Int?,
  ): T? {
    val future = this
    var lastProgressMs = System.currentTimeMillis()

    while (true) {
      try {
        ProgressManager.checkCanceled()
      }
      catch (pce: ProcessCanceledException) {
        future.cancel(true)
        throw pce
      }

      if (yieldsToPendingWriteAction()) {
        future.cancel(true)
        lspClient.logInfo("Wait for the server yielded to a pending write action for: $debugName")
        // the drained chunks already reached the consumer, so the caller keeps them
        return null
      }

      val chunks = queue.drainToList()
      if (chunks.isNotEmpty()) {
        lastProgressMs = System.currentTimeMillis()
        if (!chunkConsumer(chunks)) {
          future.cancel(true)
          return null
        }
      }

      try {
        val response = future.get(ConcurrencyUtil.DEFAULT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        // The consumer's stop verdict does not matter here: the request is already complete, so there is nothing to cancel.
        queue.drainToList().takeIf { it.isNotEmpty() }?.let(chunkConsumer)
        return response
      }
      catch (_: TimeoutException) { /* ok */
      }
      catch (e: ExecutionException) {
        lspClient.logWarn("Error response from server: ${e.cause}")
        // The reader thread enqueues the chunks of the request before it delivers the error, so the caller keeps them
        queue.drainToList().takeIf { it.isNotEmpty() }?.let(chunkConsumer)
        return null
      }
      catch (e: InterruptedException) {
        throw RuntimeException(e)
      }

      if (idleTimeoutMs != null && System.currentTimeMillis() - lastProgressMs >= idleTimeoutMs) {
        lspClient.logInfo("No response and no partial result from the server in ${idleTimeoutMs}ms for: $debugName")
        future.cancel(true)
        return null
      }
    }
  }

  /**
   * [sendRequestSync] that shares one in-flight request among the callers with the same [key] and [stamp],
   * see [LspInFlightRequests]. A `ProcessCanceledException` of a caller, and a yield to a pending write action,
   * end only that caller's wait: the request keeps running for the caller that retries after the write.
   * A caller whose [timeoutMs] fires cancels the shared request.
   */
  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  internal fun <Lsp4jResponse> sendRequestSyncShared(
    key: LspInFlightKey,
    stamp: Long,
    timeoutMs: Int = DEFAULT_REQUEST_TIMEOUT_MS,
    lsp4jSender: (Lsp4jServer) -> CompletableFuture<Lsp4jResponse>,
  ): Lsp4jResponse? {
    val shared = inFlightRequests.getOrStart(key, stamp) {
      doSendRequestAsync(lsp4jSender)?.let { LspInFlightRequests.SharedRequest(it) }
    } ?: return null
    return shared.awaitShared(key.feature, timeoutMs, idleTimeout = false)
  }

  /**
   * [collectPartialResultsSync] that shares one in-flight request among the callers with the same [key] and [stamp],
   * see [LspInFlightRequests]. The chunks belong to the shared request, so a caller that joins late gets every item.
   * A `ProcessCanceledException` of a caller, and a yield to a pending write action, end only that caller's wait.
   * A chunk or the response must arrive within [idleTimeoutMs] of a wait, and every chunk resets that limit;
   * the caller whose limit fires cancels the shared request, and the chunks that already arrived stay in the answer.
   */
  // generateAssertion = false: the structure view model builds on the EDT and reaches this through the documentSymbol path
  @RequiresBackgroundThread(generateAssertion = false)
  internal fun <Lsp4jResponse, T : Any> collectPartialResultsSyncShared(
    key: LspInFlightKey,
    stamp: Long,
    idleTimeoutMs: Int = DEFAULT_REQUEST_TIMEOUT_MS,
    chunkDecoder: (ProgressParams) -> List<T>,
    lsp4jSender: (Lsp4jServer, partialResultToken: Either<String, Int>) -> CompletableFuture<Lsp4jResponse>,
  ): ChunksAndResponse<T, Lsp4jResponse> {
    val shared = inFlightRequests.getOrStart(key, stamp) { startCollectingRequest(chunkDecoder, lsp4jSender) }
                 ?: return ChunksAndResponse(emptyList(), null)
    return shared.awaitShared(key.feature, idleTimeoutMs, idleTimeout = true) ?: ChunksAndResponse(emptyList(), null)
  }

  /**
   * Sends a request with a `partialResultToken` and collects its chunks on the request itself, not on a caller:
   * the future completes with the decoded chunks and the response. On an error, a timeout or a cancellation it
   * completes with the chunks that arrived before, and a `null` response.
   */
  private fun <Lsp4jResponse, T : Any> startCollectingRequest(
    chunkDecoder: (ProgressParams) -> List<T>,
    lsp4jSender: (Lsp4jServer, partialResultToken: Either<String, Int>) -> CompletableFuture<Lsp4jResponse>,
  ): LspInFlightRequests.SharedRequest<ChunksAndResponse<T, Lsp4jResponse>>? {
    val partialResults = lspClient.partialResults
    val queue = ConcurrentLinkedQueue<ProgressParams>()
    val token = partialResults.newToken()
    val collected = CompletableFuture<ChunksAndResponse<T, Lsp4jResponse>>()
    val source = AtomicReference<CompletableFuture<Lsp4jResponse?>>()
    // the cancel goes to the source request: its completion then fills `collected` with the chunks that already arrived
    val shared = LspInFlightRequests.SharedRequest(collected) { source.get()?.cancel(true) ?: collected.cancel(true) }
    partialResults.register(token) {
      queue.add(it)
      shared.touch()
    }
    val sent = doSendRequestAsync { lsp4jSender(it, Either.forLeft(token)) }
    if (sent == null) {
      partialResults.unregister(token)
      return null
    }
    source.set(sent)
    sent.whenComplete { response, throwable ->
      partialResults.unregister(token)
      if (throwable != null && throwable !is CancellationException) {
        lspClient.logWarn("Error response from server: $throwable")
      }
      val chunkItems = generateSequence { queue.poll() }.toList().flatMap(chunkDecoder)
      collected.complete(ChunksAndResponse(chunkItems, if (throwable == null) response else null))
    }
    return shared
  }

  /**
   * The wait of one caller for a [LspInFlightRequests.SharedRequest]. A `ProcessCanceledException` of the caller, and a
   * yield to a pending write action, end only this wait, and the request keeps running for the caller that retries.
   * With `idleTimeout`, [timeoutMs] counts from the last partial-result chunk; without it, from the start of this wait.
   * The caller whose limit fires cancels the shared request and returns what the cancelled request answers.
   */
  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  private fun <T> LspInFlightRequests.SharedRequest<T>.awaitShared(debugName: String, timeoutMs: Int, idleTimeout: Boolean): T? {
    val waitStartMs = System.currentTimeMillis()
    var cancelRequested = false

    while (true) {
      ProgressManager.checkCanceled()

      if (yieldsToPendingWriteAction()) {
        lspClient.logInfo("Wait for the server yielded to a pending write action for: $debugName")
        return null
      }

      try {
        return future.get(ConcurrencyUtil.DEFAULT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
      }
      catch (_: TimeoutException) { /* ok */
      }
      catch (_: CancellationException) {
        return null
      }
      catch (e: ExecutionException) {
        lspClient.logWarn("Error response from server: ${e.cause}")
        return null
      }
      catch (e: InterruptedException) {
        throw RuntimeException(e)
      }

      if (cancelRequested) {
        // the cancel of the source did not complete the shared future in time
        future.cancel(true)
        return null
      }
      val referenceMs = if (idleTimeout) lastProgressMs else waitStartMs
      if (System.currentTimeMillis() - referenceMs >= timeoutMs) {
        lspClient.logInfo("No response from the server in ${timeoutMs}ms for: $debugName")
        cancelRequested = true
        cancel()
      }
    }
  }

  /**
   * True when this wait blocks a pending write action: the calling thread has read access, and a write action waits to start.
   * A cancellable read action gets a `ProcessCanceledException` from `checkCanceled` then. This check covers the waits with
   * read access that no pending write cancels, for example on the EDT or under `ReadAction.computeBlocking`: without it,
   * such a wait holds the write action, and with it every new reader, up to the full timeout of the request.
   */
  private fun yieldsToPendingWriteAction(): Boolean {
    val application = ApplicationManagerEx.getApplicationEx()
    return application.isWriteActionPending && application.isReadAccessAllowed
  }

  private fun ConcurrentLinkedQueue<ProgressParams>.drainToList(): List<ProgressParams> {
    val first = poll() ?: return emptyList()
    val result = mutableListOf(first)
    while (true) {
      result.add(poll() ?: return result)
    }
  }

  internal fun shutdownNow() {
    synchronized(executorService) {
      executorService.shutdownNow()
    }

    inFlightRequests.cancelAll()
    afterShutdown()
  }

  abstract fun afterShutdown()
}

/**
 * The partial result chunks of one request and its final response.
 * [response] is `null` after an error or a timeout, and [chunkItems] then holds what arrived before it.
 * An empty [chunkItems] with a `null` [response] means that the request gave no result.
 */
internal class ChunksAndResponse<out T, out Lsp4jResponse>(val chunkItems: List<T>, val response: Lsp4jResponse?)
