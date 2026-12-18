// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("LiftReturnOrAssignment")

package com.intellij.openapi.wm.impl

import com.intellij.concurrency.installThreadContext
import com.intellij.ide.GeneralSettings
import com.intellij.ide.RecentProjectsManager
import com.intellij.ide.repaintWhenProjectGradientOffsetChanged
import com.intellij.ide.ui.LafManagerListener
import com.intellij.ide.ui.UISettings
import com.intellij.ide.ui.UISettingsListener
import com.intellij.openapi.Disposable
import com.intellij.openapi.MnemonicHelper
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.actionSystem.impl.MouseGestureManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ApplicationNamesInfo
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.application.impl.InternalUICustomization
import com.intellij.openapi.application.impl.LaterInvocator
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.options.advanced.AdvancedSettings
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.SystemInfoRt
import com.intellij.openapi.wm.IdeFrame
import com.intellij.openapi.wm.IdeGlassPane
import com.intellij.openapi.wm.StatusBar
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.ex.IdeFocusTraversalPolicy
import com.intellij.openapi.wm.ex.IdeFrameEx
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.openapi.wm.impl.IdeFrameImpl.FrameHelper
import com.intellij.openapi.wm.impl.customFrameDecorations.header.CustomWindowHeaderUtil
import com.intellij.openapi.wm.impl.headertoolbar.MainToolbarSlot
import com.intellij.openapi.wm.impl.status.IdeStatusBarImpl
import com.intellij.openapi.workspace.workspace
import com.intellij.platform.ide.CoreUiCoroutineScopeHolder
import com.intellij.platform.ide.menu.installAppMenuIfNeeded
import com.intellij.platform.util.coroutines.childScope
import com.intellij.ui.ActionCenterBalloonLayout
import com.intellij.ui.AppUIUtil
import com.intellij.ui.BalloonLayout
import com.intellij.ui.BalloonLayoutImpl
import com.intellij.ui.ClientProperty
import com.intellij.ui.ExperimentalUI
import com.intellij.ui.JBColor
import com.intellij.ui.ScreenUtil
import com.intellij.ui.WindowResizeListenerEx
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.io.SuperUserStatus.isSuperUserOrNull
import com.intellij.util.messages.SimpleMessageBusConnection
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.StartupUiUtil
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.accessibility.AccessibleContextAccessor
import com.jetbrains.WindowDecorations.CustomTitleBar
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.ApiStatus.Internal
import java.awt.BorderLayout
import java.awt.Rectangle
import java.awt.Window
import java.awt.event.MouseMotionAdapter
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import javax.accessibility.AccessibleContext
import javax.swing.JComponent
import javax.swing.JFrame
import javax.swing.JPanel
import javax.swing.RootPaneContainer
import javax.swing.SwingUtilities
import javax.swing.WindowConstants

private const val INIT_BOUNDS_KEY = "InitBounds"

/** The status text relay of a frame guest while it is in a frame, see [ProjectFrameHelper.addGuest]. EDT only. */
private val GUEST_STATUS_CONNECTION_KEY = Key.create<SimpleMessageBusConnection>("ProjectFrameHelper.guestStatusConnection")

private val LOG: Logger
  get() = logger<ProjectFrameHelper>()

abstract class ProjectFrameHelper internal constructor(
  val frame: IdeFrameImpl,
  loadingState: FrameLoadingState? = null,
  internal val projectFrameTypeId: String? = null,
) : IdeFrameEx, AccessibleContextAccessor, UiDataProvider {
  @Internal
  constructor(frame: IdeFrameImpl) : this(frame = frame, loadingState = null, projectFrameTypeId = null)

  @Suppress("SSBasedInspection")
  @Internal
  @JvmField
  protected val coroutineScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineName("IDE Project Frame"))

  private val isUpdatingTitle = AtomicBoolean()
  private var title: String? = null
  private var fileTitle: String? = null
  private var currentFile: Path? = null
  private var project: Project? = null

  private val glassPane: IdeGlassPaneImpl
  private val frameHeaderHelper: ProjectFrameCustomHeaderHelper
  private val centerComponent: JComponent

  @Internal
  @JvmField
  protected val contentPane: JPanel

  private var statusBar: IdeStatusBarImpl? = null

  private var balloonLayout: BalloonLayout? = null
  private val frameDecorator: IdeFrameDecorator?

  // frame can be activated before a project is assigned to it,
  // so we remember the activation time and report it against the assigned project later
  private var activationTimestamp: Long? = null

  @Volatile
  private var mainToolbarSlotsFlow: MutableStateFlow<List<MainToolbarSlot>>? = MutableStateFlow(emptyList())

  private fun getOrCreateMainToolbarSlotsFlow(): MutableStateFlow<List<MainToolbarSlot>> {
    mainToolbarSlotsFlow?.let { return it }
    synchronized(this) {
      mainToolbarSlotsFlow?.let { return it }
      return MutableStateFlow<List<MainToolbarSlot>>(emptyList()).also { mainToolbarSlotsFlow = it }
    }
  }

  /**
   * Reactive dynamic slots mounted across every [com.intellij.openapi.wm.impl.headertoolbar.MainToolbar] of this frame.
   */
  @get:Internal
  val mainToolbarSlots: StateFlow<List<MainToolbarSlot>>
    get() = getOrCreateMainToolbarSlotsFlow()

  @Internal
  fun setMainToolbarSlots(slots: List<MainToolbarSlot>) {
    @Suppress("UNNECESSARY_SAFE_CALL")
    if (coroutineScope?.isActive == false) return
    getOrCreateMainToolbarSlotsFlow().value = slots.toList()
  }

  /**
   * Completes when the first fill of the main menu may run, see [FrameLoadingState.mainMenuFillPermit].
   */
  internal val mainMenuFillPermit: Job? = loadingState?.mainMenuFillPermit

  init {
    frame.defaultCloseOperation = WindowConstants.DO_NOTHING_ON_CLOSE
    frame.addWindowListener(WindowCloseListener)

    val rootPane = IdeRootPane()
    rootPane.setProjectFrameTypeId(projectFrameTypeId)
    // the Islands gradient also covers the frame below the header
    repaintWhenProjectGradientOffsetChanged(rootPane)
    centerComponent = createCenterComponent()
    contentPane = createContentPane()
    rootPane.contentPane = contentPane

    glassPane = IdeGlassPaneImpl(rootPane, loadingState, coroutineScope.childScope("IdeGlassPane"))
    rootPane.overrideGlassPane(glassPane)

    InternalUICustomization.getInstance()?.attachIdeFrameBackgroundPainter(this, glassPane)

    frame.doSetRootPane(rootPane)

    frameDecorator = IdeFrameDecorator.decorate(frame, glassPane, coroutineScope.childScope("IdeFrameDecorator"))

    IdeRootPaneBorderHelper.install(
      app = ApplicationManager.getApplication(),
      coroutineScope = coroutineScope,
      frame = frame,
      frameDecorator = frameDecorator,
      rootPane = rootPane,
    )
    frameHeaderHelper = coroutineScope.createFrameHeaderHelper(frame, frameDecorator, rootPane)
    installLinuxResizeHandler(coroutineScope, frame, glassPane)

    glassPane.colorfulToolbar = { frameHeaderHelper.isColorfulToolbar() }

    frame.setFrameHelper(object : FrameHelper {
      override fun uiDataSnapshot(sink: DataSink) {
        return this@ProjectFrameHelper.uiDataSnapshot(sink)
      }

      override val accessibleName: String
        get() {
          val builder = StringBuilder()
          project?.let {
            builder.append(it.name)
            builder.append(" - ")
          }
          builder.append(ApplicationNamesInfo.getInstance().fullProductName)
          return builder.toString()
        }

      override val project: Project?
        get() = this@ProjectFrameHelper.project

      override val helper: IdeFrame
        get() = this@ProjectFrameHelper

      override val isInFullScreen: Boolean
        get() = frameDecorator?.isInFullScreen ?: false

      override fun dispose() {
        if (isTemporaryDisposed(frame)) {
          frame.doDispose()
        }
        else {
          this@ProjectFrameHelper.dispose()
        }
      }
    })

    // NB!: the root pane must be set before decorator, which holds its own client properties in a root pane via
    // [com.intellij.openapi.wm.impl.IdeFrameDecorator.notifyFrameComponents]
    // Another important point is that the frame helper must be set before this,
    // as it's used within (e.g., to initialize FloatingMenuBarFlavor).
    frameDecorator?.setStoredFullScreen(getReusedFullScreenState())

    frame.background = JBColor.PanelBackground
    val balloonLayout = ActionCenterBalloonLayout(rootPane, JBUI.insets(8)).also {
      balloonLayout = it
    }

    ApplicationManager.getApplication().messageBus.connect(coroutineScope).subscribe(LafManagerListener.TOPIC, LafManagerListener {
      IdeRootPaneBorderHelper.update(frame.rootPane)
      frame.background = JBColor.PanelBackground
      balloonLayout.queueRelayout()
    })

    if (frame.isVisible) {
      // the frame was reused from an older project and is already activated
      notifyProjectActivation()
    }
  }

  internal open fun CoroutineScope.createFrameHeaderHelper(
    frame: JFrame,
    frameDecorator: IdeFrameDecorator?,
    rootPane: IdeRootPane,
  ): ProjectFrameCustomHeaderHelper {
    return ProjectFrameCustomHeaderHelper(
      app = ApplicationManager.getApplication(),
      coroutineScope = this,
      frame = frame,
      frameDecorator = frameDecorator,
      rootPane = rootPane,
      isLightEdit = false,
      mainMenuActionGroup = null,
      mainToolbarSlots = mainToolbarSlots,
    )
  }

  private fun createContentPane(): JPanel {
    val contentPane = InternalUICustomization.getInstance()?.toolWindowUIDecorator?.createCustomToolWindowPaneHolder() ?: JPanel()

    contentPane.apply {
      layout = BorderLayout()
      background = JBColor.PanelBackground

      // listen to mouse motion events for a11y
      addMouseMotionListener(object : MouseMotionAdapter() {})
      putClientProperty(UIUtil.NO_BORDER_UNDER_WINDOW_TITLE_KEY, true)
    }

    contentPane.add(centerComponent, BorderLayout.CENTER)
    return contentPane
  }

  @Internal
  protected abstract fun createCenterComponent(): JComponent

  companion object {
    @JvmStatic
    fun getFrameHelper(window: Window?): ProjectFrameHelper? {
      if (window == null) {
        return null
      }

      @Suppress("IfThenToElvis")
      val projectFrame = if (window is IdeFrameImpl) {
        window
      }
      else {
        SwingUtilities.getAncestorOfClass(IdeFrameImpl::class.java, window) as? IdeFrameImpl ?: return null
      }
      return projectFrame.frameHelper?.helper as? ProjectFrameHelper
    }

    val superUserSuffix: String?
      get() = if (isSuperUserOrNull != true) null else if (SystemInfoRt.isWindows) "Administrator" else "ROOT"

    internal fun appendTitlePart(sb: StringBuilder, s: String?) {
      appendTitlePart(sb, s, " \u2013 ")
    }
  }

  private val isInitialized = AtomicBoolean()

  // Purpose of delayed init:
  // To show the project frame as early as possible (and start loading the project too),
  // and use it as a "splash screen" during project loading.
  // Show frame → start project loading (performed in a pooled thread) → do UI tasks while the project loads.
  @Internal
  fun init(): JFrame {
    if (!isInitialized.compareAndSet(false, true)) {
      return frame
    }

    createAndConfigureStatusBar()
    val frame = frame
    MnemonicHelper.init(frame)
    frame.focusTraversalPolicy = IdeFocusTraversalPolicy()

    // to show a window thumbnail under Macs
    // http://lists.apple.com/archives/java-dev/2009/Dec/msg00240.html
    if (SystemInfoRt.isMac) {
      frame.iconImage = null
    }
    else {
      if (SystemInfoRt.isLinux) {
        installAppMenuIfNeeded(frame)
      }

      // in production (not from sources) it makes sense only on Linux
      // or on Windows (for products that don't use a native launcher, e.g., MPS)
      AppUIUtil.updateAppWindowIcon(frame)
    }

    InternalUICustomization.getInstance()?.configureMainFrame(frame)

    return frame
  }

  private fun createAndConfigureStatusBar() {
    LOG.info("Creating status bar")

    val statusBar = createStatusBar()
    this.statusBar = statusBar

    fun updateStatusBarVisibility(uiSettings: UISettings = UISettings.shadowInstance) {
      statusBar.isVisible = uiSettings.showStatusBar && !uiSettings.presentationMode
      InternalUICustomization.getInstance()?.onStatusBarVisibilityChanged(centerComponent, statusBar.isVisible)
    }
    ApplicationManager.getApplication().messageBus.connect(coroutineScope).subscribe(UISettingsListener.TOPIC, UISettingsListener(::updateStatusBarVisibility))
    updateStatusBarVisibility()
    this.statusBar = statusBar
    val component = statusBar.component

    if (InternalUICustomization.getInstance()?.statusBarRequired() == true) {
      component?.let {
        contentPane.add(it, BorderLayout.SOUTH)
      }
    }

    LOG.info("Status bar created")
  }

  @Internal
  protected open fun createStatusBar(): IdeStatusBarImpl {
    val addToolWindowWidget = !ExperimentalUI.isNewUI() && !GeneralSettings.getInstance().isSupportScreenReaders
    return IdeStatusBarImpl(coroutineScope, ::project, addToolWindowWidget)
  }

  fun postInit() {
    glassPane.installPainters()
    if (SystemInfoRt.isMac) {
      MouseGestureManager.getInstance().add(this)
    }
  }

  override fun getComponent(): JComponent? = frame.rootPane

  override fun getStatusBar(): IdeStatusBarImpl? = statusBar

  override fun setFrameTitle(text: String) {
    frame.title = text
  }

  override fun setFileTitle(fileTitle: String?, file: Path?) {
    this.fileTitle = fileTitle
    currentFile = file
    updateTitle(project)
  }

  internal fun getCustomTitleBar(): CustomTitleBar? = frameHeaderHelper.getCustomTitleBar()

  protected open fun getTitleInfoProviders(): List<TitleInfoProvider> {
    return TitleInfoProvider.EP.extensionList
  }

  suspend fun updateTitle(title: String, project: Project) {
    val titleInfoProviders = getTitleInfoProviders()
    withContext(Dispatchers.UiWithModelAccess) {
      this@ProjectFrameHelper.title = title
      updateTitle(project = project, titleInfoProviders = titleInfoProviders)
    }
  }

  internal fun updateTitle(project: Project?) {
    updateTitle(project = project, titleInfoProviders = getTitleInfoProviders())
  }

  private fun updateTitle(project: Project?, titleInfoProviders: List<TitleInfoProvider>) {
    if (!isUpdatingTitle.compareAndSet(false, true)) {
      return
    }

    try {
      if (AdvancedSettings.getBoolean("ide.show.fileType.icon.in.titleBar")) {
        // this property requires java.io.File
        frame.rootPane.putClientProperty("Window.documentFile", currentFile?.toFile())
      }

      val builder = StringBuilder()
      appendTitlePart(builder, projectTitle())
      appendTitlePart(builder, fileTitle)
      if (project != null) {
        for (extension in titleInfoProviders) {
          if (extension.isActive(project)) {
            val it = extension.getValue(project)
            if (!it.isEmpty()) {
              appendTitlePart(builder = builder, s = it, separator = " ")
            }
          }
        }
      }
      if (builder.isNotEmpty()) {
        frame.title = builder.toString()
      }
    }
    finally {
      isUpdatingTitle.set(false)
    }
  }

  /**
   * The project part of the title: [title], the title of the frame owner. While the title shows a file of a frame guest,
   * it is the title of that guest, see [IdeFrameGuests.titleProjectOf].
   */
  private fun projectTitle(): String? {
    val frameOwner = project ?: return title
    val named = IdeFrameGuests.titleProjectOf(frameOwner, showsFile = fileTitle != null)
    return if (named === frameOwner) title else FrameTitleBuilder.getInstance().getProjectTitle(named)
  }

  fun updateView() {
    frameHeaderHelper.launchToolbarUpdate()
    updateMainMenuActions()
    updateContentComponents()
  }

  fun updateMainMenuActions() {
    frameHeaderHelper.launchMainMenuActionsUpdate()
  }

  @Internal
  protected open fun updateContentComponents() {
  }

  override fun getCurrentAccessibleContext(): AccessibleContext = frame.accessibleContext

  override fun uiDataSnapshot(sink: DataSink) {
    val project = project
    sink[IdeFrame.KEY] = this
    if (project == null || !project.isInitialized) return
    // a frame that shows guests gives the active one, see WindowManagerEx.getActiveProject
    val active = IdeFrameGuests.activeProjectOf(project)
    sink[CommonDataKeys.PROJECT] = active
    sink[CommonDataKeys.WORKSPACE] = project.workspace
    // The tool windows belong to the project of the frame
    sink[PlatformDataKeys.LAST_ACTIVE_TOOL_WINDOWS] =
      (project.serviceIfCreated<ToolWindowManager>() as? ToolWindowManagerImpl)
        ?.getLastActiveToolWindows()?.toList()?.toTypedArray()
    sink[PlatformDataKeys.LAST_ACTIVE_FILE_EDITOR] =
      (active.serviceIfCreated<FileEditorManager>() as? FileEditorManagerEx)
        ?.selectedEditor
  }

  override fun getProject(): Project? = project

  /**
   * Shows [guest], a frame guest of the project of this frame, in this frame: the status bar shows the status text of [guest].
   * The record of the guests is the window manager, see `WindowManagerEx.addFrameGuest`; this is the UI side of the join.
   */
  @RequiresEdt
  internal open fun addGuest(guest: Project) {
    if (isDisposed() || guest.getUserData(GUEST_STATUS_CONNECTION_KEY) != null) return
    val statusBar = statusBar ?: return
    // the connection ends with the frame, see [dispose], or when the guest leaves
    val connection = guest.messageBus.connect(coroutineScope)
    connection.subscribe(StatusBar.Info.TOPIC, statusBar)
    guest.putUserData(GUEST_STATUS_CONNECTION_KEY, connection)
  }

  /** Takes [guest] out of the UI of this frame, see [addGuest]. */
  @RequiresEdt
  internal open fun removeGuest(guest: Project) {
    guest.getUserData(GUEST_STATUS_CONNECTION_KEY)?.disconnect()
    guest.putUserData(GUEST_STATUS_CONNECTION_KEY, null)
  }

  // any activities that will not access a workspace model
  // without [initializesStatusBar], the caller calls [initializeStatusBar] later
  @Internal
  suspend fun setRawProject(project: Project, initializesStatusBar: Boolean = true) {
    LOG.info("Setting project frame to $project")

    if (this.project === project) {
      LOG.info("Project is already set for the frame $this")
      return
    }

    this.project = project

    withContext(Dispatchers.UiWithModelAccess) {
      applyInitBounds()

      if (initializesStatusBar) {
        initializeStatusBar()
      }
    }
    frameDecorator?.setProject()

    LOG.info("Project frame set to $project")
  }

  /**
   * Starts the progress reporting of the status bar: the clone tasks and the background tasks of the project.
   */
  @RequiresEdt
  internal fun initializeStatusBar() {
    if (statusBar == null) {
      LOG.error("Status bar is null, so it won't be initialized")
    }
    statusBar?.initialize()
  }

  @Internal
  open suspend fun setProject(project: Project) {
    frameHeaderHelper.setProject(project)
    statusBar?.let {
      project.messageBus.simpleConnect().subscribe(StatusBar.Info.TOPIC, it)
    }
    activationTimestamp?.let {
      serviceAsync<RecentProjectsManager>().setActivationTimestamp(project, it)
    }
  }

  @Internal
  @RequiresEdt
  fun setInitBounds(bounds: Rectangle?) {
    if (bounds != null && frame.isInFullScreen) {
      checkForNonsenseBounds("ProjectFrameHelper.setInitBounds.bounds", bounds)
      frame.rootPane.putClientProperty(INIT_BOUNDS_KEY, bounds)
    }
  }

  private fun applyInitBounds() {
    if (isInFullScreen) {
      val bounds = frame.rootPane.getClientProperty(INIT_BOUNDS_KEY)
      frame.rootPane.putClientProperty(INIT_BOUNDS_KEY, null)
      if (bounds is Rectangle) {
        checkForNonsenseBounds("ProjectFrameHelper.applyInitBounds.initBounds", bounds)
        ProjectFrameBounds.getInstance(project!!).markDirty(bounds)
        IDE_FRAME_EVENT_LOG.debug { "Applied init bounds for full screen from client property: $bounds" }
      }
    }
    else {
      val frameBounds = frame.bounds
      checkForNonsenseBounds("ProjectFrameHelper.applyInitBounds.frameBounds", frameBounds)
      ProjectFrameBounds.getInstance(project!!).markDirty(frameBounds)
      IDE_FRAME_EVENT_LOG.debug { "Applied init bounds for non-fullscreen from the frame: $frameBounds" }
    }
  }

  open suspend fun installDefaultProjectStatusBarWidgets(project: Project) {
    statusBar!!.init(project, frame)
  }

  fun appClosing() {
    frameDecorator?.appClosing()
  }

  open fun dispose() {
    mainToolbarSlotsFlow?.value = emptyList()
    // the cancel also disconnects the status text relay of each frame guest, see [addGuest]
    coroutineScope.cancel()
    MouseGestureManager.getInstance().remove(this)
    balloonLayout?.let {
      balloonLayout = null
      (it as BalloonLayoutImpl).dispose()
    }

    frame.removeWindowListener(WindowCloseListener)

    // clear both our and swing hard refs
    if (ApplicationManager.getApplication().isUnitTestMode) {
      frame.rootPane.removeNotify()
    }

    if (!WindowManagerEx.getInstanceEx().isFrameReused(this)) {
      frame.doDispose()
    }

    glassPane.removeAll()
  }

  @Suppress("unused")
  @JvmName("isDisposed")
  internal fun isDisposed(): Boolean = !coroutineScope.isActive

  @ApiStatus.Obsolete
  @JvmName("createDisposable")
  internal fun createDisposable(): Disposable {
    val disposable = Disposer.newDisposable()
    coroutineScope.coroutineContext.job.invokeOnCompletion { Disposer.dispose(disposable) }
    return disposable
  }

  override fun suggestChildFrameBounds(): Rectangle {
    val b = frame.bounds
    b.x += 100
    b.width -= 200
    b.y += 100
    b.height -= 200
    return b
  }

  override fun getBalloonLayout(): BalloonLayout? = balloonLayout

  override fun isInFullScreen(): Boolean = frameDecorator?.isInFullScreen ?: false

  override fun toggleFullScreen(state: Boolean): Job {
    val frameDecorator = frameDecorator
    if (frameDecorator == null || temporaryFixForIdea156004(state)) {
      return CompletableDeferred(value = Unit)
    }
    else {
      return coroutineScope.launch {
        frameDecorator.toggleFullScreen(state)
      }
    }
  }

  fun storeStateForReuse() {
    frame.reusedFullScreenState = frameDecorator != null && frameDecorator.isInFullScreen
  }

  private fun getReusedFullScreenState(): Boolean {
    val reusedFullScreenState = frame.reusedFullScreenState
    frame.reusedFullScreenState = false
    return reusedFullScreenState
  }

  private fun temporaryFixForIdea156004(state: Boolean): Boolean {
    if (SystemInfoRt.isMac) {
      try {
        val modalBlockerField = Window::class.java.getDeclaredField("modalBlocker")
        modalBlockerField.isAccessible = true
        val modalBlocker = modalBlockerField.get(frame) as? Window
        if (modalBlocker != null) {
          ApplicationManager.getApplication().invokeLater({ toggleFullScreen(state) }, ModalityState.nonModal())
          return true
        }
      }
      catch (e: NoSuchFieldException) {
        LOG.error(e)
      }
      catch (e: IllegalAccessException) {
        LOG.error(e)
      }
    }
    return false
  }

  override fun notifyProjectActivation() {
    val currentTimeMillis = System.currentTimeMillis()
    activationTimestamp = currentTimeMillis
    project?.let {
      RecentProjectsManager.getInstance().setActivationTimestamp(project = it, timestamp = currentTimeMillis)
    }
  }

  internal val isTabbedWindow: Boolean
    get() = frameDecorator?.isTabbedWindow ?: false

  internal fun getDecorator(): IdeFrameDecorator? = frameDecorator

  open fun windowClosing(project: Project) {
    CloseProjectWindowHelper().windowClosing(project)
  }
}

@Internal
fun ProjectFrameHelper.updateFullScreenState(isFullScreen: Boolean) {
  if (isFullScreen && FrameInfoHelper.isFullScreenSupportedInCurrentOs()) {
    toggleFullScreen(true)
  }
}

private fun isTemporaryDisposed(frame: RootPaneContainer?): Boolean {
  return ClientProperty.isTrue(frame?.rootPane, ScreenUtil.DISPOSE_TEMPORARY)
}

private fun installLinuxResizeHandler(cs: CoroutineScope, frame: JFrame, glassPane: IdeGlassPane) {
  if (CustomWindowHeaderUtil.hideNativeLinuxTitle(UISettings.shadowInstance)) {
    // Under Wayland, interactive resizing can only be done with the help
    // of the server as soon as it involves the change in the location
    // of the window like resizing from the top/left does.
    // Therefore, resizing is implemented entirely in JBR and does not require
    // any additional work. For other toolkits, we resize programmatically
    // with WindowResizeListenerEx
    val toolkitCannotResizeUndecorated = !StartupUiUtil.isWaylandToolkit()
    if (toolkitCannotResizeUndecorated) {
      val windowResizeListener = WindowResizeListenerEx(glassPane, content = frame, true)
      windowResizeListener.install(cs)
      windowResizeListener.setLeftMouseButtonOnly(true)
    }
  }
}

// static object to ensure that we do not retain a project
private object WindowCloseListener : WindowAdapter() {
  override fun windowClosing(e: WindowEvent) {
    val frame = e.window as? IdeFrameImpl ?: return
    val frameHelper = frame.frameHelper?.helper as? ProjectFrameHelper ?: return
    val project = frameHelper.project ?: return
    if (isTemporaryDisposed(frame) || LaterInvocator.isInModalContext(frame, project)) {
      return
    }

    val app = ApplicationManager.getApplication()
    if (app != null && !app.isDisposed) {
      // The project closing process is also subject to cancellation checks.
      // Here we run the closing process in the scope of the application, so that the user gets the chance to abort a project closing process.
      installThreadContext(service<CoreUiCoroutineScopeHolder>().coroutineScope.coroutineContext, true) {
        frameHelper.windowClosing(project)
      }
    }
  }
}

private fun appendTitlePart(builder: StringBuilder, s: String?, separator: String) {
  if (!s.isNullOrBlank()) {
    if (builder.isNotEmpty()) {
      builder.append(separator)
    }
    builder.append(s)
  }
}
