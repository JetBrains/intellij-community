// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.internal.graph

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.project.Project
import com.intellij.python.pyproject.model.internal.host.HostRead
import com.intellij.python.pyproject.model.internal.host.HostVersion
import com.intellij.python.pyproject.model.internal.host.PyProjectHost
import com.intellij.python.pyproject.model.internal.host.createPyProjectHost
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.sdk.configuration.PyProjectSdkConfigurationExtension
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.annotations.VisibleForTesting
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

private val logger = fileLogger()

/** How long [PyProjectGraphService.awaitGraph] waits. A pass takes milliseconds, so this is only a guard. */
private val AWAIT_GRAPH_TIMEOUT = 1.minutes

/**
 * Reads the graph of the Python projects from the host, see [PyProjectHost].
 *
 * A pass reads the host on each change of the host and on each [requestPass]. The passes are conflated, because each
 * one reads the whole host. A pass publishes its read to [graph] only when the read is not the same as the last one,
 * see [HostRead.isSameAs]. Then it sets [lastPass] to the graph that it left and the version of its read.
 *
 * The tools of a project decide which configurator the model prefers for it. So a pass drops the cached answers of the
 * configurators for each project with other tools before it publishes the read. A reader of the new graph then never
 * gets an answer for the old one.
 *
 * Only a pass sets [lastPass]. An event of the host can come late, and a silent update of the host sends no event,
 * but each pass reads the version itself. So [awaitGraph] does not depend on the events of the host.
 */
@Service(Service.Level.PROJECT)
internal class PyProjectGraphService @VisibleForTesting constructor(
  /** The host of the projects, for the mode of the IDE. */
  val host: PyProjectHost,
  scope: CoroutineScope,
  private val awaitTimeout: Duration,
) {
  constructor(project: Project, scope: CoroutineScope) : this(createPyProjectHost(project, scope), scope, AWAIT_GRAPH_TIMEOUT)

  // Declared before `init`: the pass reads these fields. A dispatch can start it before the constructor ends.
  private val graphState = MutableStateFlow<HostRead?>(null)
  private val lastPassState = MutableStateFlow<Pass?>(null)

  /** A counter, so that a request before the pass collects is not lost: a state flow gives its value to a new collector. */
  private val passRequests = MutableStateFlow(0L)

  /** The last read that the pass published. `null` before the first pass. */
  val graph: StateFlow<HostRead?> = graphState.asStateFlow()

  /**
   * The last pass, also a pass that published nothing. `null` before the first pass. One value holds the graph and the
   * version, so a reader never sees the version of one pass with the graph of another.
   */
  val lastPass: StateFlow<Pass?> = lastPassState.asStateFlow()

  init {
    scope.launch {
      merge(host.changes, passRequests.map { })
        .conflate()
        .collect {
          val read = host.currentSnapshot.read()
          val last = graphState.value
          val graph = if (last == null || !last.isSameAs(read)) {
            pyProjectsWithOtherTools(last, read).forEach(PyProjectSdkConfigurationExtension::invalidateCached)
            graphState.value = read
            read
          }
          else last
          lastPassState.value = Pass(graph, read.version)
        }
    }
  }

  /** Starts a pass. A pass that runs now does not count, because it can have read the host before the call. */
  fun requestPass() {
    passRequests.update { it + 1 }
  }

  /**
   * Suspends until a pass has read the host at [version] or later, and returns the graph that the pass left.
   *
   * It starts a pass. That pass reads a version at [version] or later, because [version] is already written. So the wait
   * ends also when the host sends no event for the write. Gives up after the timeout, reports an error and returns `null`.
   */
  suspend fun awaitGraph(version: HostVersion): HostRead? {
    requestPass()
    val pass = withTimeoutOrNull(awaitTimeout) { lastPassState.filterNotNull().first { it.seenVersion >= version } }
    if (pass == null) {
      logger.error("No pass of the Python project graph read version ${version.value} in $awaitTimeout, the last pass read ${lastPassState.value?.seenVersion?.value}")
      return null
    }
    return pass.graph
  }

  /** [awaitGraph] for the current version of the host: the graph of every write that ended before the call. */
  suspend fun awaitCurrentGraph(): HostRead? = awaitGraph(host.currentSnapshot.version)

  /** A pass: the graph that it left, published now or before, and the version of its read. */
  class Pass(val graph: HostRead, val seenVersion: HostVersion)

  companion object {
    fun getInstance(project: Project): PyProjectGraphService = project.service()
  }
}

/**
 * The projects whose tools in [after] differ from [before]. An added or a removed project also counts. A project comes
 * from [after], else from [before] when [after] has no such project. A first read has no earlier one, so it gives none.
 */
private fun pyProjectsWithOtherTools(before: HostRead?, after: HostRead): Set<PyProject> {
  if (before == null) return emptySet()
  val toolsBefore = before.graph.projects.associate { it.key to it.tools }
  val toolsAfter = after.graph.projects.associate { it.key to it.tools }
  return (toolsBefore.keys + toolsAfter.keys)
    .filter { toolsBefore[it] != toolsAfter[it] }
    .mapNotNullTo(HashSet()) { key -> after.pyProjects[key] ?: before.pyProjects[key] }
}
