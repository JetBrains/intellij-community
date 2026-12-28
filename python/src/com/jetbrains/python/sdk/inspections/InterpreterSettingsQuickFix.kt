// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk.inspections

import com.intellij.codeInspection.LocalQuickFix
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.ide.DataManager
import com.intellij.ide.actions.ShowSettingsUtilImpl
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.application.readAction
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.diagnostic.trace
import com.intellij.openapi.module.Module
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.use
import com.intellij.openapi.vfs.newvfs.RefreshQueue
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.eel.provider.toEelApi
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.psi.PsiFile
import com.intellij.python.pyproject.model.api.CreateSdkNotFilesResult
import com.intellij.python.pyproject.model.api.InterpreterConfigurationError
import com.intellij.python.pyproject.model.api.InterpreterConfigurationResult
import com.intellij.python.pyproject.model.api.ModuleSdkState
import com.intellij.python.pyproject.model.api.autoConfigureSdkDoNotCreateFiles
import com.intellij.python.pyproject.model.api.getModuleSdkState
import com.intellij.python.pyproject.model.evolution.EvoPyProjectModel
import com.intellij.python.pyproject.model.evolution.setPythonInterpreter
import com.intellij.python.pyproject.statistics.PyProjectTomlCollector
import com.intellij.python.pytools.backend.PyTool
import com.intellij.python.pytools.backend.performToolInstallation
import com.intellij.python.sdk.backend.PySdkBundle
import com.intellij.python.sdk.common.PACKAGE_MANAGERS_CONFIGURABLE_ID
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.DropDownLink
import com.intellij.util.PlatformUtils
import com.jetbrains.python.PyBundle
import com.jetbrains.python.configuration.interpreter.PyWorkspaceStructureConfigurable
import com.jetbrains.python.errorProcessing.ErrorSink
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.errorProcessing.emit
import com.jetbrains.python.impl.getToolRootPyProject
import com.jetbrains.python.project.PyProject.Companion.asPyProject
import com.jetbrains.python.project.asPyProjectCandidate
import com.jetbrains.python.project.asPyProjectOrCandidate
import com.jetbrains.python.project.contentRoots
import com.jetbrains.python.sdk.ModuleOrProject
import com.jetbrains.python.sdk.configuration.CreateInterpreterInfo
import com.jetbrains.python.sdk.configuration.CreateSdkInfoWithTool
import com.jetbrains.python.sdk.configuration.getInterpreterCreator
import com.jetbrains.python.sdk.configuration.suppressors.suppressTipAndInspectionsFor
import com.jetbrains.python.sdk.createAddInterpreterActionGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls

/**
 * Executor that accepts at most one concurrent task.
 * While a task is running, subsequent submissions are discarded.
 */
@ApiStatus.Internal
interface BusyGuardExecutor {
  /**
   * Reflects whether an action is currently being executed.
   * Can be used to update UI accordingly (e.g., replacing action links with a progress indicator).
   */
  val isBusy: StateFlow<Boolean>

  /**
   * Submits an action for execution.
   * If another action is already in progress, the submission is silently discarded.
   */
  fun execute(action: suspend () -> Unit)
}

/**
 * Provides an [ActionLink] for the "no Python interpreter" editor notification banner.
 *
 * Implementations are discovered asynchronously by [PyAsyncFileInspectionRunner]
 * and rendered inside [PyInterpreterNotificationProvider].
 * Long-running work (SDK creation, tool installation) must be submitted through the supplied [BusyGuardExecutor]
 * so that all notification panels share the same busy state.
 *
 * **WARNING:** Implementations must NOT hold strong references to [Module] or [Project] in their fields.
 * Instances are cached by [PyAsyncFileInspectionRunner] with the Module as a weak key.
 * A strong reference from the fix back to the Module prevents the weak key from being collected,
 * causing a project leak after the project is closed. Use the [module] and [project] parameters
 * passed to [createActionLink] instead.
 */
@ApiStatus.Internal
interface InterpreterFix {
  /** Why the IDE cannot set up the interpreter itself, for the text of the notification, or `null`. */
  val problem: @Nls String? get() = null

  fun createActionLink(
    module: Module,
    project: Project,
    psiFile: PsiFile,
    executor: BusyGuardExecutor,
  ): ActionLink
}

@ApiStatus.Internal
class InterpreterSettingsQuickFix(private val myModule: Module?) : LocalQuickFix {
  override fun getFamilyName(): String = if (PlatformUtils.isPyCharm())
    PyBundle.message("python.sdk.interpreter.settings")
  else
    PyBundle.message("python.sdk.configure.python.interpreter")

  override fun startInWriteAction(): Boolean = false

  override fun applyFix(project: Project, descriptor: ProblemDescriptor) {
    showPythonInterpreterSettings(project, myModule)
  }

  companion object {
    /** Opens the Workspace page, where each module of a Python project sets its interpreter, with [module] selected. */
    fun showPythonInterpreterSettings(project: Project, module: Module?) {
      ShowSettingsUtil.getInstance().showSettingsDialog(project, PyWorkspaceStructureConfigurable::class.java) { configurable ->
        module?.let(configurable::selectModule)
      }
    }
  }
}

@ApiStatus.Internal
fun createInterpreterCacheLoader(): suspend (Module) -> InspectionRunnerResult = { module ->
  val fixes = when (val r = module.getQuickFixBySdkSuggestion()) {
    is FindQuickFixResult.SdkAppliedAutomatically -> emptyList()
    is FindQuickFixResult.ShowUserFix -> buildList {
      r.fix?.let { add(it) }
      add(ConfigureInterpreterFix())
    }
  }
  InspectionRunnerResult(fixes, shouldCache = true)
}

private class ConfigureInterpreterFix : InterpreterFix {
  override fun createActionLink(module: Module, project: Project, psiFile: PsiFile, executor: BusyGuardExecutor): ActionLink {
    return DropDownLink(PyBundle.message("sdk.create.type.custom")) {
      val context = DataManager.getInstance().getDataContext(it)
      createAddInterpreterPopup(module, context)
    }
  }

  companion object {
    fun createAddInterpreterPopup(module: Module, context: DataContext): JBPopup {
      return JBPopupFactory.getInstance().createActionGroupPopup(
        null,
        createAddInterpreterActionGroup(ModuleOrProject.ModuleAndProject(module)) { },
        context,
        JBPopupFactory.ActionSelectionAid.SPEEDSEARCH,
        false,
      )
    }
  }
}

/**
 * Creates the environment [myCreateSdkInfo] describes, for [myModule].
 *
 * [myModule] is the module the option was computed for, not the module of the file the banner is shown on. For a
 * workspace member the two differ: `toQuickFix` walks to the workspace root, so the option belongs to the root, and
 * running it against the member built a second environment in the member's own directory (PY-92193). The tool
 * installation fix beside this one already binds its module the same way.
 */
private class UseProvidedInterpreterFix(
  private val myModule: Module,
  private val myCreateSdkInfo: CreateSdkInfoWithTool,
) : InterpreterFix {
  override fun createActionLink(module: Module, project: Project, psiFile: PsiFile, executor: BusyGuardExecutor): ActionLink {
    return ActionLink(myCreateSdkInfo.createSdkInfo.intentionName) {
      executor.execute {
        val tool = myCreateSdkInfo.configurator.tool.fusId
        PyProjectTomlCollector.sdkCreatedFromNotification(tool)
        val lifetime = suppressTipAndInspectionsFor(myModule, tool.value)
        withBackgroundProgress(project, myCreateSdkInfo.createSdkInfo.intentionName, false) {
          lifetime.use { setSdkUsingCreateSdkInfo(myModule, myCreateSdkInfo) }
        }
        val pyProject = myModule.asPyProjectOrCandidate()
        val contentRoots = readAction { pyProject?.contentRoots.orEmpty() }
        RefreshQueue.getInstance().refresh(recursive = false, files = contentRoots)
      }
    }
  }
}

private class SuggestToolInstallationFix(
  private val myModule: Module,
  private val myCreateInterpreterInfo: CreateInterpreterInfo.WillInstallTool,
) : InterpreterFix {
  override fun createActionLink(module: Module, project: Project, psiFile: PsiFile, executor: BusyGuardExecutor): ActionLink {
    return ActionLink(myCreateInterpreterInfo.intentionName) {
      val pyTool = PyTool.findByPackageName(myCreateInterpreterInfo.toolToInstall) ?: return@ActionLink
      executor.execute {
        val lifetime = suppressTipAndInspectionsFor(myModule, myCreateInterpreterInfo.toolToInstall)
        withBackgroundProgress(project, myCreateInterpreterInfo.intentionName, false) {
          lifetime.use {
            val eel = project.getEelDescriptor().toEelApi()
            pyTool.performToolInstallation(eel).mapSuccess(myCreateInterpreterInfo.pathPersister).errorOrNull?.also {
              ErrorSink().emit(it, project)
            }
          }
        }
      }
    }
  }
}

/** Opens the settings page where the user can choose another executable for a tool that does not start. */
private class ConfigureBrokenToolFix(private val brokenTool: CreateInterpreterInfo.BrokenTool) : InterpreterFix {
  override val problem: @Nls String get() = brokenTool.reason

  override fun createActionLink(module: Module, project: Project, psiFile: PsiFile, executor: BusyGuardExecutor): ActionLink =
    ActionLink(brokenTool.intentionName) {
      ShowSettingsUtilImpl.showSettingsDialog(project, PACKAGE_MANAGERS_CONFIGURABLE_ID, null)
    }
}

private suspend fun Module.getQuickFixBySdkSuggestion(): FindQuickFixResult {
  // The snapshot does not wait for the JPS model, so a module with an interpreter gets its answer while the project opens.
  if (EvoPyProjectModel.getInstance(project).snapshot().forModule(this)?.interpreter != null) return FindQuickFixResult.SdkAppliedAutomatically
  // The configuration below can write the interpreter of the module. `asPyProject` waits for the JPS model first, because
  // the synchronization with it replaces the module.
  // A module that is not a Python project has no suggestion, but it still needs an interpreter.
  val pyProject = asPyProject() ?: return FindQuickFixResult.ShowUserFix(null)
  val instruction = when (val r = pyProject.getModuleSdkState()) {
    is ModuleSdkState.HasSdk -> return FindQuickFixResult.SdkAppliedAutomatically
    is ModuleSdkState.NoSdk -> r.sdkConfigInstruction
    // The module names an interpreter whose environment is gone: install its tool, or make the environment again.
    is ModuleSdkState.Unavailable -> r.sdkConfigInstruction
  }
  return instruction?.let {
    when (val r = it.autoConfigureSdkDoNotCreateFiles()) {
      is InterpreterConfigurationResult.ToolNotInstalled, is InterpreterConfigurationResult.ToolBroken,
      is InterpreterConfigurationResult.NotConfigured,
        -> r
      is InterpreterConfigurationResult.ParentHasNoInterpreter -> r.reason
      is InterpreterConfigurationResult.Configured -> return FindQuickFixResult.SdkAppliedAutomatically // SDK was configured automatically (e.g. existing env attached)
    }
  }?.toQuickFix(this).let { FindQuickFixResult.ShowUserFix(it) }
}

private sealed interface FindQuickFixResult {
  /**
   * Module has no SDK.
   * We recommend user to configure SDK using [fix], or no suggestion could be made if `null` (but module still needs SDK)
   */
  class ShowUserFix(val fix: InterpreterFix?) : FindQuickFixResult

  /**
   * Module already has an interpreter
   */
  data object SdkAppliedAutomatically : FindQuickFixResult
}

private val logger = fileLogger()

private fun InterpreterConfigurationError<CreateSdkNotFilesResult>.toQuickFix(module: Module): InterpreterFix? =
  when (val r = this@toQuickFix) {
    is InterpreterConfigurationResult.ToolNotInstalled -> {
      logger.trace { "$this: Tool installation will be suggested to the user" }
      SuggestToolInstallationFix(module, r.tool)
    }
    is InterpreterConfigurationResult.ToolBroken -> ConfigureBrokenToolFix(r.tool)
    is InterpreterConfigurationResult.NotConfigured -> {
      when (val r = r.reason) {
        is CreateSdkNotFilesResult.NoFiles -> {
          logger.trace { "$this: Ask user as it is a heavy operation" }
          UseProvidedInterpreterFix(module, CreateSdkInfoWithTool(r.createInfo.createSdkInfo, r.createInfo.configurator))
        }
        // TODO: We've tried to configure SDK automatically, but faced an error, what should we do?
        is CreateSdkNotFilesResult.SdkCreationError -> null
      }
    }
    // TODO: null means parent module is unconfigurable, what should we do?
    is InterpreterConfigurationResult.ParentHasNoInterpreter -> r.parent.platformModule?.let { r.reason?.toQuickFix(it) }
  }


private suspend fun setSdkUsingCreateSdkInfo(module: Module, createSdkInfoWithTool: CreateSdkInfoWithTool) {
  withContext(Dispatchers.Default) {
    logger.debug("Configuring sdk using ${createSdkInfoWithTool.configurator}")

    val sdk = when (val createSdkInfo = createSdkInfoWithTool.createSdkInfo) {
      is CreateInterpreterInfo.WillInstallTool ->
        // This specific CreateSdkInfo is only supposed to be used for proposing tool installation,
        // it never should be used for SDK creation.
        PyResult.localizedError(PySdkBundle.message("python.sdk.cannot.create.tool.should.be.installed"))
      is CreateInterpreterInfo.BrokenTool -> PyResult.localizedError(createSdkInfo.reason)
      is CreateInterpreterInfo.ExistingEnv, is CreateInterpreterInfo.WillCreateEnv -> createSdkInfo.getInterpreterCreator(module.name).createInterpreter()
    }.getOr {
      ErrorSink().emit(it.error, module.project)
      return@withContext
    }

    // Before the waiter releases its callers, so they read the new interpreter from the snapshot.
    // The tool root sets it first, so it registers the interpreter it owns, and the module then uses that one.
    val set = module.asPyProjectCandidate()?.getToolRootPyProject(createSdkInfoWithTool.configurator.tool)?.setPythonInterpreter(sdk)?.getOr {
      ErrorSink().emit(it.error, module.project)
      return@withContext
    } ?: sdk
    module.asPyProject()?.setPythonInterpreter(set)?.getOr {
      ErrorSink().emit(it.error, module.project)
      return@withContext
    }
    logger.debug("Successfully configured sdk using ${createSdkInfoWithTool.configurator}")
  }
}
