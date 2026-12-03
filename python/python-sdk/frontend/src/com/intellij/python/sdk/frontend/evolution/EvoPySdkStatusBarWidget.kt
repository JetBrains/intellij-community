package com.intellij.python.sdk.frontend.evolution

import com.intellij.icons.AllIcons
import com.intellij.ide.ui.icons.icon
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.ListPopup
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.openapi.wm.impl.status.EditorBasedStatusBarPopup
import com.intellij.openapi.workspace.workspace
import com.intellij.platform.project.projectId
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
    val configuring: Boolean,
  )

  private data class ConfigurationLock(val configuring: Boolean, val revision: Int)

  /** What an answer of the current interpreter holds for: a data key, until the next end of a configuration. */
  private data class FetchKey(val dataKey: String, val revision: Int)

  private data class Request(val project: Project, val file: VirtualFile?)

  private val request = MutableStateFlow<Request?>(null)

  private val shown = MutableStateFlow<Shown?>(null)

  /** The popup open that runs now: it fetches the popup data, then holds the popup until it closes. */
  @Volatile
  private var session: Job? = null

  init {
    scope.launch {
      request.filterNotNull().distinctUntilChangedBy { it.project }.flatMapLatest { shownFlow(it.project) }.collect {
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
   * The current interpreter is asked again only for another data key or the end of a configuration (PY-92507). The
   * members of a workspace share a data key, so a switch between them asks nothing (PY-90174).
   */
  private fun shownFlow(project: Project): Flow<Shown?> {
    if (project.isDisposed) return flowOf(null)
    val projectId = project.projectId()
    val files = request.filterNotNull().filter { it.project === project }.map { it.file }
    var fetched: Pair<FetchKey, Data>? = null
    return combine(flow { emitAll(requestEvoPyProjects(projectId)) }, lockFlow(project), files) { dtos, lock, file ->
      val structure = Structure(dtos)
      forFile(structure, file)?.let { Shown(project, structure, it, null, lock.configuring) to lock.revision }
    }.transformLatest { found ->
      val (next, revision) = found ?: return@transformLatest emit(null)
      val key = FetchKey(next.structure.dataKeyOf(next.target), revision)
      val known = fetched?.takeIf { it.first == key }?.second
      if (known != null) return@transformLatest emit(next.copy(data = known))
      emit(next)
      val answer = evoRpcOrNull { requestEvoCurrentInterpreter(projectId, next.structure.askedProjectOf(next.target)) }
      val data = Data(current = answer?.takeIf { it.problem == null }, unavailable = answer?.takeIf { it.problem != null })
      fetched = key to data
      emit(next.copy(data = data))
    }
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
    val targetProject = targetProject() ?: return WidgetState.HIDDEN
    request.value = Request(targetProject, file)
    val shown = shown.value?.takeIf { it.project === targetProject } ?: return WidgetState.HIDDEN
    val target = forFile(shown.structure, file) ?: return WidgetState.HIDDEN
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
    // The tool's own icon, as the tool draws it, plus the interpreter's short name as text.
    return WidgetState(interpreter.description, interpreter.title, true).apply {
      icon = interpreter.icon.icon()
    }
  }

  override fun isEnabledForFile(file: VirtualFile?): Boolean = true

  /**
   * Starts a popup open and shows nothing at once: the popup asks the backend for its data on each open.
   *
   * The popup shows when the data comes. A "Loading…" popup shows in its place when the data takes longer than
   * [POPUP_LOADING_DELAY].
   */
  override fun createPopup(context: DataContext): ListPopup? {
    if (session?.isActive == true) return null
    val shown = shown.value?.takeUnless { it.configuring } ?: return null
    if (shown.project !== targetProject()) return null
    if (forFile(shown.structure, getSelectedFile())?.key != shown.target.key) return null
    session = scope.launch(Dispatchers.EDT) { openPopup(shown, context) }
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
    val factory = loaded ?: return@coroutineScope showUntilClosed(
      messagePopup(context, PySdkFrontendBundle.message("evo.sdk.status.bar.popup.node.failed"), State.DONE, this) { opening.cancel() })
    val tree = factory.buildTree()
    PyEvoWidgetCollector.popupOpened(shown.project, hasInterpreter = factory.currentInterpreter != null, toolCount = factory.nodes.size)
    while (true) {
      val reopen = CompletableDeferred<Unit>()
      showUntilClosed(factory.createPopup(tree, context, this) { if (expand) reopen.complete(Unit) else opening.cancel() }, reopen)
      expand = false
      tree.isFolded = false
    }
  }

  /** The popup data of [shown], asked of the backend now. `null` when the backend cannot list the tools. */
  private suspend fun popupFactory(shown: Shown, expandTools: () -> Unit): EvoPySdkSwitchPopupFactory? = coroutineScope {
    val project = shown.project
    val structure = shown.structure
    val target = shown.target
    val projectId = project.projectId()
    val askedProject = structure.askedProjectOf(target)
    val current = this@EvoPySdkStatusBarWidget.shown.mapNotNull { it?.takeIf { it.address() == shown.address() }?.data }.first().current
    val nodes = async { evoRpcOrNull { requestEvoNodes(projectId, askedProject) } }
    // the shortcuts set a first interpreter, and the package manager rows act on the current one
    val rows = evoRpcOrNull {
      if (current == null) requestEvoShortcuts(projectId, askedProject) else requestEvoPackageManagerActions(projectId, askedProject)
    }.orEmpty()
    EvoPySdkSwitchPopupFactory(project, target.key, target.name, structure.workspaceRootName(target), current,
                               nodes.await() ?: return@coroutineScope null,
                               shortcuts = if (current == null) rows else emptyList(), scope, expandTools,
                               packageManagerActions = if (current == null) emptyList() else rows, target.toolsEnabled)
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
   * The content roots that the backend sent decide which `PyProject` holds a file, see [pyProjectForPath]. The widget
   * does not ask the module model: a JetBrains Client and JetBrains Light have none (PY-94235).
   */
  private fun forFile(structure: Structure, file: VirtualFile?): EvoPyProjectDto? {
    file ?: return structure.main
    return structure.ofPath(file.path) ?: structure.main
  }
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
private class Structure(private val dtos: List<EvoPyProjectDto>) {
  private val byKey: Map<String, EvoPyProjectDto> = dtos.associateBy { it.key }

  /** The `PyProject` rooted at the project's own base dir; `null` when the project root is not a Python one. */
  val main: EvoPyProjectDto? = dtos.firstOrNull { it.isMain }

  /** The `PyProject` whose module holds [path], by the content roots the backend sent — see [pyProjectForPath]. */
  fun ofPath(path: @NonNls String): EvoPyProjectDto? = pyProjectForPath(dtos, path)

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
 * The interpreter of a target, as the status bar shows it.
 *
 * [unavailable] is the interpreter that the project names while it cannot be used, see [PyInterpreterDto.problem].
 * [current] is then `null`.
 */
private data class Data(val current: PyInterpreterDto?, val unavailable: PyInterpreterDto?)
