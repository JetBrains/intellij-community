// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.fileEditor.FileEditorComposite
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.EditorsSplitters
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.impl.isSingletonDockWindow
import com.intellij.openapi.fileEditor.impl.runBulkTabChange
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.EditorCloseRequest
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.EditorTabPlace
import com.intellij.openapi.fileEditor.workspace.EditorWindowTabPlace
import com.intellij.openapi.options.advanced.AdvancedSettings
import com.intellij.openapi.ui.Splitter
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.openapi.workspace.workspace
import com.intellij.platform.fileEditor.FileEntry
import com.intellij.ui.docking.DockManager
import com.intellij.ui.docking.impl.DockManagerImpl
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.containers.sequenceOfNotNull
import kotlinx.coroutines.CoroutineScope
import javax.swing.JSplitPane
import javax.swing.SwingUtilities

/** The window of an open at the [EditorTabPlace.Default] place. */
@RequiresEdt
internal fun ProjectEditorTree.windowToOpen(request: EditorOpenRequest): EditorWindow {
  val forceUseActiveSplitter = !AdvancedSettings.getBoolean(FileEditorManagerImpl.EDITOR_OPEN_INACTIVE_SPLITTER)
  val existingWindow = when {
    forceUseActiveSplitter -> getActiveSplitterSync().currentWindow
    request.reuseOpen -> findWindowInAllSplitters(request.file)
    else -> null
  }
  if (existingWindow != null && !isSingletonDockWindow(existingWindow)) {
    return existingWindow
  }
  return manager.getOrCreateCurrentWindow(request.file)
}

/**
 * The EDT step of an open. It chooses the window, looks up the tab by [project] and the file, and calls [createComposite]
 * at most one time, only for a new tab, with the scope of the splitters of the chosen window. `null`: no composite.
 */
@RequiresEdt
internal fun ProjectEditorTree.showTab(
  project: Project,
  request: EditorOpenRequest,
  createComposite: (tree: CoroutineScope, fileEntry: FileEntry?) -> EditorComposite?,
): EditorComposite? {
  when (val place = request.place) {
    is EditorWindowTabPlace -> {
      if (!place.window.isDisposed) {
        return showTabInWindow(project, place.window, place.index, request, createComposite)
      }
    }
    is EditorTabPlace.NewWindow -> return showTabInNewWindow(project, place, request, createComposite)
    EditorTabPlace.RightSplit -> {
      rightSplitTargetOf(project, request.file)?.let { return showTabInWindow(project, it, -1, request, createComposite) }
      val source = splitters.currentWindow
      if (source != null && FileEditorManagerImpl.canOpenInSplit(project.fileEditorManager, request.file, allowSplitCopy = false)) {
        source.createSplitWindow(JSplitPane.HORIZONTAL_SPLIT, fileIsSecondaryComponent = true)?.let {
          return showTabInSplitWindow(project, source, it, request, createComposite)
        }
      }
    }
    EditorTabPlace.Default -> {}
  }
  return showTabInWindow(project, windowToOpen(project.fileEditorManager, request), -1, request, createComposite)
}

/**
 * The steps of an open in [window] after the choice of the window: the forbidden split, the lookup, the promise, the mount, the selection.
 * [index] is the index of a new tab. `-1`: the window chooses the index.
 */
@RequiresEdt
private fun ProjectEditorTree.showTabInWindow(
  project: Project,
  window: EditorWindow,
  index: Int,
  request: EditorOpenRequest,
  createComposite: (tree: CoroutineScope, fileEntry: FileEntry?) -> EditorComposite?,
): EditorComposite? {
  val file = request.file
  if (FileEditorManagerImpl.forbidSplitFor(file) && window.getComposite(project, file) == null) {
    closeTabsOf(project, EditorCloseRequest.File(file, EditorClosePurpose.PROGRAM, moveFocus = true))
  }
  return runBulkTabChange(window.owner) {
    val existing = window.composites().firstOrNull { it.project === project && it.file == file }
    val composite = existing ?: createComposite(window.owner.coroutineScope, request.fileEntry) ?: return null
    val isNewEditor = existing == null
    try {
      window.addComposite(
        composite = composite,
        file = composite.file,
        activation = request.activation,
        isNewEditor = isNewEditor,
        preview = request.preview,
        pin = request.pin,
        index = index,
      )
    }
    catch (e: Throwable) {
      if (isNewEditor && window.findTabByComposite(composite) != null) {
        window.closeTabs(listOf(composite), EditorClosePurpose.PROGRAM)
      }
      throw e
    }
    if (request.activation >= EditorTabActivation.FOCUS) {
      // a frame with guests shows the editors of one project at a time, see FrameEditorArea
      WindowManagerEx.getInstanceEx().setActiveProject(project)
    }
    if (!isNewEditor && request.fileEntry != null) {
      window.owner.afterFileOpen(file)
    }
    selectionHistory.addRecord(file to window)
    composite
  }
}

/** The window of the [EditorTabPlace.NewWindow] place: a docked tab of the file, else a new dock window. */
@RequiresEdt
private fun ProjectEditorTree.showTabInNewWindow(
  project: Project,
  place: EditorTabPlace.NewWindow,
  request: EditorOpenRequest,
  createComposite: (tree: CoroutineScope, fileEntry: FileEntry?) -> EditorComposite?,
): EditorComposite? {
  val file = request.file
  if (request.reuseOpen) {
    val dockedWindow = getAllSplitters().asSequence()
      .filter { it !== mainSplitters }
      .flatMap { sequenceOfNotNull(it.currentWindow) /* check current first */ + it.windows() }
      .firstOrNull { window -> window.composites().any { it.project === project && it.file == file } }
    if (dockedWindow != null) {
      val composite = showTabInWindow(project, dockedWindow, -1, request, createComposite)
      if (request.activation >= EditorTabActivation.FOCUS) {
        dockedWindow.requestFocus(true)
        dockedWindow.toFront()
      }
      return composite
    }
  }

  if (FileEditorManagerImpl.forbidSplitFor(file)) {
    closeTabsOf(project, EditorCloseRequest.File(file, EditorClosePurpose.PROGRAM, moveFocus = true))
  }
  val composite = (DockManager.getInstance(project.workspace) as DockManagerImpl).createNewDockContainerFor(
    file = file,
    fileEditorManager = project.fileEditorManager,
    isSingletonEditorInWindow = place.singleEditor,
  ) { window ->
    showTabInWindow(project, window, -1, request, createComposite) ?: FileEditorComposite.EMPTY
  }
  return composite as? EditorComposite
}

/**
 * The window of the [EditorTabPlace.RightSplit] place that exists: the open window of a file
 * with one editor, or the right window of the current window. `null`: the open needs a new split window.
 */
@RequiresEdt
private fun ProjectEditorTree.rightSplitTargetOf(file: VirtualFile): EditorWindow? {
  val isRightSplitAvailable = FileEditorManagerImpl.canOpenInSplit(manager, file, allowSplitCopy = false)
  if (!isRightSplitAvailable) {
    // the file has one editor, so the open editor is selected in its window
    windows.firstOrNull { it.getComposite(manager.project, file) != null }?.let { return it }
  }
  val window = splitters.currentWindow ?: return null
  if (window.inSplitter()) {
    val target = window.siblings().lastOrNull()
    if (target != null && target.getComposite(manager.project, file) != null) {
      // already in right splitter
      return target
    }
  }
  if (!isRightSplitAvailable) {
    return null
  }
  // the window on the right of the current window in its splitter
  val parent = window.component.parent as? Splitter ?: return null
  val component = parent.secondComponent
  if (component === window.component) {
    return null
  }
  return window.owner.windows().firstOrNull { SwingUtilities.isDescendingFrom(component, it.component) }
}

/** The open in [newWindow], a new split window of [source]. The state and the pin of the tab in [source] go with it. */
@RequiresEdt
private fun ProjectEditorTree.showTabInSplitWindow(
  project: Project,
  source: EditorWindow,
  newWindow: EditorWindow,
  request: EditorOpenRequest,
  createComposite: (tree: CoroutineScope, fileEntry: FileEntry?) -> EditorComposite?,
): EditorComposite? {
  val file = request.file
  val splitRequest = request.copy(
    pin = request.pin || source.getComposite(project, file)?.isPinned == true,
    fileEntry = request.fileEntry ?: source.selectedComposite?.takeIf { it.project === project && it.file == file }?.currentStateAsFileEntry(),
  )
  val composite = showTabInWindow(project, newWindow, -1, splitRequest, createComposite)
  if (composite != null && newWindow.selectedComposite == null) {
    newWindow.setCurrentCompositeAndSelectTab(composite)
  }
  source.component.revalidate()
  return composite
}

/**
 * The EDT step of the close of a project. It finds the windows of the composites of [project], and holds no rule. A tab of
 * another project stays. [EditorCloseRequest.All] with [EditorClosePurpose.PROJECT_CLOSED] closes the tabs of [project] in
 * each splitters, and each other purpose closes them in the active splitters.
 */
@RequiresEdt
internal fun ProjectEditorTree.closeTabsOf(project: Project, request: EditorCloseRequest): Boolean {
  val (requested, moveFocus) = when (request) {
    is EditorCloseRequest.All -> {
      if (request.purpose == EditorClosePurpose.PROJECT_CLOSED || !project.isOpen) {
        // a closed project disposes its editors with no refill and no pre-close check, also in its disposed windows
        val splitters = getActiveSplitterSync()
        if (request.purpose == EditorClosePurpose.PROJECT_CLOSED) {
          splitters.closeAllFiles(repaint = false)
        }
        else {
          runBulkTabChange(splitters) { splitters.closeAllFiles(repaint = true) }
        }
        return true
      }
      // the tabs of the main window and of each dock window. All files close, so no window gets a refill.
      getAllSplitters().flatMap { splitters -> splitters.windows().flatMap { it.composites() } } to false
    }
    is EditorCloseRequest.File -> getAllComposites(request.file) to request.moveFocus
    is EditorCloseRequest.Composites -> request.composites to request.moveFocus
  }

  val compositesBySplitters = LinkedHashMap<EditorsSplitters, List<EditorComposite>>()
  val ownComposites = requested.filter { it.project === project }.distinct()
  for (splitters in getAllSplitters()) {
    val shown = ownComposites.filter { composite -> splitters.windows().any { it.findTabByComposite(composite) != null } }
    if (shown.isNotEmpty()) {
      compositesBySplitters[splitters] = shown
    }
  }
  if (compositesBySplitters.isEmpty()) {
    return true
  }

  val tabs = compositesBySplitters.values.flatten()
  val closable = (if (request.purpose == EditorClosePurpose.USER) EditorWindow.closableTabs(tabs) else tabs).toHashSet()
  for ((splitters, composites) in compositesBySplitters) {
    val toClose = composites.filter { it in closable }
    if (toClose.isNotEmpty()) {
      runBulkTabChange(splitters) { splitters.closeComposites(toClose, request.purpose, moveFocus) }
    }
  }
  return closable.size == tabs.toSet().size
}

/** The close of [EditorCloseRequest.All] of [project]. */
@RequiresEdt
private fun ProjectEditorTree.closeAllTabsOf(project: Project, purpose: EditorClosePurpose) {
  val activeSplitters = getActiveSplitterSync()
  val allSplitters = if (purpose == EditorClosePurpose.PROJECT_CLOSED) getAllSplitters() else setOf(activeSplitters)
  val keepsWindows = purpose == EditorClosePurpose.PROJECT_CLOSED && allSplitters.any { splitters -> splitters.windows().any { it.pendingTabs.isNotEmpty() } }
  // a window with a pending tab stays, so the close of a project with pending tabs removes only the tabs
  if (!keepsWindows && allSplitters.all { splitters -> splitters.getAllComposites().all { it.project === project } }) {
    // a refill would open a closing file again, so the splitters dispose their windows first
    if (purpose == EditorClosePurpose.PROJECT_CLOSED) {
      allSplitters.forEach { it.closeAllFiles(repaint = false) }
    }
    else {
      runBulkTabChange(activeSplitters) { activeSplitters.closeAllFiles(repaint = true) }
    }
    return
  }
  // the windows also hold tabs of another project, so they stay
  for (splitters in allSplitters) {
    val composites = splitters.getAllComposites().filter { it.project === project }.distinct()
    if (composites.isNotEmpty()) {
      runBulkTabChange(splitters) { splitters.closeComposites(composites, purpose, moveFocus = false) }
    }
  }
}
