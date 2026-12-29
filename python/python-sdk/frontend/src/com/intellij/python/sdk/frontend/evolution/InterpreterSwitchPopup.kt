package com.intellij.python.sdk.frontend.evolution

import com.intellij.ide.DataManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.remoting.ActionRemoteBehaviorSpecification
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.openapi.wm.WindowManager
import com.intellij.platform.project.projectId
import com.intellij.platform.rpc.topics.ProjectRemoteTopic
import com.intellij.platform.rpc.topics.ProjectRemoteTopicListener
import com.intellij.python.sdk.common.evolution.EvoPyProjectDto
import com.intellij.python.sdk.common.evolution.INTERPRETER_POPUP_TOPIC
import com.intellij.python.sdk.common.evolution.evoRpcOrNull
import com.intellij.python.sdk.common.evolution.requestEvoCurrentInterpreter
import com.intellij.python.sdk.common.evolution.requestEvoNodes
import com.intellij.python.sdk.common.evolution.requestEvoPyProjects
import com.intellij.python.sdk.common.evolution.requestEvoSdkConfigurationInProgress
import com.intellij.python.sdk.common.evolution.requestEvoShortcuts
import com.intellij.python.sdk.frontend.PySdkFrontendBundle
import com.intellij.ui.awt.RelativePoint
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.jetbrains.annotations.NonNls
import javax.swing.JComponent

/**
 * Opens the interpreter popup outside the status bar. It only switches the interpreter, see
 * [EvoPySdkSwitchPopupFactory.switchOnly]. It asks the backend by itself, so it works while the widget is hidden.
 */
@Service(Service.Level.PROJECT)
internal class InterpreterSwitchPopup(private val project: Project, private val scope: CoroutineScope) {
  /** The open that runs now. */
  private var session: Job? = null

  /** Shows the popup at [point] for the project that [targetOf] finds. It does nothing while another open runs. */
  @RequiresEdt
  fun show(context: DataContext, point: RelativePoint, targetOf: (Structure) -> EvoPyProjectDto?) {
    if (session?.isActive == true) return
    session = scope.launch(Dispatchers.EDT) {
      openInterpreterPopup(context, PopupPlace(isShowing = { point.component.isShowing }, show = { it.show(point) })) { load(targetOf) }
    }
  }

  /** Shows the popup for the project with the key [pyProjectKey], see [EvoPyProjectDto.key], where the focus is. */
  fun showFor(pyProjectKey: @NonNls String) {
    scope.launch(Dispatchers.EDT) {
      val focused = IdeFocusManager.getInstance(project).focusOwner as? JComponent
      val component = focused ?: WindowManager.getInstance().getFrame(project)?.rootPane ?: return@launch
      val context = DataManager.getInstance().getDataContext(component)
      val point = if (focused != null) JBPopupFactory.getInstance().guessBestPopupLocation(context) else RelativePoint.getCenterOf(component)
      show(context, point) { structure -> structure.ofKey(pyProjectKey) }
    }
  }

  private suspend fun load(targetOf: (Structure) -> EvoPyProjectDto?): LoadedPopup = coroutineScope {
    val projectId = project.projectId()
    if (evoRpcOrNull { requestEvoSdkConfigurationInProgress(projectId).first() } == true) {
      return@coroutineScope LoadedPopup.Message(PySdkFrontendBundle.message("evo.sdk.status.bar.configuring.description"))
    }
    val structure = evoRpcOrNull { requestEvoPyProjects(projectId).first() }?.let { Structure(it) }
                    ?: return@coroutineScope LoadedPopup.Message(PySdkFrontendBundle.message("evo.sdk.status.bar.popup.tools.failed"))
    val target = readAction { targetOf(structure) }
                 ?: return@coroutineScope LoadedPopup.Message(PySdkFrontendBundle.message("evo.sdk.switch.popup.no.python.project"))
    val askedProject = structure.askedProjectOf(target)
    val nodes = async { evoRpcOrNull { requestEvoNodes(projectId, askedProject) } }
    // An interpreter that has a problem is not in use, so the popup offers to set a first one, as the widget does.
    val current = evoRpcOrNull { requestEvoCurrentInterpreter(projectId, askedProject) }?.takeIf { it.problem == null }
    val shortcuts = if (current == null) evoRpcOrNull { requestEvoShortcuts(projectId, askedProject) }.orEmpty() else emptyList()
    LoadedPopup.Tree(EvoPySdkSwitchPopupFactory(
      project = project,
      pyProjectKey = target.key,
      displayName = target.name,
      workspaceRootName = structure.workspaceRootName(target),
      currentInterpreter = current,
      nodes = nodes.await(),
      shortcuts = shortcuts,
      scope = scope,
      // This popup shows all tools, so it has no row that needs it.
      expandTools = {},
      packageManagerActions = emptyList(),
      toolsEnabled = target.toolsEnabled,
      switchOnly = true,
    ))
  }
}

/** "Switch Python Interpreter": the interpreter popup for the open file. */
internal class PySwitchInterpreterAction : DumbAwareAction(), ActionRemoteBehaviorSpecification.Frontend {
  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    e.presentation.isEnabledAndVisible = e.project != null && e.getData(CommonDataKeys.VIRTUAL_FILE) != null
  }

  override fun actionPerformed(e: AnActionEvent) {
    val project = e.project ?: return
    val file = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
    val point = JBPopupFactory.getInstance().guessBestPopupLocation(e.dataContext)
    project.service<InterpreterSwitchPopup>().show(e.dataContext, point) { structure -> forFile(project, structure, file) }
  }
}

/** Opens the interpreter popup when the backend asks for it, see [INTERPRETER_POPUP_TOPIC]. */
internal class InterpreterPopupTopicListener : ProjectRemoteTopicListener<String> {
  override val topic: ProjectRemoteTopic<String> = INTERPRETER_POPUP_TOPIC

  override fun handleEvent(project: Project, event: String) {
    project.service<InterpreterSwitchPopup>().showFor(event)
  }
}
