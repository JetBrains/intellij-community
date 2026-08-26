// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.codeInsight

import com.intellij.openapi.Disposable
import com.intellij.openapi.util.Disposer
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import java.util.concurrent.atomic.LongAdder

/**
 * Counts the work of the Python code insight. For the native Python support, it counts type evaluations, type contexts,
 * the invalidations of the type contexts and the cache entries that they drop, type matches, type walks, overload checks,
 * control flow builds, the reachability results that the data flow keeps, the scopes visited for `global` names,
 * completion lookup items and resolve path cache clears.
 * For the Django template support of the Django plugin, it counts the scans of the tag libraries and of the `{% load %}`
 * tags of a template, and the scans for the calls that get the value of an assignment. For the constraint solver of the
 * native type inference, it counts the constraint problems built and the inference variables added to them, which tell
 * a larger problem from a problem built more than once.
 * For generic classes, it counts type parameter queries, evaluations, and cache bypasses.
 * For the pytest support, it counts the stub index scans for the fixture decorators.
 * For the Celery support, it counts the string searches for the task names of a function.
 * [Counter] is a closed set, so the counters of a plugin that builds on the Python support are here too.
 *
 * The counting is off by default. Then each hook costs one volatile read. A test turns the counting on with [enable],
 * runs an action, and compares two [snapshot] values. The hooks do not change a result.
 *
 * A counter in a [snapshot] is a sum over all threads. [countOnCurrentThread] counts the calling thread only.
 */
@ApiStatus.Internal
object PyCodeInsightCounters {

  /** A counter and its stable name in a [Snapshot]. */
  enum class Counter(val id: String) {
    GET_TYPE_CALLS("type.getType.calls"),
    GET_TYPE_CACHE_HITS("type.getType.cacheHits"),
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

    operator fun minus(before: Snapshot): Snapshot =
      Snapshot(counters.mapValues { (key, value) -> value - (before.counters[key] ?: 0) })
  }

  @Volatile
  private var enabled = false
  private val enablerLock = Any()
  private var enablers = 0
  private val counters = Array(Counter.entries.size) { LongAdder() }
  private val threadCounts = ThreadLocal<LongArray?>()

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
  fun snapshot(): Snapshot = Snapshot(Counter.entries.associate { it.id to counters[it.ordinal].sum() })

  /**
   * Runs [action] with the counting on and returns the counter values of the calling thread only.
   * The work of other threads does not count. A nested call also adds its counts to the outer call.
   */
  @TestOnly
  @JvmStatic
  fun countOnCurrentThread(action: () -> Unit): Map<Counter, Long> {
    val outer = threadCounts.get()
    val counts = LongArray(Counter.entries.size)
    val disposable = Disposer.newDisposable("PyCodeInsightCounters.countOnCurrentThread")
    enable(disposable)
    threadCounts.set(counts)
    try {
      action()
    }
    finally {
      threadCounts.set(outer)
      Disposer.dispose(disposable)
    }
    if (outer != null) {
      for (index in counts.indices) outer[index] += counts[index]
    }
    return Counter.entries.associateWith { counts[it.ordinal] }
  }

  /** Turns the counting on until [parentDisposable] is disposed. */
  @TestOnly
  @JvmStatic
  fun enable(parentDisposable: Disposable) {
    synchronized(enablerLock) {
      enablers++
      enabled = true
    }
    // An object, not a lambda: a lambda that captures nothing is one shared instance, and the Disposer keeps an instance once.
    Disposer.register(parentDisposable, object : Disposable {
      override fun dispose() {
        synchronized(enablerLock) {
          enablers--
          enabled = enablers > 0
        }
      }
    })
  }
}
