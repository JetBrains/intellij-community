// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorSplitterState
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.EditorsSplitters
import com.intellij.openapi.fileEditor.impl.EditorsSplittersStartupSkeleton
import com.intellij.openapi.fileEditor.impl.createEditorsSplitter
import com.intellij.openapi.ui.Splitter
import com.intellij.platform.diagnostic.telemetry.impl.span
import com.intellij.platform.fileEditor.FileEntry
import com.intellij.platform.util.coroutines.childScope
import com.intellij.ui.tabs.impl.JBTabsImpl
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.util.IdentityHashMap
import javax.swing.JComponent

/**
 * The tab UI half of the startup restore: the splits, the windows, and one `setTabs` for each window.
 * [prepareTab] of the project manager prepares each saved tab of [memberKey], and the promise of the tab creates its
 * composite. [readyMemberTab] prepares each saved tab of a member whose restore started already. Each other saved tab of
 * another key becomes a [PendingTabEntry] of its window.
 */
internal class UiBuilder(
  private val splitters: EditorsSplitters,
  private val tree: ProjectEditorTree,
  /** The member key of the project of [prepareTab]. `null`: the host project, or a project with no workspace. */
  private val memberKey: String?,
  private val isLazyComposite: Boolean,
  private val prepareTab: suspend (FileEntry, windowAdded: Deferred<Unit>) -> RestoredTab?,
  private val readyMemberTab: (memberKey: String) -> (suspend (FileEntry, windowAdded: Deferred<Unit>) -> RestoredTab?)?,
) {
  /**
   * Builds the editor windows of [state]. [skeleton] is the node of the startup skeleton for [state], or `null`.
   * A split takes the splitter of its node, so the restore replaces only the leaves of the skeleton.
   */
  suspend fun process(
    state: EditorSplitterState,
    skeleton: EditorsSplittersStartupSkeleton.Node? = null,
    requestFocus: Boolean,
    addChild: (child: JComponent) -> Unit,
  ) {
    val splitState = state.splitters
    if (splitState == null) {
      val leaf = state.leaf
      val pendingTabs = ArrayList<PendingTabEntry>()
      val liveEntries = ArrayList<FileEntry>()
      val savedIndexes = IdentityHashMap<FileEntry, Int>()
      val preparations = IdentityHashMap<FileEntry, suspend (FileEntry, Deferred<Unit>) -> RestoredTab?>()
      if (leaf != null) {
        for ((index, fileEntry) in leaf.files.withIndex()) {
          val entryMemberKey = fileEntry.memberKey
          val preparation = when {
            entryMemberKey == memberKey -> prepareTab
            // a tab of the host in a state that a member restores: only the host restores it
            entryMemberKey == null -> continue
            else -> readyMemberTab(entryMemberKey)
          }
          if (preparation == null) {
            pendingTabs.add(PendingTabEntry(memberKey = entryMemberKey!!, index = index, element = leaf.fileElements[index], fileEntry = fileEntry))
          }
          else {
            liveEntries.add(fileEntry)
            savedIndexes[fileEntry] = index
            preparations[fileEntry] = preparation
          }
        }
      }
      processFiles(
        fileEntries = trimToTabLimit(liveEntries).map { it to preparations.getValue(it) },
        savedIndexes = savedIndexes,
        pendingTabs = pendingTabs,
        tabSizeLimit = leaf?.tabSizeLimit ?: Int.MAX_VALUE,
        addChild = addChild,
        requestFocus = requestFocus,
      )
    }
    else {
      val skeletonSplit = when (skeleton) {
        is EditorsSplittersStartupSkeleton.Split -> skeleton.takeIf { it.state === state }
        is EditorsSplittersStartupSkeleton.Leaf, null -> null
      }
      val (splitter, takenSplit) = withContext(Dispatchers.EDT) {
        // the splitter of the skeleton is still in place unless the area was cleared before the restore
        val takenSplit = skeletonSplit?.takeIf { it.splitter.parent != null }
        if (takenSplit != null) {
          takenSplit.splitter to takenSplit
        }
        else {
          val splitter = createEditorsSplitter(splitState)
          addChild(splitter)
          splitter to null
        }
      }

      process(state = splitState.firstSplitter, skeleton = takenSplit?.first, requestFocus = requestFocus) {
        splitter.firstComponent = it
      }
      process(state = splitState.secondSplitter, skeleton = takenSplit?.second, requestFocus = requestFocus) {
        splitter.secondComponent = it
      }
    }
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  private suspend fun processFiles(
    fileEntries: List<kotlin.Pair<FileEntry, suspend (FileEntry, Deferred<Unit>) -> RestoredTab?>>,
    savedIndexes: Map<FileEntry, Int>,
    pendingTabs: List<PendingTabEntry>,
    tabSizeLimit: Int,
    addChild: (child: JComponent) -> Unit,
    requestFocus: Boolean,
  ) {
    val windowCoroutineScope = splitters.coroutineScope.childScope("EditorWindow")
    var windowCreationStarted = false

    val windowDeferred = windowCoroutineScope.async(Dispatchers.UI + ModalityState.any().asContextElement()) {
      splitters.insideChange++
      windowCreationStarted = true
      val editorWindow = EditorWindow(owner = splitters, coroutineScope = windowCoroutineScope)
      editorWindow.component.isFocusable = false
      if (tabSizeLimit != 1) {
        editorWindow.tabbedPane.component.putClientProperty(JBTabsImpl.SIDE_TABS_SIZE_LIMIT_KEY, tabSizeLimit)
      }
      editorWindow
    }

    val createdComposites = mutableListOf<EditorComposite>()
    val windowAddedDeferred = CompletableDeferred<Unit>()
    try {
      val items = span("editor file entries compute") {
        coroutineScope {
          fileEntries.map { (fileEntry, preparation) ->
            async(CoroutineName("editor file entry compute")) {
              preparation(fileEntry, windowAddedDeferred)
            }
          }
        }.mapNotNull { it.getCompleted() }
      }

      // resolved off the EDT: a suspension inside the EDT block costs a second EDT round trip
      val editorActionGroup = serviceAsync<ActionManager>().getAction("EditorTabActionGroup")
      span("file opening in EDT", Dispatchers.EDT) {
        var window: EditorWindow? = null
        try {
          window = windowDeferred.await()
          if (items.isEmpty()) {
            LOG.info("no files to reopen")
          }
          val liveIndexes = HashMap<EditorComposite, Int>()
          // a tab with no composite is dropped
          val openedFiles = items.mapNotNull { item ->
            createRestoredTab(window, item, isLazyComposite, editorActionGroup, createdComposites)?.also {
              liveIndexes[it.composite] = savedIndexes.getValue(item.fileEntry)
            }
          }
          tree.openTabsOnStartup(
            window = window,
            requestFocus = requestFocus,
            windowAdded = suspend { windowAddedDeferred.await() },
            openedFiles = openedFiles,
          )
          window.savedTabOrder.restored(pendingTabs, liveIndexes)
          if (openedFiles.none { it.isCurrentTab } && pendingTabs.any { it.fileEntry.currentInTab }) {
            window.startupFallbackSelection = window.selectedComposite
          }
          window.updateTabsVisibility()
          addChild(window.component)
          splitters.addWindow(window)
          windowAddedDeferred.complete(Unit)
        }
        finally {
          if (windowCreationStarted) {
            splitters.insideChange--
            windowCreationStarted = false
          }
          if (window != null && windowAddedDeferred.isCompleted) {
            splitters.validate()

            window.tabbedPane.editorTabs.updateListeners()
          }
        }
      }
    }
    finally {
      if (!windowAddedDeferred.isCompleted) {
        // the project manager cancels the composite scopes of the window when the deferred is cancelled
        windowAddedDeferred.cancel()
        windowCoroutineScope.cancel()
        withContext(NonCancellable + Dispatchers.EDT) {
          windowDeferred.join()
          if (windowCreationStarted) {
            splitters.insideChange--
          }
          val window = if (windowDeferred.isCancelled) null else windowDeferred.getCompleted()
          disposeFailedRestore(window, createdComposites)
        }
      }
    }
  }

  @RequiresEdt
  private fun disposeFailedRestore(window: EditorWindow?, composites: List<EditorComposite>) {
    for (composite in composites) {
      if (!composite.isDisposeStarted) {
        splitters.workspaceManager.releaseComposite(composite)
      }
    }
    if (window == null) {
      return
    }
    for (composite in composites) {
      tree.removeSelectionRecord(composite.project, composite.file, window)
    }
    window.tabbedPane.editorTabs.removeAllTabs()

    when (val parent = window.component.parent) {
      is Splitter -> {
        if (parent.firstComponent === window.component) {
          parent.firstComponent = null
        }
        else if (parent.secondComponent === window.component) {
          parent.secondComponent = null
        }
      }
      else -> parent?.remove(window.component)
    }
    window.dispose()
  }
}

/**
 * Trims the saved tabs of one window to the tab limit. A pinned tab and a tab excluded from the limit stay. The policy
 * "close the non-modified files first" does not apply.
 */
internal fun trimToTabLimit(files: List<FileEntry>): List<FileEntry> {
  var toRemove = files.count { !it.isExcludedFromTabLimit } - EditorWindow.tabLimit
  if (toRemove <= 0) {
    return files
  }
  val trimmedFiles = ArrayList<FileEntry>(files.size)
  for (fileElement in files) {
    if (toRemove <= 0 || fileElement.pinned || fileElement.isExcludedFromTabLimit) {
      trimmedFiles.add(fileElement)
    }
    else {
      toRemove--
    }
  }
  return trimmedFiles
}

private val LOG = logger<UiBuilder>()
