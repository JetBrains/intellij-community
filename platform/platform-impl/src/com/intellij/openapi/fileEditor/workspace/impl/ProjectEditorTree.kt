// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.impl.InternalUICustomization
import com.intellij.openapi.fileEditor.impl.DockableEditorContainerFactory
import com.intellij.openapi.fileEditor.impl.DockableEditorTabbedContainer
import com.intellij.openapi.fileEditor.impl.EditorSplitterState
import com.intellij.openapi.fileEditor.impl.EditorsSplitters
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.platform.util.coroutines.childScope
import com.intellij.ui.docking.DockContainer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicReference

// FIXME[khb]: per-project workaround, will be removed
//  Each project manager has a tree. The tree reads the project, the dock manager and the headless mode of its manager.
//  The future form: the one tree of a workspace, kept by the workspace manager, with the tabs of each member project:
//  `ProjectEditorTree(coroutineScope, workspaceManager, hostProject, useUiInHeadlessMode)`. It reads the dock manager of the host project.
/** The UI tree of one project manager, kept by the workspace manager. It lives as long as the scope of the manager. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class ProjectEditorTree(val manager: FileEditorManagerImpl, val coroutineScope: CoroutineScope) {
  // temporarily used during initialization
  val state: AtomicReference<LoadedEditorState?> = AtomicReference<LoadedEditorState?>()

  lateinit var mainSplitters: EditorsSplitters
    private set

  val initJob: Job

  private val dockable: Lazy<DockableEditorTabbedContainer> = lazy {
    DockableEditorTabbedContainer(
      splitters = mainSplitters,
      disposeWhenEmpty = false,
      coroutineScope = coroutineScope.childScope("DockableEditorTabbedContainer"),
    )
  }

  val selectionHistory: SelectionHistory = SelectionHistory()

  private var contentFactory: DockableEditorContainerFactory? = null

  val splitterFlow: MutableSharedFlow<EditorsSplitters> = MutableSharedFlow<EditorsSplitters>(replay = 1, onBufferOverflow = BufferOverflow.DROP_LATEST)

  val dockContainer: DockContainer?
    get() = dockable.value

  init {
    coroutineScope.launch {
      splitterFlow
        .flatMapLatest { it.currentWindowFlow }
        .flatMapLatest { editorWindow ->
          if (editorWindow == null) {
            return@flatMapLatest emptyFlow()
          }

          editorWindow.currentCompositeFlow.filterNotNull().map { it.file to editorWindow }
        }
        .collect { item ->
          // addRecord not in EDT and do not depend on file editor creation
          selectionHistory.addRecord(item)
        }
    }

    if (ApplicationManager.getApplication().isUnitTestMode || manager.forceUseUiInHeadlessMode()) {
      initJob = CompletableDeferred(value = Unit)
      mainSplitters = createEditorsSplitters(manager = manager, coroutineScope = coroutineScope)
      check(splitterFlow.tryEmit(mainSplitters))
    }
    else {
      initJob = coroutineScope.launch(Dispatchers.UI + ModalityState.any().asContextElement()) {
        val component = createEditorsSplitters(manager = manager, coroutineScope = coroutineScope)
        component.isFocusable = false
        InternalUICustomization.getInstance()?.configureEditorsSplitters(component)
        // prepare for toolwindow manager
        mainSplitters = component
        check(splitterFlow.tryEmit(component))
      }
    }
  }

  /** The main splitters and the saved editor state, once. The frame allocator restores the state, see `restoreEditors`. */
  suspend fun init(): Pair<EditorsSplitters, EditorSplitterState?> {
    initJob.join()
    return mainSplitters to state.getAndSet(null)?.splitterState
  }

  suspend fun waitInitialization() {
    initJob.join()
  }

  fun initDockableContentFactory() {
    if (contentFactory != null) {
      return
    }
    contentFactory = registerEditorDockFactory(manager, coroutineScope.childScope("DockableEditorContainerFactory"), manager)
  }
}
