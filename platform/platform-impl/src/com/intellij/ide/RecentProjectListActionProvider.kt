// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide

import com.intellij.diagnostic.LoadingState
import com.intellij.ide.impl.ProjectUtilCore
import com.intellij.ide.vcs.RecentProjectsBranchesProvider
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.io.FileUtilRt
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.util.text.NaturalComparator
import com.intellij.openapi.wm.ex.isOwnLocationSuppressed
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.openapi.wm.impl.headertoolbar.ProjectStatus
import com.intellij.openapi.wm.impl.headertoolbar.ProjectToolbarWidgetPresentable
import com.intellij.openapi.wm.impl.welcomeScreen.recentProjects.ProjectsGroupItem
import com.intellij.openapi.wm.impl.welcomeScreen.recentProjects.ProviderRecentProjectItem
import com.intellij.openapi.wm.impl.welcomeScreen.recentProjects.RecentProjectItem
import com.intellij.openapi.wm.impl.welcomeScreen.recentProjects.RecentProjectTreeItem
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.ui.UIBundle
import com.intellij.util.containers.forEachLoggingErrors
import org.jetbrains.annotations.ApiStatus.Internal
import javax.swing.Icon
import kotlin.io.path.invariantSeparatorsPathString

private val EP = ExtensionPointName<RecentProjectProvider>("com.intellij.recentProjectsProvider")

open class RecentProjectListActionProvider {
  companion object {
    @JvmStatic
    fun getInstance(): RecentProjectListActionProvider = service<RecentProjectListActionProvider>()
  }

  internal fun collectProjectsWithoutCurrent(currentProject: Project): List<RecentProjectTreeItem> = collectProjects(currentProject)

  @Internal
  fun collectProjects(): List<RecentProjectTreeItem> = collectProjects(projectToFilterOut = null)

  /**
   * Returns the recent projects of [RecentProjectsManager] without the projects of the [RecentProjectProvider] extensions,
   * so no provider is created: a provider may start a service to load its projects.
   */
  @Internal
  fun collectLocalProjects(): List<RecentProjectTreeItem> = collectProjects(projectToFilterOut = null, includesProviders = false)

  open fun recentProjectsInDocSupported() = true

  private fun collectProjects(projectToFilterOut: Project?, includesProviders: Boolean = true): List<RecentProjectTreeItem> {
    val recentProjectManager = RecentProjectsManager.getInstance() as RecentProjectsManagerBase
    val openedPaths = ProjectManagerEx.getOpenProjects().filter(::countsInNameClash).mapNotNullTo(LinkedHashSet()) {
      recentProjectManager.getProjectPath(it)?.invariantSeparatorsPathString
    }
    val allRecentProjectPaths = LinkedHashSet(recentProjectManager.getRecentPaths())
    if (projectToFilterOut != null) {
      recentProjectManager.getProjectPath(projectToFilterOut)?.let {
        val path = it.invariantSeparatorsPathString
        allRecentProjectPaths.remove(path)
        // the filtered-out project counts as open: a collection that runs before it is added to the open projects names the same duplicates
        if (countsInNameClash(projectToFilterOut)) {
          openedPaths.add(path)
        }
      }
    }

    val names = listNames(openedPaths, allRecentProjectPaths, recentProjectManager)
    val groups = recentProjectManager.groups.sortedWith(ProjectGroupComparator(allRecentProjectPaths))
    val projectGroups = groups.map { projectGroup ->
      val projects = LinkedHashSet(projectGroup.projects)
      val children = projects.map { recentProject ->
        createRecentProject(
          path = recentProject,
          names = names,
          projectGroup = projectGroup,
          recentProjectManager = recentProjectManager,
        )
      }
      for (project in projects) {
        allRecentProjectPaths.remove(project)
      }
      return@map ProjectsGroupItem(projectGroup, children)
    }

    val projectsWithoutGroups = allRecentProjectPaths.map { recentProject ->
      createRecentProject(path = recentProject, names = names, projectGroup = null, recentProjectManager = recentProjectManager)
    }

    val projectsFromEP = if (includesProviders && Registry.`is`("ide.recent.projects.query.ep.providers")) {
      EP.extensionList.flatMap { createProjectsFromProvider(it) }
    }
    else {
      emptyList()
    }

    val mergedProjectsWithoutGroups = insertProjectsFromProvider(projectsWithoutGroups, projectsFromEP) { it.activationTimestamp }
    if (projectGroups.isEmpty()) {
      return mergedProjectsWithoutGroups
    }
    else {
      return projectGroups + mergedProjectsWithoutGroups
    }
  }

  @Internal
  open fun getActions(project: Project?): List<AnAction> = getActions(allowCustomProjectActions = true)

  /**
   * @param useGroups Whether to apply user-defined grouping for projects
   * @param allowCustomProjectActions Whether to include additional actions to the projects, if available (by turning them into an [ActionGroup])
   */
  @JvmOverloads
  open fun getActions(
    addClearListItem: Boolean = false,
    useGroups: Boolean = false,
    allowCustomProjectActions: Boolean = false,
  ): List<AnAction> {
    val recentProjectManager = RecentProjectsManager.getInstance() as RecentProjectsManagerBase
    val paths = LinkedHashSet(recentProjectManager.getRecentPaths())
    val openedPaths = LinkedHashSet<String>()
    for (openProject in ProjectUtilCore.getOpenProjects()) {
      if (!countsInNameClash(openProject)) {
        continue
      }
      recentProjectManager.getProjectPath(openProject)?.let {
        openedPaths.add(it.invariantSeparatorsPathString)
      }
    }

    val names = listNames(openedPaths, paths, recentProjectManager)
    val groups = recentProjectManager.groups.toMutableList()

    val topGroups = if (useGroups) {
      groups.sortWith(ProjectGroupComparator(paths))

      for (group in groups) {
        for (project in group.projects) {
          paths.remove(project)
        }
      }

      addGroups(
        groups = groups,
        names = names,
        addClearListItem = addClearListItem,
        bottom = false,
        recentProjectManager = recentProjectManager,
      )
    }
    else {
      emptyList()
    }

    val actionsWithoutGroup = mutableListOf<AnAction>()
    for (path in paths) {
      actionsWithoutGroup.add(createRow(path, names, recentProjectManager))
    }

    val bottomGroups = if (useGroups) {
      addGroups(
        groups = groups,
        names = names,
        addClearListItem = addClearListItem,
        bottom = true,
        recentProjectManager = recentProjectManager,
      )
    }
    else {
      emptyList()
    }

    val actionsFromEP = if (LoadingState.COMPONENTS_LOADED.isOccurred && Registry.`is`("ide.recent.projects.query.ep.providers")) {
      EP.extensionList.flatMap { createActionsFromProvider(it, allowCustomProjectActions) }
    }
    else {
      emptyList()
    }

    val mergedProjectsWithoutGroups = insertProjectsFromProvider(actionsWithoutGroup, actionsFromEP) { it.activationTimestamp }
    return (topGroups + mergedProjectsWithoutGroups + bottomGroups)
  }

  @Internal
  @JvmOverloads
  open fun getActionsWithoutGroups(addClearListItem: Boolean = false, withoutProject: Project? = null): List<AnAction> {
    val recentProjectManager = RecentProjectsManager.getInstance() as RecentProjectsManagerBase
    val openedPaths = LinkedHashSet<String>()
    var withoutProjectPath: String? = null
    for (openProject in ProjectUtilCore.getOpenProjects()) {
      val projectPath = recentProjectManager.getProjectPath(openProject)?.invariantSeparatorsPathString ?: continue
      if (openProject === withoutProject) {
        withoutProjectPath = projectPath
      }
      if (countsInNameClash(openProject)) {
        openedPaths.add(projectPath)
      }
    }

    if (withoutProjectPath == null && withoutProject != null) {
      withoutProjectPath = recentProjectManager.getProjectPath(withoutProject)?.invariantSeparatorsPathString
    }

    val paths = LinkedHashSet(recentProjectManager.getRecentPaths())
    val names = listNames(openedPaths, paths, recentProjectManager)

    val actions = mutableListOf<ReopenProjectAction>()
    for (path in paths) {
      if (path == withoutProjectPath) {
        continue
      }
      actions.add(createRow(path = path, names = names, recentProjectManager = recentProjectManager))
    }

    val actionsFromEP = if (LoadingState.COMPONENTS_LOADED.isOccurred && Registry.`is`("ide.recent.projects.query.ep.providers")) {
      EP.extensionList.flatMap { createActionsFromProvider(provider = it, allowCustomProjectActions = false) }
    }
    else {
      return actions
    }

    return insertProjectsFromProvider(actions, actionsFromEP) { it.activationTimestamp }
  }

  private fun addGroups(
    groups: List<ProjectGroup>,
    names: ListNames,
    addClearListItem: Boolean,
    bottom: Boolean,
    recentProjectManager: RecentProjectsManagerBase,
  ): List<AnAction> {
    val actions = mutableListOf<AnAction>()
    for (group in groups.filter { it.isBottomGroup == bottom }) {
      val children = mutableListOf<AnAction>()
      for (path in group.projects) {
        val action = createRow(path = path ?: continue, names = names, recentProjectManager = recentProjectManager)
        action.setProjectGroup(group)
        children.add(action)
        if (addClearListItem && children.size >= RecentProjectsManagerBase.MAX_PROJECTS_IN_MAIN_MENU) {
          break
        }
      }
      actions.add(ProjectGroupActionGroup(group, children))
      if (group.isExpanded) {
        actions.addAll(children)
      }
    }
    return actions
  }

  /**
   * The row of the recent project at [path]. A project with no location for the user gets a row with its name and no path,
   * see [RecentProjectOwnLocationSuppressor]. Each other project gets the row of [createOpenAction].
   */
  private fun createRow(path: String, names: ListNames, recentProjectManager: RecentProjectsManagerBase): ReopenProjectAction {
    val name = names.namesWithNoLocation.get(path)
    if (name == null) {
      return createOpenAction(path = path, duplicates = names.duplicates, recentProjectManager = recentProjectManager)
    }
    return ReopenProjectWithNoLocationAction(path, name, recentProjectManager.getActivationTimestamp(path))
  }

  protected open fun createOpenAction(
    path: String,
    duplicates: Set<ProjectNameOrPathIfNotYetComputed>,
    recentProjectManager: RecentProjectsManagerBase,
  ): ReopenProjectAction {
    var displayName = recentProjectManager.getDisplayName(path)
    val projectName = recentProjectManager.getProjectName(path)
    val activationTimestamp = recentProjectManager.getActivationTimestamp(path)

    val nameIsDistinct = !duplicates.contains(ProjectNameOrPathIfNotYetComputed(projectName))
    val branch: String? = if (isBranchNameAllowed(displayName)) {
      getCurrentBranch(path, nameIsDistinct)
    }
    else null

    if (displayName.isNullOrBlank()) {
      displayName = if (nameIsDistinct) {
        projectName
      }
      else {
        FileUtilRt.toSystemDependentName(path)
      }
    }

    // It's better don't to remove non-existent projects.
    // Sometimes projects are stored on USB-sticks or flash-cards, and it will be nice to have them in the list
    // when a USB device or SD-card is mounted
    return ReopenProjectAction(
      projectPath = path,
      projectName = projectName,
      displayName = displayName,
      branchName = branch,
      activationTimestamp = activationTimestamp,
    )
  }

  @Internal
  protected open fun isBranchNameAllowed(displayName: String?): Boolean {
    // by default, displayName will not be null for multi-module projects
    // (see com.intellij.platform.ModuleAttachProcessorKt.getMultiProjectDisplayName)
    return displayName.isNullOrBlank()
  }

  private fun createRecentProject(
    path: String,
    names: ListNames,
    projectGroup: ProjectGroup?,
    recentProjectManager: RecentProjectsManagerBase,
  ): RecentProjectItem {
    val reopenProjectAction = createRow(path = path, names = names, recentProjectManager = recentProjectManager)
    return RecentProjectItem(
      projectPath = reopenProjectAction.projectPath,
      projectName = reopenProjectAction.projectName ?: "",
      displayName = reopenProjectAction.projectNameToDisplay,
      branchName = reopenProjectAction.branchName,
      vcsActionsEnabled = vcsActionsEnabled(reopenProjectAction.projectPath),
      activationTimestamp = reopenProjectAction.activationTimestamp,
      projectGroup = projectGroup,
      pathToDisplay = reopenProjectAction.projectPathToDisplay,
    )
  }

  @Internal
  fun countLocalProjects(): Int {
    return RecentProjectsManagerBase.getInstanceEx().getRecentPaths().size
  }

  @Internal
  fun countProjectsFromProviders(): Int {
    var sum = 0
    EP.extensionList.forEachLoggingErrors(logger<RecentProjectListActionProvider>()) {
      sum += it.getRecentProjects().size
    }
    return sum
  }
}

private fun createProjectsFromProvider(provider: RecentProjectProvider): Sequence<ProviderRecentProjectItem> {
  return provider.getRecentProjects().asSequence().map { project ->
    ProviderRecentProjectItem(projectId = getProviderProjectId(provider, project), recentProject = project)
  }
}

/**
 * Keep [projects] order intact, but insert [projectsFromEP] into the correct place if possible
 */
private fun <T> insertProjectsFromProvider(
  projects: List<T>,
  projectsFromEP: List<T>,
  timestampGetter: (T) -> Long?,
): List<T> {
  if (projectsFromEP.isEmpty()) {
    return projects
  }

  fun List<T>.indexOfFirstOrSize(predicate: (T) -> Boolean): Int {
    val index = indexOfFirst(predicate)
    return if (index == -1) size else index
  }

  val cutIndex = projects.indexOfFirstOrSize { timestampGetter(it) == null }
  val mergedPrefix = projects.subList(0, cutIndex).toMutableList()
  val mergedSuffix = projects.subList(cutIndex, projects.size).toMutableList()

  for (projectFromEP in projectsFromEP) {
    val projectFromEPTimestamp = timestampGetter(projectFromEP)
    if (projectFromEPTimestamp == null) {
      mergedSuffix.add(projectFromEP)
    }
    else {
      val insertIndex = mergedPrefix.indexOfFirstOrSize { item ->
        val timestamp = timestampGetter(item) ?: 0L
        return@indexOfFirstOrSize timestamp < projectFromEPTimestamp
      }
      mergedPrefix.add(index = insertIndex, element = projectFromEP)
    }
  }
  return mergedPrefix + mergedSuffix
}

private fun createActionsFromProvider(provider: RecentProjectProvider, allowCustomProjectActions: Boolean): Sequence<AnAction> {
  return provider.getRecentProjects().asSequence().map { project ->
    val projectId = getProviderProjectId(provider, project)

    if (allowCustomProjectActions) {
      RemoteRecentProjectActionGroup(projectId, project)
    }
    else {
      RemoteRecentProjectAction(projectId, project)
    }
  }
}

/**
 * The names of one recent projects list.
 *
 * @property duplicates the names that two projects of the list share. A row with such a name shows its path as the text.
 * @property namesWithNoLocation the name of each recent project with no location for the user, by its path,
 * see [RecentProjectOwnLocationSuppressor].
 */
private class ListNames(
  @JvmField val duplicates: Set<ProjectNameOrPathIfNotYetComputed>,
  @JvmField val namesWithNoLocation: Map<String, @NlsSafe String>,
)

private fun listNames(openedPaths: Set<String>, recentPaths: Set<String>, recentProjectManager: RecentProjectsManagerBase): ListNames {
  val namesWithNoLocation = namesOfProjectsWithNoLocation(recentPaths)
  val duplicates = getDuplicateProjectNames(openedPaths, recentPaths, namesWithNoLocation.keys, recentProjectManager)
  return ListNames(duplicates, namesWithNoLocation)
}

private fun namesOfProjectsWithNoLocation(recentPaths: Set<String>): Map<String, @NlsSafe String> {
  val suppressors = RecentProjectOwnLocationSuppressor.EP_NAME.extensionList
  if (suppressors.isEmpty() || recentPaths.isEmpty()) {
    return emptyMap()
  }

  val names = HashMap<String, String>()
  suppressors.forEachLoggingErrors(logger<RecentProjectListActionProvider>()) { suppressor ->
    for ((path, name) in suppressor.namesOfProjectsWithNoLocation(recentPaths)) {
      names.putIfAbsent(path, name)
    }
  }
  return names
}

/**
 * Tells whether the open [project] counts in the search for the projects of one name.
 *
 * A project with no location for the user has no path that tells it from another project, see [isOwnLocationSuppressed].
 * A frame guest has no window of its own, so no list of the open projects names it. A recent row of its directory counts.
 */
private fun countsInNameClash(project: Project): Boolean = !isOwnLocationSuppressed(project) && !IdeFrameGuests.isFrameGuest(project)

private fun getDuplicateProjectNames(
  openedPaths: Set<String>,
  recentPaths: Set<String>,
  pathsWithNoLocation: Set<String>,
  recentProjectManager: RecentProjectsManagerBase,
): Set<ProjectNameOrPathIfNotYetComputed> {
  val names = HashSet<ProjectNameOrPathIfNotYetComputed>()
  val duplicates = HashSet<ProjectNameOrPathIfNotYetComputed>()
  // a project name should not be considered duplicate if a project is both in recent projects and open projects (IDEA-211955)
  for (path in (openedPaths + recentPaths)) {
    if (path in pathsWithNoLocation) {
      continue
    }
    val name = ProjectNameOrPathIfNotYetComputed(recentProjectManager.getProjectName(path))
    if (!names.add(name)) {
      duplicates.add(name)
    }
  }
  return duplicates
}

private class ProjectGroupComparator(projectPaths: Set<String>) : Comparator<ProjectGroup> {
  private val pathIndex = projectPaths.withIndex().associate { it.value to it.index }

  override fun compare(o1: ProjectGroup, o2: ProjectGroup): Int {
    val index1 = getGroupIndex(o1)
    val index2 = getGroupIndex(o2)
    return if (index1 == index2) NaturalComparator.INSTANCE.compare(o1.name, o2.name) else index1 - index2
  }

  private fun getGroupIndex(group: ProjectGroup): Int {
    var index = Integer.MAX_VALUE
    for (path in group.projects) {
      val i = pathIndex.get(path) ?: continue
      if (i < index) {
        index = i
      }
    }
    return index
  }
}

/**
 * The row of a recent project with no location for the user, see [RecentProjectOwnLocationSuppressor]. It shows [name], and
 * it has no path to display, no path in its description and no branch.
 */
private class ReopenProjectWithNoLocationAction(
  path: String,
  private val name: @NlsSafe String,
  activationTimestamp: Long?,
) : ReopenProjectAction(path, name, name, null, activationTimestamp) {
  override val projectNameToDisplay: @NlsSafe String
    get() = name

  override val projectPathToDisplay: @NlsSafe String?
    get() = null

  override fun update(e: AnActionEvent) {
    super.update(e)
    e.presentation.description = null
  }
}

internal class RemoteRecentProjectActionGroup(val projectId: String, val project: RecentProject)
  : ActionGroup(), DumbAware,
    ProjectToolbarWidgetPresentable by RemoteRecentProjectWidgetActionHelper(projectId, project) {
  init {
    templatePresentation.setText(nameToDisplayAsText, false)
  }

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    e.presentation.isPerformGroup = true
    e.presentation.isPopupGroup = true
  }

  override fun getChildren(e: AnActionEvent?): Array<out AnAction> {
    val additionalActions = project.additionalActions
    if (additionalActions.isEmpty()) {
      return EMPTY_ARRAY
    }

    if (e != null && e.place == ActionPlaces.DOCK_MENU) {
      return EMPTY_ARRAY
    }

    val result = mutableListOf<AnAction>()
    if (!project.status.isOpened && project.canOpenProject()) {
      result.add(DumbAwareAction.create(UIBundle.message("project.widget.opening.project.group.child.action.text")) { event ->
        project.openProject(event)
      })
    }
    result.addAll(additionalActions)
    return result.toTypedArray()
  }

  override fun actionPerformed(e: AnActionEvent) {
    project.openProject(e)
  }
}

internal class RemoteRecentProjectAction(val projectId: String, val project: RecentProject)
  : AnAction(), DumbAware, ProjectToolbarWidgetPresentable by RemoteRecentProjectWidgetActionHelper(projectId, project) {
  init {
    templatePresentation.setText(nameToDisplayAsText, false)
  }

  override fun actionPerformed(e: AnActionEvent) {
    project.openProject(e)
  }
}

private class RemoteRecentProjectWidgetActionHelper(val projectId: String, val project: RecentProject) : ProjectToolbarWidgetPresentable {
  override val projectNameToDisplay: @NlsSafe String = project.displayName
  override val providerPathToDisplay: @NlsSafe String? get() = project.providerPath
  override val projectPathToDisplay: @NlsSafe String? = project.projectPath
  override val branchName: @NlsSafe String? = project.branchName

  override val projectIcon: Icon
    get() = project.icon ?: RecentProjectsManagerBase.getInstanceEx().getNonLocalProjectIcon(
      id = projectId,
      isProjectValid = true,
      unscaledIconSize = unscaledProjectIconSize(),
      name = project.displayName,
    )

  override val providerIcon: Icon? get() = project.providerIcon
  override val activationTimestamp: Long? get() = project.activationTimestamp

  override val status: ProjectStatus
    get() {
      val status = project.status
      return ProjectStatus(status.isOpened, status.statusText, status.progressText)
    }

  override val nameToDisplayAsText: @NlsSafe String
    get() {
      var text = project.displayName
      if (project.providerName != null) text += " [${project.providerName}]"
      if (project.branchName != null) text += " [${project.branchName}]"
      return text
    }
}

private fun getProviderProjectId(provider: RecentProjectProvider, project: RecentProject): String {
  return provider.providerId + "$" + (project.projectId ?: project.displayName)
}

private val RecentProjectTreeItem.activationTimestamp
  get() = when (this) {
    is RecentProjectItem -> activationTimestamp
    is ProviderRecentProjectItem -> activationTimestamp
    else -> null
  }

private val AnAction.activationTimestamp
  get() = when (this) {
    is ProjectToolbarWidgetPresentable -> activationTimestamp
    else -> null
  }

private val EP_NAME: ExtensionPointName<RecentProjectsBranchesProvider> = ExtensionPointName("com.intellij.recentProjectsBranchesProvider")

private const val RECENT_PROJECT_VCS_ACTIONS_ENABLED = "ide.welcome.screen.recent.project.vcs.actions"

// The split mode frontend opens a frame for each project that the backend loads, also for a project without a frame of its own.
private fun vcsActionsEnabled(projectPath: String): Boolean =
  !IdeProductMode.isBackend &&
  Registry.`is`(RECENT_PROJECT_VCS_ACTIONS_ENABLED) && EP_NAME.findFirstSafe { it.hasRepository(projectPath) != false } != null

private fun getCurrentBranch(projectPath: String, nameIsDistinct: Boolean): String? {
  for (provider in EP_NAME.extensionList) {
    provider.getCurrentBranch(projectPath, nameIsDistinct)?.let {
      return it
    }
  }

  return null
}