package com.intellij.python.pyproject.model.internal

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.python.community.common.PythonTechnology
import com.intellij.python.pyproject.model.api.ModelRebuiltListener
import com.intellij.python.pyproject.model.internal.graph.PyProjectGraphService
import com.intellij.python.pyproject.model.internal.host.HostRead
import com.intellij.python.pyproject.model.internal.host.HostVersion
import com.intellij.util.messages.Topic
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.sdk.configuration.PyProjectSdkConfigurationExtension
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting
import java.util.concurrent.atomic.AtomicBoolean

@Topic.ProjectLevel
@VisibleForTesting
@get:ApiStatus.Internal
val MODEL_REBUILD: Topic<ModelRebuiltListener> = Topic(ModelRebuiltListener::class.java, Topic.BroadcastDirection.NONE)

/**
 * Runs [write], waits until the graph holds its result, and then tells the listeners that the model is rebuilt.
 *
 * A listener, such as the SDK configurator, reads the projects. The wait makes sure that it sees the projects that
 * [write] wrote. If the wait times out, the listeners still get the notice, so the model never stops for good.
 */
internal suspend fun writeAndNotifyModelRebuilt(project: Project, write: suspend () -> HostVersion) {
  val graphs = PyProjectGraphService.getInstance(project)
  val before = graphs.awaitCurrentGraph()
  val written = write()
  val after = graphs.awaitGraph(written) ?: graphs.graph.value
  notifyModelRebuilt(project, pyProjectsWithOtherTools(before, after))
}

/**
 * The projects whose tools in [after] differ from [before]. An added or a removed project also counts. A project comes
 * from [after], else from [before] when [after] has no such project.
 */
private fun pyProjectsWithOtherTools(before: HostRead?, after: HostRead?): Set<PyProject> {
  val toolsBefore = before?.graph?.projects.orEmpty().associate { it.key to it.tools }
  val toolsAfter = after?.graph?.projects.orEmpty().associate { it.key to it.tools }
  return (toolsBefore.keys + toolsAfter.keys)
    .filter { toolsBefore[it] != toolsAfter[it] }
    .mapNotNullTo(HashSet()) { key -> after?.pyProjects[key] ?: before?.pyProjects[key] }
}

/**
 * Tell listener that model is rebuilt, so listener (SDK configurator in most cases) might configure SDK automatically.
 *
 * The tools of a project decide which configurator the model prefers for it. So the cached answers of the configurators
 * for [pyProjectsWithOtherTools] are dropped first, and each listener gets answers for the new tools.
 * The listeners get nothing while the Python technology of [project] is off, see [PythonTechnology.isEnabled].
 * They get one notification after the next enable instead.
 */
internal suspend fun notifyModelRebuilt(project: Project, pyProjectsWithOtherTools: Set<PyProject>) {
  pyProjectsWithOtherTools.forEach(PyProjectSdkConfigurationExtension::invalidateCached)
  if (!PythonTechnology.isEnabled(project)) {
    project.service<ModelRebuiltAfterEnableNotifier>().schedule()
    return
  }
  withContext(Dispatchers.Default) {
    project.messageBus.syncPublisher(MODEL_REBUILD).modelRebuilt(project)
  }
  // After the listeners, so a listener that starts a setup has started it, see [awaitFirstModelRebuilt].
  project.service<FirstModelRebuilt>().notified.complete(Unit)
}

/** Completes when the listeners of [MODEL_REBUILD] first hear of [project], see [awaitFirstModelRebuilt]. */
@Service(Service.Level.PROJECT)
internal class FirstModelRebuilt {
  val notified: CompletableDeferred<Unit> = CompletableDeferred()
}

@Service(Service.Level.PROJECT)
internal class ModelRebuiltAfterEnableNotifier(private val project: Project, private val scope: CoroutineScope) {
  private val scheduled = AtomicBoolean()

  fun schedule() {
    if (!scheduled.compareAndSet(false, true)) return
    scope.launch {
      PythonTechnology.awaitEnabled(project)
      scheduled.set(false)
      notifyModelRebuilt(project, pyProjectsWithOtherTools = emptySet())
    }
  }
}
