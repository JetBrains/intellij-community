// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk.add.v2.poetry

import com.jetbrains.python.sdk.ModuleOrProject
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.BaseState
import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.openapi.module.Module
import com.intellij.openapi.observable.properties.ObservableProperty
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.ui.validation.DialogValidationRequestor
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.platform.util.progress.withProgressText
import com.intellij.python.community.impl.poetry.backend.PoetryPyTool
import com.intellij.python.pytools.backend.PyTool
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.bindSelected
import com.jetbrains.python.PyBundle.message
import com.jetbrains.python.errorProcessing.ErrorSink
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.newProjectWizard.collector.PythonNewProjectWizardCollector
import com.jetbrains.python.poetry.PoetryPyProjectTomlPythonVersionsService
import com.jetbrains.python.sdk.add.v2.CustomNewEnvironmentCreator
import com.jetbrains.python.sdk.add.v2.EelOrTarget
import com.jetbrains.python.sdk.add.v2.FileSystem
import com.jetbrains.python.sdk.add.v2.PathHolder
import com.jetbrains.python.sdk.add.v2.PythonInterpreterSelectionMethod.SELECT_EXISTING
import com.jetbrains.python.sdk.add.v2.PythonMutableTargetAddInterpreterModel
import com.jetbrains.python.sdk.add.v2.PythonSupportedEnvironmentManagers.POETRY
import com.jetbrains.python.sdk.add.v2.PythonSupportedEnvironmentManagers.PYTHON
import com.jetbrains.python.sdk.add.v2.ToolValidator
import com.jetbrains.python.sdk.add.v2.ValidatedPath
import com.jetbrains.python.sdk.add.v2.VenvExistenceValidationState.Error
import com.jetbrains.python.sdk.add.v2.VenvExistenceValidationState.Invisible
import com.jetbrains.python.sdk.add.v2.getBasePath
import com.jetbrains.python.sdk.add.v2.getOrInstallBasePython
import com.jetbrains.python.sdk.add.v2.pathHolder
import com.jetbrains.python.sdk.add.v2.successOrNull
import com.jetbrains.python.sdk.baseDir
import com.jetbrains.python.sdk.poetry.configurePoetryEnvironment
import com.jetbrains.python.sdk.poetry.createNewPoetryProject
import com.jetbrains.python.sdk.poetry.createNewPoetrySdk
import com.jetbrains.python.statistics.InterpreterType
import com.jetbrains.python.venvReader.VirtualEnvReader
import io.github.z4kn4fein.semver.toVersionOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isDirectory

internal class EnvironmentCreatorPoetry<P : PathHolder>(
  model: PythonMutableTargetAddInterpreterModel<P>,
  private val module: Module?,
  errorSink: ErrorSink,
) : CustomNewEnvironmentCreator<P>(model, errorSink) {
  override val interpreterType: InterpreterType = InterpreterType.POETRY
  override val pyTool: PyTool = PoetryPyTool.getInstance()
  override val pyToolPresentableName: String = "Poetry"
  override val toolValidator: ToolValidator<P> = model.poetryViewModel.toolValidator
  override val toolExecutable: ObservableProperty<ValidatedPath.Executable<P>?> = model.poetryViewModel.poetryExecutable
  override val toolExecutablePersister: suspend (P) -> Unit = { pathHolder ->
    model.fileSystem.persistCustomToolPath(pathHolder, pyTool)
  }

  /**
   * Whether this machine can hold an in-project `.venv`: an Eel machine can, a legacy target cannot. Poetry creates the
   * in-project environment in the project directory, which is local to the Eel machine only.
   */
  private val inProjectEnvSupported: Boolean = when (model.fileSystem.eelOrTarget) {
    is EelOrTarget.IsEel -> true
    is EelOrTarget.IsTarget -> false
  }

  private val isInProjectEnvFlow = MutableStateFlow(service<PoetryConfigService>().state.isInProjectEnv)
  private val isInProjectEnvProp = propertyGraph.property(isInProjectEnvFlow.value)

  init {
    isInProjectEnvProp.afterChange {
      isInProjectEnvFlow.value = it
      service<PoetryConfigService>().state.isInProjectEnv = it
    }
  }

  override fun setupUI(panel: Panel, validationRequestor: DialogValidationRequestor) {
    super.setupUI(panel, validationRequestor)
    if (inProjectEnvSupported) addInProjectCheckbox(panel)
  }

  override fun onShown(scope: CoroutineScope) {
    super.onShown(scope)

    scope.launch(Dispatchers.IO) {
      val moduleDir = model.getBasePath(module).let { VirtualFileManager.getInstance().findFileByNioPath(it) }

      val project = module?.project
      val validatedInterpreters = if (moduleDir != null && project != null) {
        PoetryPyProjectTomlPythonVersionsService.getInstance(project).validateInterpretersVersions(moduleDir, model.baseInterpreters)
      } else model.baseInterpreters

      withContext(Dispatchers.EDT) {
        basePythonComboBox.initialize(scope, validatedInterpreters)
      }
    }

    scope.launch(Dispatchers.EDT) {
      model.projectPathFlows.projectPathWithDefault
        .combine(isInProjectEnvFlow) { p, i -> Pair(p, i) }
        .collect { (path, isInProjectEnv) ->
          if (!inProjectEnvSupported || !isInProjectEnv) {
            venvExistenceValidationState.set(Invisible)
            return@collect
          }

          val venvPath = path.resolve(VirtualEnvReader.DEFAULT_VIRTUALENV_DIRNAME)

          venvExistenceValidationState.set(
            if (venvPath.exists())
              Error(VirtualEnvReader.DEFAULT_VIRTUALENV_DIRNAME)
            else
              Invisible
          )
        }
    }
  }

  /**
   * Writes a new project with `poetry new`, so that `poetry install` and `uv sync` find a package to build.
   *
   * Poetry 1 has no `--python` option for `poetry new`, and a legacy target cannot reach the temporary directory that
   * [createNewPoetryProject] uses. For both, this writes nothing, and `poetry init` in [setupEnvSdk] writes only
   * `pyproject.toml`.
   */
  override suspend fun createPythonModuleStructure(module: Module, createGitRepository: Boolean): PyResult<Unit> {
    val executable = toolExecutable.get()
                     ?: return PyResult.localizedError(message("sdk.create.custom.poetry.error.poetry.executable.path.is.not.valid"))
    val poetryExecutable = when (val pathHolder = executable.pathHolder.getOr { return it }) {
      is PathHolder.Eel -> pathHolder
      is PathHolder.Target -> return PyResult.success(Unit)
    }
    val poetryVersion = executable.successOrNull?.value?.toVersionOrNull(strict = false)
    if (poetryVersion != null && poetryVersion.major < 2) return PyResult.success(Unit)
    val projectPath = module.baseDir?.toNioPath() ?: return PyResult.success(Unit)

    createNewPoetryProject(
      projectPath = projectPath,
      poetryExecutable = poetryExecutable,
      languageLevel = model.state.baseInterpreter.get()?.pythonInfo?.languageLevel,
    ).getOr { return it }

    val sourceRoot = projectPath.resolve("src")
    val testRoot = projectPath.resolve("tests")
    val (hasSourceRoot, hasTestRoot) = withContext(Dispatchers.IO) { sourceRoot.isDirectory() to testRoot.isDirectory() }
    ModuleRootModificationUtil.updateModel(module) { moduleRootModel ->
      val contentEntry = moduleRootModel.contentEntries.firstOrNull() ?: return@updateModel
      if (hasSourceRoot) contentEntry.addSourceFolder(VfsUtilCore.pathToUrl(sourceRoot.toString()), false)
      if (hasTestRoot) contentEntry.addSourceFolder(VfsUtilCore.pathToUrl(testRoot.toString()), true)
    }
    return PyResult.success(Unit)
  }

  override suspend fun setupEnvSdk(moduleOrProject: ModuleOrProject, moduleBasePath: Path): PyResult<PythonInterpreter> {
    val basePythonBinaryPath = model.getOrInstallBasePython()
                               ?: return PyResult.localizedError(message("python.sdk.provided.path.is.invalid", null))
    val poetryExecutable = model.poetryViewModel.poetryExecutable.get()?.pathHolder?.getOr { return it }
                           ?: return PyResult.localizedError(message("sdk.create.custom.poetry.error.poetry.executable.path.is.not.valid"))

    service<PoetryConfigService>().updateExistingPoetryToml(moduleBasePath, model.fileSystem, poetryExecutable)
    return withProgressText(message("python.sdk.progress.poetry.creating")) {
      createNewPoetrySdk(
        moduleOrProject = moduleOrProject,
        moduleBasePath = moduleBasePath,
        basePythonBinaryPath = basePythonBinaryPath,
        fileSystem = model.fileSystem,
        poetryExecutable = poetryExecutable,
        installPackages = false,
        errorSink = errorSink,
        // The saved choice is shared by all machines, so a target ignores it.
        inProjectEnv = inProjectEnvSupported && isInProjectEnvFlow.value,
        targetPanelExtension = model.state.targetPanelExtension.get(),
      )
    }
  }

  override fun onVenvSelectExisting() {
    PythonNewProjectWizardCollector.logExistingVenvFixUsed()

    if (module != null) {
      model.navigator.navigateTo(newMethod = SELECT_EXISTING, newManager = POETRY)
    }
    else {
      model.navigator.navigateTo(newMethod = SELECT_EXISTING, newManager = PYTHON)
    }
  }

  private fun addInProjectCheckbox(panel: Panel) {
    with(panel) {
      row("") {
        checkBox(message("python.sdk.poetry.dialog.add.new.environment.in.project.checkbox"))
          .bindSelected(isInProjectEnvProp)
      }
    }
  }
}

@Service(Service.Level.APP)
@State(name = "PyPoetrySettings", storages = [Storage("pyPoetrySettings.xml")])
internal class PoetryConfigService :
  SerializablePersistentStateComponent<PoetryConfigService.PyPoetrySettingsState>(PyPoetrySettingsState()) {
  class PyPoetrySettingsState : BaseState() {
    var isInProjectEnv = false
  }

  suspend fun <P : PathHolder> updateExistingPoetryToml(
    moduleBasePath: Path,
    fileSystem: FileSystem<P>,
    poetryExecutable: P?,
  ) {
    val poetryTomlExists = withContext(Dispatchers.IO) {
      moduleBasePath.resolve("poetry.toml").exists()
    }
    if (poetryTomlExists) {
      configurePoetryEnvironment(
        modulePath = moduleBasePath,
        fileSystem = fileSystem,
        poetryExecutable = poetryExecutable,
        "virtualenvs.in-project", state.isInProjectEnv.toString(), "--local",
      )
    }
  }
}
