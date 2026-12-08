// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.platform.containerEngine.EngineConnectionKey
import com.intellij.platform.containerEngine.EngineProvider
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.eel.EelDescriptor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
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

/** The tool default of an engine: the context that the tool uses for a command without a context. */
internal sealed interface ToolDefault {
  /** The tool answered. [context] is null for an engine without a named context. */
  class Known(val context: String?) : ToolDefault

  /** The tool gave no answer, and no older answer exists. [isExecutableAbsent] is true when the tool is absent. */
  class Unknown(val failure: ContainerFailure, val isExecutableAbsent: Boolean) : ToolDefault
}

/** What [ToolDefaultCache.lookup] knows about a tool default without I/O. */
internal sealed interface CachedToolDefault {
  /** The last known answer of the tool. */
  class Known(val context: String?) : CachedToolDefault

  /** The last call failed, or the tool is absent, and no answer is known. */
  data object Unavailable : CachedToolDefault
}

/** The identity of a tool default: the provider, the environment and the parameters of the connection without a context. */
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
 * A failed call keeps the known answer. A call that finds the tool absent removes it.
 * The result of an older call never replaces the result of a newer call.
 */
internal class ToolDefaultCache(
  private val scope: CoroutineScope,
  private val timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic,
) {
  private class Answer(val context: String?, val mark: kotlin.time.ComparableTimeMark)

  private sealed interface Outcome {
    class Success(val context: String?) : Outcome

    class Failed(val failure: ContainerFailure, val isExecutableAbsent: Boolean) : Outcome
  }

  /** The fields change only under the lock of the entry. */
  private class Entry {
    var answer: Answer? = null
    var isUnavailable: Boolean = false
    var inFlight: Deferred<Outcome>? = null
    var inFlightSeq: Long = 0
    var appliedSeq: Long = 0
    var lastSeq: Long = 0
  }

  private val entries = ConcurrentHashMap<ToolDefaultKey, Entry>()

  /** Returns what the cache knows about [key], or null when it knows nothing. The function does no I/O. */
  fun lookup(key: ToolDefaultKey): CachedToolDefault? {
    val entry = entries[key] ?: return null
    return synchronized(entry) {
      entry.answer?.let { CachedToolDefault.Known(it.context) } ?: if (entry.isUnavailable) CachedToolDefault.Unavailable else null
    }
  }

  /**
   * Returns the tool default of [key]. [name] names the connection in a failure text. [timeout] limits the call of the tool.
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
      entry.inFlight ?: start(entry, provider, environment, key.parameters, name, timeout)
    }
    return when (val outcome = call.await()) {
      is Outcome.Success -> ToolDefault.Known(outcome.context)
      is Outcome.Failed -> ToolDefault.Unknown(outcome.failure, outcome.isExecutableAbsent)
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
    when (outcome) {
      is Outcome.Success -> {
        entry.answer = Answer(outcome.context, timeSource.markNow())
        entry.isUnavailable = false
      }
      is Outcome.Failed -> {
        if (outcome.isExecutableAbsent) entry.answer = null
        if (entry.answer == null) entry.isUnavailable = true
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
      withTimeoutOrNull(timeout) { provider.toolDefaultContext(environment, parameters) }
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
      is EngineResult.MissingPrerequisite -> Outcome.Failed(
        ContainerFailure(summaryOf(ContainerEelUnavailableException.Reason.MISSING_PREREQUISITE), result.reason),
        result.isExecutableAbsent,
      )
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
