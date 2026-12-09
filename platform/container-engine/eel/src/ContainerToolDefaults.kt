// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.platform.containerEngine.EngineCliTimeout
import com.intellij.platform.containerEngine.EngineConnectionKey
import com.intellij.platform.containerEngine.EngineProvider
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.eel.EelDescriptor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private val LOG = logger<ToolDefaultCache>()

/**
 * The time in which a tool default is current. After this time, a listing uses the tool default and refreshes it in the background.
 *
 * We chose 10 seconds at random. No benchmark backs this value, so you can change it freely.
 * It must be longer than the period of the dialog "Connect to Remote", which lists every 3 seconds.
 */
internal val TOOL_DEFAULT_TTL: Duration = 10.seconds

/** The tool default of an engine. It is the current context of the tool: the context that the tool uses for a command without a context. */
internal sealed interface ToolDefault {
  /** The tool answered. [context] is null for an engine without a named context. */
  class Known(val context: String?) : ToolDefault

  /** The tool gave no answer, and no older answer exists. [isExecutableAbsent] is true when the tool is absent. */
  class Unknown(val failure: ContainerFailure, val isExecutableAbsent: Boolean) : ToolDefault
}

/**
 * The identity of a tool default: the provider, the environment and the parameters of the call.
 * The parameters hold the custom executable, so a new CLI path gets a new entry.
 */
internal data class ToolDefaultKey(
  val providerId: EngineProviderId,
  val environmentKey: EngineConnectionKey,
  val parameters: Map<String, String>,
)

/** The owner of the application [ToolDefaultCache]. The scope of the service owns each call of a tool default. */
@Service(Service.Level.APP)
internal class ContainerToolDefaults(scope: CoroutineScope) {
  val cache: ToolDefaultCache = ToolDefaultCache(scope)

  companion object {
    fun cache(): ToolDefaultCache = service<ContainerToolDefaults>().cache
  }
}

/**
 * The last tool default of each engine.
 *
 * A call of the tool runs in [scope], so the cancellation of [scope] cancels each call.
 * At most one call runs for a [ToolDefaultKey].
 * A caller without a known answer waits for that call. A caller with a known answer never waits.
 * An answer older than [TOOL_DEFAULT_TTL] is used at once, and a background call refreshes it.
 * A failed call keeps the known answer and restarts its time. The next refresh waits for one [TOOL_DEFAULT_TTL].
 * A call that finds the tool absent removes the answer, and [changes] gives a value.
 * A failed call with no known answer keeps its failure for one [TOOL_DEFAULT_TTL]. A caller in that time gets the failure at once.
 * After that time, or after [dropKeptFailure], the next caller waits for a new call.
 * [changes] gives a value when a refresh gives a context that differs from the answer that it replaced, or removes the answer.
 * The result of an older call never replaces the result of a newer call.
 */
internal class ToolDefaultCache(
  private val scope: CoroutineScope,
  private val timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic,
) {
  private class Answer(val context: String?, val mark: ComparableTimeMark)

  private sealed interface Outcome {
    class Success(val context: String?) : Outcome

    class Failed(val failure: ContainerFailure, val isExecutableAbsent: Boolean) : Outcome
  }

  /** A failed call with no known answer, and the time of the call. */
  private class KeptFailure(val failed: Outcome.Failed, val mark: ComparableTimeMark)

  /** The fields change only under the lock of the entry. */
  private class Entry {
    var answer: Answer? = null
    var keptFailure: KeptFailure? = null
    var inFlight: Deferred<Outcome>? = null
    var inFlightSeq: Long = 0
    var appliedSeq: Long = 0
    var lastSeq: Long = 0
  }

  private val entries = ConcurrentHashMap<ToolDefaultKey, Entry>()

  private val mutableChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

  /**
   * Gives a value when a refresh gives a context that differs from the answer that it replaced, or removes the answer.
   * It gives no value for the first answer, for an equal answer, or for a failure that keeps the answer.
   * A collector that is slow can miss a value, but it gets the last one.
   */
  val changes: Flow<Unit> = mutableChanges.asSharedFlow()

  /**
   * Returns the tool default of [key]. [name] is the name of the engine without its context, for a failure text.
   * [timeout] limits the call of the tool.
   * Without a known answer, the function waits for the call of the tool.
   */
  suspend fun get(
    provider: EngineProvider,
    environment: EelDescriptor,
    key: ToolDefaultKey,
    name: String,
    timeout: Duration,
  ): ToolDefault {
    val entry = entries.computeIfAbsent(key) { Entry() }
    val call = synchronized(entry) {
      val answer = entry.answer
      if (answer != null) {
        val isExpired = answer.mark.elapsedNow() >= TOOL_DEFAULT_TTL
        if (isExpired && entry.inFlight == null) start(entry, provider, environment, key.parameters, name, timeout)
        return ToolDefault.Known(answer.context)
      }
      val kept = entry.keptFailure
      if (kept != null && kept.mark.elapsedNow() < TOOL_DEFAULT_TTL) {
        return ToolDefault.Unknown(kept.failed.failure, kept.failed.isExecutableAbsent)
      }
      entry.inFlight ?: start(entry, provider, environment, key.parameters, name, timeout)
    }
    return when (val outcome = call.await()) {
      is Outcome.Success -> ToolDefault.Known(outcome.context)
      is Outcome.Failed -> ToolDefault.Unknown(outcome.failure, outcome.isExecutableAbsent)
    }
  }

  /**
   * Drops the kept failure of each entry of [providerId]. An explicit retry of the user calls it.
   * The next [get] of such an entry without a known answer calls the tool again. A known answer stays.
   */
  fun dropKeptFailure(providerId: EngineProviderId) {
    for ((key, entry) in entries) {
      if (key.providerId == providerId) synchronized(entry) { entry.keptFailure = null }
    }
  }

  /** Waits for each running call. A test uses it. */
  internal suspend fun awaitCalls() {
    for (entry in entries.values) synchronized(entry) { entry.inFlight }?.join()
  }

  /** Starts the call under the lock of [entry]. */
  private fun start(
    entry: Entry,
    provider: EngineProvider,
    environment: EelDescriptor,
    parameters: Map<String, String>,
    name: String,
    timeout: Duration,
  ): Deferred<Outcome> {
    val seq = ++entry.lastSeq
    val deferred = scope.async(start = CoroutineStart.LAZY) {
      try {
        val outcome = callTool(provider, environment, parameters, name, timeout)
        synchronized(entry) { apply(entry, seq, outcome) }
        outcome
      }
      finally {
        synchronized(entry) { if (entry.inFlightSeq == seq) entry.inFlight = null }
      }
    }
    entry.inFlight = deferred
    entry.inFlightSeq = seq
    deferred.start()
    return deferred
  }

  private fun apply(entry: Entry, seq: Long, outcome: Outcome) {
    if (seq <= entry.appliedSeq) return
    entry.appliedSeq = seq
    val replaced = entry.answer
    when (outcome) {
      is Outcome.Success -> {
        entry.answer = Answer(outcome.context, timeSource.markNow())
        entry.keptFailure = null
        if (replaced != null && replaced.context != outcome.context) mutableChanges.tryEmit(Unit)
      }
      is Outcome.Failed -> {
        entry.answer = if (outcome.isExecutableAbsent || replaced == null) null else Answer(replaced.context, timeSource.markNow())
        entry.keptFailure = if (entry.answer == null) KeptFailure(outcome, timeSource.markNow()) else null
        if (replaced != null && entry.answer == null) mutableChanges.tryEmit(Unit)
      }
    }
  }

  private suspend fun callTool(
    provider: EngineProvider,
    environment: EelDescriptor,
    parameters: Map<String, String>,
    name: String,
    timeout: Duration,
  ): Outcome {
    val result = try {
      // The outer limit is a backstop. The launcher ends the process at the limit.
      withContext(EngineCliTimeout(timeout)) {
        withTimeoutOrNull(timeout + CLI_TIMEOUT_MARGIN) { provider.toolDefaultContext(environment, parameters) }
      }
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      LOG.warn("Cannot find the tool default of ${provider.id} in $environment", e)
      val failure = ContainerFailure(
        summaryOf(ContainerEelUnavailableException.Reason.FAILURE),
        ContainerEngineEelBundle.message("container.list.failed"),
        listOfNotNull(e.message),
      )
      return Outcome.Failed(failure, isExecutableAbsent = false)
    }
    LOG.debug { "The tool default of ${provider.id} in $environment: ${result?.javaClass?.simpleName}" }
    return when (result) {
      is EngineResult.Success -> Outcome.Success(result.value)
      null -> Outcome.Failed(
        ContainerFailure(
          ContainerEngineEelBundle.message("container.summary.no.answer"),
          ContainerEngineEelBundle.message("container.list.timeout", timeout.inWholeSeconds.coerceAtLeast(1).toString()),
        ),
        isExecutableAbsent = false,
      )
      is EngineResult.MissingPrerequisite -> Outcome.Failed(result.toContainerFailure(), result.isExecutableAbsent)
      is EngineResult.Failure -> Outcome.Failed(result.toContainerFailure(name), isExecutableAbsent = false)
      EngineResult.Unsupported, EngineResult.MissingContainer -> Outcome.Failed(
        ContainerFailure(
          summaryOf(ContainerEelUnavailableException.Reason.UNSUPPORTED),
          ContainerEngineEelBundle.message("container.list.failed"),
        ),
        isExecutableAbsent = false,
      )
    }
  }
}
