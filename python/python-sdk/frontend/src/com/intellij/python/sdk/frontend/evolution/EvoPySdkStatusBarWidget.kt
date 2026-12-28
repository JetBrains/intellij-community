package com.intellij.python.sdk.frontend.evolution

import com.intellij.icons.AllIcons
import com.intellij.ide.ui.icons.icon
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.application.EDT
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.intellij.openapi.application.readAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.ListPopup
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.openapi.wm.impl.status.EditorBasedStatusBarPopup
import com.intellij.openapi.workspace.workspace
import com.intellij.platform.project.projectId
import com.intellij.python.sdk.common.evolution.requestEvoAssociatedInterpreters
import com.intellij.python.sdk.common.evolution.EvoPyStructureDto
import com.intellij.python.sdk.common.evolution.EvoNodeDto
import com.intellij.python.sdk.common.evolution.EvoLeafDto
import com.intellij.platform.project.ProjectId
import com.intellij.python.sdk.common.evolution.EvoPyProjectDto
import com.intellij.python.sdk.common.evolution.PyEvoWidgetCollector
import com.intellij.python.sdk.common.evolution.PyInterpreterDto
import com.intellij.python.sdk.common.evolution.evoRpcOrNull
import com.intellij.python.sdk.common.evolution.requestEvoCurrentInterpreter
import com.intellij.python.sdk.common.evolution.requestEvoNodes
import com.intellij.python.sdk.common.evolution.requestEvoPackageManagerActions
import com.intellij.python.sdk.common.evolution.requestEvoPyProjects
import com.intellij.python.sdk.common.evolution.requestEvoSdkConfigurationInProgress
import com.intellij.python.sdk.common.evolution.requestEvoShortcuts
import com.intellij.python.sdk.common.evolution.requestEvoToolWarning
import com.intellij.python.sdk.frontend.PySdkFrontendBundle
import com.intellij.python.sdk.frontend.evolution.components.EvoTreeMessageLeafElement
import com.intellij.python.sdk.frontend.evolution.components.EvoTreeSection
import com.intellij.python.sdk.frontend.evolution.components.EvoTreeStaticNodeElement
import com.intellij.python.sdk.frontend.evolution.components.State
import com.intellij.ui.AnimatedIcon
import com.intellij.ui.awt.RelativePoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.NonNls
import java.awt.Point
import javax.swing.Icon
import kotlin.time.Duration.Companion.milliseconds

private const val ID: String = "EvoPySdkStatusBarWidget"

/** How long a click waits for the popup data before it shows a "Loading…" popup. */
private val POPUP_LOADING_DELAY = 200.milliseconds

/** Fading Python logo for the "loading" and the "configuring" states. */
private val PYTHON_FADING_ICON: Icon = AnimatedIcon.Fading(AllIcons.Language.Python)

internal class PySdkStatusBarWidgetFactory : StatusBarWidgetFactory {
  override fun getId(): String = ID

  override fun getDisplayName(): String = PySdkFrontendBundle.message("evo.sdk.status.bar.widget.factory.display.name")

  override fun createWidget(project: Project, scope: CoroutineScope): StatusBarWidget = EvoPySdkStatusBarWidget(project, scope)
}

@OptIn(ExperimentalCoroutinesApi::class)
private class EvoPySdkStatusBarWidget(project: Project, scope: CoroutineScope) : EditorBasedStatusBarPopup(
  project = project,
  isWriteableFileRequired = false,
  scope = scope,
) {
  private data class Shown(
    val project: Project,
    val structure: Structure,
    val target: EvoPyProjectDto,
    val data: Data?,
    /** The data of the popup, or `null` until the backend answers for [data]. */
    val popup: PopupData?,
    val configuring: Boolean,
  )

  private data class ConfigurationLock(val configuring: Boolean, val revision: Int)

  /**
   * What the answers of the backend hold for: a data key, until the next end of a configuration or the next generation
   * of the structure.
   */
  private data class FetchKey(val dataKey: String, val revision: Int, val generation: Long)

  /**
   * The answers of the backend for one [key]. [popupOpens] is the value of [opens] that [popup] was asked at, and
   * [warningOpens] the one that [Data.toolWarning] was asked at.
   */
  private data class Fetched(val key: FetchKey, val data: Data, val popup: PopupData?, val popupOpens: Int, val warningOpens: Int)

  private data class Found(val shown: Shown, val revision: Int, val opens: Int)

  /** What the status bar asks the widget to show. [project] is `null` when no live project is current. */
  private data class Request(val project: Project?, val file: VirtualFile?)

  private val request = MutableStateFlow<Request?>(null)

  private val shown = MutableStateFlow<Shown?>(null)

  /** The number of popup opens that ended. Each end asks the popup data again, so a tool installed since shows next time. */
  private val opens = MutableStateFlow(0)

  /** The popup open that runs now: it fetches the popup data, then holds the popup until it closes. */
  @Volatile
  private var session: Job? = null

  init {
    scope.launch {
      request.filterNotNull().distinctUntilChangedBy { it.project }.flatMapLatest { it.project?.let(::shownFlow) ?: flowOf(null) }.collect {
        val previous = shown.value
        shown.value = it
        if (it == null || it.configuring || it.address() != previous?.address()) session?.cancel()
        update()
      }
    }
  }

  /**
   * What the widget shows for [project], as the open file changes.
   *
   * The widget asks the backend in the background, so a click finds the popup data ready. It asks first the current
   * interpreter, then the popup data, then the warning about its tool, then the associated interpreters. It asks again for
   * another data key, after the end of a configuration (PY-92507), and for each generation of the structure. The members
   * of a workspace share a data key, so a switch between them asks nothing (PY-90174). While the widget asks again for the
   * same data key, it shows the previous answer.
   */
  private fun shownFlow(project: Project): Flow<Shown?> {
    if (project.isDisposed) return flowOf(null)
    val projectId = project.projectId()
    val files = request.filterNotNull().filter { it.project === project }.map { it.file }
    var fetched: Fetched? = null
    val structures = flow { emitAll(requestEvoPyProjects(projectId)) }.map { Structure(it) }
    return combine(structures, lockFlow(project), files, opens) { structure, lock, file, opens ->
      readAction { if (project.isDisposed) null else forFile(project, structure, file) }?.let { Found(Shown(project, structure, it, null, null, lock.configuring), lock.revision, opens) }
    }.distinctUntilChanged().transformLatest { found ->
      found ?: return@transformLatest emit(null)
      val next = found.shown
      val askedProject = next.structure.askedProjectOf(next.target)
      val key = FetchKey(next.structure.dataKeyOf(next.target), found.revision, next.structure.generation)
      var answers = fetched?.takeIf { it.key == key }
      if (answers == null) {
        val previous = fetched?.takeIf { it.key.dataKey == key.dataKey }?.data
        emit(next.copy(data = previous))
        val answer = evoRpcOrNull { requestEvoCurrentInterpreter(projectId, askedProject) }
        val current = answer?.takeIf { it.problem == null }
        // The previous warning stays until the next answer, so it does not blink.
        val data = Data(current, unavailable = answer?.takeIf { it.problem != null }, toolWarning = previous?.toolWarning?.takeIf { current != null })
        answers = Fetched(key, data, popup = null, popupOpens = -1, warningOpens = -1)
        fetched = answers
      }
      emit(next.copy(data = answers.data, popup = answers.popup))
      if (answers.popupOpens != found.opens) {
        answers = answers.copy(popup = popupData(projectId, askedProject, answers.data.current), popupOpens = found.opens)
        fetched = answers
        emit(next.copy(data = answers.data, popup = answers.popup))
      }
      if (answers.data.current != null && answers.warningOpens != found.opens) {
        val warning = evoRpcOrNull { requestEvoToolWarning(projectId, askedProject) }
        answers = answers.copy(data = answers.data.copy(toolWarning = warning), warningOpens = found.opens)
        fetched = answers
        emit(next.copy(data = answers.data, popup = answers.popup))
      }
      val popup = answers.popup ?: return@transformLatest
      if (popup.associated?.first == next.target.key) return@transformLatest
      // Asked last, because the popup can open without it: until the answer comes, the popup loads the list when the user
      // opens its row. The members of a workspace share the other answers, but each member has its own associated
      // interpreters.
      val associated = evoRpcOrNull { requestEvoAssociatedInterpreters(projectId, next.target.key) } ?: return@transformLatest
      answers = answers.copy(popup = popup.copy(associated = next.target.key to associated))
      fetched = answers
      emit(next.copy(data = answers.data, popup = answers.popup))
    }.onStart {
      // The state of the previous project goes at once, so its popup open ends before the first answer for this project.
      emit(null)
    }
  }

  /** The tools and the rows of the popup for [askedProject]. The shortcuts set a first interpreter, and the package manager rows act on [current]. */
  private suspend fun popupData(projectId: ProjectId, askedProject: String, current: PyInterpreterDto?): PopupData = coroutineScope {
    val nodes = async { evoRpcOrNull { requestEvoNodes(projectId, askedProject) } }
    val rows = evoRpcOrNull {
      if (current == null) requestEvoShortcuts(projectId, askedProject) else requestEvoPackageManagerActions(projectId, askedProject)
    }.orEmpty()
    PopupData(nodes.await(), rows, associated = null)
  }

  /** The SDK-configuration lock of the backend for [project]. [ConfigurationLock.revision] counts the ends of a configuration. */
  private fun lockFlow(project: Project): Flow<ConfigurationLock> = flow {
    emit(ConfigurationLock(false, 0))
    var lock = ConfigurationLock(false, 0)
    requestEvoSdkConfigurationInProgress(project.projectId()).collect { inProgress ->
      lock = ConfigurationLock(inProgress, if (lock.configuring && !inProgress) lock.revision + 1 else lock.revision)
      emit(lock)
    }
  }

  /** What an open asks the backend about. A change of it ends the open. */
  private fun Shown.address(): List<Any> = listOf(project, target.key, structure.dataKeyOf(target), structure.askedProjectOf(target))

  private fun targetProject(): Project? = (getEditor()?.project ?: project.workspace.projects.singleOrNull())?.takeUnless { it.isDisposed }

  override fun getWidgetState(file: VirtualFile?): WidgetState {
    val targetProject = targetProject()
    // Also without a project: a closed member project must not keep its flow.
    request.value = Request(targetProject, file)
    targetProject ?: return WidgetState.HIDDEN
    val shown = shown.value?.takeIf { it.project === targetProject } ?: return WidgetState.HIDDEN
    val target = forFile(shown.project, shown.structure, file) ?: return WidgetState.HIDDEN
    val configuring = shown.configuring
    val data = shown.data?.takeIf { shown.structure.dataKeyOf(target) == shown.structure.dataKeyOf(shown.target) }

    if (configuring) {
      // Keep the widget enabled so its dynamic (self-animating) icon is painted directly — a disabled widget would
      // paint a static cached grayscale copy instead. The popup is blocked separately in createPopup while configuring.
      return WidgetState(
        PySdkFrontendBundle.message("evo.sdk.status.bar.configuring.description"),
        PySdkFrontendBundle.message("evo.sdk.status.bar.configuring.title"),
        true,
      ).apply { icon = PYTHON_FADING_ICON }
    }

    if (data == null) {
      // The interpreter is still being fetched — a neutral animated "loading" state, not the "No interpreter" warning.
      return WidgetState(
        PySdkFrontendBundle.message("evo.sdk.loading.description"),
        PySdkFrontendBundle.message("evo.sdk.status.bar.loading.title"),
        true,
      ).apply { icon = PYTHON_FADING_ICON }
    }

    val interpreter = data.current
    val unavailable = data.unavailable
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
    data.toolWarning?.let { warning ->
      return WidgetState(warning.description, interpreter.title, true).apply { icon = warning.icon.icon() }
    }
    // The tool's own icon, as the tool draws it, plus the interpreter's short name as text.
    return WidgetState(interpreter.description, interpreter.title, true).apply {
      icon = interpreter.icon.icon()
    }
  }

  override fun isEnabledForFile(file: VirtualFile?): Boolean = true

  /**
   * Starts a popup open and returns no popup: the open shows its popup itself.
   *
   * The widget asks the popup data in the background, so the popup usually shows at once. When the data has not come
   * yet, the popup shows when it comes, and a "Loading…" popup shows in its place after [POPUP_LOADING_DELAY].
   */
  override fun createPopup(context: DataContext): ListPopup? {
    if (session?.isActive == true) return null
    val shown = shown.value?.takeUnless { it.configuring } ?: return null
    if (shown.project !== targetProject()) return null
    if (forFile(shown.project, shown.structure, getSelectedFile())?.key != shown.target.key) return null
    session = scope.launch(Dispatchers.EDT) {
      try {
        openPopup(shown, context)
      }
      finally {
        opens.value++
      }
    }
    return null
  }

  /**
   * One open of the popup. The submenus load in this open, so a "Show more…" reopen keeps them, and a user close
   * cancels them.
   */
  private suspend fun openPopup(shown: Shown, context: DataContext): Unit = coroutineScope {
    val opening = coroutineContext.job
    var loading: ListPopup? = null
    val timer = launch {
      delay(POPUP_LOADING_DELAY)
      if (!component.isShowing) return@launch
      loading = messagePopup(context, PySdkFrontendBundle.message("evo.sdk.status.bar.popup.node.loading"), State.LOADING, this) {
        if (loading != null) opening.cancel()
      }.also { show(it) }
    }
    var expand = false
    val loaded = try {
      popupFactory(shown) { expand = true }
    }
    finally {
      timer.cancel()
      loading?.let {
        loading = null
        it.cancel()
      }
    }
    val factory = loaded
    val tree = factory.buildTree()
    PyEvoWidgetCollector.popupOpened(shown.project, hasInterpreter = factory.currentInterpreter != null, toolCount = factory.nodes.orEmpty().size)
    while (true) {
      val reopen = CompletableDeferred<Unit>()
      showUntilClosed(factory.createPopup(tree, context, this) { if (expand) reopen.complete(Unit) else opening.cancel() }, reopen)
      expand = false
      tree.isFolded = false
    }
  }

  /**
   * The popup of [shown], from the popup data that the widget asked in the background. It waits for the data when the
   * data has not come yet.
   *
   * When the backend could not list the tools, the popup shows without them. The end of the open asks them again.
   */
  private suspend fun popupFactory(shown: Shown, expandTools: () -> Unit): EvoPySdkSwitchPopupFactory {
    val ready = this.shown.mapNotNull { it?.takeIf { it.address() == shown.address() && it.data != null && it.popup != null } }.first()
    val structure = ready.structure
    val target = ready.target
    val current = ready.data!!.current
    val popup = ready.popup!!
    return EvoPySdkSwitchPopupFactory(ready.project, target.key, target.name, structure.workspaceRootName(target), current, popup.nodes,
                                      shortcuts = if (current == null) popup.rows else emptyList(), scope, expandTools,
                                      packageManagerActions = if (current == null) emptyList() else popup.rows, target.toolsEnabled,
                                      associated = popup.associated?.takeIf { it.first == target.key }?.second,
                                      toolWarning = ready.data.toolWarning)
  }

  /** Shows [popup] until [closed] completes. A cancel of the open closes the popup. */
  private suspend fun showUntilClosed(popup: ListPopup, closed: CompletableDeferred<Unit> = CompletableDeferred()) {
    try {
      if (!component.isShowing) throw CancellationException()
      show(popup)
      closed.await()
    }
    finally {
      popup.cancel()
    }
  }

  private fun messagePopup(context: DataContext, message: @Nls String, state: State, loadScope: CoroutineScope, onClose: () -> Unit): ListPopup {
    val row = EvoTreeMessageLeafElement(message, state)
    val node = EvoTreeStaticNodeElement("", AllIcons.Language.Python, listOf(EvoTreeSection(elements = listOf(row))))
    return EvoSdkManagerTreePopup(null, node, context, onClose, loadScope)
  }

  /** Shows [popup] over the widget, as `EditorBasedStatusBarPopup.showPopup` does for a click. */
  private fun show(popup: ListPopup) {
    popup.show(RelativePoint(component, Point(0, -popup.content.preferredSize.height)))
    Disposer.register(this, popup)
  }

  override fun ID(): String = ID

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
   * Where there is a module model, it is the authority: a file in no module, also a file in an excluded root, takes
   * the fallback, as in `Snapshot.forFile`. A JetBrains Client and JetBrains Focus have no module model,
   * their silence is no answer, and the question goes to the content roots the backend sent — [pyProjectForPath], which
   * states that rule and is where a unit test reaches it (PY-94235).
   */
  @RequiresReadLock
  private fun forFile(project: Project, structure: Structure, file: VirtualFile?): EvoPyProjectDto? {
    file ?: return structure.main
    val modules = ModuleManager.getInstance(project).modules
    if (modules.isEmpty()) return structure.ofPath(file.path) ?: structure.main
    val module = modules.firstOrNull { it.moduleContentScope.contains(file) } ?: return structure.main
    return structure.of(module)
  }

  override fun createInstance(project: Project): StatusBarWidget = EvoPySdkStatusBarWidget(project, scope)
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
 * The project's Python structure, as the backend pushes it: every `PyProject` that exists, which one is the project's
 * own, and how they group into tool workspaces.
 */
private class Structure(private val dto: EvoPyStructureDto) {
  private val byKey: Map<String, EvoPyProjectDto> = dto.projects.associateBy { it.key }

  /** The generation of the backend structure, see [EvoPyStructureDto.generation]. */
  val generation: Long get() = dto.generation

  /** The `PyProject` rooted at the project's own base dir; `null` when the project root is not a Python one. */
  val main: EvoPyProjectDto? = dto.projects.firstOrNull { it.isMain }

  /** The `PyProject` whose roots hold [path], by the content roots the backend sent, see [pyProjectForPath]. */
  fun ofPath(path: @NonNls String): EvoPyProjectDto? = pyProjectForPath(dto.projects, path)

  /**
   * The `PyProject` that resides on [module], by its content roots: the key of a `PyProject` is a content root of its
   * module. `null` for a module without a `PyProject`, such as a Java module.
   */
  fun of(module: Module): EvoPyProjectDto? = ModuleRootManager.getInstance(module).contentRoots.firstNotNullOfOrNull { byKey[it.path] }

  /** Display name of the workspace [target] takes part in, or `null` when it is standalone. */
  fun workspaceRootName(target: EvoPyProjectDto): String? = target.workspaceRootKey?.let { byKey[it] }?.name

  /**
   * The project the widget asks about on [target]'s behalf: the root of the workspace it takes part in, or itself
   * when it is standalone. A workspace has one interpreter, so one member can answer for all.
   */
  fun askedProjectOf(target: EvoPyProjectDto): String = target.workspaceRootKey?.takeIf { it in byKey } ?: target.key

  /**
   * The key the interpreter of [target] is asked under: its interpreter, or the asked project when it has none.
   *
   * A ref such as `native:uv:.venv` is relative to the asked project, so the key holds both. The members of a workspace
   * share the key, so a switch between them asks nothing again (PY-90174).
   */
  fun dataKeyOf(target: EvoPyProjectDto): String {
    val askedProject = askedProjectOf(target)
    return target.interpreterRef?.let { "interpreter:$askedProject:$it" } ?: askedProject
  }
}

/**
 * The data of the popup for a target.
 *
 * [nodes] is `null` when the backend could not list the tools. [rows] are the shortcuts without a current interpreter,
 * and the package manager rows with one. [associated] holds the associated interpreters with the key of the `PyProject`
 * that they belong to. It is `null` until the backend answers.
 */
private data class PopupData(
  val nodes: List<EvoNodeDto>?,
  val rows: List<EvoLeafDto>,
  val associated: Pair<String, List<PyInterpreterDto>>?,
)

/**
 * The interpreter of a target, as the status bar shows it.
 *
 * [unavailable] is the interpreter that the project names while it cannot be used, see [PyInterpreterDto.problem].
 * [current] is then `null`. [toolWarning] is the row that repairs the tool of [current], see `PyEvoSdkApi.getToolWarning`.
 */
private data class Data(val current: PyInterpreterDto?, val unavailable: PyInterpreterDto?, val toolWarning: EvoLeafDto?)
