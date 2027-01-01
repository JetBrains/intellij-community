// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplacePutWithAssignment", "ReplaceGetOrSet", "PrivatePropertyName")

package com.intellij.openapi.fileEditor.impl

import com.intellij.codeWithMe.ClientId
import com.intellij.featureStatistics.fusCollectors.FileEditorCollector
import com.intellij.featureStatistics.fusCollectors.FileEditorCollector.EmptyStateCause
import com.intellij.icons.AllIcons
import com.intellij.ide.GeneralSettings
import com.intellij.ide.actions.DistractionFreeModeController
import com.intellij.ide.ui.UISettings
import com.intellij.notebook.editor.BackedVirtualFile
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.impl.InternalUICustomization
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.fileEditor.CompositeTabIconHolderCreator
import com.intellij.openapi.fileEditor.FileEditorComposite
import com.intellij.openapi.fileEditor.FileEditorManagerKeys
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.history.WorkspaceEditorHistory
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.EditorTabPlace
import com.intellij.openapi.fileEditor.workspace.EditorTabPreview
import com.intellij.openapi.fileEditor.workspace.EditorWindowTabPlace
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager
import com.intellij.openapi.fileEditor.workspace.impl.EditorTabKeyImpl
import com.intellij.openapi.fileEditor.workspace.impl.PendingTabEntry
import com.intellij.openapi.fileEditor.workspace.impl.SavedTabOrder
import com.intellij.openapi.fileEditor.workspace.impl.SavedTabPlace
import com.intellij.openapi.fileEditor.workspace.impl.fileEditorManager
import com.intellij.openapi.fileEditor.workspace.impl.refreshTabPresentation
import com.intellij.openapi.options.advanced.AdvancedSettings
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ReadmeShownUsageCollector.README_OPENED_ON_START_TS
import com.intellij.openapi.project.ReadmeShownUsageCollector.logReadmeClosedIn
import com.intellij.openapi.ui.Splitter
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.KeyWithDefaultValue
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.openapi.workspace.LegacyWorkspaceHostApi
import com.intellij.platform.util.coroutines.attachAsChildTo
import com.intellij.platform.util.coroutines.childScope
import com.intellij.ui.ComponentUtil
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.tabs.TabInfo
import com.intellij.ui.tabs.TabsListener
import com.intellij.ui.tabs.impl.JBTabsImpl
import com.intellij.util.PlatformUtils
import com.intellij.util.StartupUiGate
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.ui.EDT
import com.intellij.util.ui.EmptyIcon
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.TestOnly
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.event.MouseEvent
import java.time.Instant
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JSplitPane
import javax.swing.SwingConstants
import javax.swing.SwingUtilities

private val LOG = logger<EditorWindow>()

class EditorWindow internal constructor(
  val owner: EditorsSplitters,
  @JvmField internal val coroutineScope: CoroutineScope,
) {
  @Internal
  @TestOnly
  constructor(workspaceManager: WorkspaceFileEditorManager, coroutineScope: CoroutineScope) :
    this(owner = checkNotNull(workspaceManager.mainSplitters), coroutineScope = coroutineScope)

  @Internal
  companion object {
    @JvmField
    val DATA_KEY: DataKey<EditorWindow> = DataKey.create("editorWindow")

    /** Set only by `SplitAction` and by the split drop of a tab, for the split of a pinned tab. */
    @JvmField
    internal val DRAG_START_PINNED_KEY: Key<Boolean> = Key.create("drag start editor pinned state")

    @JvmStatic
    val tabLimit: Int
      get() {
        if (DistractionFreeModeController.isDistractionFreeModeEnabled()
            && DistractionFreeModeController.getStandardTabPlacement() == UISettings.TABS_NONE) {
          return 1
        }
        else {
          return UISettings.getInstance().editorTabLimit
        }
      }

    /** The pre-close check: the tabs of [composites] that each [EditorTabPreCloseCheck] lets close. One dialog for all. */
    @Internal
    @RequiresEdt
    @JvmStatic
    fun closableTabs(composites: List<EditorComposite>): List<EditorComposite> {
      return if (composites.isEmpty()) emptyList() else EditorTabPreCloseCheck.filterClosableTabs(composites)
    }
  }

  @get:Internal
  val component: JComponent
    get() = tabbedPane.component

  val tabbedPane: EditorTabbedContainer = EditorTabbedContainer(window = this, coroutineScope = coroutineScope)

  val isDisposed: Boolean
    get() = !coroutineScope.isActive

  private val removedTabs = ArrayDeque<RemovedTabInfo>()

  /** The order of the live and the pending tabs of this window. Use it only on the EDT. */
  internal val savedTabOrder: SavedTabOrder = SavedTabOrder()

  /** The pending tabs of this window. The save writes them at their place. Use it only on the EDT. */
  internal val pendingTabs: List<PendingTabEntry>
    get() = savedTabOrder.pendingTabs

  /** The composite that the startup restore selected while the saved current tab was still pending. Use it only on the EDT. */
  internal var startupFallbackSelection: EditorComposite? = null

  val isShowing: Boolean
    get() = component.isShowing

  /**
   * The one way to name this window in an [EditorOpenRequest]. [index] is the index of a new tab.
   * `-1`: the window chooses the index. Do not keep the place: the window can go.
   */
  @Internal
  @JvmOverloads
  fun tabPlace(index: Int = -1): EditorTabPlace = EditorWindowTabPlace(this, index)

  val tabCount: Int
    get() = tabbedPane.tabCount

  fun setForegroundAt(index: Int, color: Color) {
    tabbedPane.tabs.getTabAt(index).setDefaultForeground(color)
  }

  fun setTextAttributes(index: Int, attributes: TextAttributes?) {
    tabbedPane.tabs.getTabAt(index).setDefaultAttributes(attributes)
  }

  fun setAsCurrentWindow(requestFocus: Boolean) {
    owner.setCurrentWindow(window = this, requestFocus = requestFocus)
  }

  val isEmptyVisible: Boolean
    get() = tabbedPane.editorTabs.isEmptyVisible
  val size: Dimension
    get() = component.size

  private fun checkConsistency() {
    LOG.assertTrue(isValid, "EditorWindow not in collection")
  }

  @get:JvmName("isValid")
  internal val isValid: Boolean
    get() = owner.containsWindow(this)

  @Suppress("DEPRECATION")
  @get:Deprecated("Use selectedComposite", ReplaceWith("selectedComposite"), level = DeprecationLevel.ERROR)
  val selectedEditor: EditorWithProviderComposite?
    get() = selectedComposite as EditorWithProviderComposite?

  val selectedComposite: EditorComposite?
    get() = currentCompositeFlow.value

  // used externally
  /**
   * @param ignorePopup if `false` and context a menu is shown currently for some tab,
   * composite for which a menu is invoked will be returned
   */
  @Suppress("MemberVisibilityCanBePrivate", "unused")
  fun getSelectedComposite(ignorePopup: Boolean): EditorComposite? {
    return (if (ignorePopup) tabbedPane.editorTabs.selectedInfo else tabbedPane.editorTabs.targetInfo)?.composite
  }

  /**
   * A file in a context.
   * For example, if a context menu is shown currently for some tab, the composite for which a menu is invoked will be returned
   */
  @Internal
  fun getContextFile(): VirtualFile? = getContextComposite()?.file

  /** The composite of the tab in a context, for example of the tab of a shown context menu. See [getContextFile]. */
  @Internal
  fun getContextComposite(): EditorComposite? = tabbedPane.tabs.targetInfo?.composite

  val allComposites: List<EditorComposite>
    get() = composites().toList()

  fun composites(): Sequence<EditorComposite> = tabbedPane.tabs.tabs.asSequence().map { it.composite }

  @Suppress("DEPRECATION")
  @get:Deprecated("{@link #getAllComposites()}", ReplaceWith("allComposites)"), level = DeprecationLevel.ERROR)
  val editors: Array<EditorWithProviderComposite>
    get() = composites().filterIsInstance<EditorWithProviderComposite>().toList().toTypedArray()

  @Deprecated("Use [fileList]", replaceWith = ReplaceWith("fileList"), level = DeprecationLevel.ERROR)
  val files: Array<VirtualFile>
    get() = files().toList().toTypedArray()

  val fileList: List<VirtualFile>
    get() = files().toList()

  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  internal fun files(): Sequence<VirtualFile> = composites().map { it.file }

  private val _currentCompositeFlow: MutableStateFlow<EditorComposite?> = MutableStateFlow(null)

  @JvmField
  internal val currentCompositeFlow: StateFlow<EditorComposite?> = _currentCompositeFlow.asStateFlow()

  init {
    updateTabsVisibility()

    tabbedPane.tabs.addListener(object : TabsListener {
      override fun selectionChanged(oldSelection: TabInfo?, newSelection: TabInfo?) {
        if (newSelection != null) {
          val newFile = newSelection.composite.file
          if (GeneralSettings.getInstance().isSyncOnFrameActivation) {
            VfsUtil.markDirtyAndRefresh(true, false, false, newFile)
          }
        }

        _currentCompositeFlow.value = newSelection?.composite
      }
    })
  }

  @Internal
  enum class RelativePosition(@JvmField val swingConstant: Int) {
    CENTER(SwingConstants.CENTER),
    UP(SwingConstants.TOP),
    LEFT(SwingConstants.LEFT),
    DOWN(SwingConstants.BOTTOM),
    RIGHT(SwingConstants.RIGHT)
  }

  @Internal
  fun getAdjacentEditors(): Map<RelativePosition, EditorWindow> {
    checkConsistency()
    // can't have more than 4
    val adjacentEditors = HashMap<RelativePosition, EditorWindow>(4)
    val windows = owner.getOrderedWindows()
    windows.remove(this)

    val panelToWindow = HashMap<JComponent, EditorWindow>()
    for (window in windows) {
      panelToWindow.put(window.component, window)
    }

    val relativePoint = if (ApplicationManager.getApplication().isUnitTestMode) {
      RelativePoint(MouseEvent(JLabel(), 0, 0, 0, 0, 0, 0, false))
    }
    else {
      RelativePoint(component.locationOnScreen)
    }
    val point = relativePoint.getPoint(owner)
    val nearestComponent: (Int, Int) -> Component? = { x, y ->
      SwingUtilities.getDeepestComponentAt(owner, x, y)
    }

    fun findAdjacentEditor(startComponent: Component?): EditorWindow? {
      var component = startComponent
      while (component !== owner && component != null) {
        panelToWindow.get(component)?.let {
          return it
        }
        component = component.parent ?: break
      }
      return null
    }

    fun biConsumer(window: EditorWindow?, position: RelativePosition) {
      if (window != null) {
        adjacentEditors.put(position, window)
      }
    }

    // Even if the above/below adjacent editor is shifted a bit to the right from the left edge of the current editor,
    // still try to choose an editor that is visually above/below - shifted nor more than a quarter of editor width.
    val x = point.x + component.width / 4
    // Splitter has width of one pixel - we need to step at least 2 pixels to be over an adjacent editor
    val searchStep = 2
    biConsumer(findAdjacentEditor(nearestComponent(x, point.y - searchStep)), RelativePosition.UP)
    biConsumer(findAdjacentEditor(nearestComponent(x, point.y + component.height + searchStep)), RelativePosition.DOWN)
    biConsumer(findAdjacentEditor(nearestComponent(point.x - searchStep, point.y)), RelativePosition.LEFT)
    biConsumer(findAdjacentEditor(nearestComponent(point.x + component.width + searchStep, point.y)), RelativePosition.RIGHT)
    return adjacentEditors
  }

  @Deprecated("{@link #setSelectedComposite(EditorComposite, boolean)}",
              ReplaceWith("setSelectedComposite(composite, focusEditor)"),
              level = DeprecationLevel.ERROR)
  fun setSelectedEditor(composite: EditorComposite, focusEditor: Boolean) {
    setSelectedComposite(composite = composite, focusEditor = focusEditor)
  }

  /**
   * Selects the first tab of [file] in this window, of any project.
   *
   * Obsolete: a window can hold the tabs of several projects, so a file alone does not name one tab.
   * Use `setSelectedComposite(composite, focusEditor)`.
   */
  @ApiStatus.Obsolete
  fun setSelectedComposite(file: VirtualFile, focusEditor: Boolean) {
    // select a composite in a tabbed pane and then focus on a composite if needed
    for (tab in tabbedPane.tabs.tabs) {
      if (tab.composite.file == file) {
        tabbedPane.tabs.select(tab, focusEditor)
        break
      }
    }
  }

  fun setSelectedComposite(composite: EditorComposite, focusEditor: Boolean) {
    // select a composite in a tabbed pane and then focus on a composite if needed
    for (tab in tabbedPane.tabs.tabs) {
      if (tab.composite === composite) {
        tabbedPane.tabs.select(tab, focusEditor)
        break
      }
    }

    val currentComposite = currentCompositeFlow.value
    if (currentComposite !== composite) {
      LOG.error("$currentComposite is not equal to $composite")
    }
  }

  @ApiStatus.ScheduledForRemoval
  @Deprecated("Use ProjectFileEditorManager.openBlocking with EditorWindow.tabPlace()")
  fun setEditor(@Suppress("DEPRECATION") editor: EditorWithProviderComposite, focusEditor: Boolean) {
    addComposite(
      composite = editor,
      file = editor.file,
      activation = if (focusEditor) EditorTabActivation.FOCUS else EditorTabActivation.SELECT,
      isNewEditor = findTabByComposite(composite = editor) == null,
    )
  }

  /** The index after the selected tab. A new tab of another project goes after the last tab of its own project, else to the end. */
  private fun indexAfterProjectTabs(composite: EditorComposite): Int {
    val tabs = tabbedPane.tabs.tabs
    val selectedTab = tabs.getOrNull(tabbedPane.selectedIndex)
    if (selectedTab == null || selectedTab.composite.project === composite.project) {
      return tabbedPane.selectedIndex + 1
    }
    val lastProjectTab = tabs.indexOfLast { it.composite.project === composite.project }
    return if (lastProjectTab >= 0) lastProjectTab + 1 else tabs.size
  }

  /** Adds the tab of [composite], or shows its open tab. [index] is the index of a new tab. `-1`: the window chooses the index. */
  @RequiresEdt
  internal fun addComposite(
    composite: EditorComposite,
    file: VirtualFile,
    activation: EditorTabActivation,
    isNewEditor: Boolean,
    preview: EditorTabPreview = EditorTabPreview.SETTINGS,
    pin: Boolean = false,
    index: Int = -1,
  ) {
    val isPreviewMode = (isNewEditor || composite.isPreview) && shouldReservePreview(composite.file, activation, preview)
    composite.isPreview = isPreviewMode
    if (isNewEditor) {
      var indexToInsert = index
      if (indexToInsert == -1) {
        if (isPreviewMode) {
          indexToInsert = composites().indexOfLast { it.isPreview }
        }
        if (indexToInsert == -1) {
          val editorTabs = tabbedPane.tabs as? EditorTabs
          indexToInsert = editorTabs?.getPreferredInsertionIndex(file, tabbedPane.selectedIndex, pin)
                          ?: if (UISettings.getInstance().openTabsAtTheEnd) tabbedPane.tabCount else indexAfterProjectTabs(composite)
        }
      }

      val template = AllIcons.FileTypes.Text
      val tab = tabbedPane.insertTab(
        composite = composite,
        icon = EmptyIcon.create(template.iconWidth, template.iconHeight),
        tooltip = null,
        indexToInsert = indexToInsert,
        selectedEditor = composite.selectedEditor,
        parentDisposable = composite,
      ) { CompositeTabIconHolderCreator.getInstance().createTabIconHolder(composite, it) }

      watchForTabActions(composite = composite, tab = tab)

      val initialPinned = file.getUserData(DRAG_START_PINNED_KEY)
      if (initialPinned != null) {
        composite.isPinned = initialPinned
      }
      file.putUserData(DRAG_START_PINNED_KEY, null)

      trimToSize(fileToIgnore = file, transferFocus = false)
    }

    coroutineScope.launch(ModalityState.any().asContextElement()) {
      refreshTabPresentation(composite)
    }

    if (pin) {
      setFilePinned(composite = composite, pinned = true)
    }

    if (activation != EditorTabActivation.BACKGROUND) {
      setCurrentCompositeAndSelectTab(composite)
      if (activation >= EditorTabActivation.FOCUS) {
        // requestFocusInProject moves the focus between windows only in the active project,
        // and the selection flow sets the active project only after the editor loads
        WindowManagerEx.getInstanceEx().setActiveProject(composite.project)
      }

      owner.setCurrentWindow(window = this@EditorWindow)
      // If you invoke action via context menu, then on mouse release we will process focus event,
      // and EditorSplitters.MyFocusWatcher will focus the old editor window.
      // So, we must use doWhenFocusSettlesDown.
      val isHeadless = ApplicationManager.getApplication().isHeadlessEnvironment
      if (isHeadless) {
        owner.setCurrentWindow(window = this@EditorWindow)
      }

      composite.coroutineScope.launch(Dispatchers.UI + ClientId.coroutineContext() + ModalityState.any().asContextElement()) {
        if (!isHeadless) {
          owner.setCurrentWindow(window = this@EditorWindow)
        }

        // transfer focus into editor
        if (activation >= EditorTabActivation.FOCUS) {
          withContext(Dispatchers.Default) {
            composite.waitForAvailable()
            // IJPL-237573
            withContext(Dispatchers.UiWithModelAccess) {
              focusEditorOnComposite(composite = composite, splitters = owner, forceFocus = activation == EditorTabActivation.FORCE_FOCUS)
            }
          }
        }
      }
    }

    updateTabsVisibility()
    owner.updateEmptyStateComponent()
    if (!owner.deferTabLayout) owner.validate()
  }

  internal fun watchForTabActions(composite: EditorComposite, tab: TabInfo) {
    // on unsplit, we transfer composite to another window, so, we launch in the window's scope
    coroutineScope.launch {
      attachAsChildTo(composite.coroutineScope)
      StartupUiGate.awaitEditorsShown()
      composite.selectedEditorWithProvider.collectLatest {
        val tabActions = it?.fileEditor?.tabActions
        withContext(Dispatchers.EDT) { // we cannot use strict dispatcher here, this code update action toolbar which may update lock-requiring actions synchronously
          if (tab.tabPaneActions != tabActions) {
            tab.setTabPaneActions(tabActions)
            if (tab == tabbedPane.editorTabs.selectedInfo) {
              tabbedPane.editorTabs.updateEntryPointToolbar(tabActionGroup = tabActions)
            }
          }
        }
      }
    }
  }

  // we must select tab in the same EDT event (same command) - IdeDocumentHistoryImpl rely on that
  @RequiresEdt
  internal fun setCurrentCompositeAndSelectTab(composite: EditorComposite) {
    tabbedPane.tabs.tabs.find { it.composite == composite }?.let {
      tabbedPane.editorTabs.select(info = it, requestFocus = false)
    }
    _currentCompositeFlow.value = composite
  }

  // we must select tab in the same EDT event (same command) - IdeDocumentHistoryImpl rely on that
  @RequiresEdt
  internal fun setCurrentCompositeAndSelectTab(tab: TabInfo) {
    tabbedPane.editorTabs.select(info = tab, requestFocus = false)
    _currentCompositeFlow.value = tab.composite
  }

  @RequiresEdt
  internal fun selectTabOnStartup(tab: TabInfo, requestFocus: Boolean, windowAdded: suspend () -> Unit) {
    val composite = tab.composite
    tabbedPane.editorTabs.selectTabSilently(tab)
    _currentCompositeFlow.value = composite
    owner.setCurrentWindow(window = this)

    if (requestFocus) {
      composite.coroutineScope.launch {
        // well, we cannot focus if component is not added
        windowAdded()
        // wait for the file editor
        composite.waitForAvailable()
        // In the case of the JetBrains client, the project is opened under a modal dialog, and closing it removes the focus from the editor
        val modalityState = if (PlatformUtils.isJetBrainsClient()) ModalityState.nonModal() else ModalityState.any()
        if (withContext(Dispatchers.UI + modalityState.asContextElement()) {
            focusEditorOnComposite(composite = composite, splitters = owner, toFront = false)
          }) {
          // update frame title only when the first file editor is ready to load (editor is not yet fully loaded at this moment)
          owner.updateFrameTitle()
        }
      }
    }
  }

  /** Opens [virtualFile], or the file of the selected tab, in a new window next to this window, in the project of the selected tab. */
  @JvmOverloads
  @RequiresEdt
  fun split(
    orientation: Int,
    forceSplit: Boolean,
    virtualFile: VirtualFile?,
    focusNew: Boolean,
    fileIsSecondaryComponent: Boolean = true,
    forceFocus: Boolean = false,
  ): EditorWindow? = split(orientation, forceSplit, virtualFile, focusNew, fileIsSecondaryComponent, forceFocus, project = null)

  /**
   * Opens [virtualFile], or the file of the selected tab, in a new window next to this window.
   *
   * [project] is the project that opens the file. When it is `null`, the project of the selected tab opens it.
   * Without a selected tab, the active project of the frame opens it.
   * A window of a workspace holds the tabs of several projects, so give [project] when the file is not the file of the selected tab.
   */
  @RequiresEdt
  fun split(
    orientation: Int,
    forceSplit: Boolean,
    virtualFile: VirtualFile?,
    focusNew: Boolean,
    fileIsSecondaryComponent: Boolean,
    forceFocus: Boolean,
    project: Project?,
  ): EditorWindow? {
    checkConsistency()
    if (tabCount < 1) {
      return null
    }

    if (!forceSplit && inSplitter()) {
      val target = siblings().first()
      val selectedComposite = selectedComposite
      val targetProject = project ?: selectedComposite?.project
      if (virtualFile != null && targetProject != null) {
        targetProject.fileEditorManager.openBlocking(EditorOpenRequest(
          file = virtualFile,
          activation = splitActivation(focus = focusNew, forceFocus = forceFocus, noFocus = EditorTabActivation.SELECT),
          place = target.tabPlace(),
          fileEntry = selectedComposite?.takeIf { it.project === targetProject && it.file == virtualFile }?.currentStateAsFileEntry(),
        ))
      }
      return target
    }

    val selectedComposite = selectedComposite
    val newWindow = createSplitWindow(orientation, fileIsSecondaryComponent) ?: return null

    // open only selected file in the new splitter instead of opening all tabs
    val nextFile = virtualFile ?: selectedComposite!!.file
    // the new window is empty, so the step creates a new composite; a split does not wait for the editors
    val targetProject = project ?: selectedComposite?.project ?: owner.activeProject
    val composite = targetProject.fileEditorManager.openBlocking(EditorOpenRequest(
      file = nextFile,
      activation = splitActivation(focus = focusNew, forceFocus = forceFocus, noFocus = EditorTabActivation.BACKGROUND),
      place = newWindow.tabPlace(),
      pin = getComposite(targetProject, nextFile)?.isPinned ?: false,
      fileEntry = selectedComposite?.takeIf { it.project === targetProject && it.file == nextFile }?.currentStateAsFileEntry(),
      waitForAvailability = false,
    ))
    if (composite === FileEditorComposite.EMPTY) {
      return newWindow
    }
    if (composite is EditorComposite && newWindow.selectedComposite == null) {
      newWindow.setCurrentCompositeAndSelectTab(composite)
    }
    if (!focusNew) {
      LOG.assertTrue(currentCompositeFlow.value == selectedComposite)
      IdeFocusManager.getGlobalInstance().doWhenFocusSettlesDown {
        selectedComposite?.preferredFocusedComponent?.let {
          IdeFocusManager.getGlobalInstance().requestFocus(it, true)
        }
      }
    }
    component.revalidate()
    return newWindow
  }

  /** The Swing part of [split], for [split] and for the right split of `showTab`. `null`: no tab. */
  @RequiresEdt
  internal fun createSplitWindow(orientation: Int, fileIsSecondaryComponent: Boolean): EditorWindow? {
    if (tabCount == 0) {
      return null
    }

    val splitter = createSplitter(isVertical = orientation == JSplitPane.VERTICAL_SPLIT, proportion = 0.5f, minProp = 0.1f, maxProp = 0.9f)
    splitter.putClientProperty(EditorsSplitters.SPLITTER_KEY, true)

    val existingEditor = tabbedPane.component

    val newWindow = EditorWindow(owner = owner, coroutineScope = owner.coroutineScope.childScope("EditorWindow"))
    owner.addWindow(newWindow)

    swapComponents(parent = existingEditor.parent as JPanel, toAdd = splitter, toRemove = existingEditor)
    if (fileIsSecondaryComponent) {
      splitter.firstComponent = existingEditor
      splitter.secondComponent = newWindow.component
    }
    else {
      splitter.firstComponent = newWindow.component
      splitter.secondComponent = existingEditor
    }
    InternalUICustomization.getInstance()?.installEditorBackground(newWindow.component)
    normalizeProportionsIfNeed(existingEditor)
    return newWindow
  }

  private fun normalizeProportionsIfNeed(inputComponent: Container) {
    var component = inputComponent
    if (!AdvancedSettings.getBoolean("editor.normalize.splits")) {
      return
    }

    var isVertical = when {
      component is Splitter -> component.isVertical
      component.components.firstOrNull() is Splitter -> (component.components.first() as Splitter).isVertical
      else -> null
    }

    val hierarchyStack = LinkedHashMap<Splitter, Boolean>()
    while (component !== owner.treeComponent) {
      val parent = component.parent
      if (parent is Splitter) {
        if (isVertical === null) {
          // stack orientation (row or column) is not yet defined
          isVertical = parent.isVertical
        }
        else if (isVertical != parent.isVertical) {
          break
        }
        hierarchyStack.put(parent, parent.firstComponent === component)
      }
      component = parent ?: break
    }

    var i = 0
    for ((key, value) in hierarchyStack) {
      key.proportion = if (value) 1 - 1f / (2 + i) else 1f / (2 + i)
      i++
    }
  }

  @Deprecated("Use getSiblings()", ReplaceWith("getSiblings()"))
  fun findSiblings(): Array<EditorWindow> = siblings().toList().toTypedArray()

  @JvmName("getSiblings")
  internal fun getSiblings(): List<EditorWindow> = siblings().toList()

  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  internal fun siblings(): Sequence<EditorWindow> {
    checkConsistency()
    val splitter = (component.parent as? Splitter) ?: return emptySequence()
    return owner.windows().filter { it != this@EditorWindow && SwingUtilities.isDescendingFrom(it.component, splitter) }
  }

  fun requestFocus(forced: Boolean) {
    IdeFocusManager.getGlobalInstance().requestFocus(tabbedPane.editorTabs.component, forced)
  }

  fun toFront() {
    UIUtil.toFront(ComponentUtil.getWindow(tabbedPane.component))
  }

  internal fun updateTabsVisibility(uiSettings: UISettings = UISettings.getInstance()) {
    tabbedPane.editorTabs.isHideTabs = (owner.isFloating && tabCount == 1 && owner.isSingletonEditorInWindow) ||
                                       uiSettings.editorTabPlacement == UISettings.TABS_NONE ||
                                       (uiSettings.presentationMode && !Registry.`is`("ide.editor.tabs.visible.in.presentation.mode"))
  }

  /**
   * Closes each tab of this window, except the tabs of [selectedFile] and the pinned tabs. No pre-close check runs.
   * Use `closeTabs` with [EditorClosePurpose.PROGRAM].
   */
  @ApiStatus.Obsolete
  fun closeAllExcept(selectedFile: VirtualFile?) {
    closeTabs(composites().filter { it.file != selectedFile && !it.isPinned }.toList(), EditorClosePurpose.PROGRAM)
  }

  internal fun dispose() {
    coroutineScope.cancel()
    owner.removeWindow(this)
  }

  internal fun hasClosedTabs(): Boolean = !removedTabs.isEmpty()

  @RequiresEdt
  internal fun forgetClosedTabsOf(classLoaders: Collection<ClassLoader>) {
    removedTabs.removeAll { it.isLoadedBy(classLoaders) }
  }

  /** Removes the closed tabs of [project] from the closed-tab history. */
  @RequiresEdt
  internal fun forgetClosedTabsOf(project: Project) {
    removedTabs.removeAll { it.project === project }
  }

  @RequiresEdt
  internal fun restoreClosedTab() {
    // the entries of a disposed project are dropped
    var info = removedTabs.removeLastOrNull() ?: return
    while (info.project.isDisposed) {
      info = removedTabs.removeLastOrNull() ?: return
    }
    val file = info.restoreFile() ?: return
    info.project.fileEditorManager.openBlocking(EditorOpenRequest(
      file = file,
      activation = EditorTabActivation.FOCUS,
      place = tabPlace(info.index),
      pin = info.pinned,
      waitForAvailability = false,
    ))
  }

  /**
   * Closes the tabs of [composites] in this window. With [EditorClosePurpose.USER] one pre-close check runs for the tabs,
   * and a refused tab stays open. With [EditorClosePurpose.REOPEN] `CLOSING_TO_REOPEN` is on each file
   * during the close. An empty window leaves its splitter, unless [keepEmptyWindow] is set. `false`: a check kept a tab.
   *
   * @param transferFocus whether the next selected tab takes the focus when the closed tab has it
   */
  @Internal
  @RequiresEdt
  @JvmOverloads
  fun closeTabs(
    composites: Collection<EditorComposite>,
    purpose: EditorClosePurpose,
    keepEmptyWindow: Boolean = false,
    transferFocus: Boolean = true,
  ): Boolean {
    val shown = composites.filter { findTabByComposite(it) != null }
    if (shown.isEmpty()) {
      return true
    }
    val closable = (if (purpose == EditorClosePurpose.USER) closableTabs(shown) else shown).toHashSet()
    if (closable.isEmpty()) {
      return false
    }
    val closableFiles = shown.filter { it in closable }.mapTo(LinkedHashSet()) { it.file }
    val reopen = purpose == EditorClosePurpose.REOPEN
    if (reopen) {
      for (file in closableFiles) {
        file.putUserData(FileEditorManagerKeys.CLOSING_TO_REOPEN, true)
      }
    }
    try {
      for (composite in shown) {
        // a close of an earlier tab can close this tab too
        if (composite in closable && findTabByComposite(composite) != null) {
          closeFile(file = composite.file, composite = composite, disposeIfNeeded = !keepEmptyWindow, transferFocus = transferFocus)
        }
      }
    }
    finally {
      if (reopen) {
        for (file in closableFiles) {
          file.putUserData(FileEditorManagerKeys.CLOSING_TO_REOPEN, null)
        }
      }
    }
    return closable.size == shown.toSet().size
  }

  /**
   * Closes the first tab of [file] in this window, of any project, with no pre-close check.
   *
   * Obsolete: a window can hold the tabs of several projects, so a file alone does not name one tab.
   * Use `closeTabs`.
   *
   * @param transferFocus whether the next selected tab takes the focus when the closed tab has it
   */
  @ApiStatus.Obsolete
  fun closeFile(file: VirtualFile, disposeIfNeeded: Boolean = true, transferFocus: Boolean = true) {
    val composite = getComposite(file) ?: return
    closeTabs(listOf(composite), EditorClosePurpose.PROGRAM, keepEmptyWindow = !disposeIfNeeded, transferFocus = transferFocus)
  }

  /**
   * Closes the first tab of [file] in this window, of any project, with no pre-close check.
   *
   * Obsolete: a window can hold the tabs of several projects, so a file alone does not name one tab.
   * Use `closeTabs`.
   */
  @ApiStatus.Obsolete
  @JvmOverloads
  fun closeFile(file: VirtualFile, disposeIfNeeded: Boolean = true) {
    val composite = getComposite(file) ?: return
    closeTabs(listOf(composite), EditorClosePurpose.PROGRAM, keepEmptyWindow = !disposeIfNeeded)
  }

  /**
   * Removes the tab of [composite] from this window and keeps the composite alive.
   *
   * No file-closed event is sent, and the tab is not recorded for "Reopen Closed Tab".
   * The caller must add the composite to a window again, or dispose it.
   * The tab gets a new key when it enters a window by `setTabs`.
   * Returns the removed tab, or `null` when the composite is not in this window.
   */
  @RequiresEdt
  @Internal
  fun detachComposite(composite: EditorComposite): TabInfo? {
    val tab = findTabByComposite(composite) ?: return null
    val editorTabs = tabbedPane.editorTabs
    editorTabs.removeTab(tab)
    // setTabs adds the listener again when the tab returns to a window
    tab.changeSupport.removePropertyChangeListener(editorTabs)
    return tab
  }

  /** The close of one tab of [closeTabs], with no check. */
  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  internal fun closeFile(file: VirtualFile, composite: EditorComposite, disposeIfNeeded: Boolean = true, transferFocus: Boolean = true) {
    runBulkTabChange(owner) {
      val workspaceManager = owner.workspaceManager
      try {
        workspaceManager.tabUiPublisher?.beforeTabClosed(composite)
        val componentIndex = findComponentIndex(composite)
        val editorTabs = tabbedPane.editorTabs
        // composite could close itself on decomposition
        if (componentIndex >= 0) {
          removedTabs.addLast(RemovedTabInfo(file, composite.project, index = componentIndex, pinned = composite.isPinned))
          if (removedTabs.size >= tabLimit) {
            removedTabs.removeFirst()
          }

          val info = editorTabs.getTabAt(componentIndex)
          if (isDisposed || !composite.project.isOpen) {
            editorTabs.removeTabWithoutChangingSelection(info)
          }
          else {
            val toSelect = getTabToSelect(tabBeingClosed = info, fileBeingClosed = file, componentIndex = componentIndex)
            editorTabs.removeTab(info = info, forcedSelectionTransfer = toSelect, transferFocus = transferFocus)
          }
          workspaceManager.releaseComposite(composite)
        }

        if (!(disposeIfNeeded && removeIfEmpty(cause = EmptyStateCause.ALL_TABS_CLOSED))) {
          component.revalidate()
        }

        if (editorTabs.selectedInfo == null) {
          // selection event is not fired
          _currentCompositeFlow.value = null
        }
      }
      finally {
        val openedTs = file.getUserData(README_OPENED_ON_START_TS)
        if (openedTs != null) {
          file.putUserData(README_OPENED_ON_START_TS, null)
          val wasOpenedMillis = Instant.now().toEpochMilli() - openedTs.toEpochMilli()
          logReadmeClosedIn(wasOpenedMillis)
        }

        owner.removeSelectionRecord(composite, this)
        workspaceManager.tabUiPublisher?.tabClosed(composite)
        owner.afterFileClosed(file)
      }
    }
  }

  internal fun getTabToSelect(
    tabBeingClosed: TabInfo,
    fileBeingClosed: VirtualFile,
    componentIndex: Int,
  ): TabInfo? {
    val previousSelection = tabBeingClosed.previousSelection
    if (previousSelection != null) {
      // the WeakReference might reference an already closed tab
      if (tabbedPane.editorTabs.getVisibleInfos().contains(previousSelection)) {
        return previousSelection
      }
    }

    val indexToSelect = computeIndexToSelect(fileBeingClosed = fileBeingClosed, fileIndex = componentIndex)
    val editorTabs = tabbedPane.editorTabs
    return if (indexToSelect >= 0 && indexToSelect < editorTabs.tabCount) editorTabs.getTabAt(indexToSelect) else null
  }

  /**
   * Removes this window from its splitter when it holds no tab, and reports the empty state.
   *
   * The check and the removal run in one EDT call, so no other event can add a tab in between.
   *
   * @return whether the window was empty
   */
  @RequiresEdt
  internal fun removeIfEmpty(cause: EmptyStateCause): Boolean {
    if (tabCount != 0) {
      return false
    }
    val isRemoved = inSplitter()
    removeFromSplitter()
    when {
      // the current window of the splitters is the sibling now
      isRemoved -> owner.currentWindow?.takePendingTabsOf(this)
      // an empty detached window closes
      !owner.isMainTree -> owner.workspaceManager.mainSplitters?.currentWindow?.takePendingTabsOf(this)
    }
    logEmptyStateIfMainSplitter(cause)
    return true
  }

  /** Appends the pending tabs of [window], which leaves its splitters, at the end of the saved tabs of this window. */
  @RequiresEdt
  private fun takePendingTabsOf(window: EditorWindow) {
    if (window === this || window.pendingTabs.isEmpty()) {
      return
    }
    savedTabOrder.replace(savedTabOrder.places(tabbedPane.tabs.tabs) + window.pendingTabs.map { SavedTabPlace.Pending(it) })
    window.savedTabOrder.clear()
  }

  // the statistics event takes a project, and the empty state belongs to the frame of the host project
  @OptIn(LegacyWorkspaceHostApi::class)
  private fun logEmptyStateIfMainSplitter(cause: EmptyStateCause) {
    require(tabCount == 0) { "Tab count expected to be zero" }
    if (EditorEmptyTextPainter.isEnabled() && owner.isMainTree && component.parent === owner) {
      FileEditorCollector.logEditorEmptyState(owner.workspace.hostProject, cause)
    }
  }

  fun removeFromSplitter() {
    if (!inSplitter()) {
      return
    }

    if (owner.currentWindow.let { it == this || it == null }) {
      owner.setCurrentWindow(window = siblings().firstOrNull(), requestFocus = true)
    }

    val splitter = component.parent as Splitter
    val otherComponent = splitter.getOtherComponent(component)

    when (val parent = splitter.parent) {
      is Splitter -> {
        if (parent.firstComponent === splitter) {
          parent.firstComponent = otherComponent
        }
        else {
          parent.secondComponent = otherComponent
        }
        normalizeProportionsIfNeed(owner.currentWindow!!.component)
      }
      is EditorsSplitters -> {
        val currentFocusComponent = IdeFocusManager.getGlobalInstance().getFocusedDescendantFor(parent)
        parent.clearEditorComponent()
        parent.addEditorComponent(otherComponent)
        parent.revalidate()
        currentFocusComponent?.requestFocusInWindow()
      }
      else -> LOG.error("Unknown container: $parent")
    }
    dispose()
  }

  internal fun computeIndexToSelect(fileBeingClosed: VirtualFile, fileIndex: Int): Int {
    val currentlySelectedIndex = tabbedPane.selectedIndex
    if (currentlySelectedIndex != fileIndex) {
      // if the file being closed is not currently selected, keep the currently selected file open
      return currentlySelectedIndex
    }

    val uiSettings = UISettings.getInstance()
    val tabs = tabbedPane.editorTabs.tabs
    val projectBeingClosed = tabs.getOrNull(fileIndex)?.editorTabKeyImpl?.composite?.project
    // the last tab of a project gives the selection to the file of the member that was active last
    val lastTabOfItsProject = projectBeingClosed != null &&
                              tabs.withIndex().none { (index, tab) -> index != fileIndex && tab.editorTabKeyImpl?.composite?.project === projectBeingClosed }
    if (uiSettings.state.activeMruEditorOnClose || lastTabOfItsProject) {
      // try to open last visited file of any project
      val history = historyOrder()
      for (index in history.indices.reversed()) {
        val (histProject, histFile) = history.get(index)
        if (histFile == fileBeingClosed && (projectBeingClosed == null || histProject === projectBeingClosed)) {
          continue
        }

        val histFileIndex = findComponentIndex(getComposite(histProject, histFile) ?: continue)
        if (histFileIndex >= 0) {
          // if the file being closed is located before the hist file, then after closing, the index of the histFile will be shifted by -1
          return histFileIndex
        }
      }
    }
    else if (uiSettings.activeRightEditorOnClose && fileIndex + 1 < tabbedPane.tabCount) {
      return fileIndex + 1
    }

    // by default, select the previous neighbor
    return if (fileIndex > 0) fileIndex - 1 else -1
  }

  fun changeOrientation() {
    checkConsistency()
    val parent = component.parent
    if (parent is Splitter) {
      parent.orientation = !parent.orientation
    }
  }

  @JvmName("unsplit")
  internal fun unsplit(setCurrent: Boolean) {
    checkConsistency()
    val splitter = component.parent as? Splitter ?: return
    val siblingWindows = owner.windows().filter { it != this@EditorWindow && SwingUtilities.isDescendingFrom(it.component, splitter) }.toList()

    // selected editors will be added first
    var compositeToSelect = selectedComposite ?: siblingWindows.firstNotNullOfOrNull { eachSibling -> eachSibling.selectedComposite }

    // we'll select and focus on a single editor in the end
    val editorTabLimit = UISettings.getInstance().state.editorTabLimit
    for (siblingWindow in siblingWindows) {
      for (siblingComposite in siblingWindow.composites().toList()) {
        if (compositeToSelect == null) {
          compositeToSelect = siblingComposite
        }
        if (tabbedPane.tabs.tabs.firstOrNull { it.composite.file == siblingComposite.file } == null && tabCount < editorTabLimit) {
          addComposite(
            composite = siblingComposite,
            file = siblingComposite.file,
            activation = EditorTabActivation.BACKGROUND,
            isNewEditor = true,
          )
        }
        else {
          owner.workspaceManager.releaseComposite(siblingComposite)
        }
      }
      takePendingTabsOf(siblingWindow)
      siblingWindow.dispose()
    }

    val parent = splitter.parent as JPanel
    swapComponents(parent = parent, toAdd = tabbedPane.component, toRemove = splitter)
    parent.revalidate()

    if (compositeToSelect != null) {
      setSelectedComposite(composite = compositeToSelect, focusEditor = true)
    }
    if (setCurrent) {
      owner.setCurrentWindow(window = this, requestFocus = false)
    }
    normalizeProportionsIfNeed(component)
  }

  fun unsplitAll() {
    checkConsistency()
    while (inSplitter()) {
      unsplit(setCurrent = true)
    }
  }

  fun inSplitter(): Boolean {
    checkConsistency()
    return component.parent is Splitter
  }

  val selectedFile: VirtualFile?
    get() {
      checkConsistency()
      return selectedComposite?.file
    }

  @Suppress("DEPRECATION")
  @Deprecated("Use {@link #getComposite(VirtualFile)}", ReplaceWith("getComposite(file)"))
  fun findFileComposite(file: VirtualFile): EditorWithProviderComposite? = getComposite(file) as EditorWithProviderComposite?

  /**
   * Finds the first tab of [inputFile] in this window, of any project.
   *
   * Obsolete: a window can hold the tabs of several projects, so a file alone does not name one tab.
   * Use `getComposite(project, file)`.
   */
  @ApiStatus.Obsolete
  fun getComposite(inputFile: VirtualFile): EditorComposite? =
    tabbedPane.tabs.tabs.firstOrNull { it.composite.file == inputFile }?.composite

  /**
   * The composite of [file] of [project] in this window, or `null`.
   */
  fun getComposite(project: Project, file: VirtualFile): EditorComposite? = findTabByFile(project, file)?.composite

  /**
   * Finds the first tab of [inputFile] in this window, of any project.
   *
   * Obsolete: a window can hold the tabs of several projects, so a file alone does not name one tab.
   * Use `findCompositeAndTab(project, file)`.
   */
  @ApiStatus.Obsolete
  fun findCompositeAndTab(inputFile: VirtualFile): Pair<EditorComposite, TabInfo>? {
    val file = (inputFile as? BackedVirtualFile)?.originFile ?: inputFile
    for (tab in tabbedPane.tabs.tabs) {
      val composite = tab.composite
      if (composite.file == file) {
        return composite to tab
      }
    }
    return null
  }

  /**
   * The composite and the tab of [file] of [project]. A backed file matches its origin.
   */
  @Internal
  fun findCompositeAndTab(project: Project, file: VirtualFile): Pair<EditorComposite, TabInfo>? {
    val originFile = (file as? BackedVirtualFile)?.originFile ?: file
    for (tab in tabbedPane.tabs.tabs) {
      val composite = tab.composite
      if (composite.file == originFile && composite.project == project) {
        return composite to tab
      }
    }
    return null
  }

  private fun findComponentIndex(composite: EditorComposite): Int =
    tabbedPane.tabs.tabs.indexOfFirst { it.component === composite.component }

  internal fun findTabByComposite(composite: EditorComposite): TabInfo? = tabbedPane.tabs.tabs.firstOrNull { it.composite === composite }

  internal fun findTabByFile(project: Project, file: VirtualFile): TabInfo? =
    tabbedPane.tabs.tabs.firstOrNull { it.composite.file == file && it.composite.project == project }

  /**
   * Finds the first tab of [file] in this window, of any project.
   *
   * Obsolete: a window can hold the tabs of several projects, so a file alone does not name one tab.
   * Use `getComposite(project, file) != null`.
   */
  @ApiStatus.Obsolete
  fun isFileOpen(file: VirtualFile): Boolean = getComposite(file) != null

  /**
   * Finds the first tab of [file] in this window, of any project.
   *
   * Obsolete: a window can hold the tabs of several projects, so a file alone does not name one tab.
   * Use `EditorTabKey.isPinned`, or `getComposite(project, file)?.isPinned`.
   */
  @ApiStatus.Obsolete
  fun isFilePinned(file: VirtualFile): Boolean {
    return requireNotNull(getComposite(file)) { "file is not open: $file" }.isPinned
  }

  /**
   * Finds the first tab of [file] in this window, of any project.
   *
   * Obsolete: a window can hold the tabs of several projects, so a file alone does not name one tab.
   * Use `EditorTabKey.setPinned`, or `WorkspaceFileEditorManager.setTabPinned`.
   */
  @ApiStatus.Obsolete
  fun setFilePinned(file: VirtualFile, pinned: Boolean) {
    setFilePinned(composite = requireNotNull(getComposite(file)) { "file is not open: $file" }, pinned = pinned)
  }

  internal fun setFilePinned(composite: EditorComposite, pinned: Boolean) {
    val wasPinned = composite.isPinned
    composite.isPinned = pinned
    if (pinned && composite.isPreview) {
      composite.isPreview = false
      owner.coroutineScope.launch(ModalityState.any().asContextElement()) {
        refreshTabPresentation(composite)
      }
    }
    if (wasPinned != pinned && EDT.isCurrentThreadEdt()) {
      owner.workspaceManager.pinStateChanged(composite)
      (tabbedPane.tabs as? JBTabsImpl)?.doLayout()
      (tabbedPane.tabs as? EditorTabs)?.tabsChanged()
    }
  }

  fun trimToSize(fileToIgnore: VirtualFile?, transferFocus: Boolean) {
    if (!isDisposed) {
      doTrimSize(
        fileToIgnore = fileToIgnore,
        closeNonModifiedFilesFirst = UISettings.getInstance().state.closeNonModifiedFilesFirst,
        transferFocus = transferFocus,
      )
    }
  }

  private fun doTrimSize(fileToIgnore: VirtualFile?, closeNonModifiedFilesFirst: Boolean, transferFocus: Boolean) {
    val selectedComposite = selectedComposite

    val alreadyClosedComposite = if (selectedComposite != null && shouldCloseSelected(selectedComposite, fileToIgnore)) {
      closeTabs(listOf(selectedComposite), EditorClosePurpose.PROGRAM, transferFocus = transferFocus)
      selectedComposite
    }
    else {
      null
    }

    // close all preview tabs
    val previewComposites = composites().filter { it.isPreview && it.file != fileToIgnore }.toList()
    closeTabs(previewComposites, EditorClosePurpose.PROGRAM, transferFocus = transferFocus)

    val limit = tabLimit
    fun isUnderLimit(): Boolean = (tabbedPane.tabCount - tabsExcludedFromLimitCount()) <= limit || tabbedPane.tabCount == 0 || !isAnyTabClosable(fileToIgnore)

    if (isUnderLimit()) {
      return
    }

    val closingOrder = getTabClosingOrder(closeNonModifiedFilesFirst)
    for (composite in closingOrder) {
      if (isUnderLimit()) {
        return
      }

      if (composite !== alreadyClosedComposite && tabCanBeClosed(composite, fileToIgnore)) {
        closeTabs(listOf(composite), EditorClosePurpose.PROGRAM, transferFocus = transferFocus)
      }
    }
  }

  /** The tabs of this window in the order of the tab limit: the first one closes first. The selected tab is the last one. */
  private fun getTabClosingOrder(closeNonModifiedFilesFirst: Boolean): MutableSet<EditorComposite> {
    val allComposites = composites().toList()
    val histComposites = historyOrder().mapNotNull { (project, file) -> getComposite(project, file) }
    val closingOrder = LinkedHashSet<EditorComposite>()

    // first, we search for tabs not in history
    for (composite in allComposites) {
      if (!histComposites.contains(composite)) {
        closingOrder.add(composite)
      }
    }
    if (closeNonModifiedFilesFirst) {
      // Search in history
      for (composite in histComposites) {
        if (!isChanged(composite)) {
          // we found a non-modified file
          closingOrder.add(composite)
        }
      }

      // Search in tabbed pane
      for (composite in allComposites) {
        if (!isChanged(composite)) {
          // we found a non-modified file
          closingOrder.add(composite)
        }
      }
    }

    // If it's not enough to close non-modified files only, try all other files.
    // Search in history from less frequently used.
    closingOrder.addAll(histComposites)

    // finally, close tabs by their order
    closingOrder.addAll(allComposites)
    val selectedComposite = selectedComposite
    // selected should be closed last
    if (selectedComposite != null) {
      closingOrder.remove(selectedComposite)
      closingOrder.add(selectedComposite)
    }
    return closingOrder
  }

  /**
   * The recent files of the workspace, oldest first, as pairs of the project and the file. With no workspace, the
   * recent files of the projects of the tabs.
   */
  private fun historyOrder(): List<kotlin.Pair<Project, VirtualFile>> {
    return owner.workspace.service<WorkspaceEditorHistory>().entries().map { it.project to it.file }
  }

  private fun isChanged(composite: EditorComposite): Boolean = FileEditorManagerEx.getInstanceEx(composite.project).isChanged(composite)

  private fun shouldCloseSelected(composite: EditorComposite, fileToIgnore: VirtualFile?): Boolean {
    if (!UISettings.getInstance().reuseNotModifiedTabs) {
      return false
    }

    if (!composite.project.isInitialized || composite.isPinned || composite.file == fileToIgnore) {
      return false
    }

    // don't check focus in unit test mode
    if (!ApplicationManager.getApplication().isUnitTestMode) {
      val owner = IdeFocusManager.getGlobalInstance().focusOwner
      if (owner == null) {
        return false
      }
      val component = composite.selectedEditor?.component
      if (component == null || !SwingUtilities.isDescendingFrom(owner, component)) {
        return false
      }
    }
    return !isChanged(composite)
  }

  private fun isAnyTabClosable(fileToIgnore: VirtualFile?): Boolean {
    return tabbedPane.tabs.tabs.asReversed().any { tabCanBeClosed(it.composite, fileToIgnore) }
  }

  private fun tabCanBeClosed(composite: EditorComposite, fileToIgnore: VirtualFile?): Boolean {
    val file = composite.file
    if (file is BackedVirtualFile && file.originFile == fileToIgnore) {
      return false
    }
    return findTabByComposite(composite) != null && file != fileToIgnore && !composite.isPinned &&
           EditorAutoClosingHandler.isClosingAllowed(composite)
  }

  private fun tabsExcludedFromLimitCount(): Int {
    return tabbedPane.tabs.tabs.count { !EditorAutoClosingHandler.isClosingAllowed(it.composite) }
  }

  override fun toString(): String {
    if (EDT.isCurrentThreadEdt()) {
      return "EditorWindow(files=${composites().joinToString { it.file.path }})"
    }
    else {
      return super.toString()
    }
  }
}

private fun shouldReservePreview(file: VirtualFile, activation: EditorTabActivation, preview: EditorTabPreview): Boolean {
  return when {
    FileEditorManagerKeys.FORBID_PREVIEW_TAB.get(file, false) -> false
    preview == EditorTabPreview.FORCED_PREVIEW -> true
    !UISettings.getInstance().openInPreviewTabIfPossible -> false
    preview == EditorTabPreview.PREVIEW -> true
    activation != EditorTabActivation.SELECT -> false
    else -> {
      val focusOwner = IdeFocusManager.getGlobalInstance().focusOwner ?: return false
      hasClientPropertyInHierarchy(focusOwner, FileEditorManagerKeys.OPEN_IN_PREVIEW_TAB)
    }
  }
}

/** The activation of the tab of a split. [noFocus] is the activation with no focus. */
private fun splitActivation(focus: Boolean, forceFocus: Boolean, noFocus: EditorTabActivation): EditorTabActivation {
  return when {
    !focus -> noFocus
    forceFocus -> EditorTabActivation.FORCE_FOCUS
    else -> EditorTabActivation.FOCUS
  }
}

private fun hasClientPropertyInHierarchy(owner: Component, @Suppress("SameParameterValue") propertyKey: Key<Boolean>): Boolean {
  var component = owner
  while (true) {
    if (component is JComponent && component.getClientProperty(propertyKey) == true) {
      return true
    }

    component = component.parent ?: break
  }
  return false
}

private fun swapComponents(parent: JPanel, toAdd: JComponent, toRemove: JComponent) {
  if (parent is Splitter) {
    if (parent.firstComponent === toRemove) {
      parent.firstComponent = toAdd
    }
    else {
      check(parent.secondComponent === toRemove)
      parent.secondComponent = toAdd
    }
  }
  else {
    check(parent is EditorsSplitters)
    parent.remove(toRemove)
    parent.addEditorComponent(toAdd)
  }
}

internal val TabInfo.composite: EditorComposite
  get() = (component as EditorCompositePanel).composite

/** The key of an editor tab. `null` for a tab that is not an editor tab. */
internal val TabInfo.editorTabKeyImpl: EditorTabKeyImpl?
  get() = `object` as? EditorTabKeyImpl

/**
 * Removes the closed tabs of the [classLoaders] from the closed-tab history of each editor window of the tree of the
 * [project]. A closed tab belongs to a class loader when the class of its file or of its file system comes from that
 * class loader.
 */
@RequiresEdt
internal fun forgetClosedTabsOf(project: Project, classLoaders: Collection<ClassLoader>) {
  val allSplitters = workspaceFileEditorManagerOrNull(project)?.getAllSplitters()
                     ?: (FileEditorManagerEx.getInstanceExIfCreated(project) as? FileEditorManagerImpl)?.getAllSplitters()
                     ?: return
  for (splitters in allSplitters) {
    for (window in splitters.windows()) {
      window.forgetClosedTabsOf(classLoaders)
    }
    splitters.currentWindow?.forgetClosedTabsOf(classLoaders)
  }
}

private data class RemovedTabInfo(
  private val file: VirtualFile,
  val project: Project,
  val index: Int,
  val pinned: Boolean,
) {
  fun restoreFile(): VirtualFile? {
    if (file.isValid) {
      return file
    }
    return VirtualFileManager.getInstance().findFileByUrl(file.url)
  }

  fun isLoadedBy(classLoaders: Collection<ClassLoader>): Boolean {
    return file.javaClass.classLoader in classLoaders || file.fileSystem.javaClass.classLoader in classLoaders
  }
}
