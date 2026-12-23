// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("AddInterpreterActions")

package com.jetbrains.python.sdk

import com.jetbrains.python.project.PyProjectIdentity
import com.jetbrains.python.project.identity
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineStart
import com.jetbrains.python.project.asPyProjectOrCandidate
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.PyProject.Companion.asPyProject
import com.intellij.execution.target.TargetConfigurationWithLocalFsAccess
import com.intellij.execution.target.TargetCustomToolWizardStep
import com.intellij.execution.target.TargetEnvironmentType
import com.intellij.execution.target.TargetEnvironmentWizard
import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.DialogWrapper.OK_EXIT_CODE
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.NlsActions
import com.intellij.openapi.util.SimpleModificationTracker
import com.intellij.openapi.util.getOrCreateUserDataUnsafe
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.ParameterizedCachedValue
import com.intellij.python.pyproject.model.api.ModuleSdkState
import com.intellij.python.pyproject.model.api.SdkForModuleConfigInstruction
import com.intellij.python.pyproject.model.api.getModuleSdkState
import com.intellij.python.pyproject.model.evolution.setPythonInterpreter
import com.intellij.python.sdk.backend.PythonInterpreter
import com.jetbrains.python.NON_INTERACTIVE_ROOT_TRACE_CONTEXT
import com.jetbrains.python.PyBundle
import com.jetbrains.python.errorProcessing.ErrorSink
import com.jetbrains.python.errorProcessing.emit
import com.jetbrains.python.errorProcessing.withProject
import com.jetbrains.python.onFailure
import com.jetbrains.python.run.PythonInterpreterTargetEnvironmentFactory
import com.jetbrains.python.run.allowCreationTargetOfThisType
import com.jetbrains.python.sdk.ModuleOrProject.ModuleAndProject
import com.jetbrains.python.sdk.ModuleOrProject.ProjectOnly
import com.jetbrains.python.sdk.ModuleOrProject.PyProjectWithoutModule
import com.intellij.python.community.common.promotion.PyAddInterpreterPopupPromo
import com.jetbrains.python.sdk.add.collector.PythonNewInterpreterAddedCollector
import com.jetbrains.python.sdk.add.v2.PythonAddLocalInterpreterDialog
import com.jetbrains.python.sdk.add.v2.PythonAddLocalInterpreterPresenter
import com.jetbrains.python.sdk.configuration.CreateSdkInfoWithTool
import com.jetbrains.python.target.PythonLanguageRuntimeType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import java.util.function.Consumer
import java.util.function.Supplier
import javax.swing.Icon

@ApiStatus.Internal
abstract class DialogAction(
  dynamicText: Supplier<@NlsActions.ActionText String>,
  val icon: Icon,
  val target: @Nls String,
  private val project: Project,
) : AnAction(dynamicText, icon) {
  abstract fun createDialog(): DialogWrapper?

  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    if (e.getData(PlatformCoreDataKeys.IS_MODAL_CONTEXT) == true) {
      e.presentation.isEnabled = !project.isSdkConfigurationInProgress.value
    }
  }

  final override fun actionPerformed(e: AnActionEvent) {
    if (e.getData(PlatformCoreDataKeys.IS_MODAL_CONTEXT) == true && project.isSdkConfigurationInProgress.value) return
    FileDocumentManager.getInstance().saveAllDocuments()
    createDialog()?.show()
  }
}

internal const val ADD_INTERPRETER_EXTRA_GROUP_ID: String = "Python.NewInterpreter.Extra"

@ApiStatus.Internal
fun createAddInterpreterActionGroup(moduleOrProject: ModuleOrProject, onInterpreterSet: Consumer<PythonInterpreter>): DefaultActionGroup =
  DefaultActionGroup(collectAddInterpreterActions(moduleOrProject, onInterpreterSet)).apply {
    ActionManager.getInstance().getAction(ADD_INTERPRETER_EXTRA_GROUP_ID)?.let { add(it) }
    templatePresentation.putClientProperty(ActionUtil.POPUP_AD_TEXT, addInterpreterPopupFooterText())
  }

internal fun addInterpreterPopupFooterText(): @Nls String? =
  PyAddInterpreterPopupPromo.EP_NAME.computeSafeIfAny { it.getPopupFooterText() }

internal fun collectExtraAddInterpreterActions(): List<AnAction> {
  val actionManager = ActionManager.getInstance()
  val group = actionManager.getAction(ADD_INTERPRETER_EXTRA_GROUP_ID) as? DefaultActionGroup ?: return emptyList()
  return group.getChildren(actionManager).filterNot { it is Separator }
}

/**
 * The actions that add an interpreter to the Python project of [moduleOrProject]. None for [ProjectOnly]: every
 * interpreter belongs to a `PyProject`. A [PyProjectWithoutModule] gets only the local action, because the wizard of a
 * target needs a module of the platform.
 *
 * Each dialog sets the interpreter it adds on the module itself, and then calls [onInterpreterSet] with the interpreter
 * that the module has.
 */
@ApiStatus.Internal
fun collectAddInterpreterActions(moduleOrProject: ModuleOrProject, onInterpreterSet: Consumer<PythonInterpreter>): List<DialogAction> {
  // If module resides on this target, we can't use any target except same target and target types that explicitly allow that
  // example: on ``\\wsl$`` you can only use wsl target and dockers
  val module = when (moduleOrProject) {
    is ModuleAndProject -> moduleOrProject.module
    is PyProjectWithoutModule -> return listOf(createAddLocalInterpreterAction(moduleOrProject, onInterpreterSet::accept))
    is ProjectOnly -> return emptyList()
  }
  val targetModuleSitsOn = PythonInterpreterTargetEnvironmentFactory.getTargetModuleResidesOn(module)
  return mutableListOf<DialogAction>().apply {
    if (targetModuleSitsOn == null || eelNativeMode) {
      add(createAddLocalInterpreterAction(moduleOrProject, onInterpreterSet::accept))
    }
    addAll(collectNewInterpreterOnTargetActions(module, targetModuleSitsOn, onInterpreterSet::accept))
  }
}

private fun collectNewInterpreterOnTargetActions(
  module: Module,
  targetTypeModuleSitsOn: TargetConfigurationWithLocalFsAccess?,
  onInterpreterSet: (PythonInterpreter) -> Unit,
): List<DialogAction> =
  PythonInterpreterTargetEnvironmentFactory.EP_NAME.extensionList
    .filter { it.getTargetType().isSystemCompatible() }
    .filter { targetTypeModuleSitsOn == null || targetTypeModuleSitsOn.allowCreationTargetOfThisType(it.getTargetType()) }
    // filter create new interpreter actions on targets that need to be associated with module like PyDockerComposeTargetEnvironmentFactory
    .filterNot { module.project.isDefault && it.needAssociateWithModule() }
    .map { AddInterpreterOnTargetAction(module, it.getTargetType(), onInterpreterSet) }

internal class AddLocalInterpreterAction(
  private val moduleOrProject: ModuleOrProject,
  private val onInterpreterSet: (PythonInterpreter) -> Unit,
  private val bestGuessCreateSdkInfo: Deferred<CreateSdkInfoWithTool?>,
) : DialogAction(
  dynamicText = PyBundle.messagePointer("python.sdk.action.add.local.interpreter.text"),
  icon = AllIcons.Nodes.HomeFolder,
  target = PyBundle.message("sdk.create.targets.local"),
  project = moduleOrProject.project,
), DumbAware {
  override fun createDialog(): PythonAddLocalInterpreterDialog {
    val dialogPresenter = PythonAddLocalInterpreterPresenter(
      moduleOrProject, errorSink = ErrorSink(), bestGuessCreateSdkInfo = bestGuessCreateSdkInfo
    ).apply {
      // Model provides flow, but we need to call Consumer
      interpreterSetFlow.oneShotConsumer(onInterpreterSet)
    }
    return PythonAddLocalInterpreterDialog(dialogPresenter)
  }
}

internal class AddInterpreterOnTargetAction(
  private val module: Module,
  private val targetType: TargetEnvironmentType<*>,
  private val onInterpreterSet: (PythonInterpreter) -> Unit,
) : DialogAction(
  dynamicText = PyBundle.messagePointer("python.sdk.action.add.interpreter.based.on.target.text", targetType.displayName),
  icon = targetType.icon,
  target = targetType.displayName,
  project = module.project,
), DumbAware {
  override fun createDialog(): TargetEnvironmentWizard? {
    val wizard = TargetEnvironmentWizard.createWizard(module, targetType, PythonLanguageRuntimeType.Helper.getInstance())

    wizard?.let {
      Disposer.register(it.disposable, Disposable {
        exitHandler(it)
      })
    }

    return wizard
  }

  private fun exitHandler(dialogWrapper: TargetEnvironmentWizard) {
    if (dialogWrapper.exitCode != OK_EXIT_CODE) return
    val built = (dialogWrapper.currentStepObject as? TargetCustomToolWizardStep)?.customTool as? PythonInterpreter ?: return

    service<LogCollectorService>().coroutineScope.launch(Dispatchers.Default) {
      PythonNewInterpreterAddedCollector.logPythonNewInterpreterAdded(built, isPreviouslyConfigured = true)
    }
    // The wizard only builds the interpreter, see PythonLanguageRuntimeUI.createCustomTool. It is set here, after the
    // wizard has saved its target, so the entry names a target of the project (PY-94164).
    // A modal dialog, such as the settings, can be open. The set writes on the EDT and the callback updates that dialog,
    // so both run in its modality.
    val modality = ModalityState.defaultModalityState()
    module.project.service<TargetInterpreterSetService>().coroutineScope.launch(modality.asContextElement()) {
      val set = withSdkConfigurationLock(module.project) {
        module.asPyProjectOrCandidate()?.setPythonInterpreter(built, waitForSnapshot = false)
      }?.onFailure { ErrorSink().withProject(module.project).emit(it) }?.successOrNull ?: return@launch
      // A caller must not build the interpreter again from its SDK: the SDK data can name another interpreter (PY-94081).
      withContext(Dispatchers.EDT) { onInterpreterSet(set) }
    }
  }
}

/** The scope in which [AddInterpreterOnTargetAction] sets the interpreter that its wizard has built. */
@Service(Service.Level.PROJECT)
private class TargetInterpreterSetService(val coroutineScope: CoroutineScope)

@Service
private class LogCollectorService(val coroutineScope: CoroutineScope)

@Service(Service.Level.PROJECT)
@ApiStatus.Internal
private class ToolDetectionService(project: Project, val coroutineScope: CoroutineScope) {
  private val cacheManager = CachedValuesManager.getManager(project)

  private fun tryDetectTool(module: Module): Deferred<CreateSdkInfoWithTool?> = cache(module)

  private fun cache(module: Module): Deferred<CreateSdkInfoWithTool?> = cacheManager.getParameterizedCachedValue(
    module,
    CACHE_KEY,
    ::detectBestToolAsync,
    false,
    module
  )

  private suspend fun detectBestToolForModule(module: Module): CreateSdkInfoWithTool? =
    module.asPyProject()?.let { detectBestTool(it) }

  private val detectionsWithoutModule = ConcurrentHashMap<PyProjectIdentity, Deferred<CreateSdkInfoWithTool?>>()

  /** Starts when the dialog awaits it. The actions are collected for each popup, so they share one detection until it ends. */
  private fun detectBestToolLazily(pyProject: PyProject): Deferred<CreateSdkInfoWithTool?> =
    detectionsWithoutModule.compute(pyProject.identity) { _, current ->
      current?.takeIf { !it.isCompleted }
      ?: coroutineScope.async(NON_INTERACTIVE_ROOT_TRACE_CONTEXT, start = CoroutineStart.LAZY) { detectBestTool(pyProject) }
    }!!

  private suspend fun detectBestTool(pyProject: PyProject): CreateSdkInfoWithTool? =
    when (val i = pyProject.getModuleSdkState()) {
      is ModuleSdkState.HasSdk -> null
      is ModuleSdkState.NoSdk -> when (val r = i.sdkConfigInstruction) {
        is SdkForModuleConfigInstruction.CreateSdkInfoWrapper -> r.createSdkInfoWithTool
        is SdkForModuleConfigInstruction.SameAs -> detectBestTool(r.parent)
        null -> null
      }
      // The project names its interpreter, so the dialog guesses no other tool for it.
      is ModuleSdkState.Unavailable -> null
    }

  private fun detectBestToolAsync(module: Module): CachedValueProvider.Result<Deferred<CreateSdkInfoWithTool?>> {
    val result = coroutineScope.async {
      withContext(NON_INTERACTIVE_ROOT_TRACE_CONTEXT) {
        detectBestToolForModule(module)
      }
    }
    result.invokeOnCompletion { getOrCreateModificationTracker(module).incModificationCount() }
    return CachedValueProvider.Result.create(result, getOrCreateModificationTracker(module))
  }

  private fun getOrCreateModificationTracker(module: Module): SimpleModificationTracker {
    val existing = module.getUserData(MODIFICATION_TRACKER_KEY)
    if (existing != null) return existing

    return synchronized(this) {
      module.getOrCreateUserDataUnsafe(MODIFICATION_TRACKER_KEY) { SimpleModificationTracker() }
    }
  }

  companion object {
    fun forModule(module: Module): Deferred<CreateSdkInfoWithTool?> = module.project.service<ToolDetectionService>().tryDetectTool(module)

    fun forPyProject(pyProject: PyProject): Deferred<CreateSdkInfoWithTool?> =
      pyProject.project.service<ToolDetectionService>().detectBestToolLazily(pyProject)

    private val MODIFICATION_TRACKER_KEY = Key.create<SimpleModificationTracker>("PyAddInterpreterModificationTracker")
    private val CACHE_KEY = Key.create<ParameterizedCachedValue<Deferred<CreateSdkInfoWithTool?>, Module>>("PyAddInterpreterCache")
  }
}

private fun createAddLocalInterpreterAction(
  moduleOrProject: ModuleOrProject,
  onInterpreterSet: (PythonInterpreter) -> Unit,
): AddLocalInterpreterAction {
  val bestGuessCreateSdkInfo = when (moduleOrProject) {
    is ModuleAndProject -> ToolDetectionService.forModule(moduleOrProject.module)
    is PyProjectWithoutModule -> ToolDetectionService.forPyProject(moduleOrProject.pyProject)
    is ProjectOnly -> CompletableDeferred(value = null)
  }
  return AddLocalInterpreterAction(
    moduleOrProject = moduleOrProject,
    onInterpreterSet = onInterpreterSet,
    bestGuessCreateSdkInfo = bestGuessCreateSdkInfo,
  )
}
