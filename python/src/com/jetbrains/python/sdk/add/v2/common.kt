// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk.add.v2

import com.intellij.icons.AllIcons
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.notification.NotificationsManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.diagnostic.getOrLogException
import com.intellij.openapi.help.HelpManager
import com.intellij.openapi.module.Module
import com.intellij.openapi.observable.properties.AtomicProperty
import com.intellij.openapi.observable.properties.ObservableProperty
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.ui.validation.DialogValidationRequestor
import com.intellij.openapi.ui.validation.WHEN_PROPERTY_CHANGED
import com.intellij.openapi.ui.validation.and
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.python.community.impl.conda.common.icons.PythonCommunityImplCondaCommonIcons
import com.intellij.python.community.impl.pipenv.common.icons.PythonCommunityImplPipenvCommonIcons
import com.intellij.python.community.impl.poetry.common.icons.PythonCommunityImplPoetryCommonIcons
import com.intellij.python.hatch.common.icons.PythonHatchCommonIcons
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.evolution.ListedEnvironments
import com.intellij.python.sdk.backend.evolution.managedEnvironmentOf
import com.intellij.python.uv.common.icons.PythonUvCommonIcons
import com.intellij.python.community.impl.conda.CondaPyTool
import com.intellij.python.community.impl.pipenv.PipEnvPyTool
import com.intellij.python.community.impl.poetry.backend.PoetryPyTool
import com.intellij.python.hatch.HatchPyTool
import com.intellij.python.pytools.backend.PipPyTool
import com.intellij.python.pytools.backend.PyTool
import com.intellij.python.uv.backend.UvPyTool
import com.intellij.python.venv.common.icons.PythonVenvCommonIcons
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.Row
import com.jetbrains.python.PyBundle.message
import com.jetbrains.python.PythonBinary
import com.jetbrains.python.Result
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.newProject.collector.InterpreterStatisticsInfo
import com.jetbrains.python.parser.icons.PythonParserIcons
import com.jetbrains.python.sdk.LOGGER
import com.jetbrains.python.sdk.ModuleOrProject
import com.jetbrains.python.sdk.createSdkGuessingTypeByPath
import com.jetbrains.python.sdk.findInstalledPython
import com.jetbrains.python.sdk.findPyProject
import com.jetbrains.python.statistics.InterpreterCreationMode
import com.jetbrains.python.statistics.InterpreterTarget
import com.jetbrains.python.statistics.InterpreterType
import com.jetbrains.python.statistics.PythonInterpreterInstallationIdsHolder.Companion.PYTHON_INSTALLATION_INTERRUPTED
import com.jetbrains.python.target.ui.TargetPanelExtension
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import javax.swing.Icon

abstract class PythonAddEnvironment<P : PathHolder>(open val model: PythonAddInterpreterModel<P>) {

  val state: AddInterpreterState<P>
    get() = model.state

  internal val propertyGraph
    get() = model.propertyGraph

  protected abstract val toolExecutable: ObservableProperty<ValidatedPath.Executable<P>?>?
  protected abstract val toolExecutablePersister: suspend (P) -> Unit

  /**
   * Whether the resolved [toolExecutable] should be persisted to the custom-path store when the SDK is
   * created. Default `false`: an auto-detected tool path must NOT be persisted (detection is cached with
   * a TTL instead, so it self-heals when the tool moves). Overridden to `true` only when the value is an
   * explicit user choice (the tool field was browsed/typed) — see [ValidatedPathField.isUserEdited].
   */
  protected open val persistToolExecutableOnSetup: Boolean get() = false

  abstract fun setupUI(panel: Panel, validationRequestor: DialogValidationRequestor)
  abstract fun onShown(scope: CoroutineScope)

  /**
   * Returns created SDK ready to use
   *
   * Error is shown to user. Do not catch all exceptions, only return exceptions valuable to user
   */
  protected abstract suspend fun getOrCreateSdk(moduleOrProject: ModuleOrProject): PyResult<PythonInterpreter>

  /**
   * Creates the interpreter this panel describes, or finds the one that exists. A new SDK gets its module association
   * when it is created.
   *
   * It does not make the interpreter the interpreter of a project. The caller does that with
   * [com.intellij.python.pyproject.model.evolution.setPythonInterpreter].
   */
  @ApiStatus.Internal
  suspend fun setupSdk(moduleOrProject: ModuleOrProject): PyResult<PythonInterpreter> {
    savePathToExecutableToProperties()
    // setPythonInterpreter, which the caller calls next, excludes a virtual environment inside the project.
    return getOrCreateSdk(moduleOrProject)
  }

  /**
   * Persists the user-chosen tool executable to the custom-path store, but only when
   * [persistToolExecutableOnSetup] is `true` (i.e. the user explicitly picked the path). Auto-detected
   * paths are intentionally not persisted.
   */
  protected suspend fun savePathToExecutableToProperties() {
    if (!persistToolExecutableOnSetup) return
    val savingPath = toolExecutable?.get()?.pathHolder?.successOrNull ?: return
    toolExecutablePersister(savingPath)
  }

  /** @see PySdkCreator.createPythonModuleStructure */
  open suspend fun createPythonModuleStructure(module: Module, createGitRepository: Boolean): PyResult<Unit> = Result.success(Unit)

  @ApiStatus.Internal
  abstract fun createStatisticsInfo(target: PythonInterpreterCreationTargets): InterpreterStatisticsInfo
}

abstract class PythonNewEnvironmentCreator<P : PathHolder>(override val model: PythonMutableTargetAddInterpreterModel<P>) :
  PythonAddEnvironment<P>(model) {
  internal val venvExistenceValidationState: AtomicProperty<VenvExistenceValidationState> =
    AtomicProperty(VenvExistenceValidationState.Invisible)

  internal fun Row.venvExistenceValidationAlert(validationRequestor: DialogValidationRequestor, onSelectExisting: () -> Unit) {
    venvExistenceValidationAlert(venvExistenceValidationState, onSelectExisting)
      .align(Align.FILL)
      .validationRequestor(validationRequestor and WHEN_PROPERTY_CHANGED(venvExistenceValidationState))
      .cellValidation { component ->
        addInputRule {
          if (!component.isVisible) {
            return@addInputRule null
          }

          val state = venvExistenceValidationState.get()

          if (state is VenvExistenceValidationState.Error)
            ValidationInfo("")
          else
            null
        }
      }
  }
}

@ApiStatus.Internal
abstract class PythonExistingEnvironmentConfigurator<P : PathHolder>(model: PythonAddInterpreterModel<P>) :
  PythonAddEnvironment<P>(model)


enum class PythonSupportedEnvironmentManagers(
  private val toolOf: () -> PyTool,
  val nameKey: String,
  override val icon: Icon,
  override val sshAutoUploadRequired: Boolean,
  private val isFileSystemSupported: (FileSystem<*>) -> Boolean = { it.isLocal },
) : PythonEnvironmentManager {
  VIRTUALENV({ PipPyTool.getInstance() }, "sdk.create.custom.virtualenv", PythonVenvCommonIcons.VirtualEnv, sshAutoUploadRequired = false, { true }),
  CONDA({ CondaPyTool.getInstance() }, "sdk.create.custom.conda", PythonCommunityImplCondaCommonIcons.Anaconda, sshAutoUploadRequired = false, { true }),
  POETRY({ PoetryPyTool.getInstance() }, "sdk.create.custom.poetry", PythonCommunityImplPoetryCommonIcons.Poetry, sshAutoUploadRequired = true, { true }),
  PIPENV({ PipEnvPyTool.getInstance() }, "sdk.create.custom.pipenv", PythonCommunityImplPipenvCommonIcons.Pipenv, sshAutoUploadRequired = true, { true }),
  UV({ UvPyTool.getInstance() }, "sdk.create.custom.uv", PythonUvCommonIcons.UV, sshAutoUploadRequired = true, { true }),
  HATCH({ HatchPyTool.getInstance() }, "sdk.create.custom.hatch", PythonHatchCommonIcons.Logo, sshAutoUploadRequired = true, { true }),
  PYTHON({ PipPyTool.getInstance() }, "sdk.create.custom.python", PythonParserIcons.PythonFile, sshAutoUploadRequired = false, { true });

  // A getter, because the tools are services and an enum constant is made before the services are there.
  override val tool: PyTool
    get() = toolOf()

  override val displayName: String
    get() = message(nameKey)

  override val order: Int
    get() = ordinal

  override fun supports(fileSystem: FileSystem<*>): Boolean = isFileSystemSupported(fileSystem)
}

enum class PythonInterpreterSelectionMode(val nameKey: String) {
  PROJECT_VENV("sdk.create.type.project.venv"),
  PROJECT_UV("sdk.create.type.project.uv"),
  BASE_CONDA("sdk.create.type.base.conda"),
  CUSTOM("sdk.create.type.custom")
}

enum class PythonInterpreterCreationTargets(val nameKey: String, val icon: Icon) {
  LOCAL_MACHINE("sdk.create.targets.local", AllIcons.Nodes.HomeFolder),
  SSH("", AllIcons.Nodes.HomeFolder),
}

@ApiStatus.Internal
fun PythonInterpreterCreationTargets.toStatisticsField(): InterpreterTarget {
  return when (this) {
    PythonInterpreterCreationTargets.LOCAL_MACHINE -> InterpreterTarget.LOCAL
    else -> throw NotImplementedError("PythonInterpreterCreationTargets added, but not accounted for in statistics")
  }
}


enum class PythonInterpreterSelectionMethod {
  CREATE_NEW, SELECT_EXISTING
}

/** Creates statistics for a custom environment manager. */
@ApiStatus.Internal
fun customEnvironmentStatistics(
  type: InterpreterType,
  target: PythonInterpreterCreationTargets,
  previouslyConfigured: Boolean,
): InterpreterStatisticsInfo = InterpreterStatisticsInfo(
  type = type,
  target = target.toStatisticsField(),
  previouslyConfigured = previouslyConfigured,
  creationMode = InterpreterCreationMode.CUSTOM,
)

/**
 * Installs [installable] and returns the binary of the new Python. The system Python detection finds the binary by the
 * language level of [installable].
 */
internal suspend fun installBasePython(installable: InstallableSelectableInterpreter<*>): kotlin.Result<PythonBinary> {
  // installBinary (reached via InstallablePythonSdk.install) is @RequiresEdt because it drives a
  // modal ProgressManager.Task.WithResult. Callers of installBasePython run on background coroutines
  // (PyV3ProjectBaseGenerator → generateAndGetSdk → setupVirtualenv / getOrInstallBasePython), so
  // hop here instead of pushing the EDT contract onto every caller.
  val installed = withContext(Dispatchers.EDT) {
    installable.installableSdk.install()
  }

  // Logs the failure and rethrows control flow exceptions (cancellation must not show the balloon)
  val python = installed.getOrLogException(LOGGER)?.let { findInstalledPython(installable.pythonInfo.languageLevel) }
  if (python == null) {
    val notification = NotificationGroupManager.getInstance()
      .getNotificationGroup("Python interpreter installation")
      .createNotification(message("python.sdk.installation.balloon.error.message"), NotificationType.ERROR)
      .setDisplayId(PYTHON_INSTALLATION_INTERRUPTED)
    notification.collapseDirection

    notification.addAction(NotificationAction.createSimple(message("python.sdk.installation.balloon.error.action")) {
      notification.expire()
      HelpManager.getInstance().invokeHelp("create.python.interpreter")
    })

    NotificationsManager
      .getNotificationsManager()
      .showNotification(notification, IdeFocusManager.getGlobalInstance().lastFocusedFrame?.project)
    val cause = installed.exceptionOrNull()
                ?: IllegalStateException("No Python of ${installable.pythonInfo.languageLevel} is found after the install")
    return kotlin.Result.failure(cause)
  }
  return kotlin.Result.success(python)
}


/**
 * Builds the interpreter of this Python. With [listedEnvironments], the tool that manages the environment builds it, see
 * [managedEnvironmentOf]. Without them, when no tool claims the environment, or when that tool cannot build it, pip
 * builds it. Only an environment that
 * the user picks needs the search. An environment that the dialog has just made is pip's.
 */
internal suspend fun <P : PathHolder> InterpreterWithPath<P>.setupSdk(
  moduleOrProject: ModuleOrProject,
  fileSystem: FileSystem<P>,
  targetPanelExtension: TargetPanelExtension?,
  listedEnvironments: (suspend () -> ListedEnvironments)? = null,
): PyResult<PythonInterpreter> {
  when (this) {
    is ExistingSelectableInterpreter -> return PyResult.success(pythonInterpreterWrapper.pythonInterpreter)
    is DetectedSelectableInterpreter, is ManuallyAddedSelectableInterpreter -> Unit
  }

  val pythonBinary = (homePath as? PathHolder.Eel)?.path
  if (pythonBinary != null) {
    val pyProject = moduleOrProject.findPyProject()
    val managed = (fileSystem as? FileSystemWithEel)?.let { eelFileSystem ->
      if (pyProject == null || listedEnvironments == null) null
      else managedEnvironmentOf(pyProject, pythonBinary, eelFileSystem, listedEnvironments)
    }
    if (managed != null) {
      val byTool = fileSystem.addInterpreterByEnvRef(moduleOrProject, managed.tool, managed.envRef)
      byTool?.successOrNull?.let { return PyResult.success(it) }
      byTool?.errorOrNull?.let { LOGGER.info("${managed.tool.fusId.value} cannot build the environment of $pythonBinary, so pip builds it: ${it.message}") }
    }
    fileSystem.addInterpreterByBinary(moduleOrProject, PipPyTool.getInstance(), pythonBinary)?.let { return it }
  }
  // Do our best to guess the flavor
  return createSdkGuessingTypeByPath(homePath, fileSystem, moduleOrProject, targetPanelExtension)
}


