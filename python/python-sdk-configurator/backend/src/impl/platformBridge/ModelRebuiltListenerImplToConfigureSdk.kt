package com.intellij.python.sdkConfigurator.backend.impl.platformBridge

import com.intellij.ide.trustedProjects.TrustedProjectsListener
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.Service.Level
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.project.Project
import com.intellij.platform.backend.observation.launchTracked
import com.intellij.platform.backend.observation.trackActivityBlocking
import com.intellij.python.pyproject.model.api.ModelRebuiltListener
import com.intellij.python.pyproject.model.api.awaitFirstModelRebuilt
import com.intellij.python.sdk.backend.PythonActivityKey
import com.intellij.python.sdkConfigurator.backend.impl.configureSdkAutomatically
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock


internal class ModelRebuiltListenerImplToConfigureSdk : ModelRebuiltListener {

  override fun modelRebuilt(project: Project) {
    project.service<MyService>().configure()
  }
}

/** [configureSdkAutomatically] skips an untrusted project, so it runs again when the user trusts the project. */
internal class TrustedProjectsListenerImplToConfigureSdk : TrustedProjectsListener {

  override fun onProjectTrusted(project: Project) {
    project.service<MyService>().configure()
  }
}

@Service(Level.PROJECT)
private class MyService(private val project: Project, private val scope: CoroutineScope) {
  private val configureMutex = Mutex()

  /**
   * The setup is a tracked activity, so `Observation.awaitConfiguration` waits for it. Otherwise the headless warmup ends
   * before the setup, and the exit cancels the setup and drops the interpreter.
   */
  fun configure() {
    project.trackActivityBlocking(PythonActivityKey) {
      setup = scope.launchTracked(Dispatchers.Default) {
        configureMutex.withLock {
          configureSdkAutomatically(project)
        }
      }
    }
  }

  /** The last setup that [configure] started, or `null` before the first one. */
  @Volatile
  private var setup: Job? = null

  /** Suspends until the last setup that [configure] started ends. */
  suspend fun awaitSetup() {
    setup?.join()
  }
}

/**
 * Suspends until the automatic setup of the interpreters of [project] ends: the first build of the Python project model,
 * then the setup that its notice starts. A project without the Python technology sets up nothing, so it returns at once.
 */
internal suspend fun awaitInterpreterSetup(project: Project) {
  awaitFirstModelRebuilt(project)
  project.serviceAsync<MyService>().awaitSetup()
}
