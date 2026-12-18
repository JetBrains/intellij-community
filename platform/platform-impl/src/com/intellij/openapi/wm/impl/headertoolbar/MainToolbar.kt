// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplacePutWithAssignment")

package com.intellij.openapi.wm.impl.headertoolbar

import com.intellij.accessibility.AccessibilityUtils
import com.intellij.diagnostic.StartUpMeasurer
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.ide.ProjectWindowCustomizerService
import com.intellij.ide.ui.LafManagerListener
import com.intellij.ide.ui.MainMenuDisplayMode
import com.intellij.ide.ui.UISettings
import com.intellij.ide.ui.customization.ActionGroupCustomizationExtension
import com.intellij.ide.ui.customization.ActionUrl
import com.intellij.ide.ui.customization.CustomActionsListener
import com.intellij.ide.ui.customization.CustomActionsSchema
import com.intellij.ide.ui.customization.CustomizationUtil
import com.intellij.ide.ui.laf.darcula.ui.MainToolbarComboBoxButtonUI
import com.intellij.idea.AppMode
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionGroupWrapper
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionToolbar
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.AnActionWrapper
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.ex.ComboBoxAction
import com.intellij.openapi.actionSystem.ex.ComboBoxAction.ComboBoxButton
import com.intellij.openapi.actionSystem.ex.CustomComponentAction
import com.intellij.openapi.actionSystem.impl.ActionButton
import com.intellij.openapi.actionSystem.impl.ActionToolbarImpl
import com.intellij.openapi.actionSystem.impl.ActionToolbarPresentationFactory
import com.intellij.openapi.actionSystem.impl.PresentationFactory
import com.intellij.openapi.actionSystem.toolbarLayout.CompressingLayoutStrategy
import com.intellij.openapi.actionSystem.toolbarLayout.ToolbarLayoutStrategy
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.impl.InternalUICustomization
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.keymap.impl.ui.ActionsTreeUtil
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.util.SystemInfoRt
import com.intellij.openapi.wm.ex.ProjectFrameTypeService
import com.intellij.openapi.wm.impl.IdeBackgroundUtil
import com.intellij.openapi.wm.impl.ProjectFrameHelper
import com.intellij.openapi.wm.impl.ToolbarComboButton
import com.intellij.openapi.wm.impl.customFrameDecorations.header.CustomWindowHeaderUtil
import com.intellij.openapi.wm.impl.customFrameDecorations.header.CustomWindowHeaderUtil.hideNativeLinuxTitle
import com.intellij.openapi.wm.impl.customFrameDecorations.header.CustomWindowHeaderUtil.isMenuButtonInToolbar
import com.intellij.openapi.wm.impl.customFrameDecorations.header.toolbar.ExpandableMenu
import com.intellij.openapi.wm.impl.customFrameDecorations.header.toolbar.HeaderToolbarButtonLook
import com.intellij.openapi.wm.impl.getProjectFrameTypeId
import com.intellij.platform.diagnostic.telemetry.impl.rootTask
import com.intellij.platform.diagnostic.telemetry.impl.span
import com.intellij.ui.ClientProperty
import com.intellij.ui.ColorUtil
import com.intellij.ui.ExperimentalUI
import com.intellij.ui.JBColor
import com.intellij.ui.PopupHandler
import com.intellij.ui.ScreenUtil
import com.intellij.ui.UIBundle
import com.intellij.ui.WindowMoveListener
import com.intellij.ui.components.panels.HorizontalLayout
import com.intellij.ui.mac.touchbar.TouchbarSupport
import com.intellij.util.StartupUiGate
import com.intellij.util.asDisposable
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.containers.ContainerUtil
import com.intellij.util.ui.JBInsets
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.JBUI.CurrentTheme.Toolbar.mainToolbarButtonInsets
import com.intellij.util.ui.showingScope
import com.jetbrains.WindowDecorations
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus.Internal
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.event.MouseEvent
import java.lang.ref.WeakReference
import java.util.EnumMap
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.accessibility.AccessibleContext
import javax.accessibility.AccessibleRole
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JFrame
import javax.swing.JPanel
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.min

private const val MAIN_TOOLBAR_ID = IdeActions.GROUP_MAIN_TOOLBAR_NEW_UI
private const val DYNAMIC_SLOTS_WIDTH_KEY = "MainToolbar.dynamicSlotsWidth"

/**
 * Describes a dynamic component slot mounted in a [HorizontalLayout.Group] of [MainToolbar].
 *
 * [MainToolbar] keeps an existing slot component and lifetime while [key] stays in the slot list.
 * [excludedActionIds] lists top-level built-in action IDs to hide while the slot component is mounted.
 * [content] runs on `Dispatchers.UI` with a child [CoroutineScope] and a [Disposable] for the slot.
 * [MainToolbar] cancels the scope and disposes the [Disposable] on `Dispatchers.UI` when the slot leaves or the toolbar closes.
 */
@Internal
class MainToolbarSlot(
  val key: Any,
  val group: HorizontalLayout.Group,
  val excludedActionIds: Set<String> = emptySet(),
  val content: (CoroutineScope, Disposable) -> JComponent?,
)

private sealed interface MainToolbarFlavor {
  fun addWidget() {
  }
}

private class MenuButtonInToolbarMainToolbarFlavor(
  coroutineScope: CoroutineScope,
  private val headerContent: JComponent,
  frame: JFrame, toolbar: MainToolbar,
) : MainToolbarFlavor {
  private val mainMenuWithButton = MainMenuWithButton(coroutineScope, frame)
  private val mainMenuButton = mainMenuWithButton.mainMenuButton

  init {
    val expandableMenu = ExpandableMenu(headerContent = headerContent, coroutineScope = coroutineScope, frame)
    mainMenuButton.expandableMenu = expandableMenu
    mainMenuButton.rootPane = frame.rootPane
    toolbar.addWidthCalculationListener(object : ToolbarWidthCalculationListener {
      override fun onToolbarCompressed(event: ToolbarWidthCalculationEvent) {
        mainMenuWithButton.recalculateWidth(toolbar)
      }
    })
  }

  override fun addWidget() {
    addWidget(widget = mainMenuWithButton, parent = headerContent, position = HorizontalLayout.Group.LEFT)
  }

}

private data object DefaultMainToolbarFlavor : MainToolbarFlavor

private const val layoutGap = 10

@Internal
class MainToolbar internal constructor(
  private val coroutineScope: CoroutineScope,
  private val frame: JFrame?,
  isOpaque: Boolean = false,
  background: Color? = null,
  private val isFullScreen: () -> Boolean,
  private val slots: StateFlow<List<MainToolbarSlot>> = MutableStateFlow(emptyList()),
) : JPanel(HorizontalLayout(layoutGap)) {
  constructor(
    coroutineScope: CoroutineScope,
    frame: JFrame,
    isOpaque: Boolean = false,
    background: Color? = null,
    isFullScreen: () -> Boolean,
  ) : this(
    coroutineScope = coroutineScope,
    frame = frame,
    isOpaque = isOpaque,
    background = background,
    isFullScreen = isFullScreen,
    slots = MutableStateFlow(emptyList()),
  )

  private val flavor: MainToolbarFlavor
  private val widthCalculationListeners = mutableSetOf<ToolbarWidthCalculationListener>()
  private val cachedWidths by lazy { ConcurrentHashMap<String, Int>() }
  private val focusSupport = MainToolbarFocusSupport(toolbar = this, parentDisposable = coroutineScope.asDisposable())
  private val builtInComponents = EnumMap<HorizontalLayout.Group, MutableList<JComponent>>(HorizontalLayout.Group::class.java)
  private var mountedSlots = LinkedHashMap<Any, MountedSlot>()
  private var slotsJob: Job? = null
  @Volatile
  private var slotExcludedActionIds: Set<String> = emptySet()

  private class MountedSlot(
    val key: Any,
    var group: HorizontalLayout.Group,
    val scope: CoroutineScope,
    val disposable: Disposable,
    val component: JComponent?,
    alreadyClosed: Boolean = false,
  ) {
    private val closed = AtomicBoolean(alreadyClosed)

    @RequiresEdt
    fun closeOnUi() {
      if (!closed.compareAndSet(false, true)) return
      scope.cancel()
      Disposer.dispose(disposable)
    }
  }

  init {
    this.background = background
    this.isOpaque = isOpaque
    flavor = if (frame != null && isMenuButtonInToolbar(UISettings.shadowInstance)) {
      MenuButtonInToolbarMainToolbarFlavor(headerContent = this, coroutineScope = coroutineScope, frame = frame, toolbar = this)
    }
    else {
      DefaultMainToolbarFlavor
    }
    focusSupport.install()
    showingScope("Main toolbar update") {
      ApplicationManager.getApplication().messageBus.connect(this).subscribe(LafManagerListener.TOPIC, LafManagerListener {
        updateToolbarActions()
      })
    }
    (layout as HorizontalLayout).apply {
      preferredSizeFunction = { component ->
        when (component) {
          is ActionToolbar -> {
            val mainToolbarWidth = this@MainToolbar.width
            val dynamicSlotsWidth = calculateDynamicSlotsWidth()
            val availableWidth = (mainToolbarWidth - 4 * JBUI.scale(layoutGap) - dynamicSlotsWidth).coerceAtLeast(0)
            val availableSize = Dimension(availableWidth, this@MainToolbar.height)
            val sizeMap = CompressingLayoutStrategy.distributeSize(availableSize, components.filterIsInstance<ActionToolbar>())
            val dimension = sizeMap.getValue(component)

            if (widthCalculationListeners.isNotEmpty()) {
              val componentText = (component as ActionToolbar).actionGroup.templatePresentation.text
              val cachedWidth = cachedWidths[componentText]
              if (dimension.width != cachedWidth ||
                  cachedWidths[MAIN_TOOLBAR_ID] != mainToolbarWidth ||
                  cachedWidths[DYNAMIC_SLOTS_WIDTH_KEY] != dynamicSlotsWidth) {
                notifyToolbarWidthCalculation(ToolbarWidthCalculationEvent(this@MainToolbar))
                cachedWidths.put(componentText, dimension.width)
                cachedWidths.put(MAIN_TOOLBAR_ID, mainToolbarWidth)
                cachedWidths.put(DYNAMIC_SLOTS_WIDTH_KEY, dynamicSlotsWidth)
              }
            }
            dimension
          }
          else -> {
            Dimension(component.preferredSize)
          }
        }
      }
    }
  }

  fun calculatePreferredWidth(): Int {
    return components.filterIsInstance<ActionToolbar>().sumOf { it.component.preferredSize.width } +
           calculateDynamicSlotsWidth() +
           4 * JBUI.scale(layoutGap)
  }

  private fun calculateDynamicSlotsWidth(): Int {
    if (mountedSlots.isEmpty()) return 0
    val gap = JBUI.scale(layoutGap)
    var total = 0
    for (group in HorizontalLayout.Group.entries) {
      var visibleSlotCount = 0
      var visibleSlotWidth = 0
      for (mounted in mountedSlots.values) {
        if (mounted.group != group) continue
        val component = mounted.component ?: continue
        if (!component.isVisible) continue
        visibleSlotCount++
        visibleSlotWidth += component.preferredSize.width
      }
      if (visibleSlotCount == 0) continue
      val hasVisibleBuiltIn = builtInComponents[group]?.any { it.isVisible } == true
      val gapCount = if (hasVisibleBuiltIn) visibleSlotCount else visibleSlotCount - 1
      total += visibleSlotWidth + gapCount * gap
    }
    return total
  }

  internal fun focusFirstItem() = focusSupport.focusFirstItem()

  internal fun isFocusInside(focusOwner: Component): Boolean = focusSupport.isFocusInsideToolbar(focusOwner)

  internal fun getFocusableItems(): List<Component> = focusSupport.getFocusableAndEnabledItems()

  internal fun restoreFocusToPreviousComponent() = focusSupport.restoreFocusToPreviousComponent()

  private fun updateToolbarActions() {
    for (component in components) {
      if (component is ActionToolbarImpl) {
        component.updateActionsAsync()
      }
    }
  }

  override fun getComponentGraphics(g: Graphics): Graphics {
    return InternalUICustomization.runGlobalCGTransformWithInactiveFrameSupport(this, g)
  }

  /**
   * Fills the toolbar of a custom frame header.
   * A welcome-experience frame fills it after its content paints, see `FrameLoadingState.mainMenuFillPermit`:
   * the creation and the first update of each widget are EDT events that the tool window initialization would wait for.
   * The first update of such a deferred fill skips the fast track: the actions expand in the background,
   * and only the result of each update is an EDT event, so the post-paint work of the frame keeps the EDT.
   * An armed [StartupUiGate] delays the fill further, until the editors are shown: the widget creation is one EDT block
   * that otherwise sits between the first editor and its paint.
   */
  internal suspend fun initInHeader(customTitleBar: WindowDecorations.CustomTitleBar?) {
    val permit = frame?.let(ProjectFrameHelper::getFrameHelper)?.mainMenuFillPermit
    if (permit == null || permit.isCompleted) {
      init(customTitleBar)
      return
    }

    // the scope of the frame header does not carry the start-up trace
    withContext(if (StartUpMeasurer.isEnabled()) rootTask() else EmptyCoroutineContext) {
      span("main toolbar fill: frame content painted waiting") {
        permit.join()
      }
      if (!StartupUiGate.isReady) {
        span("main toolbar fill: startup UI gate waiting") {
          StartupUiGate.awaitEditorsShown()
        }
      }
      span("main toolbar fill") {
        doInit(customTitleBar = customTitleBar, suppressesFirstUpdateFastTrack = true)
      }
    }
  }

  suspend fun init(customTitleBar: WindowDecorations.CustomTitleBar? = null) {
    doInit(customTitleBar = customTitleBar, suppressesFirstUpdateFastTrack = false)
  }

  private suspend fun doInit(customTitleBar: WindowDecorations.CustomTitleBar?, suppressesFirstUpdateFastTrack: Boolean) {
    val schema = CustomActionsSchema.getInstanceAsync()
    val actionGroups = computeMainActionGroups(
      schema,
      projectFrameTypeId = frame?.rootPane?.getProjectFrameTypeId(),
      dynamicExcludedActionIds = ::slotExcludedActionIds,
    )
    val customizationGroup = schema.getCorrectedActionAsync(MAIN_TOOLBAR_ID)
    val customizationGroupPopupHandler = customizationGroup?.let {
      CustomizationUtil.createToolbarCustomizationHandler(it, MAIN_TOOLBAR_ID, this, ActionPlaces.MAIN_TOOLBAR)
    }

    val uiContext = Dispatchers.UI + ModalityState.any().asContextElement()
    withContext(uiContext) {
      val previous = slotsJob
      slotsJob = null
      previous?.cancelAndJoin()
    }

    val widgets = span("main toolbar widgets creating", Dispatchers.UiWithModelAccess) {
      clearMountedSlotsNow(mountedSlots)
      builtInComponents.clear()
      removeAll()

      flavor.addWidget()
      for (component in components) {
        if (component is JComponent) {
          builtInComponents.getOrPut(HorizontalLayout.Group.LEFT, ::ArrayList).add(component)
        }
      }

      val widgets = actionGroups.map { (actionGroup, position) ->
        createActionBar(group = actionGroup, customizationGroup = customizationGroup) to position
      }
      for ((widget, position) in widgets) {
        if (suppressesFirstUpdateFastTrack) {
          // before the widget is added: a toolbar added to a showing parent runs its first update at once
          ClientProperty.put(widget, ActionToolbarImpl.SUPPRESS_FAST_TRACK, true)
        }
        addWidget(widget = widget.component, parent = this@MainToolbar, position = position)
        builtInComponents.getOrPut(position, ::ArrayList).add(widget.component)
      }
      focusSupport.registerComponent(this@MainToolbar)

      customizationGroupPopupHandler?.let { installClickListener(popupHandler = it, customTitleBar = customTitleBar) }
      widgets
    }

    // a deferred fill leaves the first update to each widget: a toolbar starts it when it is added to a showing parent or first shown,
    // and a second request here would cancel that update and take another data context snapshot on the EDT
    if (!suppressesFirstUpdateFastTrack) {
      for (widget in widgets) {
        // separate EDT action - avoid long-running update
        span("main toolbar widget first update", Dispatchers.UiWithModelAccess) {
          widget.first.updateActions()
        }
      }
    }

    migratePreviousCustomizations(schema)
    migrateVcsActions(schema)

    InternalUICustomization.getInstance()?.configureMainToolbar(this)

    withContext(uiContext) {
      val previous = slotsJob
      slotsJob = null
      previous?.cancelAndJoin()
      if (!coroutineScope.isActive) return@withContext
      val runSlots = LinkedHashMap<Any, MountedSlot>()
      mountedSlots = runSlots
      slotsJob = coroutineScope.launch(uiContext + CoroutineName("MainToolbar slots"), start = CoroutineStart.UNDISPATCHED) {
        try {
          slots.collect { desiredSlots ->
            if (mountedSlots === runSlots) {
              reconcileSlots(runSlots, desiredSlots)
            }
          }
        }
        finally {
          withContext(NonCancellable) {
            withContext(uiContext) {
              clearMountedSlotsAndJoin(runSlots)
            }
          }
        }
      }
    }
  }

  @RequiresEdt
  private fun reconcileSlots(runSlots: LinkedHashMap<Any, MountedSlot>, desiredSlots: List<MainToolbarSlot>) {
    val desired = desiredSlots.distinctBy { it.key }
    val desiredKeys = desired.mapTo(HashSet(desired.size)) { it.key }
    var layoutChanged = false

    val iterator = runSlots.entries.iterator()
    while (iterator.hasNext()) {
      val (_, mounted) = iterator.next()
      if (mounted.key !in desiredKeys) {
        iterator.remove()
        mounted.component?.let { component ->
          if (component.parent === this) {
            remove(component)
            layoutChanged = true
          }
        }
        mounted.closeOnUi()
      }
    }

    for (slot in desired) {
      val existing = runSlots[slot.key]
      if (existing != null) {
        if (existing.group != slot.group) {
          existing.group = slot.group
          layoutChanged = true
        }
        continue
      }

      val slotScope = CoroutineScope(
        SupervisorJob() +
        Dispatchers.UI +
        ModalityState.any().asContextElement() +
        CoroutineName("MainToolbarSlot(${slot.key})")
      )
      val slotDisposable = Disposer.newDisposable("MainToolbarSlot(${slot.key})")
      var closed = false
      fun closeResourcesOnUi() {
        if (closed) return
        closed = true
        slotScope.cancel()
        Disposer.dispose(slotDisposable)
      }
      val component = try {
        slot.content(slotScope, slotDisposable)
      }
      catch (e: Throwable) {
        closeResourcesOnUi()
        rethrowControlFlowException(e)
        logger<MainToolbar>().error("Failed to create main toolbar slot ${slot.key}", e)
        null
      }
      if (component == null) {
        closeResourcesOnUi()
      }
      else {
        ClientProperty.put(component, IdeBackgroundUtil.NO_BACKGROUND, true)
        addWidget(widget = component, parent = this, position = slot.group)
        layoutChanged = true
      }
      runSlots[slot.key] = MountedSlot(slot.key, slot.group, slotScope, slotDisposable, component, alreadyClosed = closed)
    }

    updateSlotExcludedActionIds(collectExcludedActionIds(runSlots, desired))

    if (syncSlotLayout(runSlots, desired, forceLayoutSync = layoutChanged) || layoutChanged) {
      revalidate()
      repaint()
      if (widthCalculationListeners.isNotEmpty()) {
        notifyToolbarWidthCalculation(ToolbarWidthCalculationEvent(this))
      }
    }
  }

  @RequiresEdt
  private fun syncSlotLayout(
    runSlots: LinkedHashMap<Any, MountedSlot>,
    desired: List<MainToolbarSlot>,
    forceLayoutSync: Boolean,
  ): Boolean {
    val horizontalLayout = layout as HorizontalLayout
    val orderedByGroup = EnumMap<HorizontalLayout.Group, List<JComponent>>(HorizontalLayout.Group::class.java)
    val orderedAll = ArrayList<JComponent>(componentCount)

    for (group in HorizontalLayout.Group.entries) {
      val builtIn = builtInComponents[group].orEmpty()
      val slotComponents = desired.mapNotNull { slot ->
        if (slot.group == group) runSlots[slot.key]?.component else null
      }
      val groupComponents = when (group) {
        HorizontalLayout.Group.LEFT, HorizontalLayout.Group.CENTER -> builtIn + slotComponents
        HorizontalLayout.Group.RIGHT -> slotComponents + builtIn
      }
      orderedByGroup[group] = groupComponents
      orderedAll.addAll(groupComponents)
    }

    var changed = false
    for ((index, component) in orderedAll.withIndex()) {
      if (index >= componentCount || getComponent(index) !== component) {
        setComponentZOrder(component, index)
        changed = true
      }
    }

    if (forceLayoutSync || horizontalLayout.components().toList() != orderedAll) {
      for (component in orderedAll) {
        horizontalLayout.removeLayoutComponent(component)
      }
      for (group in HorizontalLayout.Group.entries) {
        for (component in orderedByGroup[group].orEmpty()) {
          horizontalLayout.addLayoutComponent(component, group)
        }
      }
      changed = true
    }
    return changed
  }

  private fun collectExcludedActionIds(
    runSlots: LinkedHashMap<Any, MountedSlot>,
    desired: List<MainToolbarSlot>,
  ): Set<String> {
    var result: MutableSet<String>? = null
    for (slot in desired) {
      if (slot.excludedActionIds.isEmpty() || runSlots[slot.key]?.component == null) continue
      val target = result ?: LinkedHashSet<String>().also { result = it }
      target.addAll(slot.excludedActionIds)
    }
    return result ?: emptySet()
  }

  @RequiresEdt
  private fun updateSlotExcludedActionIds(newExcludedActionIds: Set<String>) {
    if (slotExcludedActionIds == newExcludedActionIds) return
    slotExcludedActionIds = newExcludedActionIds
    updateBuiltInToolbarActions()
  }

  private fun updateBuiltInToolbarActions() {
    for (groupComponents in builtInComponents.values) {
      for (component in groupComponents) {
        if (component is ActionToolbarImpl) {
          component.updateActionsAsync()
        }
      }
    }
  }

  @RequiresEdt
  private fun clearMountedSlotsNow(targetSlots: LinkedHashMap<Any, MountedSlot>): List<MountedSlot> {
    if (targetSlots.isEmpty()) {
      if (mountedSlots === targetSlots) {
        updateSlotExcludedActionIds(emptySet())
      }
      return emptyList()
    }
    val entries = targetSlots.values.toList()
    targetSlots.clear()
    var removedAny = false
    for (mounted in entries) {
      mounted.component?.let { component ->
        if (component.parent === this) {
          remove(component)
          removedAny = true
        }
      }
      mounted.closeOnUi()
    }
    if (mountedSlots === targetSlots) {
      updateSlotExcludedActionIds(emptySet())
    }
    if (removedAny) {
      revalidate()
      repaint()
    }
    return entries
  }

  @RequiresEdt
  private suspend fun clearMountedSlotsAndJoin(targetSlots: LinkedHashMap<Any, MountedSlot>) {
    val entries = clearMountedSlotsNow(targetSlots)
    for (mounted in entries) {
      mounted.scope.coroutineContext.job.join()
    }
  }

  private fun migrateVcsActions(schema: CustomActionsSchema) {
    if (AppMode.isRemoteDevHost()) return
    val allActions = schema.getActions().toMutableList()
    val actionsToRemove = setOf("main.toolbar.git.update", "main.toolbar.git.push")
    val wereRemoved = allActions.removeIf { it.groupPath.contains("Main Toolbar") && it.component in actionsToRemove }
    if (wereRemoved) {
      schema.setActions(allActions)
      schemaChanged()
    }
  }

  /*
   * this is temporary solutions for migration customizations from 2023.1 version
   * todo please remove it when users are not migrate any more from 2023.1
   */
  private fun migratePreviousCustomizations(schema: CustomActionsSchema) {
    val mainToolbarName = schema.getDisplayName(MAIN_TOOLBAR_ID) ?: return
    val mainToolbarPath = listOf("root", mainToolbarName)
    if (!schema.getChildActions(mainToolbarPath).isEmpty()) {
      return
    }

    val backup = CustomActionsSchema(null)
    backup.copyFrom(schema)

    var tmpSchema = migrateToolbar(currentSchema = schema,
                                   newSchema = null,
                                   fromPath = listOf("root", "Main Toolbar Left"),
                                   toPath = mainToolbarPath + "Left")
    tmpSchema = migrateToolbar(currentSchema = schema,
                               newSchema = tmpSchema,
                               fromPath = listOf("root", "Main Toolbar Center"),
                               toPath = mainToolbarPath + "Center")
    tmpSchema = migrateToolbar(currentSchema = schema,
                               newSchema = tmpSchema,
                               fromPath = listOf("root", "Main Toolbar Right"),
                               toPath = mainToolbarPath + "Right")

    if (tmpSchema != null) {
      schema.copyFrom(tmpSchema)
      schemaChanged()
    }
  }

  private fun migrateToolbar(currentSchema: CustomActionsSchema,
                             newSchema: CustomActionsSchema?,
                             fromPath: List<String>,
                             toPath: List<String>): CustomActionsSchema? {
    val childActions = currentSchema.getChildActions(groupPath = fromPath)
    if (childActions.isEmpty()) {
      return newSchema
    }

    var copied = newSchema
    if (copied == null) {
      copied = CustomActionsSchema(null)
      copied.copyFrom(currentSchema)
    }
    doMigrateToolbar(schema = copied, childActions = childActions, toPath = toPath, fromPath = fromPath)
    return copied
  }

  private fun doMigrateToolbar(schema: CustomActionsSchema,
                               childActions: List<ActionUrl>,
                               toPath: List<String>,
                               fromPath: List<String>) {
    val newUrls = childActions.map { ActionUrl(ArrayList(toPath), it.component, it.actionType, it.absolutePosition) }
    val actions = schema.getActions().toMutableList()
    actions.addAll(newUrls)
    actions.removeIf { fromPath == it.groupPath }
    schema.setActions(actions)
  }

  override fun paintComponent(g: Graphics?) {
    super.paintComponent(g)
    if (frame != null && !CustomWindowHeaderUtil.isToolbarInHeader(UISettings.getInstance(), isFullScreen())) {
      ProjectWindowCustomizerService.getInstance().paint(frame, this, g as Graphics2D)
    }
  }

  private fun installClickListener(popupHandler: PopupHandler, customTitleBar: WindowDecorations.CustomTitleBar?) {
    if (hideNativeLinuxTitle(UISettings.shadowInstance) && UISettings.shadowInstance.mainMenuDisplayMode != MainMenuDisplayMode.SEPARATE_TOOLBAR) {
      WindowMoveListener(this).apply {
        setLeftMouseButtonOnly(true)
        installTo(this@MainToolbar)
      }
    }

    if (customTitleBar == null) {
      addMouseListener(popupHandler)
      return
    }

    val listener = object : HeaderClickTransparentListener(customTitleBar) {
      private fun handlePopup(e: MouseEvent) {
        if (e.isPopupTrigger) {
          popupHandler.invokePopup(e.component, e.x, e.y)
          e.consume()
        }
        else {
          hit()
        }
      }

      override fun mouseClicked(e: MouseEvent) = handlePopup(e)
      override fun mousePressed(e: MouseEvent) = handlePopup(e)
      override fun mouseReleased(e: MouseEvent) = handlePopup(e)
    }
    addMouseListener(listener)
    addMouseMotionListener(listener)
  }

  internal fun addWidthCalculationListener(listener: ToolbarWidthCalculationListener) {
    widthCalculationListeners.add(listener)
  }

  internal fun removeWidthCalculationListener(listener: ToolbarWidthCalculationListener) {
    widthCalculationListeners.remove(listener)
  }

  private fun notifyToolbarWidthCalculation(event: ToolbarWidthCalculationEvent) {
    widthCalculationListeners.forEach { it.onToolbarCompressed(event) }
  }

  override fun removeNotify() {
    super.removeNotify()
    if (ScreenUtil.isStandardAddRemoveNotify(this)) {
      coroutineScope.cancel()
    }
  }

  override fun getAccessibleContext(): AccessibleContext {
    if (accessibleContext == null) {
      accessibleContext = AccessibleMainToolbar()
    }
    return accessibleContext
  }

  @Suppress("RedundantInnerClassModifier")
  private inner class AccessibleMainToolbar : AccessibleJPanel() {
    override fun getAccessibleRole(): AccessibleRole = AccessibilityUtils.GROUPED_ELEMENTS

    override fun getAccessibleName(): String {
      if (!ExperimentalUI.isNewUI()) {
        return ""
      }

      val shortcut = KeymapUtil.getFirstKeyboardShortcutText("FocusMainToolbar")
      return if (shortcut.isNotEmpty()) UIBundle.message("main.toolbar.accessible.group.name.with.shortcut", shortcut)
      else UIBundle.message("main.toolbar.accessible.group.name")
    }
  }
}

private fun createActionBar(group: ActionGroup, customizationGroup: ActionGroup?): MyActionToolbarImpl {
  val toolbar = MyActionToolbarImpl(group = group, customizationGroup = customizationGroup)
  toolbar.setActionButtonBorder(JBUI.Borders.empty(mainToolbarButtonInsets()))
  toolbar.setCustomButtonLook(HeaderToolbarButtonLook())

  toolbar.setMinimumButtonSize { ActionToolbar.experimentalToolbarMinimumButtonSize() }
  toolbar.targetComponent = null
  toolbar.layoutStrategy = ToolbarLayoutStrategy.COMPRESSING_STRATEGY
  val component = toolbar.component
  component.border = JBUI.Borders.empty()
  component.isOpaque = false
  return toolbar
}

/**
 * Method is added for Demo-action only
 * Do not use it in your code
 */
@Internal
fun createDemoToolbar(group: ActionGroup): MyActionToolbarImpl = createActionBar(group, null)

private fun addWidget(widget: JComponent, parent: JComponent, position: HorizontalLayout.Group) {
  parent.add(widget, position)
  if (widget is Disposable) {
    logger<MainToolbar>().error("Do not implement Disposable: ${widget.javaClass.name}")
  }
}

@Internal
class MyActionToolbarImpl(group: ActionGroup, customizationGroup: ActionGroup?)
  : ActionToolbarImpl(ActionPlaces.MAIN_TOOLBAR, group, true, false, false) {
  private val iconUpdater = HeaderIconUpdater()

  init {
    updateFont()
    ClientProperty.put(this, IdeBackgroundUtil.NO_BACKGROUND, true)
    installPopupHandler(true, customizationGroup, MAIN_TOOLBAR_ID)
  }

  override fun createPresentationFactory(): PresentationFactory {
    return object : ActionToolbarPresentationFactory(this) {
      override fun postProcessPresentation(action: AnAction, presentation: Presentation) {
        super.postProcessPresentation(action, presentation)

        presentation.icon = presentation.icon?.let { iconUpdater.updateIcon(it) }
        presentation.selectedIcon = presentation.selectedIcon?.let { iconUpdater.updateIcon(it) }
        presentation.hoveredIcon = presentation.hoveredIcon?.let { iconUpdater.updateIcon(it) }
        presentation.disabledIcon = presentation.disabledIcon?.let { iconUpdater.updateIcon(it) }
        presentation.getClientProperty(ActionUtil.SECONDARY_ICON)?.let {
          presentation.putClientProperty(ActionUtil.SECONDARY_ICON, iconUpdater.updateIcon(it))
        }
      }
    }
  }

  fun updateActions() {
    updateActionsWithoutLoadingIcon(includeInvisible = false)
  }

  override fun getChildPreferredSize(index: Int): Dimension {
    val pref = super.getChildPreferredSize(index)

    val cmp = getComponent(index)
    val max = cmp.getMaximumSize()
    return Dimension(min(pref.width, max.width), min(pref.height, max.height))
  }


  override fun createCustomComponent(action: CustomComponentAction, presentation: Presentation): JComponent {
    val component = super.createCustomComponent(action, presentation)

    if (component.foreground != null) {
      @Suppress("UnregisteredNamedColor")
      component.foreground = JBColor.namedColor("MainToolbar.foreground", component.foreground)
    }
    (component as? ActionButton)?.setMinimumButtonSize(ActionToolbar.experimentalToolbarMinimumButtonSize())
    if (component is ToolbarComboButton) {
      component.preferredHeightSupplier = { ActionToolbar.experimentalToolbarMinimumButtonSize().height }
      val insets = mainToolbarButtonInsets().apply {
        left = 0
        right = 0
      }
      component.border = JBUI.Borders.empty(insets)
    }

    if (action is ComboBoxAction) {
      findComboButton(component)?.apply {
        margin = JBInsets.emptyInsets()
        setUI(MainToolbarComboBoxButtonUI())
        addPropertyChangeListener("UI") { event ->
          if (event.newValue !is MainToolbarComboBoxButtonUI) {
            setUI(MainToolbarComboBoxButtonUI())
          }
        }
      }
    }
    return component
  }

  override fun getSeparatorColor(): Color {
    return JBColor.namedColor("MainToolbar.separatorColor", super.getSeparatorColor())
  }

  private fun findComboButton(c: Container): ComboBoxButton? {
    if (c is ComboBoxButton) {
      return c
    }

    for (child in c.components) {
      if (child is ComboBoxButton) {
        return child
      }
      val childCombo = (child as? Container)?.let { findComboButton(it) }
      if (childCombo != null) {
        return childCombo
      }
    }
    return null
  }

  override fun updateUI() {
    @Suppress("UNNECESSARY_SAFE_CALL") // you know, the old "this thing is called from a superclass constructor" pitfall
    iconUpdater?.clearCache()
    super.updateUI()
    updateFont()
  }

  override fun addImpl(comp: Component, constraints: Any?, index: Int) {
    super.addImpl(comp, constraints, index)
    comp.font = font
    if (comp is JComponent) {
      ClientProperty.put(comp, IdeBackgroundUtil.NO_BACKGROUND, true)
    }
    if (comp is ActionToolbarImpl) {
      comp.layoutStrategy = ToolbarLayoutStrategy.COMPRESSING_STRATEGY
    }
  }

  private fun updateFont() {
    font = JBUI.CurrentTheme.Toolbar.experimentalToolbarFont()
    for (component in components) {
      component.font = font
    }
  }
}

internal suspend fun computeMainActionGroups(projectFrameTypeId: String? = null): List<Pair<ActionGroup, HorizontalLayout.Group>> {
  return span("toolbar action groups computing") {
    computeMainActionGroups(CustomActionsSchema.getInstanceAsync(), projectFrameTypeId)
  }
}

private suspend fun computeMainActionGroups(
  customActionSchema: CustomActionsSchema,
  projectFrameTypeId: String? = null,
  dynamicExcludedActionIds: (() -> Set<String>)? = null,
): List<Pair<ActionGroup, HorizontalLayout.Group>> {
  val excludedActionIds = serviceAsync<ProjectFrameTypeService>().getExcludedActionIds(projectFrameTypeId, ActionPlaces.MAIN_TOOLBAR)
  val result = ArrayList<Pair<ActionGroup, HorizontalLayout.Group>>(3)
  for (info in getMainToolbarGroups()) {
    customActionSchema.getCorrectedActionAsync(info.id, info.name)?.let { actionGroup ->
      result.add(filterTopLevelMainToolbarActions(actionGroup, excludedActionIds, dynamicExcludedActionIds) to info.align)
    }
  }
  return result
}

internal fun blockingComputeMainActionGroups(projectFrameTypeId: String? = null): List<Pair<ActionGroup, HorizontalLayout.Group>> {
  return blockingComputeMainActionGroups(CustomActionsSchema.getInstance(), projectFrameTypeId)
}

internal fun blockingComputeMainActionGroups(
  customActionSchema: CustomActionsSchema,
  projectFrameTypeId: String? = null,
): List<Pair<ActionGroup, HorizontalLayout.Group>> {
  val excludedActionIds = service<ProjectFrameTypeService>().getExcludedActionIds(projectFrameTypeId, ActionPlaces.MAIN_TOOLBAR)
  return getMainToolbarGroups()
    .mapNotNull { info ->
      customActionSchema.getCorrectedAction(info.id, info.name)?.let { actionGroup ->
        filterTopLevelMainToolbarActions(actionGroup, excludedActionIds) to info.align
      }
    }
    .toList()
}

private fun filterTopLevelMainToolbarActions(
  actionGroup: ActionGroup,
  excludedActionIds: Set<String>,
  dynamicExcludedActionIds: (() -> Set<String>)? = null,
): ActionGroup {
  if (excludedActionIds.isEmpty() && dynamicExcludedActionIds == null) {
    return actionGroup
  }
  return MainToolbarTopLevelActionGroupFilter(actionGroup, excludedActionIds, dynamicExcludedActionIds)
}

private class MainToolbarTopLevelActionGroupFilter(
  delegate: ActionGroup,
  private val excludedActionIds: Set<String>,
  private val dynamicExcludedActionIds: (() -> Set<String>)? = null,
) : ActionGroupWrapper(delegate) {
  override fun getChildren(e: AnActionEvent?): Array<AnAction> {
    val dynamicExcluded = dynamicExcludedActionIds?.invoke() ?: emptySet()
    if (excludedActionIds.isEmpty() && dynamicExcluded.isEmpty()) {
      return delegate.getChildren(e)
    }
    val actionManager = ActionManager.getInstance()
    return delegate.getChildren(e)
      .filterNot { action ->
        val id = actionId(action, actionManager) ?: return@filterNot false
        id in excludedActionIds || id in dynamicExcluded
      }
      .toTypedArray()
  }

  private fun actionId(action: AnAction, actionManager: ActionManager): String? {
    var current = action
    while (true) {
      current = when (current) {
        is AnActionWrapper -> current.delegate
        is ActionGroupWrapper -> current.delegate
        else -> return actionManager.getId(current)
      }
    }
  }
}

private fun getMainToolbarGroups(): Sequence<GroupInfo> {
  return sequenceOf(
    GroupInfo("MainToolbarLeft", ActionsTreeUtil.getMainToolbarLeft(), HorizontalLayout.Group.LEFT),
    GroupInfo("MainToolbarCenter", ActionsTreeUtil.getMainToolbarCenter(), HorizontalLayout.Group.CENTER),
    GroupInfo("MainToolbarRight", ActionsTreeUtil.getMainToolbarRight(), HorizontalLayout.Group.RIGHT)
  )
}

@Internal
fun isDarkHeader(): Boolean = ColorUtil.isDark(JBColor.namedColor("MainToolbar.background"))

private fun adjustIconForHeader(icon: Icon): Icon = IconLoader.getDarkIcon(icon = icon, dark = isDarkHeader())

private class HeaderIconUpdater {
  val iconCache = WeakHashMap<Icon, WeakReference<Icon>>()
  val alreadyUpdated = ContainerUtil.createWeakSet<Icon>()

  fun updateIcon(sourceIcon: Icon): Icon {
    if (sourceIcon in alreadyUpdated) return sourceIcon

    val cached = iconCache[sourceIcon]?.get()
    if (cached != null) return cached

    val replaceIcon = adjustIconForHeader(sourceIcon)
    iconCache[sourceIcon] = WeakReference(replaceIcon)
    alreadyUpdated.add(replaceIcon)
    return replaceIcon
  }

  fun clearCache() {
    iconCache.clear()
    alreadyUpdated.clear()
  }
}

private data class GroupInfo(@JvmField val id: String, @JvmField val name: String, @JvmField val align: HorizontalLayout.Group)

/**
 * Removes all actions from the groups of the main toolbar in the customization schema.
 */
@Internal
@RequiresEdt
fun removeAllMainToolbarActions() {
  val schema = CustomActionsSchema.getInstance()
  val groups = blockingComputeMainActionGroups(schema)

  val mainToolbarName = schema.getDisplayName(MAIN_TOOLBAR_ID)!!
  val mainToolbarPath = listOf("root", mainToolbarName)

  for (group in groups) {
    val actionsToRemove = group.first.getChildren(null)
    if (actionsToRemove.isNotEmpty()) {
      val actionManager = ActionManager.getInstance()
      val fromPath = ArrayList(mainToolbarPath + group.first.templatePresentation.text)
      for (action in actionsToRemove) {
        val actionId = actionManager.getId(action)
        schema.addAction(ActionUrl(fromPath, actionId, ActionUrl.DELETED, 0))
      }
    }
  }

  schemaChanged()
}

private fun schemaChanged() {
  val customActionsSchema = CustomActionsSchema.getInstance()
  customActionsSchema.initActionIcons()
  customActionsSchema.setCustomizationSchemaForCurrentProjects()
  if (SystemInfoRt.isMac) {
    TouchbarSupport.reloadAllActions()
  }
  CustomActionsListener.fireSchemaChanged()
}

internal class MainToolbarActionGroupCustomization : ActionGroupCustomizationExtension {
  override fun getReadOnlyActionGroupIds(): Set<String> = setOf(MAIN_TOOLBAR_ID)
}
