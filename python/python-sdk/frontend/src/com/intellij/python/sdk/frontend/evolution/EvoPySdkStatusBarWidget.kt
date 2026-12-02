package com.intellij.python.sdk.frontend.evolution

import com.intellij.icons.AllIcons
import com.intellij.ide.ui.icons.icon
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.ListPopup
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.openapi.wm.impl.status.EditorBasedStatusBarPopup
import com.intellij.python.sdk.common.evolution.EvoPyProjectDto
import com.intellij.python.sdk.common.evolution.PyEvoRegistry
import com.intellij.python.sdk.common.evolution.PyEvoWidgetCollector
import com.intellij.python.sdk.common.evolution.PyInterpreterDto
import com.intellij.python.sdk.frontend.PySdkFrontendBundle
import com.intellij.python.sdk.frontend.evolution.PyInterpreterWidgetModel.Data
import com.intellij.python.sdk.frontend.evolution.PyInterpreterWidgetModel.Structure
import com.intellij.python.sdk.frontend.evolution.components.EvoTreeStaticNodeElement
import com.intellij.ui.AnimatedIcon
import com.intellij.ui.awt.RelativePoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.NonNls
import java.awt.Point
import javax.swing.Icon

private const val ID: String = "EvoPySdkStatusBarWidget"

/** How long (ms) after the popup is closed a re-open still reuses the built tree instead of rebuilding (rescanning). */
private fun popupTreeTtlMs(): Long = PyEvoRegistry.popupTreeCacheSeconds.toLong() * 1000

/** Fading Python logo for the neutral "loading" state (no specific tool yet); configuring uses the tool's own logo. */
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

  /**
   * The popup tree built from [popupTreeSource], reused when the widget is re-opened within the reuse window
   * (see [popupTreeTtlMs]) of being closed — so a mis-click close-and-reopen does not re-scan every tool. Rebuilt
   * once the window elapses (to pick up newly created environments) or immediately when the data it was built from
   * changes. A rebuild mints a fresh trace root (see `EvoPySdkSwitchPopupFactory.buildTree`).
   */
  @Volatile
  private var popupTree: EvoTreeStaticNodeElement? = null

  @Volatile
  private var popupTreeSource: Shown? = null

  /**
   * Set by [expandTools] so that the next popup is built holding every tool, and cleared as soon as it is read.
   *
   * One-shot, because the choice belongs to the list the user is looking at rather than to the widget: [createPopup]
   * folds the tree again on every open it is not set for, so every open the user starts shows the folded list with the
   * "Show more…" row.
   */
  private var expandToolsOnce: Boolean = false

  /** When the popup was last closed (epoch ms); the [popupTreeTtlMs] reuse window is measured from this moment. */
  @Volatile
  private var popupClosedAt: Long = 0

  init {
    scope.launch {
      request.filterNotNull().flatMapLatest { (project, file) -> shownFlow(project, file) }.collect {
        shown = it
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

  /**
   * The per-tool fading icon for the "configuring" state: the logo of the tool whose environment is being set up
   * (recorded by the select/create action in [EvoConfiguringTracker]), or the Python logo when the tool is unknown
   * (e.g. autoconfigure / associated interpreters).
   */
  private fun configuringIcon(project: Project, data: Data?): Icon {
    val nodeId = project.service<EvoConfiguringTracker>().nodeId
    val toolIcon = nodeId?.let { id -> data?.nodes?.firstOrNull { it.id == id }?.icon?.icon() }
    return AnimatedIcon.Fading(toolIcon ?: AllIcons.Language.Python)
  }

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
      ).apply { icon = configuringIcon(targetProject, data) }
    }

    if (data == null || data.current == null && data.loading) {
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

  override fun createPopup(context: DataContext): ListPopup? {
    val shown = shown ?: return null
    val targetProject = targetProject() ?: return null
    val current = targetProject.service<PyInterpreterWidgetModel>().structure.value ?: return null
    if (shown.project !== targetProject || forFile(current, getSelectedFile())?.key != shown.target.key) return null
    if (shown.configuring) return null // no popup while a configuration is in progress
    val data = shown.data ?: return null
    val structure = shown.structure
    val target = shown.target
    // Reuse the tree only for the data it was built from, and only within the window measured from the last close,
    // so a quick reopen after a mis-click doesn't rescan; otherwise rebuild. The window restarts on each close.
    val source = popupTreeSource
    val reusable = popupTree?.takeIf {
      source != null && source.project === shown.project && source.target.key == target.key &&
      source.structure === structure && source.data === data &&
      System.currentTimeMillis() - popupClosedAt < popupTreeTtlMs()
    }
    // Outside the reuse window, also re-probe the available tools so one installed since the last scan (e.g. via
    // Settings | Python | Tools) shows up — otherwise the node list would stay cached for the widget's whole life.
    // The re-probe is async (takes effect from the next open) and availability is backed by PyExecutableCache, so a
    // warm cache makes it near-instant; it only does real work after an install invalidated that cache.
    if (reusable == null) shown.project.service<PyInterpreterWidgetModel>().reprobeNodes(structure.dataKeyOf(target))
    PyEvoWidgetCollector.popupOpened(shown.project, hasInterpreter = data.current != null, toolCount = data.nodes.size)
    val expandTools = expandToolsOnce
    expandToolsOnce = false
    val factory = EvoPySdkSwitchPopupFactory(shown.project, target.key, target.name, structure.workspaceRootName(target),
                                             data.current, data.nodes, data.associated, data.shortcuts, scope,
                                             expandTools = ::expandTools, data.packageManagerActions,
                                             target.toolsEnabled)
    val tree = reusable ?: factory.buildTree().also { popupTree = it; popupTreeSource = shown }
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
  private fun expandTools() {
    expandToolsOnce = true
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
