// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.ui

import com.intellij.execution.ExecutionBundle
import com.intellij.execution.ExecutorRegistry
import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.actions.RunConfigurationsComboBoxAction
import com.intellij.execution.configurations.ConfigurationType
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.impl.RunManagerImpl
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ToolWindowId
import kotlin.math.max

/**
 * The rows of the Run widget popup for a frame with several run projects, see [FrameRunConfigurations.runProjectsOf]:
 * the pinned configurations, at most [recentLimit] recent configurations of all [projects], then one directory for each project.
 *
 * A pinned or a recent row shows its project as grey text. Each configuration also has a flat row that only a search shows,
 * and the search finds a row by the name of its project too.
 * The item "Current File" works for [currentFileProject], see [FrameRunConfigurations.currentFileProjectOf].
 */
internal fun createFrameRunConfigurationsActionGroup(
  projects: List<Project>,
  currentFileProject: Project,
  selectedFile: VirtualFile?,
  recentLimit: Int,
): List<AnAction> {
  val registry = ExecutorRegistry.getInstance()
  val runExecutor = registry.getExecutorById(DefaultRunExecutor.EXECUTOR_ID) ?: error("No '${DefaultRunExecutor.EXECUTOR_ID}' executor found")
  val debugExecutor = registry.getExecutorById(ToolWindowId.DEBUG)

  fun row(project: Project, configuration: RunnerAndConfigurationSettings, isPinned: Boolean, tag: String): AnAction {
    return createRunConfigurationWithInlines(project, configuration, runExecutor, debugExecutor, isPinned).also {
      it.templatePresentation.putClientProperty(ActionUtil.SEARCH_TAG, tag)
      it.templatePresentation.putClientProperty(ROW_GREY_TEXT, project.name)
      it.addSynonym { project.name }
    }
  }

  val actions = ArrayList<AnAction>()
  // the unique id of a configuration is unique only in its project, so the rows are told apart by the settings
  val shown = HashSet<RunnerAndConfigurationSettings>()

  val pinned = projects.flatMap { project ->
    val settingsById = RunManager.getInstance(project).allSettings.associateBy { it.uniqueID }
    RunConfigurationStartHistory.getInstance(project).pinned().mapNotNull { settingsById[it] }.map { project to it }
  }
  if (pinned.isNotEmpty()) {
    actions.add(Separator.create(ExecutionBundle.message("run.toolbar.widget.dropdown.pinned.separator.text")))
    for ((project, configuration) in pinned) {
      actions.add(row(project, configuration, isPinned = true, TAG_PINNED))
      shown.add(configuration)
    }
    actions.add(Separator.create())
  }

  val recents = mergedRecents(projects, recentLimit)
  if (recents.isNotEmpty()) {
    actions.add(Separator.create(ExecutionBundle.message("run.toolbar.widget.dropdown.recent.separator.text")))
    for ((project, configuration) in recents) {
      actions.add(row(project, configuration, isPinned = false, TAG_RECENT))
      shown.add(configuration)
    }
    actions.add(Separator.create())
  }

  // the directory, its count and the rows of a search show the same configurations: the run lists hide some unknown configurations
  val directories = projects.map { it to RunManagerImpl.getInstanceImpl(it).getConfigurationsGroupedByTypeAndFolder(true) }
  for ((project, configurations) in directories) {
    actions.add(createProjectDirectory(project, configurations) {
      createRunConfigurationWithInlines(project, it, runExecutor, debugExecutor, false)
    })
  }
  for ((project, configurations) in directories) {
    for (configuration in configurations.flatSettings()) {
      if (configuration in shown) continue
      actions.add(row(project, configuration, isPinned = false, TAG_HIDDEN).also {
        it.templatePresentation.putClientProperty(ActionUtil.SECONDARY_TEXT, configuration.folderName)
      })
    }
  }

  if (RunConfigurationsComboBoxAction.hasRunCurrentFileItem(currentFileProject)) {
    actions.add(createCurrentFileWithInlineActions(currentFileProject, selectedFile, runExecutor, debugExecutor))
  }
  actions.add(Separator.create())
  actions.add(ActionManager.getInstance().getAction("editRunConfigurations"))
  return actions
}

/**
 * The recent configurations of [projects] without the pinned ones, the last start first, and at most [limit] of them.
 * An entry without a start time, from an older version, goes after the entries with one, in the order of its own history.
 */
internal fun mergedRecents(projects: List<Project>, limit: Int): List<Pair<Project, RunnerAndConfigurationSettings>> {
  class Recent(val project: Project, val settings: RunnerAndConfigurationSettings, val startTime: Long, val position: Int)

  val recents = ArrayList<Recent>()
  for (project in projects) {
    val history = RunConfigurationStartHistory.getInstance(project)
    val pinnedIds = history.pinned()
    val settingsById = RunManager.getInstance(project).allSettings.associateBy { it.uniqueID }
    var position = 0
    for ((id, startTime) in history.historyStartTimes()) {
      if (id in pinnedIds) continue
      val settings = settingsById[id] ?: continue
      recents.add(Recent(project, settings, startTime, position++))
    }
  }
  // a stable sort: the entries with one start time and one position keep the order of the projects
  return recents.sortedWith(compareByDescending<Recent> { it.startTime }.thenBy { it.position })
    .take(max(limit, 0))
    .map { it.project to it.settings }
}

private typealias ConfigurationsByTypeAndFolder = Map<ConfigurationType, Map<String?, List<RunnerAndConfigurationSettings>>>

private fun ConfigurationsByTypeAndFolder.flatSettings(): List<RunnerAndConfigurationSettings> = values.flatMap { it.values.flatten() }

/**
 * The directory of [project]: a row with the count of [configurations], and a sub-popup with what the popup of one project shows.
 * [configurations] are the configurations of the run lists of the project, see [RunManagerImpl.getConfigurationsGroupedByTypeAndFolder].
 */
private fun createProjectDirectory(
  project: Project,
  configurations: ConfigurationsByTypeAndFolder,
  rowCreator: (RunnerAndConfigurationSettings) -> AnAction,
): AnAction {
  val count = configurations.flatSettings().size
  val content = createRunConfigurationActionGroup(configurations, emptySet(), false, rowCreator)
  return object : ActionGroup(), DumbAware {
    init {
      templatePresentation.isPopupGroup = true
      templatePresentation.setText(project.name, false)
      templatePresentation.icon = AllIcons.Nodes.Folder
      templatePresentation.putClientProperty(ActionUtil.SEARCH_TAG, TAG_REGULAR_SHOW)
      templatePresentation.putClientProperty(ActionUtil.ALWAYS_VISIBLE_GROUP, true)
      templatePresentation.putClientProperty(ROW_GREY_TEXT, count.toString())
      templatePresentation.putClientProperty(ROW_DIRECTORY_PROJECT, project)
    }

    override fun getChildren(e: AnActionEvent?): Array<out AnAction> = arrayOf(content)

    override fun update(e: AnActionEvent) {
      e.presentation.isEnabled = count > 0
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
  }
}
