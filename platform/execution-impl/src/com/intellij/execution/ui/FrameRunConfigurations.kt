// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.ui

import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.CustomizedDataContext
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.components.BaseState
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.SimplePersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesService
import com.intellij.openapi.wm.ex.ProjectFrameCapability
import com.intellij.openapi.wm.impl.IdeFrameGuests
import org.jetbrains.annotations.ApiStatus

/**
 * The run configurations of a frame that shows several projects, see [IdeFrameGuests].
 *
 * The run projects of a frame are the projects whose run configurations the Run widget shows: the frame owner and its frame
 * guests. A frame owner with [ProjectFrameCapability.SUPPRESS_OWN_RUN_CONFIGURATIONS] is not a run project.
 *
 * A frame has one current run configuration: the configuration that the Run widget shows, and that Run and Debug use.
 * It is the selected configuration of the current run project, see [currentRunProjectOf]. A current run project with no selected
 * configuration means "Current File": the frame runs the file of its selected editor, see [currentFileProjectOf].
 * The active project of the frame does not change the current run configuration.
 * A frame with one run project has the selected configuration of that project, so nothing changes for it.
 *
 * Stop does not use the current run configuration. In a global place, such as the Run widget, the main menu or a shortcut,
 * it covers the processes of all run projects of the frame and of its hidden guests, see [stopProjectsOf].
 */
@ApiStatus.Internal
object FrameRunConfigurations {
  /**
   * The run projects of the frame that shows [project], in the order to list them in the UI, see [IdeFrameGuests.orderedProjectsOf].
   * A frame guest that is not initialized, because it still opens or closes, is not in the list.
   */
  @JvmStatic
  fun runProjectsOf(project: Project): List<Project> {
    val frameOwner = IdeFrameGuests.frameOwnerOf(project)
    val suppressesOwner = service<ProjectFrameCapabilitiesService>().has(frameOwner, ProjectFrameCapability.SUPPRESS_OWN_RUN_CONFIGURATIONS)
    return IdeFrameGuests.orderedProjectsOf(frameOwner).filter {
      if (it === frameOwner) !suppressesOwner else !it.isDisposed && it.isInitialized
    }
  }

  /**
   * The projects whose processes Stop covers in a global place of the frame that shows [project]: the run projects of the
   * frame, then its hidden guests, see [IdeFrameGuests.isHiddenGuest]. A frame without a run project gives [project] in
   * their place.
   *
   * A hidden guest is no run project, so the Run widget lists no configuration of it. "Current File" still starts a
   * process in it while the frame shows its editors, see [currentFileProjectOf], and Stop must reach that process.
   */
  @JvmStatic
  fun stopProjectsOf(project: Project): List<Project> {
    val frameOwner = IdeFrameGuests.frameOwnerOf(project)
    val hiddenGuests = IdeFrameGuests.frameGuestsOf(frameOwner, includeHidden = true).filter {
      !it.isDisposed && it.isInitialized && IdeFrameGuests.isHiddenGuest(it)
    }
    return (runProjectsOf(project).ifEmpty { listOf(project) } + hiddenGuests).distinct()
  }

  /**
   * The current run project of the frame that shows [project]: the run project whose selected configuration is the current
   * run configuration of the frame.
   *
   * It is the run project that the user chose last, see [setCurrentRunProject], while that project is a run project of the frame.
   * The choice stays when that project has no selected configuration: the user chose "Current File".
   * Without a choice, it is the first run project with a selected configuration, else the first run project.
   * A frame with one run project gives that project, and a frame without a run project gives [project].
   */
  @JvmStatic
  fun currentRunProjectOf(project: Project): Project = currentRunProjectOf(project, runProjectsOf(project)) ?: project

  private fun currentRunProjectOf(project: Project, runProjects: List<Project>): Project? {
    if (runProjects.size <= 1) {
      return runProjects.singleOrNull()
    }
    val chosen = IdeFrameGuests.frameOwnerOf(project).service<FrameRunConfigurationState>().state.currentRunProject
    val chosenProject = if (chosen == null) null else runProjects.firstOrNull { it.locationHash == chosen }
    return chosenProject
           ?: runProjects.firstOrNull { selectedConfigurationOf(it) != null }
           ?: runProjects.first()
  }

  /**
   * The current run configuration of the frame that shows [project], or `null` when the frame runs the current file.
   * A frame without a run project has none: the configurations of its frame owner are not for the user.
   */
  @JvmStatic
  fun currentConfigurationOf(project: Project): RunnerAndConfigurationSettings? {
    return currentRunProjectOf(project, runProjectsOf(project))?.let(::selectedConfigurationOf)
  }

  /**
   * The project of the current file of the frame that shows [project]. The current file is the file of the selected editor
   * of the frame, and "Current File" runs it in this project, whatever the current run project is.
   *
   * A frame shows the editors of its active project, so this is the active project of the frame when it is a run project.
   * Else it is the first run project.
   *
   * An active hidden guest is also the answer, see [IdeFrameGuests.isHiddenGuest]. It is no run project, and the frame
   * shows its editors, so the selected editor of a run project is not the editor that the user sees.
   */
  @JvmStatic
  fun currentFileProjectOf(project: Project): Project {
    val active = IdeFrameGuests.activeProjectOf(project)
    if (IdeFrameGuests.isHiddenGuest(active)) {
      return active
    }
    val runProjects = runProjectsOf(project)
    if (runProjects.size <= 1) {
      return runProjects.singleOrNull() ?: project
    }
    return if (active in runProjects) active else runProjects.first()
  }

  /**
   * The project that a start of the current run configuration of the frame runs in, for the code that looks for its processes:
   * the current run project, or the project of the current file when the frame runs the current file.
   */
  @JvmStatic
  fun startProjectOf(project: Project): Project {
    val currentRunProject = currentRunProjectOf(project, runProjectsOf(project)) ?: return project
    return if (selectedConfigurationOf(currentRunProject) != null) currentRunProject else currentFileProjectOf(project)
  }

  /**
   * Selects [settings] in the run manager of [project] for the user, and makes [project] the current run project of its frame.
   * `null` selects "Current File".
   */
  @JvmStatic
  fun select(project: Project, settings: RunnerAndConfigurationSettings?) {
    RunManager.getInstance(project).selectedConfiguration = settings
    setCurrentRunProject(project)
  }

  /**
   * Makes [project] the current run project of its frame. The caller is the code that selects a configuration for the user:
   * a pick in the Run widget, a start of a configuration, a run from a context. See also [select].
   *
   * The frame owner stores the choice. A frame with one run project stores none, and a call for it removes the stored choice:
   * that choice is for a run project that left the frame, and it must not come back with that project.
   */
  @JvmStatic
  fun setCurrentRunProject(project: Project) {
    if (project.isDisposed) {
      return
    }
    val runProjects = runProjectsOf(project)
    if (project !in runProjects) {
      return
    }
    val state = IdeFrameGuests.frameOwnerOf(project).service<FrameRunConfigurationState>().state
    state.currentRunProject = if (runProjects.size > 1) project.locationHash else null
  }

  /**
   * The project to start or to show [settings] in, for an action whose event has [eventProject]: the project of the
   * configuration when it is another run project of the same frame, else [eventProject].
   */
  @JvmStatic
  fun projectOf(settings: RunnerAndConfigurationSettings, eventProject: Project): Project {
    val owner = settings.configuration.project
    return if (owner === eventProject || owner.isDisposed || owner !in runProjectsOf(eventProject)) eventProject else owner
  }

  /**
   * Tells if the frame that shows [project] has run projects, and no run project has a run configuration.
   *
   * A frame without a run project gives `false`.
   * The result is also `false` while the run manager of a run project has not read its configurations, for example while the project opens.
   */
  internal fun hasNoRunConfigurations(project: Project): Boolean {
    val runProjects = runProjectsOf(project)
    return runProjects.isNotEmpty() && runProjects.all {
      RunManager.IS_RUN_MANAGER_INITIALIZED.get(it) == true && RunManager.getInstance(it).allSettings.isEmpty()
    }
  }

  /**
   * [context] with the current run project of its frame as the project, for the actions of the run toolbar.
   * These actions read the run manager of the project of their event.
   */
  internal fun withCurrentRunProject(context: DataContext): DataContext {
    val project = CommonDataKeys.PROJECT.getData(context)?.takeIf { !it.isDisposed } ?: return context
    val current = currentRunProjectOf(project)
    if (current === project) {
      return context
    }
    return CustomizedDataContext.withSnapshot(context) { sink ->
      sink[CommonDataKeys.PROJECT] = current
    }
  }

  private fun selectedConfigurationOf(project: Project): RunnerAndConfigurationSettings? {
    return RunManager.getInstanceIfCreated(project)?.selectedConfiguration
  }
}

/** The choice of the current run project of a frame, kept for the frame owner as the location hash of the project. */
@Service(Service.Level.PROJECT)
@State(name = "FrameRunConfiguration", storages = [Storage(StoragePathMacros.PRODUCT_WORKSPACE_FILE)])
internal class FrameRunConfigurationState : SimplePersistentStateComponent<FrameRunConfigurationState.State>(State()) {
  class State : BaseState() {
    var currentRunProject: String? by string()
  }
}
