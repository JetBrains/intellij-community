// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.toolWindow

import com.intellij.accessibility.AccessibilityUtils
import com.intellij.ide.IdeBundle
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionToolbar
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.actionSystem.impl.ActionButton
import com.intellij.openapi.application.impl.InternalUICustomization
import com.intellij.openapi.application.invokeLater
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.options.advanced.AdvancedSettings
import com.intellij.openapi.ui.Divider
import com.intellij.openapi.ui.Queryable
import com.intellij.openapi.ui.Splitter
import com.intellij.openapi.util.CheckedDisposable
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.SystemInfoRt
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.wm.IdeGlassPane
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowAnchor
import com.intellij.openapi.wm.ToolWindowType
import com.intellij.openapi.wm.WindowInfo
import com.intellij.openapi.wm.impl.InternalDecorator
import com.intellij.openapi.wm.impl.ToolWindowExternalDecorator
import com.intellij.openapi.wm.impl.ToolWindowImpl
import com.intellij.openapi.wm.impl.ToolWindowManagerImpl
import com.intellij.openapi.wm.impl.content.ToolWindowContentUi
import com.intellij.openapi.wm.impl.isInternal
import com.intellij.toolWindow.innerDrag.ToolWindowInnerDragHelper
import com.intellij.ui.ClientProperty
import com.intellij.ui.ComponentUtil
import com.intellij.ui.ComponentWithMnemonics
import com.intellij.ui.EditorTextField
import com.intellij.ui.Gray
import com.intellij.ui.JBColor
import com.intellij.ui.OnePixelSplitter
import com.intellij.ui.components.panels.Wrapper
import com.intellij.ui.content.Content
import com.intellij.ui.content.ContentManager
import com.intellij.ui.content.ContentManagerEvent
import com.intellij.ui.content.ContentManagerListener
import com.intellij.ui.content.impl.ContentImpl
import com.intellij.ui.content.impl.ContentManagerImpl
import com.intellij.ui.hover.HoverStateListener
import com.intellij.ui.paint.LinePainter2D
import com.intellij.util.MathUtil
import com.intellij.util.SmartList
import com.intellij.util.animation.AlphaAnimated
import com.intellij.util.ui.JBInsets
import com.intellij.util.ui.JBUI
import org.intellij.lang.annotations.MagicConstant
import org.jetbrains.annotations.ApiStatus.Internal
import java.awt.AWTEvent
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FocusTraversalPolicy
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Insets
import java.awt.KeyboardFocusManager
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.InputEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.util.EnumSet
import javax.accessibility.AccessibleContext
import javax.accessibility.AccessibleRole
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JScrollBar
import javax.swing.LayoutFocusTraversalPolicy
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.border.Border
import javax.swing.plaf.UIResource
import javax.swing.text.JTextComponent

private val LOG = logger<ToolWindowManagerImpl>()

@Internal
class InternalDecoratorImpl internal constructor(
  @JvmField internal val toolWindow: ToolWindowImpl,
  private val contentUi: ToolWindowContentUi,
  private val myDecoratorChild: JComponent,
) : InternalDecorator(), Queryable, UiDataProvider, ComponentWithMnemonics {
  companion object {
    val SHARED_ACCESS_KEY: Key<Boolean> = Key.create("sharedAccess")

    internal val HIDE_COMMON_TOOLWINDOW_BUTTONS: Key<Boolean> = Key.create("HideCommonToolWindowButtons")
    internal val INACTIVE_LOOK: Key<Boolean> = Key.create("InactiveLook")

    private val PREVENT_RECURSIVE_BACKGROUND_CHANGE = Key.create<Boolean>("prevent.recursive.background.change")

    /**
     * Catches all event from tool window and modifies decorator's appearance.
     */
    internal const val HIDE_ACTIVE_WINDOW_ACTION_ID: String = "HideActiveWindow"

    private fun moveContent(content: Content, source: InternalDecoratorImpl, target: InternalDecoratorImpl) {
      val targetContentManager = target.contentManager
      if (content.manager == targetContentManager) {
        return
      }

      val initialState = content.getUserData(Content.TEMPORARY_REMOVED_KEY)
      try {
        source.setSplitUnsplitInProgress(true)
        content.putUserData(Content.TEMPORARY_REMOVED_KEY, java.lang.Boolean.TRUE)
        content.manager?.removeContent(content, false)
        (content as ContentImpl).manager = targetContentManager
        targetContentManager.addContent(content)
      }
      finally {
        content.putUserData(Content.TEMPORARY_REMOVED_KEY, initialState)
        source.setSplitUnsplitInProgress(false)
      }
    }

    /**
     * Installs a focus traversal policy for the tool window.
     * If the policy cannot handle a keystroke, it delegates the handling to
     * the nearest ancestors focus traversal policy. For instance,
     * this policy does not handle KeyEvent.VK_ESCAPE, so it can delegate the handling
     * to a ThreeComponentSplitter instance.
     */
    fun installFocusTraversalPolicy(container: Container, policy: FocusTraversalPolicy) {
      container.isFocusCycleRoot = true
      container.isFocusTraversalPolicyProvider = true
      container.focusTraversalPolicy = policy
      installDefaultFocusTraversalKeys(container, KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS)
      installDefaultFocusTraversalKeys(container, KeyboardFocusManager.BACKWARD_TRAVERSAL_KEYS)
    }

    /**
     * The top decorator of the tool window that holds [component]. The decorator of a frame owner can hold the decorator of a
     * frame guest, see [present]. They belong to two tool windows, so the search stops below the decorator of the frame owner.
     */
    @JvmStatic
    fun findTopLevelDecorator(component: Component?): InternalDecoratorImpl? {
      var toolWindow = (component as? InternalDecoratorImpl)?.toolWindow
      var parent: Component? = component?.parent
      var candidate: InternalDecoratorImpl? = null
      while (parent != null) {
        if (parent is InternalDecoratorImpl) {
          if (toolWindow != null && parent.toolWindow !== toolWindow) {
            break
          }
          toolWindow = parent.toolWindow
          candidate = parent
        }
        parent = parent.parent
      }
      return candidate
    }

    @JvmStatic
    fun findNearestDecorator(component: Component?): InternalDecoratorImpl? {
      return ComponentUtil.findParentByCondition(component?.parent) { it is InternalDecoratorImpl } as InternalDecoratorImpl?
    }

    @JvmStatic
    @Internal
    fun componentWithEditorBackgroundAdded(component: Component) {
      val decorator = findNearestDecorator(component)
      if (decorator != null) {
        decorator.componentsWithEditorLikeBackground += component
      }
    }

    @JvmStatic
    @Internal
    fun componentWithEditorBackgroundRemoved(component: Component) {
      val decorator = findNearestDecorator(component)
      if (decorator != null) {
        decorator.componentsWithEditorLikeBackground -= component
      }
    }

    @JvmStatic
    internal fun setActiveDecorator(toolWindow: ToolWindow, focusOwner: Component) {
      val decorator = findNearestDecorator(focusOwner)
      if (decorator?.toolWindowId == toolWindow.id) {
        findTopLevelDecorator(decorator.header)?.forAllNestedDecorators {
          val newValue = if (it == decorator) null else java.lang.Boolean.TRUE
          val oldValue = it.getClientProperty(INACTIVE_LOOK)
          if (newValue != oldValue) {
            it.putClientProperty(INACTIVE_LOOK, newValue)
            it.header.repaint()
          }
        }
      }
    }

    /** Checks if the tool window header should have a top border. */
    @JvmStatic
    internal fun headerNeedsTopBorder(header: ToolWindowHeader): Boolean {
      if (ClientProperty.isTrue(header, ToolWindowHeader.IN_MAC_TITLE_BAR)) {
        return false
      }
      val decorator = findNearestDecorator(header) ?: return false
      return decorator.toolWindow.type == ToolWindowType.WINDOWED &&
          SideProperty.TOP_TOOL_WINDOW_EDGE in decorator.getSideProperties(decorator)
    }

    @JvmStatic
    fun preventRecursiveBackgroundUpdateOnToolwindow(component: JComponent) {
      component.putClientProperty(PREVENT_RECURSIVE_BACKGROUND_CHANGE, true)
    }

    @JvmStatic
    fun isRecursiveBackgroundUpdateDisabled(component: Component): Boolean {
      val preventRecoloring = (component as? JComponent)?.getClientProperty(PREVENT_RECURSIVE_BACKGROUND_CHANGE) ?: return false

      return preventRecoloring == true
    }

    private fun updateBackgroundFor(component: Component): Boolean {
      if (component is ActionButton ||
          component is Divider ||
          component is JTextComponent ||
          component is JComboBox<*> ||
          component is EditorTextField) {
        return false
      }
      if (component.isBackgroundSet && component.background !is UIResource) {
        return false
      }
      return true
    }

    private fun setBackgroundFor(component: Component, bg: Color) {
      if (isRecursiveBackgroundUpdateDisabled(component)) {
        return
      }
      if (updateBackgroundFor(component)) {
        component.background = bg
      }
      if (component is Container) {
        for (child in component.components) {
          setBackgroundFor(child, bg)
        }
      }
    }

    internal fun setBackgroundRecursively(component: Component, bg: Color) {
      setBackgroundFor(component, bg)
    }

    private fun installDefaultFocusTraversalKeys(container: Container, id: Int) {
      container.setFocusTraversalKeys(id, KeyboardFocusManager.getCurrentKeyboardFocusManager().getDefaultFocusTraversalKeys(id))
    }

    private val HOVER_STATE_LISTENER: HoverStateListener = object : HoverStateListener() {
      override fun hoverChanged(component: Component, hovered: Boolean) {
        if (component is InternalDecoratorImpl) {
          component.isWindowHovered = hovered
          component.updateActiveAndHoverState()
        }
      }
    }
  }

  enum class Mode {
    SINGLE, VERTICAL_SPLIT, HORIZONTAL_SPLIT, CELL;

    val isSplit: Boolean
      get() = this == VERTICAL_SPLIT || this == HORIZONTAL_SPLIT
  }

  var mode: Mode = Mode.SINGLE
    private set
  private var isSplitUnsplitInProgress = false
  private var isWindowHovered = false
  private var divider: JPanel? = null
  private val dividerAndHeader = JPanel(BorderLayout())
  /** The header and the notification below it. `null` until the decorator has its header. */
  private var headerPanel: JComponent? = null

  /** The root decorator of the tool window of a frame guest that this decorator shows in place of its own header and content. */
  private var presentedDecorator: InternalDecoratorImpl? = null
  private var projectSelector: ToolWindowProjectSelector? = null
  private var disposable: CheckedDisposable? = null
  val header: ToolWindowHeader
  private val notificationHeader = Wrapper()
  private var nestedDecorators: NestedDecorators? = null
  private var splitter: Splitter? = null
  private val componentsWithEditorLikeBackground = SmartList<Component>()
  private var tabActions: List<AnAction> = emptyList()
  private val titleActions = mutableListOf<AnAction>()

  init {
    isFocusable = false
    focusTraversalPolicy = LayoutFocusTraversalPolicy()
    doUpdateMode(Mode.SINGLE)
    header = object : ToolWindowHeader(toolWindow, contentUi, gearProducer = { toolWindow.createPopupGroup(true) }) {
      override val isActive: Boolean
        get() {
          return toolWindow.isActive && !toolWindow.toolWindowManager.isNewUi &&
                 ClientProperty.get(this@InternalDecoratorImpl, INACTIVE_LOOK) != true
        }

      override fun hideToolWindow() {
        toolWindow.toolWindowManager.hideToolWindow(id = toolWindow.id, source = ToolWindowEventSource.HideButton)
      }
    }
    enableEvents(AWTEvent.COMPONENT_EVENT_MASK)
    installFocusTraversalPolicy(this, LayoutFocusTraversalPolicy())
    dividerAndHeader.isOpaque = false
    val headerPanel = JBUI.Panels.simplePanel(header).addToBottom(notificationHeader)
    this.headerPanel = headerPanel
    dividerAndHeader.add(headerPanel, BorderLayout.SOUTH)
    if (SystemInfoRt.isMac) {
      background = JBColor(Gray._200, Gray._90)
    }
    if (toolWindow.toolWindowManager.isNewUi) {
      background = JBUI.CurrentTheme.ToolWindow.background()
    }
    contentManager.addContentManagerListener(object : ContentManagerListener {
      override fun contentRemoved(event: ContentManagerEvent) {
        val parentDecorator = findParentCell() ?: return
        if (!parentDecorator.isSplitUnsplitInProgress() && !isSplitUnsplitInProgress() && contentManager.isEmpty) {
          // Find some selected content in the child contents of the parent split to preserve focus in the tool window.
          val toSelect = parentDecorator.contentManager.contentsRecursively.find { content ->
            content.manager?.isSelected(content) == true
          }

          parentDecorator.unsplit(null)

          if (toSelect != null) {
            // Focus the content later, because we are in the middle of removing the content.
            // Current content remove logic will focus the editor, but then we will focus the chosen content.
            invokeLater {
              toSelect.manager?.setSelectedContent(toSelect, true)
            }
          }
        }
      }
    })
  }

  private fun updateMode(mode: Mode) {
    if (mode != this.mode) {
      doUpdateMode(mode)
    }
  }

  /** The split decorator of this tool window that holds this cell. The decorator of another tool window is no such parent. */
  private fun findParentCell(): InternalDecoratorImpl? = findNearestDecorator(this)?.takeIf { it.toolWindow === toolWindow }

  /**
   * Shows [decorator], the root decorator of the tool window of a frame guest, in place of the header and the content of this
   * decorator. `null` brings the own header and content back. The divider and the project selector stay, see [setProjectSelector].
   * This decorator stays in the tool window pane, so the place and the size of the tool window do not change.
   *
   * This decorator paints the border or the island around the project selector and [decorator], see [addInHolder].
   * [decorator] paints none.
   */
  internal fun present(decorator: InternalDecoratorImpl?) {
    if (presentedDecorator === decorator) {
      return
    }
    // the holder of the old decorator leaves this decorator, but it keeps its child
    presentedDecorator?.let { it.parent?.remove(it) }
    presentedDecorator = decorator
    doUpdateMode(mode)
    applyWindowInfo(toolWindow.windowInfo)
    revalidate()
    repaint()
    projectSelectorRowChanged()
  }

  /**
   * Puts the row of [selector] above the header: the row selects the project whose tool window this decorator shows.
   * The row is inside the border or the island of this decorator, also above a presented decorator, see [present].
   * When the content of this decorator is split, each cell has its header, and the row is above the cells.
   *
   * The row has the window buttons of the tool window, and the headers below the row have none, see [hasProjectSelectorRow].
   */
  internal fun setProjectSelector(selector: ToolWindowProjectSelector?) {
    if (projectSelector === selector) {
      return
    }
    projectSelector?.let { dividerAndHeader.remove(it.component) }
    projectSelector = selector
    if (selector != null) {
      dividerAndHeader.add(selector.component, BorderLayout.CENTER)
    }
    if (mode.isSplit && presentedDecorator == null) {
      // the split content shows only the cells, see `doUpdateMode`: the selector comes above them and leaves with no rebuild of the cells
      if (selector != null) {
        add(dividerAndHeader, BorderLayout.NORTH)
      }
      else {
        remove(dividerAndHeader)
      }
      revalidate()
      repaint()
    }
    dividerAndHeader.revalidate()
    dividerAndHeader.repaint()
    projectSelectorRowChanged()
  }

  /**
   * Tells whether the row of a project selector shows above the headers of the tool window of this decorator.
   * The row is in the root decorator of the tool window, or in the decorator of the tool window that presents it.
   * The row then has the Dock, Show Options Menu and Hide buttons, so a header below the row does not show them.
   */
  internal fun hasProjectSelectorRow(): Boolean {
    return (toolWindow.presentedBy ?: toolWindow).decorator?.projectSelector != null
  }

  /**
   * The row of the project selector came or left, or another decorator is below it. The header toolbars of this decorator
   * and of the presented decorator get their buttons again, and the toolbar of the row gets its visible state.
   */
  private fun projectSelectorRowChanged() {
    forAllNestedDecorators { it.header.getToolbar().updateActionsAsync() }
    presentedDecorator?.forAllNestedDecorators { it.header.getToolbar().updateActionsAsync() }
    updateProjectSelectorToolbar()
  }

  /**
   * Shows the options menu of the tool window of this root decorator at the place of [inputEvent].
   * The menu opens from the header that shows. When the content is split, it is the header of the cell with the active look.
   */
  internal fun showOptionsMenu(inputEvent: InputEvent) {
    val cells = getOrderedCells()
    val cell = cells.firstOrNull { ClientProperty.get(it, INACTIVE_LOOK) != true } ?: cells.first()
    cell.header.showOptionsMenu(inputEvent)
  }

  private fun doUpdateMode(mode: Mode) {
    this.mode = mode
    removeAll()
    border = null
    val presentedDecorator = presentedDecorator
    // the presented decorator has its header, and each cell of split content has one
    headerPanel?.isVisible = presentedDecorator == null && !mode.isSplit
    if (presentedDecorator != null) {
      // the child has the header, and this decorator keeps the divider, the project selector, the border and the island
      layout = BorderLayout()
      addInHolder(presentedDecorator)
      if (!mode.isSplit) {
        disposeNestedContentManagers()
      }
      return
    }
    when (mode) {
      Mode.SINGLE, Mode.CELL -> {
        layout = BorderLayout()
        if (toolWindow.isPresented) {
          // the decorator of the presenting tool window paints the border and the island, see `present`
          add(dividerAndHeader, BorderLayout.NORTH)
          add(myDecoratorChild, BorderLayout.CENTER)
        }
        else {
          addInHolder(myDecoratorChild)
        }

        disposeNestedContentManagers()
        return
      }
      Mode.VERTICAL_SPLIT, Mode.HORIZONTAL_SPLIT -> {
        val splitter = OnePixelSplitter(mode == Mode.VERTICAL_SPLIT)
        val decorators = nestedDecorators!!
        splitter.setFirstComponent(decorators.first)
        splitter.setSecondComponent(decorators.second)
        this.splitter = splitter
        layout = BorderLayout()
        if (projectSelector != null) {
          // the user selects the project also when this decorator shows split content of the frame owner
          add(dividerAndHeader, BorderLayout.NORTH)
        }
        add(splitter, BorderLayout.CENTER)
      }
    }
  }

  /**
   * Adds the divider, the header and [content] to this decorator. The theme paints the border or the island around them:
   * its holder takes the three components. Without a theme customization, this decorator has the border itself.
   */
  private fun addInHolder(content: JComponent) {
    val holder = InternalUICustomization.getInstance()?.toolWindowUIDecorator
      ?.decorateAndReturnHolder(dividerAndHeader, content, toolWindow) { InnerPanelBorder(toolWindow) }
    if (holder != null) {
      add(holder, BorderLayout.CENTER)
    }
    else {
      add(dividerAndHeader, BorderLayout.NORTH)
      add(content, BorderLayout.CENTER)
      border = InnerPanelBorder(toolWindow)
    }
  }

  private fun disposeNestedContentManagers() {
    nestedDecorators?.let {
      Disposer.dispose(it.first.contentManager)
      Disposer.dispose(it.second.contentManager)
    }
  }

  fun splitWithContent(content: Content,
                       @MagicConstant(
                         intValues = [SwingConstants.CENTER.toLong(), SwingConstants.TOP.toLong(), SwingConstants.LEFT.toLong(), SwingConstants.BOTTOM.toLong(), SwingConstants.RIGHT.toLong(), -1]) dropSide: Int,
                       dropIndex: Int) {
    if (dropSide == -1 || dropSide == SwingConstants.CENTER || dropIndex >= 0) {
      contentManager.addContent(content, dropIndex)
      contentManager.setSelectedContent(content, true)
      return
    }
    val firstDecorator = toolWindow.createCellDecorator().also {
      it.setTabActions(tabActions)
      it.setTitleActions(titleActions)
    }
    attach(firstDecorator)
    val secondDecorator = toolWindow.createCellDecorator().also {
      it.setTabActions(tabActions)
      it.setTitleActions(titleActions)
    }
    attach(secondDecorator)
    nestedDecorators = NestedDecorators(firstDecorator, secondDecorator)

    val prevSelectedContent = contentManager.selectedContent
    val contents = contentManager.contents.toMutableList()
    if (!contents.contains(content)) {
      contents.add(content)
    }
    for (c in contents) {
      moveContent(c, this,
                  (if ((c !== content) xor (dropSide == SwingConstants.LEFT || dropSide == SwingConstants.TOP)) firstDecorator else secondDecorator))
    }
    firstDecorator.updateMode(Mode.CELL)
    secondDecorator.updateMode(Mode.CELL)
    updateMode(if (dropSide == SwingConstants.TOP || dropSide == SwingConstants.BOTTOM) Mode.VERTICAL_SPLIT else Mode.HORIZONTAL_SPLIT)

    // Update selected contents in both new split areas
    prevSelectedContent?.manager?.setSelectedContent(prevSelectedContent)
    content.manager?.setSelectedContent(content, true)
  }

  private fun raise(raiseFirst: Boolean) {
    val decorators = nestedDecorators!!
    val source = if (raiseFirst) decorators.first else decorators.second
    val (first, second) = source.nestedDecorators!!
    val mode = source.mode
    source.detach(first)
    source.detach(second)
    source.nestedDecorators = null
    val (toRemove1, toRemove2) = decorators
    toRemove1.updateMode(Mode.CELL)
    toRemove2.updateMode(Mode.CELL)
    first.setSplitUnsplitInProgress(true)
    second.setSplitUnsplitInProgress(true)
    try {
      nestedDecorators = NestedDecorators(first, second)
      this.mode = mode // Previous mode is split too
      splitter!!.orientation = mode == Mode.VERTICAL_SPLIT
      splitter!!.firstComponent = first
      splitter!!.secondComponent = second
      attach(first)
      attach(second)
    }
    finally {
      first.setSplitUnsplitInProgress(false)
      second.setSplitUnsplitInProgress(false)
      Disposer.dispose(toRemove1.contentManager)
      Disposer.dispose(toRemove2.contentManager)
    }
  }

  private fun detach(decorator: InternalDecoratorImpl?) {
    val parentManager = contentManager
    val childManager = decorator!!.contentManager
    if (parentManager is ContentManagerImpl && childManager is ContentManagerImpl) {
      parentManager.removeNestedManager((childManager as ContentManagerImpl?)!!)
    }
  }

  private fun attach(decorator: InternalDecoratorImpl?) {
    val parentManager = contentManager
    val childManager = decorator!!.contentManager
    if (parentManager is ContentManagerImpl && childManager is ContentManagerImpl) {
      parentManager.addNestedManager(childManager)
    }
  }

  fun canUnsplit(): Boolean {
    if (mode != Mode.CELL) return false
    val parent = findParentCell() ?: return false
    val decorators = parent.nestedDecorators ?: return false
    return this == decorators.first && decorators.second.mode == Mode.CELL ||
           this == decorators.second && decorators.first.mode == Mode.CELL
  }

  fun unsplit(toSelect: Content?) {
    if (!mode.isSplit) {
      findParentCell()?.unsplit(toSelect)
      return
    }
    if (isSplitUnsplitInProgress()) {
      return
    }
    setSplitUnsplitInProgress(true)
    try {
      val decorators = nestedDecorators
      when {
        decorators == null -> {
          return
        }
        decorators.first.mode.isSplit -> {
          raise(true)
          return
        }
        decorators.second.mode.isSplit -> {
          raise(false)
          return
        }
        else -> {
          for (c in decorators.first.contentManager.contents) {
            moveContent(c, decorators.first, this)
          }
          for (c in decorators.second.contentManager.contents) {
            moveContent(c, decorators.second, this)
          }
          updateMode(if (findParentCell() != null) Mode.CELL else Mode.SINGLE)
          toSelect?.manager?.setSelectedContent(toSelect, true)
          nestedDecorators = null
          splitter = null
        }
      }
    }
    finally {
      setSplitUnsplitInProgress(false)
    }
  }

  fun setSplitUnsplitInProgress(inProgress: Boolean) {
    isSplitUnsplitInProgress = inProgress
  }

  override fun isSplitUnsplitInProgress(): Boolean = isSplitUnsplitInProgress

  fun getNextCell(current: InternalDecoratorImpl): InternalDecoratorImpl? {
    return getNextPrevCellImpl(current, isNext = true)
  }

  fun getPrevCell(current: InternalDecoratorImpl): InternalDecoratorImpl? {
    return getNextPrevCellImpl(current, isNext = false)
  }

  private fun getNextPrevCellImpl(current: InternalDecoratorImpl, isNext: Boolean): InternalDecoratorImpl? {
    if (!mode.isSplit) return null

    val cells = getOrderedCells()
    val curCellIndex = cells.indexOf(current)
    return if (curCellIndex != -1) {
      val newIndex = curCellIndex + (if (isNext) 1 else -1)
      cells[(newIndex + cells.size) % cells.size]
    }
    else null
  }

  /**
   * Returns the list of all child cells (recursively) if this decorator is split.
   * Otherwise, will return the list of itself.
   */
  fun getOrderedCells(): List<InternalDecoratorImpl> {
    val cells = mutableListOf<InternalDecoratorImpl>()

    fun collectCell(decorator: InternalDecoratorImpl) {
      if (decorator.mode.isSplit) {
        val decorators = decorator.nestedDecorators!!
        collectCell(decorators.first)
        collectCell(decorators.second)
      }
      else {
        cells.add(decorator)
      }
    }

    collectCell(this)
    return cells
  }

  override fun getContentManager(): ContentManager = contentUi.contentManager

  override fun getHeaderToolbar(): ActionToolbar = header.getToolbar()

  val headerToolbarActions: ActionGroup
    get() = header.getToolbarActions()
  val tabToolbarActions: ActionGroup
    get() = contentUi.tabToolbarActions

  override fun toString(): String {
    return toolWindow.id + ": " + StringUtil.trimMiddle(contentManager.contents.joinToString { it.displayName ?: "null" }, 40) +
           " #" + System.identityHashCode(this)
  }

  private fun initDivider(): JComponent {
    divider?.let {
      return it
    }
    divider = object : JPanel() {
      override fun getCursor(): Cursor {
        val info = toolWindow.windowInfo
        val isVerticalCursor = if (info.type == ToolWindowType.DOCKED) info.anchor.isSplitVertically else info.anchor.isHorizontal
        return if (isVerticalCursor) Cursor.getPredefinedCursor(Cursor.S_RESIZE_CURSOR)
        else Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR)
      }
    }
    return divider!!
  }

  override fun doLayout() {
    super.doLayout()
    initDivider().bounds = when (toolWindow.anchor) {
      ToolWindowAnchor.TOP -> Rectangle(0, height - 1, width, 0)
      ToolWindowAnchor.LEFT -> Rectangle(width - 1, 0, 0, height)
      ToolWindowAnchor.BOTTOM -> Rectangle(0, 0, width, 0)
      ToolWindowAnchor.RIGHT -> Rectangle(0, 0, 0, height)
      else -> Rectangle(0, 0, 0, 0)
    }
  }

  fun applyWindowInfo(info: WindowInfo) {
    if (toolWindow.isPresented) {
      // the decorator of the presenting tool window has the divider and the external decorator
      return
    }
    if (info.type == ToolWindowType.SLIDING) {
      val anchor = info.anchor
      if (LOG.isDebugEnabled) {
        LOG.debug("The sliding window ${info.id} anchor is now $anchor")
      }
      val divider = initDivider()
      divider.invalidate()
      when (anchor) {
        ToolWindowAnchor.TOP -> add(divider, BorderLayout.SOUTH)
        ToolWindowAnchor.LEFT -> add(divider, BorderLayout.EAST)
        ToolWindowAnchor.BOTTOM -> dividerAndHeader.add(divider, BorderLayout.NORTH)
        ToolWindowAnchor.RIGHT -> add(divider, BorderLayout.WEST)
      }
      divider.preferredSize = Dimension(0, 0)
    }
    else if (divider != null) {
      if (LOG.isDebugEnabled) {
        LOG.debug("Removing divider of the non-sliding (${info.type}) window ${info.id}")
      }
      // docked and floating windows don't have divider
      divider!!.parent?.remove(divider)
      divider = null
    }

    // push "apply" request forward
    if (!info.type.isInternal) {
      getExternalDecorator(info.type)?.apply(info)
    }
  }

  internal fun getExternalDecorator(type: ToolWindowType): ToolWindowExternalDecorator? {
    var result: ToolWindowExternalDecorator? = null
    var component: Component? = this
    while (component != null) {
      result = ClientProperty.get(component, ToolWindowExternalDecorator.DECORATOR_PROPERTY)
      if (result != null && result.getToolWindowType() == type) {
        break
      }
      component = component.parent
    }
    return result
  }

  override fun uiDataSnapshot(sink: DataSink) {
    toolWindow.dataContextProject?.let { sink[CommonDataKeys.PROJECT] = it }
    sink[PlatformDataKeys.TOOL_WINDOW] = toolWindow
    sink[PlatformDataKeys.CONTENT_MANAGER] = contentManager
    if (contentManager.contentCount > 1) {
      sink[PlatformDataKeys.NONEMPTY_CONTENT_MANAGER] = contentManager
    }
    sink[PlatformDataKeys.TOOL_WINDOW_CONTENT_MANAGER] = contentManager
    sink[ToolWindowContentUi.DATA_KEY] = contentUi
  }

  fun setTitleActions(actions: List<AnAction>) {
    titleActions.clear()
    titleActions.addAll(actions)
    header.setAdditionalTitleActions(titleActions)
    nestedDecorators?.let {
      it.first.setTitleActions(actions)
      it.second.setTitleActions(actions)
    }
  }

  fun setTabActions(actions: List<AnAction>) {
    tabActions = actions
    contentUi.setTabActions(actions)
    nestedDecorators?.let {
      it.first.setTabActions(actions)
      it.second.setTabActions(actions)
    }
  }

  private inner class InnerPanelBorder(private val window: ToolWindowImpl) : Border {

    private var paintLeftExternalBorder = false
    private var paintLeftInternalBorder = false
    private var paintRightExternalBorder = false
    private var paintRightInternalBorder = false

    override fun paintBorder(c: Component, g: Graphics, x: Int, y: Int, width: Int, height: Int) {
      doPaintBorder(c, g, x, y, width, height)
    }

    private fun doPaintBorder(c: Component, g: Graphics, x: Int, y: Int, width: Int, height: Int) {
      val insets = getBorderInsets(c)
      g as Graphics2D
      doPaintExternalBorder(g, insets, x, y, width, height)
      doPaintInternalBorder(g, insets, x, y, height, width)
    }

    private fun doPaintExternalBorder(
      g: Graphics2D,
      insets: Insets,
      x: Int,
      y: Int,
      width: Int,
      height: Int,
      ) {
      if (insets.top > 0) {
        val anchor = window.windowInfo.anchor
        if (anchor == ToolWindowAnchor.BOTTOM || (anchor == ToolWindowAnchor.RIGHT && window.windowInfo.isSplit)) {
          g.color = JBUI.CurrentTheme.ToolWindow.mainBorderColor()
        }
        else {
          g.color = JBUI.CurrentTheme.MainToolbar.borderColor()
        }
        LinePainter2D.paint(g, x.toDouble(), (y + insets.top - 1).toDouble(), (x + width - 1).toDouble(),
                            (y + insets.top - 1).toDouble())
        LinePainter2D.paint(g, x.toDouble(), (y + insets.top).toDouble(), (x + width - 1).toDouble(), (y + insets.top).toDouble())
      }
      g.color = JBUI.CurrentTheme.ToolWindow.mainBorderColor()
      if (paintLeftExternalBorder) {
        LinePainter2D.paint(g, (x - 1).toDouble(), y.toDouble(), (x - 1).toDouble(), (y + height).toDouble())
        LinePainter2D.paint(g, x.toDouble(), y.toDouble(), x.toDouble(), (y + height).toDouble())
      }
      if (paintRightExternalBorder) {
        LinePainter2D.paint(g, (x + width - 1).toDouble(), (y + insets.top).toDouble(), (x + width - 1).toDouble(),
                            (y + height).toDouble())
        LinePainter2D.paint(g, (x + width).toDouble(), (y + insets.top).toDouble(), (x + width).toDouble(),
                            (y + height).toDouble())
      }
      if (insets.bottom > 0) {
        LinePainter2D.paint(g, x.toDouble(), (y + height - 1).toDouble(), (x + width).toDouble(), (y + height - 1).toDouble())
        LinePainter2D.paint(g, x.toDouble(), (y + height).toDouble(), (x + width).toDouble(), (y + height).toDouble())
      }
    }

    private fun doPaintInternalBorder(
      g: Graphics2D,
      insets: Insets,
      x: Int,
      y: Int,
      height: Int,
      width: Int,
    ) {
      g.color = JBUI.CurrentTheme.ToolWindow.background()
      if (paintLeftInternalBorder) {
        val offset = if (paintLeftExternalBorder) 1 else 0
        LinePainter2D.paint(g, (x + offset).toDouble(), y.toDouble(), (x + offset).toDouble(), (y + height).toDouble())
      }
      if (paintRightInternalBorder) {
        val offset = if (paintRightExternalBorder) 2 else 1
        LinePainter2D.paint(g, (x + width - offset).toDouble(), (y + insets.top).toDouble(), (x + width - offset).toDouble(),
                            (y + height).toDouble())
      }
    }

    override fun getBorderInsets(c: Component): Insets {
      val toolWindowManager = window.toolWindowManager
      val windowInfo = window.windowInfo
      if (toolWindowManager.project.isDisposed ||
          !toolWindowManager.isToolWindowRegistered(window.id) ||
          window.isDisposed || !windowInfo.type.isInternal) {
        return JBInsets.emptyInsets()
      }
      val anchor = windowInfo.anchor
      val sideProperties = getSideProperties(c)
      val top = if (SideProperty.TOP_DIVIDER !in sideProperties && toolWindow.type != ToolWindowType.FLOATING &&
                    SideProperty.TOP_TOOL_WINDOW_EDGE in sideProperties) 1 else 0
      val bottom = 0
      var left = if (SideProperty.LEFT_DIVIDER !in sideProperties && anchor == ToolWindowAnchor.RIGHT &&
                     SideProperty.LEFT_TOOL_WINDOW_EDGE in sideProperties) 1 else 0
      var right = if (SideProperty.RIGHT_DIVIDER !in sideProperties && anchor == ToolWindowAnchor.LEFT &&
                      SideProperty.RIGHT_TOOL_WINDOW_EDGE in sideProperties) 1 else 0
      paintLeftExternalBorder = left > 0
      paintRightExternalBorder = right > 0
      paintLeftInternalBorder = false
      paintRightInternalBorder = false

      var component: Component = window.component
      var parent = component.parent
      var isSplitter = false
      var isFirstInSplitter = false
      var isVerticalSplitter = false
      var otherDecoratorInSplitter: InternalDecoratorImpl? = null
      while (parent != null) {
        if (parent is Splitter) {
          val splitter = parent
          isSplitter = true
          isFirstInSplitter = splitter.firstComponent === component
          otherDecoratorInSplitter = (if (isFirstInSplitter) splitter.secondComponent else splitter.firstComponent) as? InternalDecoratorImpl?
          isVerticalSplitter = splitter.isVertical
          break
        }
        component = parent
        parent = component.parent
      }
      val isTouchingTheEditor = when (anchor) {
        ToolWindowAnchor.RIGHT -> !isSplitter || isVerticalSplitter || isFirstInSplitter
        ToolWindowAnchor.LEFT -> !isSplitter || isVerticalSplitter || !isFirstInSplitter
        else -> false
      }
      if (JBColor.border() == EditorColorsManager.getInstance().globalScheme.defaultBackground) {
        // Might need another border if the tool window has an editor-like component touching the corresponding edge.
        // Five cases overall:
        // 1. The tool window on the right touches the editor and has the same background on the left edge.
        // 2. The tool window on the right touches another tool window (side-by-side) and they both have editor backgrounds along that edge.
        // 3. The tool window on the left touches the editor and has the same background on the right edge.
        // 4. The tool window on the left touches another tool window (side-by-side) and they both have editor backgrounds along that edge.
        // 5. Two tool windows on the bottom (in a splitter) have editor background along the common edge.
        // In the 5th case we draw borders on the right side of the divider. The choice between left and right is random, but drawing both looks ugly.
        if ((
            anchor == ToolWindowAnchor.RIGHT &&
            hasEditorLikeComponentOnTheLeft() &&
            (isTouchingTheEditor || otherDecoratorInSplitter?.hasEditorLikeComponentOnTheRight() == true) // cases 1 & 2
          ) || (
            anchor == ToolWindowAnchor.BOTTOM &&
            hasEditorLikeComponentOnTheLeft() &&
            isSplitter &&
            !isFirstInSplitter &&
            otherDecoratorInSplitter?.hasEditorLikeComponentOnTheRight() == true // case 5
        )) {
          ++left
          paintLeftInternalBorder = true
        }
        if (
            anchor == ToolWindowAnchor.LEFT &&
            hasEditorLikeComponentOnTheRight() &&
            (isTouchingTheEditor || otherDecoratorInSplitter?.hasEditorLikeComponentOnTheLeft() == true) // cases 3 & 4
        ) {
          ++right
          paintRightInternalBorder = true
        }
      }
      return Insets(top, left, bottom, right)
    }

    override fun isBorderOpaque(): Boolean {
      return false
    }
  }

  /**
   * Determines what sides of the component [c] are adjacent to dividers and what sides touch the edges of the tool window.
   */
  private fun getSideProperties(c: Component): Set<SideProperty> {
    val result = EnumSet.of(SideProperty.LEFT_TOOL_WINDOW_EDGE, SideProperty.RIGHT_TOOL_WINDOW_EDGE,
                            SideProperty.TOP_TOOL_WINDOW_EDGE, SideProperty.BOTTOM_TOOL_WINDOW_EDGE)
    var component = c
    var reachedToolWindow = component == toolWindow.decorator
    var parent = component.parent
    while (parent != null) {
      if (parent == toolWindow.decorator) {
        reachedToolWindow = true
      }

      when (parent) {
        is Splitter -> {
          val splitter = parent
          if (splitter.isVertical) {
            if (component == splitter.firstComponent) {
              result.add(SideProperty.BOTTOM_DIVIDER)
              if (!reachedToolWindow) {
                result.remove(SideProperty.BOTTOM_TOOL_WINDOW_EDGE)
              }
            } else {
              result.add(SideProperty.TOP_DIVIDER)
              if (!reachedToolWindow) {
                result.remove(SideProperty.TOP_TOOL_WINDOW_EDGE)
              }
            }
          } else if (component == splitter.firstComponent) {
            result.add(SideProperty.RIGHT_DIVIDER)
            if (!reachedToolWindow) {
              result.remove(SideProperty.RIGHT_TOOL_WINDOW_EDGE)
            }
          }
          else {
            result.add(SideProperty.LEFT_DIVIDER)
            if (!reachedToolWindow) {
              result.remove(SideProperty.LEFT_TOOL_WINDOW_EDGE)
            }
          }
        }

        is InternalDecoratorImpl -> {}

        else -> break
      }
      component = parent
      parent = component.parent
    }

    return result
  }

  private fun hasEditorLikeComponentOnTheLeft(): Boolean = componentsWithEditorLikeBackground.any {
    // 2px used as the maximum border width, to avoid the chicken-and-egg dependency:
    // 1. We need to check if there's an editor touching the left edge to calculate the border width.
    // 2. We need to know the border width to figure out what exactly is the left edge.
    // So we just assume everything that's small enough is nothing but a border.
    // In the worst case we'll just paint an extra border when it's not really needed.
    it.locationRelativeToDecorator.x <= 2
  }

  private fun hasEditorLikeComponentOnTheRight(): Boolean = componentsWithEditorLikeBackground.any {
    it.locationRelativeToDecorator.x + width >= this@InternalDecoratorImpl.width - 2
  }

  private val Component.locationRelativeToDecorator: Point
    get() = location.also { point ->
      SwingUtilities.convertPoint(parent, point, this@InternalDecoratorImpl)
    }

  override fun getHeaderHeight(): Int {
    return header.preferredSize.height
  }

  override fun setHeaderVisible(value: Boolean) {
    header.isVisible = value
  }

  override fun isHeaderVisible(): Boolean {
    return header.isVisible
  }

  val isActive: Boolean
    get() = toolWindow.isActive

  fun updateActiveAndHoverState() {
    val isVisible = showsHeaderIconsAlways() || isWindowHovered || header.isPopupShowing || toolWindow.isActive

    val toolbar = header.getToolbar()
    if (toolbar is AlphaAnimated) {
      toolbar.alphaContext.isVisible = isVisible
    }

    val tabToolbar = contentUi.tabToolbar
    if (tabToolbar != null && tabToolbar is AlphaAnimated) {
      tabToolbar.alphaContext.isVisible = isVisible
    }

    // the row of the project selector is in the root decorator of the presenting tool window
    (toolWindow.presentedBy ?: toolWindow).decorator?.updateProjectSelectorToolbar()
  }

  /** Tells whether the icons of the header toolbars of the tool window show also while the tool window is not in use. */
  private fun showsHeaderIconsAlways(): Boolean {
    // the tool window calls this function while it creates its content manager, so the read must not start that creation again
    val isHoverAlphaAnimationEnabled =
      toolWindow.toolWindowManager.isNewUi &&
      !AdvancedSettings.getBoolean("ide.always.show.tool.window.header.icons") &&
      toolWindow.getComponentIfInitialized()?.getClientProperty(ToolWindowContentUi.DONT_HIDE_TOOLBAR_IN_HEADER) != true
    val narrow = this.toolWindow.decorator?.width?.let { it < JBUI.scale(120) } ?: false
    return narrow || !isHoverAlphaAnimationEnabled
  }

  /**
   * Shows or hides the icons of the toolbar of the project selector row, as [updateActiveAndHoverState] does for a header toolbar.
   * This decorator is the root decorator of the presenting tool window. The icons show while the mouse is over this decorator,
   * while the tool window is active, and while a header of this decorator or of the presented decorator shows a popup.
   * The presented decorator is inside this decorator, so the mouse over it is also over this decorator.
   * The tool window that shows below the row decides whether the icons always show.
   */
  private fun updateProjectSelectorToolbar() {
    val toolbar = projectSelector?.toolbar as? AlphaAnimated ?: return
    val presentedDecorator = presentedDecorator
    toolbar.alphaContext.isVisible = (presentedDecorator ?: this).showsHeaderIconsAlways() ||
                                     isWindowHovered ||
                                     toolWindow.isActive ||
                                     showsHeaderPopup() ||
                                     presentedDecorator?.showsHeaderPopup() == true
  }

  /** Tells whether the header of this decorator or the header of one of its cells shows a popup. */
  private fun showsHeaderPopup(): Boolean {
    var result = false
    forAllNestedDecorators { result = result || it.header.isPopupShowing }
    return result
  }

  fun activate(source: ToolWindowEventSource?) {
    toolWindow.fireActivated(source!!)
  }

  val toolWindowId: String
    get() = toolWindow.id

  var headerComponent: JComponent?
    get() {
      val component = notificationHeader.targetComponent
      return if (component !== notificationHeader) component else null
    }
    set(notification) {
      notificationHeader.setContent(notification)
    }

  val headerScreenBounds: Rectangle?
    get() {
      if (!header.isShowing) {
        return null
      }
      val bounds = header.bounds
      bounds.location = header.locationOnScreen
      return bounds
    }

  override fun addNotify() {
    if (LOG.isTraceEnabled) {
      LOG.trace(Throwable("Tool window $toolWindowId shown"))
    }
    super.addNotify()

    disposable?.let {
      Disposer.dispose(it)
    }

    val divider = divider
    val disposable = Disposer.newCheckedDisposable()
    this.disposable = disposable
    HOVER_STATE_LISTENER.addTo(this, disposable)
    updateActiveAndHoverState()
    if (divider != null) {
      val glassPane = rootPane.glassPane as IdeGlassPane
      val listener = ResizeOrMoveDocketToolWindowMouseListener(divider, glassPane, this)
      glassPane.addMouseMotionPreprocessor(listener, disposable)
      glassPane.addMousePreprocessor(listener, disposable)
    }
    contentUi.update()

    // no drag of a tab out of a presented tool window: the window of the presenting tool window holds it
    if (!toolWindow.isPresented && (toolWindow.type == ToolWindowType.WINDOWED || toolWindow.type == ToolWindowType.FLOATING)) {
      ToolWindowInnerDragHelper(disposable, this).start()
    }
  }

  override fun removeNotify() {
    if (LOG.isTraceEnabled) {
      LOG.trace(Throwable("Tool window $toolWindowId hidden"))
    }
    super.removeNotify()

    val disposable = disposable
    if (disposable != null && !disposable.isDisposed) {
      this.disposable = null
      Disposer.dispose(disposable)
    }
  }

  override fun reshape(x: Int, y: Int, w: Int, h: Int) {
    val rectangle = bounds
    super.reshape(x, y, w, h)
    val topLevelDecorator = findTopLevelDecorator(this)
    if (topLevelDecorator != null && topLevelDecorator.isShowing) { // topLevelDecorator != null means that this is not a top level one.
      val hideLabel: Any? = if (SwingUtilities.convertPoint(this, x, y, topLevelDecorator) == Point()) null else "true"
      putClientProperty(ToolWindowContentUi.HIDE_ID_LABEL, hideLabel)
      val topScreenLocation = topLevelDecorator.locationOnScreen
      topScreenLocation.x += topLevelDecorator.width
      val screenLocation = locationOnScreen
      screenLocation.x += w
      val hideButtons = if (topScreenLocation == screenLocation) null else java.lang.Boolean.TRUE
      putClientProperty(HIDE_COMMON_TOOLWINDOW_BUTTONS, hideButtons)
    }
    if (!rectangle.equals(bounds)) {
      contentUi.update()
    }
  }

  fun setDropInfoIndex(index: Int, width: Int) {
    contentUi.setDropInfoIndex(index, width)
  }

  fun updateBounds(dragEvent: MouseEvent) {
    //"Undock" mode only, for "Dock" mode processing see com.intellij.openapi.wm.impl.content.ToolWindowContentUi.initMouseListeners
    val anchor = toolWindow.anchor
    val windowPane = parent
    val lastPoint = SwingUtilities.convertPoint(dragEvent.component, dragEvent.point, windowPane)
    lastPoint.x = MathUtil.clamp(lastPoint.x, 0, windowPane.width)
    lastPoint.y = MathUtil.clamp(lastPoint.y, 0, windowPane.height)
    val bounds = bounds
    when (anchor) {
      ToolWindowAnchor.TOP -> setBounds(0, 0, bounds.width, lastPoint.y)
      ToolWindowAnchor.LEFT -> setBounds(0, 0, lastPoint.x, bounds.height)
      ToolWindowAnchor.BOTTOM -> setBounds(0, lastPoint.y, bounds.width, windowPane.height - lastPoint.y)
      ToolWindowAnchor.RIGHT -> setBounds(lastPoint.x, 0, windowPane.width - lastPoint.x, bounds.height)
    }
    validate()
  }

  private class ResizeOrMoveDocketToolWindowMouseListener(private val divider: JComponent,
                                                          private val glassPane: IdeGlassPane,
                                                          private val decorator: InternalDecoratorImpl) : MouseAdapter() {
    private var isDragging = false
    private fun isInDragZone(e: MouseEvent): Boolean {
      if (!divider.isShowing
          || (divider.width == 0 && divider.height == 0)
          || e.id == MouseEvent.MOUSE_DRAGGED) return false

      val point = SwingUtilities.convertPoint(e.component, e.point, divider)
      val isTopBottom = decorator.toolWindow.windowInfo.anchor.isHorizontal
      val activeArea = Rectangle(divider.size)

      var resizeArea = ToolWindowPane.headerResizeArea
      val target = SwingUtilities.getDeepestComponentAt(e.component, e.point.x, e.point.y)
      if (target is JScrollBar || target is ActionButton) {
        resizeArea /= 3
      }

      if (isTopBottom) {
        activeArea.y -= resizeArea
        activeArea.height += 2 * resizeArea
      }
      else {
        activeArea.x -= resizeArea
        activeArea.width += 2 * resizeArea
      }

      return activeArea.contains(point)
    }

    private fun updateCursor(event: MouseEvent, isInDragZone: Boolean) {
      if (isInDragZone) {
        glassPane.setCursor(divider.cursor, divider)
        event.consume()
      }
    }

    override fun mousePressed(e: MouseEvent) {
      isDragging = isInDragZone(e)
      updateCursor(e, isDragging)
    }

    override fun mouseClicked(e: MouseEvent) {
      updateCursor(e, isInDragZone(e))
    }

    override fun mouseReleased(e: MouseEvent) {
      updateCursor(e, isInDragZone(e))
      isDragging = false
    }

    override fun mouseMoved(e: MouseEvent) {
      updateCursor(e, isDragging || isInDragZone(e))
    }

    override fun mouseDragged(e: MouseEvent) {
      if (!isDragging) {
        return
      }
      decorator.updateBounds(e)
      e.consume()
    }
  }

  override fun putInfo(info: MutableMap<in String, in String>) {
    info["toolWindowTitle"] = toolWindow.title!!
    val selection = toolWindow.contentManager.selectedContent
    if (selection != null) {
      info["toolWindowTab"] = selection.tabName
    }
  }

  override fun getAccessibleContext(): AccessibleContext {
    if (accessibleContext == null) {
      accessibleContext = AccessibleInternalDecorator()
    }
    return accessibleContext
  }

  /** Executes the given action for this and nested decorators. */
  private fun forAllNestedDecorators(action: (InternalDecoratorImpl) -> Unit) {
    action(this)
    nestedDecorators?.let {
      it.first.forAllNestedDecorators(action)
      it.second.forAllNestedDecorators(action)
    }
  }

  /** Requests focus transfer to the preferred focusable component of the selected content. */
  internal fun requestContentFocus() {
    presentedDecorator?.let {
      it.requestContentFocus()
      return
    }
    val component = contentUi.contentManager.selectedContent?.preferredFocusableComponent
    if (component != null && component.isShowing) {
      component.requestFocusInWindow()
    }
  }

  // Specify "data" for the destructuring methods.
  private data class NestedDecorators(
    val first: InternalDecoratorImpl,
    val second: InternalDecoratorImpl,
  )

  private inner class AccessibleInternalDecorator : AccessibleJPanel() {
    override fun getAccessibleName(): String {
      return super.getAccessibleName()
             ?: (
               ((toolWindow.title?.takeIf(String::isNotEmpty) ?: toolWindow.stripeTitle).takeIf(String::isNotEmpty) ?: toolWindow.id)
               + " " + IdeBundle.message("internal.decorator.accessible.postfix")
                )
    }

    override fun getAccessibleRole(): AccessibleRole {
      return AccessibilityUtils.GROUPED_ELEMENTS
    }
  }

  private enum class SideProperty {
    // Sides adjacent to dividers.
    LEFT_DIVIDER,
    RIGHT_DIVIDER,
    TOP_DIVIDER,
    BOTTOM_DIVIDER,
    // Sides adjacent to the edges of the containing tool window.
    LEFT_TOOL_WINDOW_EDGE,
    RIGHT_TOOL_WINDOW_EDGE,
    TOP_TOOL_WINDOW_EDGE,
    BOTTOM_TOOL_WINDOW_EDGE,
  }
}
