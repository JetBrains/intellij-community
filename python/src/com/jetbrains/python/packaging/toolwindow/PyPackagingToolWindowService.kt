// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.packaging.toolwindow

import com.intellij.python.pyproject.model.evolution.currentPythonInterpreter
import com.intellij.notification.NotificationGroupManager
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.roots.ModuleRootEvent
import com.intellij.openapi.roots.ModuleRootListener
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.options.ex.SingleConfigurableEditor
import com.intellij.openapi.project.Project
import com.jetbrains.python.sdk.ModuleOrProject
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFileManager
import com.jetbrains.python.NON_INTERACTIVE_ROOT_TRACE_CONTEXT
import com.jetbrains.python.PyBundle.message
import com.jetbrains.python.Result
import com.jetbrains.python.TraceContext
import com.jetbrains.python.getOrNull
import com.jetbrains.python.onFailure
import com.jetbrains.python.packaging.PyPackageName
import com.jetbrains.python.packaging.PyPackageService
import com.jetbrains.python.packaging.cache.PythonPackageSearchPage
import com.jetbrains.python.packaging.cache.PythonPackageSearchResult
import com.jetbrains.python.packaging.common.PythonPackage
import com.jetbrains.python.packaging.common.PythonPackageDetails
import com.jetbrains.python.packaging.common.PythonPackageManagementListener
import com.intellij.python.sdk.backend.asItem
import com.intellij.openapi.module.Module
import com.intellij.python.pyproject.model.evolution.evoPyProjects
import com.intellij.python.sdk.backend.PythonInterpreter
import com.jetbrains.python.packaging.common.PythonRepositoryPackageSpecification
import com.jetbrains.python.packaging.conda.CondaPackage
import com.intellij.python.pyproject.PyDependencyGroup
import com.jetbrains.python.packaging.management.PyWorkspaceMember
import com.jetbrains.python.packaging.management.PythonPackageInstallRequest
import com.jetbrains.python.packaging.management.PythonPackageManager
import com.jetbrains.python.packaging.management.findPackageSpecification
import com.jetbrains.python.packaging.management.toInstallRequest
import com.jetbrains.python.packaging.management.ui.PythonPackageManagerUI
import com.jetbrains.python.packaging.management.ui.notify
import com.jetbrains.python.packaging.packageRequirements.PackagesUnavailableNode
import com.jetbrains.python.packaging.pip.PipRepositoryManager
import com.jetbrains.python.packaging.toolwindow.packages.PackagesUnavailableAction
import com.jetbrains.python.packaging.utils.PyPIPackageRanking
import com.jetbrains.python.showProcessExecutionErrorDialog
import com.intellij.python.requirements.pyRequirement
import com.jetbrains.python.packaging.repository.PyPackageRepositories
import com.intellij.python.pyproject.model.evolution.EvoPyProjectModel
import com.jetbrains.python.packaging.repository.PyPackageRepository
import com.jetbrains.python.packaging.repository.PyRepositoriesList
import com.jetbrains.python.packaging.repository.checkValid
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
import com.jetbrains.python.sdk.pySdkAdditionalData
import com.jetbrains.python.statistics.PythonPackagesIdsHolder.Companion.PYTHON_PACKAGE_DELETED
import com.jetbrains.python.statistics.PythonPackagesIdsHolder.Companion.PYTHON_PACKAGE_INSTALLED
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls

@Service(Service.Level.PROJECT)
internal class PyPackagingToolWindowService(val project: Project, val serviceScope: CoroutineScope) : Disposable {
  // Written on EDT when the tool window builds its content, read from every background coroutine
  // here. Volatile like `interpreterContext` / `installedPackages`, otherwise a refresh already in flight
  // when the panel is attached can still observe `null` and silently drop its render.
  @Volatile private var toolWindowPanel: PyPackagingToolWindowPanel? = null
  @Volatile private var installedPackages: List<DisplayablePackage> = emptyList()

  /**
   * Names of rows that should render with a module glyph instead of a package glyph — uv/poetry
   * workspace members plus every JPS module carrying its own `pyproject.toml`. Populated once per
   * SDK refresh in [refreshInstalledPackagesImpl]; the renderer reads it from
   * [PyPackagingToolWindowService.getInstance] so it does not have to re-query the workspace on
   * every paint.
   */
  @Volatile var moduleAliasNames: Set<String> = emptySet()
    private set
  private var searchJob: Job? = null
  private var currentQuery: String = ""
  internal val activeSearchQuery: String get() = currentQuery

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

  private data class InterpreterContext(
    val interpreter: PythonInterpreter,
    val managerUI: PythonPackageManagerUI
  ) {
    val manager: PythonPackageManager
      get() = managerUI.manager
  }

  @Volatile private var interpreterContext: InterpreterContext? = null

  /** The interpreter this tool window shows, or `null` when it shows none. */
  internal val currentInterpreter: PythonInterpreter?
    get() = interpreterContext?.interpreter

  /** The package manager of [currentInterpreter]. A reader uses it instead of building its own. */
  internal val currentPackageManager: PythonPackageManager?
    get() = interpreterContext?.manager

  /**
   * The module of the first Python project that uses [currentInterpreter], or `null` when none does.
   *
   * An interpreter can serve several projects. The install dialog then targets the first one, unless the user picks
   * a module.
   */
  internal suspend fun findCurrentInterpreterModule(): Module? {
    val interpreter = currentInterpreter ?: return null
    return project.evoPyProjects().firstOrNull { it.interpreter == interpreter }?.pyProject?.residesOnModule
  }


  private val invalidRepositories: List<PyInvalidRepositoryViewData>
    get() = service<PyPackageRepositories>().invalidRepositories.filter { it.enabled }.map(::PyInvalidRepositoryViewData)

  init {
    subscribeToChanges()
  }

  fun initialize(toolWindowPanel: PyPackagingToolWindowPanel) {
    this.toolWindowPanel = toolWindowPanel
    serviceScope.launch(Dispatchers.IO) {
      val interpreterToOpenOn = project.currentPythonInterpreter()
      val boundInterpreter = interpreterContext?.interpreter
      if (shouldReplayBoundInterpreter(boundInterpreter, interpreterToOpenOn)) {
        checkNotNull(boundInterpreter)
        publishInterpreterToPanel(boundInterpreter)
        withContext(Dispatchers.EDT) {
          toolWindowPanel.contentVisible = true
          // `installedPackages` is already in memory from the earlier binding, so replaying the
          // active query paints it into the new panel without a second package-manager round-trip.
          // Its terminal `resetSearch` / `showSearchResult` also clears the loading state that
          // `publishInterpreterToPanel` just raised.
          handleSearch(currentQuery)
        }
        return@launch
      }
      initForInterpreter(interpreterToOpenOn)
    }
  }

  suspend fun detailsForPackage(selectedPackage: DisplayablePackage): PythonPackageDetails? {
    val context = interpreterContext ?: return null
    val packageManager = context.manager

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
   * Finds all packages (both installed and requirements) that match the given query.
   */
  @ApiStatus.Internal
  fun findAllMatchingPackages(query: String): List<DisplayablePackage> = pruneTreeByQuery(installedPackages, query)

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

  fun rerunSearch() {
    handleSearch(currentQuery)
  }

  fun handleSearch(query: String) {
    currentQuery = query

    val context = interpreterContext ?: return
    val packageManager = context.manager
    val prevSelected = toolWindowPanel?.getSelectedPackage()

    searchJob?.cancel()
    searchJob = serviceScope.launch {
      if (query.isNotEmpty()) {
        val allMatches = pruneTreeByQuery(installedPackages, query)
        val comparator = createNameComparator(query, PyPIPackageRanking().downloads.await())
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
                .filterOutInstalled(repository)
                .sortedWith(compareBy(comparator) { it.name })
                .toList()
              val displayable = sortedAll.take(PACKAGES_LIMIT)
              val exactMatch = displayable.indexOfFirst { StringUtil.equalsIgnoreCase(it.name, query) }
              PyPackagesViewData(repository, result, 0, displayable, exactMatch, sortedAll)
            }
            .toList()

        if (shouldRerun) {
          rerunSearch()
          return@launch
        }

        if (isActive) {
          withContext(Dispatchers.EDT) {
            toolWindowPanel?.showSearchResult(allMatches, packagesFromRepos + invalidRepositories)
            prevSelected?.name?.let { toolWindowPanel?.selectPackageName(it) }
          }
        }
      }
      else {
        var shouldRerun = false
        val packagesByRepository =
          packageManager
            .repositoryManager
            .searchPackages("", PACKAGES_LIMIT)
            .mapNotNull { (repository, result) ->
              val displayable =
                if (result.pages.size == 1) {
                  result.pages[0].contents().successOrNull?.asSequence()?.filterOutInstalled(repository)
                }
                else {
                  emptyList()
                }

              if (displayable == null) {
                shouldRerun = true
                return@mapNotNull null
              }

              PyPackagesViewData(repository, result, 0, displayable)
            }
            .toList()

        if (shouldRerun) {
          rerunSearch()
          return@launch
        }

        if (isActive) {
          withContext(Dispatchers.EDT) {
            toolWindowPanel?.resetSearch(installedPackages, currentInterpreter)
            prevSelected?.name?.let { toolWindowPanel?.selectPackageName(it) }
          }
        }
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
    val context = interpreterContext ?: return
    val managerUI = context.managerUI
    val module = workspaceMember?.let { context.manager.workspaceSupport?.resolveModule(it) }

    withContext(trace ?: TraceContext(message("trace.context.packaging.tool.window.install"))) {
      PythonPackagesToolwindowStatisticsCollector.installPackageEvent.log(project)
      managerUI.installPackagesRequestBackground(installRequest, options, module, dependencyGroup)?.let {
        handleActionCompleted(
          text = message("python.packaging.notification.installed", installRequest.title),
          displayId = PYTHON_PACKAGE_INSTALLED
        )
      }
      notifyPackageActionCompleted()
    }
  }

  suspend fun installPackage(pkg: PythonPackage, options: List<String> = emptyList()) {
    val context = interpreterContext ?: return
    withContext(TraceContext(message("trace.context.packaging.tool.window.install"))) {
      val installRequest = context.manager.findPackageSpecification(pkg.name, pkg.version)?.toInstallRequest() ?: return@withContext
      PythonPackagesToolwindowStatisticsCollector.installPackageEvent.log(project)
      context.managerUI.installPackagesRequestBackground(installRequest, options)?.let {
        handleActionCompleted(
          text = message("python.packaging.notification.installed", installRequest.title),
          displayId = PYTHON_PACKAGE_INSTALLED
        )
      }
      notifyPackageActionCompleted()
    }
  }

  suspend fun deletePackage(vararg selectedPackages: InstalledPackage) {
    val context = interpreterContext ?: return
    val managerUI = context.managerUI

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

  /**
   * Pushes everything the view derives from the interpreter alone: header interpreter path, package-list
   * header name and loading state, module list selection. Extracted from [initForInterpreter] because a
   * panel can be attached *after* the service is already bound to that interpreter, in which case
   * [initForInterpreter] short-circuits and only this part has to be replayed — see [initialize]
   * (PY-91300).
   */
  private suspend fun publishInterpreterToPanel(interpreter: PythonInterpreter) {
    val item = interpreter.asItem()
    withContext(Dispatchers.EDT) {
      toolWindowPanel?.let {
        it.startLoadingSdk(item.name)
        it.setInterpreterPath(item.fullName)
        it.syncSdkControllerSelection(interpreter)
      }
    }
  }

  @ApiStatus.Internal
  suspend fun initForInterpreter(interpreter: PythonInterpreter?) {
    if (project.isDisposed) return
    if (interpreter != null && interpreter == currentInterpreter) {
      return
    }

    val previousInterpreter = currentInterpreter

    if (interpreter == null) {
      interpreterContext = null
      withContext(Dispatchers.EDT) {
        toolWindowPanel?.let {
          it.packageListController.setLoadingState(false)
          it.contentVisible = false
          it.setInterpreterPath(null)
        }
      }
      showNoInterpreterMessage()
      return
    }

    publishInterpreterToPanel(interpreter)

    interpreterContext = InterpreterContext(
      interpreter = interpreter,
      managerUI = PythonPackageManagerUI.forPythonInterpreter(project, interpreter)
    )

    withContext(Dispatchers.EDT) {
      toolWindowPanel?.let {
        it.contentVisible = currentInterpreter != null
        if (currentInterpreter == null || currentInterpreter != previousInterpreter) {
          it.setEmpty()
        }
      }
    }

    withContext(NON_INTERACTIVE_ROOT_TRACE_CONTEXT) {
      refreshInstalledPackages()
    }
  }

  /**
   * Shows why the packages could not be listed, with the manager's own fix as a link when it has one.
   *
   * An empty list in this state read as "this project has no packages", which is not what a `uv tree` the tool
   * refused to run means (PY-90174).
   */
  private suspend fun showPackagesUnavailable(state: PackagesUnavailableNode, manager: PythonPackageManager) {
    val updateLocked = manager.updateLockedAction()
    val actions = buildList {
      state.failedProcess?.let { failed ->
        // The process already wrote its command and its output to the Process Output tool window, so link to it
        // there instead of repeating either in a column too narrow to hold them (PY-90174).
        add(PackagesUnavailableAction(message("python.packaging.unavailable.show.output")) {
          showProcessExecutionErrorDialog(failed, project)
        })
      }
      if (state.fixCommand != null && updateLocked != null) {
        add(PackagesUnavailableAction(state.fixCommand) {
          serviceScope.launch {
            updateLocked().onFailure { thisLogger().warn("Failed to update the lock file: $it") }
            refreshInstalledPackages()
          }
        })
      }
    }
    withContext(Dispatchers.EDT) {
      installedPackages = emptyList()
      toolWindowPanel?.packageListController?.showPackagesUnavailableMessage(state.description, actions)
    }
  }

  private fun showNoInterpreterMessage() {
    serviceScope.launch(Dispatchers.EDT) {
      installedPackages = emptyList()
      toolWindowPanel?.packageListController?.showNoSdkMessage()
    }
  }

  private fun subscribeToChanges() {
    followSharedInterpreter()
    followPackageManager()
    subscribeToPackageManagementChanges()
  }

  /**
   * Rebinds this view when the bound manager no longer [PythonPackageManager.matchesSdk] its interpreter.
   * The commit that changes the root dependency file of the interpreter fires [ModuleRootListener.rootsChanged].
   * The rebind runs off the event thread.
   */
  private fun followPackageManager() {
    project.messageBus.connect(serviceScope).subscribe(ModuleRootListener.TOPIC, object : ModuleRootListener {
      override fun rootsChanged(event: ModuleRootEvent) {
        val context = interpreterContext ?: return
        if (context.manager.matchesSdk()) return
        serviceScope.launch(Dispatchers.IO + NON_INTERACTIVE_ROOT_TRACE_CONTEXT) { rebind(context) }
      }
    })
  }

  /** Binds this view to the current manager of the interpreter of [context], while [context] is still the bound one. */
  private suspend fun rebind(context: InterpreterContext) {
    if (project.isDisposed || interpreterContext !== context) return
    interpreterContext = InterpreterContext(context.interpreter, PythonPackageManagerUI.forPythonInterpreter(project, context.interpreter))
    refreshInstalledPackages()
  }

  /**
   * Follows the interpreter every Python surface shows, so this view and the interpreter widget never name different
   * ones.
   *
   * The resolving used to live here as well — the file's own module, the project's roots, the SDK topic — and it
   * answered differently from the widget's: a file whose module carried no interpreter cleared this view while the
   * widget kept showing the workspace's (PY-90174). [EvoPyProjectModel.interpreter] is the one answer now, and it
   * already re-emits on everything those listeners watched, since a module's interpreter is part of the module entity
   * the structure is computed from.
   */
  private fun followSharedInterpreter() {
    serviceScope.launch {
      EvoPyProjectModel.getInstance(project).interpreter.collect { initForInterpreter(it) }
    }
  }


  private fun subscribeToPackageManagementChanges() {
    ApplicationManager.getApplication().messageBus.connect(serviceScope)
      .subscribe(PythonPackageManager.PACKAGE_MANAGEMENT_TOPIC, object : PythonPackageManagementListener {
        override fun packagesChanged(interpreter: PythonInterpreter) {
          val context = interpreterContext ?: return
          if (context.interpreter == interpreter) {
            serviceScope.launch(Dispatchers.IO + NON_INTERACTIVE_ROOT_TRACE_CONTEXT) {
              refreshInstalledPackages()
            }
          }
        }

        override fun outdatedPackagesChanged(interpreter: PythonInterpreter) {
          val context = interpreterContext ?: return
          if (context.interpreter == interpreter) {
            serviceScope.launch(Dispatchers.IO + NON_INTERACTIVE_ROOT_TRACE_CONTEXT) {
              refreshInstalledPackages(showIndicator = false)
            }
          }
        }
      })
  }




  suspend fun refreshInstalledPackages(showIndicator: Boolean = true) {
    if (project.isDisposed) return
    val context = interpreterContext ?: return
    
    if (showIndicator) {
      showRefreshIndicatorIfNeeded()
    }
    
    try {
      refreshInstalledPackagesImpl(context)
    }
    finally {
      if (showIndicator) {
        hideRefreshIndicatorIfNeeded()
      }
    }
  }

  private suspend fun showRefreshIndicatorIfNeeded() {
      withContext(Dispatchers.EDT) {
        toolWindowPanel?.setRefreshIndicatorVisible(true)
      }
  }

  private suspend fun hideRefreshIndicatorIfNeeded() {
      withContext(Dispatchers.EDT) {
        toolWindowPanel?.setRefreshIndicatorVisible(false)
    }
  }

  private suspend fun refreshInstalledPackagesImpl(context: InterpreterContext) {
    val result = buildDisplayablePackages(ModuleOrProject.ProjectOnly(project), context.manager)
    if (result.unavailable != null) {
      showPackagesUnavailable(result.unavailable, context.manager)
      return
    }
    withContext(Dispatchers.Default) {
      val topLevelNames = result.packages.mapTo(HashSet()) { it.name }
      val moduleDeps = result.jpsModuleDependencyNames
        .filter { it.value !in topLevelNames }
        .map { ModuleDependencyDisplayablePackage(it.value) }
      installedPackages = (result.packages + moduleDeps).sortedWith(compareBy({ getBuilderSortPriority(it) }, { it.name.lowercase() }))
      moduleAliasNames = result.moduleAliasNames.mapTo(HashSet()) { it.value }
    }
    withContext(Dispatchers.EDT) {
      handleSearch(query = currentQuery)
    }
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

  private fun processPackagesForRepo(
    result: PythonPackageSearchResult,
    pageIndex: Int,
    query: String,
    repository: PyPackageRepository,
  ): Result<PyPackagesViewData, PythonPackageSearchPage.DataInvalidatedError> {
    val contents = result.pages[pageIndex].contents().getOr { return it }
    val shownPackages = contents.asSequence().filterOutInstalled(repository)
    val exactMatch = shownPackages.indexOfFirst { StringUtil.equalsIgnoreCase(it.name, query) }
    return Result.Success(PyPackagesViewData(repository, result, pageIndex, shownPackages, exactMatch))
  }

  override fun dispose() {
    searchJob?.cancel()
    serviceScope.cancel()
  }

  fun reloadPackages() {
    val context = interpreterContext
    if (context == null) {
      serviceScope.launch(Dispatchers.EDT) {
        toolWindowPanel?.packageListController?.setLoadingState(false)
      }
      showNoInterpreterMessage()
      return
    }
    serviceScope.launch(Dispatchers.Default + TraceContext(message("trace.context.packaging.tool.window"), serviceScope)) {
      withContext(TraceContext(message("trace.context.packaging.tool.window.sdk.reload", context.interpreter.asItem().name))) {
        context.managerUI.reloadPackagesBackground()
        refreshInstalledPackages()
      }
    }
  }

  fun manageRepositories() {
    val updated = SingleConfigurableEditor(project, PyRepositoriesList(project)).showAndGet()
    if (updated) {
      PythonPackagesToolwindowStatisticsCollector.repositoriesChangedEvent.log(project)
      serviceScope.launch(Dispatchers.IO + TraceContext(message("trace.context.packaging.tool.window"), serviceScope)) {
        val packageService = PyPackageService.getInstance()
        val repositoryService = service<PyPackageRepositories>()
        val allRepos = repositoryService.repositories.map { it.repositoryUrl }
        packageService.additionalRepositories.asSequence()
          .filter { it !in allRepos }
          .forEach { packageService.removeRepository(it) }

        val (valid, invalid) = repositoryService.repositories.partition { it.checkValid() }
        repositoryService.invalidRepositories.clear()
        repositoryService.invalidRepositories.addAll(invalid)
        invalid.forEach { repo ->
          if (repo.repositoryUrl.isNotEmpty()) packageService.removeRepository(repo.repositoryUrl)
          repo.enabled = false
        }

        valid.asSequence()
          .map { it.repositoryUrl }
          .filter { it !in packageService.additionalRepositories }
          .forEach { packageService.addRepository(it) }

        project.service<PipRepositoryManager>()
          .refreshAddedCaches()
          .onFailure {
            it.notify(project)
          }
        
        refreshInstalledPackages()
      }
    }
  }

  fun getMoreResultsForPage(
    repository: PyPackageRepository,
    result: PythonPackageSearchResult,
    pageIndex: Int,
  ): Result<PyPackagesViewData, PythonPackageSearchPage.DataInvalidatedError> {
    return processPackagesForRepo(
      result,
      pageIndex + 1,
      currentQuery,
      repository
    )
  }

  /**
   * Wraps every repository hit in [InstallablePackage]. Historically this filter also stripped
   * items whose names matched the currently installed set (so an "installed" package would never
   * appear in the "Uninstalled" tree). The filter hid rows that repositories still counted toward
   * the header total — the group header could show `Conda (1 found)` with no rows underneath.
   * The user-visible fix is to keep every row the repository returned; the "already installed"
   * status is now surfaced by the row rendering, not by hiding the row.
   */
  private fun Sequence<String>.filterOutInstalled(repository: PyPackageRepository): List<DisplayablePackage> {
    return map { pkg -> InstallablePackage(pkg, repository) }.toList()
  }


  companion object {
    private const val PACKAGES_LIMIT = 50

    fun getInstance(project: Project): PyPackagingToolWindowService = project.service<PyPackagingToolWindowService>()

    /**
     * Normalized active-installations key for a package install (PY-91529); distinct from the
     * dialog's `"location:"` / `"command:"` keys because a package name can never contain a colon.
     */
    fun packageKey(packageName: String): String = PyActiveInstalls.packageKey(packageName)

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
