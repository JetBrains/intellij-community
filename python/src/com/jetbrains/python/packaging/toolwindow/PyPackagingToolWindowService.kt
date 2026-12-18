// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.packaging.toolwindow

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.python.pyproject.PyDependencyGroup
import com.intellij.python.pyproject.model.evolution.EvoPyProjectModel
import com.intellij.python.pyproject.model.evolution.currentPythonInterpreter
import com.intellij.python.pyproject.model.evolution.evoPyProjects
import com.intellij.python.requirements.pyRequirement
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.asItem
import com.jetbrains.python.PyBundle.message
import com.jetbrains.python.TraceContext
import com.jetbrains.python.getOrNull
import com.jetbrains.python.onFailure
import com.jetbrains.python.packaging.PyPackageName
import com.jetbrains.python.packaging.common.PythonPackage
import com.jetbrains.python.packaging.common.PythonPackageDetails
import com.jetbrains.python.packaging.common.PythonRepositoryPackageSpecification
import com.jetbrains.python.packaging.conda.CondaPackage
import com.jetbrains.python.packaging.management.PyWorkspaceMember
import com.jetbrains.python.packaging.management.PythonPackageInstallRequest
import com.jetbrains.python.packaging.management.PythonPackageManager
import com.jetbrains.python.packaging.management.PythonPackageManagerService
import com.jetbrains.python.packaging.management.findPackageSpecification
import com.jetbrains.python.packaging.management.toInstallRequest
import com.jetbrains.python.packaging.management.ui.PythonPackageManagerUI
import com.jetbrains.python.packaging.packageRequirements.PackagesUnavailableNode
import com.jetbrains.python.packaging.repository.PyPackageRepositories
import com.jetbrains.python.packaging.repository.PyPackageRepository
import com.jetbrains.python.packaging.statistics.PythonPackagesToolwindowStatisticsCollector
import com.jetbrains.python.packaging.toolwindow.model.DependencyGroupNode
import com.jetbrains.python.packaging.toolwindow.model.DisplayablePackage
import com.jetbrains.python.packaging.toolwindow.model.InstallablePackage
import com.jetbrains.python.packaging.toolwindow.model.InstalledPackage
import com.jetbrains.python.packaging.toolwindow.model.LoadingNode
import com.jetbrains.python.packaging.toolwindow.model.ModuleDependencyDisplayablePackage
import com.jetbrains.python.packaging.toolwindow.model.PyInvalidRepositoryViewData
import com.jetbrains.python.packaging.toolwindow.model.PyPackagesViewData
import com.jetbrains.python.packaging.toolwindow.model.RequirementPackage
import com.jetbrains.python.packaging.toolwindow.model.UndeclaredPackagesGroup
import com.jetbrains.python.packaging.toolwindow.model.WorkspaceMember
import com.jetbrains.python.packaging.toolwindow.packages.PackagesUnavailableAction
import com.jetbrains.python.packaging.utils.PyPIPackageRanking
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.showProcessExecutionErrorDialog
import com.jetbrains.python.statistics.PythonPackagesIdsHolder.Companion.PYTHON_PACKAGE_DELETED
import com.jetbrains.python.statistics.PythonPackagesIdsHolder.Companion.PYTHON_PACKAGE_INSTALLED
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls

/**
 * The Python Packages tool window: the bound interpreter, the search, and the actions on packages.
 *
 * The rows come from the [PyPackagesData] of the bound interpreter, which the Dependencies tab of Settings shares. This
 * service never builds them. One render coroutine follows the binding, the panel, the rows, the module dependencies and
 * the search, so a stale render cannot overwrite a newer one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Service(Service.Level.PROJECT)
internal class PyPackagingToolWindowService(val project: Project, val serviceScope: CoroutineScope) : Disposable {
  private val binding = MutableStateFlow<PythonInterpreter?>(null)
  private val panel = MutableStateFlow<PyPackagingToolWindowPanel?>(null)
  private val query = MutableStateFlow("")

  /** Incremented by [rerunSearch], so the render runs the search again for the same query. */
  private val searchEpoch = MutableStateFlow(0)

  private val toolWindowPanel: PyPackagingToolWindowPanel? get() = panel.value
  internal val activeSearchQuery: String get() = query.value

  // --- Shared "active installations" state (PY-91529) --------------------------------------------
  // The state itself is per-SDK (installs happen per interpreter — see [PyActiveInstalls]); this
  // service only exposes it to, and notifies, the UI. Shared by the packages tree, the info pane and
  // the install dialog (all hold this project-level service). Marked at the UI action sites (mirrors
  // the dialog's former local `installingTargets`), so the visual state flips synchronously at click
  // time. Listeners are project/UI-scoped and fire on the EDT.
  private val installStateListeners = java.util.concurrent.CopyOnWriteArrayList<Runnable>()

  /** `true` while an install with the exact [key] runs on [interpreter]. See [packageKey]. */
  fun isInstalling(interpreter: PythonInterpreter, key: String): Boolean = PyActiveInstalls.of(interpreter).isInstalling(key)

  /** `true` while a package named [packageName] (any version) is being installed on [interpreter]. */
  fun isPackageInstalling(interpreter: PythonInterpreter, packageName: String): Boolean =
    PyActiveInstalls.of(interpreter).isPackageInstalling(packageName)

  /**
   * Records [key] as an active install on [interpreter]. Returns `false` if already recorded (rejects a rapid re-trigger).
   *
   * [traceUuid] — uuid of the trace the install runs in, for callers that own one (see [installPackage]'s
   * `trace` parameter). Stored so a surface showing the install as in progress can point the user at the
   * running command's output; cleared again by [unmarkInstalling].
   */
  fun markInstalling(interpreter: PythonInterpreter, key: String, traceUuid: String? = null): Boolean =
    PyActiveInstalls.of(interpreter).mark(key, traceUuid).also { if (it) fireInstallStateChanged() }

  /** Clears [key] on [interpreter]; must run in a `finally` / completion handler so a cancelled install can't leak it. */
  fun unmarkInstalling(interpreter: PythonInterpreter, key: String) {
    if (PyActiveInstalls.of(interpreter).unmark(key)) fireInstallStateChanged()
  }

  /** Uuid of the trace of the install running under [key] on [interpreter], or `null` if unknown or nothing is running. */
  fun installTraceUuid(interpreter: PythonInterpreter, key: String): String? = PyActiveInstalls.of(interpreter).traceUuid(key)

  /**
   * Subscribes [listener] to any change of the active-installations state; it is invoked on the EDT
   * and unregistered when [parent] is disposed. The signal is not SDK-filtered (a listener repaints
   * and re-queries for its own SDK), and the service stays Swing-free — it only *invokes* the UI
   * callback, it never touches Swing itself.
   */
  fun addInstallStateListener(parent: Disposable, listener: Runnable) {
    installStateListeners.add(listener)
    Disposer.register(parent) { installStateListeners.remove(listener) }
  }

  private fun fireInstallStateChanged() {
    if (installStateListeners.isEmpty()) return
    serviceScope.launch(Dispatchers.EDT) {
      installStateListeners.forEach { it.run() }
    }
  }
  // -----------------------------------------------------------------------------------------------

  /** The interpreter this tool window shows, or `null` when it shows none. */
  internal val currentInterpreter: PythonInterpreter?
    get() = binding.value

  /** The current package manager of [currentInterpreter]. A reader uses it instead of building its own. */
  internal val currentPackageManager: PythonPackageManager?
    get() = currentInterpreter?.let { project.service<PythonPackageManagerService>().cachedFor(it) }

  /**
   * The first Python project that uses [currentInterpreter], or `null` when none does.
   *
   * An interpreter can serve several projects. The install dialog then targets the first one, unless the user picks
   * a module.
   */
  internal suspend fun findCurrentInterpreterPyProject(): PyProject? {
    val interpreter = currentInterpreter ?: return null
    return project.evoPyProjects().firstOrNull { it.interpreter == interpreter }?.pyProject
  }


  private val invalidRepositories: List<PyInvalidRepositoryViewData>
    get() = service<PyPackageRepositories>().invalidRepositories.filter { it.enabled }.map(::PyInvalidRepositoryViewData)

  init {
    followSharedInterpreter()
    render()
    renderRefreshIndicator()
  }

  /**
   * Attaches [toolWindowPanel]. The service can already be bound, for example by the install dialog. It keeps that
   * binding when it agrees with the interpreter to open on, see [shouldReplayBoundInterpreter], and else binds that
   * interpreter. The render then draws the header and the rows into the new panel (PY-91300).
   */
  fun initialize(toolWindowPanel: PyPackagingToolWindowPanel) {
    serviceScope.launch(Dispatchers.IO) {
      val interpreterToOpenOn = project.currentPythonInterpreter()
      if (!shouldReplayBoundInterpreter(binding.value, interpreterToOpenOn)) bind(interpreterToOpenOn)
      panel.value = toolWindowPanel
    }
  }

  suspend fun detailsForPackage(selectedPackage: DisplayablePackage): PythonPackageDetails? {
    val packageManager = currentPackageManager ?: return null

    return withContext(Dispatchers.IO) {
      PythonPackagesToolwindowStatisticsCollector.requestDetailsEvent.log(project)
      val pkgName = PyPackageName.from(selectedPackage.name).name
      val pyRequirement = pyRequirement(pkgName)
      val repository = selectedPackage.repository

      val spec = if (repository != null)
        PythonRepositoryPackageSpecification(repository, pyRequirement)
      else
        packageManager.findPackageSpecification(pkgName) ?: return@withContext null
      packageManager.repositoryManager.getPackageDetails(spec.name, spec.repository).getOrNull()
    }
  }

  private fun nameMatches(pkg: DisplayablePackage, query: String): Boolean {
    val shouldUseStraightComparison = when (pkg) {
      is InstalledPackage -> isNonPipCondaPackage(pkg.instance)
      is RequirementPackage -> isNonPipCondaPackage(pkg.instance)
      is InstallablePackage, is WorkspaceMember, is LoadingNode -> false
      // Module-dep pseudo-rows are JPS module names — plain-text comparison is right.
      is ModuleDependencyDisplayablePackage -> true
      is UndeclaredPackagesGroup, is DependencyGroupNode -> return false
    }

    return if (shouldUseStraightComparison) {
      StringUtil.containsIgnoreCase(pkg.name, query)
    }
    else {
      StringUtil.containsIgnoreCase(PyPackageName.normalizePackageName(pkg.name), PyPackageName.normalizePackageName(query))
    }
  }

  private fun isNonPipCondaPackage(pkg: PythonPackage): Boolean = pkg is CondaPackage && !pkg.installedWithPip

  /**
   * [path] holds the packages between this one and the top of the result, so a package that repeats
   * on its own path keeps its row but not its dependencies. Nothing else is cut, or a match below a
   * package that appears twice would be dropped.
   */
  private fun pruneTreeByQuery(
    packages: List<DisplayablePackage>,
    query: String,
    path: MutableSet<DisplayablePackage> = mutableSetOf(),
  ): List<DisplayablePackage> {
    val result = mutableListOf<DisplayablePackage>()
    for (pkg in packages) {
      val prunedChildren = if (path.add(pkg)) {
        pruneTreeByQuery(pkg.getRequirements(), query, path).also { path.remove(pkg) }
      }
      else emptyList()
      val selfMatches = nameMatches(pkg, query)
      val keep: DisplayablePackage? = when (pkg) {
        is WorkspaceMember -> if (prunedChildren.isNotEmpty()) WorkspaceMember(pkg.name, prunedChildren, pkg.instance) else null
        is DependencyGroupNode -> if (prunedChildren.isNotEmpty()) DependencyGroupNode(pkg.name, prunedChildren) else null
        is UndeclaredPackagesGroup -> if (prunedChildren.isNotEmpty()) UndeclaredPackagesGroup(
          pkg.name, prunedChildren.filterIsInstance<InstalledPackage>()
        ) else null
        is InstalledPackage -> if (selfMatches || prunedChildren.isNotEmpty()) InstalledPackage(
          pkg.instance, pkg.repository, pkg.nextVersion, prunedChildren.filterIsInstance<RequirementPackage>(), pkg.isDeclared,
          pkg.workspaceMember, pkg.dependencyGroup, pkg.isProjectPackage, pkg.extras
        ) else null
        is RequirementPackage -> if (selfMatches || prunedChildren.isNotEmpty()) RequirementPackage(
          pkg.instance, pkg.repository, prunedChildren.filterIsInstance<RequirementPackage>(), pkg.group, pkg.isDeclared,
          pkg.workspaceMember, pkg.isProjectPackage, pkg.extras
        ) else null
        is InstallablePackage -> if (selfMatches) pkg else null
        is ModuleDependencyDisplayablePackage -> if (selfMatches) pkg else null
        is LoadingNode -> null
      }
      if (keep != null) result.add(keep)
    }
    return result
  }

  /**
   * Finds all packages (both installed and requirements) that match the given query. Reads the current state of the
   * packages of the bound interpreter, so it does not wait for a render.
   */
  @ApiStatus.Internal
  fun findAllMatchingPackages(query: String): List<DisplayablePackage> {
    val interpreter = currentInterpreter ?: return emptyList()
    val content = PyPackagesData.ofOrNull(interpreter)?.state?.value?.content ?: return emptyList()
    return pruneTreeByQuery(rowsOf(content, moduleDependenciesOf(interpreter, EvoPyProjectModel.getInstance(project).snapshotOrNull())), query)
  }


  fun rerunSearch() {
    searchEpoch.update { it + 1 }
  }

  fun handleSearch(query: String) {
    this.query.value = query
  }

  /**
   * Draws the header, the rows and the search into the panel. The header is drawn again only for a new interpreter or a
   * new panel. A newer value cancels a render that runs, so the panel always ends with the newest state.
   */
  private fun render() {
    val rows = binding.flatMapLatest { interpreter -> interpreter?.packagesState()?.map { interpreter to it } ?: flowOf(null) }
    val snapshots = EvoPyProjectModel.getInstance(project).snapshotFlow()
    serviceScope.launch {
      var drawnHeader: Pair<PythonInterpreter?, PyPackagingToolWindowPanel>? = null
      combine(binding, panel, rows, snapshots, combine(query, searchEpoch) { query, _ -> query }) { interpreter, panel, rows, snapshot, query ->
        RenderInput(interpreter, panel, rows?.takeIf { it.first == interpreter }?.second, moduleDependenciesOf(interpreter, snapshot), query)
      }.collectLatest { input ->
        val panel = input.panel ?: return@collectLatest
        if (drawnHeader != (input.interpreter to panel)) {
          drawHeader(panel, input.interpreter)
          drawnHeader = input.interpreter to panel
        }
        val interpreter = input.interpreter ?: return@collectLatest
        val state = input.state ?: return@collectLatest
        drawRows(panel, interpreter, state, input.dependencies, input.query)
      }
    }
  }

  private data class RenderInput(
    val interpreter: PythonInterpreter?,
    val panel: PyPackagingToolWindowPanel?,
    val state: PyPackagesState?,
    val dependencies: List<ModuleDepName>,
    val query: String,
  )

  private suspend fun drawHeader(panel: PyPackagingToolWindowPanel, interpreter: PythonInterpreter?) {
    val item = interpreter?.asItem()
    withContext(Dispatchers.EDT) {
      if (item == null) {
        panel.packageListController.setLoadingState(false)
        panel.contentVisible = false
        panel.setInterpreterPath(null)
        panel.packageListController.showNoSdkMessage()
        return@withContext
      }
      panel.startLoadingSdk(item.name)
      panel.setInterpreterPath(item.fullName)
      panel.syncSdkControllerSelection(interpreter)
      panel.contentVisible = true
      panel.setEmpty()
    }
  }

  private suspend fun drawRows(
    panel: PyPackagingToolWindowPanel,
    interpreter: PythonInterpreter,
    state: PyPackagesState,
    dependencies: List<ModuleDepName>,
    query: String,
  ) {
    when (val content = state.content) {
      // The header shows the loading state until the first build ends.
      PyPackagesContent.NotLoaded -> return
      is PyPackagesContent.Unavailable -> {
        showPackagesUnavailable(panel, interpreter, content.node)
        return
      }
      is PyPackagesContent.Ready, is PyPackagesContent.Failed -> Unit
    }
    val rows = rowsOf(state.content, dependencies)
    val prevSelected = withContext(Dispatchers.EDT) { panel.getSelectedPackage() }
    if (query.isEmpty()) {
      withContext(Dispatchers.EDT) {
        panel.resetSearch(rows, interpreter)
        prevSelected?.name?.let { panel.selectPackageName(it) }
      }
      return
    }
    val packageManager = currentPackageManager ?: return
    val allMatches = pruneTreeByQuery(rows, query)
    val comparator = createNameComparator(query, PyPIPackageRanking().downloads.await())
    val installedNormalized = packageManager.listInstalledPackagesSnapshot()
      .mapTo(HashSet()) { PyPackageName.normalizePackageName(it.name) }
    var shouldRerun = false
    val packagesFromRepos =
      packageManager
        .repositoryManager
        .searchPackages(query)
        .mapNotNull { (repository, result) ->
          if (result.pages.isEmpty()) return@mapNotNull null
          val allNames = mutableListOf<String>()
          var pageInvalidated = false
          // Drains every page already produced by the cache.search call for this typed
          // query. Bounded by the per-query match count (PyPI typed query ≈ hundreds, not
          // 800k). Eager flatten + single global sort gives the same priority order the
          // install dialog shows, paginated visually via tree.loadMore.
          for (page in result.pages) {
            val contents = page.contents().successOrNull
            if (contents == null) {
              pageInvalidated = true
              break
            }
            allNames.addAll(contents)
          }
          if (pageInvalidated) {
            shouldRerun = true
            return@mapNotNull null
          }
          val sortedAll = allNames.asSequence()
            .filterOutInstalled(repository, installedNormalized)
            .sortedWith(compareBy(comparator) { it.name })
            .toList()
          if (sortedAll.isEmpty()) return@mapNotNull null
          val displayable = sortedAll.take(PACKAGES_LIMIT)
          val exactMatch = displayable.indexOfFirst { StringUtil.equalsIgnoreCase(it.name, query) }
          PyPackagesViewData(repository, result, displayable, exactMatch, sortedAll)
        }
        .toList()

    if (shouldRerun) {
      rerunSearch()
      return
    }

    withContext(Dispatchers.EDT) {
      panel.showSearchResult(allMatches, packagesFromRepos + invalidRepositories)
      prevSelected?.name?.let { panel.selectPackageName(it) }
    }
  }

  /** Shows the refresh indicator while a build runs for a change that shows it. */
  private fun renderRefreshIndicator() {
    val indicator = binding.flatMapLatest { interpreter -> interpreter?.packagesState()?.map { it.showsIndicator } ?: flowOf(false) }
    serviceScope.launch {
      combine(panel, indicator.distinctUntilChanged()) { panel, visible -> panel to visible }.collectLatest { (panel, visible) ->
        if (panel == null) return@collectLatest
        withContext(Dispatchers.EDT) { panel.setRefreshIndicatorVisible(visible) }
      }
    }
  }

  /**
   * [trace] — when non-null the install runs directly in this trace instead of a fresh nested one, so
   * the caller's uuid is the one the spawned pip / uv process reports. Callers that show their own
   * in-progress UI need that: nothing between here and the process launcher adds another trace, so
   * whichever trace wraps this call is the one the process is tagged with.
   */
  suspend fun installPackage(
    installRequest: PythonPackageInstallRequest,
    options: List<String> = emptyList(),
    workspaceMember: PyWorkspaceMember? = null,
    dependencyGroup: PyDependencyGroup? = null,
    trace: TraceContext? = null,
  ) {
    val managerUI = currentManagerUI() ?: return
    val pyProject = workspaceMember?.let { managerUI.manager.workspaceSupport?.resolvePyProject(it) }

    withContext(trace ?: TraceContext(message("trace.context.packaging.tool.window.install"))) {
      PythonPackagesToolwindowStatisticsCollector.installPackageEvent.log(project)
      managerUI.installPackagesRequestBackground(installRequest, options, pyProject, dependencyGroup)?.let {
        handleActionCompleted(
          text = message("python.packaging.notification.installed", installRequest.title),
          displayId = PYTHON_PACKAGE_INSTALLED
        )
      }
      notifyPackageActionCompleted()
    }
  }

  suspend fun installPackage(pkg: PythonPackage, options: List<String> = emptyList()) {
    val managerUI = currentManagerUI() ?: return
    withContext(TraceContext(message("trace.context.packaging.tool.window.install"))) {
      val installRequest = managerUI.manager.findPackageSpecification(pkg.name, pkg.version)?.toInstallRequest() ?: return@withContext
      PythonPackagesToolwindowStatisticsCollector.installPackageEvent.log(project)
      managerUI.installPackagesRequestBackground(installRequest, options)?.let {
        handleActionCompleted(
          text = message("python.packaging.notification.installed", installRequest.title),
          displayId = PYTHON_PACKAGE_INSTALLED
        )
      }
      notifyPackageActionCompleted()
    }
  }

  suspend fun deletePackage(vararg selectedPackages: InstalledPackage) {
    val managerUI = currentManagerUI() ?: return

    withContext(TraceContext(message("trace.context.packaging.tool.window.delete"))) {
      PythonPackagesToolwindowStatisticsCollector.uninstallPackageEvent.log(project)

      val packagesByKey = selectedPackages.groupBy { Pair(it.workspaceMember, it.dependencyGroup) }

      for ((key, packages) in packagesByKey) {
        val (workspaceMember, dependencyGroup) = key
        val packageNames = packages.map { it.instance.name }
        managerUI.uninstallPackagesBackground(packageNames, workspaceMember, dependencyGroup) ?: return@withContext
      }

      refreshInstalledPackages()
      handleActionCompleted(
        text = message("python.packaging.notification.deleted", selectedPackages.joinToString(", ") { it.name }),
        displayId = PYTHON_PACKAGE_DELETED
      )
      notifyPackageActionCompleted()
    }
  }

  /** The UI of the current package manager of [currentInterpreter]. Built for each action, so a replaced manager is never used. */
  private fun currentManagerUI(): PythonPackageManagerUI? = currentPackageManager?.let(PythonPackageManagerUI::forPackageManager)

  /**
   * Signals to the tool-window view that a package install / uninstall has finished, so the
   * view can reset its own UI state (search text, focus owner, …). Service side just knows
   * "the action completed" and does not touch Swing directly — the view decides what "completed"
   * means visually.
   */
  private suspend fun notifyPackageActionCompleted() {
    withContext(Dispatchers.EDT) {
      toolWindowPanel?.onPackageActionCompleted()
    }
  }

  /** Binds [interpreter] at once. Does not wait for its packages. A bind of the bound interpreter changes nothing. */
  private fun bind(interpreter: PythonInterpreter?) {
    if (project.isDisposed) return
    binding.value = interpreter
  }

  /**
   * Binds [interpreter], then waits until its packages cover every change made before the call. Waits for the packages
   * only, and never for the render, so a caller under a modal dialog does not wait for the dialog to close.
   */
  @ApiStatus.Internal
  suspend fun initForInterpreter(interpreter: PythonInterpreter?) {
    bind(interpreter)
    interpreter?.awaitPackagesData()
  }

  /**
   * Shows why the packages could not be listed, with the manager's own fix as a link when it has one.
   *
   * An empty list in this state read as "this project has no packages", which is not what a `uv tree` the tool
   * refused to run means (PY-90174).
   */
  private suspend fun showPackagesUnavailable(panel: PyPackagingToolWindowPanel, interpreter: PythonInterpreter, state: PackagesUnavailableNode) {
    val updateLocked = currentPackageManager?.updateLockedAction()
    val actions = buildList {
      state.failedProcess?.let { failed ->
        // The process already wrote its command and its output to the Process Output tool window, so link to it
        // there instead of repeating either in a column too narrow to hold them (PY-90174).
        add(PackagesUnavailableAction(message("python.packaging.unavailable.show.output")) {
          showProcessExecutionErrorDialog(failed, project)
        })
      }
      val fixCommand = state.fixCommand
      if (fixCommand != null && updateLocked != null) {
        add(PackagesUnavailableAction(fixCommand) {
          serviceScope.launch {
            updateLocked().onFailure { thisLogger().warn("Failed to update the lock file: $it") }
            withContext(Dispatchers.Default) { PyPackagesData.of(interpreter) }.refreshAndAwait()
          }
        })
      }
    }
    withContext(Dispatchers.EDT) {
      panel.packageListController.showPackagesUnavailableMessage(state.description, actions)
    }
  }

  /**
   * Follows the interpreter every Python surface shows, so this view and the interpreter widget never name different ones.
   *
   * The value at the start binds at once, in the constructor. A collector would deliver it later, and it could then undo
   * the bind of a caller that came after the start, such as the install dialog. After the start, only a change of the
   * shared interpreter binds.
   */
  private fun followSharedInterpreter() {
    val shared = EvoPyProjectModel.getInstance(project).interpreter
    var applied = shared.value
    bind(applied)
    serviceScope.launch {
      shared.collect { interpreter ->
        if (interpreter == applied) return@collect
        applied = interpreter
        bind(interpreter)
      }
    }
  }

  /** Requests a build of the packages of the bound interpreter, and waits until the build ends. */
  suspend fun refreshInstalledPackages() {
    if (project.isDisposed) return
    val interpreter = currentInterpreter ?: return
    withContext(Dispatchers.Default) { PyPackagesData.of(interpreter) }.refreshAndAwait()
  }

  private suspend fun handleActionCompleted(text: @Nls String, displayId: String) {
    VirtualFileManager.getInstance().asyncRefresh()
    showPackagingNotification(text, displayId)
  }

  private suspend fun showPackagingNotification(text: @Nls String, displayId: String) {
    val notification = serviceAsync<NotificationGroupManager>()
      .getNotificationGroup("PythonPackages")
      .createNotification(text, NotificationType.INFORMATION)
      .setDisplayId(displayId)

    withContext(Dispatchers.EDT) {
      notification.notify(project)
    }
  }

  override fun dispose() {
    serviceScope.cancel()
  }

  fun reloadPackages() {
    val interpreter = currentInterpreter
    if (interpreter == null) {
      serviceScope.launch(Dispatchers.EDT) {
        toolWindowPanel?.packageListController?.setLoadingState(false)
        toolWindowPanel?.packageListController?.showNoSdkMessage()
      }
      return
    }
    serviceScope.launch(Dispatchers.Default + TraceContext(message("trace.context.packaging.tool.window"), serviceScope)) {
      val trace = TraceContext(message("trace.context.packaging.tool.window.sdk.reload", interpreter.asItem().name))
      withContext(trace) {
        PythonPackageManagerUI.forPythonInterpreter(interpreter).reloadPackagesBackground()
        PyPackagesData.of(interpreter).refreshAndAwait(trace = trace)
      }
    }
  }

  /**
   * The top-level rows of [content] for the tool window, with a row for each module dependency. A failed build keeps the
   * rows of the last build that gave rows.
   */
  private fun rowsOf(content: PyPackagesContent, dependencies: List<ModuleDepName>): List<DisplayablePackage> {
    val packages = when (content) {
      is PyPackagesContent.Ready -> content.packages
      is PyPackagesContent.Failed -> content.previous?.packages
      PyPackagesContent.NotLoaded, is PyPackagesContent.Unavailable -> null
    }
    return packages?.let { toolWindowRows(it, dependencies) }.orEmpty()
  }

  /** The module dependencies of the first Python project of [snapshot] that uses [interpreter]. */
  private fun moduleDependenciesOf(interpreter: PythonInterpreter?, snapshot: EvoPyProjectModel.Snapshot?): List<ModuleDepName> {
    if (interpreter == null || snapshot == null) return emptyList()
    return moduleDependencyNames(snapshot.evoPyProjects.firstOrNull { it.interpreter == interpreter })
  }

  /**
   * Drops repository hits whose PEP 503 normalized name matches an entry in [installedNormalized],
   * then wraps the rest in [InstallablePackage]. The caller computes the installed set once per
   * search (see [drawRows]) so every repository filters against the same bound venv.
   */
  private fun Sequence<String>.filterOutInstalled(
    repository: PyPackageRepository,
    installedNormalized: Set<String>,
  ): List<DisplayablePackage> =
    filterOutInstalledNames(installedNormalized)
      .map { pkg -> InstallablePackage(pkg, repository) }
      .toList()


  companion object {
    private const val PACKAGES_LIMIT = 50

    fun getInstance(project: Project): PyPackagingToolWindowService = project.service<PyPackagingToolWindowService>()

    /**
     * Normalized active-installations key for a package install (PY-91529); distinct from the
     * dialog's `"location:"` / `"command:"` keys because a package name can never contain a colon.
     */
    fun packageKey(packageName: String): String = PyActiveInstalls.packageKey(packageName)

    /**
     * Drops search hits whose PEP 503 normalized name is already installed. Pairs
     * `Django`/`django` and `typing-extensions`/`typing_extensions` by shared normalized key.
     */
    internal fun Sequence<String>.filterOutInstalledNames(installedNormalized: Set<String>): Sequence<String> =
      filter { PyPackageName.normalizePackageName(it) !in installedNormalized }

    /**
     * Query-aware comparator over package names: exact match first, then prefix matches, then the rest.
     * Within each group more popular packages (by [downloads], keyed by normalized name) come first,
     * then shorter prefix matches, then plain lexicographic name order so the sort is stable.
     */
    internal fun createNameComparator(query: String, downloads: Map<String, Int> = emptyMap()): Comparator<String> {
      val queryLowerCase = query.lowercase()
      return compareBy<String> {
        when {
          it.equals(queryLowerCase, ignoreCase = true) -> 0
          it.startsWith(queryLowerCase) -> 1
          else -> 2
        }
      }
        .thenByDescending { if (downloads.isEmpty()) 0 else downloads[PyPackageName.normalizePackageName(it)] ?: 0 }
        .thenBy { if (it.startsWith(queryLowerCase)) it.length else 0 }
        .thenBy { it }
    }
  }
}


/**
 * Whether a tool window attaching to an already-bound [PyPackagingToolWindowService] should have the
 * binding replayed into its fresh panel instead of re-binding the service.
 *
 * The service is a project service and outlives the tool window, so it can already be bound by the
 * time a panel is built — the install dialog and the pyproject.toml "+ Add package" inlay call
 * `initForInterpreter` directly, and [EvoPyProjectModel.interpreter] keeps that binding
 * fresh. Handing the same interpreter back to `initForInterpreter` would hit its "same interpreter" short-circuit and the
 * new panel would learn nothing at all: no path in the header, no module selection, empty package
 * tree. Binding and rendering are separate concerns, so the rendering half is replayed explicitly.
 *
 * Replaying is only right while the binding agrees with [interpreterToOpenOn]. A binding left over from
 * another subproject has to be replaced instead, or the tool window would open on a foreign
 * environment — and re-binding is safe there precisely because the interpreters differ, so `initForInterpreter` has
 * real work to do (PY-91300).
 */
internal fun shouldReplayBoundInterpreter(boundInterpreter: PythonInterpreter?, interpreterToOpenOn: PythonInterpreter?): Boolean =
  boundInterpreter != null && (interpreterToOpenOn == null || interpreterToOpenOn == boundInterpreter)