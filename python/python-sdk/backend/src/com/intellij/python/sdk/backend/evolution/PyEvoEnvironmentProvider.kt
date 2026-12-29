@file:Suppress("UnstableApiUsage")

package com.intellij.python.sdk.backend.evolution

import com.jetbrains.python.sdk.asModuleOrProject
import com.jetbrains.python.getOrNull
import com.intellij.python.sdk.backend.resolveHomeEnvRef
import com.intellij.python.sdk.common.evolution.sendShowInterpreterPopup
import com.intellij.python.sdk.common.PyEnvRef
import com.intellij.python.sdk.backend.resolvePythonHome
import com.intellij.python.sdk.backend.PythonInterpreterRegistry
import com.intellij.python.sdk.backend.pathEnvRef
import com.intellij.python.sdk.common.PyInterpreterRef
import com.jetbrains.python.sdk.add.v2.PathHolder
import com.jetbrains.python.sdk.add.v2.FileSystem
import com.intellij.python.pytools.resolveExecutable
import com.intellij.python.pytools.backend.PyTool
import com.intellij.python.pytools.common.FusId
import com.jetbrains.python.sdk.ModuleOrProject
import com.intellij.icons.AllIcons
import com.intellij.ide.ui.icons.rpcId
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.io.FileUtil
import com.intellij.python.sdk.backend.PySdkBundle
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.PythonInterpreterKey
import com.intellij.python.sdk.common.EvoRowAction
import com.intellij.python.sdk.common.evolution.EvoAddNewDto
import com.intellij.python.sdk.common.evolution.EvoAddNewOptionDto
import com.intellij.python.sdk.common.evolution.EvoBasePythonDto
import com.intellij.python.sdk.common.evolution.EvoLeafDto
import com.intellij.python.sdk.common.evolution.EvoLeafKind
import com.intellij.python.sdk.common.evolution.EvoLoadResultDto
import com.intellij.python.sdk.common.evolution.EvoNodeDto
import com.intellij.python.sdk.common.evolution.EvoNodeKind
import com.intellij.python.sdk.common.evolution.EvoRecreateDto
import com.intellij.python.sdk.common.evolution.EvoSectionDto
import com.intellij.python.sdk.common.evolution.PyEvoRegistry
import com.intellij.python.sdk.common.shortenPath
import com.jetbrains.python.errorProcessing.ErrorSink
import com.jetbrains.python.errorProcessing.ExecError
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.sdk.add.v2.FileSystemWithEel
import com.jetbrains.python.venvReader.Directory
import com.jetbrains.python.venvReader.PRUNED_SCAN_DIRS
import com.jetbrains.python.venvReader.VirtualEnvReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.NonNls
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.Icon
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.pathString

private val LOG: Logger = fileLogger()

/**
 * The projects that share one environment, and where that environment lives.
 *
 * A tool workspace (uv, poetry) declares one environment at its [root], and no member owns one. So every directory a
 * tool works in is the root's ([baseDir]), every tool is driven from the root's [module], and an interpreter picked
 * for any one member is written to all of [members].
 *
 * A standalone project is a workspace of one and is its own root. That is why a project always belongs to one, and why
 * nothing downstream has to ask whether a workspace exists before it can act.
 *
 * The owner of its projects. A member states nothing about the workspace it belongs to, so a caller that needs both is
 * handed both, as [EvoToolContext] does. `EvoPyProjectModel` holds the workspaces of a project model generation.
 */
@ApiStatus.Internal
class EvoWorkspace(
  /** The project every directory and every tool is resolved against. */
  val root: EvoPyProject,
  /** Every project of the workspace, the [root] included. A selected interpreter is written to all of them. */
  val members: List<EvoPyProject>,
) {
  /** The project every tool is driven from. */
  val pyProject: PyProject get() = root.pyProject

  /** The directory every tool runs in. */
  val baseDir: Directory get() = root.pyProject.baseDir

  /** The project every member of this workspace belongs to. */
  val project: Project get() = root.pyProject.project

  /** The owner of an interpreter that a tool creates here: the [root], so every member shares it. */
  val moduleOrProject: ModuleOrProject get() = root.pyProject.asModuleOrProject

  /** The wire identity of the [root]. See [keyOf]. */
  val rootKey: String get() = root.key
}

/**
 * The [PyProject] the widget acts on: one Python module, its own directory and the interpreter it uses.
 *
 * [pyProject] and [interpreter] describe the project the user is looking at, which is what the status bar
 * reflects. It states nothing about the workspace it belongs to, because the workspace owns its members and not the
 * other way round — see [EvoWorkspace] for what a tool acts on.
 */
@ApiStatus.Internal
class EvoPyProject(
  /** The project this entry describes. */
  val pyProject: PyProject,
  /** The interpreter this project uses, see [interpreter]. */
  interpreter: PythonInterpreter?,
  /**
   * The key that the interpreter library entry of this project names, or `null` when it has none, or the legacy flow
   * names the interpreter by its SDK. With a `null` [interpreter] the project names an interpreter that is unavailable:
   * its environment is gone.
   */
  val entryKey: PythonInterpreterKey? = null,
  /**
   * The Python projects that this project depends on directly, as the snapshot states them: the dependencies that its
   * `pyproject.toml` declares, or else the project links that the user set. A dependency that is not a Python project is
   * not in the list.
   */
  val dependencies: List<PyProject> = emptyList(),
) {
  /**
   * This project's wire identity. See [keyOf].
   *
   * A field, so the key travels with the project it addresses. A caller that holds one never has to derive the other.
   */
  val key: String = keyOf(pyProject)

  /**
   * The interpreter this project uses, as [pyProject] uses it, as it stood when the snapshot was computed.
   *
   * Every module of a workspace holds its own reference to the interpreter, so the module of this project alone
   * answers it.
   *
   * A value rather than a question the caller asks: reading it used to wait for the project model on every call, and
   * that wait is what a snapshot exists to pay one time. A generation that holds one interpreter never states another,
   * and a caller that cannot suspend reads it like any other field. Without the wait a configured interpreter reads as
   * `null` while the SDK table is still loading, and a surface then states that a project with an interpreter has none
   * (PY-91871); the snapshot waits instead, once.
   *
   * A [PythonInterpreter] and not an `Sdk`, so a caller asks the interpreter what it is.
   */
  val interpreter: PythonInterpreter? = interpreter
}

/**
 * A `PyProject`'s wire identity: its base dir, system-independent.
 *
 * System-independent because the frontend matches it against a content root's
 * [com.intellij.openapi.vfs.VirtualFile.getPath], which is already in that form. So the comparison is plain string
 * equality on both sides, with no path parsing and no VFS lookup.
 */
private fun keyOf(pyProject: PyProject): String = FileUtil.toSystemIndependentName(pyProject.baseDir.toString())

/** Opens the popup that switches the interpreter of this project, at the client that asked for it. */
@ApiStatus.Internal
fun PyProject.showInterpreterPopup() {
  sendShowInterpreterPopup(project, keyOf(this))
}

/** [EvoToolContext.cached] key under which the core-supplied system-Python list is memoized. */
private const val SYSTEM_PYTHONS_KEY: String = "core.systemPythons"

/**
 * What a provider needs to act on the module the widget is showing: the [workspace] a tool acts on, the [pyProject] the
 * user is looking at, the [fileSystem] of the machine it lives on, and the [errorSink] a failed tool command must be
 * reported to.
 *
 * Bundled into one parameter because every tool-owned operation needs all four, and because it gives the core a single
 * place to decide what a provider is handed — a provider must not reach for the project or the Eel machine itself.
 *
 * Both the workspace and the project, because a provider needs both and neither states the other: a directory a tool
 * runs in is the workspace's, while the module a tool is configured against is the project's.
 *
 * Report a tool failure through [errorSink] rather than swallowing it: the default sink opens the platform's
 * process-execution-error dialog with the command, its exit code and its output, which is the only way the user finds
 * out why an environment was not created.
 */
@ApiStatus.Internal
class EvoToolContext(
  val workspace: EvoWorkspace,
  val pyProject: EvoPyProject,
  val fileSystem: FileSystemWithEel,
  val errorSink: ErrorSink,
  private val systemPythons: suspend (String?) -> List<EvoAddNewOptionDto>,
) {
  /**
   * The system Pythons that can back a new environment here, newest first, one per minor version — filtered to what the
   * project's `requires-python` allows and to what can actually host a venv.
   *
   * Supplied by the core rather than computed here: the services that enumerate interpreters and parse
   * `pyproject.toml` both sit *above* this module, so naming them here would be a cycle. It is core knowledge anyway —
   * which Pythons a machine has is not a fact about any one tool — which is why pip, poetry and hatch can all build
   * their version pickers from the same list instead of each deciding what counts.
   *
   * Pass [envSpecifiers] when the *environment* constrains the Python it needs, such as a hatch environment with a
   * `python` option. It is a version specifier — `==3.11`, `>=3.8`, `>=3.9,<3.13` — and the list then holds the
   * versions it admits. It also replaces the two general filters rather than joining them, because the environment
   * accepts nothing outside it and they have nothing left to decide: an environment that asks for 2.7 shows 2.7,
   * whatever the project's `requires-python` says.
   *
   * Memoized per context via [cached], since enumerating interpreters can spawn processes. Each specifier gets its own
   * entry, so a node with several constrained environments still probes once per distinct specifier.
   */
  suspend fun systemPythonOptions(envSpecifiers: String? = null): List<EvoAddNewOptionDto> =
    cached("$SYSTEM_PYTHONS_KEY:${envSpecifiers.orEmpty()}") { systemPythons(envSpecifiers) }

  private val memo = mutableMapOf<String, Any?>()
  private val memoLock = Mutex()

  /**
   * Runs [compute] once per context and returns the same value for every later call with the same [key].
   *
   * A context is built per operation, so this is the scope of "once for this request". It exists because the core may
   * call a provider several times for one operation — [PyEvoEnvironmentProvider.addNewEnvSpec] is asked per section,
   * and a tool can own several — while the expensive part (probing the tool for its Python versions, which spawns a
   * process) depends on the project and not on the section. Without this, a node with three folders would probe three
   * times.
   */
  @Suppress("UNCHECKED_CAST")
  suspend fun <T> cached(key: String, compute: suspend () -> T): T = memoLock.withLock {
    if (key in memo) memo[key] as T else compute().also { memo[key] = it }
  }
}

/**
 * Backend extension point for the "Evo" interpreter widget. Each provider (contributed by a *tool* module —
 * pip/uv/poetry/conda/hatch/…) owns one expandable node and the *layout* of that tool's environments.
 *
 * The central discovery finds every virtualenv under the project's base dirs and hands the list to every
 * provider via [loadSections]; each provider selects the subset it owns (uv: all; pip: non-uv; poetry: its
 * own) and may add tool-specific rows (conda/hatch enumerate their own envs; poetry adds per-version rows).
 *
 * `python-sdk` stays tool-agnostic: it aggregates providers, runs discovery, serializes DTOs, and performs the
 * interpreter switch. Providers never build SDKs or hand-roll display strings/icons.
 *
 * Each provider is the manager of its environments: it names each one by a [PyInterpreterRef] whose manager is
 * [tool], and it builds an interpreter from that ref again. The core routes a ref to the provider of its
 * manager, so no environment is ever selected by a path the core interprets.
 */
@ApiStatus.Internal
interface PyEvoEnvironmentProvider {
  /**
   * The tool that manages the environments of this node. It is the manager of every [PyInterpreterRef] this node
   * gives out. Its `fusId` is the id of the node, see [nodeId], and usage statistics report it.
   *
   * A property rather than a constructor parameter so the lookup stays lazy: providers are instantiated when the
   * extension list is first read, which is not a good time to reach for a service.
   */
  val tool: PyTool

  /** Collapsed node label — the display string, unrelated to [nodeId]. */
  val label: @Nls String

  /** Collapsed node icon (this provider's own tool icon). */
  val icon: Icon

  /**
   * The `pyvenv.cfg` key this tool writes into every environment it creates, or null when it leaves no mark there.
   *
   * It is what lets a row say which tool an environment came from, whichever node the row is shown on — see
   * [withCreators]. Declare one only for a key that *this* tool alone writes. A key several tools share names none of
   * them: `virtualenv`, which poetry, hatch and the `virtualenv` package all write, would attribute one tool's
   * environment to another, and a wrong attribution is worse than none because it disables the row on the real owner's
   * node.
   */
  val pyvenvMarker: String? get() = null

  /**
   * The ref of the existing environment of [pythonBinary] in [pyProject] when a file of the project names it as an
   * environment of this tool, or `null`. The ref is the one this tool builds the environment from, so a tool that names
   * its environments, such as Hatch, gives the name. It runs no tool: what a tool lists comes from the caller of
   * [managedEnvironmentOf], see [ListedEnvironments].
   *
   * The core reads [pyvenvMarker] before it asks, and a marker always wins, so a tool with a marker needs no override.
   */
  suspend fun managedEnvRefOf(pyProject: PyProject, pythonBinary: Path, fileSystem: FileSystemWithEel): PyEnvRef? = null

  /**
   * One line saying what picking a row in this node's submenu does — see [EvoNodeDto.stepDescription].
   *
   * Declared by the tool because only the tool knows what its list means. `null` leaves the frontend's general wording.
   */
  val stepDescription: @Nls String? get() = null

  fun getNode(): EvoNodeDto =
    EvoNodeDto(id = nodeId, label = label, icon = icon.rpcId(), kind = EvoNodeKind.TOOL, fusId = tool.fusId.value,
               stepDescription = stepDescription)

  /**
   * Whether this provider's tool is available on the project's Eel machine. Unavailable providers are dropped
   * from the node list, so an uninstalled tool never shows up.
   *
   * The default is "the executable of [tool] resolves on this machine". Resolution goes through [resolveExecutable],
   * that is the custom-path store of the tool plus `PyExecutableCache`. So a tool installed outside `PATH`, such as conda
   * under `~/miniconda3/bin`, is found, and a tool installed a moment ago is seen at once.
   */
  suspend fun isAvailable(context: EvoToolContext): Boolean = executableOrNull(context.fileSystem) != null

  /**
   * The executable of [tool] on [fileSystem], or `null` when it is not installed there.
   *
   * Kept as a [PathHolder.Eel] rather than unwrapped to a [Path], since that is what the setup functions of the tools
   * take. [loadSections] is called only for a node that [isAvailable] admitted, but the detection cache can expire
   * between the two calls, so a provider that needs the executable still has to handle its absence.
   */
  suspend fun executableOrNull(fileSystem: FileSystem<PathHolder.Eel>): PathHolder.Eel? = tool.resolveExecutable(fileSystem)

  /**
   * The env ref of the environment of [pyProject] whose Python binary is [pythonBinary]. [pythonHome] is the root of a
   * virtual environment whose standard binary is [pythonBinary], when the caller knows it. The default names a virtual
   * environment by its root, relative to the base directory of [pyProject] when it can, and any other binary by its
   * path, see [pathEnvRef].
   */
  fun envRefOf(pyProject: PyProject, pythonBinary: Path, pythonHome: Path? = null): PyEnvRef =
    pathEnvRef(PathHolder.Eel(pythonBinary), pyProject.baseDir, pythonHome)

  /**
   * The Python binary of the existing environment of this node at [envRef] in [pyProject], on the machine of
   * [fileSystem], or a failure when there is none. The default reads the env ref as a path, see
   * [FileSystem.resolveEnvRef].
   */
  suspend fun <P : PathHolder> pythonBinaryOf(pyProject: PyProject, envRef: PyEnvRef, fileSystem: FileSystem<P>): PyResult<P> =
    fileSystem.resolveEnvRef(pyProject.baseDir, envRef)?.let { PyResult.success(it) } ?: envNotFound(envRef)

  /**
   * The directory of the environment of this node at [envRef] in [pyProject] on the Eel machine of [fileSystem], or
   * `null` when this node cannot tell. The core uses it only to decide whether the environment is the project's own to
   * rebuild, see [ownedEnvDirIn].
   */
  suspend fun envDirectory(pyProject: PyProject, envRef: PyEnvRef, fileSystem: FileSystemWithEel): Path? =
    resolveHomeEnvRef(pyProject.baseDir, envRef) ?: pythonBinaryOf(pyProject, envRef, fileSystem).getOrNull()?.path?.resolvePythonHome()

  /**
   * The ref of the environment of this node at [envRef]. The widget works on the Eel machine of the project, so
   * the ref is native.
   */
  fun interpreterRefOf(envRef: PyEnvRef): PyInterpreterRef = PyInterpreterRef.native(tool.fusId, envRef)

  /**
   * Lazily compute this node's sections (layout owned by the provider) when it is expanded. [discovered] is the
   * centrally-found list of virtualenvs under the project's base dirs; providers filter it to the subset they own.
   */
  suspend fun loadSections(
    context: EvoToolContext,
    discovered: List<DiscoveredVenv>,
  ): EvoLoadResultDto

  /**
   * The interpreter of the *existing* environment that [ref] names, for the project of [context]. It is not
   * registered yet: the caller sets it on the project, see [PythonInterpreterRegistry.build]. A tool
   * that also creates a missing environment, such as hatch, overrides it.
   */
  suspend fun createInterpreter(context: EvoToolContext, ref: PyInterpreterRef): PyResult<PythonInterpreter> =
    PythonInterpreterRegistry.getInstance(context.workspace.project).build(context.workspace.pyProject, ref)

  /**
   * Builds the SDK for an environment that does not exist yet, creating it first via the tool's own "create" logic —
   * a poetry per-version row, a hatch declared env, or an "add new" version pick.
   *
   * The provider owns [EvoRowAction.CreateEnv]'s payload: its `token`, `folder` and `name` mean whatever this tool
   * put in the leaf it built, and nothing outside this method interprets them. A failure travels back as the result —
   * the core reports it once, so an [ExecError] from a tool command still reaches the process-execution-error dialog.
   */
  suspend fun createSdkForNewEnv(context: EvoToolContext, ref: EvoRowAction.CreateEnv): PyResult<PythonInterpreter> = notSupported()

  /**
   * The in-widget "add new environment" flow for one of this node's [section]s: the proposed name, where it goes,
   * whether the user may edit it, and the Python versions offered.
   *
   * `null` keeps the frontend's plain "add new" row. What the fields mean is the provider's business — conda names an
   * env, uv and pip name a folder inside the section's directory, poetry's in-project env is always `.venv` and so is
   * not editable.
   */
  suspend fun addNewEnvSpec(context: EvoToolContext, section: EvoSectionDto): EvoAddNewDto? = null

  /**
   * Last look at this node's own [result] before it is serialized, for a decoration only the tool can compute — hatch
   * turning each declared-but-not-created env into a Python-version picker.
   *
   * Applies to this provider's sections only; returning [result] unchanged is the default.
   */
  suspend fun decorate(context: EvoToolContext, result: EvoLoadResultDto): EvoLoadResultDto = result

  /**
   * How this tool would rebuild the environment [leaf] stands for, or `null` when it cannot rebuild that one.
   *
   * Capability and options are one answer because they are one decision: a tool that can rebuild a row knows what it
   * could rebuild it on, and a tool that cannot has nothing to offer. Asked per row rather than per node, because the
   * answer differs row by row — a hatch environment's own Python specifier constrains its bases and no other's.
   *
   * Called for a row the core already admitted: an environment that exists ([EvoRowAction.Select]), that this
   * node can act on ([EvoLeafDto.unavailable] unset), and that lives inside the project. Those are facts about the row
   * and the project rather than about the tool, so the core decides them once — see [ownedEnvDirIn].
   */
  suspend fun recreateSpecFor(context: EvoToolContext, leaf: EvoLeafDto): EvoRecreateDto? = null

  /**
   * Destroys the environment that [ref] names, builds a fresh one in the same place on
   * [EvoRecreateSpec.baseToken], and returns its SDK — the counterpart of [createSdkForNewEnv].
   *
   * There is no rollback and none is expected: destroy, create, and report a failure as the result. A provider that
   * could not destroy the environment must return that failure rather than build over the wreckage.
   */
  suspend fun recreateEnv(context: EvoToolContext, ref: PyInterpreterRef, spec: EvoRecreateSpec): PyResult<PythonInterpreter> = notSupported()

  companion object {
    @ApiStatus.Internal
    val EP_NAME: ExtensionPointName<PyEvoEnvironmentProvider> = ExtensionPointName.create("Pythonid.evoEnvironmentProvider")

    /** The icon of the tool [manager], see [PyInterpreterRef.manager], or `null` when no provider has the tool. */
    @ApiStatus.Internal
    fun iconOf(manager: FusId): Icon? = EP_NAME.extensionList.firstOrNull { it.tool.fusId == manager }?.icon
  }
}

/**
 * The id that the frontend addresses this node by. It is the `fusId` of [PyEvoEnvironmentProvider.tool]. A node that is
 * not a tool's takes an id from [com.intellij.python.sdk.common.evolution.EvoNodeIds].
 */
@get:ApiStatus.Internal
val PyEvoEnvironmentProvider.nodeId: @NonNls String get() = tool.fusId.value

/**
 * The tool that made an environment: enough to name it in a message, draw its row, and tell it from the node the row is
 * shown on. Taken from a provider, so a tool is drawn and named the same way wherever it appears.
 */
@ApiStatus.Internal
data class EvoVenvCreator(val tool: PyTool, val label: @Nls String, val icon: Icon)

/**
 * A virtualenv found by the central discovery, together with its parsed `pyvenv.cfg` [config] (tool markers +
 * version). No python is executed during discovery; the display [version] comes from `pyvenv.cfg`.
 */
@ApiStatus.Internal
data class DiscoveredVenv(
  val pythonBinary: Path,
  val config: Map<String, String>,
  val version: @NlsSafe String?,
  /** The tool [config] names as this environment's maker, or null when nothing there names one — see [withCreators]. */
  val creator: EvoVenvCreator? = null,
) {
  /** The environment root directory (`…/<venv>/bin/python` → `<venv>`). */
  val venvRoot: Path? get() = pythonBinary.parent?.parent
}

/**
 * The node id whose tool manages [interpreter], or null when no node has that tool. The flavor of its SDK names the
 * manager, see [PyInterpreterRef.manager].
 */
@ApiStatus.Internal
fun List<PyEvoEnvironmentProvider>.nodeIdFor(interpreter: PythonInterpreter): String? {
  val manager = interpreter.ref.manager
  return firstOrNull { it.tool.fusId == manager }?.nodeId
}

/**
 * Names the tool behind each environment, by reading its `pyvenv.cfg` against what every provider says it writes
 * ([PyEvoEnvironmentProvider.pyvenvMarker]).
 *
 * Done once for the whole list, by the core, rather than per node: which tool made an environment is a fact about the
 * environment, and every node showing it must read it the same way. An environment naming no known tool keeps a null
 * creator and is shown as the node's own, which is what an ordinary `python -m venv` environment is on any of them.
 */
@ApiStatus.Internal
fun List<DiscoveredVenv>.withCreators(providers: List<PyEvoEnvironmentProvider>): List<DiscoveredVenv> {
  val byMarker = providers.mapNotNull { provider ->
    provider.pyvenvMarker?.let { it to EvoVenvCreator(provider.tool, provider.label, provider.icon) }
  }
  if (byMarker.isEmpty()) return this
  return map { venv -> venv.copy(creator = byMarker.firstOrNull { (marker, _) -> marker in venv.config }?.second) }
}

/** The keys of the `pyvenv.cfg` of the environment of [pythonBinary], or an empty map when it has none. */
@ApiStatus.Internal
suspend fun pyvenvConfigOf(pythonBinary: Path): Map<String, String> =
  withContext(Dispatchers.IO) { parsePyvenvCfg(pythonBinary.resolvePythonHome().resolve("pyvenv.cfg")) }

/** An existing environment and the tool that manages it, see [managedEnvironmentOf]. */
@ApiStatus.Internal
data class ManagedEnvironment(val tool: PyTool, val envRef: PyEnvRef)

/**
 * The environments that the tools list for a project, each by its Python home. A listed environment has the ref that its
 * tool builds it from, or `null` when the provider of the tool names it from its binary, see
 * [PyEvoEnvironmentProvider.envRefOf]. The caller has asked the tools, so [managedEnvironmentOf] runs none.
 */
@ApiStatus.Internal
class ListedEnvironments(byTool: Map<FusId, Map<Path, PyEnvRef?>>) {
  private val byTool: Map<FusId, Map<Path, PyEnvRef?>> =
    byTool.mapValues { (_, envs) -> envs.mapKeys { (home, _) -> home.normalize() } }

  internal fun lists(tool: PyTool, pythonHome: Path): Boolean = byTool[tool.fusId]?.containsKey(pythonHome) == true

  internal fun envRefOf(tool: PyTool, pythonHome: Path): PyEnvRef? = byTool[tool.fusId]?.get(pythonHome)
}

/**
 * The tool that manages the existing environment of [pythonBinary] in [pyProject], with the ref it builds the environment
 * from, or `null` for a plain environment of pip. The tool whose [PyEvoEnvironmentProvider.pyvenvMarker] the `pyvenv.cfg`
 * of the environment holds always wins. Otherwise it is the first tool, in the order of the extension point, that claims
 * the environment by a file of the project, see [PyEvoEnvironmentProvider.managedEnvRefOf], or that lists it in [listed].
 * That order also sorts the nodes of the interpreter widget, so a `poetry.lock` wins over a `Pipfile` for the same `.venv`,
 * as poetry precedes pipenv. [listed] is asked once, and only when no marker decides.
 */
@ApiStatus.Internal
suspend fun managedEnvironmentOf(
  pyProject: PyProject,
  pythonBinary: Path,
  fileSystem: FileSystemWithEel,
  listed: suspend () -> ListedEnvironments,
): ManagedEnvironment? {
  val providers = PyEvoEnvironmentProvider.EP_NAME.extensionList
  val config = pyvenvConfigOf(pythonBinary)
  providers.firstOrNull { provider -> provider.pyvenvMarker?.let { it in config } == true }?.let { marked ->
    return ManagedEnvironment(marked.tool, marked.envRefOf(pyProject, pythonBinary))
  }
  val pythonHome = pythonBinary.resolvePythonHome().normalize()
  var listings: ListedEnvironments? = null
  for (provider in providers) {
    provider.managedEnvRefOf(pyProject, pythonBinary, fileSystem)?.let { return ManagedEnvironment(provider.tool, it) }
    val listed = listings ?: listed().also { listings = it }
    if (listed.lists(provider.tool, pythonHome)) {
      return ManagedEnvironment(provider.tool, listed.envRefOf(provider.tool, pythonHome) ?: provider.envRefOf(pyProject, pythonBinary))
    }
  }
  return null
}

/**
 * Discovers virtualenvs under [baseDirs], descending into nested subfolders (up to [maxDepth] levels) so envs kept in
 * a project subdirectory are found too — not just those directly under a base dir. Directories in [excludedRoots]
 * (content roots of other modules) are skipped, a directory that is itself a venv is never descended into, and
 * [PRUNED_SCAN_DIRS] are pruned. The walk is breadth-first so shallower envs (the common case: a project-root `.venv`)
 * are always found first, and it is capped at [maxDirs] directories. No python is executed; the display version is
 * read from `pyvenv.cfg`.
 *
 * [maxDepth] and [maxDirs] default to the registry-backed [PyEvoRegistry.scanMaxDepth]/[PyEvoRegistry.scanMaxDirs];
 * they are parameters so tests can drive the walk without a loaded registry.
 */
@ApiStatus.Internal
suspend fun discoverVenvs(
  baseDirs: List<Path>,
  excludedRoots: Set<Path>,
  maxDepth: Int = PyEvoRegistry.scanMaxDepth,
  maxDirs: Int = PyEvoRegistry.scanMaxDirs,
): List<DiscoveredVenv> = withContext(Dispatchers.IO) {
  val reader = VirtualEnvReader()
  val found = mutableListOf<DiscoveredVenv>()

  fun childDirs(dir: Path): List<Path> {
    val entries = try {
      dir.listDirectoryEntries()
    }
    catch (_: IOException) {
      return emptyList()
    }
    return entries.filter { it.fileName?.toString() !in PRUNED_SCAN_DIRS && it.isDirectory() }
  }

  // The base dir itself is never treated as a venv (matching the previous behavior); scanning starts at its children.
  var frontier = baseDirs.flatMap { childDirs(it) }
  var budget = maxDirs
  var depth = 1
  while (frontier.isNotEmpty() && depth <= maxDepth && budget > 0) {
    val next = mutableListOf<Path>()
    for (dir in frontier) {
      if (budget-- <= 0) break
      if (dir in excludedRoots) continue
      val binary = reader.findPythonInPythonRoot(dir)
      if (binary != null) {
        val config = parsePyvenvCfg(dir.resolve("pyvenv.cfg"))
        found += DiscoveredVenv(binary, config, config.pyvenvVersion())
        continue // a venv is a leaf: never descend into its internals
      }
      if (depth < maxDepth) next += childDirs(dir)
    }
    frontier = next
    depth++
  }
  found
}

/** The default for a tool-owned operation a provider does not implement: a failure naming the node, never a null. */
@ApiStatus.Internal
fun <T> notSupported(): PyResult<T> = PyResult.localizedError(PySdkBundle.message("evolution.error.select.failed"))

/** No environment is at [envRef]. */
@ApiStatus.Internal
fun <T> envNotFound(envRef: PyEnvRef): PyResult<T> =
  PyResult.localizedError(PySdkBundle.message("evolution.error.env.not.found", envRef.value))

/** The tool backing this node is not installed on the target machine — its executable did not resolve. */
@ApiStatus.Internal
fun <T> PyEvoEnvironmentProvider.toolMissing(): PyResult<T> =
  PyResult.localizedError(PySdkBundle.message("evolution.error.tool.not.found", label))

/** [tool] is not installed on the machine — its executable did not resolve. For code that has no node. */
@ApiStatus.Internal
fun <T> toolMissing(tool: PyTool): PyResult<T> =
  PyResult.localizedError(PySdkBundle.message("evolution.error.tool.not.found", tool.packageName.name))

/**
 * The names of every entry directly inside [dir], for validating a new environment's name against what is already there.
 *
 * Catches only [IOException], which is what [listDirectoryEntries] declares: an unreadable directory means "nothing
 * known to be taken", which is the safe answer since creating the environment will fail on its own if the name is in
 * fact occupied. Anything else is not an expected outcome and propagates.
 */
@ApiStatus.Internal
suspend fun listEntryNames(dir: Path): List<@NlsSafe String> = withContext(Dispatchers.IO) {
  try {
    dir.listDirectoryEntries().map { it.fileName.toString() }
  }
  catch (e: IOException) {
    LOG.info("Cannot list $dir for env-name validation", e)
    emptyList()
  }
}

/** What a rebuild is asked for: the base to build on, in the tool's own token, and whether to fill it afterwards. */
@ApiStatus.Internal
class EvoRecreateSpec(val baseToken: @NonNls String, val syncPackages: Boolean)

/**
 * [envDir] when that environment is the project's own to destroy; `null` otherwise — the gate deciding which rows may
 * be rebuilt.
 *
 * Only an environment under [baseDir] is the project's own to take: a system interpreter, a pyenv install, a named
 * conda env, a poetry cache env and a pipenv env are all shared with whatever else uses them. The provider that owns
 * the row says where the environment is, see [PyEvoEnvironmentProvider.envDirectory].
 *
 * [baseDir] is the workspace root's, not one module's, because the members of a uv or poetry workspace share the
 * environment kept there.
 *
 * The comparison is lexical over normalized paths, so an environment reached through a symlink reads as not owned. That
 * is the safe direction: it withholds a destructive affordance rather than offering it where it should not be.
 */
@ApiStatus.Internal
fun ownedEnvDirIn(envDir: Path?, baseDir: Directory): Path? {
  val dir = envDir ?: return null
  val normalized = dir.normalize()
  val root = baseDir.normalize()
  return dir.takeIf { normalized != root && normalized.startsWith(root) }
}

/** The ref of a row of this node that stands for an environment that exists, or `null` for any other row. */
@ApiStatus.Internal
fun PyEvoEnvironmentProvider.interpreterRefOf(ref: EvoRowAction?): PyInterpreterRef? =
  (ref as? EvoRowAction.Select)?.ref?.takeIf { it.manager == tool.fusId }

/** [ownedEnvDirIn] for the environment a row of this node stands for. */
@ApiStatus.Internal
suspend fun PyEvoEnvironmentProvider.ownedEnvDirOf(context: EvoToolContext, ref: EvoRowAction?): Path? {
  val ref = interpreterRefOf(ref) ?: return null
  val pyProject = context.workspace.pyProject
  return ownedEnvDirIn(envDirectory(pyProject, ref.envRef, context.fileSystem), pyProject.baseDir)
}

/**
 * "That environment already exists", so a create never silently overwrites or recreates one.
 *
 * The widget's name field already rejects a taken name, so reaching this means the directory appeared between the popup
 * being built and the row being clicked.
 */
@ApiStatus.Internal
fun <T> envExistsError(name: @NlsSafe String): PyResult<T> =
  PyResult.localizedError(PySdkBundle.message("evolution.error.env.exists", name))

/**
 * Where a folder-based tool (uv, pip) should create the environment a [ref] asks for: the (possibly user-edited)
 * [EvoRowAction.CreateEnv.name] inside its [EvoRowAction.CreateEnv.folder] containing directory.
 *
 * The fallbacks keep older refs working — a `folder` that is itself the full path, or neither field set, in which case
 * the first free `.venv{X}` under the base dir is used, matching what the add-new row proposes.
 */
@ApiStatus.Internal
fun EvoToolContext.resolveNewVenvDir(ref: EvoRowAction.CreateEnv): Path {
  // Locals, so `isNullOrBlank`'s contract can narrow them — it does not narrow a property receiver.
  val folder = ref.folder
  val name = ref.name
  return when {
    !folder.isNullOrBlank() && !name.isNullOrBlank() -> Path.of(folder).resolve(name)
    !folder.isNullOrBlank() -> workspace.baseDir.resolve(folder)
    else -> firstFreeVenvDir(workspace.baseDir)
  }
}

/** Upper bound for the `.venv{X}` suffix search when auto-naming a new env folder; far beyond any realistic project. */
private const val MAX_VENV_NAME_INDEX = 1000

/**
 * First free environment folder under [baseDir]: `.venv`, then `.venv1`, `.venv2`, … — the naming the widget's
 * in-place "add new environment" uses. Falls back to `.venv{MAX+1}` only if every candidate up to the cap exists
 * (pathological); env creation then surfaces any real conflict.
 */
@ApiStatus.Internal
fun firstFreeVenvDir(baseDir: Path): Path {
  val base = VirtualEnvReader.DEFAULT_VIRTUALENV_DIRNAME
  for (i in 0..MAX_VENV_NAME_INDEX) {
    val candidate = baseDir.resolve(if (i == 0) base else "$base$i")
    if (!candidate.exists()) return candidate
  }
  return baseDir.resolve("$base${MAX_VENV_NAME_INDEX + 1}")
}

/** The fixed `.venv` folder under [baseDir] — for tools (poetry) whose in-project env is always `.venv`, not `.venv{X}`. */
@ApiStatus.Internal
fun defaultVenvDir(baseDir: Path): Path = baseDir.resolve(VirtualEnvReader.DEFAULT_VIRTUALENV_DIRNAME)

private fun parsePyvenvCfg(path: Path): Map<String, String> {
  if (!path.exists()) return emptyMap()
  return try {
    buildMap {
      for (line in Files.readAllLines(path)) {
        val eq = line.indexOf('=')
        if (eq >= 0) put(line.substring(0, eq).trim(), line.substring(eq + 1).trim())
      }
    }
  }
  catch (_: IOException) {
    emptyMap()
  }
}

private fun Map<String, String>.pyvenvVersion(): String? =
  this["version"]?.takeIf { it.isNotBlank() }
  ?: this["version_info"]?.substringBefore(".final")?.takeIf { it.isNotBlank() }

/** Shortens the user home to `~` for display, matching how SDK names are rendered. */
@ApiStatus.Internal
fun Path.toDisplayPath(): @NlsSafe String = FileUtil.getLocationRelativeToUserHome(pathString, false)

/**
 * Max length (chars) of a section-header path before its middle is elided. Same budget as an SDK's `shortName`, which is
 * the other place a path has to label something without dictating how wide it gets.
 */
private const val SECTION_LABEL_MAX_CHARS = 50

/**
 * Header form of a path: home-relative like [toDisplayPath], then middle-elided past [SECTION_LABEL_MAX_CHARS] by the same
 * shortener a long SDK name goes through (`~/.cache/intellij-python-test-env/conda/Min…/envs/child`). Only headers get this
 * — a row's description keeps the full [toDisplayPath], since a tooltip costs no layout width.
 */
@ApiStatus.Internal
fun Path.toSectionLabel(): @NlsSafe String = shortenPath(toDisplayPath(), SECTION_LABEL_MAX_CHARS, keepPrefix = true)

/** Version-column placeholder for a row that has no interpreter to report a version for (env not created / unreadable). */
@ApiStatus.Internal
const val NO_VERSION: @NlsSafe String = "n/a"

/**
 * Builds a SELECT_ENV leaf for a discovered venv on [owner]'s node; the version comes from `pyvenv.cfg` (or "n/a").
 *
 * A row this node can offer keeps [owner]'s icon, whoever made the environment. Only a row the node cannot offer — one
 * `pyvenv.cfg` names another tool as the maker of — swaps in that tool's icon and is shown disabled, with the tool named
 * in the tooltip. The icon and the disabled look then say the same thing: this environment belongs to another node.
 *
 * So the icon changes exactly where the row stops being selectable, and nowhere else. An environment naming no tool
 * stays the node's own to offer, which is the usual case: only uv writes a key of its own, so an environment created by
 * `python -m venv`, by the `virtualenv` package, or by hatch through either of them, names nobody.
 */
@ApiStatus.Internal
fun DiscoveredVenv.toLeaf(owner: PyEvoEnvironmentProvider, pyProject: PyProject): EvoLeafDto {
  val name: @NlsSafe String = venvRoot?.fileName?.toString() ?: pythonBinary.fileName.toString()
  val otherTool = creator?.takeIf { it.tool.fusId != owner.tool.fusId }
  return EvoLeafDto(
    title = name,
    description = pythonBinary.toDisplayPath(),
    secondaryText = version ?: NO_VERSION,
    icon = (otherTool?.icon ?: owner.icon).rpcId(),
    kind = EvoLeafKind.SELECT_ENV,
    // The discovery found the standard binary of the root of a virtual environment, see [discoverVenvs].
    action = EvoRowAction.Select(owner.interpreterRefOf(owner.envRefOf(pyProject, pythonBinary, venvRoot))),
    pythonBinary = pythonBinary.pathString,
    unavailable = otherTool?.let { PySdkBundle.message("evolution.env.owned.by.other.tool", it.label) },
    ownerNodeId = otherTool?.tool?.fusId?.value,
  )
}

/**
 * The environments that live in the project folder under one heading, then the rest grouped by the folder holding them.
 *
 * "In-project" is about where an environment *is* — directly inside the project folder — not what it is called. Only
 * `<baseDir>/.venv` counted before, so a second environment beside it fell through to the grouping below and earned a
 * heading naming the project folder: the same place, said twice, reading as somewhere else (PY-91389).
 *
 * `.venv` leads the heading either way. It is the folder a new environment lands in, so when it is not there yet its
 * place is held by the row that creates it, and the environments beside it follow by name.
 */
@ApiStatus.Internal
fun List<DiscoveredVenv>.toInProjectAndOtherSections(
  owner: PyEvoEnvironmentProvider,
  pyProject: PyProject,
  icon: Icon,
  label: @Nls String,
): List<EvoSectionDto> {
  val baseDir = pyProject.baseDir
  val defaultDir = defaultVenvDir(baseDir)
  val inProject = filter { it.venvRoot?.parent == baseDir }
  val defaultEnv = inProject.firstOrNull { it.venvRoot == defaultDir }
  val besideIt = inProject.filter { it.venvRoot != defaultDir }.sortedBy { it.venvRoot?.name }
  val inProjectSection = EvoSectionDto(
    label = label,
    leaves = listOf(defaultEnv?.toLeaf(owner, pyProject)
                    ?: evoCreateEnvLeaf(title = defaultDir.name, token = defaultDir.name, icon = icon)) +
             besideIt.map { it.toLeaf(owner, pyProject) },
  )
  val elsewhere = filter { it.venvRoot?.parent != baseDir }.toSectionsGroupedByParent(owner, addNew = false, pyProject = pyProject)
  return listOf(inProjectSection) + elsewhere
}

/**
 * Groups discovered venvs by their containing folder into sections. When the list is empty and [addNew] is set,
 * emits a single "Add new environment" section for the base directory of [pyProject] so the node is never an empty popup. Each section carries
 * its containing folder ([EvoSectionDto.addNewFolderPath]) so "add new" targets that folder, not always the base dir.
 */
@ApiStatus.Internal
fun List<DiscoveredVenv>.toSectionsGroupedByParent(owner: PyEvoEnvironmentProvider, addNew: Boolean, pyProject: PyProject): List<EvoSectionDto> {
  val baseDir = pyProject.baseDir
  if (isEmpty()) {
    return if (addNew) listOf(EvoSectionDto(label = null,
                                            leaves = emptyList(),
                                            addNew = true,
                                            addNewFolderPath = baseDir.pathString))
    else emptyList()
  }
  return groupBy { it.venvRoot?.parent }.map { (containingFolder, venvs) ->
    EvoSectionDto(
      label = containingFolder?.toSectionLabel(),
      labelTooltip = containingFolder?.toDisplayPath(),
      leaves = venvs.map { it.toLeaf(owner, pyProject) },
      addNew = addNew,
      addNewFolderPath = (containingFolder ?: baseDir).pathString,
    )
  }
}

/**
 * Builds an ACTION leaf carrying the given (provider-owned) [icon]. Pass [actionId] to make the row *runnable* on
 * the backend (dispatched to [com.intellij.python.sdk.common.evolution.PyEvoSdkApi.performNodeAction]); leave it
 * `null` for a display-only row.
 */
@ApiStatus.Internal
fun evoActionLeaf(
  title: @Nls String,
  description: @Nls String? = title,
  secondaryText: @Nls String? = null,
  icon: Icon,
  trailingIcon: Icon? = null,
  actionId: String? = null,
): EvoLeafDto =
  EvoLeafDto(title = title,
             description = description,
             secondaryText = secondaryText,
             icon = icon.rpcId(),
             kind = EvoLeafKind.ACTION,
             actionId = actionId,
             trailingIcon = trailingIcon?.rpcId())

/**
 * Builds a leaf for a Python version that is not on the machine: selecting it installs that version and then creates the
 * environment from it. The download icon and hint say so up front, matching the v2 "Add Interpreter" dialog's entries.
 *
 * For a tool whose rows are per-version create rows rather than an "add new" version list (poetry's cache section), which
 * is why this exists alongside [EvoAddNewOptionDto.installable] rather than instead of it.
 */
@ApiStatus.Internal
fun evoInstallPythonLeaf(title: @Nls String, version: @NlsSafe String): EvoLeafDto =
  EvoLeafDto(
    title = title,
    secondaryText = PySdkBundle.message("evolution.base.python.installable"),
    icon = AllIcons.Actions.Download.rpcId(),
    kind = EvoLeafKind.SELECT_ENV,
    action = EvoRowAction.CreateEnv(token = version, installPythonVersion = version),
  )

/**
 * Builds a leaf for a declared-but-not-yet-materialized env (poetry per-version row, hatch declared env). Selecting
 * it creates the env via the tool's create logic and then assigns it; [token] is tool-specific — see
 * [com.intellij.python.sdk.common.EvoRowAction.CreateEnv].
 */
@ApiStatus.Internal
fun evoCreateEnvLeaf(
  title: @Nls String,
  token: String,
  icon: Icon,
  bases: List<EvoBasePythonDto> = emptyList(),
  /**
   * A second provider-owned token, carried as [EvoRowAction.CreateEnv.name]. It means whatever the provider that
   * built this leaf reads back from it, exactly like [token]. Hatch puts the environment's declared version specifier
   * here, so [PyEvoEnvironmentProvider.decorate] can offer the interpreters it admits and no other.
   */
  name: String? = null,
): EvoLeafDto =
  EvoLeafDto(title = title,
             icon = icon.rpcId(),
             kind = EvoLeafKind.SELECT_ENV,
             action = EvoRowAction.CreateEnv(token, name = name),
             bases = bases)

/**
 * Builds a leaf for a *tool-enumerated* environment (conda/hatch/poetry-per-version) at [envRef] on this node.
 * [pythonBinary] is its interpreter, shown to the user. A node that names its environments by path gets [envRef]
 * from [PyEvoEnvironmentProvider.envRefOf]. The interpreter [version] is NOT probed here — pass it only
 * when the tool reports it cheaply; otherwise leave it `null` and the frontend resolves it lazily on hover, so we never
 * spawn a `python --version` process per env.
 * When [pythonBinary] is `null` the environment has no runnable interpreter yet, so a display-only "n/a" ACTION leaf is produced.
 */
@ApiStatus.Internal
fun PyEvoEnvironmentProvider.evoEnvLeaf(
  title: @Nls String,
  pythonBinary: Path?,
  envRef: PyEnvRef?,
  version: @NlsSafe String? = null,
): EvoLeafDto {
  if (pythonBinary == null || envRef == null) {
    return evoActionLeaf(title = title, description = null, secondaryText = version ?: NO_VERSION, icon = icon)
  }
  return EvoLeafDto(
    title = title,
    description = pythonBinary.toDisplayPath(),
    descriptionElided = pythonBinary.toSectionLabel(),
    secondaryText = version,
    icon = icon.rpcId(),
    kind = EvoLeafKind.SELECT_ENV,
    action = EvoRowAction.Select(interpreterRefOf(envRef)),
    pythonBinary = pythonBinary.pathString,
  )
}

/** Convenience for providers that fail softly (tool not installed, etc.). */
@ApiStatus.Internal
fun evoWarning(message: @Nls String): EvoLoadResultDto = EvoLoadResultDto.Warning(message)

