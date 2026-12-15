package com.intellij.python.pyproject.model.internal

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.python.community.common.PythonTechnology
import com.intellij.python.pyproject.model.api.ModelRebuiltListener
import com.intellij.python.pyproject.model.internal.graph.NodeKey
import com.intellij.python.pyproject.model.internal.graph.PyProjectGraph
import com.intellij.python.pyproject.model.internal.graph.PyProjectGraphService
import com.intellij.python.pyproject.model.internal.graph.ToolMembership
import com.intellij.python.pyproject.model.internal.host.HostVersion
import com.intellij.util.messages.Topic
import com.intellij.workspaceModel.ide.legacyBridge.findModule
import com.jetbrains.python.sdk.configuration.PyProjectSdkConfigurationExtension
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
  notifyModelRebuilt(project, modulesWithOtherTools(before?.graph, after?.graph))
}

/** The modules whose tools in [after] differ from [before]. An added or a removed module also counts. */
private fun modulesWithOtherTools(before: PyProjectGraph?, after: PyProjectGraph?): Set<ModuleId> {
  val toolsBefore = before.toolsByModule()
  val toolsAfter = after.toolsByModule()
  return (toolsBefore.keys + toolsAfter.keys).filterTo(HashSet()) { toolsBefore[it] != toolsAfter[it] }
}

private fun PyProjectGraph?.toolsByModule(): Map<ModuleId, List<ToolMembership>> =
  this?.projects.orEmpty().mapNotNull { node -> (node.key as? NodeKey.Module)?.let { it.id to node.tools } }.toMap()

/**
 * Tell listener that model is rebuilt, so listener (SDK configurator in most cases) might configure SDK automatically.
 *
 * The tools of a module decide which configurator the model prefers for it. So the cached answers of the configurators
 * for [modulesWithOtherTools] are dropped first, and each listener gets answers for the new tools.
 * The listeners get nothing while the Python technology of [project] is off, see [PythonTechnology.isEnabled].
 * They get one notification after the next enable instead.
 */
internal suspend fun notifyModelRebuilt(project: Project, modulesWithOtherTools: Set<ModuleId>) {
  if (modulesWithOtherTools.isNotEmpty()) {
    val storage = project.workspaceModel.currentSnapshot
    val modules = modulesWithOtherTools.mapNotNull { it.resolve(storage)?.findModule(storage) }
    PyProjectSdkConfigurationExtension.invalidateCached(project, modules)
  }
  if (!PythonTechnology.isEnabled(project)) {
    project.service<ModelRebuiltAfterEnableNotifier>().schedule()
    return
  }
  withContext(Dispatchers.Default) {
    project.messageBus.syncPublisher(MODEL_REBUILD).modelRebuilt(project)
  }
}

@Service(Service.Level.PROJECT)
internal class ModelRebuiltAfterEnableNotifier(private val project: Project, private val scope: CoroutineScope) {
  private val scheduled = AtomicBoolean()

  fun schedule() {
    if (!scheduled.compareAndSet(false, true)) return
    scope.launch {
      PythonTechnology.awaitEnabled(project)
      scheduled.set(false)
      notifyModelRebuilt(project, modulesWithOtherTools = emptySet())
    }
  }
}
