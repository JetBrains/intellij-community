// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application.impl.islands

import com.intellij.ide.actions.DistractionFreeModeController
import com.intellij.ide.impl.ProjectUtil
import com.intellij.ide.ui.LafManager
import com.intellij.ide.ui.LafManagerListener
import com.intellij.ide.ui.RegistryBooleanOptionDescriptor
import com.intellij.ide.ui.UISettings
import com.intellij.ide.ui.UITheme
import com.intellij.ide.ui.experimental.ExperimentalUiCollector
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.impl.InternalUICustomization
import com.intellij.openapi.application.impl.ToolWindowUIDecorator
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.ex.EditorSettingsExternalizable
import com.intellij.openapi.editor.impl.EditorHeaderComponent
import com.intellij.openapi.editor.impl.SearchReplaceFacade
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.impl.EditorCompositePanel
import com.intellij.openapi.fileEditor.impl.EditorTopPanel
import com.intellij.openapi.fileEditor.impl.EditorsSplitters
import com.intellij.openapi.fileEditor.impl.createTopBottomSideBorder
import com.intellij.openapi.options.advanced.AdvancedSettings
import com.intellij.openapi.options.advanced.AdvancedSettingsChangeListener
import com.intellij.openapi.ui.Divider
import com.intellij.openapi.ui.OnePixelDivider
import com.intellij.openapi.ui.Splittable
import com.intellij.openapi.ui.getUserData
import com.intellij.openapi.ui.putUserData
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.SystemInfoRt
import com.intellij.openapi.wm.IdeFrame
import com.intellij.openapi.wm.IdeGlassPane
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.WindowManager
import com.intellij.openapi.wm.ex.ToolWindowManagerEx
import com.intellij.openapi.wm.impl.FrameEditorArea
import com.intellij.openapi.wm.impl.IdeBackgroundUtil
import com.intellij.openapi.wm.impl.IdeFrameImpl
import com.intellij.openapi.wm.impl.IdeGlassPaneEx
import com.intellij.openapi.wm.impl.IdeGlassPaneImpl
import com.intellij.openapi.wm.impl.InternalDecorator
import com.intellij.openapi.wm.impl.ProjectFrameHelper
import com.intellij.openapi.wm.impl.ToolWindowImpl
import com.intellij.openapi.wm.impl.ToolWindowManagerImpl
import com.intellij.openapi.wm.impl.content.ContentLayout
import com.intellij.openapi.wm.impl.customFrameDecorations.header.CustomWindowHeaderUtil
import com.intellij.openapi.wm.impl.headertoolbar.MainToolbar
import com.intellij.openapi.wm.impl.isInternal
import com.intellij.toolWindow.InternalDecoratorImpl
import com.intellij.toolWindow.ToolWindowButtonManager
import com.intellij.toolWindow.ToolWindowPaneNewButtonManager
import com.intellij.toolWindow.xNext.island.XNextIslandHolder
import com.intellij.ui.AbstractBorderPainter
import com.intellij.ui.ClientProperty
import com.intellij.ui.DefaultBorderPainter
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.ExperimentalUI
import com.intellij.ui.Gray
import com.intellij.ui.IslandsState
import com.intellij.ui.JBColor
import com.intellij.ui.SideBorder
import com.intellij.ui.WindowRoundedCornersManager
import com.intellij.ui.components.panels.Wrapper
import com.intellij.ui.paint.LinePainter2D
import com.intellij.ui.paint.PaintUtil
import com.intellij.ui.paint.RectanglePainter2D
import com.intellij.ui.scale.JBUIScale
import com.intellij.ui.scale.ScaleContext
import com.intellij.ui.tabs.JBTabPainter
import com.intellij.ui.tabs.JBTabsPosition
import com.intellij.ui.tabs.ProjectTabsComponent
import com.intellij.ui.tabs.WindowTabsManager
import com.intellij.ui.tabs.impl.JBEditorTabs
import com.intellij.ui.tabs.impl.JBTabsImpl
import com.intellij.ui.tabs.impl.TabLabel
import com.intellij.ui.tabs.impl.TabPainterAdapter
import com.intellij.util.ui.JBEmptyBorder
import com.intellij.util.ui.JBInsets
import com.intellij.util.ui.JBSwingUtilities
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.StartupUiUtil
import com.intellij.util.ui.UIUtil
import fleet.util.cast
import org.jetbrains.annotations.ApiStatus
import java.awt.AWTEvent
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Insets
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.Shape
import java.awt.Toolkit
import java.awt.event.AWTEventListener
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.HierarchyEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.awt.geom.AffineTransform
import java.awt.geom.Path2D
import java.awt.geom.PathIterator
import java.awt.geom.Rectangle2D
import java.util.function.Predicate
import java.util.function.Supplier
import javax.swing.JComponent
import javax.swing.JFrame
import javax.swing.SwingConstants
import javax.swing.UIManager
import javax.swing.border.AbstractBorder
import javax.swing.border.Border

private data class WindowBackgroundComponentData(val origOpaque: Boolean, val origBackground: Color?)

private val WINDOW_BACKGROUND_COMPONENT_KEY: Key<WindowBackgroundComponentData> = Key.create("Islands.WINDOW_BACKGROUND_COMPONENT_KEY")

private val DEFAULT_THEME_IDS = setOf(
  UITheme.EXPERIMENTAL_DARK_ID,
  UITheme.EXPERIMENTAL_LIGHT_ID,
  UITheme.EXPERIMENTAL_LIGHT_WITH_LIGHT_HEADER_ID,
  "JetBrainsHighContrastTheme",
  "Darcula",
)

private fun isDefaultTheme(): Boolean {
  val id = LafManager.getInstance().currentUIThemeLookAndFeel?.id ?: return false
  return id in DEFAULT_THEME_IDS
}

internal val islandsInactiveAlpha: Float
  get() = JBUI.getFloat("Island.inactiveAlpha", 0.5f)

@ApiStatus.Internal
class IslandsUICustomization : InternalUICustomization() {

  private var isManyIslandEnabledCache: Boolean? = null

  private val isManyIslandEnabled: Boolean
    get() {
      var value = isManyIslandEnabledCache
      if (value == null) {
        val isManyIslandCustomTheme: Boolean

        if (ExperimentalUI.isNewUI()) {
          val themeValue = JBUI.getInt("Islands", 0)
          isManyIslandCustomTheme = themeValue == 0 && !isDefaultTheme() && AdvancedSettings.getBoolean("ide.ui.theme.custom.islands")
          value = isManyIslandCustomTheme || themeValue == 1
        }
        else {
          value = false
          isManyIslandCustomTheme = false
        }
        isManyIslandEnabledCache = value
        IslandsState.setEnabled(value, isManyIslandCustomTheme)
      }
      return value
    }

  private val isBreadcrumbsAbove: Boolean
    get() {
      val settings = EditorSettingsExternalizable.getInstance()
      return settings.isBreadcrumbsShown && settings.isBreadcrumbsAbove
    }

  private val searchReplaceEmptyTopSpace: Int
    get() = if (UISettings.getInstance().editorTabPlacement == SwingConstants.TOP && !isBreadcrumbsAbove) 0 else 6

  private var isIslandsGradientEnabledCache: Boolean? = null

  private val isIslandsGradientEnabled: Boolean
    get() {
      var value = isIslandsGradientEnabledCache
      if (value == null) {
        value = UISettings.getInstance().differentiateProjects && !isBackgroundImageSet()
        isIslandsGradientEnabledCache = value
      }
      return value
    }

  private fun isBackgroundImageSet(): Boolean =
    IdeBackgroundUtil.isEditorBackgroundImageSet(null) ||
    IdeBackgroundUtil.isFrameBackgroundImageSet(null) ||
    ProjectUtil.getOpenProjects().any {
      IdeBackgroundUtil.isEditorBackgroundImageSet(it) ||
      IdeBackgroundUtil.isFrameBackgroundImageSet(it)
    }

  override fun updateBackgroundPainter() {
    isIslandsGradientEnabledCache = null
  }

  override val isProjectCustomDecorationGradientPaint: Boolean
    get() {
      return !isManyIslandEnabled
    }

  override val isMainMenuBottomBorder: Boolean
    get() {
      return !isManyIslandEnabled
    }

  override val isRoundedTabDuringDrag: Boolean
    get() = isManyIslandEnabled && (WindowRoundedCornersManager.isAvailable() || StartupUiUtil.isWaylandToolkit())

  override val toolWindowUIDecorator: ToolWindowUIDecorator = object : ToolWindowUIDecorator() {
    override fun decorateAndReturnHolder(
      divider: JComponent,
      child: JComponent,
      toolWindow: ToolWindow,
      originalBorderBuilder: () -> Border,
    ): JComponent {
      return XNextIslandHolder().apply {
        layout = BorderLayout()
        add(divider, BorderLayout.NORTH)
        add(child, BorderLayout.CENTER)

        putClientProperty("originalBorderBuilder", originalBorderBuilder)

        if (isManyIslandEnabled) {
          background = JBUI.CurrentTheme.ToolWindow.background()
          createToolWindowBorderPainter(toolWindow, this)
          if (!isColorIslandGradient()) {
            configureBackgroundPainting(child, recursive = false)
          }
        }
        else {
          border = originalBorderBuilder()
        }
      }
    }
  }

  private var forcedBackground = false

  private val noBackground: Predicate<JComponent> = Predicate<JComponent> { component ->
    if (forcedBackground) {
      false
    }
    else {
      val explicitlySetValue = component.getClientProperty(IdeBackgroundUtil.NO_BACKGROUND)
      if (explicitlySetValue is Boolean) {
        explicitlySetValue
      }
      else {
        isManyIslandEnabled && isIslandsGradientEnabled
      }
    }
  }

  private fun configureBackgroundPainting(component: JComponent, recursive: Boolean) {
    if (recursive) {
      ClientProperty.putRecursive(component, IdeBackgroundUtil.NO_BACKGROUND_PREDICATE, noBackground)
    }
    else {
      component.putClientProperty(IdeBackgroundUtil.NO_BACKGROUND_PREDICATE, noBackground)
    }
  }

  private var isBrightCached = false

  private val uiSettings by lazy { UISettings.getInstance() }

  private val awtListener = AWTEventListener { event ->
    val component = (event as HierarchyEvent).component
    if (
      (!isBrightCached && !uiSettings.differentToolwindowBackground) ||
      (event.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong()) == 0L ||
      !component.isShowing
    ) {
      return@AWTEventListener
    }

    val isToolWindow = UIUtil.getGeneralizedParentOfType(InternalDecorator::class.java, component) != null

    if (isToolWindow) {
      if (component.background == JBColor.PanelBackground && !InternalDecoratorImpl.isRecursiveBackgroundUpdateDisabled(component)) {
        if (UIUtil.getGeneralizedParentOfType(SearchReplaceWrapper::class.java, component) != null) {
          return@AWTEventListener
        }

        component.background = JBUI.CurrentTheme.ToolWindow.background()
      }
    }
  }

  init {
    if (isManyIslandEnabled) {
      isBrightCached = JBColor.isBright()
      Toolkit.getDefaultToolkit().addAWTEventListener(awtListener, AWTEvent.HIERARCHY_EVENT_MASK)
      applyMissingKeys()
    }

    var oldManyIsland = isManyIslandEnabled

    val connection = ApplicationManager.getApplication().messageBus.connect()
    connection.subscribe(LafManagerListener.TOPIC, LafManagerListener {
      val toolkit = Toolkit.getDefaultToolkit()

      toolkit.removeAWTEventListener(awtListener)
      isManyIslandEnabledCache = null

      val newManyIsland = isManyIslandEnabled

      if (newManyIsland) {
        isBrightCached = JBColor.isBright()
        toolkit.addAWTEventListener(awtListener, AWTEvent.HIERARCHY_EVENT_MASK)
        applyMissingKeys()
      }

      if (oldManyIsland == newManyIsland) {
        return@LafManagerListener
      }
      if (newManyIsland) {
        enableManyIslands()
      }
      else {
        disableManyIslands()
      }

      oldManyIsland = newManyIsland
    })

    connection.subscribe(AdvancedSettingsChangeListener.TOPIC, object : AdvancedSettingsChangeListener {
      override fun advancedSettingChanged(id: String, oldValue: Any, newValue: Any) {
        if (id == "ide.ui.theme.custom.islands") {
          RegistryBooleanOptionDescriptor.suggestRestart(null)
        }
      }
    })
  }

  private fun applyMissingKeys() {
    val uiDefaults = UIManager.getLookAndFeelDefaults()
    if (IslandsState.isCustomEnabled()) {
      uiDefaults["MainToolbar.borderColor"] = Gray.TRANSPARENT
      uiDefaults["ToolWindow.borderColor"] = Gray.TRANSPARENT
      uiDefaults["ToolWindow.Stripe.borderColor"] = Gray.TRANSPARENT
      uiDefaults["StatusBar.borderColor"] = Gray.TRANSPARENT

      val background = EditorColorsManager.getInstance().globalScheme.defaultBackground

      if (getMainBackgroundColor() == background) {
        val hsb = Color.RGBtoHSB(background.red, background.green, background.blue, null)
        uiDefaults["MainWindow.background"] = Color.getHSBColor(hsb[0], hsb[1], (hsb[2] + .03f).coerceAtMost(1f))
      }

      uiDefaults["ToolWindow.background"] = background
      uiDefaults["ToolWindow.Header.background"] = background
      uiDefaults["ToolWindow.Header.inactiveBackground"] = background
      uiDefaults["EditorTabs.background"] = background
      uiDefaults["Island.borderColor"] = background

      uiDefaults["Island.arc"] = 20
    }
  }

  private fun enableManyIslands() {
    editorTabPainterAdapter.cast<IslandsTabPainterAdapter>().isEnabled = true
    commonTabPainterAdapter.cast<IslandsTabPainterAdapter>().isEnabled = true
    debuggerTabPainterAdapter.cast<IslandsTabPainterAdapter>().isEnabled = true

    // XXX: dialogs

    for (frameHelper in WindowManager.getInstance().allProjectFrames) {
      if (frameHelper is ProjectFrameHelper) {
        configureMainFrame(frameHelper.frame, true)
      }

      UIUtil.forEachComponentInHierarchy(frameHelper.component) {
        configureMainFrameChildren(it, true)

        when (it) {
          is EditorsSplitters -> {
            createEditorBorderPainter(it)
            clearParentNoBackground(it)
          }
          is XNextIslandHolder -> {
            if (ClientProperty.isTrue(it, FrameEditorArea.ROOT_KEY)) {
              createFrameEditorAreaPainter(it)
            }
          }
          is JBEditorTabs -> {
            val parent = it.parent
            if (parent is EditorsSplitters || ClientProperty.isTrue(parent, FrameEditorArea.ROOT_KEY)) {
              configureBackgroundPainting(it, recursive = true)
            }
          }
          is ManyIslandDivider -> {
            it.configure(true)
          }
          is SearchReplaceFacade -> {
            configureSearchReplaceComponent(it as EditorHeaderComponent, true)
          }
          is EditorNotificationPanelWrapper -> {
            it.configure(true)
          }
        }
      }

      val project = frameHelper.project
      if (project != null) {
        val manager = ToolWindowManager.getInstance(project) as ToolWindowManagerEx
        updateToolStripesVisibility(manager)
        for (toolwindow in manager.toolWindows) {
          if (toolwindow is ToolWindowImpl) {
            toolwindow.getNullableDecorator()?.also {
              UIUtil.findComponentOfType(it, XNextIslandHolder::class.java)?.also { holder ->
                setToolWindowManyBorder(toolwindow, holder)
              }
            }
          }
        }
      }
    }

    ExperimentalUiCollector.islandsThemeOn.log()
  }

  private fun disableManyIslands() {
    editorTabPainterAdapter.cast<IslandsTabPainterAdapter>().isEnabled = false
    commonTabPainterAdapter.cast<IslandsTabPainterAdapter>().isEnabled = false
    debuggerTabPainterAdapter.cast<IslandsTabPainterAdapter>().isEnabled = false

    // XXX: dialogs

    for (frameHelper in WindowManager.getInstance().allProjectFrames) {
      if (frameHelper is ProjectFrameHelper) {
        configureMainFrame(frameHelper.frame, false)
      }

      UIUtil.forEachComponentInHierarchy(frameHelper.component) {
        configureMainFrameChildren(it, false)

        if (it is JComponent) {
          ClientProperty.removeRecursive(it, IdeBackgroundUtil.NO_BACKGROUND_PREDICATE)
        }

        when (it) {
          is EditorsSplitters -> {
            it.border = null
            it.borderPainter = DefaultBorderPainter()
          }
          is XNextIslandHolder -> {
            if (ClientProperty.isTrue(it, FrameEditorArea.ROOT_KEY)) {
              it.border = null
              it.borderPainter = DefaultBorderPainter()
              it.background = JBColor.PanelBackground
            }
          }
          is ManyIslandDivider -> {
            it.configure(false)
          }
          is SearchReplaceFacade -> {
            configureSearchReplaceComponent(it as EditorHeaderComponent, false)
          }
          is EditorNotificationPanelWrapper -> {
            it.configure(false)
          }
        }
      }

      val project = frameHelper.project
      if (project != null) {
        val manager = ToolWindowManagerEx.getInstanceEx(project)
        updateToolStripesVisibility(manager)
        for (toolwindow in manager.toolWindows) {
          if (toolwindow is ToolWindowImpl) {
            toolwindow.getNullableDecorator()?.also {
              UIUtil.findComponentOfType(it, XNextIslandHolder::class.java)?.also { holder ->
                setOriginalToolWindowBorder(holder)
              }
            }
          }
        }
      }
    }

    ExperimentalUiCollector.islandsThemeOff.log()
  }

  private fun setOriginalToolWindowBorder(holder: XNextIslandHolder) {
    val builder = holder.getClientProperty("originalBorderBuilder")
    if (builder is Function0<*>) {
      val border = builder()
      if (border is Border) {
        holder.border = border
      }
    }
    holder.borderPainter = DefaultBorderPainter()
    holder.background = JBColor.PanelBackground
  }

  private fun setToolWindowManyBorder(toolwindow: ToolWindow, holder: XNextIslandHolder) {
    holder.background = JBUI.CurrentTheme.ToolWindow.background()
    createToolWindowBorderPainter(toolwindow, holder)
    clearParentNoBackground(holder)

    if (!isColorIslandGradient()) {
      for (child in holder.components) {
        configureBackgroundPainting(child as JComponent, recursive = true)
      }
    }
  }

  private fun clearParentNoBackground(component: JComponent) {
    var nextComponent: JComponent? = component

    while (nextComponent != null && ClientProperty.get(nextComponent, IdeBackgroundUtil.NO_BACKGROUND_PREDICATE) != null) {
      ClientProperty.removeRecursive(nextComponent, IdeBackgroundUtil.NO_BACKGROUND_PREDICATE)
      nextComponent = nextComponent.parent as JComponent?
    }
  }

  override fun configureToolWindowPane(toolWindowPaneParent: JComponent, buttonManager: ToolWindowButtonManager) {
    if (buttonManager is ToolWindowPaneNewButtonManager) {
      buttonManager.addVisibleToolbarsListener { leftVisible, rightVisible ->
        updateToolWindowPaneBorders(toolWindowPaneParent, buttonManager, leftVisible, rightVisible)
      }

      val resizeListener = object : ComponentAdapter() {
        override fun componentResized(e: ComponentEvent) {
          updateToolWindowPaneBorders(toolWindowPaneParent, buttonManager, buttonManager.left.isVisible, buttonManager.right.isVisible)
        }
      }
      buttonManager.left.addComponentListener(resizeListener)
      buttonManager.right.addComponentListener(resizeListener)

      buttonManager.updateToolStripesVisibility()
    }
  }

  private fun updateToolWindowPaneBorders(
    toolWindowPaneParent: JComponent,
    buttonManager: ToolWindowPaneNewButtonManager,
    leftVisible: Boolean,
    rightVisible: Boolean,
  ) {
    val isIslands = isManyIslandEnabled
    val gap = JBUI.getInt("Islands.emptyGap", 4)

    if (SystemInfo.isMac || WindowTabsManager.enabled) {
      UIUtil.getRootPane(toolWindowPaneParent)?.let { rootPane ->
        val tabContainer = rootPane.getClientProperty("WINDOW_TABS_CONTAINER_KEY")
        if (tabContainer is JComponent) {
          if (isIslands) {
            val frame = rootPane.parent
            if (frame is IdeFrame) {
              val project = frame.project
              if (project != null) {
                tabContainer.putClientProperty("PROJECT_ID", project.locationHash)
              }
            }

            if (DistractionFreeModeController.isDistractionFreeModeEnabled()) {
              tabContainer.border = JBUI.Borders.emptyBottom(2)
            }
            else {
              val left = if (leftVisible) JBUI.unscale(buttonManager.left.width) + 1 else gap
              val right = if (rightVisible) JBUI.unscale(buttonManager.right.width) + 2 else gap + 1

              tabContainer.border = JBUI.Borders.empty(0, left, 2, right)
            }
          }
          else if (tabContainer.border != null) {
            tabContainer.border = null
          }
        }
      }
    }

    if (!isIslands) {
      if (toolWindowPaneParent.border != null) {
        toolWindowPaneParent.border = null
      }
      return
    }

    if (DistractionFreeModeController.isDistractionFreeModeEnabled()) {
      if (toolWindowPaneParent.border != null) {
        toolWindowPaneParent.border = null
      }
    }
    else {
      val left = if (leftVisible) 0 else gap
      val right = if (rightVisible) 0 else gap

      val border = toolWindowPaneParent.border
      if (border == null) {
        toolWindowPaneParent.border = JBUI.Borders.empty(0, left, 0, right)
      }
      else {
        val insets = border.getBorderInsets(toolWindowPaneParent)
        if (insets.left != left || insets.right != right) {
          val top = JBUI.unscale(insets.top)
          val bottom = JBUI.unscale(insets.bottom)
          toolWindowPaneParent.border = JBUI.Borders.empty(top, left, bottom, right)
        }
      }
    }
  }

  private val frameActiveListener = object : WindowAdapter() {
    override fun windowActivated(e: WindowEvent) {
      e.window?.repaint()
    }

    override fun windowDeactivated(e: WindowEvent) {
      e.window?.repaint()
    }
  }

  override fun configureMainFrame(frame: IdeFrameImpl) {
    if (isManyIslandEnabled) {
      configureMainFrame(frame, true)

      UIUtil.forEachComponentInHierarchy(frame.component) {
        configureMainFrameChildren(it, true)
      }
    }
  }

  override fun configureMainToolbar(toolbar: MainToolbar) {
    if (isManyIslandEnabled) {
      configureMainFrameChildren(toolbar, true)
    }
  }

  override fun registerWindowBackgroundComponent(component: JComponent) {
    component.putUserData(WINDOW_BACKGROUND_COMPONENT_KEY, WindowBackgroundComponentData(component.isOpaque, component.background))

    if (isManyIslandEnabled) {
      configureMainFrameChildren(component, true)
    }
  }

  private fun configureMainFrame(frame: IdeFrameImpl, install: Boolean) {
    if (install) {
      frame.addWindowListener(frameActiveListener)
    }
    else {
      frame.removeWindowListener(frameActiveListener)
    }
  }

  private fun configureMainFrameChildren(component: Component, install: Boolean) {
    if (component is JComponent) {
      val data = component.getUserData(WINDOW_BACKGROUND_COMPONENT_KEY)
      if (data != null) {
        if (install) {
          component.isOpaque = true
          component.background = getMainBackgroundColor()
        }
        else {
          component.isOpaque = data.origOpaque
          component.background = data.origBackground
        }
      }
    }
  }

  override fun createCustomDivider(isVertical: Boolean, splitter: Splittable): Divider {
    return ManyIslandDivider(isVertical, splitter).also {
      it.configure(isManyIslandEnabled)
    }
  }

  override fun configureRendererComponent(component: JComponent) {
    configureBackgroundPainting(component, recursive = true)
  }

  override fun installEditorBackground(component: JComponent) {
    configureBackgroundPainting(component, recursive = true)
  }

  override fun configureLfeSearchReplaceComponent(component: EditorHeaderComponent): JComponent {
    val originalBorder = component.getClientProperty("originalBorder")
    if (originalBorder == null || originalBorder !is Border) {
      component.putClientProperty("originalBorder", component.border)
    }
    return configureSearchReplaceComponent(component, null)
  }

  override fun configureTerminalSearchReplaceComponent(component: EditorHeaderComponent): JComponent {
    component.putClientProperty("originalBorder", component.border)
    val header = configureSearchReplaceComponent(component, 6)
    InternalDecoratorImpl.preventRecursiveBackgroundUpdateOnToolwindow(header)
    return header
  }

  override fun configureSearchReplaceComponent(component: EditorHeaderComponent): JComponent {
    component.putClientProperty("originalBorder", component.border)
    return configureSearchReplaceComponent(component, null)
  }

  private fun configureSearchReplaceComponent(component: EditorHeaderComponent, extraTopBorder: Any?): JComponent {
    val wrapper = SearchReplaceWrapper(component)
    SearchReplaceComponentTracker(wrapper)
    wrapper.putClientProperty("SearchComponent", component)
    if (extraTopBorder != null) {
      wrapper.putClientProperty("extraTopBorder", extraTopBorder)
    }
    wrapper.background = JBUI.CurrentTheme.EditorTabs.background()
    wrapper.isOpaque = true

    if (isManyIslandEnabled) {
      configureSearchReplaceComponent(component, true)
    }

    return wrapper
  }

  private inner class SearchReplaceWrapper(private val component: EditorHeaderComponent) : Wrapper(component), UiDataProvider {
    val fillColor = JBColor.namedColor("Editor.SearchField.background")
    val borderColor = JBColor.namedColor("Editor.SearchField.borderColor")

    override fun paintComponent(g: Graphics) {
      super.paintComponent(g)

      if (isManyIslandEnabled) {
        val rect = Rectangle(size)
        JBInsets.removeFrom(rect, JBInsets(searchReplaceEmptyTopSpace + getTopBorderTakingIntoHeader(this), 6, 0, 6))

        g as Graphics2D

        g.color = fillColor

        RectanglePainter2D.FILL.paint(g, rect.x.toDouble(), rect.y.toDouble(), rect.width.toDouble(), rect.height.toDouble(),
                                      12.0, LinePainter2D.StrokeType.CENTERED, 1.0, RenderingHints.VALUE_ANTIALIAS_ON)

        g.color = borderColor

        RectanglePainter2D.DRAW.paint(g, rect.x.toDouble(), rect.y.toDouble(), rect.width.toDouble(), rect.height.toDouble(),
                                      12.0, LinePainter2D.StrokeType.CENTERED, 1.0, RenderingHints.VALUE_ANTIALIAS_ON)
      }
    }

    override fun uiDataSnapshot(sink: DataSink) {
      (component as UiDataProvider).uiDataSnapshot(sink)
    }
  }

  private fun configureSearchReplaceComponent(component: EditorHeaderComponent, enabled: Boolean) {
    val originalBorder = component.getClientProperty("originalBorder")
    val parent = component.parent

    if (originalBorder !is Border || parent !is JComponent) {
      return
    }

    if (enabled) {
      component.border = null

      @Suppress("UseDPIAwareInsets")
      val supplier = Supplier {
        Insets(5 + searchReplaceEmptyTopSpace + getTopBorderTakingIntoHeader(parent), 9, 5, 9)
      }
      @Suppress("UNCHECKED_CAST")
      parent.border = JBUI.Borders.empty(JBInsets.create(supplier, supplier.get()))
    }
    else {
      component.border = originalBorder
      parent.border = null
    }

    (component as SearchReplaceFacade).configureUI(enabled)
  }

  private fun getTopBorderTakingIntoHeader(component: JComponent): Int {
    val extraBorder = component.getClientProperty("extraTopBorder")
    if (extraBorder is Int) {
      return extraBorder
    }

    val editorCompositePanel = UIUtil.getParentOfType(EditorCompositePanel::class.java, component)
    val header = UIUtil.findComponentOfType(editorCompositePanel, EditorTopPanel::class.java)
    if (header != null && header.componentCount > 0) {
      return 6
    }
    return 0
  }

  override fun configureEditorTopComponent(component: JComponent, top: Boolean): JComponent? {
    if (component is EditorNotificationPanel && component.getClientProperty(FileEditorManager.SEPARATOR_DISABLED) != true) {
      val wrapper = EditorNotificationPanelWrapper(component, top)
      wrapper.configure(isManyIslandEnabled)
      return wrapper
    }
    return null
  }

  override fun configureEditorTopContainer(container: JComponent) {
    if (isManyIslandEnabled) {
      UIUtil.getParentOfType(JBEditorTabs::class.java, container)?.repaint()
    }
  }

  @Suppress("UseDPIAwareInsets")
  private inner class EditorNotificationPanelWrapper(private val component: JComponent, private val top: Boolean) : Wrapper(component) {
    var borderColor: Color? = null

    fun configure(enabled: Boolean) {
      component.putClientProperty(FileEditorManager.SEPARATOR_DISABLED, true)

      val border = ClientProperty.get(component, FileEditorManager.SEPARATOR_BORDER)
      val borderColor = ClientProperty.get(component, FileEditorManager.SEPARATOR_COLOR)

      if (enabled) {
        if (border is SideBorder) {
          this.borderColor = border.lineColor
        }
        else {
          this.borderColor = borderColor
        }

        this.border = object : AbstractBorder() {
          override fun getBorderInsets(c: Component): Insets {
            val parent = c.parent
            if (parent != null) {
              val index = parent.components.indexOf(c)
              val top = if (index == 0) {
                if (UISettings.getInstance().editorTabPlacement == SwingConstants.TOP) 1 else 7
              }
              else {
                4
              }
              val bottom = if (index == parent.componentCount - 1) 1 else 4
              val leftRight = if (UISettings.getInstance().compactMode) 11 else 13
              return JBInsets(top, leftRight, bottom, leftRight)
            }
            return super.getBorderInsets(c)
          }
        }
      }
      else {
        this.border = border ?: createTopBottomSideBorder(top, borderColor)
      }
    }

    override fun paintComponent(g: Graphics?) {
      super.paintComponent(g)

      if (isManyIslandEnabled) {
        g as Graphics2D
        g.color = component.background

        val rect = Rectangle(size)
        val w = JBUIScale.scale(IslandsTabPainter.getHOffsetUnscaled(UISettings.getInstance().compactMode, JBTabsPosition.top).toFloat()).toDouble() + IslandsTabPainter.firstTabOffset
        val h = JBUI.scale(1).toDouble()

        val x = rect.x + w
        val y = rect.y + insets.top - h
        val width = rect.width - 2 * w
        val height = rect.height - (insets.top - h) - (insets.bottom - h)
        val arc = JBUI.CurrentTheme.Banner.arc().float.toDouble()

        RectanglePainter2D.FILL.paint(g, x, y, width, height, arc, LinePainter2D.StrokeType.CENTERED, 1.0, RenderingHints.VALUE_ANTIALIAS_ON)

        g.color = borderColor

        RectanglePainter2D.DRAW.paint(g, x, y, width, height, arc, LinePainter2D.StrokeType.CENTERED, 1.0, RenderingHints.VALUE_ANTIALIAS_ON)
      }
    }
  }

  override fun updateEditorHeader(editorHeaderPanel: JComponent) {
    UIUtil.getParentOfType(EditorCompositePanel::class.java, editorHeaderPanel)?.let { editorCompositePanel ->
      UIUtil.findComponentOfType(editorCompositePanel, EditorNotificationPanelWrapper::class.java)?.parent?.let {
        it.doLayout()
        it.revalidate()
        it.repaint()
      }
    }
  }

  override fun shouldPaintEditorTabsBottomBorder(editorCompositePanel: JComponent): Boolean {
    if (isManyIslandEnabled && !isBreadcrumbsAbove) {
      return EditorSearchComponentState.get(editorCompositePanel)?.hasSearchComponents != true
    }
    return true
  }

  override fun configureEditorsSplitters(component: EditorsSplitters) {
    if (isManyIslandEnabled) {
      createEditorBorderPainter(component)
    }
  }

  override fun configureFrameEditorArea(root: XNextIslandHolder) {
    if (isManyIslandEnabled) {
      createFrameEditorAreaPainter(root)
    }
  }

  override fun configureFrameEditorAreaCard(editors: JComponent) {
    if (!isManyIslandEnabled) return
    // The card mark is set now, so the splitters of the card lose the island they got at creation, see createEditorBorderPainter.
    for (splitters in UIUtil.findComponentsOfType(editors, EditorsSplitters::class.java)) {
      createEditorBorderPainter(splitters)
    }
  }

  // The root of a frame editor area paints the island for its header and its cards, see FrameEditorArea.
  private fun createFrameEditorAreaPainter(root: XNextIslandHolder) {
    root.border = JBEmptyBorder(JBUI.insets("Island.Editor.insets", JBUI.insets(2)))
    root.background = getMainBackgroundColor()

    // The children, not the root: the enable walk clears the predicate above an EditorsSplitters, see clearParentNoBackground.
    for (child in root.components) {
      if (child is JComponent) {
        configureBackgroundPainting(child, recursive = true)
      }
    }

    root.borderPainter = object : AbstractBorderPainter() {
      override fun paintAfterChildren(component: JComponent, g: Graphics) {
        paintIslandBorder(component, IdeBackgroundUtil.withEditorBackground(g, component), true)
      }
    }
  }

  private fun createToolWindowBorderPainter(toolwindow: ToolWindow, component: XNextIslandHolder) {
    component.border = JBEmptyBorder(JBUI.insets("Island.ToolWindow.insets", JBUI.insets(3)))

    component.borderPainter = object : AbstractBorderPainter() {
      override fun paintAfterChildren(component: JComponent, g: Graphics) {
        if (toolwindow.type.isInternal) {
          paintIslandBorder(component, g, false)
        }
      }
    }
  }

  private fun createEditorBorderPainter(component: EditorsSplitters) {
    // The editors of a card sit inside the island of their frame editor area, see createFrameEditorAreaPainter.
    val inCard = ClientProperty.isTrue(component, FrameEditorArea.CARD_EDITORS_KEY)
    component.border = if (inCard) null else JBEmptyBorder(JBUI.insets("Island.Editor.insets", JBUI.insets(2)))

    configureBackgroundPainting(component, recursive = true)

    component.borderPainter = object : AbstractBorderPainter() {
      override fun paintBeforeChildren(component: JComponent, g: Graphics) {
        val project = ProjectUtil.getProjectForComponent(component)
        val fileEditorManager = project?.getServiceIfCreated(FileEditorManager::class.java)

        // Paint the "empty frame" background behind the editor children so that an
        // interactive empty-state component (e.g. the inline Agent prompt) stays visible.
        if (fileEditorManager?.openFiles?.isEmpty() == true) {
          val frameBG = IdeBackgroundUtil.withFrameBackground(g, component)
          paintBeforeEditorEmptyText(component, frameBG, editorTabPainterAdapter)
        }
      }

      override fun paintAfterChildren(component: JComponent, g: Graphics) {
        if (inCard) return
        val editorBG = IdeBackgroundUtil.withEditorBackground(g, component)

        paintIslandBorder(component, editorBG, true)
      }
    }
  }

  private fun paintBeforeEditorEmptyText(component: JComponent, graphics: Graphics, editorTabPainter: TabPainterAdapter) {
    graphics.color = editorTabPainter.tabPainter.getBackgroundColor()
    graphics.fillRect(0, 0, component.width, component.height)
  }

  private fun paintIslandBorder(component: JComponent, g: Graphics, editor: Boolean) {
    val isGradient = isIslandsGradientEnabled

    val gg: Graphics2D

    if (isGradient) {
      forcedBackground = true
      gg = if (editor) IdeBackgroundUtil.withEditorBackground(g, component) else IdeBackgroundUtil.withFrameBackground(g, component)
    }
    else {
      gg = g as Graphics2D
    }

    try {
      paintIslandAreaRaw(component, gg)
    }
    finally {
      if (isGradient) {
        forcedBackground = false
      }
    }
  }

  private fun isIslandBorderLineNeeded(component: JComponent): Boolean {
    if (isIslandsGradientEnabled) return true
    val project = ProjectUtil.getProjectForComponent(component)
    return !IdeBackgroundUtil.isEditorBackgroundImageSet(project) // the border looks ugly with a background image
  }

  private val sharedPath = Path2D.Float()
  private val cachedShape = CachedBoundsShape(sharedPath)

  private fun paintIslandAreaRaw(component: JComponent, g: Graphics2D) {
    val ctx = ScaleContext.create(g)

    val width = PaintUtil.alignIntToInt(component.width, ctx, PaintUtil.RoundingMode.CEIL, null)
    val height = PaintUtil.alignIntToInt(component.height, ctx, PaintUtil.RoundingMode.CEIL, null)
    val arcValue = JBUI.getInt("Island.arc", 20)

    if (arcValue == 0) {
      if (isIslandBorderLineNeeded(component)) {
        g.color = JBColor.namedColor("Island.borderColor", getMainBackgroundColor())
        g.drawRect(0, 0, width, height)
      }
      return
    }

    val offset = PaintUtil.alignIntToInt(JBUI.scale(JBUI.getInt("Island.borderWidth", 6) / 2), ctx, PaintUtil.RoundingMode.CEIL, null)
    val offset2 = offset * 2
    val offsetF = offset.toFloat()

    val widthF = width.toFloat()
    val heightF = height.toFloat()

    val arc = PaintUtil.alignIntToInt(arcValue, ctx, PaintUtil.RoundingMode.CEIL, null)
    val arcSizeF = JBUIScale.scale(arc / 2f)

    g.color = getMainBackgroundColor()

    g.fillRect(0, 0, width, offset)
    g.fillRect(0, height - offset, width, offset)
    g.fillRect(0, offset, offset, height - offset2)
    g.fillRect(width - offset, offset, offset, height - offset2)

    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
    g.setRenderingHint(RenderingHints.KEY_ALPHA_INTERPOLATION, RenderingHints.VALUE_ALPHA_INTERPOLATION_QUALITY)

    sharedPath.reset()
    sharedPath.moveTo(offsetF, offsetF)
    sharedPath.lineTo(arcSizeF + offsetF, offsetF)
    sharedPath.quadTo(offsetF, offsetF, offsetF, arcSizeF + offsetF)
    sharedPath.closePath()
    cachedShape.updateBounds(offsetF, offsetF, arcSizeF, arcSizeF)
    g.fill(cachedShape)

    sharedPath.reset()
    sharedPath.moveTo(widthF - arcSizeF - offsetF, offsetF)
    sharedPath.quadTo(widthF - offsetF, offsetF, widthF - offsetF, arcSizeF + offsetF)
    sharedPath.lineTo(widthF - offsetF, offsetF)
    sharedPath.closePath()
    cachedShape.updateBounds(widthF - arcSizeF - offsetF, offsetF, arcSizeF, arcSizeF)
    g.fill(cachedShape)

    sharedPath.reset()
    sharedPath.moveTo(offsetF, heightF - arcSizeF - offsetF)
    sharedPath.quadTo(offsetF, heightF - offsetF, arcSizeF + offsetF, heightF - offsetF)
    sharedPath.lineTo(offsetF, heightF - offsetF)
    sharedPath.closePath()
    cachedShape.updateBounds(offsetF, heightF - arcSizeF - offsetF, arcSizeF, arcSizeF)
    g.fill(cachedShape)

    sharedPath.reset()
    sharedPath.moveTo(widthF - arcSizeF - offsetF, heightF - offsetF)
    sharedPath.quadTo(widthF - offsetF, heightF - offsetF, widthF - offsetF, heightF - arcSizeF - offsetF)
    sharedPath.lineTo(widthF - offsetF, heightF - offsetF)
    sharedPath.closePath()
    cachedShape.updateBounds(widthF - arcSizeF - offsetF, heightF - offsetF, arcSizeF, arcSizeF)
    g.fill(cachedShape)

    if (isIslandBorderLineNeeded(component)) {
      val arcSize = JBUI.scale(arc)
      val halfArcSize =
        PaintUtil.alignIntToInt(JBUI.scale(JBUI.getInt("Island.borderArcLength", 14)), ctx, PaintUtil.RoundingMode.CEIL, null)

      g.color = JBColor.namedColor("Island.borderColor", getMainBackgroundColor())

      g.drawLine(halfArcSize, offset, width - halfArcSize, offset)
      g.drawLine(halfArcSize, height - offset, width - halfArcSize, height - offset)
      g.drawLine(offset, halfArcSize, offset, height - halfArcSize)
      g.drawLine(width - offset, halfArcSize, width - offset, height - halfArcSize)

      g.drawArc(offset, offset, arcSize, arcSize, 90, 90) // top left

      g.drawArc(width - arcSize - offset, offset, arcSize, arcSize, 0, 90) // top right

      g.drawArc(width - arcSize - offset, height - arcSize - offset, arcSize, arcSize, 270, 90) // bottom right

      g.drawArc(offset, height - arcSize - offset, arcSize, arcSize, 180, 90) // bottom left
    }
  }

  override val editorTabPainterAdapter: TabPainterAdapter = IslandsTabPainterAdapter(false, false, isManyIslandEnabled)

  override val toolWindowTabPainter: JBTabPainter = object : IslandsTabPainter(false, false) {
    private val defaultPainter = JBTabPainter.TOOL_WINDOW

    override fun paintTab(
      position: JBTabsPosition,
      g: Graphics2D,
      rect: Rectangle,
      borderThickness: Int,
      tabColor: Color?,
      active: Boolean,
      hovered: Boolean,
    ) {
      if (isManyIslandEnabled) {
        super.paintTab(position, g, rect, borderThickness, tabColor, active, hovered)
      }
      else {
        defaultPainter.paintTab(position, g, rect, borderThickness, tabColor, active, hovered)
      }
    }

    override fun paintSelectedTab(
      position: JBTabsPosition,
      g: Graphics2D,
      rect: Rectangle,
      borderThickness: Int,
      tabColor: Color?,
      active: Boolean,
      hovered: Boolean,
    ) {
      if (isManyIslandEnabled) {
        super.paintSelectedTab(position, g, rect, borderThickness, tabColor, active, hovered)
      }
      else {
        defaultPainter.paintSelectedTab(position, g, rect, borderThickness, tabColor, active, hovered)
      }
    }

    override fun paintTab(
      g: Graphics2D,
      position: JBTabsPosition,
      rect: Rectangle,
      tabColor: Color?,
      active: Boolean,
      hovered: Boolean,
      selected: Boolean,
    ) {
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      super.paintTab(g, position, rect, tabColor, active, hovered, selected)
    }
  }

  override val commonTabPainterAdapter: TabPainterAdapter = IslandsTabPainterAdapter(true, false, isManyIslandEnabled)

  override val debuggerTabPainterAdapter: TabPainterAdapter = IslandsTabPainterAdapter(true, true, isManyIslandEnabled)

  override fun paintTab(g: Graphics, position: JBTabsPosition, rect: Rectangle, hovered: Boolean, selected: Boolean): Boolean {
    if (isManyIslandEnabled) {
      toolWindowTabPainter.cast<IslandsTabPainter>()
        .paintTab(g as Graphics2D, position, rect, null, true, hovered, selected)
      return true
    }
    return true
  }

  override fun paintTabBorder(g: Graphics, tabPlacement: Int, tabIndex: Int, x: Int, y: Int, w: Int, h: Int, isSelected: Boolean): Boolean {
    return isManyIslandEnabled
  }

  override fun getTabLayoutStart(layout: ContentLayout): Int {
    if (isManyIslandEnabled && !layout.isIdVisible) {
      return JBUI.scale(4)
    }
    return 0
  }

  override fun getSingleRowTabInsets(tabsPosition: JBTabsPosition): Insets? {
    val compactMode = UISettings.getInstance().compactMode

    return if (isManyIslandEnabled && tabsPosition.isSide && compactMode) JBUI.insetsTop(3) else null
  }

  override fun getEditorTabComposedBgColor(
    component: JComponent,
    tabPainter: JBTabPainter,
    tabColor: Color?,
    active: Boolean,
    hovered: Boolean,
    selected: Boolean,
  ): Color? {
    return (tabPainter as? IslandsTabPainter)?.getEditorTabComposedBgColor(component, tabColor, active, hovered, selected)
  }

  private fun getMainBackgroundColor(): Color {
    return JBColor.namedColor("MainWindow.background", JBColor.PanelBackground)
  }

  override fun getCustomMainBackgroundColor(): Color? {
    if (isManyIslandEnabled) {
      return getMainBackgroundColor()
    }
    return null
  }

  override fun attachIdeFrameBackgroundPainter(frame: IdeFrame, glassPane: IdeGlassPane) {
    if (glassPane is IdeGlassPaneImpl) {
      glassPane.addFallbackBackgroundPainter(IslandsGradientPainter(frame, getMainBackgroundColor()) {
        isManyIslandEnabled && isIslandsGradientEnabled
      })
    }
  }

  override fun transformGraphics(component: JComponent, graphics: Graphics): Graphics {
    if (isManyIslandEnabled && isIslandsGradientEnabled) {
      return JBSwingUtilities.runGlobalCGTransform(component, graphics)
    }
    return graphics
  }

  override fun transformButtonGraphics(graphics: Graphics): Graphics {
    return preserveGraphics(graphics)
  }

  override fun preserveGraphics(graphics: Graphics): Graphics {
    if (isManyIslandEnabled && isIslandsGradientEnabled) {
      return IdeBackgroundUtil.getOriginalGraphics(graphics)
    }
    return graphics
  }

  override fun inactiveFrameGraphics(graphics: Graphics, component: Component): Graphics {
    return if (isManyIslandEnabled)
      IslandsInactiveFrameGraphics2D(graphics as Graphics2D, component)
    else super.inactiveFrameGraphics(graphics, component)
  }

  override fun backgroundImageGraphics(component: JComponent, graphics: Graphics): Graphics {
    if (isManyIslandEnabled && isIslandsGradientEnabled) {
      return IdeBackgroundUtil.getOriginalGraphics(graphics) // not supported for island themes with gradients yet
    }
    return JBSwingUtilities.runGlobalCGTransform(component, graphics)
  }

  override val isMacScrollBar: Boolean
    get() {
      return !SystemInfoRt.isMac && isManyIslandEnabled
    }

  private fun updateToolStripesVisibility(toolWindowManager: ToolWindowManager) {
    if (toolWindowManager is ToolWindowManagerImpl) {
      for (pane in toolWindowManager.getToolWindowPanes()) {
        val buttonManager = pane.buttonManager
        if (buttonManager is ToolWindowPaneNewButtonManager) {
          buttonManager.updateToolStripesVisibility()
        }
      }
    }
  }

  override fun getProjectTabContentInsets(): Insets? {
    if (isManyIslandEnabled) {
      return JBUI.insets(0, 4, 0, 15)
    }
    return null
  }

  private val PROJECT_TAB_SELECTED_BACKGROUND =
    JBColor.namedColor("MainWindow.Tab.selectedBackground", JBUI.CurrentTheme.ToolWindow.background())
  private val PROJECT_TAB_HOVER_BACKGROUND =
    JBColor.namedColor("MainWindow.Tab.hoverBackground", JBColor.namedColor("MainToolbar.Dropdown.transparentHoverBackground"))
  private val PROJECT_TAB_SEPARATOR_COLOR = JBColor.namedColor("MainWindow.Tab.separatorColor", 0xD3D5DB, 0x43454A)

  private fun isColorfulToolbar(frame: JFrame): Boolean {
    val glassPane = frame.glassPane
    if (glassPane is IdeGlassPaneEx) {
      return glassPane.isColorfulToolbar
    }
    return true
  }

  override fun createProjectTab(frame: JFrame, tabsComponent: ProjectTabsComponent) {
    if (isManyIslandEnabled) {
      if (frame is IdeFrame) {
        frame.project?.also { project ->
          updateToolStripesVisibility(ToolWindowManager.getInstance(project))
        }
      }
      configureMainFrameChildren(tabsComponent, true)
    }
  }

  override fun paintProjectTab(
    frame: JFrame,
    label: TabLabel,
    g: Graphics,
    tabs: JBTabsImpl,
    selected: Boolean,
    index: Int,
    lastIndex: Int,
  ): Boolean {
    if (!isManyIslandEnabled) {
      return false
    }

    val parent = tabs.parent

    if (parent is JComponent && frame is IdeFrame) {
      val project = frame.project

      if (project != null && (parent.border == null || project.locationHash != parent.getClientProperty("PROJECT_ID"))) {
        updateToolStripesVisibility(ToolWindowManager.getInstance(project))
      }
    }

    val hovered = tabs.isHoveredOrWithPopup(label)
    val isGradient = isIslandsGradientEnabled && !CustomWindowHeaderUtil.isCompactHeader() && isColorfulToolbar(frame)
    val rect = Rectangle(label.width, label.height)

    g.color = getMainBackgroundColor()
    g.fillRect(0, 0, rect.width, rect.height)

    if (selected || hovered) {
      val gg = if (isGradient) IdeBackgroundUtil.getOriginalGraphics(g) else g
      val cornerRadius = JBUI.scale(JBUI.getInt("Island.arc", 10))

      rect.x += JBUI.scale(1)
      rect.width -= rect.x * 2

      (gg as Graphics2D).setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)

      gg.color = if (selected) PROJECT_TAB_SELECTED_BACKGROUND else PROJECT_TAB_HOVER_BACKGROUND
      gg.fillRoundRect(rect.x, rect.y, rect.width, rect.height, cornerRadius, cornerRadius)
    }
    else if (lastIndex > 1 && index < lastIndex) {
      val nextTab = tabs.getTabAt(index + 1)

      if (nextTab != tabs.selectedInfo && !tabs.isHoveredOrWithPopup(tabs.getTabLabel(nextTab))) {
        val gg = if (isGradient) IdeBackgroundUtil.getOriginalGraphics(g) else g
        val border = JBUI.scale(1).toDouble()
        val width = label.width - border
        val offset = JBUI.scale(5).toDouble()

        g.color = PROJECT_TAB_SEPARATOR_COLOR
        LinePainter2D.paint(gg as Graphics2D, width, offset, width, rect.height - offset, LinePainter2D.StrokeType.INSIDE, border)
      }
    }

    return true
  }

  override fun calculateTabWidth(widthWithInsets: Int, insetsWidth: Int): Int {
    val minWidth = JBUI.scale(JBUI.getInt("TabbedPane.tabContentMinWidth", 24))
    val contentWidth = (widthWithInsets - insetsWidth).coerceAtLeast(minWidth)
    return contentWidth + insetsWidth
  }

  override fun onStatusBarVisibilityChanged(centerComponent: JComponent, isStatusBarVisible: Boolean) {
    if (!isManyIslandEnabled || DistractionFreeModeController.isDistractionFreeModeEnabled()) {
      if (centerComponent.border != null) {
        centerComponent.border = null
      }
    }
    else {
      val insets = centerComponent.border?.getBorderInsets(centerComponent) ?: JBUI.emptyInsets()

      centerComponent.border = JBUI.Borders.empty(
        JBUI.unscale(insets.top),
        JBUI.unscale(insets.left),
        if (isStatusBarVisible) {
          0
        }
        else {
          JBUI.getInt("Islands.emptyGap", 4)
        },
        JBUI.unscale(insets.right)
      )
    }
    centerComponent.revalidate()
    centerComponent.repaint()
  }

  override fun getTabHOffsetUnscaled(compactMode: Boolean, position: JBTabsPosition): Int {
    return IslandsTabPainter.getHOffsetUnscaled(compactMode, position)
  }
}

private class ManyIslandDivider(isVertical: Boolean, splitter: Splittable) : OnePixelDivider(isVertical, splitter) {
  private var doPaint = true

  fun configure(manyIsland: Boolean) {
    doPaint = !manyIsland

    if (manyIsland) {
      putClientProperty("DividerWidth", 0)
    }
    else {
      putClientProperty("DividerWidth", null)
    }
  }

  override fun paint(g: Graphics) {
    if (doPaint) {
      super.paint(g)
    }
  }
}

private class CachedBoundsShape(private val delegate: Shape) : Shape {
  private val cachedBounds2D = Rectangle2D.Float()
  private val cachedBounds = Rectangle()

  fun updateBounds(x: Float, y: Float, w: Float, h: Float) {
    cachedBounds2D.setRect(x, y, w, h)
    cachedBounds.setRect(x.toDouble(), y.toDouble(), w.toDouble(), h.toDouble())
  }

  override fun getBounds(): Rectangle = cachedBounds

  override fun getBounds2D(): Rectangle2D = cachedBounds2D

  override fun contains(x: Double, y: Double): Boolean = delegate.contains(x, y)

  override fun contains(p: java.awt.geom.Point2D): Boolean = delegate.contains(p)

  override fun intersects(x: Double, y: Double, w: Double, h: Double): Boolean = delegate.intersects(x, y, w, h)

  override fun intersects(r: Rectangle2D): Boolean = delegate.intersects(r)

  override fun contains(x: Double, y: Double, w: Double, h: Double): Boolean = delegate.contains(x, y, w, h)

  override fun contains(r: Rectangle2D): Boolean = delegate.contains(r)

  override fun getPathIterator(at: AffineTransform?): PathIterator = delegate.getPathIterator(at)

  override fun getPathIterator(at: AffineTransform?, flatness: Double): PathIterator = delegate.getPathIterator(at, flatness)
}
