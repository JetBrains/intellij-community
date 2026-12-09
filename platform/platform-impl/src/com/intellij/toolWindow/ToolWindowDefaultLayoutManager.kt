// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceGetOrSet")

package com.intellij.toolWindow

import com.intellij.ide.ui.UISettings
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.components.PersistentStateComponentWithModificationTracker
import com.intellij.openapi.components.RoamingType
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.SettingsCategory
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SimpleModificationTracker
import com.intellij.openapi.wm.ToolWindowAnchor
import com.intellij.openapi.wm.ToolWindowContentUiType
import com.intellij.openapi.wm.ToolWindowId
import com.intellij.openapi.wm.WindowManager
import com.intellij.openapi.wm.ex.ToolWindowManagerEx
import com.intellij.openapi.wm.impl.DesktopLayout
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.openapi.wm.impl.UnifiedToolWindowWeights
import com.intellij.openapi.wm.impl.WindowInfoImpl
import com.intellij.openapi.wm.impl.WindowManagerImpl
import com.intellij.openapi.wm.impl.normalizeOrder
import com.intellij.openapi.wm.safeToolWindowPaneId
import com.intellij.ui.ExperimentalUI
import kotlinx.serialization.Serializable
import org.jetbrains.annotations.ApiStatus.Internal
import java.awt.Rectangle

/**
 * The version of the migration that shows the Project view in the active default layout.
 * [ToolWindowDefaultLayoutManager.initializeComponent] runs the migration when the stored version is lower.
 */
private const val DEFAULT_LAYOUT_MIGRATION_VERSION = 1

/** The local application property that holds the applied [DEFAULT_LAYOUT_MIGRATION_VERSION]. */
private const val DEFAULT_LAYOUT_MIGRATION_PROPERTY = "toolwindow.default.layout.migration.version"

@Service(Service.Level.APP)
@State(name = "ToolWindowLayout", category = SettingsCategory.UI, storages = [
  Storage(value = "window.layouts.xml"),
  Storage(value = "window.state.xml", deprecated = true, roamingType = RoamingType.DISABLED),
])
class ToolWindowDefaultLayoutManager(private val isNewUi: Boolean)
  : PersistentStateComponentWithModificationTracker<ToolWindowLayoutStorageManagerState> {
  companion object {
    fun getInstance(): ToolWindowDefaultLayoutManager = service()

    const val INITIAL_LAYOUT_NAME: String = "Custom"
    const val FACTORY_DEFAULT_LAYOUT_NAME: String = ""
  }

  @Volatile
  private var state = ToolWindowLayoutStorageManagerState()
  private val tracker = SimpleModificationTracker()

  var activeLayoutName: String
    get() = state.activeLayoutName
    set(value) {
      tracker.incModificationCount()
      state = state.copy(activeLayoutName = value)
    }

  @Suppress("unused")
  constructor() : this(ExperimentalUI.isNewUI())

  fun getLayoutNames(): Set<String> = state.layouts.keys

  fun getLayoutCopy(): DesktopLayout = state.getActiveLayoutCopy(isNewUi)

  /** Saves the layout and the current appearance settings at the user's request. */
  @Internal
  fun saveLayout(name: String, layout: DesktopLayout) {
    val appearanceSettings = UISettings.getInstance().takeIf { ToolWindowsAppearanceSettings.isEnabled }
    setLayout(name, layout, appearanceSettings?.let(ToolWindowsAppearanceSettings::fromSettings))
  }

  /**
   * Saves the layout of the tool windows of the frame owner of [project] as the layout [name] at the user's request.
   * See [IdeFrameGuests.frameOwnerOf].
   */
  @Internal
  fun saveLayout(project: Project, name: String) {
    saveLayout(name, ToolWindowManagerEx.getInstanceEx(IdeFrameGuests.frameOwnerOf(project)).getLayout())
  }

  /**
   * Makes the layout [name] active and restores it with its appearance settings at the user's request.
   * The layout goes to the tool windows of the frame owner of [project], see [IdeFrameGuests.frameOwnerOf].
   */
  @Internal
  @JvmOverloads
  fun restoreLayout(project: Project, name: String = activeLayoutName) {
    if (name != activeLayoutName) {
      activeLayoutName = name
    }
    if (ToolWindowsAppearanceSettings.isEnabled) {
      state.getAppearanceSettings(name, isNewUi).applyTo(UISettings.getInstance())
    }
    ToolWindowManagerEx.getInstanceEx(IdeFrameGuests.frameOwnerOf(project)).setLayout(getLayoutCopy())
  }

  fun getFactoryDefaultLayoutCopy(): DesktopLayout = state.getLayoutCopy(FACTORY_DEFAULT_LAYOUT_NAME, isNewUi)

  /**
   * The ids of the factory default layout whose extension called [DefaultToolWindowDescriptorBuilder.seedIntoExistingLayout].
   *
   * The extensions build the set on every call, as they build the factory default layout. The set is not persisted.
   */
  @Internal
  fun getFactoryDefaultSeedIds(): Set<String> = buildDefaultLayout(isNewUi).seededIntoExistingLayoutIds()

  fun setLayout(layout: DesktopLayout) {
    setLayout(activeLayoutName, layout)
  }

  fun setLayout(name: String, layout: DesktopLayout) {
    setLayout(name, layout, appearanceSettings = null)
  }

  /** A null [appearanceSettings] keeps the stored appearance settings of the layout. */
  private fun setLayout(name: String, layout: DesktopLayout, appearanceSettings: ToolWindowsAppearanceSettings?) {
    tracker.incModificationCount()
    var layoutName = name
    if (layoutName == FACTORY_DEFAULT_LAYOUT_NAME) {
      // Saving over the factory default layout makes it non-default.
      // This shouldn't normally happen because we validate the name in the platform.
      // But it could happen if it's an external call, e.g., from Rider.
      layoutName = INITIAL_LAYOUT_NAME
    }
    val list = layout.getSortedList().map(::convertWindowStateToDescriptor)
    val weights = convertUnifiedWeightsToDescriptor(layout.unifiedWeights)
    val newState = state.withUpdatedLayout(layoutName, list, isNewUi, weights)
    state = if (appearanceSettings == null) newState else newState.withAppearanceSettings(layoutName, appearanceSettings)
  }

  fun renameLayout(oldName: String, newName: String) {
    tracker.incModificationCount()
    state = state.withRenamedLayout(oldName, newName)
  }

  fun deleteLayout(name: String) {
    tracker.incModificationCount()
    state = state.withoutLayout(name)
  }

  @Internal
  override fun getState(): ToolWindowLayoutStorageManagerState = state

  @Internal
  override fun getStateModificationCount(): Long = tracker.modificationCount

  @Internal
  override fun noStateLoaded() {
    if (!isNewUi) {
      (WindowManager.getInstance() as? WindowManagerImpl)?.oldLayout?.let {
        setLayout(INITIAL_LAYOUT_NAME, it)
        return
      }
    }
    loadDefaultLayout(isNewUi)
  }

  private fun loadDefaultLayout(isNewUi: Boolean) {
    state = state.withUpdatedLayout(INITIAL_LAYOUT_NAME, getDefaultLayoutToolWindowDescriptors(isNewUi), isNewUi)
  }

  @Internal
  override fun loadState(state: ToolWindowLayoutStorageManagerState) {
    val newState = if (state.layouts.isEmpty() && (state.v1.isNotEmpty() || state.v2.isNotEmpty())) { // migrating from 2022.3
      ToolWindowLayoutStorageManagerState(layouts = mapOf(INITIAL_LAYOUT_NAME to ToolWindowLayoutDescriptor(v1 = state.v1, v2 = state.v2)))
    }
    else {
      state.withoutLayout(FACTORY_DEFAULT_LAYOUT_NAME) // Just in case the storage is corrupted and actually has an empty name.
    }
    this.state = newState
    if (newState.activeLayoutName != FACTORY_DEFAULT_LAYOUT_NAME) {
      setLayout(newState.activeLayoutName, newState.getActiveLayoutCopy(isNewUi))
    }
  }

  /**
   * Shows the Project view once in the active default layout.
   * The migration changes the layout only when the active layout is [INITIAL_LAYOUT_NAME] and hides the Project view.
   *
   * The store calls this method once per session, after [loadState] or [noStateLoaded].
   * A manager that the store does not initialize, such as a delegate of another component, keeps its layout.
   * A named active layout is a user choice and also stays as it is.
   *
   * Two markers record the migration: a local application property and a roamed version in the state.
   * The migration runs only when both markers are absent.
   * So an older IDE that drops the roamed version through Settings Sync does not cause a second migration.
   * The modification count changes only with the layout, so the store does not save a fresh default layout.
   */
  @Internal
  override fun initializeComponent() {
    val properties = PropertiesComponent.getInstance()
    if (properties.getInt(DEFAULT_LAYOUT_MIGRATION_PROPERTY, 0) >= DEFAULT_LAYOUT_MIGRATION_VERSION) {
      return
    }

    val currentState = state
    if (currentState.defaultLayoutMigrationVersion < DEFAULT_LAYOUT_MIGRATION_VERSION) {
      val migratedState = if (currentState.activeLayoutName == INITIAL_LAYOUT_NAME) {
        currentState.withProjectViewShown(INITIAL_LAYOUT_NAME)
      }
      else {
        null
      }
      state = (migratedState ?: currentState).copy(defaultLayoutMigrationVersion = DEFAULT_LAYOUT_MIGRATION_VERSION)
      if (migratedState != null) {
        tracker.incModificationCount()
      }
    }
    properties.setValue(DEFAULT_LAYOUT_MIGRATION_PROPERTY, DEFAULT_LAYOUT_MIGRATION_VERSION, 0)
  }
}

/**
 * Rider uses default layout for per-app toolwindows feature, so we need to migrate the default layout
 */
@Serializable
@Internal
data class ToolWindowLayoutStorageManagerStateV1(
  val v1: List<ToolWindowDescriptor> = emptyList(),
  val v2: List<ToolWindowDescriptor> = emptyList()
)

@Serializable
@Internal
data class ToolWindowLayoutStorageManagerState(
  val activeLayoutName: String = ToolWindowDefaultLayoutManager.INITIAL_LAYOUT_NAME,
  val layouts: Map<String, ToolWindowLayoutDescriptor> = emptyMap(),
  val v1: List<ToolWindowDescriptor> = emptyList(),
  val v2: List<ToolWindowDescriptor> = emptyList(),
  /** The applied version of the migration in [ToolWindowDefaultLayoutManager.initializeComponent]. Settings Sync roams it. */
  val defaultLayoutMigrationVersion: Int = 0,
) {

  fun getActiveLayoutCopy(isNewUi: Boolean): DesktopLayout = getLayoutCopy(activeLayoutName, isNewUi)

  fun getLayoutCopy(layoutName: String, isNewUi: Boolean): DesktopLayout {
    return DesktopLayout(
      convertWindowDescriptorsToWindowInfos(getDescriptors(layoutName, isNewUi)),
      convertUnifiedWeightsDescriptorToUnifiedWeights(getUnifiedWeights(layoutName))
    )
  }

  private fun getDescriptors(layoutName: String, isNewUi: Boolean): List<ToolWindowDescriptor> {
    return (layouts.get(layoutName)?.let { if (isNewUi) it.v2 else it.v1 } ?: emptyList())
      .ifEmpty { getDefaultLayoutToolWindowDescriptors(isNewUi) }
  }

  private fun getUnifiedWeights(layoutName: String): Map<String, Float> {
    return layouts.get(layoutName)?.unifiedWeights ?: DEFAULT_UNIFIED_WEIGHTS_DESCRIPTOR
  }

  fun withRenamedLayout(oldName: String, newName: String): ToolWindowLayoutStorageManagerState {
    return copy(
      activeLayoutName = if (oldName == activeLayoutName) newName else activeLayoutName,
      layouts = layouts - oldName + (newName to layouts.getValue(oldName))
    )
  }

  fun withUpdatedLayout(
    name: String,
    layout: List<ToolWindowDescriptor>,
    isNewUi: Boolean,
    weights: Map<String, Float> = DEFAULT_UNIFIED_WEIGHTS_DESCRIPTOR,
  ): ToolWindowLayoutStorageManagerState {
    return copy(
      activeLayoutName = name,
      layouts = layouts + (name to withUpdatedLayout(layoutDescriptor = layouts.get(name), layout = layout, isNewUi = isNewUi, weights = weights))
    )
  }

  fun withoutLayout(name: String): ToolWindowLayoutStorageManagerState = copy(layouts = layouts - name)

  internal fun withAppearanceSettings(name: String, appearanceSettings: ToolWindowsAppearanceSettings): ToolWindowLayoutStorageManagerState {
    return copy(layouts = layouts + (name to layouts.getValue(name).copy(toolWindowsAppearanceSettings = appearanceSettings)))
  }

  internal fun getAppearanceSettings(layoutName: String, isNewUi: Boolean): ToolWindowsAppearanceSettings {
    return if (layoutName == ToolWindowDefaultLayoutManager.FACTORY_DEFAULT_LAYOUT_NAME) ToolWindowsAppearanceSettings.factoryDefault(isNewUi)
    else layouts.get(layoutName)?.toolWindowsAppearanceSettings ?: ToolWindowsAppearanceSettings()
  }

  /**
   * Returns the state where both variants of the layout [name] show the Project view, or `null` if nothing changes.
   *
   * An empty variant stays empty, because it falls back to the default layout.
   * A variant without a Project view entry also stays as it is.
   */
  internal fun withProjectViewShown(name: String): ToolWindowLayoutStorageManagerState? {
    val descriptor = layouts.get(name) ?: return null
    val v1 = descriptor.v1.withProjectViewShown()
    val v2 = descriptor.v2.withProjectViewShown()
    if (v1 == null && v2 == null) {
      return null
    }
    return copy(layouts = layouts + (name to descriptor.copy(v1 = v1 ?: descriptor.v1, v2 = v2 ?: descriptor.v2)))
  }
}

private fun List<ToolWindowDescriptor>.withProjectViewShown(): List<ToolWindowDescriptor>? {
  val index = indexOfFirst { it.id == ToolWindowId.PROJECT_VIEW }
  if (index < 0 || get(index).isVisible) {
    return null
  }
  return mapIndexed { i, descriptor -> if (i == index) descriptor.copy(isVisible = true) else descriptor.copy() }
}

@Serializable
@Internal
data class ToolWindowLayoutDescriptor(
  val v1: List<ToolWindowDescriptor> = emptyList(),
  val v2: List<ToolWindowDescriptor> = emptyList(),
  val unifiedWeights: Map<String, Float> = DEFAULT_UNIFIED_WEIGHTS_DESCRIPTOR,
  val toolWindowsAppearanceSettings: ToolWindowsAppearanceSettings = ToolWindowsAppearanceSettings(),
) {
  fun withUpdatedLayout(
    layout: List<ToolWindowDescriptor>,
    isNewUi: Boolean,
    weights: Map<String, Float>,
  ): ToolWindowLayoutDescriptor {
    return if (isNewUi) copy(v2 = layout, unifiedWeights = weights) else copy(v1 = layout, unifiedWeights = weights)
  }
}

internal fun getDefaultLayoutToolWindowDescriptors(isNewUi: Boolean): List<ToolWindowDescriptor> = buildDefaultLayout(isNewUi).build()

private fun buildDefaultLayout(isNewUi: Boolean): DefaultToolWindowLayoutBuilderImpl {
  val builder = DefaultToolWindowLayoutBuilderImpl()
  for (layoutExtension in DefaultToolWindowLayoutExtension.EP_NAME.extensionList) {
    if (isNewUi) {
      layoutExtension.buildV2Layout(builder)
    }
    else {
      layoutExtension.buildV1Layout(builder)
    }
  }
  return builder
}

private val DEFAULT_UNIFIED_WEIGHTS_DESCRIPTOR = ToolWindowAnchor.VALUES.associate { it.toString() to WindowInfoImpl.DEFAULT_WEIGHT }

private fun withUpdatedLayout(
  layoutDescriptor: ToolWindowLayoutDescriptor?,
  layout: List<ToolWindowDescriptor>,
  isNewUi: Boolean,
  weights: Map<String, Float>,
): ToolWindowLayoutDescriptor {
  return (layoutDescriptor ?: ToolWindowLayoutDescriptor()).withUpdatedLayout(layout = layout, isNewUi = isNewUi, weights = weights)
}

private fun convertWindowStateToDescriptor(it: WindowInfoImpl): ToolWindowDescriptor {
  return ToolWindowDescriptor(
    id = it.id!!,
    order = it.order,

    paneId = it.safeToolWindowPaneId,
    anchor = when (it.anchor) {
      ToolWindowAnchor.TOP -> ToolWindowDescriptor.ToolWindowAnchor.TOP
      ToolWindowAnchor.LEFT -> ToolWindowDescriptor.ToolWindowAnchor.LEFT
      ToolWindowAnchor.BOTTOM -> ToolWindowDescriptor.ToolWindowAnchor.BOTTOM
      ToolWindowAnchor.RIGHT -> ToolWindowDescriptor.ToolWindowAnchor.RIGHT
      else -> throw IllegalStateException("Unsupported anchor ${it.anchor}")
    },
    isAutoHide = it.isAutoHide,
    floatingBounds = it.floatingBounds?.let { listOf(it.x, it.y, it.width, it.height) },
    isMaximized = it.isMaximized,

    isActiveOnStart = it.isActiveOnStart,
    isVisible = it.isVisible,
    isShowStripeButton = it.isShowStripeButton,

    weight = it.weight,
    sideWeight = it.sideWeight,

    isSplit = it.isSplit,

    type = it.type,
    internalType = it.internalType,
    contentUiType = when (it.contentUiType) {
      ToolWindowContentUiType.TABBED -> ToolWindowDescriptor.ToolWindowContentUiType.TABBED
      ToolWindowContentUiType.COMBO -> ToolWindowDescriptor.ToolWindowContentUiType.COMBO
      else -> throw IllegalStateException("Unsupported contentUiType ${it.contentUiType}")
    },
  )
}

private fun convertUnifiedWeightsToDescriptor(unifiedToolWindowWeights: UnifiedToolWindowWeights): Map<String, Float> {
  return ToolWindowAnchor.VALUES.associate { anchor ->
    anchor.toString() to unifiedToolWindowWeights.get(anchor)
  }
}

private fun convertWindowDescriptorsToWindowInfos(list: List<ToolWindowDescriptor>): MutableMap<String, WindowInfoImpl> {
  val result = list.associateTo(hashMapOf()) { descriptor ->
    descriptor.id to WindowInfoImpl().apply {
      id = descriptor.id
      order = descriptor.order

      toolWindowPaneId = descriptor.paneId
      anchor = when (descriptor.anchor) {
        ToolWindowDescriptor.ToolWindowAnchor.TOP -> ToolWindowAnchor.TOP
        ToolWindowDescriptor.ToolWindowAnchor.LEFT -> ToolWindowAnchor.LEFT
        ToolWindowDescriptor.ToolWindowAnchor.BOTTOM -> ToolWindowAnchor.BOTTOM
        ToolWindowDescriptor.ToolWindowAnchor.RIGHT -> ToolWindowAnchor.RIGHT
      }
      isAutoHide = descriptor.isAutoHide
      floatingBounds = descriptor.floatingBounds?.let { Rectangle(it.get(0), it.get(1), it.get(2), it.get(3)) }
      isMaximized = descriptor.isMaximized

      isActiveOnStart = descriptor.isActiveOnStart
      isVisible = descriptor.isVisible
      isShowStripeButton = descriptor.isShowStripeButton

      weight = descriptor.weight
      sideWeight = descriptor.sideWeight

      isSplit = descriptor.isSplit

      type = descriptor.type
      internalType = descriptor.internalType
      contentUiType = when (descriptor.contentUiType) {
        ToolWindowDescriptor.ToolWindowContentUiType.TABBED -> ToolWindowContentUiType.TABBED
        ToolWindowDescriptor.ToolWindowContentUiType.COMBO -> ToolWindowContentUiType.COMBO
      }
    }
  }
  val windowInfoList = result.values.toMutableList()
  normalizeOrder(windowInfoList)
  return result
}

private fun convertUnifiedWeightsDescriptorToUnifiedWeights(unifiedWeightsDescriptor: Map<String, Float>): UnifiedToolWindowWeights {
  return UnifiedToolWindowWeights().apply {
    top = unifiedWeightsDescriptor[ToolWindowAnchor.TOP.toString()] ?: WindowInfoImpl.DEFAULT_WEIGHT
    left = unifiedWeightsDescriptor[ToolWindowAnchor.LEFT.toString()] ?: WindowInfoImpl.DEFAULT_WEIGHT
    bottom = unifiedWeightsDescriptor[ToolWindowAnchor.BOTTOM.toString()] ?: WindowInfoImpl.DEFAULT_WEIGHT
    right = unifiedWeightsDescriptor[ToolWindowAnchor.RIGHT.toString()] ?: WindowInfoImpl.DEFAULT_WEIGHT
  }
}
