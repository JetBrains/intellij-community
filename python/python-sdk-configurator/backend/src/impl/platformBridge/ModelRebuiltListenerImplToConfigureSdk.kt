package com.intellij.python.sdkConfigurator.backend.impl.platformBridge

import com.intellij.ide.trustedProjects.TrustedProjectsListener
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.Service.Level
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.python.pyproject.model.api.ModelRebuiltListener
import com.intellij.python.sdkConfigurator.backend.impl.configureSdkAutomatically
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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

  fun configure() {
    scope.launch(Dispatchers.Default) {
      configureMutex.withLock {
        configureSdkAutomatically(project)
      }
    }
  }
}
