// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.pycharm.community.ide.impl.newProjectWizard.welcome

import com.intellij.internal.statistic.eventLog.EventLogGroup
import com.intellij.internal.statistic.eventLog.events.EventFields
import com.intellij.internal.statistic.service.fus.collectors.CounterUsagesCollector
import com.intellij.openapi.project.Project

internal object PyWelcomeCollector : CounterUsagesCollector() {
  override fun getGroup(): EventLogGroup = GROUP

  internal enum class ProjectType { OPENED }

  /** What occurred to the welcome script. */
  internal enum class ScriptResult {
    /** The directory has no user files, but the user disabled the script. */
    DISABLED,

    /** The script file could not be created or written. */
    FAILED_TO_CREATE,

    /** The script is new. */
    CREATED,

    /** The user opened a directory that has user files, so it gets no script. */
    DIR_NOT_EMPTY,

    /** The directory has a file with the name of the script already. The file stays unchanged. */
    FILE_ALREADY_EXISTS,

    /** The directory does not exist, also after a VFS refresh. */
    VFS_DIR_IS_GONE,
  }

  internal enum class ProjectViewPoint { IMMEDIATELY, FROM_LISTENER }
  internal enum class ProjectViewResult { EXPANDED, REJECTED, NO_TOOLWINDOW }
  internal enum class RunConfigurationResult { CREATED, NULL }

  internal fun logWelcomeProject(project: Project, type: ProjectType): Unit = welcomeProjectEvent.log(project, type)

  internal fun logWelcomeScript(project: Project, result: ScriptResult): Unit = welcomeScriptEvent.log(project, result)

  internal fun logWelcomeProjectView(project: Project, point: ProjectViewPoint, result: ProjectViewResult) {
    welcomeProjectViewEvent.log(project, point, result)
  }

  internal fun logWelcomeRunConfiguration(project: Project, result: RunConfigurationResult) {
    welcomeRunConfigurationEvent.log(project, result)
  }

  private val GROUP = EventLogGroup("python.welcome.events", 4)
  private val welcomeProjectEvent =
    GROUP.registerEvent("welcome.project", EventFields.Enum("project_type", ProjectType::class.java))

  private val welcomeScriptEvent =
    GROUP.registerEvent("welcome.script", EventFields.Enum("script_result", ScriptResult::class.java))

  private val welcomeProjectViewEvent =
    GROUP.registerEvent("welcome.projectView",
                        EventFields.Enum("project_view_point", ProjectViewPoint::class.java),
                        EventFields.Enum("project_view_result", ProjectViewResult::class.java))

  private val welcomeRunConfigurationEvent =
    GROUP.registerEvent("welcome.runConfiguration", EventFields.Enum("run_configuration_result", RunConfigurationResult::class.java))
}