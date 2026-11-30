package com.jetbrains.python.uv.sdk.evolution

import com.intellij.python.sdk.common.PyInterpreterRef
import com.intellij.python.sdk.backend.evolution.PyEvoEnvironmentProvider
import com.intellij.python.community.common.tools.ToolId
import com.intellij.python.pyproject.PY_PROJECT_TOML
import com.intellij.python.pytools.backend.PyTool
import com.intellij.python.sdk.backend.PySdkBundle
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.evolution.DiscoveredVenv
import com.intellij.python.sdk.backend.evolution.EvoRecreateSpec
import com.intellij.python.sdk.backend.evolution.EvoToolContext
import com.intellij.python.sdk.backend.evolution.envExistsError
import com.intellij.python.sdk.backend.evolution.firstFreeVenvDir
import com.intellij.python.sdk.backend.evolution.listEntryNames
import com.intellij.python.sdk.backend.evolution.resolveNewVenvDir
import com.intellij.python.sdk.backend.evolution.toInProjectAndOtherSections
import com.intellij.python.sdk.backend.evolution.toolMissing
import com.intellij.python.sdk.common.EvoRowAction
import com.intellij.python.sdk.common.evolution.EvoAddNewDto
import com.intellij.python.sdk.common.evolution.EvoAddNewOptionDto
import com.intellij.python.sdk.common.evolution.EvoLeafDto
import com.intellij.python.sdk.common.evolution.EvoLoadResultDto
import com.intellij.python.sdk.common.evolution.EvoRecreateDto
import com.intellij.python.sdk.common.evolution.EvoSectionDto
import com.intellij.python.sdk.common.evolution.EvoToolActionDto
import com.intellij.python.uv.backend.PyUvBundle
import com.intellij.python.uv.backend.UvPyTool
import com.intellij.python.uv.backend.UvSystemPythonService
import com.intellij.python.uv.backend.UnmetUvVersion
import com.intellij.python.uv.backend.unmetRequiredUvVersion
import com.intellij.python.uv.backend.cli.uv.UvPythonEntry
import com.intellij.python.uv.common.UV_TOOL_ID
import com.intellij.python.uv.common.icons.PythonUvCommonIcons
import com.jetbrains.python.Result
import com.jetbrains.python.errorProcessing.PyError
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.getOrNull
import com.jetbrains.python.packaging.PyVersionSpecifiers
import com.jetbrains.python.sdk.add.v2.PathHolder
import com.jetbrains.python.sdk.evolution.requiresPython
import com.jetbrains.python.sdk.uv.detectUvMode
import com.jetbrains.python.sdk.uv.setupNewUvSdkAndEnv
import io.github.z4kn4fein.semver.Version
import io.github.z4kn4fein.semver.VersionFormatException
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.pathString

private const val VERSIONS_KEY: String = "uv.supportedPythonVersions"

internal class UvEvoEnvironmentProvider : PyEvoEnvironmentProvider {
  override val tool: PyTool get() = UvPyTool.getInstance()
  override val label: String get() = PySdkBundle.message("evolution.node.label.uv")
  override val icon get() = PythonUvCommonIcons.UV
  override val toolId: ToolId get() = UV_TOOL_ID

  /**
   * `uv venv` writes its own version into the environment's `pyvenv.cfg`, which is what lets every node say that uv made
   * it. uv is the only one of the tools here that leaves such a mark.
   */
  override val pyvenvMarker: String get() = "uv"

  override val stepDescription: String get() = PySdkBundle.message("evolution.node.step.uv")

  /**
   * Every virtualenv the discovery found, and the project's own `.venv` whether or not it exists yet.
   *
   * No separate "add new" row: `.venv` is where uv puts an environment, so the row naming it is also the one place to
   * make it — offered as a Python picker by [decorate] when there is nothing there yet. A row for the environment the
   * project is going to have reads better than a row for the act of adding one, and it is the same row afterwards.
   */
  override suspend fun loadSections(context: EvoToolContext, discovered: List<DiscoveredVenv>): EvoLoadResultDto {
    return EvoLoadResultDto.Ok(discovered.toInProjectAndOtherSections(
      owner = this,
      pyProject = context.workspace.pyProject,
      icon = icon,
      label = PySdkBundle.message("evolution.section.in.project"),
    ))
  }

  /**
   * Creates a new uv env in the folder the add-new row named; `token` is the chosen Python version as `major.minor`
   * ("" = uv's default), which is all `uv venv --python` is given — see [supportedPythonVersions].
   */
  override suspend fun createSdkForNewEnv(context: EvoToolContext, ref: EvoRowAction.CreateEnv): PyResult<PythonInterpreter> {
    val uvExecutable = executableOrNull(context.fileSystem) ?: return toolMissing()
    val venvDir = context.resolveNewVenvDir(ref)
    if (venvDir.exists()) return envExistsError(venvDir.fileName.toString())
    val version = parseVersion(ref.token).getOr { return it }
    val baseDir = context.workspace.baseDir
    return setupNewUvSdkAndEnv(
      moduleOrProject = context.workspace.moduleOrProject,
      uvExecutable = uvExecutable,
      workingDir = baseDir,
      venvPath = PathHolder.Eel(venvDir),
      fileSystem = context.fileSystem,
      version = version,
      errorSink = context.errorSink,
      mode = detectUvMode(baseDir),
    )
  }

  /**
   * The version this token names, or `null` for the blank token meaning uv's own default Python.
   *
   * The token is a version this provider itself serialized, so a malformed one is a bug in the round-trip rather than
   * bad user input — say so instead of silently falling back to uv's default Python.
   */
  private fun parseVersion(token: String): PyResult<Version?> {
    val trimmed = token.takeIf { it.isNotBlank() } ?: return PyResult.success(null)
    return try {
      PyResult.success(Version.parse(trimmed, strict = false))
    }
    catch (e: VersionFormatException) {
      PyResult.localizedError(PySdkBundle.message("evolution.error.bad.python.version", trimmed, e.message ?: ""))
    }
  }

  /**
   * Every uv environment here may be rebuilt, on the same versions the add-new row offers.
   *
   * The version list is the one [addNewEnvSpec] already memoized for this request, so offering the rebuild costs no
   * further uv call. There is nothing per-row to weigh: a uv environment is an ordinary virtualenv, and uv fetches
   * whatever interpreter it is asked for.
   */
  override suspend fun recreateSpecFor(context: EvoToolContext, leaf: EvoLeafDto): EvoRecreateDto? {
    val versions = context.cached(VERSIONS_KEY) { supportedPythonVersions(context) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return null
    // Without a `pyproject.toml` there is no project for `uv sync` to read, so the rebuilt env can only come back empty.
    return EvoRecreateDto(options = versions, canSyncPackages = context.workspace.baseDir.resolve(PY_PROJECT_TOML).exists())
  }

  /**
   * Rebuilds the environment in place with `uv venv --clear`.
   *
   * uv empties the directory rather than removing and remaking it, so this is one step and not a delete followed by a
   * create. That suits the rule the widget works to: a failure leaves the folder standing and broken, and says so,
   * instead of leaving the project with nothing where an environment used to be.
   */
  override suspend fun recreateEnv(context: EvoToolContext, ref: PyInterpreterRef, spec: EvoRecreateSpec): PyResult<PythonInterpreter> {
    val uvExecutable = executableOrNull(context.fileSystem) ?: return toolMissing()
    val envDir = envDirectory(context.workspace.pyProject, ref.envRef, context.fileSystem) ?: return PyResult.localizedError(PySdkBundle.message("evolution.error.env.not.found", ref.envRef))
    val version = parseVersion(spec.baseToken).getOr { return it }
    val baseDir = context.workspace.baseDir
    return setupNewUvSdkAndEnv(
      moduleOrProject = context.workspace.moduleOrProject,
      uvExecutable = uvExecutable,
      workingDir = baseDir,
      venvPath = PathHolder.Eel(envDir),
      fileSystem = context.fileSystem,
      version = version,
      errorSink = context.errorSink,
      mode = detectUvMode(baseDir),
      overrideExistingEnv = true,
      sync = spec.syncPackages,
    )
  }

  /**
   * The env folder is created inside the section's containing directory, named by the first free `.venv{X}` there and
   * editable.
   *
   * Taken names are *every* existing entry in that directory, not only virtualenvs: any file or folder of the same name
   * would block creating the env there, so the name field has to reject all of them.
   */
  override suspend fun addNewEnvSpec(context: EvoToolContext, section: EvoSectionDto): EvoAddNewDto? {
    // Probed once per request, not once per section: a node with several folders offers the same versions in each.
    val versions = context.cached(VERSIONS_KEY) { supportedPythonVersions(context) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return null
    val container = section.addNewFolderPath?.let { Path.of(it) } ?: context.workspace.baseDir
    val taken = listEntryNames(container)
    return EvoAddNewDto(
      name = firstFreeVenvDir(container).fileName.toString(),
      path = container.pathString,
      options = versions,
      nameEditable = true,
      takenNames = taken,
    )
  }

  /**
   * The Python versions uv itself offers, filtered by the project's `requires-python`, newest first.
   *
   * Read from `uv python list --output-format json` (see [UvPythonEntry]) rather than from uv's table, so a version the
   * machine does not have is recognizable as one uv would fetch instead of looking like one already here.
   *
   * Entries are grouped down to `major.minor` because that is the granularity uv is actually asked for:
   * `UvLowLevel.initializeEnvironment` passes `--python <major>.<minor>`, so within one such group the choice of build is
   * uv's to make, not the user's.
   *
   * A failure carries the error of uv, see [UvSystemPythonService.listEntries].
   */
  private suspend fun supportedPythonVersions(context: EvoToolContext): PyResult<List<EvoAddNewOptionDto>> {
    val baseDir = context.workspace.baseDir
    // The listing every node shares, taken once per project — see [UvSystemPythonService]. This node used to ask uv
    // again with the project's `requires-python` as uv's own positional request, which cost a second scan of the
    // machine for a list the first one already held.
    val entries = UvSystemPythonService.listEntries(context.fileSystem, baseDir).getOr { return it }
    // So the constraint is applied here instead. `PyVersionSpecifiers` is what the widget filters with everywhere else,
    // and it reads a Poetry-style caret that uv rejects outright — so a `requires-python = "^3.13"` now lists the
    // versions it means rather than nothing. uv still refuses that constraint itself when it comes to `uv sync`.
    val accepts = PyVersionSpecifiers(requiresPython(baseDir) ?: "")
    return PyResult.success(entries
      .filter { accepts.isValid(it.versionParts.languageLevel) }
      .groupBy { it.versionParts.major to it.versionParts.minor }
      .entries
      .sortedWith(compareByDescending<Map.Entry<Pair<Int, Int>, List<UvPythonEntry>>> { it.key.first }
                    .thenByDescending { it.key.second })
      .map { (_, group) -> group.toOption() })
  }

  /**
   * Turns "uv named no interpreter" into the node's warning, since nothing can be created from an empty list — saying so
   * up front beats an "add new environment" row that would only fail once clicked.
   *
   * The warning deliberately does not claim a cause. uv answers an empty list both for a constraint nothing satisfies
   * (`3.16`, which does not exist yet) and for one it cannot parse (a Poetry-style `^3.13`, which also fails `uv sync`),
   * and the two are indistinguishable from here: uv reports both as success with no rows.
   *
   * Where uv did name some, the not-yet-created `.venv` row becomes a picker over them, the way hatch offers the
   * interpreters a declared environment admits — the row is then both the environment and the way to make it.
   *
   * Runs off one per-request cache, so this costs no extra uv call however many rows it touches.
   *
   * A uv that fails to list gives its own error as the warning, see [uvListFailureWarning].
   */
  override suspend fun decorate(context: EvoToolContext, result: EvoLoadResultDto): EvoLoadResultDto {
    if (result !is EvoLoadResultDto.Ok) return result
    val versions = when (val listed = context.cached(VERSIONS_KEY) { supportedPythonVersions(context) }) {
      is Result.Failure -> return uvListFailureWarning(listed.error, unmetRequiredUvVersion(context.fileSystem, context.workspace.baseDir))
      is Result.Success -> listed.result
    }
    if (versions.isEmpty()) {
      val requiresPython = requiresPython(context.workspace.baseDir)
      return EvoLoadResultDto.Warning(
        if (requiresPython == null) PyUvBundle.message("evolution.uv.no.pythons")
        else PyUvBundle.message("evolution.uv.no.pythons.for.requires", requiresPython)
      )
    }
    return result.copy(sections = result.sections.map { section ->
      section.copy(leaves = section.leaves.map { leaf ->
        if (leaf.action is EvoRowAction.CreateEnv) leaf.copy(createVersions = versions) else leaf
      })
    })
  }
}

/**
 * The warning of the uv node when uv fails to list the Pythons. It carries the error of uv. When the installed uv does
 * not meet the `required-version` of the project, see [UnmetUvVersion], it offers to update uv, but only when the update
 * reaches a version that meets the constraint. An update cannot help a project that asks for an older uv.
 *
 * It offers no other uv executable: the path of a tool is set for the whole machine, so a uv chosen for one project
 * would apply to every other project too.
 */
internal fun uvListFailureWarning(error: PyError, unmet: UnmetUvVersion?): EvoLoadResultDto.Warning {
  val update = unmet?.updateTarget?.let {
    EvoToolActionDto(EvoToolActionDto.Kind.UPGRADE, UvPyTool.getInstance().fusId, targetVersion = it)
  }
  return EvoLoadResultDto.Warning(PyUvBundle.message("evolution.uv.list.failed", error.message), listOfNotNull(update))
}

/** All the interpreters uv listed for one `major.minor`, as the single option that version amounts to. */
private fun List<UvPythonEntry>.toOption(): EvoAddNewOptionDto {
  val level = first().versionParts.languageLevel
  return EvoAddNewOptionDto(
    title = level,
    // Not the full `3.14.5`: only major.minor survives into `uv venv --python`, so pinning a patch here would promise
    // a precision the create step drops. See `UvLowLevel.initializeEnvironment`.
    token = level,
    // uv fetches what it cannot find, so a version with nothing installed at all is a download — but one uv performs
    // itself, which is why this is not `installable` (that would run the IDE's own Python installer first, to no purpose).
    downloadedByTool = none { it.path != null },
    preRelease = all { it.isPreRelease },
  )
}
