// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.codeInsight

import com.intellij.openapi.Disposable
import com.intellij.openapi.util.Disposer
import com.jetbrains.python.psi.types.TaintTrackingCache
import com.jetbrains.python.psi.types.TaintTrackingCache.CacheKey
import com.jetbrains.python.psi.types.TaintTrackingCache.Outcome
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.LongAdder

/**
 * Counts Python code insight work, including type evaluation, matching, control flow, completion and resolve cache activity.
 * [Counter] holds fixed counters. Cache counters use [CacheKey] names and [Outcome] values.
 *
 * Counting is off by default. Each hook then reads one volatile flag or probe. Tests enable counting with [enable] and read [snapshot].
 * Hooks do not change results.
 *
 * A [snapshot] sums all threads. [countOnCurrentThread] returns the calling thread's values.
 */
@ApiStatus.Internal
object PyCodeInsightCounters {

  /** A counter and its stable name in a [Snapshot]. */
  enum class Counter(val id: String) {
    GET_TYPE_CALLS("type.getType.calls"),
    GET_TYPE_EVALUATIONS("type.getType.evaluations"),
    CONTEXTS_CONSTRUCTED("type.context.constructed"),
    CONTEXT_LOOKUP_MISSES("type.context.lookupMisses"),
    CONTEXT_FULL_INVALIDATIONS("type.context.fullInvalidations"),
    CONTEXT_SCOPED_INVALIDATIONS("type.context.scopedInvalidations"),
    CONTEXT_DROPPED_ENTRIES("type.context.droppedEntries"),
    ASSUME_TYPE_CALLS("type.assumeType.calls"),
    MATCH_STEPS("type.match.steps"),
    TYPE_TRAVERSAL_VISITS("type.traversal.visits"),
    OVERLOAD_CANDIDATES_CHECKED("overload.candidatesChecked"),
    CFG_BUILDS("cfg.builds"),
    CFG_INSTRUCTIONS("cfg.instructions"),

    /** The reachability results that a cache of the data flow keeps. */
    REACHABILITY_ENTRIES("cfg.reachability.entries"),
    SCOPE_GLOBALS_VISITS("scope.globals.visits"),
    COMPLETION_LOOKUP_ITEMS("completion.lookupItems"),
    PATH_CACHE_CLEARS("resolve.pathCache.clears"),
    NAMESPACE_PACKAGE_SCANS("resolve.namespacePackage.scans"),
    STAR_IMPORT_RESOLVES("resolve.starImport.resolves"),
    TYPE_PARAMETER_QUERIES("typing.typeParameterQueries"),
    TYPE_PARAMETER_EVALUATIONS("typing.typeParameterEvaluations"),
    TYPE_PARAMETER_BYPASSES("typing.typeParameterBypasses"),
    DJANGO_TAG_LIBRARY_SCANS("django.tagLibrary.scans"),
    DJANGO_TEMPLATE_LOAD_SCANS("django.template.loadScans"),
    DJANGO_ASSIGNMENT_CALL_SCANS("django.assignment.callScans"),
    DJANGO_SETTINGS_FILE_SCANS("django.settings.fileScans"),
    CSP_PROBLEMS_BUILT("csp.problemsBuilt"),
    CSP_INFERENCE_VARIABLES("csp.inferenceVariables"),
    FUNCTION_MODIFIER_SIBLING_VISITS("psi.function.modifier.siblingVisits"),

    /** The parses of the default and the bound of a PEP 695 type parameter from their text. */
    TYPE_PARAMETER_FRAGMENT_PARSES("type.typeParameter.fragmentParses"),
    DEFINED_BEFORE_INSTRUCTION_VISITS("flow.definedBefore.instructionVisits"),
    CLASS_DECORATOR_METACLASS_RESOLVES("psi.class.decoratorMetaclass.resolves"),
    PYTEST_FIXTURE_SCANS("testing.pytest.fixtureScans"),
    FIXTURE_INDEX_SCANS("pytest.fixture.indexScans"),

    /** The computations of [com.jetbrains.python.psi.resolve.mayHavePackage] for one file and one spec. */
    MAY_HAVE_PACKAGE_COMPUTATIONS("packaging.mayHavePackage.computations"),
    CELERY_TASK_NAME_SEARCHES("celery.taskName.searches"),
  }

  /** The counter values at one moment. */
  data class Snapshot(val counters: Map<String, Long>) {
    operator fun get(counter: Counter): Long = counters[counter.id] ?: 0

    /** Returns the count for [key] and [outcome]. */
    operator fun get(key: CacheKey<*>, outcome: Outcome): Long = get(key.toString(), outcome)

    /** Returns the count for a cache key name and [outcome]. */
    operator fun get(keyName: String, outcome: Outcome): Long = counters["cache.$keyName.${outcome.id}"] ?: 0

    operator fun minus(before: Snapshot): Snapshot =
      Snapshot(counters.mapValues { (key, value) -> value - (before.counters[key] ?: 0) })
  }

  /** The counter values for one thread. */
  class Counts(
    counters: Map<Counter, Long>,
    private val cacheCounters: Map<String, LongArray>,
  ) : Map<Counter, Long> by counters {
    /** Returns the count for [key] and [outcome]. */
    operator fun get(key: CacheKey<*>, outcome: Outcome): Long = get(key.toString(), outcome)

    /** Returns the count for a cache key name and [outcome]. */
    operator fun get(keyName: String, outcome: Outcome): Long = cacheCounters[keyName]?.get(outcome.ordinal) ?: 0
  }

  @Volatile
  private var enabled = false
  private val enablerLock = Any()
  private var enablers = 0
  private val counters = Array(Counter.entries.size) { LongAdder() }
  private val threadCounts = ThreadLocal<LongArray?>()
  private val cacheCounters = ConcurrentHashMap<String, Array<LongAdder>>()
  private val threadCacheCounts = ThreadLocal<MutableMap<String, LongArray>?>()
  private val cacheProbe = TaintTrackingCache.Probe(::recordCacheOutcome)

  @JvmStatic
  val isEnabled: Boolean
    get() = enabled

  @JvmStatic
  fun inc(counter: Counter) {
    if (enabled) add(counter, 1)
  }

  @JvmStatic
  fun add(counter: Counter, value: Long) {
    if (!enabled) return
    counters[counter.ordinal].add(value)
    threadCounts.get()?.let { it[counter.ordinal] += value }
  }

  @JvmStatic
  fun snapshot(): Snapshot {
    val values = Counter.entries.associate { it.id to counters[it.ordinal].sum() }.toMutableMap()
    for ((keyName, outcomes) in cacheCounters) {
      for (outcome in Outcome.entries) {
        values["cache.$keyName.${outcome.id}"] = outcomes[outcome.ordinal].sum()
      }
    }
    return Snapshot(values)
  }

  /**
   * Runs [action] with the counting on and returns the counter values of the calling thread only.
   * The work of other threads does not count. A nested call also adds its counts to the outer call.
   */
  @TestOnly
  @JvmStatic
  fun countOnCurrentThread(action: () -> Unit): Counts {
    val outer = threadCounts.get()
    val outerCache = threadCacheCounts.get()
    val counts = LongArray(Counter.entries.size)
    val cacheCounts = HashMap<String, LongArray>()
    val disposable = Disposer.newDisposable("PyCodeInsightCounters.countOnCurrentThread")
    enable(disposable)
    threadCounts.set(counts)
    threadCacheCounts.set(cacheCounts)
    try {
      action()
    }
    finally {
      threadCounts.set(outer)
      threadCacheCounts.set(outerCache)
      Disposer.dispose(disposable)
    }
    if (outer != null) {
      for (index in counts.indices) outer[index] += counts[index]
    }
    if (outerCache != null) {
      for ((keyName, values) in cacheCounts) {
        val outerValues = outerCache.getOrPut(keyName) { LongArray(Outcome.entries.size) }
        for (index in values.indices) outerValues[index] += values[index]
      }
    }
    return Counts(Counter.entries.associateWith { counts[it.ordinal] }, cacheCounts)
  }

  private fun recordCacheOutcome(key: CacheKey<*>, outcome: Outcome) {
    if (!enabled) return
    val keyName = key.toString()
    cacheCounters.computeIfAbsent(keyName) { Array(Outcome.entries.size) { LongAdder() } }[outcome.ordinal].increment()
    threadCacheCounts.get()?.getOrPut(keyName) { LongArray(Outcome.entries.size) }?.let { it[outcome.ordinal]++ }
  }

  /** Turns the counting on until [parentDisposable] is disposed. */
  @TestOnly
  @JvmStatic
  fun enable(parentDisposable: Disposable) {
    synchronized(enablerLock) {
      enablers++
      enabled = true
      TaintTrackingCache.probe = cacheProbe
    }
    // An object, not a lambda: a lambda that captures nothing is one shared instance, and the Disposer keeps an instance once.
    Disposer.register(parentDisposable, object : Disposable {
      override fun dispose() {
        synchronized(enablerLock) {
          enablers--
          enabled = enablers > 0
          TaintTrackingCache.probe = if (enabled) cacheProbe else null
        }
      }
    })
  }
}
