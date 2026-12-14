// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.service.modelAction

import com.intellij.gradle.toolingExtension.impl.modelAction.GradleModelFetchAction
import com.intellij.gradle.toolingExtension.modelAction.GradleModelFetchPhase
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.util.registry.Registry
import org.gradle.tooling.BuildActionExecuter
import org.gradle.tooling.LongRunningOperation
import org.gradle.tooling.ProjectConnection
import org.gradle.tooling.StreamedValueListener
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.gradle.service.GradleFileModificationTracker
import org.jetbrains.plugins.gradle.service.execution.GradleExecutionHelper
import org.jetbrains.plugins.gradle.service.project.DefaultProjectResolverContext
import org.jetbrains.plugins.gradle.statistics.GradleSyncCollector

private val LOG = logger<GradleModelFetchActionRunner>()

/**
 * Sets up and runs the [BuildActionExecuter] for the [modelFetchAction] in the current [resolverContext].
 *
 * The [BuildActionExecuter] runs in phased mode. Phased mode injects build actions into different parts of the Gradle build.
 * It also schedules the tasks to run after the model fetch.
 */
@ApiStatus.Internal
class GradleModelFetchActionRunner private constructor(
  private val connection: ProjectConnection,
  private val resolverContext: DefaultProjectResolverContext,
  private val modelFetchAction: GradleModelFetchAction,
  private val modelFetchActionListener: GradleModelFetchActionListener,
) {

  /**
   * Fetches the Gradle models that have been populated as a result of running the [GradleModelFetchAction] against the Gradle tooling API.
   */
  private fun runBuildAction() {
    // Optionally tell Gradle daemon there were recent file changes
    if (Registry.`is`("gradle.report.recently.saved.paths")) {
      notifyConnectionAboutChangedPaths()
    }

    val resultHandler = GradleModelFetchActionResultHandlerBridge(resolverContext, modelFetchAction, modelFetchActionListener)
    runPhasedBuildAction(resultHandler)
    resultHandler.collectAllEvents()
  }

  private fun notifyConnectionAboutChangedPaths() {
    ApplicationManager.getApplication()
      .getService(GradleFileModificationTracker::class.java)
      .notifyConnectionAboutChangedPaths(connection)
  }

  /**
   * Creates the [BuildActionExecuter] to be used to run the [GradleModelFetchAction].
   */
  private fun runPhasedBuildAction(resultHandler: GradleModelFetchActionResultHandlerBridge) {
    modelFetchAction.isUseProjectsLoadedPhase = true
    connection.action()
      .projectsLoaded(modelFetchAction, resultHandler.asProjectLoadedResultHandler())
      .buildFinished(modelFetchAction, resultHandler.asBuildFinishedResultHandler())
      .build()
      .prepareOperationForSync()
      .withStreamedValueListener(resultHandler.asStreamValueListener())
      .forTasks(emptyList()) // this will allow setting up Gradle StartParameter#taskNames using model builders
      .run(resultHandler.asResultHandler())
  }

  private fun <T : LongRunningOperation> T.prepareOperationForSync(): T {
    GradleExecutionHelper.prepareForExecution(this, resolverContext)
    return this
  }

  private fun <T : BuildActionExecuter<*>> T.withStreamedValueListener(listener: StreamedValueListener): T {
    if (resolverContext.isStreamingModelFetchingEnabled) {
      modelFetchAction.isUseStreamedValues = true
      setStreamedValueListener(listener)
    }
    return this
  }

  companion object {

    private fun runBuildAction(
      connection: ProjectConnection,
      resolverContext: DefaultProjectResolverContext,
      modelFetchAction: GradleModelFetchAction,
      modelFetchActionListener: GradleModelFetchActionListener,
    ) {
      GradleModelFetchActionRunner(connection, resolverContext, modelFetchAction, modelFetchActionListener).runBuildAction()
    }

    @JvmStatic
    fun runAndTraceBuildAction(
      connection: ProjectConnection,
      resolverContext: DefaultProjectResolverContext,
      modelFetchAction: GradleModelFetchAction,
      modelFetchActionListener: GradleModelFetchActionListener,
    ) {
      GradleSyncCollector.ModelFetchCollector(resolverContext).use { collector ->
        val modelFetchActionListenerWithTrace = object : GradleModelFetchActionListener by modelFetchActionListener {
          override suspend fun onModelFetchPhaseCompleted(phase: GradleModelFetchPhase) {
            modelFetchActionListener.onModelFetchPhaseCompleted(phase)
            collector.logModelFetchPhaseCompleted(phase)
          }

          override suspend fun onModelFetchFailed(exception: Throwable) {
            modelFetchActionListener.onModelFetchFailed(exception)
            collector.logModelFetchFailure(exception)
          }
        }
        runBuildAction(connection, resolverContext, modelFetchAction, modelFetchActionListenerWithTrace)
      }
    }
  }
}
