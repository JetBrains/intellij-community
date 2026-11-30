// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.navbar.frontend

import com.intellij.ide.plugins.DynamicPluginListener
import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.ide.ui.UISettings
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.project.Project
import com.intellij.openapi.workspace.Workspace
import com.intellij.openapi.workspace.workspace
import com.intellij.openapi.workspace.workspaceOrNull
import com.intellij.platform.navbar.NavBarVmItem
import com.intellij.platform.navbar.frontend.ui.DEFAULT_UI_RESPONSE_TIMEOUT
import com.intellij.platform.navbar.frontend.ui.NewNavBarPanel
import com.intellij.platform.navbar.frontend.ui.showHint
import com.intellij.platform.navbar.frontend.ui.staticNavBarPanel
import com.intellij.platform.navbar.frontend.vm.impl.NavBarVmImpl
import com.intellij.platform.util.coroutines.childScope
import com.intellij.platform.util.coroutines.flow.throttle
import com.intellij.util.ui.EDT
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting
import java.awt.Window
import java.util.concurrent.atomic.AtomicReference
import javax.swing.JComponent

/**
 * The navigation bars of a workspace: the static bar of the frame and of each dock window, and the floating bar.
 *
 * Rules:
 * - The service builds the items of each bar. The items come from the [NavBarServiceDelegate] of the project of the focused component.
 *   A project of another workspace gives no items. So the bar of the frame follows the selected tab of each project of the workspace.
 * - A bar navigates through the delegate of the project that gave its items, so a file opens in its own project.
 * - The editor events of all projects come from `FileEditorManagerListener.WORKSPACE_FILE_EDITOR_MANAGER` on the bus of the workspace.
 * - The data events of a project, such as a file status or a problem, come from [NavBarServiceDelegate.activityFlow] of each
 *   attached delegate. A delegate attaches itself from its constructor, see [attach]. The service does not list the projects of the
 *   workspace, because a member that still opens is not in that list.
 * - The detach of a delegate and the unload of a plugin reset each static bar. So a bar keeps no item of a closed project and no item
 *   of an unloaded plugin.
 */
@ApiStatus.Internal
@Suppress("NonDefaultConstructor", "MismatchedLightServiceLevelAndCtor")
@Service(Service.Level.WORKSPACE)
class WorkspaceNavBarService(private val workspace: Workspace, cs: CoroutineScope) {
  companion object {
    @JvmStatic
    fun getInstance(workspace: Workspace): WorkspaceNavBarService = workspace.service()

    @JvmStatic
    fun getInstance(project: Project): WorkspaceNavBarService = getInstance(project.workspace)
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  private val cs: CoroutineScope = cs.childScope(
    "WorkspaceNavBarService",
    Dispatchers.Default.limitedParallelism(1) // allows reasoning about the ordering
  )

  /** An attached delegate of one project. */
  private class Attachment(val delegate: NavBarServiceDelegate)

  private val attachments: MutableStateFlow<List<Attachment>> = MutableStateFlow(emptyList())

  private val visible: MutableStateFlow<Boolean> = MutableStateFlow(UISettings.getInstance().isNavbarShown())
  private val updateRequests: MutableSharedFlow<Unit> = MutableSharedFlow(replay = 1, onBufferOverflow = DROP_OLDEST)
  private val resets: MutableSharedFlow<Unit> = MutableSharedFlow(extraBufferCapacity = 1, onBufferOverflow = DROP_OLDEST)

  /** Emits into [resetEvents] after each unload of a plugin, not before it, so no item of the plugin can follow. */
  // The items come from NavBarServiceDelegate of this process, so the unload of a plugin in this process is the one that matters.
  @Suppress("SplitModeApiUsage")
  @VisibleForTesting
  internal val pluginUnloadListener: DynamicPluginListener = object : DynamicPluginListener {
    override fun pluginUnloaded(pluginDescriptor: IdeaPluginDescriptor, isUpdate: Boolean) {
      check(resets.tryEmit(Unit))
    }
  }

  /** Each reset of the static bars, see [navBarContextItems]. */
  @get:VisibleForTesting
  internal val resetEvents: Flow<Unit>
    get() = resets.asSharedFlow()

  init {
    ApplicationManager.getApplication().messageBus.connect(this.cs).subscribe(DynamicPluginListener.TOPIC, pluginUnloadListener)
  }

  init {
    this.cs.launch {
      visible.collectLatest { visible ->
        if (visible) {
          // If [visible] is `true`, then at least 1 nav bar is shown
          // => subscribe to the activity once and share events between all models.
          updateRequests.emit(Unit)
          merge(ideActivity(), projectActivity())
            .throttle(DEFAULT_UI_RESPONSE_TIMEOUT)
            .collect {
              updateRequests.emit(it)
            }
        }
      }
    }
  }

  private fun ideActivity(): Flow<Unit> = channelFlow {
    fireOnIdeActivity(workspace)
    awaitClose()
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  private fun projectActivity(): Flow<Unit> = attachments.flatMapLatest { attachments ->
    attachments.map { it.delegate.activityFlow() }.merge()
  }

  /**
   * Attaches [delegate] until the caller is cancelled. A delegate calls it from the scope of its project service,
   * so the close of the project detaches it. The detach resets each static bar.
   */
  suspend fun attach(delegate: NavBarServiceDelegate): Nothing {
    val attachment = Attachment(delegate)
    attachments.update { it + attachment }
    try {
      awaitCancellation()
    }
    finally {
      attachments.update { it - attachment }
      check(resets.tryEmit(Unit))
    }
  }

  private var floatingBarJob: Job? = null

  fun uiSettingsChanged(uiSettings: UISettings) {
    if (uiSettings.isNavbarShown()) {
      floatingBarJob?.cancel()
    }
    visible.value = uiSettings.isNavbarShown()
  }

  /** Creates the static bar of a frame of [frameProject]. The bar shows the default model of [frameProject] when the context has no items. */
  fun createNavBarPanel(frameProject: Project): JComponent {
    EDT.assertIsEdt()
    val shownProject = AtomicReference(frameProject)
    return staticNavBarPanel(
      frameProject,
      initialItems = {
        val model = defaultModel(frameProject)
        shownProject.set(model.project)
        model.items
      },
      contextItems = { window, panel -> contextItems(window, panel, frameProject, shownProject) },
      requestNavigation = { item -> requestNavigation(shownProject.get(), item) },
    )
  }

  private fun contextItems(
    window: Window,
    panel: JComponent,
    frameProject: Project,
    shownProject: AtomicReference<Project>,
  ): Flow<List<NavBarVmItem>> {
    return navBarContextItems(
      updates = updateRequests,
      resets = resets,
      contextModel = { dataContext(window, panel)?.let { contextModel(it) } },
      defaultModel = { defaultModel(frameProject) },
      hasItems = { it.items.isNotEmpty() },
    )
      .onEach { model ->
        if (model.items.isNotEmpty()) {
          shownProject.set(model.project)
        }
      }
      .map { it.items }
  }

  /**
   * The items of the project of [ctx], or `null` when that project is not in this workspace.
   * The model has no items when that project gives no items.
   */
  private suspend fun contextModel(ctx: DataContext): NavBarModel? {
    val project = CommonDataKeys.PROJECT.getData(ctx)?.takeIf { isInWorkspace(it) } ?: return null
    return NavBarModel(project, contextModel(ctx, project))
  }

  private fun isInWorkspace(project: Project): Boolean {
    if (project.isDisposed) {
      return false
    }
    return project.workspaceOrNull === workspace
  }

  private suspend fun defaultModel(project: Project): NavBarModel {
    return NavBarModel(project, listOf(project.serviceAsync<NavBarServiceDelegate>().defaultModel()))
  }

  /** Shows the floating bar of the context of [dataContext]. [project] is the project of [dataContext]. */
  fun showFloatingNavbar(dataContext: DataContext, project: Project) {
    if (floatingBarJob != null) {
      return
    }

    val job = cs.launch(ModalityState.current().asContextElement()) {
      val items = contextModel(dataContext, project).ifEmpty {
        defaultModel(project).items
      }
      val barScope = this@launch
      val vm = NavBarVmImpl(cs = barScope, items, contextItems = emptyFlow())
      vm.activationRequests.onEach { requestNavigation(project, it) }.launchIn(this)
      withContext(Dispatchers.EDT) {
        val component = NewNavBarPanel(barScope, vm, project, true)
        while (component.componentCount == 0) {
          // wait while panel will fill itself with item components
          yield()
        }
        showHint(dataContext, project, component)
        vm.selectTail(true)
      }
    }

    floatingBarJob = job

    job.invokeOnCompletion {
      floatingBarJob = null
    }
  }

  private fun requestNavigation(project: Project, item: NavBarVmItem) {
    cs.launch {
      if (!project.isDisposed) {
        project.serviceAsync<NavBarServiceDelegate>().navigate(item)
      }
      updateRequests.emit(Unit)
    }
  }
}
