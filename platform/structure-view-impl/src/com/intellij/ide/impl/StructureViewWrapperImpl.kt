// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.impl

import com.intellij.codeWithMe.ClientId
import com.intellij.codeWithMe.ClientId.Companion.withExplicitClientId
import com.intellij.icons.AllIcons
import com.intellij.ide.ActivityTracker
import com.intellij.ide.DataManager
import com.intellij.ide.IdeBundle
import com.intellij.ide.projectView.impl.ProjectRootsUtil
import com.intellij.ide.structureView.StructureView
import com.intellij.ide.structureView.StructureViewBuilder
import com.intellij.ide.structureView.StructureViewEventsCollector
import com.intellij.ide.structureView.StructureViewWrapper
import com.intellij.ide.structureView.TextEditorBasedStructureViewModel
import com.intellij.ide.structureView.impl.StructureViewComposite
import com.intellij.ide.structureView.impl.StructureViewComposite.StructureViewDescriptor
import com.intellij.ide.structureView.impl.StructureViewState
import com.intellij.ide.structureView.newStructureView.StructureViewComponent
import com.intellij.idea.AppMode
import com.intellij.lang.LangBundle
import com.intellij.lang.PsiStructureViewFactory
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.LangDataKeys
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.actionSystem.impl.Utils
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.writeIntentReadAction
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.getOrHandleException
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.ex.FileEditorProviderManager.Companion.getInstance
import com.intellij.openapi.fileEditor.ex.StructureViewFileEditorProvider
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.module.ModuleType
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectCloseListener
import com.intellij.openapi.project.ProjectLocator
import com.intellij.openapi.project.impl.ProjectManagerImpl.Companion.isLight
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.Comparing
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.NonPhysicalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.isTooLargeForIntellijSense
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.openapi.wm.IdeFrame
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowId
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.ToolWindowManager.Companion.getInstance
import com.intellij.openapi.wm.ex.ToolWindowManagerListener
import com.intellij.openapi.wm.ex.ToolWindowManagerListener.ToolWindowManagerEventType
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.platform.util.coroutines.childScope
import com.intellij.psi.PsiElement
import com.intellij.ui.ExperimentalUI
import com.intellij.ui.components.JBPanelWithEmptyText
import com.intellij.ui.content.ContentFactory
import com.intellij.ui.content.ContentManagerEvent
import com.intellij.ui.content.ContentManagerEvent.ContentOperation
import com.intellij.ui.content.ContentManagerListener
import com.intellij.ui.switcher.QuickActionProvider
import com.intellij.util.PlatformUtils
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.messages.Topic
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.TimerUtil
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.KeyboardFocusManager
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingUtilities

/**
 * The content of the Structure tool window of [project]. In a frame with guests only the frame owner has the tool window,
 * and the view shows the file of the project that [fileProjectOf] gives.
 */
@OptIn(FlowPreview::class)
class StructureViewWrapperImpl(
  private val project: Project,
  private val myToolWindow: ToolWindow,
  parentCoroutineScope: CoroutineScope,
) : StructureViewWrapper, Disposable {
  private val coroutineScope = parentCoroutineScope.childScope("StructureViewWrapperImpl")

  /** The file of the view and its project; `null` shows the selected file of [project]. Used on the EDT. */
  private var myTarget: Target? = null
  private var myStructureView: StructureView? = null
  private var myFileEditor: FileEditor? = null
  private var myModuleStructureComponent: ModuleStructureComponent? = null
  private var panels: List<JPanel> = emptyList()
  private var pendingSelectionFunc: AtomicReference<(suspend () -> Unit)?> = AtomicReference()
  private var myFirstRun = true
  private var myActivityCount = 0
  private val pendingRebuild = AtomicBoolean(false)
  private val myActionGroup: DefaultActionGroup = getOrCopyViewOptionsGroup()

  private val rebuildRequests = MutableSharedFlow<RebuildDelay>(replay=1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

  init {
    myToolWindow.setTitleActions(listOf(myActionGroup))
    val component = myToolWindow.component

    @Suppress("TestOnlyProblems")
    if (isLight(project)) {
      LOG.error("StructureViewWrapperImpl must be not created for light project.")
    }

    val clientId = ClientId.current

    // to check on the next turn
    val timer = TimerUtil.createNamedTimer("StructureView", REFRESH_TIME) { _ ->
      withExplicitClientId(clientId) { // TODO: IJPL-178436
        if (!component.isShowing) return@withExplicitClientId

        val count = ActivityTracker.getInstance().count
        if (count == myActivityCount) return@withExplicitClientId

        val state = ModalityState.stateForComponent(component)
        if (!ModalityState.current().accepts(state)) return@withExplicitClientId

        val successful = loggedRun("check if update needed") { checkUpdate() }
        if (successful) myActivityCount = count // to check on the next turn
      }
    }
    LOG.debug("timer to check if update needed: add")
    timer.start()
    Disposer.register(this) {
      LOG.debug("timer to check if update needed: remove")
      timer.stop()
    }
    project.messageBus.connect(this).subscribe(ToolWindowManagerListener.TOPIC, object : ToolWindowManagerListener {
      override fun stateChanged(toolWindowManager: ToolWindowManager, toolWindow: ToolWindow, changeType: ToolWindowManagerEventType) {
        if (toolWindow !== myToolWindow) return
        when (changeType) {
          ToolWindowManagerEventType.ActivateToolWindow,
          ToolWindowManagerEventType.ShowToolWindow -> loggedRun("update file") { checkUpdate() }
          ToolWindowManagerEventType.HideToolWindow -> if (!project.isDisposed) {
            myTarget = null
            myFirstRun = true
            rebuildNow("clear a structure on hide")
          }
          else -> {}
        }
      }
    })

    if (component.isShowing) {
      loggedRun("initial structure rebuild") { checkUpdate() }
      scheduleRebuild()
    }
    myToolWindow.contentManager.addContentManagerListener(object : ContentManagerListener {
      var currentIndex = -1 // to distinguish event "another tab selected" from "contents were removed and added"
      override fun selectionChanged(event: ContentManagerEvent) {
        if (myStructureView is StructureViewComposite) {
          val views = (myStructureView as StructureViewComposite).structureViews
          views.forEachIndexed { i, view ->
            if (view.title == event.content.tabName) {
              coroutineScope.launch {
                updateHeaderActions(view.structureView)
              }
              if (myToolWindow.contentManager.contentCount == 2 && i != currentIndex && event.operation == ContentOperation.add) {
                if (i != -1) StructureViewEventsCollector.logTabSelected(view)
                currentIndex = i
              }
              return@forEachIndexed
            }
          }
        }
        if (ExperimentalUI.isNewUI()) {
          (myStructureView as? StructureViewComponent)?.let {
            myToolWindow.setAdditionalGearActions(it.dotsActions)
          }
          (myStructureView as? StructureViewComposite)?.structureViews?.forEach {
            (it.structureView as? StructureViewComponent)?.let { sv -> myToolWindow.setAdditionalGearActions(sv.dotsActions) }
          }
        }
      }
    })
    Disposer.register(myToolWindow.contentManager, this)
    PsiStructureViewFactory.EP_NAME.addChangeListener({ clearCaches() }, this)
    StructureViewBuilder.EP_NAME.addChangeListener({ clearCaches() }, this)
    ApplicationManager.getApplication().messageBus.connect(this).subscribe(STRUCTURE_CHANGED, Runnable { clearCaches() })
    ApplicationManager.getApplication().messageBus.connect(this).subscribe(ProjectCloseListener.TOPIC, object : ProjectCloseListener {
      override fun projectClosingBeforeSave(project: Project) {
        myToolWindow.contentManager.selectedContent?.tabName
          ?.takeIf { it.isNotEmpty() }
          ?.let { StructureViewState.getInstance(project).selectedTab = it }
      }

      override fun projectClosing(project: Project) {
        if (project !== this@StructureViewWrapperImpl.project && myTarget?.project === project) {
          myTarget = null
          pendingSelectionFunc.set(null)
          rebuildNow("the project of the file closes")
        }
      }
    })

    coroutineScope.launch {
      rebuildRequests
        .debounce {
          when (it) {
            RebuildDelay.NOW -> 0L
            RebuildDelay.QUEUE -> REBUILD_TIME
          }
        }
        .collectLatest {
          LOG.debug("starting rebuild request processing")
          // A nested coroutine scope so we can cancel it without terminating the whole collector.
          coroutineScope {
            // Not using simple cancelOnDispose because the content manager may be disposed at any moment,
            // which can create a race condition here.
            // What we want is:
            // 1) be sure that our job is cancelled if it's disposed;
            // 2) not even start the rebuild if it's already disposed.
            // So we end up with pretty much a copy-paste from cancelOnDispose except we use tryRegister.
            val parentDisposable: Disposable = myToolWindow.contentManager
            val thisJob = coroutineContext.job
            val thisDisposable = Disposable {
              thisJob.cancel("disposed")
            }
            thisJob.invokeOnCompletion { e ->
              Disposer.dispose(thisDisposable)
              if (e != null) {
                LOG.debug("finished rebuild request processing with an exception", e)
              }
            }
            if (!Disposer.tryRegister(parentDisposable, thisDisposable)) {
              LOG.debug("canceled rebuild request processing because the tool window content manager is already disposed")
              return@coroutineScope
            }
            runCatching {
              rebuildImpl()
              LOG.debug("finished rebuild request processing successfully")
            }.getOrHandleException { e ->
              // catch and hope the next request will succeed, instead of just crashing the whole thing
              LOG.error("failed rebuild request processing", e)
            }
          }
        }
    }
  }

  private fun clearCaches() {
    StructureViewComponent.clearStructureViewState(project)
    if (myStructureView != null) {
      myStructureView!!.disableStoreState()
    }
    rebuildNow("clear caches")
  }
  private fun checkUpdate() {
    if (project.isDisposed) return
    val owner = getFocusOwner()

    val insideToolwindow = SwingUtilities.isDescendingFrom(myToolWindow.component, owner)
                           // On the remote backend focus could be set to IdeFrame
                           // if the on the frontend focus set to a frontend-specific component
                           && (!AppMode.isRemoteDevHost() || owner !is IdeFrame)
    if (insideToolwindow) LOG.debug("inside structure view")
    if (!myFirstRun && (insideToolwindow || JBPopupFactory.getInstance().isPopupActive)) {
      return
    }
    val dataContext = DataManager.getInstance().getDataContext(owner)
    // If the context component is the structure view itself, do not update,
    // as it would cause unexpected and useless behavior:
    // the view could disappear on the first click inside the structure if there's no active editor,
    // or it could change to the structure of the active editor even if something else was opened on purpose
    // (for example, a file from the Project View).
    // Therefore, we do not update if:
    // 1. The data context is within the current structure, AND
    // 2. One of:
    // 2.1. The structure view was created with an editor, and it's still valid (myFileEditor?.isValid == true),
    // 2.2. The structure view was created without an editor (myFileEditor?.isValid == null),
    // hence the second condition is != false and not == true, to cover the second case (a null editor is a valid one).
    if (WRAPPER_DATA_KEY.getData(dataContext) === this && myFileEditor?.isValid != false) return
    val aProject = CommonDataKeys.PROJECT.getData(dataContext)
    if (aProject != null && IdeFrameGuests.frameOwnerOf(aProject) !== project) return
    if (insideToolwindow) {
      if (myFirstRun) {
        setFileFromSelectionHistory(frameProject(IdeFrameGuests.activeProjectOf(project)) ?: project)
        myFirstRun = false
      }
    }
    else {
      val asyncDataContext = Utils.createAsyncDataContext(dataContext)
      ReadAction.nonBlocking<Pair<VirtualFile?, Project>> {
        val file = getTargetVirtualFile(asyncDataContext)
        file to fileProjectOf(asyncDataContext, file)
      }
        .coalesceBy(*if (owner != null) arrayOf(this, owner) else arrayOf(this))
        .finishOnUiThread(ModalityState.defaultModalityState()) { (file, fileProject) ->
          val firstRun = myFirstRun
          myFirstRun = false

          coroutineScope.launch {
            if (!myToolWindow.isVisible) {
              return@launch
            }
            else if (file != null) {
              setFile(file, fileProject)
            }
            else if (firstRun) {
              setFileFromSelectionHistory(fileProject)
            }
            else {
              setFile(fileProject.serviceAsync<FileEditorManager>().selectedFiles.firstOrNull(), fileProject)
            }
          }
        }
        .submit(AppExecutorUtil.getAppExecutorService())
    }
  }

  private fun setFileFromSelectionHistory(fileProject: Project) {
    val editorManager = FileEditorManager.getInstance(fileProject) as? FileEditorManagerImpl ?: return
    val firstInHistory = editorManager.getSelectionHistoryList().firstOrNull()
    if (firstInHistory != null) {
      coroutineScope.launch {
        setFile(firstInHistory.first, fileProject)
      }
    }
  }

  private suspend fun setFile(file: VirtualFile?, fileProject: Project) {
    if (file?.fileSystem is NonPhysicalFileSystem && PlatformUtils.isIdeaUltimate()) {
      val notInEditor = withContext(Dispatchers.EDT) {
        !fileProject.serviceAsync<FileEditorManager>().selectedFiles.contains(file)
      }
      if (notInEditor) return
    }

    suspend fun setFileAndRebuild() = withContext(Dispatchers.EDT) {
      // myTarget access on EDT
      myTarget = Target(fileProject, file)
      LOG.debug("show structure for file: ", file)
      scheduleRebuild()
    }

    // File is different
    val differentFiles = withContext(Dispatchers.EDT) {
      !Comparing.equal(file, myTarget?.file) || fileProject !== (myTarget?.project ?: project)
    }
    if (differentFiles) {
      setFileAndRebuild()
      return
    }

    // structure view is outdated
    val structureView = myStructureView ?: return
    if (structureView is StructureViewComposite && readAction { structureView.isOutdated }) {
      setFileAndRebuild()
      return
    }

    // tree model is not valid (checking isValid is costly and requires PSI)
    val model = structureView.treeModel
    if (model is TextEditorBasedStructureViewModel && readAction { !model.isValid }) {
      setFileAndRebuild()
      return
    }

    // root element invalid
    val rootTreeElementInvalid = readAction {
      val treeElement = model.root
      val value = treeElement.value
      return@readAction value == null || (value is PsiElement && !value.isValid)
    }
    if (rootTreeElementInvalid) {
      setFileAndRebuild()
      return
    }

    // editor is different
    if (file != null) {
      val editorIsDifferent = withContext(Dispatchers.EDT) {
        fileProject.serviceAsync<FileEditorManager>().getSelectedEditor(file) !== myFileEditor
      }
      if (editorIsDifferent) {
        LOG.debug("Editor is different, rebuilding it")
        setFileAndRebuild()
        return
      }
    }
  }

  // -------------------------------------------------------------------------
  // StructureView interface implementation
  // -------------------------------------------------------------------------
  override fun dispose() {
    coroutineScope.cancel()

    //we don't really need it
    //rebuild();
  }

  override fun selectCurrentElement(fileEditor: FileEditor?, file: VirtualFile?, requestFocus: Boolean): Boolean {
    val fileProject = fileProjectOf(fileEditor, contextProject = null, file)
    //todo [kirillk]
    // this is dirty hack since some bright minds decided to used different TreeUi every time, so selection may be followed
    // by rebuild on completely different instance of TreeUi
    suspend fun selectLater() = withContext(Dispatchers.EDT) {
      if (!Comparing.equal(myFileEditor, fileEditor) || fileProject !== (myTarget?.project ?: project)) {
        myTarget = Target(fileProject, file)
        LOG.debug("replace file on selection: ", file)
        rebuildNow("selected file changed")
      }
      if (myStructureView != null) {
        myStructureView!!.navigateToSelectedElement(requestFocus)
      }
    }
    if (isStructureViewShowing) {
      if (pendingRebuild.get()) {
        pendingSelectionFunc.set(::selectLater)
      }
      else {
        coroutineScope.launch { selectLater() }
      }
    }
    else {
      pendingSelectionFunc.set(::selectLater)
    }

    return true
  }

  private enum class RebuildDelay {
    QUEUE,
    NOW,
  }

  private fun scheduleRebuild() {
    if (!myToolWindow.isVisible) return
    scheduleRebuild(RebuildDelay.QUEUE, "delayed rebuild")
  }

  fun rebuildNow(why: String) {
    scheduleRebuild(RebuildDelay.NOW, why)
  }

  @ApiStatus.ScheduledForRemoval
  @Deprecated(message = "Every update/rebuild is async now, use scheduleRebuild() to do rebuild at earliest possible time")
  fun rebuild(): Unit = scheduleRebuild()

  private fun scheduleRebuild(delay: RebuildDelay, why: String) {
    LOG.debug("request to rebuild a structure view $delay: $why")
    pendingRebuild.set(true)
    check(rebuildRequests.tryEmit(delay))
  }

  private suspend fun rebuildImpl() {
    if (myToolWindow.isDisposed) return
    val container: Container = myToolWindow.component
    val contentManager = myToolWindow.contentManager
    var wasFocused: Boolean
    var target: Target?
    withContext(Dispatchers.EDT) {
      wasFocused = UIUtil.isFocusAncestor(container)
      // a target of a project that closes or leaves the frame shows the selected file of the frame owner
      target = myTarget?.takeIf { frameProject(it.project) != null }
      myTarget = target
      if (myStructureView != null) {
        LOG.debug("Removing all view options on structure view deletion")
        myActionGroup.removeAll()
        // the gear actions of the view keep the view, and the selection of the content of the next view sets its own actions
        myToolWindow.setAdditionalGearActions(null)
        myStructureView!!.storeState()
        contentManager.selectedContent?.tabName
          ?.takeIf { it.isNotEmpty() }
          ?.let { StructureViewState.getInstance(project).selectedTab = it }
        Disposer.dispose(myStructureView!!)
        myStructureView = null
        myFileEditor = null
      }
      if (myModuleStructureComponent != null) {
        Disposer.dispose(myModuleStructureComponent!!)
        myModuleStructureComponent = null
      }
      if (!isStructureViewShowing) {
        LOG.debug("updating Structure View on hidden window")
        contentManager.removeAllContents(true)
        // the panels of a hidden window must not keep the view of a project that closes
        panels = emptyList()
      }
    }
    if (!isStructureViewShowing) {
      return
    }

    val fileProject = target?.project ?: project
    val file = target?.file ?: run {
      val selectedFiles = fileProject.serviceAsync<FileEditorManager>().selectedFiles
      if (selectedFiles.isNotEmpty()) selectedFiles[0] else null
    }

    var names = arrayOf<String?>("")
    if (file != null && file.isValid) {
      if (file.isDirectory) {
        val module = readAction {
          if (!ProjectRootsUtil.isModuleContentRoot(file, fileProject)) {
            null
          }
          else {
            ModuleUtilCore.findModuleForFile(file, fileProject)
          }
        }

        if (module != null && !ModuleType.isInternal(module)) {
          withContext(Dispatchers.EDT) {
            myModuleStructureComponent = ModuleStructureComponent(module)
            createSinglePanel(myModuleStructureComponent!!.component!!)
            Disposer.register(this@StructureViewWrapperImpl, myModuleStructureComponent!!)
          }
        }
      }
      else {
        val editor = fileProject.serviceAsync<FileEditorManager>().getSelectedEditor(file)
        val structureViewBuilder = if (editor != null && editor.isValid)
          readAction { editor.structureViewBuilder } else createStructureViewBuilder(file, fileProject)
        if (structureViewBuilder != null) {
          val structureView = structureViewBuilder.createStructureViewSuspend(editor, fileProject)
          Disposer.register(this@StructureViewWrapperImpl, structureView)
          // the next rebuild disposes an installed view, so a cancellation must not drop the view before the install
          withContext(NonCancellable + Dispatchers.EDT) {
            // the dispose of the wrapper disposes the view
            if (Disposer.isDisposed(structureView)) return@withContext
            writeIntentReadAction {
              myStructureView = structureView

              myFileEditor = editor
              val previouslySelectedTab = StructureViewState.getInstance(project).selectedTab
              if (structureView is StructureViewComposite) {
                val views: Array<StructureViewDescriptor> = structureView.structureViews
                names = views.map { it.title }.toTypedArray()
                LOG.trace("[panel-rebuild] Built ${names.size} panels. Names=${names.joinToString(", ", "[", "]") { it ?: "null"}}")
                panels = views.map {
                  if (previouslySelectedTab == it.title) {
                    StructureViewEventsCollector.logBuildStructure(it)
                  }
                  createContentPanel(it.structureView.component)
                }
              }
              else {
                LOG.trace("[panel-rebuild] Build single panel")
                createSinglePanel(structureView.component)
              }
              structureView.restoreState()
              structureView.centerSelectedRow()
            }
          }
        }
      }
    }
    withContext(Dispatchers.EDT) {
      updateHeaderActions(myStructureView)
      contentManager.removeAllContents(true)
      if (myModuleStructureComponent == null && myStructureView == null) {
        val panel: JBPanelWithEmptyText = object : JBPanelWithEmptyText() {
          override fun getBackground(): Color {
            return JBUI.CurrentTheme.ToolWindow.background()
          }
        }
        panel.emptyText.setText(LangBundle.message("panel.empty.text.no.structure"))
        createSinglePanel(panel)
      }
      for (i in panels.indices) {
        val content = ContentFactory.getInstance().createContent(panels[i], names[i], false)
        contentManager.addContent(content)
        val previouslySelectedTab = StructureViewState.getInstance(project).selectedTab
        if (panels.size > 1 && names[i] == previouslySelectedTab) {
          contentManager.setSelectedContent(content)
        }
        if (i == 0 && myStructureView != null) {
          Disposer.register(content, myStructureView!!)
        }
      }

      pendingRebuild.set(false)
      val pendingSelection = pendingSelectionFunc.getAndSet(null)
      if (pendingSelection != null) {
        pendingSelection()
      }

      if (wasFocused) {
        val policy = container.focusTraversalPolicy
        val component = policy?.getDefaultComponent(container)
        if (component != null) IdeFocusManager.getInstance(project).requestFocusInProject(component, project)
      }
    }
  }

  @ApiStatus.Internal
  fun queueUpdate() {
    if (myStructureView is StructureViewComponent) {
      (myStructureView as StructureViewComponent).queueUpdate()
    }
    if (myStructureView is StructureViewComposite) {
      ((myStructureView as StructureViewComposite).selectedStructureView as? StructureViewComponent)?.queueUpdate()
    }
  }

  @ApiStatus.Internal
  fun getStructureView(): StructureView? {
    return myStructureView
  }

  private suspend fun updateHeaderActions(structureView: StructureView?) {
    myActionGroup.removeAll()
    val titleActions: List<AnAction> = if (structureView is StructureViewComponent) {
      if (ExperimentalUI.isNewUI()) {
        readAction { structureView.getViewActions(myActionGroup) }
        val headerActions = withContext(Dispatchers.EDT) { structureView.headerActions }
        if (headerActions.isNotEmpty()) {
          listOf(myActionGroup, Separator.getInstance()) + headerActions
        }
        else {
          listOf(myActionGroup)
        }
      }
      else {
        withContext(Dispatchers.EDT) { structureView.addExpandCollapseActions() }
      }
    }
    else {
      emptyList()
    }

    withContext(Dispatchers.EDT) {
      myToolWindow.setTitleActions(titleActions)
    }
  }

  private fun createSinglePanel(component: JComponent) {
    panels = listOf(createContentPanel(component))
  }

  private fun createContentPanel(component: JComponent): ContentPanel {
    val panel = ContentPanel()
    panel.background = JBUI.CurrentTheme.ToolWindow.background()
    panel.add(component, BorderLayout.CENTER)
    return panel
  }

  private suspend fun createStructureViewBuilder(file: VirtualFile, project: Project): StructureViewBuilder? {
    if (file.isTooLargeForIntellijSense()) return null
    val providers = getInstance().getProvidersAsync(project, file)
    val provider = (if (providers.isEmpty()) null else providers[0]) ?: return null
    if (provider is StructureViewFileEditorProvider) {
      return readAction { (provider as StructureViewFileEditorProvider).getStructureViewBuilder(project, file) }
    }
    val editor = withContext(Dispatchers.EDT) { provider.createEditor (project, file) }
    return try {
      readAction { editor.structureViewBuilder }
    }
    finally {
      withContext(Dispatchers.EDT) { Disposer.dispose(editor) }
    }
  }

  /**
   * The project of [file] for [dataContext]: the project of a text editor, else the context project of another editor,
   * else the guess of [ProjectLocator]. A project outside the frame of [project] gives [project].
   */
  @ApiStatus.Internal
  fun fileProjectOf(dataContext: DataContext, file: VirtualFile?): Project {
    val editor = (PlatformCoreDataKeys.FILE_EDITOR.getData(dataContext) ?: PlatformDataKeys.LAST_ACTIVE_FILE_EDITOR.getData(dataContext))
      ?.takeIf { file == null || it.file == file }
    return fileProjectOf(editor, CommonDataKeys.PROJECT.getData(dataContext), file)
  }

  private fun fileProjectOf(editor: FileEditor?, contextProject: Project?, file: VirtualFile?): Project {
    val candidate = (editor as? TextEditor)?.editor?.project
                    ?: contextProject?.takeIf { editor != null }
                    ?: file?.let { ProjectLocator.getInstance().guessProjectForFile(it) }
    return candidate?.let(::frameProject) ?: project
  }

  /** [candidate] if it is a live project of the frame of [project], else `null`. */
  private fun frameProject(candidate: Project): Project? {
    return candidate.takeIf { !it.isDisposed && IdeFrameGuests.frameOwnerOf(it) === project }
  }

  private class Target(@JvmField val project: Project, @JvmField val file: VirtualFile?)

  private val isStructureViewShowing: Boolean
    get() {
      val windowManager = getInstance(project)
      val toolWindow = windowManager.getToolWindow(ToolWindowId.STRUCTURE_VIEW)
      // it means that window is registered
      return toolWindow != null && toolWindow.isVisible
    }

  private inner class ContentPanel : JPanel(BorderLayout()), UiDataProvider {
    override fun uiDataSnapshot(sink: DataSink) {
      sink[WRAPPER_DATA_KEY] = this@StructureViewWrapperImpl
      sink[QuickActionProvider.KEY] = myStructureView as? QuickActionProvider
    }
  }

  companion object {
    @JvmField
    @Topic.AppLevel
    val STRUCTURE_CHANGED: Topic<Runnable> = Topic("structure view changed", Runnable::class.java,
                                                   Topic.BroadcastDirection.NONE)

    private const val STRUCTURE_VIEW_ACTION_GROUP_ID: String = "Structure.ViewOptions"

    private val LOG = Logger.getInstance(StructureViewWrapperImpl::class.java)
    private val WRAPPER_DATA_KEY = DataKey.create<StructureViewWrapper>("WRAPPER_DATA_KEY")
    private const val REFRESH_TIME = 100 // time to check if a context file selection is changed or not
    private const val REBUILD_TIME = 100L // time to wait and merge requests to rebuild a tree model

    private fun getTargetVirtualFile(asyncDataContext: DataContext): VirtualFile? {
      val explicitlySpecifiedFile = LangDataKeys.STRUCTURE_VIEW_TARGET_FILE_KEY.getData(asyncDataContext)
      // explicitlySpecifiedFile == null           means no value was specified for this key
      // explicitlySpecifiedFile.isEmpty() == true means target virtual file (and structure view itself) is explicitly suppressed
      if (explicitlySpecifiedFile != null) {
        return explicitlySpecifiedFile.orElse(null)
      }
      val commonFiles = CommonDataKeys.VIRTUAL_FILE_ARRAY.getData(asyncDataContext)
      val project = CommonDataKeys.PROJECT.getData(asyncDataContext)
      return when {
        AppMode.isRemoteDevHost() && project != null && FileEditorManager.getInstance(project).selectedFiles.isNotEmpty() -> {
          // In RD, when focus is set to a frontend-component (e.g., tabs, editors, notification tool window),
          // on the backend it can be set to anything, unfortunately.
          // So we fall back to the active editor, or else the structure view may stop updating completely.
          FileEditorManager.getInstance(project).selectedFiles.firstOrNull()
        }
        commonFiles != null && commonFiles.size == 1 -> commonFiles[0]
        else -> null
      }
    }

    private fun loggedRun(message: String, task: Runnable): Boolean {
      val startTimeNs = System.nanoTime()
      return try {
        if (LOG.isTraceEnabled) LOG.trace("$message: started")
        task.run()
        true
      }
      catch (_: ProcessCanceledException) {
        LOG.debug(message, ": canceled")
        false
      }
      catch (throwable: Throwable) {
        LOG.warn(message, throwable)
        false
      }
      finally {
        if (LOG.isTraceEnabled) LOG.trace("$message: finished in ${(System.nanoTime() - startTimeNs) / 1000000} ms")
      }
    }

    /**
     * Get a view options action group.
     * It could be either a registered `Structure.ViewOption` action group or a dynamic unregistered action group.
     *  * It will be the registered group if and only if the IDE is running in RemoteDev.
     *    It allows synchronizing action between backend and frontend
     *  * Otherwise, it will be the unregistered dynamic action group.
     *    It forces IDE not to force actions (for CWM)
     */
    private fun getOrCopyViewOptionsGroup(): DefaultActionGroup =
      if (AppMode.isRemoteDevHost())
        ActionManager.getInstance().getAction(STRUCTURE_VIEW_ACTION_GROUP_ID) as DefaultActionGroup
      else DefaultActionGroup(IdeBundle.message("group.view.options"), null, AllIcons.Actions.GroupBy)
        .apply { isPopup = true }
  }

  private fun getFocusOwner(): Component? {
    val focusOwner = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner
    if (focusOwner != null || !AppMode.isRemoteDevHost()) return focusOwner
    return FileEditorManager.getInstance(project).selectedTextEditor?.contentComponent
  }
}
