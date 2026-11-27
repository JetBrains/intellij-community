// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl

import com.intellij.ide.DataManager
import com.intellij.ide.actions.DragEditorTabsFusEventFields
import com.intellij.ide.ui.UISettings
import com.intellij.internal.statistic.collectors.fus.actions.persistence.ActionsCollectorImpl.Companion.recordActionInvoked
import com.intellij.internal.statistic.collectors.fus.actions.persistence.ActionsEventLogGroup
import com.intellij.internal.statistic.eventLog.events.ObjectEventData
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.impl.EditorTabKeyImpl
import com.intellij.openapi.fileEditor.workspace.impl.fileEditorManager
import com.intellij.openapi.options.advanced.AdvancedSettings.Companion.getBoolean
import com.intellij.openapi.ui.AbstractPainter
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.IdeGlassPaneUtil
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.awt.RelativeRectangle
import com.intellij.ui.createDropAreaShape
import com.intellij.ui.docking.DockContainer
import com.intellij.ui.docking.DockContainer.ContentResponse
import com.intellij.ui.docking.DockableContent
import com.intellij.ui.docking.impl.isDockContentOfOtherProject
import com.intellij.ui.tabs.JBTabs
import com.intellij.ui.tabs.JBTabsEx
import com.intellij.ui.tabs.JBTabsPosition
import com.intellij.ui.tabs.TabInfo
import com.intellij.ui.tabs.TabsUtil
import com.intellij.ui.tabs.impl.JBTabsImpl
import com.intellij.ui.tabs.impl.TabLayout
import com.intellij.util.ui.GraphicsUtil
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.update.Activatable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import org.intellij.lang.annotations.MagicConstant
import org.jdom.Element
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.TestOnly
import org.jetbrains.annotations.VisibleForTesting
import java.awt.Component
import java.awt.Graphics2D
import java.awt.Image
import java.awt.Point
import java.awt.Shape
import java.awt.event.MouseEvent
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JSplitPane
import javax.swing.SwingConstants
import javax.swing.SwingUtilities

@Internal
class DockableEditorTabbedContainer internal constructor(
  @JvmField internal val splitters: EditorsSplitters,
  private val disposeWhenEmpty: Boolean,
  private val coroutineScope: CoroutineScope,
) : DockContainer.Persistent, Activatable, Disposable {
  private val listeners = CopyOnWriteArraySet<DockContainer.Listener>()
  private var currentOver: JBTabs? = null
  private var currentOverImg: Image? = null
  private var currentOverInfo: TabInfo? = null
  private var currentOverContent: DockableEditor? = null

  /** The dragged editor when the drop preview holds its tab. A smooth drag sets the tab on the preview. */
  private val previewedContent: DockableEditor?
    get() = if (currentOverInfo?.`object` == null) null else currentOverContent

  private var currentPainter: AbstractPainter? = null
  private var glassPaneListenerDisposable: DisposableHandle? = null
  private var wasEverShown = false
  internal var focusOnShowing = true
  private val fileOpeningCompleted = AtomicBoolean(false)

  override fun dispose() {
    coroutineScope.cancel()
  }

  override fun getDockContainerType(): String = DockableEditorContainerFactory.TYPE

  override fun getState(): Element {
    val editors = Element("state")
    splitters.writeExternal(editors)
    return editors
  }

  internal fun fireContentClosed(file: VirtualFile) {
    for (each in listeners) {
      each.contentRemoved(file)
    }
  }

  internal fun fireContentOpen(file: VirtualFile) {
    for (each in listeners) {
      each.contentAdded(file)
    }
  }

  override fun getAcceptArea(): RelativeRectangle {
    val component = splitters
    return when (val placement = UISettings.getInstance().editorTabPlacement) {
      SwingConstants.TOP, SwingConstants.BOTTOM -> extendAcceptArea(component, direction = placement)
      else -> RelativeRectangle(component)
    }
  }

  private fun extendAcceptArea(component: JComponent, direction: Int): RelativeRectangle {
    val fallback = RelativeRectangle(component)
    if (!component.isShowing) return fallback
    // To support accept area larger than the component, we use the root pane as the component.
    val rootPane = SwingUtilities.getRootPane(component) ?: return fallback
    val bounds = SwingUtilities.convertRectangle(component.parent, component.bounds, rootPane)
    val tolerance = JBUI.scale(TabsUtil.UNSCALED_DROP_TOLERANCE)
    if (direction == SwingConstants.TOP) {
      bounds.y -= tolerance
    }
    bounds.height += tolerance
    if (bounds.y < 0) bounds.y = 0;
    if (bounds.height > rootPane.height) bounds.height = rootPane.height;
    return RelativeRectangle(rootPane, bounds)
  }

  override fun getContentResponse(content: DockableContent<*>, point: RelativePoint): ContentResponse {
    if (isDockContentOfOtherProject(content, splitters.manager.project)) {
      return ContentResponse.DENY
    }
    val tabs = getTabsAt(content, point)
    return if (tabs != null && !tabs.presentation.isHideTabs) ContentResponse.ACCEPT_MOVE else ContentResponse.DENY
  }

  /**
   * Returns the editor window that takes a drop of a tool window tab at [point].
   *
   * The window is found by the rule of a dragged editor tab, with one difference: a hidden tab row does not deny the drop.
   * Only a window for a single editor denies it while its tab row is hidden.
   */
  internal fun findDropWindow(point: RelativePoint): EditorWindow? {
    val tabs = getTabsAt(point)
    if (tabs == null || tabs.presentation.isHideTabs && splitters.isSingletonEditorInWindow) {
      return null
    }
    return EditorWindow.DATA_KEY.getData(DataManager.getInstance().getDataContext(tabs.component))
  }

  private fun getTabsAt(content: DockableContent<*>, point: RelativePoint): JBTabs? {
    return if (content is DockableEditor) getTabsAt(point) else null
  }

  private fun getTabsAt(point: RelativePoint): JBTabs? {
    val tabsAt = splitters.getTabsAt(point)
    val nearestTabs = when (UISettings.getInstance().editorTabPlacement) {
      SwingConstants.TOP -> getTabsBelow(point) // the point is slightly above the tabs placed in the header
      SwingConstants.BOTTOM -> getTabsAbove(point) // the point is slightly below the tabs placed in the footer
      else -> null
    }
    if (nearestTabs != null) return nearestTabs
    if (tabsAt != null) return tabsAt

    return (splitters.currentWindow ?: splitters.windows().firstOrNull())?.tabbedPane?.tabs
  }

  private fun getTabsBelow(point: RelativePoint): JBTabs? {
    val tolerance = JBUI.scale(TabsUtil.UNSCALED_DROP_TOLERANCE)
    val below = RelativePoint(point.component, Point(point.point).apply { y += tolerance })
    if (below.getPointOn(splitters).point.y < splitters.height) {
      val tabsBelow = splitters.getTabsAt(below)
      if (tabsBelow != null) return tabsBelow
    }
    return null
  }

  private fun getTabsAbove(point: RelativePoint): JBTabs? {
    val tolerance = JBUI.scale(TabsUtil.UNSCALED_DROP_TOLERANCE)
    val above = RelativePoint(point.component, Point(point.point).apply { y -= tolerance })
    if (above.getPointOn(splitters).point.y >= 0) {
      val tabsAbove = splitters.getTabsAt(above)
      if (tabsAbove != null) return tabsAbove
    }
    return null
  }

  override fun add(content: DockableContent<*>, dropTarget: RelativePoint?) {
    var window: EditorWindow? = null
    val dockableEditor = content as DockableEditor
    val file = dockableEditor.file
    val dragStartLocation = dockableEditor.dragSourceTabsHash
    val sameWindow = currentOver != null && dragStartLocation != null && dragStartLocation == System.identityHashCode(currentOver)
    val dropSide = currentDropSide
    if (currentOver != null) {
      window = EditorWindow.DATA_KEY.getData(DataManager.getInstance().getDataContext(currentOver!!.component))
      if (window != null && dropSide != -1 && dropSide != SwingConstants.CENTER) {
        splitOnDrop(window, dockableEditor, dropSide)
        recordDragStats(dropSide = dropSide, sameWindow = false)
        return
      }
    }
    var dropIntoNewlyCreatedWindow = false
    if (window == null || window.isDisposed) {
      dropIntoNewlyCreatedWindow = true
      // drag outside
      window = splitters.getOrCreateCurrentWindow(file)
    }
    var dropInBetweenPinnedTabs: Boolean? = null
    var dropInPinnedRow = false
    val rawIndex = if (currentOver != null) (currentOver as JBTabsEx).dropInfoIndex else -1
    val dragStartIndex = dockableEditor.dragStartIndex
    val index = if (sameWindow && Registry.`is`("ide.tabs.smooth.drag", true) && dragStartIndex in 0 until rawIndex) rawIndex - 1 else rawIndex
    var pinFromDrag: Boolean? = dockableEditor.isPinned
    if (currentOver != null && getBoolean("editor.keep.pinned.tabs.on.left")) {
      if (index >= 0 && index <= currentOver!!.tabCount) {
        val tabInfo = if (index == currentOver!!.tabCount) null else currentOver!!.getTabAt(index)
        val previousInfo = if (index > 0) currentOver!!.getTabAt(index - 1) else null
        val previousIsPinned = previousInfo != null && previousInfo.isPinned
        dropInBetweenPinnedTabs = if (dockableEditor.isPinned) {
          index == 0 || tabInfo != null && tabInfo.isPinned || previousIsPinned
        }
        else {
          tabInfo?.isPinned
        }
        if (index > 0 && previousIsPinned) {
          val previousLabel = currentOver!!.getTabLabel(previousInfo)!!
          val bounds = previousLabel.bounds
          val dropPoint = dropTarget!!.getPoint(previousLabel)
          dropInPinnedRow = (currentOver is JBTabsImpl &&
                             TabLayout.showPinnedTabsSeparately() &&
                             (currentOver as JBTabsImpl).tabsPosition == JBTabsPosition.top) &&
                            bounds.y < dropPoint.y && bounds.maxY > dropPoint.y
        }
      }

      val isDroppedToOriginalPlace = dragStartIndex == index && sameWindow
      if (!isDroppedToOriginalPlace) {
        pinFromDrag = dropInBetweenPinnedTabs
      }
      if (dropInPinnedRow) {
        pinFromDrag = true
        dropInBetweenPinnedTabs = true
      }
    }
    recordDragStats(if (dropIntoNewlyCreatedWindow) -1 else SwingConstants.CENTER, sameWindow)
    val selectAsCurrent = !sameWindow || !Registry.`is`("ide.tabs.smooth.drag", true) || dockableEditor.isSelected
    coroutineScope.launch {
      val request = EditorOpenRequest(
        file = file,
        activation = if (selectAsCurrent) EditorTabActivation.FOCUS else EditorTabActivation.BACKGROUND,
        pin = pinFromDrag == true || (dropInBetweenPinnedTabs ?: dockableEditor.isPinned),
      )
      ((dockableEditor.tabKey as? EditorTabKeyImpl)?.composite?.project ?: splitters.activeProject).fileEditorManager
        .checkForbidSplitAndOpenFile(window = window, request = request, index = index)
    }
  }

  private fun recordDragStats(dropSide: Int, sameWindow: Boolean) {
    val actionId = when (dropSide) {
      -1 -> "OpenElementInNewWindow"
      SwingConstants.TOP -> "SplitVertically"
      SwingConstants.LEFT -> "SplitHorizontally"
      SwingConstants.BOTTOM -> "MoveTabDown"
      SwingConstants.RIGHT -> "MoveTabRight"
      SwingConstants.CENTER -> null
      else -> null
    }
    if (actionId != null) {
      val event = AnActionEvent.createFromInputEvent(
        MouseEvent(splitters, MouseEvent.MOUSE_DRAGGED, System.currentTimeMillis(), 0, 0, 0, 0, false, MouseEvent.BUTTON1),
        ActionPlaces.EDITOR_TAB,
        null,
        DataContext.EMPTY_CONTEXT
      )
      recordActionInvoked(splitters.activeProject, ActionManager.getInstance().getAction(actionId), event) { eventPairs ->
        eventPairs.add(ActionsEventLogGroup.ADDITIONAL.with(ObjectEventData(DragEditorTabsFusEventFields.SAME_WINDOW.with(sameWindow))))
      }
    }
  }

  @get:MagicConstant(intValues = [
    SwingConstants.CENTER.toLong(),
    SwingConstants.TOP.toLong(),
    SwingConstants.LEFT.toLong(),
    SwingConstants.BOTTOM.toLong(),
    SwingConstants.RIGHT.toLong(),
    -1,
  ])
  val currentDropSide: Int
    get() = if (currentOver is JBTabsEx) (currentOver as JBTabsEx).dropSide else -1

  internal fun isSameWindowCenterDrop(editorTabs: JBTabs): Boolean {
    if (currentOver !== editorTabs) return false
    if (currentDropSide == SwingConstants.CENTER) return true
    if (currentDropSide == -1 && !TabLayout.showPinnedTabsSeparately()) {
      val rawIndex = (editorTabs as JBTabsEx).dropInfoIndex
      val dragStartIndex = previewedContent?.dragStartIndex
      val index = if (dragStartIndex != null && dragStartIndex in 0 until rawIndex) rawIndex - 1 else rawIndex
      return rawIndex == -1 || index == dragStartIndex
    }
    return false
  }

  override fun processDropOver(content: DockableContent<*>, point: RelativePoint): Image? {
    val current = getTabsAt(content, point)
    if (currentOver != null && currentOver !== current) {
      resetDropOver(content)
    }

    if (currentOver == null && current != null) {
      currentOver = current
      currentOverContent = content as? DockableEditor
      val presentation = content.presentation
      val dropInfo = TabInfo(JLabel("")).setText(presentation.text).setIcon(presentation.icon)
      if (content is DockableEditor && Registry.`is`("ide.tabs.smooth.drag", true)) {
        dropInfo.setObject(content.tabKey ?: content.file)
      }
      currentOverInfo = dropInfo
      if (current is EditorTabs && content is DockableEditor) {
        current.prepareDropPreview(dropInfo = dropInfo, file = content.file, isPinned = content.isPinned, tabKey = content.tabKey)
      }
      currentOverImg = current.startDropOver(dropInfo, point)
    }

    currentOver?.processDropOver(currentOverInfo, point)
    if (currentPainter == null) {
      currentPainter = MyDropAreaPainter()
      val disposable = Disposer.newDisposable("GlassPaneListeners")
      val handle = coroutineScope.coroutineContext.job.invokeOnCompletion {
        Disposer.dispose(disposable)
      }
      glassPaneListenerDisposable = DisposableHandle {
        try {
          Disposer.dispose(disposable)
        }
        finally {
          handle.dispose()
        }
      }
      IdeGlassPaneUtil.find(currentOver!!.component).addPainter(currentOver!!.component, currentPainter!!, disposable)
    }
    (currentPainter as? MyDropAreaPainter)?.processDropOver()
    return currentOverImg
  }

  override fun resetDropOver(content: DockableContent<*>) {
    if (currentOver != null) {
      currentOver!!.resetDropOver(currentOverInfo)
      currentOver = null
      currentOverInfo = null
      currentOverContent = null
      currentOverImg = null
      glassPaneListenerDisposable?.dispose()
      currentPainter = null
    }
  }

  /** Sets the drop target without the glass pane painter that [processDropOver] needs. */
  @TestOnly
  internal fun setDropTarget(tabs: JBTabs, dropInfo: TabInfo, content: DockableEditor?) {
    currentOver = tabs
    currentOverInfo = dropInfo
    currentOverContent = content
  }

  override fun getContainerComponent(): JComponent = splitters

  override fun closeAll() {
    splitters.closeComposites(splitters.getAllComposites(), EditorClosePurpose.PROGRAM, moveFocus = false)
  }

  override fun addListener(listener: DockContainer.Listener, parent: Disposable) {
    listeners.add(listener)
    Disposer.register(parent) { listeners.remove(listener) }
  }

  override fun isEmpty(): Boolean = fileOpeningCompleted.get() && splitters.isEmptyVisible

  override fun isDisposeWhenEmpty(): Boolean = disposeWhenEmpty

  override fun showNotify() {
    if (!wasEverShown) {
      wasEverShown = true
      splitters.openFilesAsync(focusOnShowing).invokeOnCompletion { fileOpeningCompleted.set(true) }
    }
  }

  private inner class MyDropAreaPainter : AbstractPainter() {
    private var boundingBox: Shape? = null
    override fun needsRepaint(): Boolean {
      return boundingBox != null
    }

    override fun executePaint(component: Component, g: Graphics2D) {
      if (boundingBox == null) {
        return
      }
      GraphicsUtil.setupAAPainting(g)
      g.color = JBUI.CurrentTheme.DragAndDrop.Area.BACKGROUND
      g.fill(boundingBox)
    }

    fun processDropOver() {
      setNeedsRepaint(true)
      boundingBox = getDropAreaShape()
    }
  }

  @VisibleForTesting
  internal fun getDropAreaShape(): Shape? {
    val tabs = currentOver ?: return null
    val currentDropSide = currentDropSide
    if (currentDropSide == -1) {
      return null
    }
    val dragStartLocation = previewedContent?.dragSourceTabsHash
    if (currentDropSide == SwingConstants.CENTER &&
        dragStartLocation != null &&
        dragStartLocation == System.identityHashCode(tabs)) {
      return null
    }

    val r = tabs.dropArea
    TabsUtil.updateBoundsWithDropSide(r, currentDropSide)
    return createDropAreaShape(r, splitters.getEditorArea(tabs.component), TabsUtil.getDropAreaArc())
  }

  override fun toString(): String = "DockableEditorTabbedContainer windows=${splitters.windows().joinToString()}"
}

/**
 * Splits [window] on [dropSide] and opens the file of [content] in the new window.
 *
 * The drag closed the source tab before the drop, so the split cannot read the pin from a tab.
 * The pin of [content] goes to the new tab through [EditorWindow.DRAG_START_PINNED_KEY], as in `SplitAction`.
 */
internal fun splitOnDrop(window: EditorWindow, content: DockableEditor, dropSide: Int) {
  val file = content.file
  file.putUserData(EditorWindow.DRAG_START_PINNED_KEY, content.isPinned)
  try {
    window.split(
      orientation = if (dropSide == SwingConstants.BOTTOM || dropSide == SwingConstants.TOP) JSplitPane.VERTICAL_SPLIT else JSplitPane.HORIZONTAL_SPLIT,
      forceSplit = true,
      virtualFile = file,
      focusNew = true,
      fileIsSecondaryComponent = dropSide != SwingConstants.LEFT && dropSide != SwingConstants.TOP,
    )
  }
  finally {
    // no new tab took the pin
    file.putUserData(EditorWindow.DRAG_START_PINNED_KEY, null)
  }
}
