package com.intellij.python.pyproject.model.api

import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.project.Project
import com.intellij.python.pyproject.model.internal.FirstModelRebuilt
import org.jetbrains.annotations.ApiStatus

fun interface ModelRebuiltListener {
  /**
   * Topic called right after project was rebuilt from pyproject.toml
   */
  fun modelRebuilt(project: Project)
}

/**
 * Suspends until the listeners of [ModelRebuiltListener] first hear of [project]: after the first build of the model, or
 * at once when the model is off. A listener starts its work inside the call, such as the setup of the interpreters, so
 * the work has started when this returns.
 */
@ApiStatus.Internal
suspend fun awaitFirstModelRebuilt(project: Project) {
  project.serviceAsync<FirstModelRebuilt>().notified.await()
}
