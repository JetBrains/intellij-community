// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.pipenv.sdk.evolution

import com.intellij.python.sdk.backend.PySdkBundle
import com.intellij.python.sdk.backend.evolution.PyEvoEnvironmentProvider
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.python.community.common.tools.ToolId
import com.intellij.python.community.impl.pipenv.PipEnvPyTool
import com.intellij.python.community.impl.pipenv.common.icons.PythonCommunityImplPipenvCommonIcons
import com.intellij.python.pytools.backend.PyTool
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.evolution.DiscoveredVenv
import com.intellij.python.sdk.backend.evolution.EvoPyProject
import com.intellij.python.sdk.backend.evolution.EvoToolContext
import com.intellij.python.sdk.backend.evolution.evoEnvLeaf
import com.intellij.python.sdk.backend.evolution.toDisplayPath
import com.intellij.python.sdk.backend.evolution.toLeaf
import com.intellij.python.sdk.backend.evolution.toSectionLabel
import com.intellij.python.sdk.backend.evolution.toolMissing
import com.intellij.python.sdk.common.evolution.EvoAddNewDto
import com.intellij.python.sdk.common.evolution.EvoLoadResultDto
import com.intellij.python.sdk.common.evolution.EvoSectionDto
import com.intellij.python.sdk.common.EvoRowAction
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.sdk.add.v2.PathHolder
import com.jetbrains.python.sdk.configuration.PIPENV_TOOL_ID
import com.intellij.python.sdk.backend.resolvePythonBinary
import com.jetbrains.python.sdk.add.v2.FileSystemWithEel
import com.jetbrains.python.sdk.pipenv.pipfileRequiresPython
import com.jetbrains.python.sdk.pipenv.setupPipEnvSdkWithProgressReport
import com.intellij.python.sdk.backend.evolution.envNotFound
import com.intellij.python.sdk.common.PyEnvRef
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.sdk.add.v2.FileSystem
import com.jetbrains.python.sdk.pipenv.PIPENV_DEFAULT_ENV_REF
import com.jetbrains.python.sdk.pipenv.pipenvEnvRefOf
import com.jetbrains.python.sdk.pipenv.pipenvEnvRootOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Path
import kotlin.io.path.name

/**
 * Contributes the "Pipenv" node.
 *
 * Pipenv keeps exactly **one** environment per project, so this node holds one row and no more. That is the difference
 * from poetry, which keeps a cache environment per Python version and therefore offers a row per version. Pipenv also
 * decides *where* that environment goes on its own: an in-project `.venv` when the project already has one, else
 * `$WORKON_HOME` (`~/.local/share/virtualenvs` by default). Neither the location nor the name is a user choice, since
 * pipenv derives the name from a hash of the project path.
 *
 * The environment is therefore normally outside the project, which is why the central discovery never finds it and no
 * other node can show it. Asking pipenv is the only way to know it exists.
 *
 * The node claims no [pyvenvMarker]: pipenv writes only `virtualenv` into `pyvenv.cfg`, which poetry, hatch and the
 * `virtualenv` package write too. Claiming it would attribute another tool's environment to pipenv.
 */
internal class PipenvEvoEnvironmentProvider : PyEvoEnvironmentProvider {
  override val tool: PyTool get() = PipEnvPyTool.getInstance()
  override val label: String get() = PySdkBundle.message("evolution.node.label.pipenv")
  override val icon get() = PythonCommunityImplPipenvCommonIcons.Pipenv
  override val toolId: ToolId get() = PIPENV_TOOL_ID

  override suspend fun loadSections(context: EvoToolContext, discovered: List<DiscoveredVenv>): EvoLoadResultDto {
    val projectDir = context.workspace.baseDir
    val envRoot = pipenvEnvRootOf(context.fileSystem, projectDir)?.path
                  // Nothing to adopt: offer to create the one environment pipenv allows. The section carries no label
                  // because only pipenv knows where the environment will go, and a guessed heading would be wrong as
                  // often as it is right. `addNewEnvSpec` supplies the base-Python choice.
                  ?: return EvoLoadResultDto.Ok(listOf(EvoSectionDto(label = null, leaves = emptyList(), addNew = true)))

    // An in-project `.venv` was found by the central discovery, so build its row through [toLeaf] — the same route pip
    // and poetry take. That applies the one marker any tool claims: a `.venv` uv created is drawn with uv's icon and
    // disabled here, so pipenv never wraps a uv-managed environment in a pipenv SDK. It also brings the `pyvenv.cfg`
    // version for free.
    //
    // A cache environment is outside the project and so is absent from [discovered], leaving nothing to classify. It is
    // pipenv's own by construction, since pipenv created it under `$WORKON_HOME`; the frontend resolves its version on
    // hover.
    val leaf = discovered.firstOrNull { it.venvRoot == envRoot }?.toLeaf(this, context.workspace.pyProject)
               ?: envRoot.resolvePythonBinary().let { binary ->
                 evoEnvLeaf(title = envRoot.name, pythonBinary = binary, envRef = binary?.let { envRefOf(context.workspace.pyProject, it) })
               }
    val containingFolder = envRoot.parent
    // No "add new" beside it: a second pipenv environment for one project cannot exist.
    return EvoLoadResultDto.Ok(listOf(EvoSectionDto(
      label = containingFolder?.toSectionLabel(),
      labelTooltip = containingFolder?.toDisplayPath(),
      leaves = listOf(leaf),
    )))
  }

  /** An environment outside the project gets [PIPENV_DEFAULT_ENV_REF], see [pipenvEnvRefOf]. */
  override fun envRefOf(pyProject: PyProject, pythonBinary: Path): PyEnvRef =
    pipenvEnvRefOf(PathHolder.Eel(pythonBinary))?.let(::PyEnvRef) ?: super.envRefOf(pyProject, pythonBinary)

  /**
   * The interpreter of the environment that `pipenv --venv` names for [PIPENV_DEFAULT_ENV_REF]. Any other env ref is a
   * path: the `.venv` of the project, or the absolute path that an older entry has.
   */
  override suspend fun <P : PathHolder> pythonBinaryOf(pyProject: PyProject, envRef: PyEnvRef, fileSystem: FileSystem<P>): PyResult<P> {
    if (envRef.value != PIPENV_DEFAULT_ENV_REF) return super.pythonBinaryOf(pyProject, envRef, fileSystem)
    val envRoot = pipenvEnvRootOf(fileSystem, pyProject.baseDir) ?: return envNotFound(envRef)
    return withContext(Dispatchers.IO) { fileSystem.resolvePythonBinary(envRoot) }?.let { PyResult.success(it) } ?: envNotFound(envRef)
  }

  override suspend fun envDirectory(pyProject: PyProject, envRef: PyEnvRef, fileSystem: FileSystemWithEel): Path? =
    if (envRef.value == PIPENV_DEFAULT_ENV_REF) pipenvEnvRootOf(fileSystem, pyProject.baseDir)?.path
    else super.envDirectory(pyProject, envRef, fileSystem)

  /**
   * Creates the project's pipenv environment from the base Python in `token`, then assigns its SDK.
   *
   * `folder` and `name` are unused: pipenv chooses both the location and the name itself — see [addNewEnvSpec].
   * Packages are not installed, matching the other nodes: the user asked for an interpreter, not for a sync.
   */
  override suspend fun createSdkForNewEnv(context: EvoToolContext, ref: EvoRowAction.CreateEnv): PyResult<PythonInterpreter> {
    val pipenvExecutable = executableOrNull(context.fileSystem) ?: return toolMissing()
    return setupPipEnvSdkWithProgressReport(
      moduleOrProject = context.workspace.moduleOrProject,
      moduleBasePath = context.workspace.baseDir,
      basePythonBinaryPath = PathHolder.Eel(Path.of(ref.token)),
      fileSystem = context.fileSystem,
      pipenvExecutable = pipenvExecutable,
      installPackages = false,
    )
  }

  /**
   * The base-Python choice for pipenv's single environment. The name is not editable, and neither the name nor the path
   * reaches pipenv: it names the environment after a hash of the project path, and places it where its own rules say.
   * The project directory name is passed as a readable stand-in only.
   *
   * The versions are narrowed to what the `Pipfile` declares, which is the same rule the other nodes follow against
   * `pyproject.toml`'s `requires-python` — only the file differs, because the `Pipfile` is what pipenv reads. A
   * `[requires] python_version` is a real input: `pipenv install` with no `--python` picks the interpreter from it.
   */
  override suspend fun addNewEnvSpec(context: EvoToolContext, section: EvoSectionDto): EvoAddNewDto? {
    val options = context.systemPythonOptions(pipfileRequiresPython(context.workspace.baseDir))
                    .takeIf { it.isNotEmpty() } ?: return null
    val baseDir = context.workspace.baseDir
    return EvoAddNewDto(
      name = baseDir.fileName?.toString() ?: label,
      path = "",
      options = options,
      nameEditable = false,
    )
  }
}
