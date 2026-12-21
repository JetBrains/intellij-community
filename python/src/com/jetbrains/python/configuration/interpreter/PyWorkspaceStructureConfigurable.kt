// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.configuration.interpreter

import kotlinx.coroutines.flow.drop
import com.intellij.python.pyproject.model.evolution.EvoPyProjectModel
import com.intellij.python.sdk.backend.PythonInterpreterRegistry
import com.intellij.icons.AllIcons
import com.intellij.ide.DataManager
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.module.PrimaryModuleManager
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurableProvider
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.options.NoAutomaticReset
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.openapi.options.ex.Settings
import com.intellij.openapi.project.Project
import com.intellij.util.PlatformUtils
import com.intellij.openapi.ui.DialogPanel
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.TaskCancellation
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.platform.util.coroutines.childScope
import com.intellij.python.pyproject.model.PyProjectModelSettings
import com.intellij.python.pyproject.model.usePyprojectToml
import com.intellij.ui.CollectionListModel
import com.intellij.ui.OnePixelSplitter
import com.intellij.ui.SimpleColoredComponent
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.TopGap
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.popup.list.SelectablePanel
import com.intellij.util.asDisposable
import com.intellij.util.ui.JBInsets
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.jetbrains.python.PyBundle
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.PyProject.Companion.getPyProjects
import com.jetbrains.python.project.asPyProjectCandidate
import com.jetbrains.python.project.asPyProjectOrCandidate
import org.jetbrains.annotations.ApiStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Dimension
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.ListSelectionModel
import javax.swing.SwingConstants

/**
 * "Python | Workspace Structure" (multi-module) / "Project Structure" (single module) settings page introduced by
 * the interpreter settings redesign (PY-89840).
 *
 * Layout mirrors the platform's Project Structure > Modules view: master list of Python modules on the left,
 * per-module editor on the right with SDK selector plus Packages / Sources / Dependencies tabs.
 */
@ApiStatus.Internal
class PyWorkspaceStructureConfigurable(private val project: Project) : SearchableConfigurable, NoAutomaticReset {

  // Cancelled in disposeUIResources. Child of project-level scope → survives dialog close, dies
  // with project. Primary lifecycle primitive: anything launched here stops silently on dispose.
  private val sessionScope: CoroutineScope =
    project.service<PyWorkspaceStructureScope>().scope.childScope("PyWorkspaceStructureConfigurable")

  // Bridge for legacy `parentDisposable` APIs (panes that register listeners via Disposer).
  // Cancelling [sessionScope] disposes this child via `asDisposable`.
  private val sessionDisposable: Disposable = sessionScope.asDisposable()


  private val presenter: PyWorkspaceStructurePresenter = PyWorkspaceStructurePresenter()

  private val moduleListModel = CollectionListModel<PyProject>()
  private val moduleList: JBList<PyProject> = JBList(moduleListModel).apply {
    selectionMode = ListSelectionModel.SINGLE_SELECTION
    emptyText.text = PyBundle.message("configurable.PyWorkspaceStructureConfigurable.modules.empty")
    selectionBackground = background
    cellRenderer = ModuleListCellRenderer()
    addListSelectionListener {
      if (it.valueIsAdjusting) return@addListSelectionListener
      val selected = selectedValue
      if (selected != null) showModulePane(selected) else showPlaceholder()
    }
  }

  private val detailsCards: CardLayout = CardLayout()
  private val detailsHolder: JPanel = JPanel(detailsCards).apply {
    add(buildPlaceholder(), CARD_PLACEHOLDER)
    minimumSize = Dimension(0, 0)
    preferredSize = Dimension(0, 0)
  }

  private val modulePanes: MutableMap<PyProject, PyModuleDetailsPane> = LinkedHashMap()

  /**
   * The tab the user last clicked in any module pane. Shared across panes so switching module keeps the pick.
   * `null` until the user makes a pick — panes then default to their first visible tab.
   *
   * Read and written on the EDT only: the writer is a Swing `ChangeListener` on the per-pane tab strip, and the
   * readers run from [showModulePane] (an EDT card-switch callback) and from the pane's `rebuildTabs` chain, which
   * originates in the EDT constructor and the Swing visibility listener. No `@Volatile` for this reason.
   */
  private var preferredTab: PyModuleTab? = null

  /** Owns the auto-configure checkbox. */
  private lateinit var dialogPanel: DialogPanel

  /** Toggle commits on Apply (not on click), so `apply()` can run the follow-up cleanup. */
  private lateinit var autoConfigCheckBox: JCheckBox

  /** Visible only on pending ON → OFF transition. */
  private lateinit var autoConfigWarning: JBLabel

  /** Content area wrapper. Swapped by [apply] when toml-off collapses to single-module. */
  private val contentHolder: JPanel = JPanel(BorderLayout())

  override fun getId(): String = ID

  override fun getDisplayName(): String =
    if (isMultiModule()) PyBundle.message("configurable.PyWorkspaceStructureConfigurable.workspace.display.name")
    else PyBundle.message("configurable.PyWorkspaceStructureConfigurable.project.display.name")

  override fun createComponent(): JComponent {
    reloadModulesModel()

    // An interpreter can be added or removed outside this page, such as on All Interpreters. The combos follow the keys
    // of the registry, so a computation that adds or removes no interpreter reloads nothing.
    sessionScope.launch {
      PythonInterpreterRegistry.getInstance(project).keysFlow.drop(1).collect {
        withContext(Dispatchers.EDT) { refreshAllModuleCombos() }
      }
    }

    // The interpreter of a module can change outside this page, such as in the widget, and the interpreter library flow
    // fires no JDK-table event for it. Each snapshot states the interpreters after the change, so the panes follow it.
    sessionScope.launch {
      EvoPyProjectModel.getInstance(project).snapshotFlow().drop(1).collect {
        withContext(Dispatchers.EDT) { modulePanes.values.forEach { it.refreshModuleSdk() } }
      }
    }

    rebuildContentHolder()
    val toggleVisible = isAutoConfigToggleVisible()
    dialogPanel = panel {
      if (toggleVisible) {
        row {
          checkBox(PyBundle.message("configurable.PyWorkspaceStructureConfigurable.auto.configure.pyproject.toml"))
            .applyToComponent {
              isSelected = project.usePyprojectToml
              autoConfigCheckBox = this
              addItemListener { updateAutoConfigWarningVisibility() }
            }
        }
        indent {
          row {
            autoConfigWarning = JBLabel(
              PyBundle.message("configurable.PyWorkspaceStructureConfigurable.auto.configure.pyproject.toml.warning"),
              AllIcons.General.Warning,
              SwingConstants.LEFT,
            ).apply {
              foreground = UIUtil.getContextHelpForeground()
              iconTextGap = JBUI.CurrentTheme.ActionsList.elementIconGap()
              isVisible = false
            }
            cell(autoConfigWarning)
          }.topGap(TopGap.NONE)
        }
      }
      row {
        cell(contentHolder).align(Align.FILL).resizableColumn()
      }.resizableRow()
    }.apply {
      val insets = UIUtil.PANEL_REGULAR_INSETS
      border = JBUI.Borders.empty(insets.top, insets.left, 0, insets.right)
    }
    updateAutoConfigWarningVisibility()
    return dialogPanel
  }

  /** Show "subprojects will be reset" only on pending ON → OFF. */
  private fun updateAutoConfigWarningVisibility() {
    if (!::autoConfigWarning.isInitialized || !::autoConfigCheckBox.isInitialized) return
    val live = project.usePyprojectToml
    autoConfigWarning.isVisible = live && !autoConfigCheckBox.isSelected
  }

  /** Rebuild split-vs-single layout after toml toggle. Tree label stays static (ConfigurableWrapper). */
  private fun swapContentLayout() {
    rebuildContentHolder()
    contentHolder.revalidate()
    contentHolder.repaint()
  }

  private fun rebuildContentHolder() {
    contentHolder.removeAll()
    contentHolder.add(if (isMultiModule()) buildSplitLayout() else buildSingleModuleLayout(), BorderLayout.CENTER)
  }

  override fun isModified(): Boolean {
    if (isAutoConfigToggleVisible() &&
        ::autoConfigCheckBox.isInitialized &&
        autoConfigCheckBox.isSelected != project.usePyprojectToml) return true
    return modulePanes.values.any { it.isModified() }
  }

  /** Hide checkbox when registry is OFF (setter discards writes → isModified sticks). */
  private fun isAutoConfigToggleVisible(): Boolean =
    PyInterpreterSettingsFlags.isAutoConfigureToggleEnabled() &&
    PyProjectModelSettings.featureStateInRegistry != PyProjectModelSettings.FeatureState.OFF

  override fun reset() {
    if (isAutoConfigToggleVisible() && ::autoConfigCheckBox.isInitialized) {
      autoConfigCheckBox.isSelected = project.usePyprojectToml
      updateAutoConfigWarningVisibility()
    }
    modulePanes.values.forEach { it.reset() }
    reloadModulesModel()
  }

  @Throws(ConfigurationException::class)
  override fun apply() {
    val toggleVisible = isAutoConfigToggleVisible()
    val wasEnabled = project.usePyprojectToml
    val nowEnabled = when {
      !toggleVisible -> wasEnabled
      ::autoConfigCheckBox.isInitialized -> autoConfigCheckBox.isSelected
      else -> wasEnabled
    }
    // Sync — pane.apply() commits via modal progress. Cleanup (if any) runs against settled .iml.
    for (pane in modulePanes.values) pane.apply()
    val outcome = presenter.decideToggleOutcome(wasEnabled, nowEnabled)
    presenter.commitToggle(project, wasEnabled, nowEnabled)
    updateAutoConfigWarningVisibility()
    when (outcome) {
      PyWorkspaceStructurePresenter.ToggleOutcome.ToggledOff -> {
        // Snapshot before clear — the pipeline disposes these.
        val panesToDispose = modulePanes.values.toList()
        modulePanes.clear()
        detailsHolder.removeAll()
        detailsHolder.add(buildPlaceholder(), CARD_PLACEHOLDER)
        detailsCards.show(detailsHolder, CARD_PLACEHOLDER)
        moduleListModel.removeAll()
        // Null when the Configurable is shown outside Settings (search preview, standalone test
        // host) — the tree-label refresh is cosmetic there, so a missing host just skips it.
        val settingsHost = Settings.KEY.getData(DataManager.getInstance().getDataContext(dialogPanel))
        // Sync via modal progress, like every other commit on this page. On OK the dialog closes
        // right after `apply()` and `disposeUIResources` cancels `sessionScope`, so a cleanup
        // launched there died before `workspaceModel.update`: the setting persisted as off while
        // every pyproject module stayed in the model, with the sync service already stopped to
        // repair it (PY-94202).
        // Non-cancellable: the pipeline rewrites the workspace model, and a half-applied cleanup
        // is exactly the broken state this fix removes.
        runWithModalProgressBlocking(
          ModalTaskOwner.project(project),
          PyBundle.message("configurable.PyWorkspaceStructureConfigurable.auto.configure.pyproject.toml.cleanup"),
          TaskCancellation.nonCancellable(),
        ) {
          presenter.runToggledOffPipeline(
            project = project,
            disposeUi = { panesToDispose.forEach { it.disposeAsync() } },
          )
        }
        isMultiModuleCached = null
        swapContentLayout()
        reloadModulesModel()
        settingsHost?.revalidate()
      }
      PyWorkspaceStructurePresenter.ToggleOutcome.ToggledOn -> {
        modulePanes.values.forEach { it.refreshProjectLinksEnabled() }
      }
      PyWorkspaceStructurePresenter.ToggleOutcome.NoChange -> Unit
    }
  }

  override fun disposeUIResources() {
    // Cancel first: subscriptions, cleanup continuations, pane coroutines all stop before we
    // touch Swing state. `sessionDisposable` is disposed by the scope's `invokeOnCompletion`.
    sessionScope.cancel()
    modulePanes.values.forEach { it.dispose() }
    modulePanes.clear()
  }

  /** Refreshes the interpreter combos after an interpreter was added or removed outside this page. */
  private fun refreshAllModuleCombos() {
    modulePanes.values.forEach { it.refreshSdkCombo() }
  }



  /** Memoized to keep `getDisplayName` and layout branches consistent for a single dialog session. */
  private var isMultiModuleCached: Boolean? = null

  private fun isMultiModule(): Boolean {
    isMultiModuleCached?.let { return it }
    val computed = computeIsMultiModule()
    isMultiModuleCached = computed
    return computed
  }

  private fun computeIsMultiModule(): Boolean = pythonRelevantModules().size > 1

  private fun pythonRelevantModules(): List<PyProject> = workspacePyProjectsOf(project)

  /** The module that the page selects when it builds its list, see [selectModule]. */
  private var preferredModule: Module? = null

  /** Selects [module] in the module list, now or when the page builds its list. */
  internal fun selectModule(module: Module) {
    preferredModule = module
    moduleListModel.items.firstOrNull { it.platformModule == module }?.let { moduleList.setSelectedValue(it, true) }
  }

  private fun reloadModulesModel() {
    val modules = pythonRelevantModules()
    moduleListModel.replaceAll(modules)
    if (modules.isNotEmpty()) {
      moduleList.setSelectedValue(modules.firstOrNull { it.platformModule == preferredModule } ?: modules.first(), true)
    }
    else {
      showNoPythonProjects()
    }
  }

  private fun buildSplitLayout(): JComponent {
    val listScroll = JBScrollPane(moduleList).apply {
      border = JBUI.Borders.empty()
      viewportBorder = JBUI.Borders.empty()
      minimumSize = Dimension(0, 0)
      preferredSize = Dimension(0, 0)
    }

    return OnePixelSplitter(false, SPLITTER_PROPORTION_KEY, DEFAULT_SPLITTER_PROPORTION).apply {
      setHonorComponentsMinimumSize(true)
      firstComponent = listScroll
      secondComponent = JPanel(BorderLayout()).apply {
        border = JBUI.Borders.emptyLeft(UIUtil.PANEL_REGULAR_INSETS.left)
        add(detailsHolder, BorderLayout.CENTER)
        minimumSize = Dimension(0, 0)
        preferredSize = Dimension(0, 0)
      }
    }
  }

  private fun buildSingleModuleLayout(): JComponent {
    val pyProject = pythonRelevantModules().firstOrNull()
    if (pyProject != null) showModulePane(pyProject) else showNoPythonProjects()
    return detailsHolder
  }

  private fun showModulePane(pyProject: PyProject) {
    val cardName = moduleCardKey(pyProject)
    val existing = modulePanes[pyProject]
    if (existing != null) {
      existing.applyPreferredTab()
      detailsCards.show(detailsHolder, cardName)
      return
    }
    // Preload the candidates of the project links off-EDT, then build + show in one EDT hop so the Project Links tab
    // paints its final state from the first frame.
    sessionScope.launch {
      val projectLinkCandidates = project.getPyProjects().filter { it.baseDir != pyProject.baseDir }
      withContext(Dispatchers.EDT) {
        if (modulePanes[pyProject] != null) return@withContext
        val pane = PyModuleDetailsPane(
          pyProject = pyProject,
          isMultiModuleProvider = ::isMultiModule,
          initialProjectLinkCandidates = projectLinkCandidates,
          parentDisposable = sessionDisposable,
          preferredTabProvider = { preferredTab },
          onTabSelected = { preferredTab = it },
        )
        modulePanes[pyProject] = pane
        detailsHolder.add(pane.component, cardName)
        if (moduleList.selectedValue == pyProject || !isMultiModule()) {
          detailsCards.show(detailsHolder, cardName)
        }
      }
    }
    detailsCards.show(detailsHolder, CARD_PLACEHOLDER)
  }

  /** Shows that the project has no module to configure: no Python project and no root module, see [workspaceModulesOf]. */
  private fun showNoPythonProjects() {
    if (detailsHolder.components.none { it.name == CARD_NO_PYTHON_PROJECTS }) {
      val label = JLabel(PyBundle.message("configurable.PyWorkspaceStructureConfigurable.modules.empty"), SwingConstants.CENTER).apply {
        name = CARD_NO_PYTHON_PROJECTS
        foreground = UIUtil.getInactiveTextColor()
      }
      detailsHolder.add(label, CARD_NO_PYTHON_PROJECTS)
    }
    detailsCards.show(detailsHolder, CARD_NO_PYTHON_PROJECTS)
  }

  private fun showPlaceholder() {
    detailsCards.show(detailsHolder, CARD_PLACEHOLDER)
  }

  private fun moduleCardKey(pyProject: PyProject): String = "pyProject:${pyProject.baseDir}"

  private fun buildPlaceholder(): JComponent {
    return JLabel(PyBundle.message("configurable.PyWorkspaceStructureConfigurable.no.module"), SwingConstants.CENTER).apply {
      foreground = UIUtil.getInactiveTextColor()
    }
  }

  /**
   * Renders module rows with a rounded selection band via [SelectablePanel] — same recipe the
   * platform's popup list uses. A raw `SimpleListCellRenderer` would paint a full-width selection
   * rectangle, which spills past the arc corners; wrapping the label in a [SelectablePanel] with
   * `selectionArc` from the popup theme gives the Figma pill shape.
   */
  private class ModuleListCellRenderer : javax.swing.ListCellRenderer<PyProject> {
    private val label = SimpleColoredComponent().apply { isOpaque = false }
    private val panel: SelectablePanel = SelectablePanel.wrap(label).apply {
      val leftRightInset = JBUI.CurrentTheme.Popup.Selection.LEFT_RIGHT_INSET.unscaled.toInt()
      val innerInsets = JBUI.CurrentTheme.Popup.Selection.innerInsets().unscaled
      isOpaque = true
      selectionArc = JBUI.CurrentTheme.Popup.Selection.ARC.get()
      selectionInsets = JBInsets.create(0, leftRightInset)
      border = JBUI.Borders.empty(innerInsets.top, innerInsets.left + leftRightInset, innerInsets.bottom, innerInsets.right + leftRightInset)
    }

    override fun getListCellRendererComponent(
      list: javax.swing.JList<out PyProject>,
      value: PyProject?,
      index: Int,
      isSelected: Boolean,
      cellHasFocus: Boolean,
    ): java.awt.Component {
      label.clear()
      label.icon = com.jetbrains.python.icons.PythonIcons.Python.PythonClosed
      if (value != null) label.append(value.name)
      val bg = list.background
      panel.background = bg
      panel.selectionColor = if (isSelected) UIUtil.getListSelectionBackground(cellHasFocus) else null
      return panel
    }
  }


  companion object {
    const val ID: String = PY_WORKSPACE_CONFIGURABLE_ID
    private const val CARD_PLACEHOLDER = "placeholder"
    private const val CARD_NO_PYTHON_PROJECTS = "noPythonProjects"
    // Master-list proportion key persists the divider position across reopens, per the platform
    // convention used by Project Structure / Manage Packages / VCS History.
    private const val SPLITTER_PROPORTION_KEY = "PyWorkspaceStructureConfigurable.splitter.proportion"
    private const val DEFAULT_SPLITTER_PROPORTION = 0.28f
  }
}

/** Project-scoped CoroutineScope for the Workspace Structure page. Dies with the project. */
@Service(Service.Level.PROJECT)
internal class PyWorkspaceStructureScope(val scope: CoroutineScope)

/**
 * The modules that the Python > Workspace page lists: the modules of the Python projects of the [EvoPyProjectModel]
 * snapshot, by name. With [listsEveryModule], as in IntelliJ IDEA, every other module with a content root follows.
 * Without it, as in GoLand or WebStorm, the root module follows only when there is no Python project, see
 * [workspaceAddTargetOf]. Each other module gets the regular pane as a Python project candidate, see
 * [asPyProjectOrCandidate], and the interpreter that the user sets makes it a Python project.
 */
@ApiStatus.Internal
fun workspaceModulesOf(project: Project, listsEveryModule: Boolean = PlatformUtils.isIntelliJ()): List<Module> {
  val pyProjectModules = EvoPyProjectModel.getInstance(project).snapshotOrNull()?.evoPyProjects.orEmpty()
    .mapNotNull { it.pyProject.platformModule }
    .distinct()
    .sortedBy { it.name }
    .toList()
  if (!listsEveryModule) return pyProjectModules.ifEmpty { listOfNotNull(workspaceAddTargetOf(project)) }
  val others = ModuleManager.getInstance(project).modules
    .filter { it !in pyProjectModules && it.asPyProjectCandidate() != null }
    .sortedBy { it.name }
  return pyProjectModules + others
}

/**
 * The Python projects that the Python > Workspace page lists. First come the Python projects of the [EvoPyProjectModel]
 * snapshot by name, with or without a module. Then come the other modules of [workspaceModulesOf], each as a Python
 * project candidate, see [asPyProjectCandidate].
 */
@ApiStatus.Internal
fun workspacePyProjectsOf(project: Project, listsEveryModule: Boolean = PlatformUtils.isIntelliJ()): List<PyProject> {
  val snapshot = EvoPyProjectModel.getInstance(project).snapshotOrNull()
  val pyProjects = snapshot?.evoPyProjects.orEmpty().map { it.pyProject }.distinct().sortedBy { it.name }.toList()
  val candidates = workspaceModulesOf(project, listsEveryModule)
    .filter { module -> pyProjects.none { it.platformModule == module } }
    .mapNotNull { module -> snapshot?.forModule(module)?.pyProject ?: module.asPyProjectCandidate() }
  return (pyProjects + candidates).distinct()
}

/**
 * The module that the Python > Workspace page lists when [project] has no Python project: the root module, which is the
 * module of the project directory, see [PrimaryModuleManager.findPrimaryModule], else the only module. GoLand can
 * attach a directory as another module, and that module is not listed. `null` when no module fits.
 */
@ApiStatus.Internal
fun workspaceAddTargetOf(project: Project): Module? =
  PrimaryModuleManager.findPrimaryModule(project) ?: ModuleManager.getInstance(project).modules.singleOrNull()
