// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:OptIn(ExperimentalCoroutinesApi::class)

package com.intellij.collaboration.async

import com.intellij.collaboration.util.ComputedResult
import com.intellij.openapi.Disposable
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.extensions.ExtensionPointListener
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.util.Disposer
import com.intellij.platform.util.coroutines.childScope
import com.intellij.util.cancelOnDispose
import com.intellij.util.containers.toArray
import com.intellij.util.diff.Diff
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import java.util.concurrent.CompletionException
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutionException
import java.util.function.BiFunction
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.reflect.KClass

/**
 * @see com.intellij.platform.util.coroutines.childScope(kotlinx.coroutines.CoroutineScope, java.lang.String, kotlin.coroutines.CoroutineContext, boolean)
 */
@ApiStatus.Internal
fun CoroutineScope.childScope(
  owner: KClass<*>,
  context: CoroutineContext = EmptyCoroutineContext,
  supervisor: Boolean = true,
): CoroutineScope {
  return childScope(owner.qualifiedName ?: owner.toString(), context, supervisor)
}

/**
 * Prefer creating a service to supply a parent scope
 */
@Deprecated("Prefer creating a service to supply a parent scope")
@Suppress("FunctionName")
fun DisposingMainScope(parentDisposable: Disposable): CoroutineScope {
  return MainScope().also {
    Disposer.register(parentDisposable) {
      it.cancel()
    }
  }
}

@Deprecated("Prefer creating a service to supply a parent scope")
fun Disposable.disposingMainScope(): CoroutineScope = DisposingMainScope(this)

@OptIn(InternalCoroutinesApi::class)
@ApiStatus.Experimental
fun CoroutineScope.nestedDisposable(): Disposable {
  val job = coroutineContext[Job]
  require(job != null) {
    "Found no Job in context: $coroutineContext"
  }
  return Disposer.newDisposable().also {
    job.invokeOnCompletion(onCancelling = true, handler = { _ ->
      Disposer.dispose(it)
    })
  }
}

fun CoroutineScope.cancelledWith(disposable: Disposable): CoroutineScope = apply {
  val job = coroutineContext[Job]
  requireNotNull(job) { "Coroutine scope without a parent job $this" }
  job.cancelOnDispose(disposable)
}

/**
 * Starts the coroutine with [CoroutineStart.UNDISPATCHED].
 * The block runs on the calling thread until it suspends for the first time.
 * Until then, the dispatcher in [context] has no effect.
 */
@Deprecated(
  "The name hides the start mode. Use launch. For UI code that must start in place, use an immediate UI dispatcher. " +
  "Use an explicit CoroutineStart.UNDISPATCHED only for non-UI code that must start in place.",
  ReplaceWith("launch(context, CoroutineStart.UNDISPATCHED, block)", "kotlinx.coroutines.launch", "kotlinx.coroutines.CoroutineStart")
)
fun CoroutineScope.launchNow(context: CoroutineContext = EmptyCoroutineContext, block: suspend CoroutineScope.() -> Unit): Job =
  launch(context, CoroutineStart.UNDISPATCHED, block)

/**
 * Similar to [launchIn], but starts the collection with [CoroutineStart.UNDISPATCHED] and allows overriding context
 */
@Deprecated(
  "The name hides the start mode. Use launchIn. For UI code that must start in place, use an immediate UI dispatcher. " +
  "Use an explicit CoroutineStart.UNDISPATCHED only for non-UI code that must start in place.",
  ReplaceWith("scope.launch(context, CoroutineStart.UNDISPATCHED) { collect() }", "kotlinx.coroutines.launch", "kotlinx.coroutines.CoroutineStart")
)
fun <T> Flow<T>.launchNowIn(scope: CoroutineScope, context: CoroutineContext = EmptyCoroutineContext): Job =
  scope.launch(context, CoroutineStart.UNDISPATCHED) {
    collect()
  }

fun <T> stateFlowOf(value: T): StateFlow<T> = MutableStateFlow(value).asStateFlow()

@ApiStatus.Experimental
fun <T1, T2, R> combineState(
  scope: CoroutineScope,
  state1: StateFlow<T1>,
  state2: StateFlow<T2>,
  transform: (T1, T2) -> R,
): StateFlow<R> =
  combine(state1, state2, transform)
    .stateIn(scope, SharingStarted.Eagerly, transform(state1.value, state2.value))

@ApiStatus.Experimental
fun <T1, T2, T3, R> combineState(
  scope: CoroutineScope,
  state1: StateFlow<T1>,
  state2: StateFlow<T2>,
  state3: StateFlow<T3>,
  transform: (T1, T2, T3) -> R,
): StateFlow<R> =
  combine(state1, state2, state3, transform)
    .stateIn(scope, SharingStarted.Eagerly, transform(state1.value, state2.value, state3.value))

@ApiStatus.Experimental
suspend fun <T1, T2> combineAndCollect(
  flow1: Flow<T1>,
  flow2: Flow<T2>,
  action: suspend (T1, T2) -> Unit,
) {
  return combine(flow1, flow2) { value1, value2 ->
    value1 to value2
  }.collect { (value1, value2) ->
    action(value1, value2)
  }
}

@ApiStatus.Experimental
suspend fun <T1, T2, T3> combineAndCollect(
  flow1: Flow<T1>,
  flow2: Flow<T2>,
  flow3: Flow<T3>,
  action: suspend (T1, T2, T3) -> Unit,
) {
  return combine(flow1, flow2, flow3) { value1, value2, value3 ->
    Triple(value1, value2, value3)
  }.collect { (value1, value2, value3) ->
    action(value1, value2, value3)
  }
}

fun Flow<Boolean>.inverted(): Flow<Boolean> = map { !it }

@ApiStatus.Experimental
fun <T, M> StateFlow<T>.mapState(
  scope: CoroutineScope,
  mapper: (value: T) -> M,
): StateFlow<M> = map { mapper(it) }.stateIn(scope, SharingStarted.Eagerly, mapper(value))

@ApiStatus.Internal
fun <T, M> StateFlow<T>.mapStateInNow(
  scope: CoroutineScope,
  mapper: (value: T) -> M,
): StateFlow<M> = map { mapper(it) }.stateInNow(scope, mapper(value))

@ApiStatus.Experimental
fun <T, M> StateFlow<T>.mapState(mapper: (value: T) -> M): StateFlow<M> = MappedStateFlow(this) { mapper(value) }

@OptIn(ExperimentalForInheritanceCoroutinesApi::class)
private class MappedStateFlow<T, R>(private val source: StateFlow<T>, private val mapper: (T) -> R) : StateFlow<R> {
  override val value: R
    get() = mapper(source.value)

  override val replayCache: List<R>
    get() = source.replayCache.map(mapper)

  override suspend fun collect(collector: FlowCollector<R>): Nothing {
    source.map(mapper).distinctUntilChanged().collect(collector)
    awaitCancellation()
  }
}

@ApiStatus.Experimental
fun <T1, T2, R> StateFlow<T1>.combineState(other: StateFlow<T2>, combiner: (T1, T2) -> R): StateFlow<R> =
  DerivedStateFlow(combine(other, combiner)) { combiner(value, other.value) }

@ApiStatus.Experimental
fun <T1, T2, R> combineStates(
  f1: StateFlow<T1>,
  f2: StateFlow<T2>,
  combiner: (T1, T2) -> R,
): StateFlow<R> = DerivedStateFlow(combine(f1, f2, combiner)) { combiner(f1.value, f2.value) }

@ApiStatus.Experimental
fun <T1, T2, T3, R> combineStates(
  f1: StateFlow<T1>,
  f2: StateFlow<T2>,
  f3: StateFlow<T3>,
  combiner: (T1, T2, T3) -> R,
): StateFlow<R> = DerivedStateFlow(combine(f1, f2, f3, combiner)) { combiner(f1.value, f2.value, f3.value) }

/**
 * Not great, because will always compute [combiner] twice at the start
 * To be used when you need the flow to handle [CoroutineStart.UNDISPATCHED], because pure [combine] does not
 */
@ApiStatus.Internal
fun <T1, T2, R> combineStateIn(cs: CoroutineScope, sf1: StateFlow<T1>, sf2: StateFlow<T2>, combiner: (T1, T2) -> R): StateFlow<R> =
  combine(sf1, sf2, combiner).stateIn(cs, SharingStarted.Eagerly, combiner(sf1.value, sf2.value))

@ApiStatus.Internal
fun <T1, T2, T3, R> combineStateIn(
  cs: CoroutineScope, sf1: StateFlow<T1>, sf2: StateFlow<T2>, sf3: StateFlow<T3>,
  combiner: (T1, T2, T3) -> R,
): StateFlow<R> =
  combine(sf1, sf2, sf3, combiner).stateIn(cs, SharingStarted.Eagerly, combiner(sf1.value, sf2.value, sf3.value))

@ApiStatus.Internal
inline fun <reified T, R> combineStatesIn(
  cs: CoroutineScope, sfs: List<StateFlow<T>>,
  crossinline combiner: (Array<T>) -> R,
): StateFlow<R> =
  combine(sfs, combiner).stateIn(cs, SharingStarted.Eagerly, combiner(sfs.map { it.value }.toTypedArray()))

/**
 * Special state flow which value is supplied by [valueSupplier] and collection is delegated to [source]
 *
 * [valueSupplier] should NEVER THROW to avoid contract violation
 *
 *
 * https://github.com/Kotlin/kotlinx.coroutines/issues/2631#issuecomment-870565860
 */
@OptIn(ExperimentalForInheritanceCoroutinesApi::class)
private class DerivedStateFlow<T>(
  private val source: Flow<T>,
  private val valueSupplier: () -> T,
) : StateFlow<T> {

  override val value: T get() = valueSupplier()
  override val replayCache: List<T> get() = listOf(value)

  @InternalCoroutinesApi
  override suspend fun collect(collector: FlowCollector<T>): Nothing {
    coroutineScope { source.distinctUntilChanged().stateIn(this).collect(collector) }
  }
}

@ApiStatus.Experimental
fun <T, R> Flow<T>.mapScoped(supervisor: Boolean, mapper: CoroutineScope.(T) -> R): Flow<R> = mapScoped2(supervisor, mapper)

@ApiStatus.Experimental
fun <T, R> Flow<T>.mapScoped(mapper: CoroutineScope.(T) -> R): Flow<R> = mapScoped2(false, mapper)

/**
 * Maps each value from a source flow to a distinct [CoroutineScope]
 *
 * Can handle [CoroutineStart.UNDISPATCHED]
 */
@ApiStatus.Experimental
private fun <T, R> Flow<T>.mapScoped2(supervisor: Boolean, mapper: suspend CoroutineScope.(T) -> R): Flow<R> =
  flow {
    coroutineScope {
      // need a breaker to allow re-emitting in the same coroutine that started the flow
      val breaker = Channel<R>()
      launch(start = CoroutineStart.UNDISPATCHED) {
        try {
          coroutineScope {
            val mapperCs = this
            var lastScope: Job? = null
            collect { state ->
              lastScope?.cancelAndJoin()
              lastScope = mapperCs.launch(start = CoroutineStart.UNDISPATCHED) {
                val scopeBody: suspend CoroutineScope.() -> Unit = {
                  val result = mapper(state)
                  breaker.send(result)
                }
                if (supervisor) supervisorScope(scopeBody) else coroutineScope(scopeBody)
              }
            }
          }
        }
        finally {
          breaker.close()
        }
      }
      breaker.consumeAsFlow().collect(this@flow)
    }
  }

@ApiStatus.Experimental
private fun <T, R> Flow<T>.mapScoped2(mapper: suspend CoroutineScope.(T) -> R): Flow<R> = mapScoped2(false, mapper)

@ApiStatus.Experimental
fun <T, R> Flow<T?>.mapNullableScoped(mapper: CoroutineScope.(T) -> R): Flow<R?> = mapScoped2 { if (it == null) null else mapper(it) }

@ApiStatus.Experimental
suspend fun <T> Flow<T>.collectScoped(block: suspend CoroutineScope.(T) -> Unit): Unit = mapScoped2(block).collect()

@ApiStatus.Experimental
suspend fun <T> Flow<T>.collectWithPrevious(initial: T, collector: suspend (prev: T, current: T) -> Unit) {
  var prev = initial
  collect {
    collector(prev, it)
    prev = it
  }
}

@ApiStatus.Experimental
fun <T> Flow<T>.withInitial(initial: T): Flow<T> = flow {
  emit(initial)
  emitAll(this@withInitial)
}

/**
 * In principle, it is an analogue of [stateIn] with [SharingStarted.Eagerly],
 * with a notable difference being that a [defaultValue] may never be emitted if a value is already available in the source flow
 */
fun <T> Flow<T>.stateInNow(cs: CoroutineScope, defaultValue: T): StateFlow<T> {
  val result = MutableStateFlow(defaultValue)
  cs.launch(start = CoroutineStart.UNDISPATCHED) {
    collect(result)
  }
  return result.asStateFlow()
}

/**
 * Lazy shared flow that logs all exceptions as errors and never throws (beside cancellation)
 */
fun <T> Flow<T>.modelFlow(cs: CoroutineScope, log: Logger): SharedFlow<T> =
  catch { log.error(it) }.shareIn(cs, SharingStarted.Lazily, 1)

/**
 * Lazy state flow that logs all exceptions as errors and never throws (beside cancellation).
 * Its value is [initialValue] until the flow emits. The flow is collected in [cs] after the first subscriber appears.
 */
@ApiStatus.Internal
fun <T> Flow<T>.modelState(cs: CoroutineScope, log: Logger, initialValue: T): StateFlow<T> =
  catch { log.error(it) }.stateIn(cs, SharingStarted.Lazily, initialValue)

/**
 * Maps each item in the collection from the source flow to a flow and emits the array of the latest values of each mapped flow.
 * Each new emission of the source flow triggers re-subscription to the mapped flows.
 */
inline fun <T, reified R> Flow<Iterable<T>>.flatMapLatestEach(crossinline transform: (T) -> Flow<R>): Flow<Array<R>> =
  flatMapLatest {
    it.mapEach(transform)
  }

/**
 * Maps each item in the collection to a flow and emits the array of the values from each mapped flow.
 */
inline fun <T, reified R> Iterable<T>.mapEach(crossinline transform: (T) -> Flow<R>): Flow<Array<R>> {
  val nestedFlows = map(transform)
  return if (nestedFlows.isEmpty()) flowOf(arrayOf()) else combine(nestedFlows) { it }
}

/**
 * Maps items concurrently and preserves their order.
 * Runs at most [concurrency] transforms at the same time. The [concurrency] value must be positive.
 */
@ApiStatus.Internal
suspend fun <T, R> Iterable<T>.mapConcurrentOrdered(concurrency: Int, transform: suspend (T) -> R): List<R> {
  require(concurrency > 0) { "Concurrency must be positive, but was $concurrency" }
  val semaphore = Semaphore(concurrency)
  return coroutineScope {
    map { item ->
      async {
        semaphore.withPermit {
          transform(item)
        }
      }
    }
      .awaitAll()
  }
}

fun <T> Flow<Collection<T>>.mapFiltered(predicate: (T) -> Boolean): Flow<List<T>> = map { it.filter(predicate) }

/**
 * Treats 'this' flow as representing a single list of results. Meaning each emitted value is accumulated
 * with the previous ones into a single list and re-emitted.
 */
fun <T> Flow<List<T>>.collectBatches(): Flow<List<T>> {
  val result = mutableListOf<T>()
  return transform {
    result.addAll(it)
    emit(result.toList())
  }
}

/**
 * Hack class to wrap any type to ensure equality checking is done through referential equality only.
 */
private class ReferentiallyComparedValue<T : Any>(val value: T) {
  override fun equals(other: Any?): Boolean =
    value === other

  override fun hashCode(): Int =
    System.identityHashCode(value)
}

/**
 * Transforms a flow of consecutive successes. The flow is reset when a failure is encountered if [resetOnFailure] is `true`.
 * This means that, if [resetOnFailure] is `true`, the [transformer] block is called once for every series of consecutive
 * successes. If it is `false`, the [transformer] block is called only once with a flow that receives every success value.
 *
 * This acts as a replacement of consecutive `asResultFlow` and `throwFailure` and avoids that exceptions cancel the flow.
 */
@JvmName("transformConsecutiveResultSuccesses")
@ApiStatus.Internal
fun <T, R> Flow<Result<T>>.transformConsecutiveSuccesses(
  resetOnFailure: Boolean = true,
  transformer: suspend Flow<T>.() -> Flow<R>,
): Flow<Result<R>> =
  channelFlow {
    val successFlows = MutableStateFlow(ReferentiallyComparedValue(MutableSharedFlow<T>(1)))

    launch {
      successFlows
        .collectLatest { successes ->
          successes.value
            .transformer()
            .collect {
              send(Result.success(it))
            }
        }
    }

    collect {
      it.fold(
        onSuccess = { v -> successFlows.value.value.emit(v) },
        onFailure = { ex ->
          if (resetOnFailure) {
            successFlows.value = ReferentiallyComparedValue(MutableSharedFlow(1))
          }
          send(Result.failure(ex))
        }
      )
    }
  }

/**
 * Transforms a flow of consecutive successes. The flow is reset when a failure is encountered if [resetOnFailure] is `true`.
 * This means that, if [resetOnFailure] is `true`, the [transformer] block is called once for every series of consecutive
 * successes. If it is `false`, the [transformer] block is called only once with a flow that receives every success value.
 */
@ApiStatus.Internal
fun <T, R> Flow<ComputedResult<T>>.transformConsecutiveSuccesses(
  resetOnFailure: Boolean = true,
  transformer: suspend Flow<T>.() -> Flow<R>,
): Flow<ComputedResult<R>> =
  channelFlow {
    val successFlows = MutableStateFlow(ReferentiallyComparedValue(MutableSharedFlow<T>(1)))

    launch {
      successFlows
        .collectLatest { successes ->
          successes.value
            .transformer()
            .collect {
              send(ComputedResult.success(it))
            }
        }
    }

    collect {
      it.result?.fold(
        onSuccess = { v -> successFlows.value.value.emit(v) },
        onFailure = { ex ->
          if (resetOnFailure) {
            successFlows.value = ReferentiallyComparedValue(MutableSharedFlow(1))
          }
          send(ComputedResult.failure(ex))
        }
      )
    }
  }

@OptIn(ExperimentalCoroutinesApi::class)
inline fun <A, T> computationStateFlow(arguments: Flow<A>, crossinline computer: suspend (A) -> T): Flow<ComputedResult<T>> =
  arguments.transformLatest { parameters ->
    supervisorScope {
      val req = async(start = CoroutineStart.UNDISPATCHED) {
        computer(parameters)
      }
      if (!req.isCompleted) {
        emit(ComputedResult.loading())
      }

      val toEmit = ComputedResult.compute { req.await() }
      currentCoroutineContext().ensureActive()
      if (toEmit != null) {
        emit(toEmit)
      }
    }
  }

/**
 * Awaits the first non-canceled computation and returns the result or throws the exception
 */
@JvmName("awaitCompletedDeferred")
@ApiStatus.Internal
suspend fun <T> Flow<Deferred<T>>.awaitCompleted(): T =
  mapLatest {
    runCatching { it.await() }.also {
      currentCoroutineContext().ensureActive()
    }
  }.filter {
    it.exceptionOrNull() !is CancellationException
  }.first().getOrThrow()

/**
 * A copy-paste of [await] which interrupts the future when await is canceled
 */
@ApiStatus.Internal
suspend fun <T> CompletionStage<T>.awaitInterrupting(): T {
  val future = toCompletableFuture() // retrieve the future
  // fast path when CompletableFuture is already done (does not suspend)
  if (future.isDone) {
    try {
      @Suppress("UNCHECKED_CAST", "BlockingMethodInNonBlockingContext")
      return future.get() as T
    } catch (e: ExecutionException) {
      throw e.cause ?: e // unwrap original cause from ExecutionException
    }
  }
  // slow path -- suspend
  return suspendCancellableCoroutine { cont: CancellableContinuation<T> ->
    val consumer = ContinuationHandler(cont)
    handle(consumer)
    cont.invokeOnCancellation {
      future.cancel(true)
      consumer.cont = null // shall clear reference to continuation to aid GC
    }
  }
}

private class ContinuationHandler<T>(
  @Volatile @JvmField var cont: Continuation<T>?
) : BiFunction<T?, Throwable?, Unit> {
  @Suppress("UNCHECKED_CAST")
  override fun apply(result: T?, exception: Throwable?) {
    val cont = this.cont ?: return // atomically read current value unless null
    if (exception == null) {
      // the future has completed normally
      cont.resume(result as T)
    } else {
      // the future has completed with an exception, unwrap it to provide consistent view of .await() result and to propagate only original exception
      cont.resumeWithException((exception as? CompletionException)?.cause ?: exception)
    }
  }
}

/**
 * Maps a flow or results to a flow of a mapped result
 */
fun <T, R> Flow<Result<T>>.mapCatching(mapper: suspend (T) -> R): Flow<Result<R>> =
  map { it.mapCatching { value -> mapper(value) } }

@Deprecated("Same as cancelAndJoin", ReplaceWith("cancelAndJoin()"))
suspend fun CoroutineScope.cancelAndJoinSilently(): Unit = cancelAndJoin()

/**
 * @see [Job.cancelAndJoin]
 */
suspend fun CoroutineScope.cancelAndJoin() {
  val cs = this
  cs.coroutineContext[Job]?.cancelAndJoin() ?: error("Missing Job in $this")
}

/**
 * Await the deferred value and cancel if the waiting was canceled
 */
suspend fun <T> Deferred<T>.awaitCancelling(): T {
  return try {
    await()
  }
  catch (ce: CancellationException) {
    if (!isCompleted) cancel()
    throw ce
  }
}

@ApiStatus.Internal
fun <T : Any> ExtensionPointName<T>.extensionListFlow(): Flow<List<T>> =
  channelFlow<List<T>> {
    addExtensionPointListener(this, object : ExtensionPointListener<T> {
      override fun extensionAdded(extension: T, pluginDescriptor: PluginDescriptor) {
        launch { send(extensionList) }
      }

      override fun extensionRemoved(extension: T, pluginDescriptor: PluginDescriptor) {
        launch { send(extensionList) }
      }
    })
    send(extensionList)
  }

/**
 * The extensions of the extension point as a state. The state follows the changes of the extension point while [cs] is active.
 */
@ApiStatus.Internal
fun <T : Any> ExtensionPointName<T>.extensionListIn(cs: CoroutineScope): StateFlow<List<T>> {
  val extensions = MutableStateFlow(extensionList)
  addChangeListener(cs) { extensions.value = extensionList }
  return extensions.asStateFlow()
}

@ApiStatus.Internal
fun <T : Any> ExtensionPointName<T>.singleExtensionFlow(): Flow<T?> =
  extensionListFlow().map { it.singleOrNull() }

@ApiStatus.Internal
sealed interface ComputedListChange<out V> {
  data class Remove(val atIndex: Int, val length: Int) : ComputedListChange<Nothing>
  data class Insert<V>(val atIndex: Int, val values: List<V>) : ComputedListChange<V>
}

/**
 * Performs a simple array-based diff over different states for the list flow and emits changes.
 * At first, it emits the current value of the list as a sort of baseline. Afterwards, only changes
 * are emitted. To maintain consistency of the list, every single change of this flow MUST be consumed.
 * This flow may skip list updates and conflate them into a single bigger update if collection is not
 * done before a new list update is sent. An update that does not change the list emits nothing.
 *
 * The baseline is emitted in the collecting coroutine without suspension, so a collector that starts in place
 * shows the current list before it suspends.
 *
 * Changes can only be reported for immutable items, as we do not store a deep copy previous state.
 */
@ApiStatus.Internal
fun <T> StateFlow<Iterable<T>>.changesFlow(): Flow<List<ComputedListChange<T>>> = flow {
  val baseline = value.toList()
  emit(if (baseline.isEmpty()) emptyList() else listOf(ComputedListChange.Insert(0, baseline)))
  emitAll(changesAfter(baseline))
}

private fun <T> StateFlow<Iterable<T>>.changesAfter(baseline: List<T>): Flow<List<ComputedListChange<T>>> =
  channelFlow {
    val stateFlow = this@changesAfter

    var list = baseline
    stateFlow.collectLatest {
      val newList = it.toList()

      // Calculate changes
      val computedChanges = withContext(Dispatchers.Default) {
        @Suppress("UNCHECKED_CAST")
        val changes = Diff.buildChanges(
          list.toArray(arrayOf<Any?>()) as Array<T>,
          newList.toArray(arrayOf<Any?>()) as Array<T>
        )?.toList() ?: emptyList()

        buildList {
          // deleted first, because the list of changes should be ordered in a way that's executable
          changes.asReversed().forEach { change ->
            if (change.deleted > 0) {
              add(ComputedListChange.Remove(change.line0, change.deleted))
            }
          }
          changes.forEach { change ->
            if (change.inserted > 0) {
              add(ComputedListChange.Insert(change.line1, newList.subList(change.line1, change.line1 + change.inserted)))
            }
          }
        }
      }

      // the consumer already shows this list
      if (computedChanges.isEmpty()) return@collectLatest

      // Update the inner state and outer state in a single non-cancellable block
      withContext(NonCancellable) {
        send(computedChanges)
        list = newList
      }
    }
  }.buffer(capacity = 1, onBufferOverflow = BufferOverflow.SUSPEND)
// SUSPEND means 'send' will suspend and wait until the previously emitted update is consumed
