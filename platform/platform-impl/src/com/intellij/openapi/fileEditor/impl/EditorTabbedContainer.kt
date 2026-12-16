// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplacePutWithAssignment", "ReplaceJavaStaticMethodWithKotlinAnalog")

package com.intellij.openapi.fileEditor.impl

import com.intellij.ide.DataManager
import com.intellij.ide.HelpTooltipManager
import com.intellij.ide.IdeEventQueue
import com.intellij.ide.actions.CloseAction.CloseTarget
import com.intellij.ide.actions.MaximizeEditorInSplitAction
import com.intellij.ide.actions.ShowFilePathAction
import com.intellij.ide.ui.UISettings
import com.intellij.ide.ui.customization.CustomActionsSchema
import com.intellij.ide.ui.customization.CustomisedActionGroup
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.WriteIntentReadAction
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.application.impl.InternalUICustomization
import com.intellij.openapi.application.impl.islands.IslandsTabPainterAdapter
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.ThrottledLogger
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.FileDropManager
import com.intellij.openapi.editor.containsFileDropTargets
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.fileEditor.EditorTabKey
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerKeys
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.editorTabKey
import com.intellij.openapi.fileEditor.history.IdeDocumentHistory
import com.intellij.openapi.fileEditor.impl.tabActions.CloseTab
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.impl.EditorTabKeyImpl
import com.intellij.openapi.fileEditor.workspace.impl.baseTabTitle
import com.intellij.openapi.fileEditor.workspace.impl.refreshTabPresentation
import com.intellij.openapi.fileEditor.workspace.impl.refreshTabTitles
import com.intellij.openapi.fileEditor.workspace.impl.setBaseTabTitle
import com.intellij.openapi.options.advanced.AdvancedSettings
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.ActionCallback
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.SystemInfoRt
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.workspace.LegacyWorkspaceHostApi
import com.intellij.toolWindow.ToolWindowHeader
import com.intellij.ui.ClientProperty
import com.intellij.ui.ColorUtil
import com.intellij.ui.ComponentWithMnemonics
import com.intellij.ui.ExperimentalUI
import com.intellij.ui.GuiUtils
import com.intellij.ui.InplaceButton
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.docking.DockContainer
import com.intellij.ui.docking.DockManager
import com.intellij.ui.docking.DockableContent
import com.intellij.ui.docking.DragSession
import com.intellij.ui.docking.impl.DockManagerImpl.Companion.isNorthPanelAvailable
import com.intellij.ui.tabs.JBTabs
import com.intellij.ui.tabs.JBTabsBorder
import com.intellij.ui.tabs.JBTabsPosition
import com.intellij.ui.tabs.TabInfo
import com.intellij.ui.tabs.TabInfo.DragOutDelegate
import com.intellij.ui.tabs.TabInfoIconHolder
import com.intellij.ui.tabs.TabsListener
import com.intellij.ui.tabs.UiDecorator
import com.intellij.ui.tabs.UiDecorator.UiDecoration
import com.intellij.ui.tabs.impl.DragHelper
import com.intellij.ui.tabs.impl.JBEditorTabs
import com.intellij.ui.tabs.impl.JBEditorTabsBorder
import com.intellij.ui.tabs.impl.JBTabsImpl
import com.intellij.ui.tabs.impl.SingleHeightTabs.Companion.UNSCALED_PREF_HEIGHT
import com.intellij.ui.tabs.impl.TabLabel
import com.intellij.ui.tabs.impl.TabLabel.ActionsPosition
import com.intellij.ui.tabs.impl.TabLayout
import com.intellij.ui.tabs.impl.TabListOptions
import com.intellij.ui.tabs.impl.TabPainterAdapter
import com.intellij.ui.tabs.impl.multiRow.CompressibleMultiRowLayout
import com.intellij.ui.tabs.impl.multiRow.ScrollableMultiRowLayout
import com.intellij.ui.tabs.impl.multiRow.WrapMultiRowLayout
import com.intellij.ui.tabs.impl.singleRow.ScrollableSingleRowLayout
import com.intellij.util.concurrency.EdtScheduler
import com.intellij.util.ui.JBInsets
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.TimedDeadzone
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus.Internal
import java.awt.AWTEvent
import java.awt.AWTException
import java.awt.Color
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Image
import java.awt.Insets
import java.awt.Point
import java.awt.Rectangle
import java.awt.Robot
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.event.AWTEventListener
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.util.concurrent.TimeUnit
import java.util.function.Function
import java.util.function.Supplier
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JTabbedPane
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.TransferHandler

private val LOG = logger<EditorTabbedContainer>()

private val THROTTLED_LOGGER = ThrottledLogger(LOG, TimeUnit.HOURS.toMillis(1))

class EditorTabbedContainer internal constructor(
  private val window: EditorWindow,
  private val coroutineScope: CoroutineScope,
) {
  @JvmField
  @Internal
  val editorTabs: EditorTabs
  private val dragOutDelegate: DragOutDelegate

  init {
    val disposable = Disposer.newDisposable()
    coroutineScope.coroutineContext.job.invokeOnCompletion {
      Disposer.dispose(disposable)
    }

    val editorTabsFactory = EditorTabsFactory.EP_NAME.extensionList.firstOrNull()
    // the tab row shows the tabs of each project, and the factory takes one project: the host project of the frame
    @OptIn(LegacyWorkspaceHostApi::class)
    val hostProject = window.owner.workspace.hostProject
    editorTabs = editorTabsFactory?.create(coroutineScope, disposable, window, hostProject)
                 ?: EditorTabs(coroutineScope = coroutineScope, parentDisposable = disposable, window = window)

    dragOutDelegate = EditorTabbedContainerDragOutDelegate(window = window, editorTabs = editorTabs)

    window.owner.workspace.messageBus.connect(coroutineScope).subscribe(FileEditorManagerListener.WORKSPACE_FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun fileOpened(source: FileEditorManager, file: VirtualFile) {
        editorTabs.updateActive()
      }

      override fun fileClosed(source: FileEditorManager, file: VirtualFile) {
        editorTabs.updateActive()
      }

      override fun selectionChanged(event: FileEditorManagerEvent) {
        editorTabs.updateActive()
      }
    })
    editorTabs.addListener(object : TabsListener {
      override fun tabRemoved(tabToRemove: TabInfo) {
        refreshTabTitles(window.owner, setOf(baseTabTitle(tabToRemove)))
      }
    })
    editorTabs.component.isFocusable = false

    editorTabs.component.transferHandler = EditorTabbedContainerTransferHandler(window)
    editorTabs
      .setPopupGroup(
        /* popupGroup = */ { CustomActionsSchema.getInstance().getCorrectedAction(IdeActions.GROUP_EDITOR_TAB_POPUP) as ActionGroup },
        /* place = */ ActionPlaces.EDITOR_TAB_POPUP,
        /* addNavigationGroup = */ false
      )
      .addTabMouseListener(TabMouseListener(window = window, editorTabs = editorTabs)).presentation
      .setTabLabelActionsMouseDeadzone(TimedDeadzone.NULL).setTabLabelActionsAutoHide(false)

    editorTabs.setSelectionChangeHandler { info, _, doChangeSelection ->
      if (window.isDisposed) {
        return@setSelectionChangeHandler ActionCallback.DONE
      }
      val result = ActionCallback()
      val tabProject = info.composite.project
      val ideDocumentHistory = IdeDocumentHistory.getInstance(tabProject)
      CommandProcessor.getInstance().executeCommand(tabProject, {
        ideDocumentHistory.onSelectionChanged()
        result.notify(doChangeSelection.run())
      }, "EditorChange", null)
      result
    }
    editorTabs.component.addMouseListener(object : MouseAdapter() {
      override fun mouseClicked(e: MouseEvent) {
        if (editorTabs.findInfo(e) != null || window.owner.isFloating) {
          return
        }
        if (!e.isPopupTrigger && SwingUtilities.isLeftMouseButton(e) && e.clickCount == 2) {
          doProcessDoubleClick(e = e, editorTabs = editorTabs, window = window)
        }
      }
    })
  }

  val tabCount: Int
    get() = editorTabs.tabCount

  fun setSelectedIndex(indexToSelect: Int): ActionCallback {
    if (indexToSelect >= editorTabs.tabCount) {
      return ActionCallback.REJECTED
    }
    else {
      return editorTabs.select(info = editorTabs.getTabAt(indexToSelect), requestFocus = true)
    }
  }

  val component: JComponent
    get() = editorTabs.component

  fun removeTabAt(componentIndex: Int, indexToSelect: Int) {
    val info = editorTabs.getTabAt(componentIndex)
    // removing the hidden tab happens at the end of the drag-out, we've already selected the correct tab for this case in dragOutStarted
    if (info.isHidden || !info.composite.project.isOpen || window.isDisposed) {
      editorTabs.removeTabWithoutChangingSelection(info = info)
    }
    else {
      val toSelect = if (indexToSelect >= 0 && indexToSelect < editorTabs.tabCount) editorTabs.getTabAt(indexToSelect) else null
      editorTabs.removeTab(info = info, forcedSelectionTransfer = toSelect)
    }
  }

  val selectedIndex: Int
    get() = editorTabs.selectedInfo?.let { editorTabs.getIndexOf(it) } ?: -1

  fun setForegroundAt(index: Int, color: Color) {
    editorTabs.getTabAt(index).setDefaultForeground(color)
  }

  fun setTextAttributes(index: Int, attributes: TextAttributes?) {
    editorTabs.getTabAt(index).setDefaultAttributes(attributes)
  }

  internal fun setTabLayoutPolicy(policy: Int) {
    when (policy) {
      JTabbedPane.SCROLL_TAB_LAYOUT -> editorTabs.setSingleRow(true)
      JTabbedPane.WRAP_TAB_LAYOUT -> editorTabs.setSingleRow(false)
      else -> throw IllegalArgumentException("Unsupported tab layout policy: $policy")
    }
  }

  internal fun setTabPlacement(tabPlacement: Int) {
    when (tabPlacement) {
      SwingConstants.TOP -> editorTabs.setTabsPosition(JBTabsPosition.top)
      SwingConstants.BOTTOM -> editorTabs.setTabsPosition(JBTabsPosition.bottom)
      SwingConstants.LEFT -> editorTabs.setTabsPosition(JBTabsPosition.left)
      SwingConstants.RIGHT -> editorTabs.setTabsPosition(JBTabsPosition.right)
      UISettings.TABS_NONE -> editorTabs.isHideTabs = true
      else -> throw IllegalArgumentException("Unknown tab placement code=$tabPlacement")
    }
  }

  /**
   * @param ignorePopup if `false` and a context menu is shown currently for some tab, component for which a menu is invoked will be returned
   */
  internal fun getSelectedComponent(ignorePopup: Boolean): Any? {
    return (if (ignorePopup) editorTabs.selectedInfo else editorTabs.targetInfo)?.component
  }

  internal fun insertTab(
    composite: EditorComposite,
    icon: Icon?,
    tooltip: HtmlChunk?,
    indexToInsert: Int,
    selectedEditor: FileEditor?,
    parentDisposable: Disposable,
    holderCreator: (TabInfo) -> TabInfoIconHolder,
  ): TabInfo {
    editorTabs.tabs.firstOrNull { it.editorTabKeyImpl?.composite === composite }?.let {
      return it
    }

    val file = composite.file
    val tab = createTabInfo(
      component = composite.component,
      file = file,
      parentDisposable = parentDisposable,
      window = window,
      editorActionGroup = ActionManager.getInstance().getAction("EditorTabActionGroup"),
      customizer = {
        setBaseTabTitle(it, file.presentableName)
        it.setTooltipText(tooltip)
        if (UISettings.getInstance().showFileIconInTabs) {
          it.setIconHolder(holderCreator(it)).setIcon(icon)
        }
        InternalUICustomization.getInstance()?.aiComponentMarker?.markAiComponent(it.component, file)
      }
    )
    selectedEditor?.tabActions?.let {
      tab.setTabPaneActions(it)
    }

    coroutineScope.launch(ModalityState.any().asContextElement()) {
      refreshTabPresentation(composite)
    }

    tab.setDragOutDelegate(dragOutDelegate)

    editorTabs.addTabSilently(info = tab, index = indexToInsert)
    if (window.owner.deferTabLayout && !editorTabs.isHideTabs) {
      editorTabs.getTabLabel(tab)?.updateTabActions()
    }
    return tab
  }

  /** Adds the restored [tab] at [index]. The tab gets the drag-out delegate of this window. */
  internal fun addRestoredTab(tab: TabInfo, index: Int) {
    tab.setDragOutDelegate(dragOutDelegate)
    editorTabs.addTab(tab, index)
  }

  /** Each tab gets a new key of this window. */
  internal fun setTabs(tabs: List<TabInfo>) {
    for (tab in tabs) {
      tab.setObject(EditorTabKeyImpl(window, tab.composite))
    }
    editorTabs.setTabsFromWindow(tabs)
    for (tab in tabs) {
      tab.setDragOutDelegate(dragOutDelegate)
    }
  }

  val tabs: JBTabs
    get() = editorTabs
}

@Internal
class DockableEditor(
  @JvmField internal val img: Image?,
  @JvmField internal val file: VirtualFile,
  private val presentation: Presentation,
  private val preferredSize: Dimension,
  @JvmField internal val isPinned: Boolean,
  @JvmField internal val isSingletonEditorInWindow: Boolean,
  @JvmField internal val isNorthPanelAvailable: Boolean = true,
  @JvmField internal val isSelected: Boolean = true,
  /** The key of the dragged tab, when it has one. */
  @JvmField internal val tabKey: EditorTabKey? = null,
  /** The index of the dragged tab in its source tabs, or `-1`. */
  @JvmField internal val dragStartIndex: Int = -1,
  /** The identity hash of the source tabs, or `null` when no tab is the source. */
  @JvmField internal val dragSourceTabsHash: Int? = null,
) : DockableContent<VirtualFile?> {
  /** The project of the dragged editor tab. `null` when no editor tab is the source. */
  internal val project: Project?
    get() = (tabKey as? EditorTabKeyImpl)?.composite?.project

  override fun getKey(): VirtualFile = file

  override fun getPreviewImage(): Image? = img

  override fun getPreferredSize(): Dimension = preferredSize

  override fun getDockContainerType(): String = DockableEditorContainerFactory.TYPE

  override fun getPresentation(): Presentation = presentation

  override fun close() {}
}

private fun doProcessDoubleClick(e: MouseEvent, editorTabs: JBTabsImpl, window: EditorWindow) {
  editorTabs.findInfo(e)?.let { info ->
    val composite = info.composite
    if (composite.isPreview) {
      composite.isPreview = false
      window.owner.coroutineScope.launch(ModalityState.any().asContextElement()) {
        refreshTabPresentation(composite)
      }
      return
    }
  }

  if (!AdvancedSettings.getBoolean("editor.maximize.on.double.click") &&
      !AdvancedSettings.getBoolean("editor.maximize.in.splits.on.double.click")) {
    return
  }

  val actionManager = ActionManager.getInstance()

  @Suppress("DEPRECATION")
  val context = DataManager.getInstance().dataContext
  var isEditorMaximized: Boolean? = null
  var areAllToolWindowsHidden: Boolean? = null
  if (AdvancedSettings.getBoolean("editor.maximize.in.splits.on.double.click")) {
    val maximizeEditorInSplit = actionManager.getAction("MaximizeEditorInSplit")
    if (maximizeEditorInSplit != null) {
      val event = AnActionEvent(e, context, ActionPlaces.EDITOR_TAB, Presentation(), actionManager, e.modifiersEx)
      maximizeEditorInSplit.update(event)
      isEditorMaximized = event.presentation.getClientProperty(MaximizeEditorInSplitAction.CURRENT_STATE_IS_MAXIMIZED_KEY)
    }
  }

  if (AdvancedSettings.getBoolean("editor.maximize.on.double.click")) {
    val hideAllToolWindows = actionManager.getAction("HideAllWindows")
    if (hideAllToolWindows != null) {
      val event = AnActionEvent(e, context, ActionPlaces.EDITOR_TAB, Presentation(), actionManager, e.modifiersEx)
      hideAllToolWindows.update(event)
      areAllToolWindowsHidden = event.presentation.getClientProperty(MaximizeEditorInSplitAction.CURRENT_STATE_IS_MAXIMIZED_KEY)
    }
  }

  @Suppress("SpellCheckingInspection")
  val runnable = if (Registry.`is`("editor.position.mouse.cursor.on.doubleclicked.tab")) createKeepMousePositionRunnable(e) else null
  if (areAllToolWindowsHidden != null && (isEditorMaximized == null || isEditorMaximized === areAllToolWindowsHidden)) {
    actionManager.tryToExecute(actionManager.getAction("HideAllWindows"), e, null, ActionPlaces.EDITOR_TAB, true)
  }
  if (isEditorMaximized != null) {
    actionManager.tryToExecute(actionManager.getAction("MaximizeEditorInSplit"), e, null, ActionPlaces.EDITOR_TAB, true)
  }
  runnable?.invoke()
}

private fun createKeepMousePositionRunnable(event: MouseEvent): () -> Unit {
  return {
    EdtScheduler.getInstance().schedule(50) {
      val component = event.component
      if (component != null && component.isShowing) {
        val p = component.locationOnScreen
        p.translate(event.x, event.y)
        try {
          Robot().mouseMove(p.x, p.y)
        }
        catch (ignored: AWTException) {
        }
      }
    }
  }
}

private class TabMouseListener(private val window: EditorWindow, private val editorTabs: JBTabsImpl) : MouseAdapter() {
  private var actionClickCount = 0

  override fun mouseReleased(e: MouseEvent) {
    if (!UIUtil.isCloseClick(e, MouseEvent.MOUSE_RELEASED) || e.isConsumed) {
      return
    }

    val info = editorTabs.findInfo(e) ?: return
    IdeEventQueue.getInstance().blockNextEvents(e)
    if (e.isAltDown && e.button == MouseEvent.BUTTON1) { //close others
      val allTabs = editorTabs.tabs
      val composites = mutableListOf<EditorComposite>()
      for (tabInfo in allTabs) {
        if (tabInfo != info) {
          tabInfo.editorTabKeyImpl?.composite?.let { composites.add(it) }
        }
      }
      window.closeTabs(composites, EditorClosePurpose.USER)
    }
    else {
      info.editorTabKey?.close()
    }
  }

  override fun mousePressed(e: MouseEvent) {
    if (!UIUtil.isActionClick(e) || e.isConsumed) {
      return
    }
    if (e.clickCount == 1) {
      actionClickCount = 0
    }
    // clicks on the close window button don't count in determining whether we have a double click on the tab (IDEA-70403)
    val deepestComponent = SwingUtilities.getDeepestComponentAt(e.component, e.x, e.y)
    if (deepestComponent !is InplaceButton) {
      actionClickCount++
    }
    if (actionClickCount > 1 && actionClickCount % 2 == 0) {
      doProcessDoubleClick(e = e, editorTabs = editorTabs, window = window)
    }
  }

  override fun mouseClicked(e: MouseEvent) {
    if (!UIUtil.isActionClick(e, MouseEvent.MOUSE_CLICKED) ||
        !(e.isMetaDown || !SystemInfoRt.isMac && e.isControlDown) ||
        e.isConsumed) {
      return
    }
    editorTabs.findInfo(e)?.editorTabKey?.showFinder(RelativePoint(e))
  }
}

internal class EditorTabbedContainerDragOutDelegate(private val window: EditorWindow, private val editorTabs: JBTabsImpl) : DragOutDelegate {
  private var file: VirtualFile? = null
  private var session: DragSession? = null

  override fun dragOutStarted(mouseEvent: MouseEvent, info: TabInfo) {
    val img = JBTabsImpl.getComponentImage(info)
    val isSelected = editorTabs.selectedInfo == info
    val file = info.composite.file
    val dragStartIndex = hideDragSource(info)
    val presentation = Presentation(info.text)
    presentation.icon = info.icon
    val editors = info.composite.allEditors
    val isSingletonEditorInWindow = isSingletonEditorInWindow(editors)
    session = DockManager.getInstance(info.composite.project).createDragSession(
      mouseEvent,
      DockableEditor(
        img = img,
        file = file,
        presentation = presentation,
        preferredSize = window.size,
        isPinned = info.composite.isPinned,
        isSingletonEditorInWindow = isSingletonEditorInWindow,
        isNorthPanelAvailable = isNorthPanelAvailable(editors),
        isSelected = isSelected,
        tabKey = info.editorTabKey,
        dragStartIndex = dragStartIndex,
        dragSourceTabsHash = System.identityHashCode(editorTabs),
      ),
    )
  }

  /**
   * Hides the dragged tab when smooth drag is off.
   *
   * @return the index of the tab in its source tabs, or `-1`
   */
  internal fun hideDragSource(info: TabInfo): Int {
    val file = info.composite.file

    val dragStartIndex = editorTabs.getIndexOf(info)

    if (!Registry.`is`("ide.tabs.smooth.drag", true)) {
      // setting isHidden to true will hide the tab - we must select another tab now
      window.getTabToSelect(tabBeingClosed = info, fileBeingClosed = file, componentIndex = dragStartIndex)?.let {
        WriteIntentReadAction.run {
          window.setCurrentCompositeAndSelectTab(it)
        }
      }
      info.isHidden = true
    }

    this.file = file
    return dragStartIndex
  }

  override fun processDragOut(event: MouseEvent, source: TabInfo) {
    session!!.process(event)
  }

  override fun dragOutFinished(event: MouseEvent, source: TabInfo) {
    val copy = UIUtil.isControlKeyDown(event) || session!!.getResponse(event) == DockContainer.ContentResponse.ACCEPT_COPY
    if (copy) {
      source.isHidden = false
    }
    else {
      val dockContainer = DockManager.getInstance(source.composite.project)
        .getContainerFor(editorTabs) { it is DockableEditorTabbedContainer } as? DockableEditorTabbedContainer
      if (!source.isHidden && dockContainer?.isSameWindowCenterDrop(editorTabs) == true) {
        session!!.cancel()
        event.consume()
        file = null
        session = null
        return
      }
      window.closeTabs(listOf(source.composite), EditorClosePurpose.REOPEN)
    }
    session!!.process(event)
    file = null
    session = null
  }

  override fun dragOutCancelled(source: TabInfo) {
    source.isHidden = false
    session?.let {
      it.cancel()
      session = null
    }
    file = null
  }
}

internal fun createTabInfo(
  component: JComponent,
  file: VirtualFile,
  parentDisposable: Disposable,
  window: EditorWindow,
  editorActionGroup: AnAction,
  customizer: (TabInfo) -> Unit,
): TabInfo {
  val tab = TabInfo(component)
  tab.setObject(EditorTabKeyImpl(window, tab.composite))
  customizer(tab)
  tab.setTestableUi { it.put("editorTab", tab.text) }

  val closeTab = CloseTab(component = component, tab = tab, parentDisposable = parentDisposable)
  tab.setTabLabelActions(DefaultActionGroup(editorActionGroup, closeTab), ActionPlaces.EDITOR_TAB)
  return tab
}

private class EditorTabbedContainerTransferHandler(private val window: EditorWindow) : TransferHandler() {
  override fun importData(comp: JComponent, t: Transferable): Boolean {
    if (containsFileDropTargets(t.transferDataFlavors)) {
      window.owner.activeProject.service<FileDropManager>().scheduleDrop(transferable = t, editor = null, editorWindowCandidate = window)
      return true
    }
    return false
  }

  override fun canImport(comp: JComponent, transferFlavors: Array<DataFlavor>): Boolean = containsFileDropTargets(transferFlavors)
}

private const val EDITOR_TABS_TOOLBAR_ACTION_GROUP_ID: String = "EditorTabsToolbarActions"
private const val EDITOR_TABS_ENTRY_POINT_ACTION_GROUP_ID: String = "EditorTabsEntryPoint"

@Internal
interface EditorTabsFactory {
  /** Creates the tab row of [window]. [hostProject] is the project that owns the frame of the window. */
  fun create(coroutineScope: CoroutineScope, parentDisposable: Disposable, window: EditorWindow, hostProject: Project): EditorTabs

  companion object {
    @Internal
    @JvmField
    val EP_NAME: ExtensionPointName<EditorTabsFactory> = ExtensionPointName("com.intellij.editorTabsFactory")
  }
}

@Internal
open class EditorTabs(
  project: com.intellij.openapi.project.Project?,
  parentDisposable: Disposable,
  coroutineScope: CoroutineScope,
  tabListOptions: TabListOptions,
  protected val window: EditorWindow,
) : JBEditorTabs(
  project = project,
  parentDisposable = parentDisposable,
  coroutineScope = coroutineScope,
  tabListOptions = tabListOptions,
), ComponentWithMnemonics, EditorWindowHolder, CloseTarget {
  // the tab row shows the tabs of each project, and JBEditorTabs takes one project: the host project of the frame
  @OptIn(LegacyWorkspaceHostApi::class)
  constructor(coroutineScope: CoroutineScope, parentDisposable: Disposable, window: EditorWindow) : this(
    project = window.owner.workspace.hostProject,
    parentDisposable = parentDisposable,
    coroutineScope = coroutineScope,
    tabListOptions = createEditorTabListOptions(),
    window = window,
  )
  private val _entryPointActionGroup: DefaultActionGroup
  private var isActive = false

  /**
   * `false` while the [JBEditorTabs] constructor runs, because that constructor calls [revalidateAndRepaint].
   */
  private var isInitialized = false

  /**
   * Sets the tabs of the [EditorWindow] that owns this component.
   *
   * A subclass can react to the new tab list, for example to rearrange the tabs.
   */
  open fun setTabsFromWindow(tabs: List<TabInfo>) {
    setTabs(tabs)
  }

  /**
   * Returns the index where the [EditorWindow] must insert the tab of [file], or `null` to use the default index.
   */
  open fun getPreferredInsertionIndex(file: VirtualFile, currentTabIndex: Int, isPinned: Boolean): Int? = null

  /**
   * Reports that the tab list of the [EditorWindow] changed.
   */
  open fun tabsChanged() {
  }

  /**
   * Prepares the [dropInfo] tab that previews the drop of the [file] tab on this component.
   *
   * A subclass can copy the state of the dragged tab to the preview, for example to constrain the drop index.
   *
   * @param tabKey the key of the dragged tab. The preview holds it as its object, or [file] when the content has no key.
   */
  open fun prepareDropPreview(dropInfo: TabInfo, file: VirtualFile, isPinned: Boolean, tabKey: EditorTabKey? = null) {
  }

  /**
   * Returns the extra height, in scaled pixels, that this component needs above the tab row.
   */
  open fun additionalHeaderHeight(): Int = 0

  /**
   * Returns the extra height, in scaled pixels, that this component paints above the content of the [info] tab.
   */
  open fun additionalTabLabelHeight(info: TabInfo): Int = 0

  init {
    isInitialized = true
    val listener = AWTEventListener { updateActive() }
    Toolkit.getDefaultToolkit().addAWTEventListener(listener, AWTEvent.FOCUS_EVENT_MASK)
    coroutineScope.coroutineContext.job.invokeOnCompletion {
      Toolkit.getDefaultToolkit().removeAWTEventListener(listener)
    }
    setUiDecoratorWithoutApply(object : UiDecorator {
      override fun getDecoration(): UiDecoration {
        return UiDecoration(
          labelInsets = getTabLabelInsets(),
          contentInsetsSupplier = Function { position ->
            JBUI.CurrentTheme.EditorTabs.tabContentInsets(when (position) {
                                                            ActionsPosition.RIGHT -> true
                                                            ActionsPosition.LEFT -> false
                                                            ActionsPosition.NONE -> null
                                                          })
          },
          iconTextGap = JBUI.scale(4)
        )
      }
    })
    val actionManager = ActionManager.getInstance()
    val toolbarActions = actionManager.getAction(EDITOR_TABS_TOOLBAR_ACTION_GROUP_ID)
    val source = actionManager.getAction(EDITOR_TABS_ENTRY_POINT_ACTION_GROUP_ID)
    source.templatePresentation.putClientProperty(ActionUtil.HIDE_DROPDOWN_ICON, true)
    source.templatePresentation.putClientProperty(ActionUtil.ALWAYS_VISIBLE_GROUP, true)
    _entryPointActionGroup = DefaultActionGroup(java.util.List.of(toolbarActions, source))
    InternalUICustomization.getInstance()?.installEditorBackground(this)
  }

  override fun uiDataSnapshot(sink: DataSink) {
    super.uiDataSnapshot(sink)
    sink[CommonDataKeys.PROJECT] = window.selectedComposite?.project
    sink[EditorWindow.DATA_KEY] = window
    sink[CloseTarget.KEY] = if (selectedInfo == null) null else this

    sink[PlatformCoreDataKeys.FILE_EDITOR] = window.selectedComposite?.selectedEditor
    sink[PlatformDataKeys.LAST_ACTIVE_FILE_EDITOR] = window.owner.currentCompositeFlow.value?.selectedEditor

    sink[CommonDataKeys.VIRTUAL_FILE] = window.selectedComposite?.file
    sink[PlatformCoreDataKeys.HELP_ID] = "ideaInterface.editor"
  }

  override fun close() {
    targetInfo?.editorTabKey?.close()
  }

  override fun getEditorWindow(): EditorWindow = window

  override fun getDropArea(): Rectangle = Rectangle(size)

  @Internal
  override fun minHeaderHeight(): Int {
    val baseHeight = editorTabRowHeight()
    val additionalHeight = if (isHorizontalTabs) additionalHeaderHeight() else 0
    if (additionalHeight <= 0) {
      return baseHeight
    }
    // The New UI gives the tab label a negative top inset. `EditorTabLabel.getInsets` clamps it to 0
    // when it adds the extra height, so the header must grow by the same amount.
    val clampedTopInset = -minOf(0, JBUI.scale(getTabLabelInsets().unscaled.top))
    return baseHeight + additionalHeight + clampedTopInset
  }

  override fun createRowLayout(): TabLayout {
    if (!isSingleRow || (isHorizontalTabs && (TabLayout.showPinnedTabsSeparately() || !UISettings.getInstance().hideTabsIfNeeded))) {
      return when {
        !isSingleRow -> WrapMultiRowLayout(this, TabLayout.showPinnedTabsSeparately())
        UISettings.getInstance().hideTabsIfNeeded -> ScrollableMultiRowLayout(
          tabs = this,
          showPinnedTabsSeparately = true,
          isWithScrollBar = ExperimentalUI.isEditorTabsWithScrollBar,
        )
        else -> CompressibleMultiRowLayout(this, TabLayout.showPinnedTabsSeparately())
      }
    }
    else {
      return ScrollableSingleRowLayout(this, ExperimentalUI.isEditorTabsWithScrollBar)
    }
  }

  override fun paintChildren(g: Graphics) {
    ApplicationManagerEx.getApplicationEx().withLocksSoftlyProhibited(
      "The Read/Write lock is disallowed during paint. Usage of the R/W lock can lead to UI freezes.",
      { t -> THROTTLED_LOGGER.error(t) },
      { super.paintChildren(g) })

    drawBorder(g)
  }

  override fun shouldPaintBottomBorder(): Boolean {
    val tab = selectedInfo ?: return true
    if ((tab.component as EditorCompositePanel).composite.selfBorder) {
      return false
    }
    return InternalUICustomization.getInstance()?.shouldPaintEditorTabsBottomBorder(tab.component) ?: true
  }

  // return same instance to avoid unnecessary action toolbar updates
  override val entryPointActionGroup: DefaultActionGroup
    get() = _entryPointActionGroup

  fun getTabLabelInsets(): JBInsets = editorTabLabelInsets(this)

  override fun createTabLabel(info: TabInfo): TabLabel = EditorTabLabel(info = info, tabs = this)

  override fun getTabActionIcon(info: TabInfo, isHovered: Boolean): Icon? {
    if (!tabs.contains(info)) {
      // can be requested right after the tab is removed, return null in this case
      return null
    }

    val group = info.tabLabelActions ?: return null
    val actions: Array<AnAction> = if (group is DefaultActionGroup) {
      group.getChildren(ActionManager.getInstance())
    }
    else if (group is CustomisedActionGroup && group.delegate is DefaultActionGroup) {
      (group.delegate as DefaultActionGroup).getChildren(ActionManager.getInstance())
    }
    else {
      group.getChildren(null)
    }

    val closeTabAction = actions.lastOrNull() as? CloseTab
    return closeTabAction?.getIcon(isHovered)
  }

  override fun performTabActionInHiddenTabsList(tabInfo: TabInfo, tabAction: AnAction?, e: MouseEvent) {
    if (tabAction is CloseTab) {
      executeTabAction(tabInfo, tabAction, e)
    }
    else {
      super.performTabActionInHiddenTabsList(tabInfo, tabAction, e)
    }
  }

  override fun createTabPainterAdapter(): TabPainterAdapter = InternalUICustomization.getInstance()?.editorTabPainterAdapter ?: EditorTabPainterAdapter()

  /** The bounds of the shape that the painter paints for [label], in the coordinates of the label. */
  internal fun tabShapeBounds(label: TabLabel): Rectangle {
    val adapter = InternalUICustomization.getInstance()?.editorTabPainterAdapter as? IslandsTabPainterAdapter
    return adapter?.tabShapeBounds(label, this) ?: Rectangle(label.size)
  }

  override fun createTabBorder(): JBTabsBorder = JBEditorTabsBorder(this)

  override fun select(info: TabInfo, requestFocus: Boolean): ActionCallback {
    isActive = true
    return super.select(info, requestFocus)
  }

  fun updateActive() {
    checkActive()
    SwingUtilities.invokeLater { checkActive() }
  }

  private fun checkActive() {
    val newActive = UIUtil.isFocusAncestor(this)
    if (newActive != isActive) {
      isActive = newActive
      resetScrollBarActivity()
      revalidateAndRepaint()
    }
  }

  override fun isActiveTabs(info: TabInfo?): Boolean = isActive

  override fun getToSelectOnRemoveOf(tab: TabInfo): TabInfo? {
    if (window.isDisposed) {
      return null
    }

    val index = getIndexOf(tab)
    if (index != -1) {
      val file = tab.composite.file
      val indexToSelect = window.computeIndexToSelect(file, index)
      if (indexToSelect >= 0 && indexToSelect < tabs.size) {
        return getTabAt(indexToSelect)
      }
    }
    return super.getToSelectOnRemoveOf(tab)
  }

  private var tabActionUpdatePending = false

  override fun updateTabActions(validateNow: Boolean) {
    if (validateNow || !isInitialized || !window.owner.deferTabLayout) {
      tabActionUpdatePending = false
      super.updateTabActions(validateNow)
      return
    }
    if (tabActionUpdatePending) return
    tabActionUpdatePending = true
    window.coroutineScope.launch(Dispatchers.EDT + ModalityState.current().asContextElement()) {
      if (tabActionUpdatePending) updateTabActions(validateNow = true)
    }
  }

  override fun revalidateAndRepaint(layoutNow: Boolean) {
    if (!isInitialized) {
      // the super constructor calls this method
      return
    }
    if (!window.owner.isInsideChange) {
      super.revalidateAndRepaint(layoutNow)
    }
  }

  override fun createDragHelper(tabs: JBTabsImpl, parentDisposable: Disposable): DragHelper {
    return object : DragHelper(tabs, parentDisposable) {
      override fun canFinishDragging(component: JComponent, point: RelativePoint): Boolean {
        return !(tabs.contains(point.getPoint(tabs)) && tabs.getVisibleInfos().isEmpty())
      }
    }
  }
}

@Internal
fun createEditorTabListOptions(): TabListOptions = TabListOptions(
  supportCompression = true,
  singleRow = UISettings.getInstance().scrollTabLayoutInEditor,
  requestFocusOnLastFocusedComponent = true,
  isTabDraggingEnabled = true,
  tabPosition = when (val tabPlacement = UISettings.getInstance().editorTabPlacement) {
    SwingConstants.TOP -> JBTabsPosition.top
    SwingConstants.BOTTOM -> JBTabsPosition.bottom
    SwingConstants.LEFT -> JBTabsPosition.left
    SwingConstants.RIGHT -> JBTabsPosition.right
    UISettings.TABS_NONE -> JBTabsPosition.top
    else -> {
      logger<EditorTabs>().error("Unknown tab placement code=$tabPlacement")
      JBTabsPosition.top
    }
  },
  hideTabs = UISettings.getInstance().editorTabPlacement == UISettings.TABS_NONE,
)

/** The minimum height of an editor tab row, unscaled. */
@Internal
fun editorTabRowHeight(): Int = ToolWindowHeader.getUnscaledHeight()

/** The label insets of the editor tabs of the theme, for the row direction of [tabs]. */
@Internal
fun editorTabLabelInsets(tabs: JBTabsImpl): JBInsets {
  val insets = if (tabs.isHorizontalTabs) JBUI.CurrentTheme.EditorTabs.tabInsets() else JBUI.CurrentTheme.EditorTabs.verticalTabInsets()
  return insets as? JBInsets ?: error("JBInsets expected, but was: $insets")
}

/** The space between the shape of an editor tab and a tooltip below it, unscaled. */
private const val TAB_TOOLTIP_GAP = 4

@Internal
class EditorTabLabel(info: TabInfo, tabs: JBTabsImpl) : TabLabel(tabs, info) {
  init {
    updateFont()
    ClientProperty.put(this, HelpTooltipManager.LOCATION_PROPERTY, Supplier { tooltipLocationBelowTab() })
  }

  /**
   * The place of the tooltip below the shape of the tab, at the left edge of the shape. The tooltip does not cover the label.
   * `null`: no provider asks for this place, see [EditorTabTitleProvider.isEditorTabTooltipBelowTab].
   */
  private fun tooltipLocationBelowTab(): Point? {
    val composite = info.editorTabKeyImpl?.composite ?: return null
    if (!EditorTabPresentationUtil.isEditorTabTooltipBelowTab(composite.project, composite.file)) return null
    val shape = (tabs as? EditorTabs)?.tabShapeBounds(this) ?: Rectangle(size)
    return Point(shape.x, maxOf(shape.y + shape.height + JBUI.scale(TAB_TOOLTIP_GAP), height))
  }

  override fun getPreferredSize(): Dimension {
    return Dimension(super.getPreferredSize().width, getPreferredHeight())
  }

  override fun updateUI() {
    super.updateUI()
    updateFont()
  }

  private fun updateFont() {
    if (ExperimentalUI.isNewUI()) {
      val font = JBUI.CurrentTheme.EditorTabs.font()
      GuiUtils.iterateChildren(this, { c ->
        c.font = font
      })
    }
  }

  override fun getInsets(): Insets {
    val base = super.getInsets()
    val extra = (tabs as? EditorTabs)?.additionalTabLabelHeight(info) ?: 0
    @Suppress("UseDPIAwareInsets")
    // Clamp negative base insets when an extension reserves space above the tab content.
    return if (extra > 0) Insets(maxOf(0, base.top) + extra, base.left, maxOf(0, base.bottom), base.right) else base
  }

  override fun getInsets(insets: Insets?): Insets {
    val result = getInsets()
    if (insets == null) {
      @Suppress("UseDPIAwareInsets")
      return Insets(result.top, result.left, result.bottom, result.right)
    }
    insets.top = result.top
    insets.left = result.left
    insets.bottom = result.bottom
    insets.right = result.right
    return insets
  }

  private fun getPreferredHeight(): Int {
    @Suppress("UseDPIAwareInsets")
    val insets = editorTabLabelInsets(tabs).unscaled
    val height = JBUI.scale(UNSCALED_PREF_HEIGHT - insets.top - insets.bottom)
    val layoutInsets = tabs.layoutInsets
    val extra = (tabs as? EditorTabs)?.additionalTabLabelHeight(info) ?: 0
    return height - layoutInsets.top - layoutInsets.bottom + extra
  }

  override val isShowTabActions: Boolean
    get() = isPinned || UISettings.getInstance().showCloseButton

  override val isTabActionsOnTheRight: Boolean
    get() = UISettings.getInstance().closeTabButtonOnTheRight

  override fun shouldPaintFadeout(): Boolean {
    return super.shouldPaintFadeout() && Registry.`is`("ide.editor.tabs.show.fadeout", true)
  }

  override fun editLabelForeground(baseForeground: Color?): Color? {
    if (baseForeground != null && paintDimmed()) {
      val blendValue = JBUI.CurrentTheme.EditorTabs.unselectedBlend()
      return ColorUtil.blendColorsInRgb(effectiveBackground, baseForeground, blendValue.toDouble())
    }
    else {
      return baseForeground
    }
  }

  override fun getIconAlpha(): Float = if (paintDimmed()) JBUI.CurrentTheme.EditorTabs.unselectedAlpha() else 1f

  private fun paintDimmed() = ExperimentalUI.isNewUI() && tabs.selectedInfo != info && !tabs.isHoveredOrWithPopup(this)
}

internal fun isSingletonEditorInWindow(editors: List<FileEditor>): Boolean {
  return editors.any { FileEditorManagerKeys.SINGLETON_EDITOR_IN_WINDOW.get(it, false) }
}
