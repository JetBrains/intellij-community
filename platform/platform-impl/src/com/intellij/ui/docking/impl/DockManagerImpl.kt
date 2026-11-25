// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplacePutWithAssignment", "ReplaceGetOrSet")

package com.intellij.ui.docking.impl

import com.intellij.ide.ui.UISettings
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.impl.InternalUICustomization
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorComposite
import com.intellij.openapi.fileEditor.FileEditorManagerKeys
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.impl.DockableEditor
import com.intellij.openapi.fileEditor.impl.DockableEditorContainerFactory
import com.intellij.openapi.fileEditor.impl.DockableEditorTabbedContainer
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.impl.createEditorDockContainer
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager
import com.intellij.openapi.fileEditor.workspace.impl.EDITOR_DOCK_MEMBER_ATTRIBUTE
import com.intellij.openapi.fileEditor.workspace.impl.WorkspaceEditorDockContainerFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectCloseListener
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.ui.popup.PopupCornerType
import com.intellij.openapi.util.ActionCallback
import com.intellij.openapi.util.BusyObject
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.openapi.wm.IdeFrame
import com.intellij.openapi.wm.IdeGlassPaneUtil
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.openapi.wm.impl.executeOnCancelInEdt
import com.intellij.openapi.workspace.LegacyWorkspaceHostApi
import com.intellij.openapi.workspace.Workspace
import com.intellij.openapi.workspace.impl.memberKey
import com.intellij.openapi.workspace.workspaceOrNull
import com.intellij.platform.util.coroutines.childScope
import com.intellij.ui.ComponentUtil
import com.intellij.ui.ScreenUtil
import com.intellij.ui.WindowRoundedCornersManager
import com.intellij.ui.awt.DevicePoint
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.docking.DockContainer
import com.intellij.ui.docking.DockContainer.ContentResponse
import com.intellij.ui.docking.DockContainerFactory
import com.intellij.ui.docking.DockManager
import com.intellij.ui.docking.DockableContent
import com.intellij.ui.docking.DockableContentContainer
import com.intellij.ui.docking.DragSession
import com.intellij.ui.drag.DialogDragImageView
import com.intellij.ui.drag.DialogWithImage
import com.intellij.ui.drag.DragImageView
import com.intellij.ui.drag.GlassPaneDragImageView
import com.intellij.util.IconUtil
import com.intellij.util.containers.sequenceOfNotNull
import com.intellij.util.ui.EdtInvocationManager
import com.intellij.util.ui.ImageUtil
import com.intellij.util.ui.StartupUiUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import org.jdom.Element
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Contract
import java.awt.Component
import java.awt.Graphics
import java.awt.Image
import java.awt.Rectangle
import java.awt.Window
import java.awt.event.MouseEvent
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Predicate
import javax.swing.Icon
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.SwingConstants
import javax.swing.SwingUtilities

/** The detached windows of a workspace. Until the trees join, each window has the project of its tree. */
@ApiStatus.Internal
@Suppress("NonDefaultConstructor")
@State(name = "WorkspaceDockManager", storages = [Storage(StoragePathMacros.PRODUCT_WORKSPACE_FILE)], getStateRequiresEdt = true)
class DockManagerImpl(@JvmField internal val workspace: Workspace, private val coroutineScope: CoroutineScope)
  : DockManager(), PersistentStateComponent<Element> {
  private val factories = HashMap<String, DockContainerFactory>()

  /** The registered factories of each type, in the order of the registration. [factories] holds the last one. */
  private val registeredFactories = HashMap<String, ArrayList<DockContainerFactory>>()

  private val containers = HashSet<DockContainer>()

  /** The member project that registered each container through [register] with a project. */
  private val containerOwners = HashMap<DockContainer, Project>()
  private val containerToWindow = HashMap<DockContainer, DockWindow>()
  private var currentDragSession: MyDragSession? = null
  private val dragSessionListeners = CopyOnWriteArrayList<DockDragSessionListener>()

  private val busyObject: BusyObject.Impl = object : BusyObject.Impl() {
    override fun isReady(): Boolean = currentDragSession == null
  }

  private var windowIdCounter = 1

  /** The saved windows that no factory restored yet: of a type with no factory, or of a member that is not open. */
  private val pendingWindows = ArrayList<Element>()

  /** The projects that close. [pendingWindows] holds their windows, so [getState] skips the live ones. */
  private val closingProjects = HashSet<Project>()

  init {
    ApplicationManager.getApplication().messageBus.connect(coroutineScope).subscribe(ProjectCloseListener.TOPIC, object : ProjectCloseListener {
      override fun projectClosingBeforeSave(project: Project) {
        keepWindowsOf(project)
      }

      override fun projectClosed(project: Project) {
        closingProjects.remove(project)
      }
    })
  }

  companion object {
    @Deprecated("Prefer using FileEditorManagerKeys.SHOW_NORTH_PANEL",
                replaceWith = ReplaceWith("FileEditorManagerKeys.SHOW_NORTH_PANEL",
                                          imports = ["com.intellij.openapi.fileEditor.FileEditorManagerKeys"]))
    val SHOW_NORTH_PANEL: Key<Boolean> = FileEditorManagerKeys.SHOW_NORTH_PANEL

    @Deprecated("Prefer using FileEditorManagerKeys.WINDOW_DIMENSION_KEY",
                replaceWith = ReplaceWith("FileEditorManagerKeys.WINDOW_DIMENSION_KEY",
                                          imports = ["com.intellij.openapi.fileEditor.FileEditorManagerKeys"]))
    val WINDOW_DIMENSION_KEY: Key<String> = FileEditorManagerKeys.WINDOW_DIMENSION_KEY

    private fun getWindowDimensionKey(content: DockableContent<*>): String? {
      return if (content is DockableEditor) getWindowDimensionKey(content.file) else null
    }

    private fun getWindowDimensionKey(file: VirtualFile): String? = FileEditorManagerKeys.WINDOW_DIMENSION_KEY.get(file)

    @JvmStatic
    fun isNorthPanelVisible(uiSettings: UISettings): Boolean = uiSettings.showNavigationBar && !uiSettings.presentationMode

    @JvmStatic
    fun isNorthPanelAvailable(editors: List<FileEditor>): Boolean {
      for (editor in editors) {
        val value = FileEditorManagerKeys.SHOW_NORTH_PANEL.get(editor)
        if (value != null) return value
      }
      return true
    }
  }

  internal fun removeContainer(container: DockContainer) {
    containers.remove(container)
    containerOwners.remove(container)
  }

  fun addDragSessionListener(listener: DockDragSessionListener, parentDisposable: Disposable) {
    dragSessionListeners.add(listener)
    Disposer.register(parentDisposable) { dragSessionListeners.remove(listener) }
    val activeSession = currentDragSession
      ?: if (listener.isCrossProjectDropTarget()) {
        getOtherProjectDockManagers().firstNotNullOfOrNull { it.currentDragSession }
      }
      else {
        null
      }
    activeSession?.let { session ->
      listener.sessionStarted(session.content)
    }
  }

  override fun register(container: DockContainer, parentDisposable: Disposable) {
    containers.add(container)
    Disposer.register(parentDisposable) { containers.remove(container) }
  }

  /** Registers [container] of [project]. Only the containers of [project] and the workspace query give it. */
  fun register(container: DockContainer, project: Project, parentDisposable: Disposable) {
    containers.add(container)
    containerOwners.put(container, project)
    Disposer.register(parentDisposable) { removeContainer(container) }
  }

  fun register(container: DockContainer, coroutineScope: CoroutineScope) {
    containers.add(container)
    executeOnCancelInEdt(coroutineScope) { containers.remove(container) }
  }

  override fun register(id: String, factory: DockContainerFactory, parentDisposable: Disposable) {
    registeredFactories.getOrPut(id) { ArrayList() }.add(factory)
    factories.put(id, factory)
    Disposer.register(parentDisposable) { unregister(id, factory) }
    restoreWindows(takePendingWindows { contentTypeOf(it) == id }, requestFocus = true)
  }

  /** Removes [factory] of the type [id]. The last factory of [id] that stays registered serves the type again. */
  private fun unregister(id: String, factory: DockContainerFactory) {
    val registered = registeredFactories.get(id) ?: return
    registered.remove(factory)
    if (registered.isEmpty()) {
      registeredFactories.remove(id)
    }
    if (factories.get(id) === factory) {
      val last = registered.lastOrNull()
      if (last == null) {
        factories.remove(id)
      }
      else {
        factories.put(id, last)
      }
    }
  }

  /** Adds the editor factory of [project] and restores the windows of its key. */
  internal fun registerEditorFactory(project: Project, factory: DockableEditorContainerFactory, parentDisposable: Disposable) {
    val type = DockableEditorContainerFactory.TYPE
    val dispatcher = factories.get(type) as? WorkspaceEditorDockContainerFactory
                     ?: WorkspaceEditorDockContainerFactory(workspace).also { factories.put(type, it) }
    dispatcher.add(project, factory)
    Disposer.register(parentDisposable) {
      dispatcher.remove(project, factory)
      if (dispatcher.isEmpty) {
        factories.remove(type, dispatcher)
      }
    }
    val key = workspace.memberKey(project)
    restoreWindows(takePendingWindows { contentTypeOf(it) == type && memberKeyOf(it) == key }, requestFocus = true)
  }

  /**
   * The containers of the main window, the registered containers and the detached windows of [project].
   * A container registered with no project is in the result of each project.
   * The query creates no file editor manager: before the editor startup of [project], the result has no main container.
   */
  fun containersOf(project: Project): Set<DockContainer> {
    val result = LinkedHashSet<DockContainer>()
    if (!project.isDefault) {
      FileEditorManagerEx.getInstanceExIfCreated(project)?.dockContainer?.let(result::add)
    }
    for (container in containers) {
      val owner = containerOwners.get(container)
      if (owner == null || owner === project) {
        result.add(container)
      }
    }
    for ((container, window) in containerToWindow) {
      if (window.project === project) {
        result.add(container)
      }
    }
    return result
  }

  /** The container of [c] among the containers of [project]. */
  @Contract("_, null, _ -> null")
  fun getContainerFor(project: Project, c: Component?, filter: Predicate<in DockContainer>): DockContainer? {
    return findContainerFor(containersOf(project).asSequence(), c, filter)
  }

  /** Restores the windows of [project] from a task context. */
  fun restoreWindowsOf(project: Project, state: Element, requestFocus: Boolean) {
    val key = workspace.memberKey(project)
    val windows = state.getChildren("window").filter { memberKeyOf(it) == key }
    skipSavedWindowIds(windows)
    restoreWindows(windows, requestFocus)
  }

  override fun getContainers(): Set<DockContainer> = getAllContainers().toSet()

  override fun getIdeFrame(container: DockContainer): IdeFrame? {
    return ComponentUtil.findUltimateParent(container.containerComponent) as? IdeFrame
  }

  // IdeFocusManager takes a project, and the frame of the workspace is the frame of the host project
  @OptIn(LegacyWorkspaceHostApi::class)
  override fun getDimensionKeyForFocus(key: String): String {
    val owner = IdeFocusManager.getInstance(workspace.hostProject).focusOwner ?: return key
    val window = containerToWindow.get(getContainerFor(owner) { _ -> true })
    return if (window == null) key else "$key#${window.id}"
  }

  @Contract("null, _ -> null")
  override fun getContainerFor(c: Component?, filter: Predicate<in DockContainer>): DockContainer? {
    return findContainerFor(getAllContainers(), c, filter)
  }

  private fun findContainerFor(containers: Sequence<DockContainer>, c: Component?, filter: Predicate<in DockContainer>): DockContainer? {
    if (c == null) {
      return null
    }

    for (eachContainer in containers) {
      if (SwingUtilities.isDescendingFrom(c, eachContainer.containerComponent) && filter.test(eachContainer)) {
        return eachContainer
      }
    }
    val parent = ComponentUtil.findUltimateParent(c)
    for (eachContainer in containers) {
      if (parent === ComponentUtil.findUltimateParent(eachContainer.containerComponent) && filter.test(eachContainer)) {
        return eachContainer
      }
    }
    return null
  }

  override fun createDragSession(mouseEvent: MouseEvent, content: DockableContent<*>): DragSession {
    stopCurrentDragSession()
    for (container in getAllContainers()) {
      if (container.isEmpty && container.isDisposeWhenEmpty) {
        containerToWindow.get(container)?.setTransparent(true)
      }
    }
    val session = MyDragSession(mouseEvent, content)
    currentDragSession = session
    for (listener in getDragSessionListeners()) {
      listener.sessionStarted(content)
    }
    return session
  }

  fun stopCurrentDragSession() {
    val session = currentDragSession ?: return

    for (listener in getDragSessionListeners()) {
      listener.sessionFinished(session.content)
    }

    session.cancelSession()
    currentDragSession = null
    busyObject.onReady()
    for (container in getAllContainers()) {
      if (!container.isEmpty) {
        containerToWindow.get(container)?.setTransparent(false)
      }
    }
  }

  internal val ready: ActionCallback
    get() = busyObject.getReady(this)

  private inner class MyDragSession(mouseEvent: MouseEvent, val content: DockableContent<*>) : DragSession {
    private val view: DragImageView
    private var dragImage: Image?
    private val defaultDragImage: Image
    val startDragContainer: DockContainer? = getContainerFor(mouseEvent.component) { true }
    private var currentOverContainer: DockContainer? = null

    init {
      val buffer = ImageUtil.toBufferedImage(content.previewImage)
      val requiredSize = 220.0
      val width = buffer.getWidth(null).toDouble()
      val height = buffer.getHeight(null).toDouble()
      val ratio = if (width > height) requiredSize / width else requiredSize / height
      defaultDragImage = buffer.getScaledInstance((width * ratio).toInt(), (height * ratio).toInt(), Image.SCALE_SMOOTH)
      dragImage = defaultDragImage
      view = if (StartupUiUtil.isWaylandToolkit()) {
        GlassPaneDragImageView(IdeGlassPaneUtil.find(mouseEvent.component))
      }
      else {
        DialogDragImageView(DragImageDialog(ComponentUtil.getWindow(mouseEvent.component), defaultDragImage))
      }
      setLocationFrom(mouseEvent)
      view.show()
    }

    private fun setLocationFrom(me: MouseEvent) {
      val devicePoint = DevicePoint(me)
      val showPoint = devicePoint.locationOnScreen
      val size = view.size
      showPoint.x -= size.width / 2
      showPoint.y -= size.height / 2
      view.location = showPoint
    }

    override fun getResponse(e: MouseEvent): ContentResponse {
      val point = DevicePoint(e)
      for (each in getDragTargetContainers().sortedByDescending { it.dropPriority }) {
        val rec = each.acceptArea
        if (rec.contains(point)) {
          val component = each.containerComponent
          if (component.graphicsConfiguration != null) {
            val response = each.getContentResponse(content, point.toRelativePoint(component))
            if (response.canAccept()) {
              return response
            }
          }
        }
      }
      return ContentResponse.DENY
    }

    override fun process(e: MouseEvent) {
      val devicePoint = DevicePoint(e)
      var img: Image? = null
      if (e.id == MouseEvent.MOUSE_DRAGGED) {
        val over = findContainerFor(devicePoint, content)
        if (currentOverContainer != null && currentOverContainer !== over) {
          currentOverContainer!!.resetDropOver(content)
          currentOverContainer = null
        }
        if (currentOverContainer == null && over != null) {
          currentOverContainer = over
          val point = devicePoint.toRelativePoint(over.containerComponent)
          img = currentOverContainer!!.startDropOver(content, point)
        }
        if (currentOverContainer != null) {
          val point = devicePoint.toRelativePoint(currentOverContainer!!.containerComponent)
          img = currentOverContainer!!.processDropOver(content, point)
        }
        if (img == null) {
          img = defaultDragImage
        }
        if (img !== dragImage) {
          dragImage = img
          view.image = dragImage!!
        }
        setLocationFrom(e)
      }
      else if (e.id == MouseEvent.MOUSE_RELEASED) {
        val currentOverContainer = currentOverContainer
        if (currentOverContainer == null) {
          // This relative point might be relative to a component on a different screen, with a different DPI scaling factor than
          // the target location. Ideally, we should pass the DevicePoint to createNewDockContainerFor, but that will change the API. We'll
          // fix it up inside createNewDockContainerFor
          val point = RelativePoint(e)
          if (content is DockableContentContainer) {
            content.add(point)
          }
          else {
            createNewDockContainerFor(content, point)
          }
          e.consume() //Marker for DragHelper: drag into a separate window is not tabs reordering
        }
        else {
          val point = devicePoint.toRelativePoint(currentOverContainer.containerComponent)
          currentOverContainer.add(content, point)
          // marker for DragHelper, not 'refined' drop in tab-set shouldn't affect ABC-order setting
          if (currentOverContainer is DockableEditorTabbedContainer && currentOverContainer.currentDropSide == SwingConstants.CENTER) {
            e.consume()
          }
        }
        stopCurrentDragSession()
      }
    }

    override fun cancel() {
      stopCurrentDragSession()
    }

    fun cancelSession() {
      view.hide()
      if (currentOverContainer != null) {
        currentOverContainer!!.resetDropOver(content)
        currentOverContainer = null
      }
    }
  }

  private class DragImageDialog(owner: Window?, initialImage: Image) : JDialog(owner), DialogWithImage {
    private val imageContainer: JLabel

    override var image: Image? = initialImage
      set(value) {
        field = value
        imageContainer.icon = value?.let { IconUtil.createImageIcon(it) }
        pack()
      }

    init {
      isUndecorated = true
      val observer = this
      imageContainer = JLabel(object : Icon {
        override fun getIconWidth(): Int = initialImage.getWidth(observer)

        override fun getIconHeight(): Int = initialImage.getHeight(observer)

        @Synchronized
        override fun paintIcon(c: Component, g: Graphics, x: Int, y: Int) {
          StartupUiUtil.drawImage(g, initialImage, x, y, sourceBounds = null, op = null, observer = observer)
        }
      })
      contentPane = imageContainer
      pack()

      if (InternalUICustomization.getInstance()?.isRoundedTabDuringDrag == true) {
        WindowRoundedCornersManager.setRoundedCorners(this, PopupCornerType.RoundedWindow)
      }
    }

    override fun setVisible(isVisible: Boolean) {
      super.setVisible(isVisible)
      if (isVisible) {
        val windowManager = WindowManagerEx.getInstanceEx()
        windowManager.setAlphaModeEnabled(this, true)
        windowManager.setAlphaModeRatio(this, 0.1f)
      }
    }
  }

  /**
   * Returns the editor containers that take a drop at [devicePoint], in the order in which a dragged editor tab asks them.
   * The container of the window of [source] goes first, as the container where a drag of an editor tab started does.
   */
  internal fun getEditorDropContainers(devicePoint: DevicePoint, source: Component): List<DockableEditorTabbedContainer> {
    val containers = getOrderedDragTargetContainers(getContainerFor(source) { true })
      .filterIsInstance<DockableEditorTabbedContainer>()
    return (containers.filter { it.acceptArea.contains(devicePoint) } +
            containers.filter { it.acceptAreaFallback.contains(devicePoint) }).distinct()
  }

  private fun findContainerFor(devicePoint: DevicePoint, content: DockableContent<*>): DockContainer? {
    val containers = getOrderedDragTargetContainers(currentDragSession?.startDragContainer)
    for (each in containers) {
      val rec = each.acceptArea
      if (rec.contains(devicePoint) && each.getContentResponse(content, devicePoint.toRelativePoint(each.containerComponent)).canAccept()) {
        return each
      }
    }
    for (each in containers) {
      val rec = each.acceptAreaFallback
      if (rec.contains(devicePoint) && each.getContentResponse(content, devicePoint.toRelativePoint(each.containerComponent)).canAccept()) {
        return each
      }
    }
    return null
  }

  private fun getOrderedDragTargetContainers(startDragContainer: DockContainer?): List<DockContainer> {
    val containers = getDragTargetContainers().toMutableList()
    getFileManagerContainer()?.let(containers::add)

    if (startDragContainer != null) {
      containers.remove(startDragContainer)
      containers.add(0, startDragContainer)
    }
    // A container that covers another one comes first, whatever the drag started from: the editor container takes
    // every point inside its own bounds, so a container above the editor area is reached only by its priority.
    containers.sortByDescending { it.dropPriority }
    return containers
  }

  private fun getFactory(type: String): DockContainerFactory {
    return requireNotNull(factories.get(type)) {
      "No factory for content type=$type"
    }
  }

  fun createNewDockContainerFor(content: DockableContent<*>, point: RelativePoint) {
    val container = getFactory(content.dockContainerType).createContainer(content)

    val file: VirtualFile? = (content as? DockableEditor)?.file
    val canReopenWindow = FileEditorManagerKeys.REOPEN_WINDOW.get(file, true)
    val window = createWindowFor(dimensionKey = getWindowDimensionKey(content = content),
                                 id = null,
                                 container = container,
                                 canReopenWindow = canReopenWindow,
                                 project = projectOf(container))

    val isSingletonEditorInWindow = (content as? DockableEditor)?.isSingletonEditorInWindow ?: false
    if (!isSingletonEditorInWindow) {
      window.setupToolWindowPane()
    }
    val isNorthPanelAvailable = (content as? DockableEditor)?.isNorthPanelAvailable ?: true
    if (isNorthPanelAvailable) {
      window.setupNorthPanel()
    }

    val size = content.preferredSize
    // The given relative point might be relative to a component on a different screen, using different DPI screen coordinates. Convert to
    // device coordinates first. Ideally, we would be given a DevicePoint
    val showPoint = DevicePoint(point).locationOnScreen
    showPoint.x -= size.width / 2
    showPoint.y -= size.height / 2
    val target = Rectangle(showPoint, size)
    ScreenUtil.moveRectangleToFitTheScreen(target)
    ScreenUtil.cropRectangleToFitTheScreen(target)
    window.setLocation(target.location)
    window.dockContentUiContainer.preferredSize = target.size
    window.show(false)
    window.getFrame().pack()
    container.add(content, RelativePoint(target.location))
    SwingUtilities.invokeLater { window.uiContainer.preferredSize = null }
  }

  internal fun createNewDockContainerFor(
    file: VirtualFile,
    fileEditorManager: FileEditorManagerImpl,
    isSingletonEditorInWindow: Boolean,
    openFile: (EditorWindow) -> FileEditorComposite,
  ): FileEditorComposite {
    val container = createEditorDockContainer(
      fileEditorManager = fileEditorManager,
      loadingState = false,
      coroutineScope = coroutineScope.childScope(),
      isSingletonEditorInWindow = isSingletonEditorInWindow,
    )

    // Order is important here.
    // Create the dock window, then create the editor window.
    // That way, any listeners can check to see if the parent window is floating.
    val window = createWindowFor(dimensionKey = getWindowDimensionKey(file = file),
                                 id = null,
                                 container = container,
                                 canReopenWindow = FileEditorManagerKeys.REOPEN_WINDOW.get(file, true),
                                 project = projectOf(container))
    if (!ApplicationManager.getApplication().isHeadlessEnvironment && !ApplicationManager.getApplication().isUnitTestMode) {
      window.show(true)
    }

    val editorWindow = container.splitters.getOrCreateCurrentWindow(file)
    val result = openFile(editorWindow)

    if (!isSingletonEditorInWindow) {
      window.setupToolWindowPane()
    }
    val isNorthPanelAvailable = isNorthPanelAvailable(result.allEditors)
    if (result is EditorComposite && !result.isAvailable()) {
      // The editors say whether the window has the north panel. An open that does not wait for them has none yet.
      result.coroutineScope.launch(Dispatchers.EDT + ModalityState.any().asContextElement()) {
        result.waitForAvailable()
        if (isNorthPanelAvailable(result.allEditors)) {
          window.setupNorthPanel()
        }
      }
    }
    else if (isNorthPanelAvailable) {
      window.setupNorthPanel()
    }

    container.add(
      DockableEditor(
        img = null,
        file = file,
        presentation = Presentation(file.name),
        preferredSize = editorWindow.size,
        isPinned = editorWindow.isFilePinned(file = file),
        isSingletonEditorInWindow = isSingletonEditorInWindow,
        isNorthPanelAvailable = isNorthPanelAvailable,
      ),
      null
    )
    SwingUtilities.invokeLater { window.uiContainer.preferredSize = null }
    return result
  }

  private fun createWindowFor(
    dimensionKey: String?,
    id: String?,
    container: DockContainer,
    canReopenWindow: Boolean,
    project: Project,
  ): DockWindow {
    val windowId = id ?: (windowIdCounter++).toString()
    val coroutineScope = coroutineScope.childScope("DockWindow #$windowId")
    val window = DockWindow(dockManager = this,
                            project = project,
                            coroutineScope = coroutineScope,
                            dimensionKey = dimensionKey,
                            id = windowId,
                            container = container,
                            isDialog = container is DockContainer.Dialog,
                            supportReopen = canReopenWindow)
    containerToWindow.put(container, window)
    coroutineScope.coroutineContext.job.invokeOnCompletion {
      containerToWindow.remove(container)
      if (container is Disposable) {
        Disposer.dispose(container)
      }
    }
    return window
  }

  /** The project of the tree of [container]: the project of an editor container, else the host project of the workspace. */
  // a container with no editor tree is in the frame of the host project
  @OptIn(LegacyWorkspaceHostApi::class)
  private fun projectOf(container: DockContainer): Project {
    return (container as? DockableEditorTabbedContainer)?.splitters?.manager?.project ?: workspace.hostProject
  }

  private fun getOrCreateWindowFor(id: String, container: DockContainer): DockWindow {
    val containerProject = projectOf(container)
    val existingWindow = containerToWindow.values.firstOrNull { it.id == id && it.project === containerProject }
    if (existingWindow != null) {
      val oldContainer = existingWindow.replaceContainer(container)
      containerToWindow.remove(oldContainer)
      containerToWindow.put(container, existingWindow)
      if (oldContainer is Disposable) {
        Disposer.dispose(oldContainer)
      }
      return existingWindow
    }
    return createWindowFor(dimensionKey = null, id = id, container = container, canReopenWindow = true, project = containerProject)
  }

  override fun getState(): Element {
    val root = Element("state")
    for (container in getAllContainers()) {
      val window = containerToWindow.get(container) ?: continue
      if (window.project in closingProjects) {
        continue
      }
      windowElement(container, window)?.let(root::addContent)
    }
    for (pendingWindow in pendingWindows) {
      root.addContent(pendingWindow.clone())
    }
    return root
  }

  private fun windowElement(container: DockContainer, window: DockWindow): Element? {
    if (!window.supportReopen || container !is DockContainer.Persistent) {
      return null
    }
    val eachWindowElement = Element("window")
    eachWindowElement.setAttribute("id", window.id)
    eachWindowElement.setAttribute("withNorthPanel", window.northPanelAvailable.toString())
    eachWindowElement.setAttribute("withToolWindowPane", (window.toolWindowPane != null).toString())
    val content = Element("content")
    content.setAttribute("type", container.dockContainerType)
    workspace.memberKey(window.project)?.let { content.setAttribute(EDITOR_DOCK_MEMBER_ATTRIBUTE, it) }
    content.addContent(container.state)
    eachWindowElement.addContent(content)
    return eachWindowElement
  }

  /** Keeps the windows of [project] in [pendingWindows], so the state holds them after the windows close. */
  private fun keepWindowsOf(project: Project) {
    for ((container, window) in containerToWindow) {
      if (window.project === project) {
        windowElement(container, window)?.let(pendingWindows::add)
      }
    }
    closingProjects.add(project)
  }

  private fun getAllContainers(): Sequence<DockContainer> {
    return sequenceOfNotNull(getFileManagerContainer()) + containers.asSequence() + containerToWindow.keys
  }

  private fun getDragTargetContainers(): Sequence<DockContainer> {
    val crossProjectContainers = getOtherProjectDockManagers()
      .flatMap { it.containers.asSequence() }
      .filter { (it as? DockDragSessionListener)?.isCrossProjectDropTarget() == true }
    return getAllContainers() + crossProjectContainers
  }

  private fun getDragSessionListeners(): Sequence<DockDragSessionListener> {
    val crossProjectListeners = getOtherProjectDockManagers()
      .flatMap { it.dragSessionListeners.asSequence() }
      .filter { it.isCrossProjectDropTarget() }
    return dragSessionListeners.asSequence() + crossProjectListeners
  }

  /** The dock manager of each other workspace, one time each. */
  // the default project has no frame, and it is the host project only of its own workspace
  @OptIn(LegacyWorkspaceHostApi::class)
  private fun getOtherProjectDockManagers(): Sequence<DockManagerImpl> {
    if (workspace.hostProject.isDefault) return emptySequence()
    val projectManager = ProjectManager.getInstanceIfCreated() ?: return emptySequence()
    return projectManager.openProjects.asSequence()
      .filter { !it.isDisposed && !it.isDefault }
      .mapNotNull { workspaceDockManagerOf(it) }
      .filter { it !== this }
      .distinct()
  }

  private fun workspaceDockManagerOf(project: Project): DockManagerImpl? {
    return project.workspaceOrNull?.serviceIfCreated<DockManager>() as? DockManagerImpl
  }

  /** The main editor container of the active project of the frame. A hidden card is no drop target. */
  // the default project has no frame, and it is the host project only of its own workspace
  @OptIn(LegacyWorkspaceHostApi::class)
  private fun getFileManagerContainer(): DockContainer? {
    return if (workspace.hostProject.isDefault) null else WorkspaceFileEditorManager.getInstance(workspace).dockContainer
  }

  // TODO IJPL-264707: import the detached windows of the old project-level DockManager state
  override fun loadState(state: Element) {
    val windows = state.getChildren("window")
    pendingWindows.clear()
    windows.mapTo(pendingWindows) { it.clone() }
    skipSavedWindowIds(windows)
  }

  /** Sets the window id counter above each numeric id of [windows], so a new window never takes a saved id. */
  private fun skipSavedWindowIds(windows: List<Element>) {
    val maxSavedId = windows.maxOfOrNull { it.getAttributeValue("id")?.toIntOrNull() ?: 0 } ?: 0
    windowIdCounter = maxOf(windowIdCounter, maxSavedId + 1)
  }

  /** Removes the windows that match [predicate] from [pendingWindows] and gives them. */
  private fun takePendingWindows(predicate: (Element) -> Boolean): List<Element> {
    val result = pendingWindows.filter(predicate)
    pendingWindows.removeAll(result)
    return result
  }

  private fun contentTypeOf(windowElement: Element): String? = windowElement.getChild("content")?.getAttributeValue("type")

  private fun memberKeyOf(windowElement: Element): String? {
    return windowElement.getChild("content")?.getAttributeValue(EDITOR_DOCK_MEMBER_ATTRIBUTE)
  }

  private fun restoreWindows(windows: List<Element>, requestFocus: Boolean) {
    for (windowElement in windows) {
      val eachContent = windowElement.getChild("content") ?: continue
      val eachType = eachContent.getAttributeValue("type")
      val factory = factories.get(eachType) as? DockContainerFactory.Persistent ?: continue
      val container = factory.loadContainerFrom(eachContent)

      // If the window already exists, reuse it, otherwise create it. This handles changes in tasks & contexts. When we clear the current
      // context, all open editors are closed, but a floating editor container with a docked tool window will remain open. Switching to a
      // new context will reuse the window and open editors in that editor container. If the new context doesn't use this window, or it's
      // a default clean context, the window will remain open, containing only the docked tool windows.
      val window = getOrCreateWindowFor(windowElement.getAttributeValue("id"), container)

      // If the window already exists, we can't remove the north panel or tool window pane, but we can add them
      if (windowElement.getAttributeValue("withNorthPanel", "true").toBoolean()) {
        window.setupNorthPanel()
      }
      if (windowElement.getAttributeValue("withToolWindowPane", "true").toBoolean()) {
        window.setupToolWindowPane()
      }

      // If the window exists, it's already visible. Don't show multiple times as this will set up additional listeners and window decoration
      EdtInvocationManager.invokeLaterIfNeeded {
        val frame = window.getFrame()
        if (!frame.isVisible) {
          (container as? DockableEditorTabbedContainer)?.focusOnShowing = requestFocus
          frame.isAutoRequestFocus = requestFocus
          try {
            window.show()
          }
          finally {
            frame.isAutoRequestFocus = true
          }
        }
      }
    }
  }
}

/**
 * Register it with [DockManagerImpl.addDragSessionListener].
 */
@ApiStatus.Internal
interface DockDragSessionListener {
  fun isCrossProjectDropTarget(): Boolean = false

  fun sessionStarted(content: DockableContent<*>)

  fun sessionFinished(content: DockableContent<*>)
}
