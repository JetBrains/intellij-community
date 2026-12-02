package com.intellij.python.sdk.frontend.evolution

import com.intellij.icons.AllIcons
import com.intellij.ide.ui.icons.icon
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.ListPopup
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.openapi.wm.impl.status.EditorBasedStatusBarPopup
import com.intellij.platform.project.projectId
import com.intellij.python.sdk.common.evolution.EvoPyProjectDto
import com.intellij.python.sdk.common.evolution.PyEvoWidgetCollector
import com.intellij.python.sdk.common.evolution.PyInterpreterDto
import com.intellij.python.sdk.common.evolution.evoRpcOrNull
import com.intellij.python.sdk.common.evolution.requestEvoNodes
import com.intellij.python.sdk.common.evolution.requestEvoPackageManagerActions
import com.intellij.python.sdk.common.evolution.requestEvoShortcuts
import com.intellij.python.sdk.frontend.PySdkFrontendBundle
import com.intellij.python.sdk.frontend.evolution.PyInterpreterWidgetModel.Data
import com.intellij.python.sdk.frontend.evolution.PyInterpreterWidgetModel.Structure
import com.intellij.python.sdk.frontend.evolution.components.EvoTreeMessageLeafElement
import com.intellij.python.sdk.frontend.evolution.components.EvoTreeSection
import com.intellij.python.sdk.frontend.evolution.components.EvoTreeStaticNodeElement
import com.intellij.python.sdk.frontend.evolution.components.State
import com.intellij.ui.AnimatedIcon
import com.intellij.ui.awt.RelativePoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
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
  private class Shown(
    val project: Project,
    val structure: Structure,
    val target: EvoPyProjectDto,
    val data: Data?,
    val configuring: Boolean,
  )

  private data class Request(val project: Project, val file: VirtualFile?)

  private val request = MutableStateFlow<Request?>(null)

  @Volatile
  private var shown: Shown? = null

  /** The popup open that runs now: it fetches the popup data, then holds the popup until it closes. */
  @Volatile
  private var session: Job? = null

  init {
    scope.launch {
      request.filterNotNull().flatMapLatest { (project, file) -> shownFlow(project, file) }.collect {
        val previous = shown
        shown = it
        if (it == null || it.configuring || it.project !== previous?.project || it.target.key != previous.target.key) {
          session?.cancel()
        }
        update()
      }
    }
  }

  private fun shownFlow(project: Project, file: VirtualFile?): Flow<Shown?> {
    if (project.isDisposed) return flowOf(null)
    val model = project.service<PyInterpreterWidgetModel>()
    return model.structure.filterNotNull().flatMapLatest { structure ->
      val target = forFile(structure, file) ?: return@flatMapLatest flowOf(null)
      combine(model.data(structure.dataKeyOf(target)), model.lock) { data, lock ->
        Shown(project, structure, target, data, lock.configuring)
      }
    }
  }

  private fun targetProject(): Project? = (getEditor()?.project ?: project).takeUnless { it.isDisposed }

  override fun getWidgetState(file: VirtualFile?): WidgetState {
    val targetProject = targetProject() ?: return WidgetState.HIDDEN
    request.value = Request(targetProject, file)
    val model = targetProject.service<PyInterpreterWidgetModel>()
    val structure = model.structure.value ?: return WidgetState.HIDDEN
    val target = forFile(structure, file) ?: return WidgetState.HIDDEN
    val dataKey = structure.dataKeyOf(target)
    val shown = shown?.takeIf { it.project === targetProject && it.structure.dataKeyOf(it.target) == dataKey }
    val configuring = shown?.configuring ?: model.lock.value.configuring
    val data = shown?.data ?: model.data(dataKey).value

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
    val shown = shown?.takeUnless { it.configuring } ?: return null
    if (shown.project !== targetProject()) return null
    val structure = shown.project.service<PyInterpreterWidgetModel>().structure.value ?: return null
    if (forFile(structure, getSelectedFile())?.key != shown.target.key) return null
    session = scope.launch(Dispatchers.EDT) { openPopup(shown, context) }
    return null
  }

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
    lateinit var tree: EvoTreeStaticNodeElement
    lateinit var factory: EvoPySdkSwitchPopupFactory
    suspend fun showTree(): Nothing = showUntilClosed { onClose -> factory.createPopup(tree, context, this, onClose) }
    fun expandTools() {
      tree.isFolded = false
      session = scope.launch(Dispatchers.EDT) { showTree() }
    }
    val loaded = try {
      popupFactory(shown, ::expandTools)
    }
    finally {
      timer.cancel()
      loading?.let {
        loading = null
        it.cancel()
      }
    }
    factory = loaded ?: showUntilClosed { onClose ->
      messagePopup(context, PySdkFrontendBundle.message("evo.sdk.status.bar.popup.node.failed"), State.DONE, this, onClose)
    }
    tree = factory.buildTree()
    PyEvoWidgetCollector.popupOpened(shown.project, hasInterpreter = factory.currentInterpreter != null, toolCount = factory.nodes.size)
    showTree()
  }

  /** The popup data of [shown], asked of the backend now. `null` when the backend cannot list the tools. */
  private suspend fun popupFactory(shown: Shown, expandTools: () -> Unit): EvoPySdkSwitchPopupFactory? = coroutineScope {
    val project = shown.project
    val structure = shown.structure
    val target = shown.target
    val projectId = project.projectId()
    val askedProject = structure.askedProjectOf(target)
    val current = project.service<PyInterpreterWidgetModel>().data(structure.dataKeyOf(target)).filterNotNull().first().current
    val nodes = async { evoRpcOrNull { requestEvoNodes(projectId, askedProject) } }
    val shortcuts = async { if (current != null) emptyList() else evoRpcOrNull { requestEvoShortcuts(projectId, askedProject) }.orEmpty() }
    val actions = async { if (current == null) emptyList() else evoRpcOrNull { requestEvoPackageManagerActions(projectId, askedProject) }.orEmpty() }
    EvoPySdkSwitchPopupFactory(project, target.key, target.name, structure.workspaceRootName(target), current,
                               nodes.await() ?: return@coroutineScope null, shortcuts.await(), scope, expandTools,
                               actions.await(), target.toolsEnabled)
  }

  /** Shows the popup of [create] until it closes. A close ends the session, and the session end closes the popup. */
  private suspend fun showUntilClosed(create: CoroutineScope.(onClose: () -> Unit) -> ListPopup): Nothing = coroutineScope {
    if (!component.isShowing) throw CancellationException()
    val job = coroutineContext.job
    val popup = create { job.cancel() }
    try {
      show(popup)
      awaitCancellation()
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
