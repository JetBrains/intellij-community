// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.externalSystem.service.execution

import com.intellij.build.BuildView
import com.intellij.execution.filters.TextConsoleBuilderFactory
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.ui.ConsoleView
import com.intellij.execution.ui.ExecutionConsole
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.externalSystem.execution.ExternalSystemExecutionConsoleManager
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTask
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import org.jetbrains.annotations.ApiStatus

/**
 * A console manager that shows the task output in a text console.
 * The console attaches to the process output only when the build view doesn't print it, see [.getExecutionConsoleSettings].
 * A subclass can add filters to the console and decorate it, but it can't change how the console is created and attached.
 */
@ApiStatus.Internal
abstract class AbstractExternalSystemExecutionConsoleManager : ExternalSystemExecutionConsoleManager<ExecutionConsole, ProcessHandler> {

  /**
   * Checks that the given task belongs to the [external system][.getExternalSystemId] of this manager.
   */
  override fun isApplicableFor(task: ExternalSystemTask): Boolean =
    externalSystemId == task.id.projectSystemId

  override fun attachExecutionConsole(project: Project, task: ExternalSystemTask, env: ExecutionEnvironment?, processHandler: ProcessHandler?): ExecutionConsole {
    checkNotNull(processHandler)
    val executionConsole = createConsoleView(project, task, env)
    executionConsole.attachToProcess(processHandler)
    return executionConsole
  }

  private fun createConsoleView(project: Project, task: ExternalSystemTask, env: ExecutionEnvironment?): ConsoleView {
    val isSingleBuildConsoleView = executionConsoleSettings.isSingleBuildConsoleView
    val isShowInDashboard = BuildView.isShowInDashboard(project, env)
    val executionConsole = TextConsoleBuilderFactory.getInstance().createBuilder(project)
      .setAttachToProcessOutput(!isSingleBuildConsoleView || isShowInDashboard)
      .getConsole()
    for (filter in getCustomExecutionFilters(project, task, env)) {
      executionConsole.addMessageFilter(filter)
    }
    return decorateConsole(project, task, env, executionConsole)
  }

  override fun onOutput(executionConsole: ExecutionConsole, processHandler: ProcessHandler, text: String, processOutputType: Key<*>) {
    processHandler.notifyTextAvailable(text, processOutputType)
  }

  override fun getRestartActions(consoleView: ExecutionConsole): Array<AnAction> = AnAction.EMPTY_ARRAY

  /**
   * Decorates the execution console of the given task.
   */
  protected open fun decorateConsole(project: Project, task: ExternalSystemTask, env: ExecutionEnvironment?, console: ConsoleView): ConsoleView =
    console
}
