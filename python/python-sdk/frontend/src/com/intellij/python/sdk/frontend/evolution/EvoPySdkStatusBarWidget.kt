package com.intellij.python.sdk.frontend.evolution

import com.intellij.icons.AllIcons
import com.intellij.ide.ui.icons.icon
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.components.service
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootEvent
import com.intellij.openapi.roots.ModuleRootListener
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ProjectRootModificationTracker
import com.intellij.openapi.ui.popup.ListPopup
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.openapi.wm.impl.status.EditorBasedStatusBarPopup
import com.intellij.platform.project.projectId
import com.intellij.python.sdk.common.evolution.EvoLeafDto
import com.intellij.python.sdk.common.evolution.EvoNodeDto
import com.intellij.python.sdk.common.evolution.EvoPyProjectDto
import com.intellij.python.sdk.common.evolution.PyEvoRegistry
import com.intellij.python.sdk.common.evolution.PyEvoWidgetCollector
import com.intellij.python.sdk.common.evolution.PyInterpreterDto
import com.intellij.python.sdk.common.evolution.evoRpcOrNull
import com.intellij.python.sdk.common.evolution.requestEvoAssociatedInterpreters
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.NonNls
import com.intellij.python.sdk.common.evolution.requestEvoCurrentInterpreter
import com.intellij.python.sdk.common.evolution.requestEvoNodes
import com.intellij.python.sdk.common.evolution.requestEvoPyProjects
import com.intellij.python.sdk.common.evolution.requestEvoSdkConfigurationInProgress
import com.intellij.python.sdk.common.evolution.requestEvoShortcuts
import com.intellij.python.sdk.frontend.PySdkFrontendBundle
import com.intellij.python.sdk.frontend.evolution.components.EvoTreeStaticNodeElement
import com.intellij.ui.AnimatedIcon
import java.util.concurrent.ConcurrentHashMap
import javax.swing.Icon
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.util.Disposer
import com.intellij.python.sdk.common.evolution.requestEvoPackageManagerActions
import com.intellij.ui.awt.RelativePoint
import java.awt.Point

private const val ID: String = "EvoPySdkStatusBarWidget"

private val LOG = logger<PySdkStatusBarWidgetFactory>()

/** How long (ms) after the popup is closed a re-open still reuses the built tree instead of rebuilding (rescanning). */
private fun popupTreeTtlMs(): Long = PyEvoRegistry.popupTreeCacheSeconds.toLong() * 1000

/**
 * How long (ms) the widget keeps a fetched "Shortcuts" list before it asks the backend again.
 *
 * The suggestions change with the project on disk — a dependency file written, a tool installed — and nothing tells the
 * frontend about it. So they are re-read on a timer instead, as the "no interpreter configured" inspection re-reads them
 * on each of its own runs. Matches the backend cache behind the answer (`PySdkConfiguratorsCache`), which makes a
 * re-read that finds no change cost one RPC call and no probe.
 */
private const val SHORTCUTS_TTL_MS: Long = 20_000

/**
 * How long to wait before probing the tools again when the last probe found none.
 *
 * A probe run while the IDE is still starting can come back empty for every tool, and that answer used to be cached
 * as final — the popup then offered no "Change Environment" section until an open re-probed for the *next* one
 * (PY-91967). A machine with genuinely no tools installed re-probes on this interval, which `PyExecutableCache`
 * makes cheap.
 */
private const val EMPTY_NODES_RETRY_MS: Long = 5_000

/** Fading Python logo for the neutral "loading" state (no specific tool yet); configuring uses the tool's own logo. */
private val PYTHON_FADING_ICON: Icon = AnimatedIcon.Fading(AllIcons.Language.Python)

internal class PySdkStatusBarWidgetFactory : StatusBarWidgetFactory {
  override fun getId(): String = ID

  override fun getDisplayName(): String = PySdkFrontendBundle.message("evo.sdk.status.bar.widget.factory.display.name")

  override fun createWidget(project: Project, scope: CoroutineScope): StatusBarWidget = EvoPySdkStatusBarWidget(project, scope)
}

private class EvoPySdkStatusBarWidget(project: Project, scope: CoroutineScope) : EditorBasedStatusBarPopup(
  project = project,
  isWriteableFileRequired = false,
  scope = scope,
) {
  /**
   * The project's Python structure, as the backend pushes it: every `PyProject` that exists, which one is the project's
   * own, and how they group into tool workspaces.
   *
   * The frontend cannot derive any of this — `PyProject` is a backend notion — so until the first emission arrives the
   * widget knows of no target at all and stays hidden. Every later emission replaces this wholesale, so the three
   * questions below are always answered from one consistent generation.
   *
   * [project] is the project that the backend sent the structure for, see [targetProject].
   */
  private class Structure(val project: Project, private val dtos: List<EvoPyProjectDto>) {
    private val byKey: Map<String, EvoPyProjectDto> = dtos.associateBy { it.key }

    /** The `PyProject` rooted at the project's own base dir; `null` when the project root is not a Python one. */
    val main: EvoPyProjectDto? = dtos.firstOrNull { it.isMain }

    val keys: Set<String> get() = byKey.keys

    operator fun get(key: String): EvoPyProjectDto? = byKey[key]

    /**
     * The `PyProject` [module] is, or `null` when it is not a Python module at all.
     *
     * Matched by content root rather than by module name: a `PyProject`'s key *is* one of its module's content roots
     * (see `PyProject.baseDir`), and a path — unlike a name — is not reassigned by a rename. Both sides spell it
     * system-independently, so this is plain string equality.
     */
    fun of(module: Module): EvoPyProjectDto? =
      ModuleRootManager.getInstance(module).contentRoots.firstNotNullOfOrNull { byKey[it.path] }

    /** The `PyProject` whose module holds [path], by the content roots the backend sent — see [pyProjectForPath]. */
    fun ofPath(path: String): EvoPyProjectDto? = pyProjectForPath(dtos, path)

    /** Display name of the workspace [target] takes part in, or `null` when it is standalone. */
    fun workspaceRootName(target: EvoPyProjectDto): String? = target.workspaceRootKey?.let { byKey[it] }?.name

    /**
     * The project the widget asks about on [target]'s behalf: the root of the workspace it takes part in, or itself
     * when it is standalone.
     *
     * A workspace has one interpreter, so every member answers the same and one of them can answer for all.
     */
    fun askedProjectOf(target: EvoPyProjectDto): String = target.workspaceRootKey?.takeIf { it in byKey } ?: target.key

    /**
     * The key [target]'s data is held under: its interpreter, or the project it is asked about when it has none.
     *
     * The widget states an interpreter, so its data belongs to that interpreter. Held per project, two projects on one
     * interpreter each fetched their own, and moving between them put the widget back into its loading state with
     * nothing to load (PY-90174). The snapshot states the interpreter, so this needs no fetch to answer — a project
     * the widget has never asked about renders from what another on the same interpreter already fetched.
     */
    fun dataKeyOf(target: EvoPyProjectDto): String =
      target.interpreterRef?.let { "interpreter:$it" } ?: askedProjectOf(target)

    /** Every key [dataKeyOf] can return, so an entry no project can reach any more is dropped. */
    val dataKeys: Set<String> get() = byKey.values.mapTo(mutableSetOf()) { dataKeyOf(it) }
  }

  /** Current Eel interpreter (for display) + popup data (nodes, associated interpreters, shortcuts), fetched asynchronously over RPC. */
  private data class Cached(
    /**
     * The [ProjectRootModificationTracker] value this was computed at. Anything that could change the answers — an SDK
     * reassigned, a root added — bumps that counter, so a mismatch means the entry is out of date and gets refetched
     * (while still being shown, so nothing blinks). Changes to the *set* of `PyProject`s do not come through here:
     * those arrive as a new [Structure].
     */
    val stamp: Long,
    val current: PyInterpreterDto?,
    val nodes: List<EvoNodeDto>,
    val associated: List<PyInterpreterDto>,
    /** When [nodes] was last read (epoch ms); the [EMPTY_NODES_RETRY_MS] window is measured from this moment. */
    val nodesAt: Long,
    /** "Shortcuts" rows (autoconfigure suggestions), fetched only when there is no current interpreter. */
    val shortcuts: List<EvoLeafDto>,
    /** When [shortcuts] was last read (epoch ms); the [SHORTCUTS_TTL_MS] window is measured from this moment. */
    val shortcutsAt: Long,
    /**
     * The package-manager rows that apply to [current] — the backend's answer, drawn as it comes.
     *
     * Which of that group's actions apply is decided on the backend, where the interpreter's package manager and its
     * dependency file are: the actions are backend classes, so the frontend has nothing to ask (PY-92487). Empty when
     * there is no interpreter, which is when none of them applies.
     */
    val packageManagerActions: List<EvoLeafDto> = emptyList(),
    /**
     * The interpreter that the project names while it cannot be used, such as one whose environment is gone, see
     * [PyInterpreterDto.problem]. [current] is then `null`, so the popup offers the "Shortcuts" rows: the backend gives
     * the one that installs the tool of the interpreter or makes its environment again.
     */
    val unavailable: PyInterpreterDto? = null,
  )

  /**
   * The state of the widget for one project, the project of the current editor, see [targetProject].
   *
   * A switch to another project replaces the whole object. A fetch writes only into the object that it started for.
   * So a late answer for the previous project lands in a dropped object.
   */
  private class Followed(val project: Project, parentScope: CoroutineScope) {
    /** The scope of the fetches for [project]. A switch cancels it, so the fetches of a dropped object stop. */
    val fetches: CoroutineScope = CoroutineScope(parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext.job))

    /**
     * Data for every interpreter the user has visited, by the key [Structure.dataKeyOf] gives it — so switching back
     * and forth between two files renders from memory instead of re-running the whole fetch, and two projects on one
     * interpreter share the entry. Entries are validated on read against the project-model [Cached.stamp], and evicted
     * once no project can reach them.
     */
    val cache = ConcurrentHashMap<String, Cached>()

    /** Targets a load is currently in flight for. Guards against redundant re-fetches. */
    val loading: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** The pushed project structure; `null` until the backend's first emission. */
    @Volatile
    var structure: Structure? = null

    /** The target [getWidgetState] last rendered a visible state for — the one a popup would be about. */
    @Volatile
    var shownKey: String? = null

    /**
     * Set by [expandTools] so that the next popup is built holding every tool, and cleared as soon as it is read.
     *
     * One-shot, because the choice belongs to the list the user is looking at rather than to the widget. Held as a
     * standing flag it outlived the tree it was made for: [dropPopupTree] was the only thing that cleared it, a plain
     * reopen never calls that, and so one click on "Show more…" left every later popup expanded for as long as the widget
     * lived. Now it lasts exactly one popup: [createPopup] folds the tree again on every open it is not set for, so every
     * open the user starts shows the folded list with the "Show more…" row.
     */
    var expandToolsOnce: Boolean = false

    /**
     * The popup tree built from the current [cache] data, reused when the widget is re-opened within the reuse window
     * (see [popupTreeTtlMs]) of being closed — so a mis-click close-and-reopen does not re-scan every tool. Rebuilt
     * once the window elapses (to pick up newly created environments) or immediately when [cache] changes. A rebuild
     * mints a fresh trace root (see `EvoPySdkSwitchPopupFactory.buildTree`).
     */
    @Volatile
    var popupTree: EvoTreeStaticNodeElement? = null

    /**
     * The target [popupTree] was built for. Its nodes address the backend by that key (their lazy loaders captured it),
     * so a tree is only ever reusable for the very target it was built from, never for the next one the user looks at.
     */
    @Volatile
    var popupTreeKey: String? = null

    /** True while the backend SDK-configuration lock is held — the widget then shows a spinner instead of the interpreter. */
    @Volatile
    var configuring: Boolean = false

    /** Guards against stacking concurrent node re-probes (see [refreshNodes]). */
    @Volatile
    var refreshingNodes: Boolean = false

    /** Guards against stacking concurrent associated-interpreter reads (see [refreshAssociated]). */
    @Volatile
    var refreshingAssociated: Boolean = false

    /** Guards against stacking concurrent shortcut re-reads (see [refreshShortcuts]). */
    @Volatile
    var refreshingShortcuts: Boolean = false

    /** Current project-model generation; see [Cached.stamp]. */
    fun modelStamp(): Long = ProjectRootModificationTracker.getInstance(project).modificationCount

    /**
     * Forgets the built tree when it was built from the data held under [dataKey].
     *
     * The tree is keyed by the target it shows and the data by that target's interpreter, so the two keys differ, and
     * comparing them directly left a tree standing on data that had just been replaced.
     */
    fun dropPopupTreeBuiltFrom(dataKey: String) {
      val structure = this.structure ?: return
      val treeTarget = popupTreeKey?.let { structure[it] } ?: return
      if (structure.dataKeyOf(treeTarget) == dataKey) dropPopupTree()
    }

    /** Forgets the built tree, so the next open rebuilds it against current data. */
    fun dropPopupTree() {
      popupTree = null
      popupTreeKey = null
      expandToolsOnce = false
    }

    /**
     * Drops every entry whose target no longer exists — and the built tree with it, when it was built from one. Called on
     * each new [Structure], which is the only thing that can retire a key.
     */
    fun evictUnknown() {
      val structure = this.structure ?: return
      // An entry is held under an interpreter, which is not a structure key, so ask the structure which keys it can reach.
      val reachable = structure.dataKeys
      cache.keys.removeIf { it !in reachable }
      if (popupTreeKey?.let { it !in structure.keys } == true) dropPopupTree()
    }
  }

  /** The state for the project that the widget follows. [getWidgetState] replaces it when [targetProject] changes. */
  private val followed = MutableStateFlow(Followed(project, scope))

  /**
   * The project the widget speaks for: the project of the current editor, or the project of the widget when no editor
   * is current. `null` when that project is disposed.
   *
   * The frame of a JetBrains Light workspace belongs to the host project, and the editor belongs to a member project.
   * The widget so does not use the project of the status bar when an editor is current.
   */
  private fun targetProject(): Project? {
    val target = getEditor()?.project ?: project
    return target.takeUnless { it.isDisposed }
  }

  /** Hidden, and no target is on show — so a popup cannot be opened against a stale one. */
  private fun hidden(): WidgetState {
    followed.value.shownKey = null
    return WidgetState.HIDDEN
  }

  /** When the popup was last closed (epoch ms); the [popupTreeTtlMs] reuse window is measured from this moment. */
  @Volatile
  private var popupClosedAt: Long = 0

  init {
    scope.launch {
      followed.collectLatest { followed ->
        try {
          subscribe(followed)
        }
        catch (e: Throwable) {
          // a member project can close while the widget follows it
          rethrowControlFlowException(e)
          LOG.warn("Cannot follow the Python structure of ${followed.project.name}", e)
        }
      }
    }
  }

  /** Follows the Python structure, the configuration lock and the root changes of the project of [f] until the next switch. */
  private suspend fun subscribe(f: Followed): Unit = coroutineScope {
    val target = f.project
    target.messageBus.connect(this).subscribe(ModuleRootListener.TOPIC, object : ModuleRootListener {
      override fun rootsChanged(event: ModuleRootEvent) {
        // Every entry is now behind the project-model generation, so the next getWidgetState refetches the target in
        // front of the user while still showing what it has. Nothing needs evicting here: a key can only be retired by
        // a new Structure, and that arrives on its own.
        update()
      }
    })
    launch {
      requestEvoPyProjects(target.projectId()).collect { dtos ->
        f.structure = Structure(target, dtos)
        f.evictUnknown()
        // Also retire the built tree outright: it was built against the previous structure — its popup title names the
        // workspace a target takes part in — so reusing it would show what the project looked like a moment ago.
        f.dropPopupTree()
        update()
      }
    }
    // Mirror the backend SDK-configuration lock: while held, show a spinner and disable the popup (no stale
    // interpreter/actions while a create-or-select is running).
    launch {
      requestEvoSdkConfigurationInProgress(target.projectId()).collect { inProgress ->
        f.configuring = inProgress
        if (!inProgress) {
          target.service<EvoConfiguringTracker>().nodeId = null   // stop attributing the fade to a tool
          // A configuration can retype an interpreter in place, keeping the SDK's name and every root, so neither the
          // key this data is held under nor its model stamp moves and nothing else would retire it (PY-92507). Safe to
          // drop unconditionally: nothing cached is on screen while the lock is held.
          f.cache.clear()
          f.dropPopupTree()
        }
        update()
      }
    }
  }

  /**
   * The per-tool fading icon for the "configuring" state: the logo of the tool whose environment is being set up
   * (recorded by the select/create action in [EvoConfiguringTracker]), or the Python logo when the tool is unknown
   * (e.g. autoconfigure / associated interpreters).
   */
  private fun configuringIcon(target: Project, cached: Cached?): Icon {
    val nodeId = target.service<EvoConfiguringTracker>().nodeId
    val toolIcon = nodeId?.let { id -> cached?.nodes?.firstOrNull { it.id == id }?.icon?.icon() }
    return AnimatedIcon.Fading(toolIcon ?: AllIcons.Language.Python)
  }

  override fun getWidgetState(file: VirtualFile?): WidgetState {
    val targetProject = targetProject() ?: return hidden()
    val f = followed.value
    if (f.project !== targetProject) {
      // the new object has no structure yet, and its subscription shows the widget when the structure arrives
      val next = Followed(targetProject, scope)
      if (followed.compareAndSet(f, next)) f.fetches.cancel() else next.fetches.cancel()
      return hidden()
    }
    val structure = f.structure ?: return hidden()
    val target = forFile(structure, file) ?: return hidden()
    f.shownKey = target.key
    val askedProject = structure.askedProjectOf(target)
    val dataKey = structure.dataKeyOf(target)
    val cached = f.cache[dataKey]
    // Nothing fetched yet, or out of date (an SDK changed under us) — fetch behind whatever we are showing, so the
    // widget never blinks out. Unlike before, there is no "is this Python at all" question to wait on: the target came
    // out of the structure, so it *is* a PyProject and the widget can show its loading state right away.
    if (cached == null || cached.stamp != f.modelStamp()) refresh(f, askedProject, dataKey)
    // The suggestions the popup would show go stale on their own, without anything the checks above can see. Re-read
    // them here, where the widget is told about the edits that change them, so the next open is built from a fresh list.
    else if (cached.current == null && System.currentTimeMillis() - cached.shortcutsAt > SHORTCUTS_TTL_MS) {
      refreshShortcuts(f, askedProject, dataKey)
    }
    // A probe that found no tools is not an answer, it is a probe that ran too early. Ask again rather than wait for
    // the user to open the popup twice.
    else if (cached.nodes.isEmpty() && System.currentTimeMillis() - cached.nodesAt > EMPTY_NODES_RETRY_MS) {
      refreshNodes(f, askedProject, dataKey)
    }

    if (f.configuring) {
      // Keep the widget enabled so its dynamic (self-animating) icon is painted directly — a disabled widget would
      // paint a static cached grayscale copy instead. The popup is blocked separately in createPopup while configuring.
      return WidgetState(
        PySdkFrontendBundle.message("evo.sdk.status.bar.configuring.description"),
        PySdkFrontendBundle.message("evo.sdk.status.bar.configuring.title"),
        true,
      ).apply { icon = configuringIcon(targetProject, cached) }
    }

    val interpreter = cached?.current
    if (interpreter == null && askedProject in f.loading) {
      // The interpreter is still being fetched — a neutral animated "loading" state, not the "No interpreter" warning.
      return WidgetState(
        PySdkFrontendBundle.message("evo.sdk.loading.description"),
        PySdkFrontendBundle.message("evo.sdk.status.bar.loading.title"),
        true,
      ).apply { icon = PYTHON_FADING_ICON }
    }

    val unavailable = cached?.unavailable
    if (interpreter == null && unavailable != null) {
      // The name the project gives its interpreter, crossed out, and why it cannot be used.
      return WidgetState(unavailable.description, unavailable.title, true).apply { icon = unavailable.icon.icon() }
    }

    if (interpreter == null) {
      return WidgetState(
        PySdkFrontendBundle.message("evo.sdk.undefined.description"),
        PySdkFrontendBundle.message("evo.sdk.undefined.title"),
        true,
      ).apply { icon = AllIcons.General.BalloonWarning }
    }
    // The tool's own icon, as the tool draws it, plus the interpreter's short name as text.
    return WidgetState(interpreter.description, interpreter.title, true).apply {
      icon = interpreter.icon.icon()
    }
  }

  /**
   * (Re)loads the widget data for [askedProject]. The current interpreter — all the status bar needs to render — is fetched
   * first and shown immediately, and the slower popup data loads afterwards. The previous value stays visible until the
   * new one arrives, so neither the initial load nor a refresh ever flashes "No interpreter".
   */
  private fun refresh(f: Followed, askedProject: String, dataKey: String) {
    if (!f.loading.add(askedProject)) return // already in flight
    f.fetches.launch {
      // Read the generation before fetching, so a model change *during* the fetch leaves the result marked stale
      // rather than passing for current.
      val stamp = f.modelStamp()
      val projectId = f.project.projectId()
      val prev = f.cache[dataKey]
      fun publish(entry: Cached) {
        f.cache[dataKey] = entry
        f.dropPopupTreeBuiltFrom(dataKey) // the tree was built from what we just replaced
        update()
      }
      try {
        // The tools a machine has and the interpreter a project uses are unrelated questions, so they are asked at the
        // same time rather than one after the other.
        val nodesAsync = async { evoRpcOrNull { requestEvoNodes(projectId, askedProject) }.orEmpty() }

        // Published as soon as it is known, so the widget shows the interpreter without waiting on the tool probes.
        // Waiting for all of it instead means one slow probe leaves the widget loading for as long as it takes.
        val fetched = evoRpcOrNull { requestEvoCurrentInterpreter(projectId, askedProject) }
        val interpreter = fetched?.takeIf { it.problem == null }
        val unavailable = fetched?.takeIf { it.problem != null }
        publish(Cached(stamp, interpreter, prev?.nodes.orEmpty(), prev?.associated.orEmpty(),
                       prev?.nodesAt ?: 0, prev?.shortcuts.orEmpty(), prev?.shortcutsAt ?: 0,
                       prev?.packageManagerActions.orEmpty(), unavailable))

        // The "Shortcuts" autoconfigure suggestions are only shown (and only worth computing) when there is no interpreter.
        val shortcuts = if (interpreter == null) evoRpcOrNull { requestEvoShortcuts(projectId, askedProject) }.orEmpty() else emptyList()
        // The package-manager rows act on the interpreter, so they are only worth asking for once there is one.
        val packageManagerActions =
          if (interpreter != null) evoRpcOrNull { requestEvoPackageManagerActions(projectId, askedProject) }.orEmpty() else emptyList()
        val now = System.currentTimeMillis()
        publish(Cached(stamp, interpreter, nodesAsync.await(), prev?.associated.orEmpty(), now, shortcuts, now,
                       packageManagerActions, unavailable))
        // The associated interpreters fill a submenu, so the widget and the popup never wait for them: reading one
        // costs a look at its interpreter, and a project with several system Pythons among them used to hold up the
        // whole load for as long as that took (PY-91967).
        refreshAssociated(f, askedProject, dataKey)
      }
      finally {
        f.loading.remove(askedProject)
        update()
      }
    }
  }

  /**
   * Re-reads the associated interpreters for [askedProject], keeping everything else that is shown.
   *
   * They fill a submenu of the popup, so this is deliberately fired and not awaited: nothing the status bar or the
   * popup's own rows show depends on it, and reading one asks its interpreter for a version.
   */
  private fun refreshAssociated(f: Followed, askedProject: String, dataKey: String) {
    if (f.refreshingAssociated) return
    f.refreshingAssociated = true
    f.fetches.launch {
      try {
        val associated = evoRpcOrNull { requestEvoAssociatedInterpreters(f.project.projectId(), askedProject) }.orEmpty()
        val base = f.cache[dataKey] ?: return@launch
        if (!interpreterRowsChanged(base.associated, associated)) return@launch
        f.cache[dataKey] = base.copy(associated = associated)
        f.dropPopupTreeBuiltFrom(dataKey)
        update()
      }
      finally {
        f.refreshingAssociated = false
      }
    }
  }

  /**
   * Re-probes just the available tool nodes for [askedProject] (keeping the shown interpreter and the associated list), so a
   * tool installed since the last scan appears without redoing the heavier current-interpreter and associated-SDK
   * scans of a full [refresh]. If the node set actually changed, the built tree is dropped so the next open rebuilds
   * from the fresh nodes. Skipped while a full refresh or another node re-probe is in flight.
   */
  private fun refreshNodes(f: Followed, askedProject: String, dataKey: String) {
    if (askedProject in f.loading || f.refreshingNodes) return
    f.refreshingNodes = true
    f.fetches.launch {
      try {
        val nodes = evoRpcOrNull { requestEvoNodes(f.project.projectId(), askedProject) }.orEmpty()
        val base = f.cache[dataKey] ?: return@launch
        // Compare by node ids (stable identity) — a newly available or removed tool changes this set; icon/label
        // identity is irrelevant and IconId equality is not guaranteed across fetches.
        if (base.nodes.map { it.id } == nodes.map { it.id }) return@launch
        f.cache[dataKey] = base.copy(nodes = nodes, nodesAt = System.currentTimeMillis())
        f.dropPopupTreeBuiltFrom(dataKey)
        update()
      }
      finally {
        f.refreshingNodes = false
      }
    }
  }

  /**
   * Re-reads the "Shortcuts" suggestions for [askedProject] once their [SHORTCUTS_TTL_MS] window has run out, keeping everything
   * else the entry holds. The read stamps the entry whatever it finds, so an unchanged list costs one call per window;
   * only a changed list drops the built tree and repaints, so the popup opens on what the IDE would suggest now.
   *
   * Skipped while a full [refresh] or another re-read is in flight.
   */
  private fun refreshShortcuts(f: Followed, askedProject: String, dataKey: String) {
    if (askedProject in f.loading || f.refreshingShortcuts) return
    f.refreshingShortcuts = true
    f.fetches.launch {
      try {
        val shortcuts = evoRpcOrNull { requestEvoShortcuts(f.project.projectId(), askedProject) }.orEmpty()
        val base = f.cache[dataKey] ?: return@launch
        f.cache[dataKey] = base.copy(shortcuts = shortcuts, shortcutsAt = System.currentTimeMillis())
        // Compare by what a row says and what it does: an IconId is not guaranteed to be equal across fetches, so the
        // DTOs themselves cannot answer this.
        if (base.shortcuts.map { it.title to it.action } == shortcuts.map { it.title to it.action }) return@launch
        f.dropPopupTreeBuiltFrom(dataKey)
        update()
      }
      finally {
        f.refreshingShortcuts = false
      }
    }
  }

  override fun isEnabledForFile(file: VirtualFile?): Boolean = true

  override fun createPopup(context: DataContext): ListPopup? {
    val f = followed.value
    // the widget updates with a delay, so a click right after a switch can come before the update
    if (f.project !== targetProject()) return null
    if (f.configuring) return null // no popup while a configuration is in progress
    // The popup belongs to the target the widget is currently showing. It is re-resolved against the current structure
    // rather than trusted from the last render: a change between that render and this click may have retired the key,
    // and opening it would fail every row with "Python project not found".
    val structure = f.structure ?: return null
    val target = f.shownKey?.let { structure[it] } ?: return null
    val askedProject = structure.askedProjectOf(target)
    val dataKey = structure.dataKeyOf(target)
    val cached = f.cache[dataKey] ?: return null
    // Reuse the tree only for the target it was built from, and only within the window measured from the last close,
    // so a quick reopen after a mis-click doesn't rescan; otherwise rebuild. The window restarts on each close.
    val reusable = f.popupTree?.takeIf { f.popupTreeKey == target.key && System.currentTimeMillis() - popupClosedAt < popupTreeTtlMs() }
    // Outside the reuse window, also re-probe the available tools so one installed since the last scan (e.g. via
    // Settings | Python | Tools) shows up — otherwise the node list would stay cached for the widget's whole life.
    // The re-probe is async (takes effect from the next open) and availability is backed by PyExecutableCache, so a
    // warm cache makes it near-instant; it only does real work after an install invalidated that cache.
    if (reusable == null) refreshNodes(f, askedProject, dataKey)
    PyEvoWidgetCollector.popupOpened(f.project, hasInterpreter = cached.current != null, toolCount = cached.nodes.size)
    val expandTools = f.expandToolsOnce
    f.expandToolsOnce = false
    val factory = EvoPySdkSwitchPopupFactory(f.project, target.key, target.name, structure.workspaceRootName(target),
                                             cached.current, cached.nodes, cached.associated, cached.shortcuts, scope,
                                             expandTools = { expandTools(f) }, cached.packageManagerActions,
                                             target.toolsEnabled)
    val tree = reusable ?: factory.buildTree().also { f.popupTree = it; f.popupTreeKey = target.key }
    // Written on every open, not only where it changes: the tree is reused, so a fold left over from the last popup
    // would decide this one. Every open the user starts is folded; only the reopen the "Show more…" row asks for is
    // not, and [expandToolsOnce] lasts exactly that long.
    tree.isFolded = !expandTools
    return factory.createPopup(tree, context) { popupClosedAt = System.currentTimeMillis() }
  }

  /**
   * Unfolds the tool list, and opens the popup again over the whole list.
   *
   * The tree is kept, because it already holds every tool: unfolding shows the rows it was hiding. Rebuilding instead
   * threw away whatever the tool nodes had loaded, so a submenu the user had already opened was scanned again.
   */
  private fun expandTools(f: Followed) {
    f.expandToolsOnce = true
    reopenPopup()
  }

  /**
   * Shows the popup again, for a row that changed the list it is showing — the "Show more…" row.
   *
   * A popup is laid out and placed once, so a list that gained rows has to be reopened rather than grown underneath the
   * user. Repeats what `EditorBasedStatusBarPopup.showPopup` does, because that method is private and takes the
   * `MouseEvent` of a real click: the popup's own preferred height, anchored so its bottom sits on the widget.
   *
   * Repeats what `EditorBasedStatusBarPopup.showPopup` does, because that method is private and takes the `MouseEvent`
   * of a real click: the popup's own preferred height, anchored so its bottom sits on the widget.
   */
  private fun reopenPopup() {
    val popup = createPopup(context) ?: return
    popup.show(RelativePoint(component, Point(0, -popup.content.preferredSize.height)))
    Disposer.register(this, popup)
  }

  override fun ID(): String = ID

  override fun createInstance(project: Project): StatusBarWidget = EvoPySdkStatusBarWidget(project, scope)

  /**
   * The `PyProject` the widget speaks for: the one owning [file], falling back to the project's own.
   *
   * A file that belongs to a module speaks for that module's `PyProject` and for nothing else — so in a mixed project a
   * Java file leaves the widget hidden rather than borrowing an unrelated interpreter.
   *
   * The fallback covers a file that belongs to no module — one dragged in from outside the project, a scratch — and the
   * case of no file being focused at all. Without it the widget vanished until a module's file was focused again, and
   * the interpreter could be neither seen nor switched (PY-90708). It applies whenever the project *is* a Python
   * project, i.e. whenever a `PyProject` is rooted at the project's base dir: in PyCharm that is always (a plain Python
   * module is kept at the project root even with no `pyproject.toml` declaring one), and in IDEA exactly when the
   * project root really is Python — which is what the widget used to approximate with a PyCharm-only check.
   *
   * The backend states the same rule in `EvoPyProjectModel.Snapshot.forFile`, which every backend surface reads.
   * This copy exists because the frontend holds [EvoPyProjectDto] and not `EvoPyProject`. Change the two together: a
   * surface that answers on its own rule names an interpreter another surface does not (PY-90174).
   *
   * Which module a file belongs to is asked of the module model first, so where there is one it stays the authority
   * and a file it owns by nobody still takes the fallback. A JetBrains Client has no module model at all, its
   * silence is no answer, and the question goes to the content roots the backend sent — [pyProjectForPath], which
   * states that rule and is where a unit test reaches it (PY-94235).
   */
  private fun forFile(structure: Structure, file: VirtualFile?): EvoPyProjectDto? {
    file ?: return structure.main
    findModule(structure.project, file)?.let { return structure.of(it) }
    return structure.ofPath(file.path) ?: structure.main
  }

  private fun findModule(target: Project, file: VirtualFile): Module? =
    ModuleManager.getInstance(target).modules.firstOrNull { it.moduleContentScope.contains(file) }

}

/**
 * The `PyProject` of [dtos] whose module holds the file at [path], or `null` when none does.
 *
 * The frontend's stand-in for `ProjectFileIndex.getModuleForFile` where there is no module model to ask: a file
 * belongs to the module whose content root holds it, and the backend states those roots on
 * [EvoPyProjectDto.contentRoots]. A JetBrains Client is such a frontend — the modules are the backend's — and
 * asking its empty module model sent every file to the fallback, so the widget spoke for the project root whatever
 * was open and a multi-module project showed "No interpreter" in Remote Development (PY-94235).
 *
 * The **longest** matching root wins, so a project nested in another is answered with itself and not with the one it
 * sits in — which is what the module model does too, a nested content root belonging to the module that declares it.
 *
 * Matching is on whole path segments, so `/home/me/uvtools` is not held by `/home/me/uv`. Both sides spell a path
 * system-independently (forward slashes, no trailing one), so this is plain string work — no VFS, no path parsing.
 *
 * [EvoPyProjectDto.key] is a content root of its own module, so a DTO from a backend that does not state the roots
 * yet still matches files under its base dir.
 */
@ApiStatus.Internal
fun pyProjectForPath(dtos: List<EvoPyProjectDto>, path: @NonNls String): EvoPyProjectDto? =
  dtos.asSequence()
    .flatMap { dto -> (dto.contentRoots.asSequence() + dto.key).map { it to dto } }
    .filter { (root, _) -> path == root || path.startsWith("$root/") }
    .maxByOrNull { (root, _) -> root.length }
    ?.second

/**
 * Whether [fresh] rows would draw differently from the [shown] ones, which is when the popup has to be rebuilt.
 *
 * Everything a row renders counts, except the icon: an [com.intellij.ide.ui.icons.IconId] is not guaranteed to be
 * equal across fetches, so weighing it would rebuild the popup on every read.
 *
 * [PyInterpreterDto.title] is the field this exists for. It carries the version, and a comparison by
 * [PyInterpreterDto.ref] alone missed it: an environment recreated on another Python keeps its SDK name, so the refs
 * still matched, the fresh list was dropped, and the popup went on showing a version that was gone.
 *
 * Keep [rowIdentity] in step with [PyInterpreterDto]. A field added there and not here is a change the popup will
 * not show.
 *
 * Public only to be reachable from `intellij.python.sdk.tests`, which is its own Kotlin module.
 */
@ApiStatus.Internal
fun interpreterRowsChanged(shown: List<PyInterpreterDto>, fresh: List<PyInterpreterDto>): Boolean =
  shown.map { it.rowIdentity() } != fresh.map { it.rowIdentity() }

/** Everything [PyInterpreterDto] renders, less the icon. See [interpreterRowsChanged]. */
private fun PyInterpreterDto.rowIdentity(): List<Any?> =
  listOf(action, title, description, dependencyFileUrl, activeNodeId, problem)
