package com.intellij.python.sdk.common.evolution

import com.intellij.openapi.components.serviceOrNull
import com.intellij.python.pytools.common.FusId
import com.intellij.python.pytools.common.resolveBackendApi
import com.intellij.python.sdk.common.PythonInterpreterProblem
import com.intellij.python.sdk.common.PyInterpreterRef
import com.intellij.ide.ui.icons.IconId
import com.intellij.python.sdk.common.EvoRowAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.project.ProjectId
import fleet.rpc.RemoteApi
import fleet.rpc.Rpc
import fleet.rpc.client.RpcClientException
import fleet.rpc.core.RpcException
import fleet.rpc.remoteApiDescriptor
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.NonNls

private val LOG: Logger = fileLogger()

/**
 * Split-mode wire contract for the "Evo" Python interpreter widget.
 *
 * All Python-SDK discovery is backend-only, so the frontend widget/popup obtain their display data
 * through these read-only RPC calls and render it into UI; [selectInterpreter] is the single mutating
 * call that actually switches the module interpreter.
 *
 * The interpreter model is the platform's [com.intellij.python.sdk.backend.PythonInterpreter] /
 * `PyInterpreterItem` on the backend; on the wire it is flattened into [PyInterpreterDto]
 * (display) plus an [EvoRowAction] (selection token). What every call is addressed to is a `PyProject`,
 * referenced by [ProjectId] plus its [EvoPyProjectDto.key] — the project's base dir, resolved on the backend
 * against a cached snapshot. A key is deliberately not a module name: a module rename would invalidate every
 * key the frontend is holding, while a base dir survives one.
 *
 * Every process the backend launches for the widget is grouped in the process/trace view under a root
 * "Python Interpreter Widget" [com.jetbrains.python.TraceContext], with a per-tool child context nested under it.
 * A fresh root is created for each popup tree the frontend builds: the frontend passes a [String] `traceId` for
 * that build, and the backend keys the root scope on it, so a re-open served from the frontend cache reuses the
 * tree (no new root), while a rebuilt tree gets a new root.
 */
@ApiStatus.Internal
@Rpc
interface PyEvoSdkApi : RemoteApi<Unit> {
  /**
   * Every `PyProject` in the project, re-emitted with each generation of the backend structure (a module added or
   * removed, a Python facet gained or lost, a content root moved, an interpreter changed) and with each change of the
   * roots of an interpreter. See [EvoPyStructureDto.generation].
   *
   * This is the frontend's whole model of the project's Python structure: which keys exist (so it never asks about
   * one that does not), which is the [EvoPyProjectDto.isMain] one (so a file belonging to no module still has an
   * answer), and how they cluster into tool workspaces (so the popup can name the workspace a member belongs to).
   * The frontend cannot compute any of it — `PyProject` is a backend notion — and it is a fact about the project
   * rather than about any one target, so it is pushed once instead of asked per target.
   */
  suspend fun pyProjects(projectId: ProjectId): Flow<EvoPyStructureDto>

  /** The Eel interpreter currently configured for the target, as display-ready data (or `null` if none). */
  suspend fun getCurrentInterpreter(projectId: ProjectId, pyProjectKey: String): PyInterpreterDto?

  /**
   * The row that repairs the tool of the current interpreter, or `null` when the tool runs. The description of the row
   * says what is wrong. The interpreter itself can still run.
   *
   * Asked apart from [getCurrentInterpreter], because the check can start the tool, and the name must not wait for it.
   */
  suspend fun getToolWarning(projectId: ProjectId, pyProjectKey: String): EvoLeafDto?

  /**
   * The expandable nodes contributed by the backend `PyEvoEnvironmentProvider` extension point
   * (venv/uv/poetry/conda/hatch/advanced/…), filtered to the tools available on the module's Eel machine and shown
   * collapsed in the popup. Each tool-availability probe runs in that tool's
   * [com.jetbrains.python.TraceContext] under a transient "Python Interpreter Widget" root created for this call.
   */
  suspend fun listNodes(projectId: ProjectId, pyProjectKey: String): List<EvoNodeDto>

  /**
   * The "Shortcuts" rows shown (in place of the current-interpreter actions) when the module has no interpreter: the
   * IDE's own setup suggestion for the module, computed by the same model-aware detector the "no interpreter
   * configured" inspection uses. Each row is an [EvoRowAction.Autoconfigure] leaf whose selection runs that
   * autoconfiguration. Empty when the module already has an interpreter or nothing can be suggested.
   */
  suspend fun listShortcuts(projectId: ProjectId, pyProjectKey: String): List<EvoLeafDto>

  /**
   * Lazily loads the sections of the node with [nodeId] (from a backend provider) when it is expanded. Every
   * command this runs executes in the [nodeId] tool's [com.jetbrains.python.TraceContext] under the widget root
   * for [traceId] (the frontend's per-tree-build id, shared by all commands of one built popup tree).
   *
   * A `refreshable` tool's result is cached for 10 min; [forceRefresh] (from its reload icon) bypasses and refills
   * that cache. A tool that is not refreshable is not cached: each load scans it again, so a new environment shows at once.
   */
  suspend fun loadNode(projectId: ProjectId, pyProjectKey: String, nodeId: String, traceId: String, forceRefresh: Boolean): EvoLoadResultDto

  /**
   * The interpreters already configured for / assignable to the module — the same list the classic interpreter
   * widget shows. Rendered as a single "Associated environments" node; each is selectable by its SDK name, not
   * managed per-tool.
   */
  suspend fun listAssociatedInterpreters(projectId: ProjectId, pyProjectKey: String): List<PyInterpreterDto>

  /**
   * Switches the module interpreter as [ref] says. [nodeId] is the tool node the row came from (`"uv"`, `"Poetry"`,
   * `"Conda"`, `"Hatch"`, `"pip"`, `"associated"`), used to create a correctly-typed SDK: an existing env
   * ([EvoRowAction.Select]) is added to the project by its ref when the project does not have it yet, and then
   * assigned; a not-yet-created env ([EvoRowAction.CreateEnv]) is created via that tool's own "create" logic (the same
   * the v2 Add dialog runs) and then assigned.
   */
  suspend fun selectInterpreter(projectId: ProjectId, pyProjectKey: String, ref: EvoRowAction, nodeId: String, traceId: String): EvoSelectResultDto

  /**
   * Destroys the environment [EvoRecreateRequestDto.interpreterRef] names, builds it again in the same place on a
   * different base Python, and assigns the result — a row's inline rebuild affordance. [nodeId] is the tool node the
   * row came from, which is the tool that does the work.
   *
   * Separate from [selectInterpreter] rather than a fourth [EvoRowAction]: this acts on an environment that already
   * exists, it is the one call that destroys something, and a new ref would add a branch meaning "not applicable" to
   * every exhaustive `when` over that interface.
   *
   * Nothing is kept back to roll forward to: the old environment is gone before the new one is attempted, so a failure
   * leaves the project without one and says so. The frontend confirms with the user before it calls this.
   */
  suspend fun recreateEnvironment(projectId: ProjectId, pyProjectKey: String, nodeId: String, request: EvoRecreateRequestDto, traceId: String): EvoSelectResultDto

  /**
   * What it would take to rebuild the environment the project uses now, or `null` when nothing can.
   *
   * The widget offers this from the "Current Environment" section, where there is no row and so no leaf to read a
   * rebuild off. So the environment in use is resolved here, the node whose tool owns it is named, and that tool is
   * asked what it could rebuild it on — the same question a row asks through [EvoLeafDto.recreate].
   *
   * Asked when the user opens the action, never while the widget renders: naming the Pythons a machine has means
   * running processes, and the status bar must not wait for that. Those run in the owning tool's
   * [com.jetbrains.python.TraceContext] under the widget root for [traceId], so they are reported under that tool like
   * every other command the widget runs.
   */
  suspend fun currentEnvironmentRecreate(projectId: ProjectId, pyProjectKey: String, traceId: String): EvoCurrentRecreateDto?

  /**
   * Resolves the interpreter version (`python --version`) for the environment at [homePath], on demand — the
   * frontend calls this lazily as a row scrolls into view, so we never spawn a process per environment up front.
   * The probe runs in the [nodeId] tool's [com.jetbrains.python.TraceContext] (the same context the tool's env
   * listing used) under the "Python Interpreter Widget" root for [traceId], so it appears under that tool.
   */
  suspend fun resolveInterpreterVersion(projectId: ProjectId, pyProjectKey: String, nodeId: String, homePath: String, traceId: String): String?

  /**
   * Opens the platform's "Add Python Interpreter" (v2) dialog for the module, preselecting the environment
   * manager of the node the "add new environment" row belongs to ([nodeId], e.g. `Conda` → conda, `uv` → uv) so
   * the user lands on the matching creator. On OK the created SDK is associated with the module and the widget
   * refreshes on the resulting `rootsChanged`.
   */
  suspend fun addInterpreter(projectId: ProjectId, pyProjectKey: String, nodeId: String): EvoSelectResultDto

  /**
   * Runs the backend ACTION identified by [actionId] within node [nodeId] (e.g. an "Advanced" add-interpreter or
   * add-on-target action) — typically opening its dialog/wizard on the backend. When it creates an interpreter, the
   * SDK is associated with the module and the widget refreshes on the resulting `rootsChanged`.
   */
  suspend fun performNodeAction(projectId: ProjectId, pyProjectKey: String, nodeId: String, actionId: String): EvoSelectResultDto

  /**
   * Opens the Python Process Output tool window on the process a tool's last run produced, addressed by that run's
   * trace — what the widget offers when a tool node reports a failure.
   *
   * Done from the backend because that is where the trace is: the widget's `traceId` keys the coroutine scope a tool
   * runs in, and the [com.jetbrains.python.TraceContext] in that scope is what the tool window knows the process by.
   */
  suspend fun showToolProcessOutput(projectId: ProjectId, nodeId: String, traceId: String)

  /**
   * A flow of the project's SDK-configuration lock state (`com.jetbrains.python.sdk.isSdkConfigurationInProgress`):
   * `true` while any interpreter configuration (create/select) holds the lock. The widget shows a spinner and
   * disables its popup while `true`, instead of the current interpreter and its actions.
   */
  suspend fun sdkConfigurationInProgress(projectId: ProjectId): Flow<Boolean>

  /**
   * The rows of the platform's `PythonPackageManagerActions` group that apply to this project's interpreter —
   * uv's lock/sync on a uv environment, conda's export/update on a conda one, and so on.
   *
   * Each action in that group decides for itself whether it applies, by resolving its package manager from the
   * dependency file in the context it is updated against. That decision is made here, and not on the frontend: the
   * actions are backend classes, so a frontend `ActionManager` answers with the `BackendDelegatingAction` wrapper
   * registered for the id, whose `update()` leaves the presentation untouched. Every row then read as visible, and the
   * widget offered every tool's actions at once whatever the interpreter was (PY-92487).
   *
   * Addressed to a `PyProject` rather than asked once per session for the same reason: which rows apply is a fact
   * about the interpreter in use, which only a target names.
   *
   * Returned as ready-to-draw rows carrying the [EvoLeafDto.actionId] they are run back by — see [performNodeAction],
   * which the frontend dispatches them through under [EvoNodeIds.PACKAGE_MANAGER].
   */
  suspend fun listPackageManagerActions(projectId: ProjectId, pyProjectKey: String): List<EvoLeafDto>
}

@ApiStatus.Internal
suspend fun PyEvoSdkApi(): PyEvoSdkApi = resolveBackendApi(remoteApiDescriptor<PyEvoSdkApi>()) { serviceOrNull<PyEvoSdkApi>() }

/**
 * Frontend-facing wrappers that hide the RPC/`fleet.rpc` types behind plain DTO results, so the frontend
 * module does not need to depend on `intellij.platform.rpc`.
 */
/**
 * Runs an Evo RPC call, returning `null` when the backend could not answer.
 *
 * The widget must survive a backend that is not there — a closing project, a reconnecting remote-dev host, a handler
 * that failed — by degrading to "no data" rather than by breaking the status bar. Only the two RPC failure families are
 * caught: [RpcException] for a call the backend failed, [RpcClientException] for transport (route closed, timeout,
 * disconnect, unresolved service). Anything else is not an RPC problem and propagates.
 */
/**
 * An Evo RPC call the backend could not answer — it failed there, or the call never reached it.
 *
 * Declared here so callers can react to "the backend is not available" without depending on the RPC library: the
 * frontend renders it, and only this module knows which fleet exceptions mean it.
 */
@ApiStatus.Internal
class EvoRpcFailedException internal constructor(cause: Throwable) : Exception(cause.message, cause)

/** Runs an Evo RPC call, translating either RPC failure family into [EvoRpcFailedException]. */
@ApiStatus.Internal
suspend fun <T> evoRpc(call: suspend () -> T): T =
  try {
    call()
  }
  catch (e: RpcException) {
    throw EvoRpcFailedException(e)
  }
  catch (e: RpcClientException) {
    throw EvoRpcFailedException(e)
  }

@ApiStatus.Internal
suspend fun <T> evoRpcOrNull(call: suspend () -> T): T? =
  try {
    call()
  }
  catch (e: RpcException) {
    LOG.info("Evo RPC call failed on the backend", e); null
  }
  catch (e: RpcClientException) {
    LOG.info("Evo RPC call could not reach the backend", e); null
  }

@ApiStatus.Internal
suspend fun requestEvoPyProjects(projectId: ProjectId): Flow<EvoPyStructureDto> =
  PyEvoSdkApi().pyProjects(projectId)

@ApiStatus.Internal
suspend fun requestEvoCurrentInterpreter(projectId: ProjectId, pyProjectKey: String): PyInterpreterDto? =
  PyEvoSdkApi().getCurrentInterpreter(projectId, pyProjectKey)

@ApiStatus.Internal
suspend fun requestEvoToolWarning(projectId: ProjectId, pyProjectKey: String): EvoLeafDto? =
  PyEvoSdkApi().getToolWarning(projectId, pyProjectKey)

@ApiStatus.Internal
suspend fun requestEvoNodes(projectId: ProjectId, pyProjectKey: String): List<EvoNodeDto> =
  PyEvoSdkApi().listNodes(projectId, pyProjectKey)

@ApiStatus.Internal
suspend fun requestEvoShortcuts(projectId: ProjectId, pyProjectKey: String): List<EvoLeafDto> =
  PyEvoSdkApi().listShortcuts(projectId, pyProjectKey)

@ApiStatus.Internal
suspend fun requestEvoNode(projectId: ProjectId, pyProjectKey: String, nodeId: String, traceId: String, forceRefresh: Boolean = false): EvoLoadResultDto =
  PyEvoSdkApi().loadNode(projectId, pyProjectKey, nodeId, traceId, forceRefresh)

@ApiStatus.Internal
suspend fun requestEvoAssociatedInterpreters(projectId: ProjectId, pyProjectKey: String): List<PyInterpreterDto> =
  PyEvoSdkApi().listAssociatedInterpreters(projectId, pyProjectKey)

@ApiStatus.Internal
suspend fun requestEvoSelectInterpreter(projectId: ProjectId, pyProjectKey: String, ref: EvoRowAction, nodeId: String, traceId: String): EvoSelectResultDto =
  PyEvoSdkApi().selectInterpreter(projectId, pyProjectKey, ref, nodeId, traceId)

@ApiStatus.Internal
suspend fun requestEvoRecreateEnvironment(projectId: ProjectId, pyProjectKey: String, nodeId: String, request: EvoRecreateRequestDto, traceId: String): EvoSelectResultDto =
  PyEvoSdkApi().recreateEnvironment(projectId, pyProjectKey, nodeId, request, traceId)

@ApiStatus.Internal
suspend fun requestEvoCurrentRecreate(projectId: ProjectId, pyProjectKey: String, traceId: String): EvoCurrentRecreateDto? =
  PyEvoSdkApi().currentEnvironmentRecreate(projectId, pyProjectKey, traceId)

@ApiStatus.Internal
suspend fun requestEvoResolveVersion(projectId: ProjectId, pyProjectKey: String, nodeId: String, homePath: String, traceId: String): String? =
  PyEvoSdkApi().resolveInterpreterVersion(projectId, pyProjectKey, nodeId, homePath, traceId)

@ApiStatus.Internal
suspend fun requestEvoPerformNodeAction(projectId: ProjectId, pyProjectKey: String, nodeId: String, actionId: String): EvoSelectResultDto =
  PyEvoSdkApi().performNodeAction(projectId, pyProjectKey, nodeId, actionId)

@ApiStatus.Internal
suspend fun requestEvoShowToolProcessOutput(projectId: ProjectId, nodeId: String, traceId: String): Unit =
  PyEvoSdkApi().showToolProcessOutput(projectId, nodeId, traceId)

@ApiStatus.Internal
suspend fun requestEvoSdkConfigurationInProgress(projectId: ProjectId): Flow<Boolean> =
  PyEvoSdkApi().sdkConfigurationInProgress(projectId)

@ApiStatus.Internal
suspend fun requestEvoPackageManagerActions(projectId: ProjectId, pyProjectKey: String): List<EvoLeafDto> =
  PyEvoSdkApi().listPackageManagerActions(projectId, pyProjectKey)

/**
 * Frontend-safe, serializable projection of a `PyInterpreterItem` (an interpreter's display
 * label/icon), plus the [action] needed to select it. All fields are pre-computed on the backend so the
 * frontend never resolves paths or spawns a process.
 */
@ApiStatus.Internal
@Serializable
data class PyInterpreterDto(
  /** Compact label, e.g. `myenv [3.12.1]` (from `PyInterpreterItem.shortName`). */
  val title: @Nls String,
  /** Tooltip / interpreter binary path (from `PyInterpreterItem.description`). */
  val description: @Nls String,
  /** RPC-transferable icon; supplied by the backend via `Icon.rpcId()`. */
  val icon: IconId,
  /** Selection token for [PyEvoSdkApi.selectInterpreter]. */
  val action: EvoRowAction.Select,
  /**
   * URL of the dependency file this interpreter's package manager works with (`pyproject.toml`, `environment.yml`,
   * `requirements.txt`, …), or `null` when it has none.
   *
   * It is what the package-manager rows apply to, so a change to it changes which of them apply. The frontend never
   * opens it: those rows are gated and run on the backend, against the file resolved there — see
   * [PyEvoSdkApi.listPackageManagerActions].
   */
  val dependencyFileUrl: @NonNls String? = null,
  /**
   * Id of the node whose tool made this interpreter, or `null` when no node owns its flavor.
   *
   * It is what lets the popup promote the one tool in use and fold the others away. `null` is a statement: the popup
   * then lists every tool, as it did before, rather than promoting a node it guessed at.
   */
  val activeNodeId: @NonNls String? = null,
  /**
   * Why this interpreter cannot be used, or `null` when it can. An interpreter that an interpreter library entry names
   * while its environment is gone has one: the widget shows it as unavailable, and offers to install its tool or to make
   * its environment again instead of a current environment.
   */
  val problem: PythonInterpreterProblem? = null,
)


/**
 * One generation of the Python structure of a project, as [PyEvoSdkApi.pyProjects] pushes it.
 */
@ApiStatus.Internal
@Serializable
data class EvoPyStructureDto(
  /** Every `PyProject` of the generation. */
  val projects: List<EvoPyProjectDto>,
  /**
   * The number of this value. It grows with each generation of the structure and with each change of the roots of an
   * interpreter, also when [projects] stay equal. The backend counts for all its flows together, so a new subscription,
   * such as after a reconnect, never repeats a number.
   *
   * A frontend keeps the answers it asked for one number, and asks again for the next one.
   */
  val generation: Long = 0,
)

/**
 * One `PyProject` as the frontend sees it — see [PyEvoSdkApi.pyProjects].
 *
 * Everything here is either identity ([key]) or display ([name]); nothing the frontend could get wrong by guessing.
 */
@ApiStatus.Internal
@Serializable
data class EvoPyProjectDto(
  /**
   * Wire identity: the `PyProject`'s base dir, in system-independent form, which is what every other call on
   * [PyEvoSdkApi] is addressed by. Chosen over the module name because it survives a module rename, and because the
   * frontend can match it against a content root's [com.intellij.openapi.vfs.VirtualFile.getPath] by plain string
   * equality — no path parsing, no VFS lookup, on either side.
   */
  val key: @NonNls String,
  /** The module's name — for the popup title only. Never an address; see [key]. */
  val name: @NlsSafe String,
  /**
   * Whether this `PyProject`'s base dir is the project's own base dir, i.e. whether the project *is* this Python
   * project. That is the one the widget speaks for when the focused file belongs to no module at all — a scratch, a
   * file dragged in from outside, or nothing focused. In PyCharm such a `PyProject` always exists (a plain Python
   * module is kept at the project root even when no `pyproject.toml` declares one); in IDEA it exists only when the
   * project root really is Python, which is exactly when the widget should answer for the project.
   */
  val isMain: Boolean,
  /**
   * [key] of the root of the tool workspace (uv/poetry) this takes part in, as its root or as a member. A standalone
   * project is its own root and states its own key. Every member of a workspace shares the one environment declared at
   * its root, so the backend resolves every directory it works with against that root — this is what lets the popup
   * name the workspace in its title, which it does only where the root is another project.
   */
  val workspaceRootKey: @NonNls String? = null,
  /**
   * The interpreter this `PyProject` uses, or `null` when it has none.
   *
   * Stated here so the frontend can tell two projects on one interpreter apart from two on different ones without
   * asking about either: the widget states an interpreter, so that is what its data belongs to, and a project it has
   * never asked about renders from what another project on the same interpreter already fetched (PY-90174).
   */
  val interpreterRef: PyInterpreterRef? = null,
  /**
   * Whether the popup offers the tools and their actions for this `PyProject` — the backend's answer to
   * `areToolsEnabledFor`, which only it can give: the gate asks about the project's eel, and the frontend's own
   * machine is the user's laptop even when the project lives on an SSH host (PY-94224).
   */
  val toolsEnabled: Boolean = true,
  /**
   * Every content root of the module this `PyProject` resides on, in system-independent form, [key] among them.
   *
   * Stated here because a frontend with no module model of its own cannot read it, and it is how such a frontend
   * answers "which `PyProject` holds this file" — see `pyProjectForPath` (PY-94235). Defaults to empty, which is
   * wire-compatible and leaves the match to [key] alone.
   */
  val contentRoots: List<@NonNls String> = emptyList(),
)

/**
 * Node ids that are not a tool's, declared here — the one module both sides of the RPC see — because a node id is a
 * wire value: the backend names a node and the frontend sends the same string back. A tool node's id is the `fusId`
 * of its tool, which the backend resolves through its provider list. No tool supplies these ids, so they are the ones
 * at risk of being spelled twice and drifting.
 *
 * [ADVANCED] and [PACKAGE_MANAGER] are the ones both sides use ([ASSOCIATED] and [SHORTCUTS] name frontend-synthetic
 * nodes the backend never dispatches on), but all four are reserved: a provider claiming one would shadow it, which is
 * what the backend's startup uniqueness check rejects.
 */
@ApiStatus.Internal
object EvoNodeIds {
  /** The "advanced" node — the full set of add-interpreter actions. Not a tool; backend-dispatched. */
  const val ADVANCED: @NonNls String = "advanced"

  /**
   * The package-manager actions of the interpreter in use — see [PyEvoSdkApi.listPackageManagerActions].
   *
   * Not a node the popup draws: its rows sit in the "Current Environment" section rather than in a submenu. It is a
   * node id because [PyEvoSdkApi.performNodeAction] dispatches on one, and these rows are run that way.
   */
  const val PACKAGE_MANAGER: @NonNls String = "packageManager"

  /** Frontend-synthetic: the "Associated environments" node, whose rows are existing SDKs. */
  const val ASSOCIATED: @NonNls String = "associated"

  /** Frontend-synthetic: the "Shortcuts" autoconfigure rows. */
  const val SHORTCUTS: @NonNls String = "shortcuts"

  /** Every id above — the set a tool provider may not claim. */
  val RESERVED: Set<String> = setOf(ADVANCED, PACKAGE_MANAGER, ASSOCIATED, SHORTCUTS)
}

/**
 * A collapsed expandable node in the popup's "select environment" section, contributed by a backend provider.
 *
 * [id] is the `fusId` of the provider's tool (or one of [EvoNodeIds]); the frontend passes it back verbatim to address
 * the node, so it is a wire value and never a display string — [label] is what the user reads.
 */
@ApiStatus.Internal
@Serializable
data class EvoNodeDto(
  val id: @NonNls String,
  val label: @Nls String,
  val icon: IconId,
  /** What kind of node this is, for usage statistics — see [EvoNodeKind]. */
  val kind: EvoNodeKind = EvoNodeKind.OTHER,
  /**
   * The backing tool's `PyExecutable.fusId` when [kind] is [EvoNodeKind.TOOL], else null.
   *
   * A well-known Python package name (`uv`, `poetry`, `hatch`, `conda`), which is what makes it reportable: it is
   * validated against the same dictionary of package names the rest of the Python tooling reports through.
   */
  val fusId: @NonNls String? = null,
  /**
   * One line saying what picking a row in this node's submenu does, shown along that panel's bottom.
   *
   * Written by the tool, because only the tool knows: pip and uv list what they found, Poetry adds its cache
   * environments by Python version, and Hatch creates a declared environment the moment it is chosen. `null` falls back
   * to the frontend's general wording.
   */
  val stepDescription: @Nls String? = null,
)

/**
 * What a widget node *is*, as opposed to which tool sits behind it.
 *
 * Split from the tool identity because most nodes have no tool: only [TOOL] carries an [EvoNodeDto.fusId], and the
 * others are structural sections whose identity is exhausted by this enum. Reported as-is in usage statistics, so a
 * new constant is a deliberate change to what the metric can say.
 */
@ApiStatus.Internal
@Serializable
enum class EvoNodeKind {
  /**
   * A node that stands for a Python tool, and so reports one in [EvoNodeDto.fusId] — uv, Poetry, Conda, Hatch, and
   * the plain-virtualenv node, which reports itself as `pip` (the name it already carries in the popup).
   *
   * The only kind with a tool name, which is what lets "which tools do people use" be one query over one field
   * rather than a union over several kinds.
   */
  TOOL,

  /** The "Advanced" add-interpreter actions node. */
  ADVANCED,

  /** Frontend-synthetic: the "Associated environments" node, whose rows are existing SDKs. */
  ASSOCIATED,

  /** Frontend-synthetic: the "Shortcuts" autoconfigure suggestions shown when no interpreter is set. */
  SHORTCUTS,

  /** A node this build has no constant for — a provider added since, or a third-party one. */
  OTHER,
}

/** One leaf row inside a loaded node. */
@ApiStatus.Internal
@Serializable
data class EvoLeafDto(
  val title: @Nls String,
  val description: @Nls String? = null,
  /**
   * A shortened form of [description] for the places this row is titled by its path rather than by its name — under a
   * version header in the expanded view, where the version is already written above it. Middle-elided the same way a
   * section header's folder path is, since a full interpreter path is wider than a popup row and widening the row would
   * push the whole popup off the widget. `null` when the row has no path to show.
   */
  val descriptionElided: @NlsSafe String? = null,
  val secondaryText: @Nls String? = null,
  val icon: IconId,
  val kind: EvoLeafKind,
  /** What choosing this row does: select an environment, or create one. */
  val action: EvoRowAction? = null,
  /**
   * The Python binary of the environment this row selects, for a version probe on hover only. Nothing selects by it.
   * `null` for a row that selects no existing environment.
   */
  val pythonBinary: @NonNls String? = null,
  /**
   * For an [EvoLeafKind.ACTION] row that runs a backend action (e.g. an "Advanced" add-interpreter/target action):
   * an opaque id the backend maps back to that action in [PyEvoSdkApi.performNodeAction]. `null` → display-only row.
   */
  val actionId: String? = null,
  /**
   * When set, this row is a Python-version picker (hatch's not-yet-created declared envs): the frontend renders it as a
   * submenu of these versions instead of a plain row, and choosing one creates the env with that Python. The row's
   * [action] ([EvoRowAction.CreateEnv]) carries the tool-specific create token (hatch: the env name), and each
   * option's token is the chosen base Python — passed back as [EvoRowAction.CreateEnv] `token`/`folder`.
   */
  val createVersions: List<EvoAddNewOptionDto>? = null,
  /**
   * Why this row cannot be acted on, when it cannot — a hatch environment declared in `pyproject.toml` with no
   * interpreter on the machine to build it from, say.
   *
   * The row is then shown disabled, with this text as its tooltip, rather than looking selectable and failing only once
   * the user clicks it.
   */
  val unavailable: @Nls String? = null,
  /**
   * The Python version this row stands for, when it stands for a version rather than for one concrete environment —
   * poetry's per-version cache rows, each of which may already have an environment, may still need one, or may need the
   * interpreter installed first.
   *
   * In the expanded view it becomes the header the row sits under, so every version reads the same way regardless of
   * which of those three it is. `null` for a row that is already a concrete thing (an existing environment), which stays
   * a plain row under its own section's header.
   */
  val versionGroup: @NlsSafe String? = null,
  /**
   * For an [EvoRowAction.CreateEnv] row whose token *is* a base interpreter (poetry's per-version cache rows): the
   * other installs of that same version, so the row can offer the finer choice the same way an "add new" version row
   * does. Empty everywhere else — including a hatch declared env, whose token is an env name and not an interpreter.
   */
  val bases: List<EvoBasePythonDto> = emptyList(),
  /**
   * How the environment this row stands for may be rebuilt on another Python, or `null` when it may not — the whole of
   * the row's inline rebuild affordance.
   *
   * Set by the core, from the owning tool, only for a row that is an environment that exists, that this node can act
   * on, and that lives inside the project. Distinct from [bases], which offers a finer base for a row that has not
   * created anything yet: an environment that exists was built from whatever it was built from.
   */
  val recreate: EvoRecreateDto? = null,
  /**
   * The node that manages this environment, when it is not the node showing the row — uv's `.venv`, listed under pip and
   * under Poetry as well because either could adopt an ordinary virtualenv.
   *
   * Such a row is [unavailable] for selection there, since adopting it on the wrong node would type its SDK to the wrong
   * tool. A rebuild is different: it is performed by the tool that owns the environment, whichever node the user reached
   * it from, so this says which tool that is. `null` when the row is the showing node's own.
   */
  val ownerNodeId: @NonNls String? = null,
  val trailingIcon: IconId? = null,
)

@ApiStatus.Internal
@Serializable
enum class EvoLeafKind {
  /** Selects an interpreter ([EvoLeafDto.action] is set). */
  SELECT_ENV,

  /** A labeled, display-only action row (autoconfigure options, advanced add-interpreter actions, …). */
  ACTION,
}

@ApiStatus.Internal
@Serializable
data class EvoSectionDto(
  val label: @Nls String? = null,
  /**
   * The un-elided form of [label], shown as its tooltip. Section labels are folder paths shortened to a fixed budget
   * (`toSectionLabel`), so for a deeply nested folder the visible header is lossy and this is the only way back to the
   * real path. Null when there is nothing more to show than the label itself.
   */
  val labelTooltip: @NlsSafe String? = null,
  val leaves: List<EvoLeafDto>,
  /** When true, the frontend appends its localized "Add new environment" row (opens the modal Add dialog). */
  val addNew: Boolean = false,
  /**
   * In-widget "add new environment" flow for uv/pip. When set, the frontend replaces the modal [addNew] row with a
   * row that opens the add-new popup (location + version); when null it keeps the modal row.
   */
  val addNewEnv: EvoAddNewDto? = null,
  /**
   * Absolute path of the folder this section's environments live in (the group's containing folder, or the module
   * base dir for the ungrouped section). The backend uses it to seed the add-new location per folder.
   */
  val addNewFolderPath: @NonNls String? = null,
)

/** The in-widget "add new environment" flow for a section: the pre-filled target name and the Python versions. */
@ApiStatus.Internal
@Serializable
data class EvoAddNewDto(
  /** Pre-filled env name shown on the row and in the name field: the env folder name for uv/pip (e.g. `.venv`), the env name for conda. */
  val name: @NlsSafe String,
  /**
   * The base location passed back as [EvoRowAction.CreateEnv.folder]: for uv/pip the **containing dir** the env
   * folder is created in; for conda unused (the name is the env name). See [EvoRowAction.CreateEnv].
   */
  val path: @NonNls String,
  /** Version choices, best/default first (uv leads with its default; pip with the newest system Python). */
  val options: List<EvoAddNewOptionDto>,
  /**
   * When true, the add-new submenu shows an editable name field (pre-filled with [name]) on top and turns off speed
   * search so typing edits the name; the chosen version then creates the env with the edited name. When false the row
   * uses [name] as-is (e.g. poetry, whose in-project env is always `.venv`).
   */
  val nameEditable: Boolean = false,
  /**
   * Names already taken in the target location, so the name field can flag a collision (red + hint) and block creation.
   * For uv/pip this is **every existing entry** in the containing dir (not only virtualenvs), since any file/folder with
   * that name blocks creating the env there; for conda the existing env names are conveyed by the visible env rows.
   */
  val takenNames: List<@NlsSafe String> = emptyList(),
)

/** One selectable Python version for the in-widget "add new environment" flow. */
@ApiStatus.Internal
@Serializable
data class EvoAddNewOptionDto(
  /** Short version label, e.g. `3.13`; empty for uv's "default" (uv picks the version). */
  val title: @NlsSafe String,
  /** Tool-specific creation token passed back as [EvoRowAction.CreateEnv.token] (uv: version, empty = default; pip: python path). */
  val token: @NonNls String,
  /**
   * The individual interpreters this one version stands for, when the machine has several of it (a `pyenv` 3.12 and a
   * python.org 3.12), newest-listed first. [token] is the first of them — the one the row creates from when the user
   * does not choose — so this list is a refinement of that choice, never a replacement for it.
   *
   * Empty when there is nothing to choose: only tools that build an environment *from* an existing interpreter (pip,
   * poetry, hatch) can offer it. uv and conda provide the interpreter themselves, so their [token] is a version rather
   * than a path and a base interpreter is not a thing the user could pick.
   */
  val bases: List<EvoBasePythonDto> = emptyList(),
  /**
   * This version is not on the machine, but the IDE can install it — so the row offers to, the way the v2 "Add
   * Interpreter" dialog offers its download entries. [bases] is then empty (there is no install to choose between) and
   * [token] is the version to install rather than a path to one.
   *
   * Only set for tools that build an environment *from* an existing interpreter, and only where installing is possible
   * at all: uv and conda fetch their own interpreters, and a remote machine cannot be installed onto from here.
   */
  val installable: Boolean = false,
  /**
   * This version is not on the machine either, but the *tool* fetches it as part of creating the environment — uv, which
   * downloads whatever `--python` names when it does not find it.
   *
   * Reads the same as [installable] (download icon, "will be downloaded"), and deliberately does not share its flag: the
   * IDE must not run its own Python installer first, because the tool is about to do that job itself.
   */
  val downloadedByTool: Boolean = false,
  /**
   * Only pre-releases of this version exist, such as `3.16.0a1`. The user can pick it, but a plain click of the row
   * builds on the first option that is not a pre-release.
   */
  val preRelease: Boolean = false,
)

/**
 * One concrete interpreter behind an [EvoAddNewOptionDto] — see [EvoAddNewOptionDto.bases].
 *
 * The path is the title because that is what actually tells two installs of the same version apart; the version is
 * already known from the option this belongs to.
 */
@ApiStatus.Internal
@Serializable
data class EvoBasePythonDto(
  /**
   * The interpreter binary for display: home-shortened and, past the row budget, middle-elided the same way a section
   * header's folder path is (`~/.cache/…/conda/Min…/envs/child/bin/python`). A full interpreter path is far wider than
   * a popup row, and widening the row would push the whole popup off the widget.
   */
  val title: @NlsSafe String,
  /** The un-elided form of [title], shown as the row's tooltip. `null` when [title] is already the whole path. */
  val titleTooltip: @NlsSafe String? = null,
  /**
   * The interpreter's version, patch included (`3.15.0`), or null where [title] already states it — a uv row is titled
   * by uv's own identifier (`cpython-3.8.20-macos-aarch64-none`), which carries the version, and repeating it in the
   * right-hand column would say the same thing twice.
   */
  val version: @NlsSafe String? = null,
  /**
   * The icon of the tool this interpreter came from (uv, Homebrew, pyenv, …), which is how the v2 "Add Interpreter"
   * dialog distinguishes them — one glance instead of a word per row. `null` when the tool is unknown, and the frontend
   * then falls back to the plain Python logo.
   */
  val icon: IconId? = null,
  /**
   * What qualifies this interpreter beyond its version and its tool — currently only whether it is free-threaded, which
   * is a property of the build rather than of where it came from and so has no icon of its own. `null` when there is
   * nothing to add.
   */
  val qualifier: @NlsSafe String? = null,
  /** Creation token: this interpreter's binary path, passed back as [EvoRowAction.CreateEnv.token]. */
  val token: @NonNls String,
  /**
   * What to install before this interpreter exists, or null for one already on the machine.
   *
   * A tool that fetches interpreters can offer a build nobody has yet — uv lists every one it could download beside the
   * ones it found — and such a row names the exact build to fetch rather than a version to resolve. The core installs
   * it and builds the environment on what landed; see [EvoRecreateRequestDto.installPythonVersion], which carries the
   * same value for a rebuild.
   */
  val installVersion: @NonNls String? = null,
)

/**
 * What an existing environment may be rebuilt on, and what the rebuild can do — see [EvoLeafDto.recreate].
 *
 * [options] is shaped as the "add new" list is, so the panel the frontend opens is the same panel: one row per Python
 * version, expandable into that version's own installs.
 */
@ApiStatus.Internal
@Serializable
data class EvoRecreateDto(
  val options: List<EvoAddNewOptionDto>,
  /**
   * The tool can fill the rebuilt environment from its lock file or its `pyproject.toml`, so the panel offers that as a
   * choice. `false` leaves the choice out rather than showing one that would do nothing — pip has no lock to read.
   */
  val canSyncPackages: Boolean = false,
)

/**
 * The environment the project uses now, named well enough to rebuild it — see [PyEvoSdkApi.currentEnvironmentRecreate].
 *
 * It carries what a row would have carried: which node's tool does the rebuilding, which environment to destroy, what
 * to call it in the confirmation, and what it may be rebuilt on.
 */
@ApiStatus.Internal
@Serializable
data class EvoCurrentRecreateDto(
  /** The node whose tool owns this environment, and so the node that rebuilds it. */
  val nodeId: @NonNls String,
  /** The ref of the environment to destroy — what [EvoRecreateRequestDto.interpreterRef] wants. */
  val interpreterRef: PyInterpreterRef,
  /** What to call the environment in the confirmation the user sees. */
  val title: @NlsSafe String,
  val recreate: EvoRecreateDto,
)

/** What [PyEvoSdkApi.recreateEnvironment] is asked to do. */
@ApiStatus.Internal
@Serializable
data class EvoRecreateRequestDto(
  /** The ref of the environment to destroy — the value that row's [EvoRowAction.Select] carries. */
  val interpreterRef: PyInterpreterRef,
  /**
   * The base to build on, exactly as the chosen row carried it: an [EvoBasePythonDto.token], or an
   * [EvoAddNewOptionDto.token] when the row stood for a version. What it means is the tool's own business, as it is for
   * [EvoRowAction.CreateEnv.token].
   */
  val baseToken: @NonNls String,
  /** A version this machine does not have: install it first, then build on what landed — see [EvoAddNewOptionDto.installable]. */
  val installPythonVersion: @NonNls String? = null,
  /** Fill the rebuilt environment from the tool's lock or `pyproject.toml`. Ignored where [EvoRecreateDto.canSyncPackages] is false. */
  val syncPackages: Boolean = true,
)

/** Result of [PyEvoSdkApi.loadNode]: sections on success, or a warning/critical error message. */
@ApiStatus.Internal
@Serializable
sealed interface EvoLoadResultDto {
  /**
   * [refreshable] is set by the backend when this tool's last scan was slow (> 5 s): such tools are cached for 10 min
   * and shown with an inline reload icon; fast tools stay uncached (covered by the frontend's short popup-tree cache).
   */
  @Serializable data class Ok(
    val sections: List<EvoSectionDto>,
    val refreshable: Boolean = false,
    val stepDescription: @Nls String? = null,
  ) : EvoLoadResultDto
  /** The tool answered, but has nothing to offer. [toolActions] are what the user can do about it, see [EvoToolActionDto]. */
  @Serializable data class Warning(
    val message: @Nls String,
    val toolActions: List<EvoToolActionDto> = emptyList(),
  ) : EvoLoadResultDto
  @Serializable data class Error(val message: @Nls String) : EvoLoadResultDto
}

/**
 * An action on the tool [tool] that the warning of a node offers, see [EvoLoadResultDto.Warning]. The widget shows it as
 * a row under the message. [targetVersion] is the version that an [Kind.UPGRADE] reaches, when it is known.
 */
@ApiStatus.Internal
@Serializable
data class EvoToolActionDto(val kind: Kind, val tool: FusId, val targetVersion: @NlsSafe String? = null) {
  enum class Kind {
    /** Update the tool to its newest version, as Settings | Python | Package Managers does. */
    UPGRADE,
  }
}

/** Result of [PyEvoSdkApi.selectInterpreter]. */
@ApiStatus.Internal
@Serializable
sealed interface EvoSelectResultDto {
  @Serializable data object Ok : EvoSelectResultDto
  @Serializable data class Error(val message: @Nls String) : EvoSelectResultDto
}
