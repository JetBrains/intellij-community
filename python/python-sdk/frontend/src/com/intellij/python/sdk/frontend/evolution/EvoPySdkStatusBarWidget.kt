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

  /** The answers of the backend for one [key]. [popupOpens] is the value of [opens] that [popup] was asked at. */
  private data class Fetched(val key: FetchKey, val data: Data, val popup: PopupData?, val popupOpens: Int)

  private data class Found(val shown: Shown, val revision: Int, val opens: Int)

  private data class Request(val project: Project, val file: VirtualFile?)

  private val request = MutableStateFlow<Request?>(null)

  private val shown = MutableStateFlow<Shown?>(null)

  /** The number of popup opens that ended. Each end asks the popup data again, so a tool installed since shows next time. */
  private val opens = MutableStateFlow(0)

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
   * The widget asks the backend in the background, so a click finds the popup data ready. It asks first the current
   * interpreter, then the popup data, then the associated interpreters. It asks again for another data key, after the end
   * of a configuration (PY-92507), and for each generation of the structure. The members of a workspace share a data
   * key, so a switch between them asks nothing (PY-90174). While the widget asks again for the same data key, it shows
   * the previous answer.
   */
  private fun shownFlow(project: Project): Flow<Shown?> {
    if (project.isDisposed) return flowOf(null)
    val projectId = project.projectId()
    val files = request.filterNotNull().filter { it.project === project }.map { it.file }
    var fetched: Fetched? = null
    val structures = flow { emitAll(requestEvoPyProjects(projectId)) }.map { Structure(it) }
    return combine(structures, lockFlow(project), files, opens) { structure, lock, file, opens ->
      structure.forFile(file)?.let { Found(Shown(project, structure, it, null, null, lock.configuring), lock.revision, opens) }
    }.distinctUntilChanged().transformLatest { found ->
      found ?: return@transformLatest emit(null)
      val next = found.shown
      val askedProject = next.structure.askedProjectOf(next.target)
      val key = FetchKey(next.structure.dataKeyOf(next.target), found.revision, next.structure.generation)
      var answers = fetched?.takeIf { it.key == key }
      if (answers == null) {
        emit(next.copy(data = fetched?.takeIf { it.key.dataKey == key.dataKey }?.data))
        val answer = evoRpcOrNull { requestEvoCurrentInterpreter(projectId, askedProject) }
        val data = Data(current = answer?.takeIf { it.problem == null }, unavailable = answer?.takeIf { it.problem != null })
        answers = Fetched(key, data, popup = null, popupOpens = -1)
        fetched = answers
      }
      emit(next.copy(data = answers.data, popup = answers.popup))
      if (answers.popupOpens != found.opens) {
        answers = answers.copy(popup = popupData(projectId, askedProject, answers.data.current), popupOpens = found.opens)
        fetched = answers
        emit(next.copy(data = answers.data, popup = answers.popup))
      }
      val popup = answers.popup ?: return@transformLatest
      if (popup.associated?.first == next.target.key) return@transformLatest
      // Asked last: reading an interpreter asks it for a version, and a project with several system Pythons answers slowly
      // (PY-91967). Until the answer comes, the popup loads the list when the user opens its row. The members of a
      // workspace share the other answers, but each member has its own associated interpreters.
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
    val targetProject = targetProject() ?: return WidgetState.HIDDEN
    request.value = Request(targetProject, file)
    val shown = shown.value?.takeIf { it.project === targetProject } ?: return WidgetState.HIDDEN
    val target = shown.structure.forFile(file) ?: return WidgetState.HIDDEN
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
   * Starts a popup open and returns no popup: the open shows its popup itself.
   *
   * The widget asks the popup data in the background, so the popup usually shows at once. When the data has not come
   * yet, the popup shows when it comes, and a "Loading…" popup shows in its place after [POPUP_LOADING_DELAY].
   */
  override fun createPopup(context: DataContext): ListPopup? {
    if (session?.isActive == true) return null
    val shown = shown.value?.takeUnless { it.configuring } ?: return null
    if (shown.project !== targetProject()) return null
    if (shown.structure.forFile(getSelectedFile())?.key != shown.target.key) return null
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
                                      associated = popup.associated?.takeIf { it.first == target.key }?.second)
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
}

/**
 * The `PyProject` that the widget speaks for when the file at [path] is open, or `null` when the widget stays hidden.
 *
 * - A file in the module of a `PyProject` gets that `PyProject`.
 * - A file in a module without a `PyProject` gets `null`. In a mixed project, a Java file leaves the widget hidden and
 *   does not borrow an unrelated interpreter.
 * - A file in no module, and no file at all ([path] is `null`), get the main `PyProject`. A scratch or a file from
 *   outside the project still shows the interpreter, and it can be switched (PY-90708). In IDEA, the main `PyProject`
 *   exists only when the project root is Python. A file in an excluded root is in no module too.
 *
 * The backend states the same rule in `EvoPyProjectModel.Snapshot.forFile`, which every backend surface reads. Change
 * the two together: a surface that answers on its own rule names an interpreter another surface does not (PY-90174).
 *
 * The frontend has no module model in a JetBrains Client and in JetBrains Light (PY-94235). So the content roots that
 * the backend sent decide which module holds a file: [EvoPyProjectDto.contentRoots] for a `PyProject`, and
 * [EvoPyStructureDto.otherModuleRoots] for a module without one, and [EvoPyStructureDto.excludedRoots] for no module.
 * The **longest** root that holds the file wins, as in the module model, where a nested content root belongs to the
 * module that declares it.
 *
 * Matching is on whole path segments, so `/home/me/uvtools` is not held by `/home/me/uv`. Both sides spell a path
 * system-independently (forward slashes, no trailing one), so this is plain string work: no VFS, no path parsing.
 *
 * [EvoPyProjectDto.key] is a content root of its own module, so a DTO from a backend that does not state the roots
 * yet still matches files under its base dir.
 */
@ApiStatus.Internal
fun pyProjectForFile(structure: EvoPyStructureDto, path: @NonNls String?): EvoPyProjectDto? {
  val main = structure.projects.firstOrNull { it.isMain }
  path ?: return main
  val excluded = structure.excludedRoots.asSequence().map { it to RootOwner.NoModule }
  val pyRoots = structure.projects.asSequence().flatMap { dto -> (dto.contentRoots.asSequence() + dto.key).map { it to RootOwner.Python(dto) } }
  val otherRoots = structure.otherModuleRoots.asSequence().map { it to RootOwner.OtherModule }
  val (_, owner) = (excluded + pyRoots + otherRoots)
                     .filter { (root, _) -> path == root || path.startsWith("$root/") }
                     .maxByOrNull { (root, _) -> root.length }
                   ?: return main
  return when (owner) {
    is RootOwner.Python -> owner.dto
    RootOwner.OtherModule -> null
    RootOwner.NoModule -> main
  }
}

/** What a root that the backend sent stands for, see [pyProjectForFile]. */
private sealed interface RootOwner {
  data class Python(val dto: EvoPyProjectDto) : RootOwner
  data object OtherModule : RootOwner
  data object NoModule : RootOwner
}

/**
 * The project's Python structure, as the backend pushes it: every `PyProject` that exists, which one is the project's
 * own, and how they group into tool workspaces.
 */
private class Structure(private val dto: EvoPyStructureDto) {
  private val byKey: Map<String, EvoPyProjectDto> = dto.projects.associateBy { it.key }

  /** The generation of the backend structure, see [EvoPyStructureDto.generation]. */
  val generation: Long get() = dto.generation

  /** The `PyProject` the widget speaks for when [file] is open, see [pyProjectForFile]. */
  fun forFile(file: VirtualFile?): EvoPyProjectDto? = pyProjectForFile(dto, file?.path)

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
 * [current] is then `null`.
 */
private data class Data(val current: PyInterpreterDto?, val unavailable: PyInterpreterDto?)
