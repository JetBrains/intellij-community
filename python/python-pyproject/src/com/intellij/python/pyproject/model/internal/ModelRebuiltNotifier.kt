package com.intellij.python.pyproject.model.internal

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.platform.workspace.storage.entities
import com.intellij.python.community.common.PythonTechnology
import com.intellij.python.community.common.tools.ToolId
import com.intellij.python.pyproject.model.api.ModelRebuiltListener
import com.intellij.python.pyproject.model.internal.workspaceBridge.PyProjectTomlWorkspaceEntity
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

/** The [PyProjectTomlWorkspaceEntity.participatedTools] of each module of the `pyproject.toml` model. */
internal typealias ToolsByModule = Map<ModuleId, Map<ToolId, ModuleId?>>

/** The tools of each module of the `pyproject.toml` model, as the current workspace model holds them. */
internal fun toolsByModule(project: Project): ToolsByModule =
  project.workspaceModel.currentSnapshot.entities<PyProjectTomlWorkspaceEntity>().associate { it.module.symbolicId to it.participatedTools }

/** The modules whose tools in the current model differ from [before]. An added or a removed module also counts. */
internal fun modulesWithOtherTools(project: Project, before: ToolsByModule): Set<ModuleId> {
  val after = toolsByModule(project)
  return (before.keys + after.keys).filterTo(HashSet()) { before[it] != after[it] }
}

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
