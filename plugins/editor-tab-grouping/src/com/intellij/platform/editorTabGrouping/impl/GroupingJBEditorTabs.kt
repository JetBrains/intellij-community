// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.editorTabGrouping.impl

import com.intellij.ide.setToolTipText
import com.intellij.ide.ui.UISettings
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.fileEditor.EditorTabKey
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.impl.EditorTabs
import com.intellij.openapi.fileEditor.impl.EditorTabsFactory
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.createEditorTabListOptions
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootEvent
import com.intellij.openapi.roots.ModuleRootListener
import com.intellij.openapi.util.ActionCallback
import com.intellij.openapi.util.text.HtmlBuilder
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.ClientProperty
import com.intellij.ui.IslandsState
import com.intellij.ui.SimpleColoredText
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.scale.JBUIScale
import com.intellij.ui.tabs.JBTabs
import com.intellij.ui.tabs.TabInfo
import com.intellij.ui.tabs.TabsListener
import com.intellij.ui.tabs.impl.TabListOptions
import com.intellij.util.messages.SimpleMessageBusConnection
import com.intellij.util.ui.JBUI
import java.awt.Graphics
import java.util.Collections
import java.util.IdentityHashMap
import java.util.function.Supplier
import javax.swing.UIManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.jetbrains.annotations.TestOnly

private const val GROUP_LABEL_EXTRA_PX = 1

internal open class GroupingJBEditorTabs(
  project: Project?,
  parentDisposable: Disposable,
  private val groupingScope: CoroutineScope,
  tabListOptions: TabListOptions,
  window: EditorWindow,
  private val isIslandsTheme: () -> Boolean = IslandsState::isEnabled,
  resolver: DirectoryGroupResolver = DirectoryGroupResolver(),
  private val groupByProject: () -> Boolean = EditorTabGroupingSettings.getInstance()::groupByProject,
  private val frameRoots: () -> Flow<FrameRootLookup?> = { project?.let { FrameRootLookupService.getInstance(it).lookups } ?: flowOf(null) },
  private val sourcesOf: (VirtualFile, () -> Flow<List<FileEditor>?>) -> Flow<TabSource>? = ::tabSources,
) : EditorTabs(project, parentDisposable, groupingScope, tabListOptions, window) {

  private val groupHeaderFontSize = JBUI.Fonts.miniFont().size.toFloat()

  private val settings = EditorTabGroupingSettings.getInstance()

  private val painter = TabGroupPainter(this)

  private var rearranging = false
  private var resettingDropTarget = false

  init {
    addListener(object : TabsListener {
      override fun tabsMoved() {
        rebuildSnapshot()
        if (!rearranging) rearrangeTabsByGroup(rebuildCache = false)
      }

      override fun tabRemoved(tabToRemove: TabInfo) {
        shortenedLabels.remove(tabToRemove)
        collapser.tabRemoved(tabToRemove)
        if (rearranging || resettingDropTarget) return
        regroup()
      }

      override fun selectionChanged(oldInfo: TabInfo?, newInfo: TabInfo?) {
        if (newInfo == null || newInfo === dropInfo) return
        collapser.tabSelected(newInfo)
      }
    })
  }

  private val fallbackProject = project
  private val ownerConnections = mutableMapOf<Project, SimpleMessageBusConnection>()
  private val tabFiles = mutableMapOf<Any, TabFile>()
  private val sourceBindings = TabSourceBindings(groupingScope) { key, source ->
    tabFiles[key]?.let { tabFiles[key] = it.copy(source = source) }
    scheduleRefresh()
  }

  /** Runs only while the tabs group by project. */
  private var projectModeJob: Job? = null
  private var refreshJob: Job? = null

  @Suppress("SplitModeApiUsage")
  private fun subscribeToProject(project: Project): SimpleMessageBusConnection {
    val connection = project.messageBus.connect(groupingScope)
    connection.subscribe(ModuleRootListener.TOPIC, object : ModuleRootListener {
      override fun rootsChanged(event: ModuleRootEvent) {
        controller.scheduleInvalidation(owner = project)
      }
    })
    connection.subscribe(FileEditorManagerListener.Before.FILE_EDITOR_MANAGER, object : FileEditorManagerListener.Before {
      override fun beforeFileClosed(source: FileEditorManager, file: VirtualFile) {
        if (tabFiles.values.any { it.project === project && it.file == file }) collapser.fileCloseStarted()
      }
    })
    connection.subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
      override fun fileClosed(source: FileEditorManager, file: VirtualFile) = collapser.fileCloseFinished()
    })
    return connection
  }

  private var snapshot = TabGroupingSnapshot(emptyList(), 2) { null }
  private val controller = TabGroupingController(groupingScope, resolver) {
    rebuildSnapshot()
    rearrangeTabsByGroup(rebuildCache = false)
    collapser.update()
    revalidate()
    repaint()
  }
  private var dragCandidate: TabInfo? = null

  private val collapser = TabGroupCollapser(CollapseHost())
  private val collapseAnimation = TabGroupCollapseAnimation(this, parentDisposable)

  @TestOnly
  internal fun collapseAnimationForTest(): TabGroupCollapseAnimation = collapseAnimation

  @TestOnly
  internal fun collapsedGroupTabForTest(isPinned: Boolean, groupKey: String): TabInfo? = collapser.groupTab(isPinned to groupKey)

  @TestOnly
  internal suspend fun awaitGroupResolution() = controller.awaitResolution()

  internal fun onContentRootsChanged() = controller.invalidate()
  internal val retainedFileCount: Int get() = controller.retainedFileCount
  internal val dropRangeBuildCount: Int get() = snapshot.dropRangeBuildCount

  private fun invalidateGroupCache() {
    val keys = mutableSetOf<Any>()
    if (settings.groupByDirectory) {
      tabs.asSequence().filter { it !== dropInfo }.mapNotNullTo(keys) { it.`object` }
      dragCandidate?.`object`?.let(keys::add)
    }
    val byProject = settings.groupByDirectory && groupByProject()
    if (byProject != (projectModeJob != null)) {
      sourceBindings.releaseAll()
      tabFiles.clear()
      projectModeJob?.cancel()
      projectModeJob = null
    }
    for (key in tabFiles.keys - keys) {
      tabFiles.remove(key)
      sourceBindings.release(key)
    }
    for (key in keys) {
      if (key in tabFiles) continue
      val tab = resolveTab(key) ?: continue
      tabFiles[key] = if (byProject) tab.copy(source = bindSource(key, tab)) else tab
    }
    updateSubscriptions(tabFiles.values)
    if (byProject && projectModeJob == null) projectModeJob = followFrame()
    controller.refresh(tabFiles.values, settings.groupByDirectory, byProject)
    rebuildSnapshot()
  }

  private fun resolveTab(key: Any): TabFile? = when (key) {
    is EditorTabKey -> key.tabFile()
    is VirtualFile -> fallbackProject?.let { TabFile(key, it) }
    else -> null
  }

  private fun bindSource(key: Any, tab: TabFile): TabSource? =
    sourcesOf(tab.file) { window.editorsOf(tab) }?.let { sourceBindings.bind(key, it) }

  private fun followFrame(): Job {
    val context = Dispatchers.EDT + ModalityState.defaultModalityState().asContextElement()
    return groupingScope.launch(context, start = CoroutineStart.UNDISPATCHED) {
      frameRoots().collect(controller::frameChanged)
    }
  }

  /** Brings the groups up to date with [tabFiles]. Changes of many tabs in one event give one refresh. */
  private fun scheduleRefresh() {
    if (refreshJob?.isActive == true) return
    refreshJob = groupingScope.launch(Dispatchers.EDT + ModalityState.defaultModalityState().asContextElement()) {
      refreshJob = null
      controller.sourcesChanged(tabFiles.values)
    }
  }

  private fun updateSubscriptions(files: Collection<TabFile>) {
    val owners = files.mapTo(mutableSetOf()) { it.project }
    for (owner in ownerConnections.keys - owners) ownerConnections.remove(owner)?.disconnect()
    for (owner in owners) {
      if (!owner.isDisposed) ownerConnections.getOrPut(owner) { subscribeToProject(owner) }
    }
  }

  private fun rebuildSnapshot() {
    snapshot = TabGroupingSnapshot(tabs.filter { it !== dropInfo }, controller.minimumGroupSize, ::groupForDirectly)
    invalidateLayoutCaches()
    updateTabPresentations()
    collapser.updateLabels()
    repaint()
  }

  /** Light appends the owning project as a separate gray fragment on tabs with the same title. */
  private fun projectTabTitle(info: TabInfo): SimpleColoredText? {
    val text = info.coloredText
    if (text.texts.size != 2 || text.attributes[1] != SimpleTextAttributes.GRAYED_ATTRIBUTES) return null
    val owner = tabFiles[info.`object`]?.project ?: return null
    if (text.texts[1] != "  ${owner.name}") return null
    // The editor can belong to another project than the content. The group then does not tell the name of the owner.
    if (groupFor(info)?.key != EditorTabGroupingProvider.projectGroup(owner).key) return null
    return SimpleColoredText(text.texts[0], text.attributes[0])
  }

  private val shortenedLabels = mutableSetOf<TabInfo>()

  private fun updateTabPresentations() {
    val active = isGroupingActive()
    val byProject = active && groupByProject()
    for (info in tabs) {
      updateTabPresentation(info, active, byProject)
    }
  }

  private fun tabTitleChanged(info: TabInfo) {
    val active = isGroupingActive()
    val byProject = active && groupByProject()
    updateTabPresentation(info, active, byProject)
    val group = snapshot.groups[info] ?: return
    val representative = collapser.groupTab(info.isPinned to group.key) ?: return
    if (representative === info) collapser.labelOverwritten(info)
    else updateTabPresentation(representative, active, byProject)
  }

  private fun updateTabPresentation(info: TabInfo, active: Boolean, byProject: Boolean) {
    if (info === dropInfo) return
    val label = info.tabLabel ?: return
    val group = snapshot.groups[info]?.takeIf { active && isVisibleGroup(info.isPinned, it.key) }
    val members = collapser.collapsedMembers(info)
    val title = if (byProject && group != null && members == null) projectTabTitle(info) else null
    if (title != null) {
      shortenedLabels.add(info)
      label.setText(title)
    }
    else if (shortenedLabels.remove(info) && members == null) {
      label.setText(info.coloredText)
    }

    if (group == null || (byProject && members == null)) {
      label.setToolTipText(info.tooltipHtmlText)
      return
    }
    val header = EditorTabGroupingBundle.message("tab.tooltip.group", group.name)
    val builder = HtmlBuilder().append(HtmlChunk.text(header))
    if (members == null) {
      info.tooltipHtmlText?.let { builder.append(HtmlChunk.br()).append(it) }
    }
    else {
      for (member in members) {
        val name = if (byProject) projectTabTitle(member)?.toString() ?: member.text else member.text
        builder.append(HtmlChunk.br()).append(HtmlChunk.text(name))
      }
    }
    label.setToolTipText(builder.toFragment())
  }

  internal fun logicalGroupSizes(): Map<Pair<Boolean, String>, Int> = snapshot.sizes

  internal fun visibleGroupTabs(): List<TabInfo> = getVisibleInfos().filter { it !== dropInfo }

  fun groupFor(info: TabInfo): TabGroup? = snapshot.groups[info]

  private fun getGroupedInsertionIndex(file: VirtualFile, currentTabIndex: Int, isPinned: Boolean): Int? {
    if (!isGroupingActive()) return null
    val visibleInfos = getVisibleInfos()
    val tab = tabFiles.values.singleOrNull { it.file == file } ?: return null
    val group = controller.group(tab) ?: return null
    val groupIndices = visibleInfos.indices.filter { i ->
      val info = visibleInfos[i]
      info.isPinned == isPinned && groupFor(info)?.key == group.key
    }
    if (groupIndices.isEmpty()) return visibleInfos.size
    return when {
      UISettings.getInstance().openTabsAtTheEnd || currentTabIndex < 0 -> groupIndices.last() + 1
      currentTabIndex < groupIndices.first() -> groupIndices.first()
      currentTabIndex > groupIndices.last() -> groupIndices.last() + 1
      else -> currentTabIndex + 1
    }
  }

  override fun addTab(info: TabInfo, index: Int): TabInfo {
    val result = super.addTab(info, index)
    invalidateGroupCache()
    moveToGroupEnd(info)
    collapser.update()
    return result
  }

  /** Resolves the groups again, puts the tabs in group order and brings the collapsed groups up to date. */
  private fun regroup() {
    invalidateGroupCache()
    rearrangeTabsByGroup(rebuildCache = false)
    collapser.update()
  }

  override fun addTabSilently(info: TabInfo, index: Int): TabInfo {
    val result = super.addTabSilently(info, index)
    invalidateGroupCache()
    moveToGroupEnd(info)
    collapser.update()
    return result
  }

  override fun setTabsFromWindow(tabs: List<TabInfo>) {
    shortenedLabels.clear()
    collapser.reset()
    super.setTabsFromWindow(tabs)
    regroup()
  }

  override fun getPreferredInsertionIndex(file: VirtualFile, currentTabIndex: Int, isPinned: Boolean): Int? =
    getGroupedInsertionIndex(file, currentTabIndex, isPinned)

  override fun propertyChange(event: java.beans.PropertyChangeEvent) {
    super.propertyChange(event)
    when (event.propertyName) {
      // One collapse update changes many tabs, and it rebuilds the snapshot one time at its end.
      TabInfo.HIDDEN -> if (!collapser.isUpdating) rebuildSnapshot()
      TabInfo.TEXT -> tabTitleChanged(event.source as TabInfo)
      TabInfo.ICON, TabInfo.TAB_ACTION_GROUP -> collapser.labelOverwritten(event.source as TabInfo)
    }
  }

  override fun tabsChanged() {
    rearrangeTabsByGroup()
    collapser.update()
  }

  override fun prepareDropPreview(dropInfo: TabInfo, file: VirtualFile, isPinned: Boolean, tabKey: EditorTabKey?) {
    dropInfo.setObject(tabKey ?: file)
    ClientProperty.put(dropInfo.component, PINNED, if (isPinned) true else null)
  }

  override fun additionalHeaderHeight(): Int = getGroupContainerHeaderHeight()

  override fun additionalTabLabelHeight(info: TabInfo): Int = getGroupTabLabelHeight(info)

  private fun moveToGroupEnd(info: TabInfo) {
    if (!isGroupingActive() || controller.isDragging) return
    val file = tabFiles[info.`object`]
    if (file != null && !controller.isResolved(file)) return
    if (collapser.hasCollapsedGroups) {
      // The index math below uses the index of all tabs, and a move needs the index of the visible tabs.
      // Hidden tabs make them differ, so the full sorter places the tab.
      rearrangeTabsByGroup(rebuildCache = false)
      return
    }
    if (UISettings.getInstance().sortTabsAlphabetically) {
      rearrangeTabsByGroup(rebuildCache = false)
      return
    }
    val group = groupFor(info)
    if (group == null) {
      moveUngroupedToEnd(info)
      return
    }
    val groupSize = visibleGroupSize(info.isPinned, group.key)
    if (groupSize < snapshot.minimumGroupSize) {
      moveUngroupedToEnd(info)
      return
    }
    if (groupSize == snapshot.minimumGroupSize) {
      rearrangeTabsByGroup(rebuildCache = false)
      return
    }
    val currentIdx = (0 until tabCount).indexOfFirst { getTabAt(it) == info }
    if (currentIdx < 0) return
    val allowedPositions = computeGroupedDropPositions(currentTabGroups(), info.isPinned, group.key, currentIdx)
    if (currentIdx in allowedPositions) return
    val range = groupIndexRange(info.isPinned, group.key, excluding = info)
    if (range.isEmpty()) {
      // Defensive fallback for stale cache states: preserve grouping by running the full sorter.
      rearrangeTabsByGroup(rebuildCache = false)
      return
    }
    // Adjust for removal shift: reorderTab removes the tab first, then inserts.
    // If currentIdx < range.last: removal shifts range.last down by 1, so insert at range.last.
    // If currentIdx > range.last: no shift of earlier tabs, so insert at range.last + 1.
    val insertIdx = if (currentIdx < range.last) range.last else range.last + 1
    if (currentIdx == insertIdx) return
    rearranging = true
    try {
      moveTab(info, insertIdx)
    }
    finally {
      rearranging = false
    }
  }

  private fun moveUngroupedToEnd(info: TabInfo) {
    val currentIdx = (0 until tabCount).indexOfFirst { getTabAt(it) == info }
    if (currentIdx < 0) return
    val insertIdx = computeUngroupedInsertIndex(currentTabGroups(), info.isPinned, currentIdx, snapshot.minimumGroupSize) ?: return
    if (currentIdx == insertIdx) return
    rearranging = true
    try {
      moveTab(info, insertIdx)
    }
    finally {
      rearranging = false
    }
  }

  /** Moves [info] to [index] and drops the tab-order cache, which the move makes wrong. */
  private fun moveTab(info: TabInfo, index: Int) {
    reorderTab(info, index)
    rebuildSnapshot()
    tabMoved()
  }

  /** Test hook. It runs each time a rearrange moves a tab. */
  protected open fun tabMoved() {}

  // Suppress the base class's alphabetical sort-as-view-transform when grouping is active.
  // We apply the sort ourselves inside clusterTabsByGroup so that groups stay contiguous.
  override fun isAlphabeticalMode(): Boolean {
    return !isGroupingActive() && super.isAlphabeticalMode()
  }

  // Font metrics remain valid until layout or settings change.
  private var cachedGroupHeaderFontHeight = -1

  internal fun getGroupHeaderHeight(): Int {
    if (!isGroupingActive() || !effectiveShowGroupNames()) return 0
    if (cachedGroupHeaderFontHeight < 0) {
      cachedGroupHeaderFontHeight = computeGroupHeaderFontHeight()
    }
    return cachedGroupHeaderFontHeight
  }

  /** Derives the group label font and measures it. This is the expensive part of the height. */
  protected open fun computeGroupHeaderFontHeight(): Int {
    val baseFont = font ?: UIManager.getFont("Label.font") ?: return 0
    val fm = getFontMetrics(baseFont.deriveFont(groupHeaderFontSize))
    return fm.height + JBUIScale.scale(GROUP_LABEL_EXTRA_PX)
  }

  private fun getGroupContainerHeaderHeight(): Int {
    val labelHeight = getGroupHeaderHeight()
    if (labelHeight == 0) return 0
    val tabTopInset = JBUI.scale(getTabLabelInsets().unscaled.top)
    return (labelHeight + tabTopInset).coerceAtLeast(0)
  }

  internal fun effectiveGroupLabelStyle(): GroupLabelStyle =
    if (isIslandsTheme()) settings.groupLabelStyle else GroupLabelStyle.RAIL

  internal fun effectiveShowGroupNames(): Boolean =
    isIslandsTheme() && settings.showGroupNames

  // Returns the group label height for the tab that displays the group strip.
  // Horizontal: every tab carries the strip (shared across the row).
  // Vertical: only the first (topmost in list order) tab of each group gets the strip;
  // subsequent group members have no extra top space, avoiding wasteful blank rows.
  private fun getGroupTabLabelHeight(info: TabInfo): Int {
    val glh = getGroupHeaderHeight()
    if (glh <= 0) return 0
    if (isHorizontalTabs) return glh
    return if (info in groupStripOwners()) glh else 0
  }

  // The first visible tab of each visible group. Built one time per layout, so the vertical
  // label height stays constant-time per tab.
  private var cachedGroupStripOwners: Set<TabInfo>? = null

  private fun groupStripOwners(): Set<TabInfo> {
    cachedGroupStripOwners?.let { return it }
    val owners = Collections.newSetFromMap(IdentityHashMap<TabInfo, Boolean>())
    val seen = HashSet<Pair<Boolean, String>>()
    for (info in getVisibleInfos()) {
      val group = groupFor(info) ?: continue
      if (!isVisibleGroup(info.isPinned, group.key)) continue
      if (seen.add(info.isPinned to group.key)) owners.add(info)
    }
    cachedGroupStripOwners = owners
    return owners
  }

  /** Drops every value that only one layout pass may use. */
  private fun invalidateLayoutCaches() {
    painter.invalidate()
    cachedGroupStripOwners = null
    cachedGroupHeaderFontHeight = -1
  }

  override fun doLayout() {
    invalidateLayoutCaches()
    super.doLayout()
  }

  internal open fun outlineDataBuilt() {}
  internal open fun groupNamesBuilt() {}
  internal open fun groupLabelPainted(areaX: Int, areaWidth: Int, drawnWidth: Int) {}

  override fun paintComponent(g: Graphics) {
    super.paintComponent(g)
    painter.paintBackground(g)
  }

  override fun paint(g: Graphics) {
    super.paint(g)
    painter.paintForeground(g)
  }

  internal fun rearrangeTabsByGroup(rebuildCache: Boolean = true) {
    if (controller.isDragging) return
    if (rebuildCache) invalidateGroupCache()
    if (!isGroupingActive()) return
    rearranging = true
    try {
      val (pinned, unpinned) = (0 until tabCount).map { getTabAt(it) }.partition { it.isPinned }

      fun List<TabInfo>.clusterByGroup(): List<TabInfo> =
        clusterTabsByGroup(this, ::groupFor, UISettings.getInstance().sortTabsAlphabetically, snapshot.minimumGroupSize)

      val reordered = pinned.clusterByGroup() + unpinned.clusterByGroup()
      applyTabOrder(reordered)
    }
    finally {
      rearranging = false
    }
  }

  override fun uiSettingsChanged(uiSettings: UISettings) {
    super.uiSettingsChanged(uiSettings)
    // The platform gives each label its tab actions back, so each group tab needs its label again.
    regroup()
    revalidate()
    repaint()
  }

  override fun isDropIndexAllowed(dropIndex: Int, draggedInfo: TabInfo): Boolean {
    if (!isGroupingActive()) return true
    val groupKey = (groupFor(draggedInfo) ?: groupForDirectly(draggedInfo))?.key
    val index = if (dropIndex < 0) snapshot.visibleTabs.size else dropIndex
    return index in snapshot.dropRange(draggedInfo, groupKey)
  }

  override fun canReallocateTo(source: TabInfo?, target: TabInfo?): Boolean {
    if (!isGroupingActive()) return super.canReallocateTo(source, target)
    if (source == target || source == null || target == null) return false
    val sourceIndex = snapshot.visibleIndices[source] ?: return false
    val targetIndex = snapshot.visibleIndices[target] ?: return false
    if (sourceIndex == targetIndex) return false
    val groupKey = groupFor(source)?.key
    return targetIndex in snapshot.dropRange(source, groupKey)
  }

  override fun reallocate(source: TabInfo?, target: TabInfo?) {
    if (!canReallocateTo(source, target)) return
    val sourceInfo = source ?: return
    val targetInfo = target ?: return
    if (!isGroupingActive()) {
      super.reallocate(source, target)
    }
    else {
      reorderTab(sourceInfo, snapshot.visibleIndices.getValue(targetInfo))
    }
    rebuildSnapshot()
  }

  override fun onDragStateChanged(active: Boolean) {
    controller.dragStateChanged(active)
    if (!active) {
      dragCandidate = null
      regroup()
    }
  }

  override fun startDropOver(tabInfo: TabInfo, point: com.intellij.ui.awt.RelativePoint): java.awt.Image {
    controller.previewStateChanged(true)
    dragCandidate = tabInfo
    invalidateGroupCache()
    return super.startDropOver(tabInfo, point)
  }

  override fun resetDropOver(tabInfo: TabInfo) {
    resettingDropTarget = true
    try {
      super.resetDropOver(tabInfo)
    }
    finally {
      resettingDropTarget = false
      dragCandidate = null
      controller.previewStateChanged(false)
      invalidateGroupCache()
      repaint()
    }
  }

  // Resolves the group of a tab that the group cache does not hold, such as a drag source from
  // another window. The memo keeps a ReadAction off every mouse-move event during DnD.
  private fun groupForDirectly(info: TabInfo): TabGroup? =
    tabFiles[info.`object`]?.let(controller::group)

  private fun groupIndexRange(isPinned: Boolean, groupKey: String, excluding: TabInfo? = null): IntRange {
    val tabs = currentTabGroups()
    val excludeIdx = (0 until tabCount).firstOrNull { getTabAt(it) == excluding } ?: -1
    return computeContiguousGroupRange(tabs, isPinned, groupKey, excludeIdx)
  }

  private fun visibleGroupSize(isPinned: Boolean, groupKey: String): Int =
    snapshot.sizes[isPinned to groupKey] ?: 0


  private fun applyTabOrder(reordered: List<TabInfo>) {
    val currentOrder = getVisibleInfos().filter { it !== dropInfo }
    // The order is already correct on most events, so this skips every move.
    if (currentOrder == reordered.filterNot { it.isHidden }) return
    sortTabsTo(reordered)
    rebuildSnapshot()
    tabMoved()
  }

  private fun sortTabsTo(order: List<TabInfo>) {
    val positions = IdentityHashMap<TabInfo, Int>(order.size)
    order.forEachIndexed { index, info -> positions[info] = index }
    sortTabs(compareBy { positions.getValue(it) })
  }

  private fun currentTabGroups(): List<Pair<Boolean, String?>> {
    return snapshot.tabGroups
  }

  internal fun isVisibleGroup(isPinned: Boolean, groupKey: String): Boolean =
    visibleGroupSize(isPinned, groupKey) >= snapshot.minimumGroupSize

  internal fun isGroupingActive(excluding: TabInfo? = null): Boolean {
    return snapshot.isActive(settings.groupByDirectory, excluding)
  }

  override fun setPopupGroup(popupGroup: Supplier<out ActionGroup>, place: String, addNavigationGroup: Boolean): JBTabs =
    super.setPopupGroup(Supplier { popupGroupFor(popupGroup.get()) }, place, addNavigationGroup)

  /** Returns [group] for the tab of the popup. The platform sets that tab before it asks for the group. */
  private fun popupGroupFor(group: ActionGroup): ActionGroup {
    val info = popupInfo
    return if (info != null && collapser.isGroupTab(info)) GroupTabPopupGroup(group) else group
  }

  override fun select(info: TabInfo, requestFocus: Boolean): ActionCallback {
    collapser.expandGroupOf(info)
    return super.select(info, requestFocus)
  }

  // The platform choice compares an index of the visible tabs with an index of all tabs, as a close does.
  // Hidden tabs make them differ, so a collapsed group needs the plain neighbor.
  override fun getToSelectOnRemoveOf(tab: TabInfo): TabInfo? {
    if (!collapser.hasCollapsedGroups) return super.getToSelectOnRemoveOf(tab)
    if (window.isDisposed || selectedInfo != tab) return null
    val visibleInfos = getVisibleInfos()
    return findSelectionNeighbor(visibleInfos, visibleInfos.indexOf(tab))
  }

  /** Returns true when the editor window has a current editor. */
  protected open fun hasWindowSelection(): Boolean = window.selectedComposite != null

  private inner class CollapseHost : TabGroupCollapseHost {
    override val isCollapseEnabled: Boolean get() = settings.collapseGroups && settings.groupByDirectory
    override val isDragging: Boolean get() = controller.isDragging
    override val snapshot: TabGroupingSnapshot get() = this@GroupingJBEditorTabs.snapshot
    override val selectedTab: TabInfo? get() = selectedInfo
    override val hasWindowSelection: Boolean get() = hasWindowSelection()
    override val visibleTabs: List<TabInfo> get() = getVisibleInfos()

    override fun isGroupResolved(info: TabInfo): Boolean = tabFiles[info.`object`]?.let(controller::isResolved) ?: true

    override fun applyOrder(order: List<TabInfo>) = sortTabsTo(order)

    override fun groupChanging(groupTab: TabInfo, members: List<TabInfo>, collapsing: Boolean) =
      collapseAnimation.groupChanging(groupTab, members, collapsing)

    override fun collapseChanged() {
      rebuildSnapshot()
      rearrangeTabsByGroup(rebuildCache = false)
      revalidate()
      repaint()
      collapseAnimation.start()
    }
  }
}

internal class GroupingEditorTabsFactory : EditorTabsFactory {
  override fun create(coroutineScope: CoroutineScope, parentDisposable: Disposable, window: EditorWindow, hostProject: Project): EditorTabs =
    GroupingJBEditorTabs(
      project = hostProject,
      parentDisposable = parentDisposable,
      groupingScope = coroutineScope,
      tabListOptions = createEditorTabListOptions(),
      window = window,
    )
}
