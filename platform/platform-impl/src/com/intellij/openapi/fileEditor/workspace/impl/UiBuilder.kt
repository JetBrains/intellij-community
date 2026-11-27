// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.codeWithMe.ClientId
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.client.ClientProjectSession
import com.intellij.openapi.client.ClientSessionsManager
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.components.serviceOrNull
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.ClientFileEditorManager
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorSplitterState
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.EditorsSplitters
import com.intellij.openapi.fileEditor.impl.EditorsSplittersStartupSkeleton
import com.intellij.openapi.fileEditor.impl.createEditorsSplitter
import com.intellij.openapi.fileEditor.impl.resolveFileOrLogError
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.EditorTabPreview
import com.intellij.openapi.ui.Splitter
import com.intellij.openapi.vfs.VirtualFileManager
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
import javax.swing.JComponent

/**
 * The tab UI half of the startup restore: the splits, the windows, and one `setTabs` for each window.
 * [prepareTab] of the project manager prepares each saved tab, and the promise of the tab creates its composite.
 */
internal class UiBuilder(
  private val splitters: EditorsSplitters,
  private val tree: ProjectEditorTree,
  private val isLazyComposite: Boolean,
  private val prepareTab: suspend (FileEntry, windowAdded: Deferred<Unit>) -> RestoredTab?,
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
      val files = leaf?.files ?: emptyList()
      val trimmedFiles: List<FileEntry>
      var toRemove = files.count { !it.isExcludedFromTabLimit } - EditorWindow.tabLimit
      if (toRemove <= 0) {
        trimmedFiles = files
      }
      else {
        trimmedFiles = ArrayList(files.size)
        // trim to EDITOR_TAB_LIMIT, ignoring CLOSE_NON_MODIFIED_FILES_FIRST policy
        for (fileElement in files) {
          if (toRemove <= 0 || fileElement.pinned || fileElement.isExcludedFromTabLimit) {
            trimmedFiles.add(fileElement)
          }
          else {
            toRemove--
          }
        }
      }

      processFiles(
        fileEntries = trimmedFiles,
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
    fileEntries: List<FileEntry>,
    tabSizeLimit: Int,
    addChild: (child: JComponent) -> Unit,
    requestFocus: Boolean,
  ) {
    val project = splitters.manager.project
    val session = project.serviceAsync<ClientSessionsManager<ClientProjectSession>>().getSession(ClientId.current)
    if (session != null && !session.isLocal) {
      val virtualFileManager = VirtualFileManager.getInstance()
      for (fileEntry in fileEntries) {
        val file = resolveFileOrLogError(fileEntry, virtualFileManager, project) ?: return
        session.serviceOrNull<ClientFileEditorManager>()?.open(EditorOpenRequest(
          file = file,
          activation = if (fileEntry.currentInTab) EditorTabActivation.SELECT else EditorTabActivation.BACKGROUND,
          pin = fileEntry.pinned,
          preview = if (fileEntry.isPreview) EditorTabPreview.PREVIEW else EditorTabPreview.SETTINGS,
        ))
      }
      return
    }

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
          fileEntries.map { fileEntry ->
            async(CoroutineName("editor file entry compute")) {
              prepareTab(fileEntry, windowAddedDeferred)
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
          val openedFiles = createRestoredTabs(
            window = window,
            restoredTabs = items,
            isLazyComposite = isLazyComposite,
            editorActionGroup = editorActionGroup,
            createdComposites = createdComposites,
          )
          tree.openTabsOnStartup(
            window = window,
            requestFocus = requestFocus,
            windowAdded = suspend { windowAddedDeferred.await() },
            openedFiles = openedFiles,
          )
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
    val fileEditorManager = splitters.manager
    for (composite in composites) {
      if (!composite.isDisposeStarted) {
        splitters.releaseComposite(composite)
      }
    }
    if (window == null) {
      return
    }
    for (composite in composites) {
      fileEditorManager.removeSelectionRecord(composite.file, window)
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

private val LOG = logger<UiBuilder>()
