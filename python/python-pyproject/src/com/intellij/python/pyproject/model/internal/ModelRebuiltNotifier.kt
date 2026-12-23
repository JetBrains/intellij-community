package com.intellij.python.pyproject.model.internal

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.python.community.common.PythonTechnology
import com.intellij.python.pyproject.model.api.ModelRebuiltListener
import com.intellij.python.pyproject.model.internal.graph.PyProjectGraphService
import com.intellij.python.pyproject.model.internal.host.HostVersion
import com.intellij.util.messages.Topic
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
  graphs.awaitGraph(write())
  notifyModelRebuilt(project)
}

/**
 * Tell listener that model is rebuilt, so listener (SDK configurator in most cases) might configure SDK automatically.
 *
 * The listeners get nothing while the Python technology of [project] is off, see [PythonTechnology.isEnabled].
 * They get one notification after the next enable instead.
 */
internal suspend fun notifyModelRebuilt(project: Project) {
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
      notifyModelRebuilt(project)
    }
  }
}
