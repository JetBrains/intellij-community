// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl.welcomeScreen.recentProjects

import com.intellij.CommonBundle
import com.intellij.codeWithMe.ClientId
import com.intellij.ide.IdeBundle
import com.intellij.ide.IdeEventQueue
import com.intellij.ide.ProjectGroup
import com.intellij.ide.RecentProject
import com.intellij.ide.RecentProjectListActionProvider
import com.intellij.ide.RecentProjectsManager
import com.intellij.ide.RecentProjectsManagerBase
import com.intellij.ide.ReopenProjectAction
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.ide.lightEdit.LightEdit
import com.intellij.internal.statistic.collectors.fus.actions.persistence.ActionsCollectorImpl
import com.intellij.internal.statistic.collectors.fus.actions.persistence.ActionsEventLogGroup
import com.intellij.internal.statistic.eventLog.events.ObjectEventData
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.wm.impl.headertoolbar.ProjectToolbarWidgetPresentable
import com.intellij.openapi.wm.impl.welcomeScreen.FlatWelcomeFrame
import com.intellij.openapi.wm.impl.welcomeScreen.ProjectDetector
import com.intellij.openapi.wm.impl.welcomeScreen.cloneableProjects.CloneableProjectsService
import com.intellij.openapi.wm.impl.welcomeScreen.cloneableProjects.CloneableProjectsService.CloneableProject
import com.intellij.openapi.wm.impl.welcomeScreen.projectActions.RemoveSelectedProjectsAction
import com.intellij.openapi.wm.impl.welcomeScreen.statistics.RecentProjectsFusEventFields
import com.intellij.platform.eel.provider.EelInitialization
import com.intellij.platform.eel.EelUnavailableException
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.ide.CoreUiCoroutineScopeHolder
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.util.BitUtil
import com.intellij.util.PathUtil
import com.intellij.util.SystemProperties
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.SystemIndependent
import java.awt.event.ActionEvent
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.Icon
import javax.swing.SwingUtilities

/**
 * Items of recent project tree:
 * - RootItem: collect all items of interface
 * - RecentProjectItem: an item project which can be interacted
 * - ProjectsGroupItem: group of RecentProjectItem
 *
 * @see com.intellij.openapi.wm.impl.welcomeScreen.ProjectsTabFactory.createWelcomeTab
 * @see com.intellij.ide.ManageRecentProjectsAction
 */
@Internal
sealed interface RecentProjectTreeItem {
  fun displayName(): @NlsSafe String

  fun children(): List<RecentProjectTreeItem>

  fun removeItem() {
    RemoveSelectedProjectsAction.removeItems(listOf(this))
  }
}

/**
 * Tells one recent project from another: the path that the recent projects list stores for it.
 *
 * It is not always the base path of the project. For a project kept in an `.ipr` file it is that file, so compare it with a [Project]
 * through [com.intellij.ide.impl.ProjectUtil.isSameProject], not by its path.
 */
@JvmInline
internal value class RecentProjectId(val path: Path) {
  override fun toString(): String = path.toString()
}

/**
 * The id of the recent project that the row of this item shows, or null for a row that shows no single project.
 *
 * A stored path comes from disk and outlives the project it points at, so it can be invalid. Then the item has no id.
 */
internal fun RecentProjectTreeItem.getRecentProjectId(): RecentProjectId? = when (this) {
  is RecentProjectItem -> runCatching { RecentProjectId(Path.of(projectPath)) }.getOrNull()
  // A clone has the id of the recent project it becomes, so a spinner that the row keeps stays on it when the clone succeeds.
  is CloneableProjectItem -> RecentProjectId(projectPath)
  else -> null
}

internal data class RecentProjectItem(
  @JvmField val projectPath: @SystemIndependent String,
  @NlsSafe val projectName: String,
  @NlsSafe val displayName: String,
  @NlsSafe val branchName: String? = null,
  /**
   * Whether the welcome screen offers VCS actions for this project: the feature is enabled and the project is under version control.
   * Not the same as having a [branchName], which a display setting or a detached HEAD hides for a project under version control all the same.
   */
  val vcsActionsEnabled: Boolean = false,
  val projectGroup: ProjectGroup?,
  val activationTimestamp: Long?,
  /**
   * The path that the row shows below the name and in its tooltip, and that the search finds the row by. `null` for a project
   * whose path the product does not show, see [ProjectToolbarWidgetPresentable.projectPathToDisplay]: the row shows only the
   * name, and the actions that show the path are off for it.
   */
  @NlsSafe val pathToDisplay: String? = FileUtil.getLocationRelativeToUserHome(PathUtil.toSystemDependentName(projectPath), false),
) : RecentProjectTreeItem {
  override fun displayName(): String = displayName

  override fun children(): List<RecentProjectTreeItem> = emptyList()

  companion object {
    fun openProjectAndLogRecent(file: Path, options: OpenProjectTask, projectGroup: ProjectGroup?) {
      service<CoreUiCoroutineScopeHolder>().coroutineScope.launch(ClientId.coroutineContext()) {
        // Dispose the frameless projects the welcome screen holds before opening the real project, so a held instance does not collide with it
        // (for example on the VCS log). Disposing during or after the open is too late.
        RecentProjectsService.getInstance().disposeHeldProjects()
        RecentProjectsManagerBase.getInstanceEx().openProject(file, options)
        for (extension in ProjectDetector.EXTENSION_POINT_NAME.extensions) {
          extension.logRecentProjectOpened(projectGroup)
        }
      }
    }
  }

  private fun showReopenDialog(@Nls message: String) {
    val exitCode = Messages.showYesNoDialog(
      message,
      IdeBundle.message("dialog.title.reopen.project"),
      IdeBundle.message("button.remove.from.list"),
      CommonBundle.getCancelButtonText(),
      Messages.getErrorIcon()
    )

    if (exitCode == Messages.YES) {
      RecentProjectsManager.getInstance().removePath(projectPath)
    }
  }

  fun openProject(event: AnActionEvent) {
    ActionsCollectorImpl.record(ActionsEventLogGroup.ACTION_FINISHED, event.project) {
      add(ActionsEventLogGroup.ACTION_ID.with(ReopenProjectAction::class.java.name))
      add(ActionsEventLogGroup.ACTION_CLASS.with(ReopenProjectAction::class.java))
      addAll(ActionsCollectorImpl.actionEventData(event))
      event.getData(RecentProjectsFusEventFields.ROW_KEY)?.let {
        add(ActionsEventLogGroup.ADDITIONAL.with(ObjectEventData(RecentProjectsFusEventFields.INDEX.with(it))))
      }
    }

    // Force move focus to IdeFrame
    IdeEventQueue.getInstance().popupManager.closeAllPopups()

    val file = Path.of(projectPath).normalize()

    try {
      runWithModalProgressBlocking(ModalTaskOwner.guess(), IdeBundle.message("progress.title.project.initialization")) {
        EelInitialization.runEelInitialization(file.getEelDescriptor())
      }
    } catch (e : EelUnavailableException) {
      showReopenDialog(e.message)
      return
    }

    if (!Files.exists(file)) {
      showReopenDialog(IdeBundle.message("message.the.path.0.does.not.exist.maybe.on.remote", FileUtil.toSystemDependentName(projectPath)))
      return
    }

    if (event.place == ActionPlaces.WELCOME_SCREEN) {
      (SwingUtilities.getAncestorOfClass(FlatWelcomeFrame::class.java,
                                         event.getData(PlatformCoreDataKeys.CONTEXT_COMPONENT)) as FlatWelcomeFrame?)?.dispose()
    }

    val forceOpenInNewFrame = BitUtil.isSet(event.modifiers, ActionEvent.CTRL_MASK) ||
                              BitUtil.isSet(event.modifiers, ActionEvent.SHIFT_MASK) ||
                              event.place == ActionPlaces.WELCOME_SCREEN ||
                              LightEdit.owns(null)
    openProjectAndLogRecent(file, OpenProjectTask {
      projectToClose = event.project
      this.forceOpenInNewFrame = forceOpenInNewFrame
      runConfigurators = true
    }, projectGroup)
  }

  fun searchName(): String {
    val groupName = RecentProjectsManagerBase.getInstanceEx().findGroup(projectPath)?.name.orEmpty()
    if (pathToDisplay == null) {
      return "$groupName $displayName"
    }
    val home = SystemProperties.getUserHome()
    var path = projectPath
    if (FileUtil.startsWith(path, home)) {
      path = path.substring(home.length)
    }
    return "$groupName $path $displayName"
  }
}

internal data class ProjectsGroupItem(
  val group: ProjectGroup,
  val children: List<RecentProjectItem>
) : RecentProjectTreeItem {
  override fun displayName(): String = group.name

  override fun children(): List<RecentProjectTreeItem> = children
}

internal data class ProviderRecentProjectItem(
  val projectId: String,
  private val recentProject: RecentProject,
) : RecentProjectTreeItem {
  override fun displayName(): @NlsSafe String = recentProject.displayName

  override fun children(): List<RecentProjectTreeItem> = emptyList()

  val projectPath: @NlsSafe String? get() = recentProject.projectPath
  val branchName: @NlsSafe String? get() = recentProject.branchName
  val providerPath: @NlsSafe String? get() = recentProject.providerPath
  val icon: Icon? get() = recentProject.icon
  val providerIcon: Icon? get() = recentProject.providerIcon
  val activationTimestamp: Long? get() = recentProject.activationTimestamp
  val statusText: String? get() = recentProject.status.statusText
  val progressText: String? get() = recentProject.status.progressText
  val additionalActions: List<AnAction> get() = recentProject.additionalActions

  fun canOpenProject() : Boolean {
    return recentProject.canOpenProject()
  }

  fun openProject(actionEvent: AnActionEvent) {
    recentProject.openProject(actionEvent)
  }

  fun removeFromRecent() {
    recentProject.removeFromRecent()
  }

  fun searchName(): String {
    return "${recentProject.projectPath.orEmpty()} ${recentProject.displayName} ${recentProject.providerPath.orEmpty()}"
  }
}

@Internal
data class CloneableProjectItem(
  val projectPath: Path,
  @NlsSafe val projectName: String,
  @NlsSafe val displayName: String,
  val cloneableProject: CloneableProject
) : RecentProjectTreeItem {
  override fun displayName(): String = displayName

  override fun children(): List<RecentProjectTreeItem> = emptyList()
}

/**
 * The root item of [RecentProjectFilteringTree]. The filtering tree requires a root node.
 *
 * The item keeps the result of the last collection. The first [children] call, and the first call after [invalidate], runs the collectors.
 * The tree asks for the children many times in one structure update and on each filter change, so the collectors do not run each time.
 * Use the item only on the EDT.
 */
internal class RootItem(private val collectors: List<() -> List<RecentProjectTreeItem>>) : RecentProjectTreeItem {
  private var children: List<RecentProjectTreeItem>? = null

  override fun displayName(): String = "" // Not visible in tree

  override fun children(): List<RecentProjectTreeItem> {
    return children ?: collectors.flatMap { collector -> collector() }.also { children = it }
  }

  /** Makes the next [children] call run the collectors again. */
  fun invalidate() {
    children = null
  }
}

@Internal
object ProjectCollectors {
  @JvmField
  val recentProjectsCollector: () -> List<RecentProjectTreeItem> = {
    RecentProjectListActionProvider.getInstance().collectProjects()
  }

  @JvmField
  val cloneableProjectsCollector: () -> List<RecentProjectTreeItem> = {
    CloneableProjectsService.getInstance().collectCloneableProjects().toList()
  }

  @JvmField
  val all: List<() -> List<RecentProjectTreeItem>> = listOf(cloneableProjectsCollector, recentProjectsCollector)

  fun createRecentProjectsWithoutCurrentCollector(currentProject: Project): () -> List<RecentProjectTreeItem> {
    return {
      RecentProjectListActionProvider.getInstance().collectProjectsWithoutCurrent(currentProject)
    }
  }
}
