// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:OptIn(ExperimentalAtomicApi::class)

package com.intellij.platform.projectView.impl

import com.intellij.codeInsight.multiverse.EditorContextManager
import com.intellij.codeWithMe.ClientId
import com.intellij.codeWithMe.asContextElement
import com.intellij.ide.DataManager
import com.intellij.ide.DeleteProvider
import com.intellij.ide.IdeView
import com.intellij.ide.SelectInContext
import com.intellij.ide.bookmark.BookmarksListener
import com.intellij.ide.projectView.HelpID
import com.intellij.ide.projectView.ProjectView
import com.intellij.ide.projectView.SelectableTreeStructureProvider
import com.intellij.ide.projectView.TreeStructureProvider
import com.intellij.ide.projectView.impl.ModuleGroup
import com.intellij.ide.projectView.impl.ProjectViewFileNestingService
import com.intellij.ide.projectView.impl.ProjectViewPane
import com.intellij.ide.projectView.impl.nodes.LibraryGroupElement
import com.intellij.ide.projectView.impl.nodes.NamedLibraryElement
import com.intellij.ide.util.DirectoryChooserUtil
import com.intellij.ide.util.EditorHelper
import com.intellij.idea.AppMode
import com.intellij.notebook.editor.BackedVirtualFile
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.CustomizedDataContext
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.DataSnapshot
import com.intellij.openapi.actionSystem.LangDataKeys
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.application.ReadConstraint
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.constrainedReadAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.diagnostic.trace
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.options.advanced.AdvancedSettings
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.roots.ui.configuration.actions.ModuleDeleteProvider
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.platform.projectView.pane.BackendProjectViewNodeModel
import com.intellij.platform.projectView.pane.BackendProjectViewPaneStateAccessor
import com.intellij.platform.projectView.pane.PROJECT_VIEW_SELECTED_NODE_IDS_KEY
import com.intellij.platform.projectView.pane.ProjectViewNodeModel
import com.intellij.platform.projectView.pane.ProjectViewNodeModelImpl
import com.intellij.platform.projectView.pane.ProjectViewNodePath
import com.intellij.platform.projectView.pane.ProjectViewNodeUserObject
import com.intellij.platform.projectView.pane.ProjectViewPaneCutCopyPasteDeleteHandler
import com.intellij.platform.projectView.pane.ProjectViewPaneDescriptor
import com.intellij.platform.projectView.pane.ProjectViewPaneDescriptorBuilder
import com.intellij.platform.projectView.pane.ProjectViewPaneDnDHandler
import com.intellij.platform.projectView.pane.ProjectViewPaneId
import com.intellij.platform.projectView.pane.ProjectViewPaneLoadChildrenOptions
import com.intellij.platform.projectView.pane.ProjectViewPaneModel
import com.intellij.platform.projectView.pane.ProjectViewPaneNavigateOptionsImpl
import com.intellij.platform.projectView.pane.ProjectViewPaneSelectionOptions
import com.intellij.platform.projectView.pane.ProjectViewPaneStateBuilder
import com.intellij.platform.projectView.pane.SUPER_ROOT_ID
import com.intellij.platform.projectView.pane.SelectByContext
import com.intellij.platform.projectView.pane.SelectByEditor
import com.intellij.platform.projectView.pane.SelectInRequest
import com.intellij.platform.projectView.pane.SuspendingBackendProjectViewPaneStateAccessor
import com.intellij.platform.projectView.pane.buildProjectViewNodeModel
import com.intellij.platform.projectView.runSafelyCancellable
import com.intellij.platform.projectView.settings.ProjectViewPaneFileNestingValue
import com.intellij.platform.projectView.settings.ProjectViewPaneOption
import com.intellij.platform.projectView.settings.ProjectViewPaneSettingsAccessor
import com.intellij.platform.projectView.settings.ProjectViewPaneSettingsService
import com.intellij.platform.projectView.settings.ProjectViewPaneSettingsStateBuilder
import com.intellij.platform.projectView.settings.ProjectViewPaneSortKey
import com.intellij.platform.projectView.settings.allProjectViewPaneOptions
import com.intellij.platform.projectView.settings.allProjectViewPaneSortKeys
import com.intellij.platform.util.coroutines.childScope
import com.intellij.platform.util.coroutines.flow.throttle
import com.intellij.pom.Navigatable
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.PsiManager
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.createSmartPointer
import com.intellij.psi.util.PsiUtilCore
import com.intellij.ui.tree.TreeVisitor
import com.intellij.ui.treeStructure.TreeNodePresentationImpl
import com.intellij.util.SmartList
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.intellij.util.containers.nullize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.time.Duration.Companion.milliseconds

@ApiStatus.Experimental
interface ProjectViewTreeNodeProvider<T : ProjectViewNodeUserObject> {
  suspend fun getChildren(parent: T?): List<T>?
  suspend fun getNodeModelFlow(id: Long, node: T): Flow<BackendProjectViewNodeModel<T>>
}

@ApiStatus.Experimental
abstract class TreeBasedProjectViewPaneModel<T : ProjectViewNodeUserObject>(override val project: Project) : ProjectViewPaneModel {
  private val currentTreeState = AtomicReference<ProjectViewPaneTreeState?>(null)

  // Not a part of the tree state, because a session can resume the tree of the previous one, see manageState.
  private val lastNodeId = AtomicLong(0L)

  override val cutCopyPasteDeleteHandler: ProjectViewPaneCutCopyPasteDeleteHandler = MyCutCopyPasteDeleteHandler()
  
  private val dndHandlerReference = AtomicReference<ProjectViewPaneDnDHandler?>(null)

  override val dndHandler: ProjectViewPaneDnDHandler
    get() = dndHandlerReference.load() ?: NoOpDnDHandler

  val suspendingState: SuspendingBackendProjectViewPaneStateAccessor<T>?
    get() = currentTreeState.load()?.suspendingState
  val state: BackendProjectViewPaneStateAccessor<T>?
    get() = currentTreeState.load()?.state

  protected abstract val psi: ProjectViewPsiExtractor<T>

  protected open suspend fun isDefault(): Boolean = false

  protected abstract suspend fun id(): ProjectViewPaneId
  protected abstract suspend fun presentableName(): @NlsSafe String
  protected abstract suspend fun order(): Int

  override suspend fun describe(builder: ProjectViewPaneDescriptorBuilder): ProjectViewPaneDescriptor {
    builder.setDefault(isDefault())
    describeSelectInTargets(builder)
    return builder.build(id(), presentableName(), order())
  }
  
  protected open suspend fun describeSelectInTargets(builder: ProjectViewPaneDescriptorBuilder) {
    builder.addSelectInTarget(
      presentableName = presentableName(),
      weight = order().toFloat(),
    )
  }

  protected abstract suspend fun createNodeProvider(settingsAccessor: ProjectViewPaneSettingsAccessor): ProjectViewTreeNodeProvider<T>

  protected abstract suspend fun createUpdater(): ProjectViewUpdater

  protected abstract fun createSelectNodeVisitorProvider(): ProjectViewSelectNodeVisitorProvider<T>

  /**
   * Keeps the state in the [builder] up to date until cancelled.
   *
   * An implementation can call this function again for the same [builder] without clearing it.
   * Then the new session resumes the tree of the previous one: it keeps the node IDs and refreshes the loaded nodes.
   */
  override suspend fun manageState(builder: ProjectViewPaneStateBuilder) {
    val treeState = ProjectViewPaneTreeState(id(), builder, createNodeProvider(builder.asSettingsAccessor()))
    currentTreeState.store(treeState)
    dndHandlerReference.store(DefaultProjectViewPaneDnDHandler(this, treeState.state, psi))
    try {
      treeState.run()
    }
    finally {
      currentTreeState.store(null)
      dndHandlerReference.store(null)
    }
  }

  /**
   * Flushes update queues that belong to the implementation and are therefore invisible to [ProjectViewUpdaterProgressReporter].
   *
   * Used to wait for all updates including those requested by "Select In" and
   * "Autoscroll from Source", so that whatever the queue is holding has become an update by the time
   * the tree is searched.
   */
  @ApiStatus.OverrideOnly
  protected open suspend fun flushExternalUpdates() { }

  override suspend fun refreshSettings() {
    updateSettings()
  }

  protected fun updateSettings() {
    currentTreeState.load()?.scheduleUpdateSettings()
  }

  @ApiStatus.OverrideOnly
  protected open suspend fun onStateChanged(state: SuspendingBackendProjectViewPaneStateAccessor<T>) { }

  private fun buildSettingsState(settingsStateBuilder: ProjectViewPaneSettingsStateBuilder) {
    val settingsService = ProjectViewPaneSettingsService.getInstance(project)
    for (option in allProjectViewPaneOptions()) {
      settingsStateBuilder.setOptionState(
        option = option,
        isSelected = settingsService.isOptionSelected(option),
        isEnabled = settingsService.isOptionEnabled(option) && supportsOption(option),
        isAlwaysVisible = settingsService.isOptionAlwaysVisible(option),
      )
    }
    settingsStateBuilder.setAvailableSortKeys(supportedSortKeys())
    settingsStateBuilder.setSortKey(settingsService.getSortKey())
    val fileNesting = settingsService.getFileNesting()
    settingsStateBuilder.setFileNesting(
      fileNesting.isFileNestingOn && supportsFileNesting(),
      supportsFileNesting(),
      fileNesting.nestingRules,
      ProjectViewFileNestingService.getInstance().getDefaultRules(),
    )
  }

  protected open fun supportsOption(option: ProjectViewPaneOption): Boolean {
    return true
  }

  protected open fun supportedSortKeys(): List<ProjectViewPaneSortKey> {
    return allProjectViewPaneSortKeys()
  }

  protected open fun supportsFileNesting(): Boolean {
    return false
  }

  override suspend fun setPaneSelected(
    isSelected: Boolean,
    options: ProjectViewPaneSelectionOptions,
  ) {
  }

  override suspend fun loadChildren(
    parentId: Long,
    options: ProjectViewPaneLoadChildrenOptions,
  ) {
    currentTreeState.load()?.scheduleLoadChildren(parentId)
  }

  override suspend fun setOptionValue(option: ProjectViewPaneOption, newValue: Boolean) {
    currentTreeState.load()?.scheduleSetOption(option, newValue)
  }

  override suspend fun setSortKey(sortKeyValue: ProjectViewPaneSortKey) {
    currentTreeState.load()?.scheduleSetSortKey(sortKeyValue)
  }

  override suspend fun setFileNesting(fileNestingValue: ProjectViewPaneFileNestingValue) {
    currentTreeState.load()?.scheduleSetFileNesting(fileNestingValue)
  }

  suspend fun visitTree(allowLoading: Boolean, visitNode: suspend (BackendProjectViewNodeModel<T>) -> TreeVisitor.Action): BackendProjectViewNodeModel<T>? {
    return currentTreeState.load()?.visitTree(allowLoading = allowLoading, visitNode)
  }

  fun updateNode(nodeId: Long, options: ((ProjectViewNodeUpdateOptionsBuilder) -> Unit)? = null) {
    currentTreeState.load()?.updateNode(nodeId, options)
  }

  override fun uiDataSnapshot(sink: DataSink, snapshot: DataSnapshot) {
    // Note: no CUT/COPY/PASTE_PROVIDER here. Those are published by the frontend pane, which delegates the
    // work back to performCopy/performCut/performPaste; see FrontendProjectViewCopyPasteProvider.
    val selectedIds = snapshot[PROJECT_VIEW_SELECTED_NODE_IDS_KEY] ?: emptyList()
    val selectedNodes = selectedIds.mapNotNull<Long, BackendProjectViewNodeModel<T>> { state?.getNodeById(it) }
    uiDataSnapshotForSelection(selectedNodes, sink, snapshot)
    // stuff that could be useful for backend-only code, not in the monolith
    sink[PlatformDataKeys.LAST_ACTIVE_FILE_EDITOR] = FileEditorManager.getInstance(project).selectedEditor
  }

  protected open fun uiDataSnapshotForSelection(
    selectedNodes: List<BackendProjectViewNodeModel<T>>,
    sink: DataSink,
    snapshot: DataSnapshot?,
  ) {
    sink[PlatformCoreDataKeys.HELP_ID] = HelpID.PROJECT_VIEWS
    sink[LangDataKeys.IDE_VIEW] = MyIdeView(selectedNodes)
    sink[PlatformCoreDataKeys.SELECTED_ITEMS] = selectedNodes.toTypedArray()
    // stuff that could be useful for backend-only code, not in the monolith
    val navigatables = selectedNodes.mapNotNull { it.userObject as? Navigatable }
    if (navigatables.isNotEmpty()) {
      sink[CommonDataKeys.NAVIGATABLE_ARRAY] = navigatables.nullize()?.toTypedArray()
    }
    sink.lazy(CommonDataKeys.PSI_ELEMENT) {
      psi.extractPsiElements(selectedNodes).singleOrNull()
    }
    sink.lazy(PlatformCoreDataKeys.PSI_ELEMENT_ARRAY) {
      psi.extractPsiElements(selectedNodes).nullize()?.toTypedArray()
    }
    sink.lazy(PlatformCoreDataKeys.PROJECT_CONTEXT) {
      selectedNodes.singleOrNull()?.let { singleNode -> psi.extractProject(singleNode) }
    }
    sink.lazy(LangDataKeys.MODULE_CONTEXT) {
      selectedNodes.singleOrNull()?.let { singleNode -> psi.extractSingleModule(singleNode) }
    }
    sink.lazy(LangDataKeys.MODULE_CONTEXT_ARRAY) {
      psi.extractModules(selectedNodes).nullize()?.toTypedArray()
    }
    sink.lazy(ProjectView.UNLOADED_MODULES_CONTEXT_KEY) {
      psi.extractUnloadedModules(selectedNodes)
    }
    sink.lazy(ModuleGroup.ARRAY_DATA_KEY) {
      psi.extractModuleGroups(selectedNodes).nullize()?.toTypedArray()
    }
    sink.lazy(LibraryGroupElement.ARRAY_DATA_KEY) {
      psi.extractLibraryGroups(selectedNodes).nullize()?.toTypedArray()
    }
    sink.lazy(NamedLibraryElement.ARRAY_DATA_KEY) {
      psi.extractNamedLibraryElements(selectedNodes).nullize()?.toTypedArray()
    }
    sink.lazy(PlatformDataKeys.DELETE_ELEMENT_PROVIDER) {
      createDeleteProvider(selectedNodes)
    }
  }

  override fun getDataContext(nodeIds: List<Long>): DataContext {
    return selectionDataContextByNodeIds(nodeIds)
  }

  private fun selectionDataContextByNodeIds(nodeIds: List<Long>): DataContext {
    return selectionDataContext(selectedNodes(nodeIds))
  }

  private fun selectedNodes(nodeIds: List<Long>): List<BackendProjectViewNodeModel<T>> {
    val state = state ?: return emptyList()
    return nodeIds.mapNotNull { state.getNodeById(it) }
  }

  /**
   * The backend equivalent of the data context the monolith Project View would have for this selection.
   *
   * Needed because the copy/paste/delete handlers are all data-context based (see
   * [DataContextCutCopyPasteDeleteHandler]), while the frontend sends node IDs only. [PlatformCoreDataKeys.MODULE]
   * and [LangDataKeys.PASTE_TARGET_PSI_ELEMENT] are set explicitly, because in the monolith they are
   * derived by [com.intellij.openapi.actionSystem.UiDataRule]s, which only run for component-based
   * (`PreCachedDataContext`) contexts and therefore not for this one.
   */
  private fun selectionDataContext(selectedNodes: List<BackendProjectViewNodeModel<T>>): DataContext =
    CustomizedDataContext.withSnapshot(DataContext.EMPTY_CONTEXT) { sink ->
      sink[CommonDataKeys.PROJECT] = project
      uiDataSnapshotForSelection(selectedNodes, sink, snapshot = null)
      sink.lazy(LangDataKeys.PASTE_TARGET_PSI_ELEMENT) {
        // The same as PasteTargetRule, which derives the paste target from the single selected element.
        psi.extractPsiElements(selectedNodes).singleOrNull()
      }
      sink.lazy(PlatformCoreDataKeys.MODULE) {
        val singleNode = selectedNodes.singleOrNull() ?: return@lazy null
        psi.extractSingleModule(singleNode)
        ?: psi.extractPsiElements(listOf(singleNode)).singleOrNull()?.let { ModuleUtilCore.findModuleForPsiElement(it) }
      }
    }

  /** The same choice [com.intellij.ide.projectView.impl.AbstractProjectViewPane] makes for its own selection. */
  private fun createDeleteProvider(selectedNodes: List<BackendProjectViewNodeModel<T>>): DeleteProvider? {
    if (selectedNodes.isEmpty()) return null
    if (psi.extractModules(selectedNodes).isNotEmpty() || psi.extractUnloadedModules(selectedNodes).isNotEmpty()) {
      return ModuleDeleteProvider.getInstance()
    }
    // TODO the legacy pane additionally offers DetachLibraryDeleteProvider for library nodes, which needs
    //  getSelectedLibrary() and DetachLibraryDeleteProvider, both internal to intellij.platform.lang.impl.
    return ProjectViewNodeDeleteProvider(
      elements = psi.extractPsiElements(selectedNodes),
      isHideEmptyMiddlePackages = ProjectViewPaneSettingsService.getInstance(project)
        .isOptionSelected(ProjectViewPaneOption.HideEmptyMiddlePackages),
    )
  }

  /** The same check as the default [computeSelectTarget] does first. It does not use the tree. */
  @RequiresReadLock
  override fun canSelect(request: SelectInRequest): Boolean = when (request) {
    is SelectByContext -> canSelectContext(request.context)
    is SelectByEditor -> true
  }

  override suspend fun findNodeForSelectIn(selectInRequest: SelectInRequest): ProjectViewNodePath? {
    if (currentTreeState.load() == null) return null
    val target = computeSelectTarget(selectInRequest) ?: return null
    return findNodeForSelectTarget(target)
  }

  /**
   * Finds the node of [target] in the current tree.
   * Returns `null` if this pane has no tree now, or if the node isn't found.
   *
   * The default implementation searches only for a [ProjectViewPsiSelectTarget]. The default [computeSelectTarget] creates one.
   */
  protected open suspend fun findNodeForSelectTarget(target: ProjectViewSelectTarget): ProjectViewNodePath? {
    if (target !is ProjectViewPsiSelectTarget) return null
    return currentTreeState.load()?.findNodeForSelectTarget(target)
  }

  /**
   * Computes the target of [request], or `null` if there is nothing to select.
   *
   * The default implementation does it the same way as the classic Project View "Select In"
   * (`ProjectViewSelectInTarget` and `SelectInTargetPsiWrapper`). That happens before the classic code touches the pane.
   */
  protected open suspend fun computeSelectTarget(request: SelectInRequest): ProjectViewSelectTarget? = when (request) {
    is SelectByContext -> computeContextTarget(request.context)
    is SelectByEditor -> computeEditorTarget(request)
  }

  private suspend fun computeContextTarget(context: SelectInContext): ProjectViewPsiSelectTarget? = readAction {
    if (!canSelectContext(context)) return@readAction null
    normalizeContextSelector(context)
  }

  @RequiresReadLock
  private fun canSelectContext(context: SelectInContext): Boolean {
    if (project.isDisposed || !project.isInitialized) return false
    if (!context.virtualFile.isValid) return false
    val psiItem = contextPsiFile(project, context) ?: return false
    val vFile = PsiUtilCore.getVirtualFile(psiItem)?.let { BackedVirtualFile.getOriginFileIfBacked(it) }
    if (vFile == null || !vFile.isValid) return false
    return ProjectViewPane.canBeSelectedInProjectView(project, vFile)
  }

  @RequiresReadLock
  private fun normalizeContextSelector(context: SelectInContext): ProjectViewPsiSelectTarget? {
    if (project.isDisposed) return null
    return normalizeSelector(context.virtualFile, context.selectorInFile)
  }

  private suspend fun computeEditorTarget(request: SelectByEditor): ProjectViewPsiSelectTarget? {
    val useLastFocused = request.considerOnlyLastFocusedEditor && AppMode.isMonolith()
    val editors = withContext(Dispatchers.UI) {
      val fileEditorManager = FileEditorManager.getInstance(project)
      val lastFocused = if (useLastFocused) (fileEditorManager as? FileEditorManagerImpl)?.getLastFocusedEditor() else null
      if (lastFocused != null) {
        listOf(lastFocused)
      }
      else {
        (listOf(fileEditorManager.selectedEditor) + fileEditorManager.selectedEditors).filterNotNull()
      }
    }
    for (fileEditor in editors) {
      if (
        !request.isInvokedManually &&
        AdvancedSettings.getBoolean("project.view.do.not.autoscroll.to.libraries") &&
        readAction { fileEditor.file?.let { file -> ProjectFileIndex.getInstance(project).isInLibrary(file) } == true }
      ) {
        if (LOG.isDebugEnabled) {
          LOG.debug("Skipping $fileEditor because the file is in a library and autoscroll to libraries is off")
        }
        continue
      }
      val target = computeEditorTargetFor(fileEditor)
      if (target != null) return target
    }
    return null
  }

  private suspend fun computeEditorTargetFor(fileEditor: FileEditor): ProjectViewPsiSelectTarget? {
    // A data context may provide its own SelectInContext (SelectInProjectViewImpl.createSelectInContext).
    val providedContext = withContext(Dispatchers.UI) {
      DataManager.getInstance().getDataContext(fileEditor.component).getData(SelectInContext.DATA_KEY)
    }
    if (providedContext != null) return normalizeContextSelector(providedContext)
    val psiFilePointer = editorPsiFilePointer(fileEditor) ?: return null
    // EditorSelectInContext.getSelectorInFile is the caret element;
    // SimpleSelectInContext.getSelectorInFile is the file itself.
    val selectorPointer = if (fileEditor is TextEditor) editorCaretElementPointer(fileEditor, psiFilePointer) ?: psiFilePointer else psiFilePointer
    return readAction {
      if (project.isDisposed) return@readAction null
      val psiFile = psiFilePointer.dereference() ?: return@readAction null
      normalizeSelector(psiFile.viewProvider.virtualFile, selectorPointer.dereference())
    }
  }

  private suspend fun editorPsiFilePointer(fileEditor: FileEditor): SmartPsiElementPointer<PsiFile>? {
    if (!withContext(Dispatchers.UI) { fileEditor.isValid }) return null
    return if (fileEditor is TextEditor) {
      val editor = fileEditor.editor
      if (withContext(Dispatchers.UI) { editor.isDisposed }) return null
      readAction { EditorContextManager.getPsiFileForEditor(editor, project)?.createSmartPointer() }
    }
    else {
      val file = withContext(Dispatchers.UI) { fileEditor.file } ?: return null
      readAction { if (file.isValid) PsiManager.getInstance(project).findFile(file)?.createSmartPointer() else null }
    }
  }

  private suspend fun editorCaretElementPointer(fileEditor: TextEditor, psiFilePointer: SmartPsiElementPointer<PsiFile>): SmartPsiElementPointer<PsiElement>? {
    val editor = fileEditor.editor
    val offset = withContext(Dispatchers.UI) { if (editor.isDisposed) -1 else editor.caretModel.offset }
    if (offset < 0) return null
    return constrainedReadAction(ReadConstraint.withDocumentsCommitted(project)) {
      val psiFile = psiFilePointer.dereference() ?: return@constrainedReadAction null
      if (psiFile.isValid) psiFile.findElementAt(offset)?.createSmartPointer() else null
    }
  }

  @RequiresReadLock
  private fun normalizeSelector(file: VirtualFile, rawSelector: Any?): ProjectViewPsiSelectTarget? {
    val selector = rawSelector ?: PsiUtilCore.findFileSystemItem(project, file)
    if (selector !is PsiElement) return createProjectViewPsiSelectTarget(elementPointer = null, file = file) // non-PSI (or no) selector => file-only search
    if (!selector.isValid) return null // an invalid PSI selector: the classic code throws, we treat it as "no target"
    val original = selector.originalElement
    return if (original != null && original.isValid) normalizeElement(original) else null
  }

  @RequiresReadLock
  private fun normalizeElement(element: PsiElement): ProjectViewPsiSelectTarget? {
    var topLevel: PsiElement? = null
    val providers = DumbService.getInstance(project).filterByDumbAwareness(TreeStructureProvider.EP.getExtensions(project))
    for (provider in providers) {
      if (provider is SelectableTreeStructureProvider) {
        topLevel = provider.getTopLevelElement(element)
      }
      if (topLevel != null) {
        if (!topLevel.isValid) return null
        break
      }
    }
    val toSelect = findElementToSelect(element, topLevel) ?: return null
    val vFile = PsiUtilCore.getVirtualFile(toSelect)?.let { BackedVirtualFile.getOriginFileIfBacked(it) }
    return createProjectViewPsiSelectTarget(toSelect.createSmartPointer(), vFile)
  }

  private inner class MyIdeView(private val selectedNodes: List<BackendProjectViewNodeModel<T>>) : IdeView {
    override fun getDirectories(): Array<out PsiDirectory> {
      return psi.extractPsiDirectories(selectedNodes).toTypedArray()
    }

    override fun getOrChooseDirectory(): PsiDirectory? {
      return DirectoryChooserUtil.getOrChooseDirectory(this)
    }

    override fun selectElement(element: PsiElement) {
      currentTreeState.load()?.scheduleSelectElement(element)
      // In the monolith mode, clients of this 20 years old API expect the file to be open immediately,
      // because they can correct the caret placement according to the new file template.
      if (IdeProductMode.isMonolith && element !is PsiDirectory) {
        EditorHelper.openInEditor(element, false, true)
      }
    }
  }
  
  private inner class MyCutCopyPasteDeleteHandler : ProjectViewPaneCutCopyPasteDeleteHandler {

    override suspend fun performCopy(nodeIds: List<Long>) {
      DataContextCutCopyPasteDeleteHandler.copy(selectionDataContextByNodeIds(nodeIds))
    }

    override suspend fun performCut(nodeIds: List<Long>) {
      DataContextCutCopyPasteDeleteHandler.cut(selectionDataContextByNodeIds(nodeIds))
    }

    override suspend fun performPaste(nodeIds: List<Long>) {
      DataContextCutCopyPasteDeleteHandler.paste(selectionDataContextByNodeIds(nodeIds))
    }

    override suspend fun performDelete(nodeIds: List<Long>) {
      DataContextCutCopyPasteDeleteHandler.delete(selectionDataContextByNodeIds(nodeIds))
    }
  }

  private data class SelectRequest(val elementPointer: SmartPsiElementPointer<PsiElement>, val clientId: ClientId)

  private inner class ProjectViewPaneTreeState(
    private val id: ProjectViewPaneId,
    private val builder: ProjectViewPaneStateBuilder,
    private val nodeProvider: ProjectViewTreeNodeProvider<T>,
  ) {
    val suspendingState: SuspendingBackendProjectViewPaneStateAccessor<T> = builder.asSuspendingBackendStateAccessor()
    val state: BackendProjectViewPaneStateAccessor<T> = builder.asBackendStateAccessor()

    private val stateUpdateRequests = Channel<StateUpdateRequest>(capacity = Channel.UNLIMITED)
    // Only the latest selection matters, so an old pending request may be dropped in favor of a newer one.
    private val selectRequests = Channel<SelectRequest>(capacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    private val pendingUpdates = ConcurrentHashMap<Long, ProjectViewNodeUpdateOptions>()

    private val pendingUpdatesSignal = MutableStateFlow(0L)

    // Every scheduled request carries a monotonically increasing epoch (assigned under requestLock so
    // that the channel's FIFO order matches the epoch order). appliedUpdateEpoch advances to a
    // request's epoch once it has been processed, so awaitPendingUpdates can wait for a specific point.
    private val requestLock = Any()
    private var submittedUpdateEpoch = 0L
    private val appliedUpdateEpoch = MutableStateFlow(0L)

    // The updater queue (phase 1 of awaitPendingUpdates): events queued vs. events turned into updateNode calls.
    private val submittedEventEpoch = AtomicLong(0L)
    private val processedEventEpoch = MutableStateFlow(0L)
    val progressReporter: ProjectViewUpdaterProgressReporter = object : ProjectViewUpdaterProgressReporter {
      override fun eventSubmitted() {
        submittedEventEpoch.incrementAndFetch()
      }

      override fun eventsProcessed(count: Int) {
        processedEventEpoch.update { it + count }
      }
    }
    
    private lateinit var modelComputationScope: CoroutineScope
    private val modelComputations = ConcurrentHashMap<Long, NodeModelComputation>()

    private lateinit var retryScope: CoroutineScope
    private val retryActivities = ConcurrentHashMap<Long, RetryActivity>()

    private val sessionFinished = CompletableDeferred<Unit>()

    /** Debug description of the node. */
    private fun n(nodeId: Long): String {
      return buildString {
        append(nodeId)
        val node = state.getNodeById(nodeId)
        if (node != null) {
          append(" [")
          append(node.presentationImpl.mainText)
          append("]")
        }
      }
    }

    suspend fun run() {
      try {
        coroutineScope {
          modelComputationScope = childScope("Async model computations for the PV pane $id")
          retryScope = childScope("Retries of cancelled updates for the PV pane $id")
          // Undispatched, so that the updater subscribes before the initialization reads the tree.
          // Otherwise, the session loses a change that comes while it initializes or resumes the tree.
          launch(CoroutineName("Collect updates for the PV pane $id"), start = CoroutineStart.UNDISPATCHED) {
            runSafelyCancellable(LOG, taskDescription = { "updater for the pane $id" }) {
              createUpdater().continuouslyUpdatePane(this@TreeBasedProjectViewPaneModel, progressReporter)
            }
          }
          applySettings()
          initialize()
          onStateChanged(suspendingState)
          launch(CoroutineName("Flush updates for the PV pane $id")) {
            pendingUpdatesSignal.throttle(timeMs = 50).collect {
              runSafelyCancellable(LOG, taskDescription = { "processing pending updates for the pane $id" }) {
                scheduleProcessPendingUpdates()
              }
            }
          }
          launch(CoroutineName("Update requests for the PV pane $id")) {
            runSafelyCancellable(LOG, taskDescription = { "processing update requests for the PV pane $id" }) {
              for (request in stateUpdateRequests) {
                LOG.trace { "Processing update request $request" }
                runSafelyCancellable(LOG, taskDescription = { "Updating pane $id state, request = $request" }) {
                  when (request) {
                    is LoadChildrenRequest -> {
                      loadChildrenIfNotLoaded(request.parentId)
                    }
                    is ProcessPendingUpdatesRequest -> {
                      processPendingUpdates()
                    }
                    is RetryUpdateChildrenRequest -> {
                      updateChildrenWithRetry(request.parentId, request.allowLoading, request.deep)
                    }
                    is UpdateNodeModelRequest<*> -> {
                      builder.updateNode(request.model)
                    }
                    is UpdateSettingsRequest -> {
                      applySettings()
                    }
                    is SetOptionRequest -> {
                      applyOptionChange(request.option, request.newValue)
                    }
                    is SetSortKeyRequest -> {
                      applySortKeyChange(request.sortKey)
                    }
                    is SetFileNestingRequest -> {
                      applyFileNestingChange(request.fileNesting)
                    }
                    is SelectNodeRequest -> {
                      builder.selectNode(request.nodePath) { options -> 
                        options.requestFocus = request.requestFocus
                      }
                    }
                  }
                }
                appliedUpdateEpoch.value = request.epoch
                onStateChanged(suspendingState)
              }
            }
          }
          launch(CoroutineName("Select requests for the PV pane $id")) {
            selectRequests.consumeAsFlow().collectLatest { element ->
              runSafelyCancellable(LOG, taskDescription = { "executing select request for the pane $id: $element" }) {
                selectElementImpl(element)
              }
            }
          }
        }
      }
      finally {
        sessionFinished.complete(Unit)
      }
    }

    suspend fun awaitPendingUpdates() {
      awaitOrThrowIfFinished {
        // Phase 0: let the implementation flush any queue of its own, so that its pending changes have reached
        // the updater (and thus the epochs below) before we start waiting for them.
        flushExternalUpdates()
        // Phase 1: wait for the updater to turn every already-queued event into updateNode calls.
        val eventTarget = submittedEventEpoch.load()
        processedEventEpoch.first { it >= eventTarget }
        // Phase 2: enqueue a barrier that drains everything currently pending (plus all prior requests),
        // then wait until it (and thus everything submitted before this call) has been applied.
        val target = scheduleProcessPendingUpdates()
        appliedUpdateEpoch.first { it >= target }
      }
    }

    private suspend fun <R> awaitOrThrowIfFinished(block: suspend () -> R): R = coroutineScope {
      val outer = this
      val watcher = launch {
        sessionFinished.await()
        outer.cancel(CancellationException("The Project View pane $id is no longer managed"))
      }
      try {
        block()
      }
      finally {
        watcher.cancel()
      }
    }

    fun scheduleLoadChildren(parentId: Long) {
      schedule { LoadChildrenRequest(it, parentId) }
    }

    fun scheduleUpdateSettings() {
      schedule { UpdateSettingsRequest(it) }
    }

    fun scheduleSetOption(option: ProjectViewPaneOption, newValue: Boolean) {
      schedule { SetOptionRequest(it, option, newValue) }
    }

    fun scheduleSetSortKey(sortKey: ProjectViewPaneSortKey) {
      schedule { SetSortKeyRequest(it, sortKey) }
    }

    fun scheduleSetFileNesting(fileNesting: ProjectViewPaneFileNestingValue) {
      schedule { SetFileNestingRequest(it, fileNesting) }
    }

    fun scheduleSelectElement(element: PsiElement) {
      selectRequests.trySend(SelectRequest(element.createSmartPointer(), ClientId.current))
    }

    private fun scheduleProcessPendingUpdates(): Long {
      return schedule { ProcessPendingUpdatesRequest(it) }
    }

    private fun scheduleRetryUpdateChildren(parentId: Long, allowLoading: Boolean, deep: Boolean): Long {
      return schedule { epoch -> RetryUpdateChildrenRequest(epoch, parentId, allowLoading, deep) }
    }

    private fun schedule(makeRequest: (epoch: Long) -> StateUpdateRequest): Long = synchronized(requestLock) {
      val epoch = ++submittedUpdateEpoch
      stateUpdateRequests.trySend(makeRequest(epoch))
      epoch
    }

    fun updateNode(nodeId: Long, options: ((ProjectViewNodeUpdateOptionsBuilder) -> Unit)?) {
      val newUpdate = ProjectViewNodeUpdateOptionsBuilderImpl()
      options?.invoke(newUpdate)
      addPendingUpdate(nodeId, newUpdate)
    }

    private fun addPendingUpdate(nodeId: Long, update: ProjectViewNodeUpdateOptions) {
      // merge() is atomic, because both the updater and the retries can add updates concurrently
      pendingUpdates.merge(nodeId, update) { existingUpdate, newUpdate -> existingUpdate.merge(newUpdate) }
      pendingUpdatesSignal.update { it + 1L }
    }

    private fun retryNodeUpdate(nodeId: Long, update: ProjectViewNodeUpdateOptions) {
      // Do not add the update immediately, as processPendingUpdates() would then retry it without a delay.
      retryScope.launch(CoroutineName("Retry of the update of the node $nodeId of the pane $id")) {
        delay(10.milliseconds)
        addPendingUpdate(nodeId, update)
      }
    }

    suspend fun visitTree(allowLoading: Boolean, visitNode: suspend (BackendProjectViewNodeModel<T>) -> TreeVisitor.Action): BackendProjectViewNodeModel<T>? {
      val superRoot = suspendingState.getNodeById(SUPER_ROOT_ID) ?: return null
      val listOfMaybeSingleRoot = getOrMaybeLoadChildren(superRoot, allowLoading) ?: return null
      return visitNodes(allowLoading, listOfMaybeSingleRoot, visitNode)
    }

    private suspend fun visitNodes(
      allowLoading: Boolean,
      nodes: List<BackendProjectViewNodeModel<T>>,
      visitNode: suspend (BackendProjectViewNodeModel<T>) -> TreeVisitor.Action,
    ): BackendProjectViewNodeModel<T>? {
      for (node in nodes) {
        when (visitNode(node)) {
          TreeVisitor.Action.INTERRUPT -> return node // found here
          TreeVisitor.Action.CONTINUE -> {
            val children = getOrMaybeLoadChildren(node, allowLoading) ?: continue // the node is gone
            val resultFromChildren = visitNodes(allowLoading, children, visitNode)
            if (resultFromChildren != null) return resultFromChildren // found deeper
          }
          TreeVisitor.Action.SKIP_CHILDREN -> continue
          TreeVisitor.Action.SKIP_SIBLINGS -> return null
        }
      }
      return null
    }

    private suspend fun getOrMaybeLoadChildren(parent: BackendProjectViewNodeModel<T>, allowLoading: Boolean): List<BackendProjectViewNodeModel<T>>? {
      var existingChildren = suspendingState.getChildren(parent)
      val parentId = parent.id
      if (existingChildren == null && allowLoading) {
        scheduleLoadChildren(parentId)
        while (existingChildren == null) {
          val currentEpoch = appliedUpdateEpoch.value
          appliedUpdateEpoch.first { it > currentEpoch }
          if (suspendingState.getNodeById(parentId) == null) return null // the parent is gone
          existingChildren = suspendingState.getChildren(parent)
        }
      }
      if (allowLoading) { // if not, we just take the current state
        // We have the children, but they still could be outdated.
        // Even if the pending updates were applied, there's no guarantee that they were successful.
        // So wait until the retries are done, if any.
        awaitPendingRetries(parentId)
        existingChildren = suspendingState.getChildren(parent)
      }
      return existingChildren
    }

    private suspend fun awaitPendingRetries(parentId: Long) {
      while (true) {
        val activity = retryActivities[parentId] ?: return // there are no pending retries
        activity.awaitDone()
        val newActivity = retryActivities[parentId] ?: return // there are no pending retries anymore
        if (newActivity === activity) return // done, but not gone => its scope is canceled => pointless to continue waiting
        // otherwise, there's a new non-null activity, run another loop to wait for it to finish
      }
    }

    private suspend fun selectElementImpl(request: SelectRequest) {
      // Make sure everything submitted before the selection request is reflected in the tree,
      // so that a just-created element can be found (the equivalent of the old myNodeUpdater.updateImmediately).
      awaitPendingUpdates()
      val (target, isDir) = readAction {
        val element = request.elementPointer.dereference() ?: return@readAction null
        val file = if (element.isValid) PsiUtilCore.getVirtualFile(element) else null
        Pair(createProjectViewPsiSelectTarget(request.elementPointer, file), element is PsiDirectory)
      } ?: return
      val nodePath = findNodePathForTarget(target) ?: return
      var requestFocus = isDir
      // Old school legacy stuff: open the new file if it's a file.
      // In the monolith, for legacy reasons we open the file immediately and synchronously in MyIdeView.
      if (!isDir && !IdeProductMode.isMonolith) {
        withContext(request.clientId.asContextElement()) { // the editor has to know the client ID to focus it on the frontend
          if (!navigate(listOf(nodePath.nodeIds.last()), ProjectViewPaneNavigateOptionsImpl(requestFocus = true))) {
            // If the editor can't be opened, focus the new file in the PV at least.
            requestFocus = true
          }
        }
      }
      schedule { SelectNodeRequest(it, nodePath, requestFocus) }
    }

    suspend fun findNodeForSelectTarget(target: ProjectViewPsiSelectTarget): ProjectViewNodePath? {
      // Make the tree reflect everything submitted so far (the equivalent of the old updateImmediately), then search.
      // The result is the same node the legacy Project View would select.
      awaitPendingUpdates()
      return findNodePathForTarget(target)
    }

    /**
     * The two-pass search shared by [selectElementImpl] and [findNodeForSelectTarget]. First try to match the element
     * itself; a node may report that it doesn't contain the element even though it does contain its file (reportedly
     * the case with top-level Kotlin functions and Kotlin files), so fall back to matching the file only. Unlike
     * [selectElementImpl] this neither awaits pending updates nor schedules a selection: it only finds the path.
     */
    private suspend fun findNodePathForTarget(target: ProjectViewPsiSelectTarget): ProjectViewNodePath? {
      val visitorProvider = createSelectNodeVisitorProvider()
      tryFindPath(visitorProvider.createSelectNodeVisitor(target.elementPointer, target.file))?.let { return it }
      if (target.elementPointer == null) return null // we've already tried looking for the file only
      if (target.file == null) return null // no file to try
      if (Registry.`is`("async.project.view.support.extra.select.disabled", false)) return null
      return tryFindPath(visitorProvider.createSelectNodeVisitor(elementPointer = null, file = target.file))
    }

    private suspend fun tryFindPath(visitor: ProjectViewSelectNodeVisitor<T>): ProjectViewNodePath? {
      val node = visitTree(allowLoading = true) { node -> visitor.visitNodeForSelect(node) } ?: return null
      return suspendingState.getNodePathById(node.id) // null if the node has just been removed
    }

    private suspend fun applySettings() {
      builder.updateSettingsState { settingsStateBuilder ->
        buildSettingsState(settingsStateBuilder)
      }
    }

    private suspend fun applyOptionChange(option: ProjectViewPaneOption, newValue: Boolean) {
      val settingsService = ProjectViewPaneSettingsService.getInstance(project)
      val changed = settingsService.isOptionSelected(option) != newValue
      // Persist the new value regardless (matches ProjectViewImpl.Option.setSelected, which always
      // writes the per-project, default and shared settings).
      settingsService.setOptionSelected(option, newValue)
      if (!changed) return
      // Refresh the settings part of the state: option check marks, cross-option enablement (e.g.
      // Abbreviate Package Names depends on Flatten Packages), and so on. The frontend menu reacts
      // to this via ProjectViewSettingsStateEvent.
      applySettings()
      when (option) {
        is ProjectViewPaneOption.FoldersAlwaysOnTop,
        is ProjectViewPaneOption.ShowScratchesAndConsoles,
        is ProjectViewPaneOption.ManualOrder -> {
          updateAll(withComparator = true)
        }
        is ProjectViewPaneOption.ShowMembers,
        is ProjectViewPaneOption.ShowModules,
        is ProjectViewPaneOption.FlattenModules,
        is ProjectViewPaneOption.FlattenPackages,
        is ProjectViewPaneOption.AbbreviatePackageNames,
        is ProjectViewPaneOption.HideEmptyMiddlePackages,
        is ProjectViewPaneOption.CompactDirectories,
        is ProjectViewPaneOption.ShowLibraryContents,
        is ProjectViewPaneOption.ShowExcludedFiles,
        is ProjectViewPaneOption.ShowVisibilityIcons -> {
          updateAll(withComparator = false)
        }
      }
    }

    private suspend fun applySortKeyChange(sortKey: ProjectViewPaneSortKey) {
      val settingsService = ProjectViewPaneSettingsService.getInstance(project)
      val changed = settingsService.getSortKey() != sortKey
      // Persist regardless (matches ProjectViewImpl.setSortKey, which always writes the per-project,
      // default and shared settings).
      settingsService.setSortKey(sortKey)
      if (!changed) return
      // Refresh the settings DTO (selected/available sort keys) so the frontend menu reflects the change,
      // then rebuild the tree with the new comparator.
      applySettings()
      updateAll(withComparator = true)
    }

    private suspend fun applyFileNestingChange(fileNesting: ProjectViewPaneFileNestingValue) {
      val settingsService = ProjectViewPaneSettingsService.getInstance(project)
      settingsService.setFileNesting(fileNesting)
      applySettings()
      updateAll(withComparator = false)
    }

    private fun updateAll(withComparator: Boolean) {
      updateNode(SUPER_ROOT_ID) { it.deep = true }
      if (withComparator) {
        project.messageBus.syncPublisher(BookmarksListener.TOPIC).structureChanged(null)
      }
    }

    suspend fun initialize() {
      val root = if (suspendingState.getChildren(null) == null) {
        lastNodeId.store(0L)
        LOG.debug { "Initializing the root of $id" }
        runInitLoop { updateRoot() }
      }
      else {
        LOG.debug { "Resuming the tree of the previous session of $id" }
        updateChildrenWithRetry(SUPER_ROOT_ID, allowLoading = false, deep = true)
        suspendingState.getChildren(null)?.firstOrNull()
      }
      // The previous session could stop before it loaded the top level nodes.
      if (root != null && suspendingState.getChildren(root) == null) {
        LOG.debug { "Initializing the top level nodes of $id" }
        runInitLoop {
          updateChildren(root, allowLoading = true, deep = false)
        }
      }
    }
    
    @Suppress("IncorrectCancellationExceptionHandling") // it IS rethrown by ensureActive()!
    private suspend inline fun <T> runInitLoop(loop: () -> T): T {
      while (true) {
        return try {
          loop()
        }
        catch (e: CancellationException) {
          currentCoroutineContext().ensureActive()
          LOG.debug("Retrying because of a CE", e)
          delay(10.milliseconds)
          continue
        }
      }
    }

    private suspend fun updateRoot(): BackendProjectViewNodeModel<T>? {
      val roots = nodeProvider.getChildren(null) ?: return null
      if (roots.isEmpty()) return null
      if (roots.size != 1) {
        LOG.warn("The node provider $nodeProvider returned ${roots.size} roots. This is not supported, only the first root will be used")
      }
      val root = roots.first()
      val rootModel = createNewModel(root) ?: return null
      setChildrenModels(parent = null, listOf(rootModel))
      return rootModel
    }

    private suspend fun processPendingUpdates() {
      while (pendingUpdates.isNotEmpty()) {
        for (nodeId in pendingUpdates.keys) {
          val nodePath = suspendingState.getNodePathById(nodeId)
          if (nodePath == null) { // the node was removed (possibly by a previous update right here)
            pendingUpdates.remove(nodeId)
            continue
          }
          processPendingUpdatesForPath(nodePath)
        }
      }
    }

    private suspend fun processPendingUpdatesForPath(nodePath: ProjectViewNodePath) {
      // Consider the following scenario:
      // 1. We iterate over the IDs.
      // 2. At some point we run into a deep update at the level L of our path.
      // 3. The node and all its children are updated recursively, including levels from L+1 and onwards.
      // 4. At the same time, in parallel, someone request another update of some child at level > L.
      // 5. At this point, we have no way to know whether that node is recent enough:
      // it could be that the update was requested after we updated it.
      // To avoid this scenario, we first remove all existing requests, then process it.
      // This guarantees that all our updates will be at least as recent as the requests are.
      LOG.debug { "Processing pending updates for the path ${nodePath.nodeIds.joinToString { n(it) }}" }
      val updatesForPath = nodePath.nodeIds.map { nodeId -> nodeId to pendingUpdates.remove(nodeId) }
      for ((nodeId, updateOptions) in updatesForPath) {
        LOG.trace { "Update for ${n(nodeId)}: $updateOptions" }
        if (updateOptions == null) continue
        when (val result = applyNodeUpdate(nodeId, updateOptions)) {
          NodeUpdateResult.Gone -> break // the node is gone with all its children
          NodeUpdateResult.Retry -> continue // the deeper updates were removed above, so apply them now
          is NodeUpdateResult.Updated -> if (result.effectiveOptions.deep) break // we've just updated all deeper nodes
        }
      }
    }

    @Suppress("IncorrectCancellationExceptionHandling") // it IS rethrown by ensureActive()
    private suspend fun applyNodeUpdate(nodeId: Long, updateOptions: ProjectViewNodeUpdateOptions): NodeUpdateResult {
      var node = suspendingState.getNodeById(nodeId) ?: return NodeUpdateResult.Gone // was removed earlier, nothing to update
      var effectiveOptions = updateOptions
      var newNodeModel: BackendProjectViewNodeModel<T>?
      while (true) {
        newNodeModel = try {
          createUpdatedModel(node.id, node.userObject)
        }
        catch (e: CancellationException) {
          currentCoroutineContext().ensureActive()
          LOG.debug(e) { "Re-scheduling the update of the node ${n(node.id)} because of a CE, options = $effectiveOptions" }
          retryNodeUpdate(node.id, effectiveOptions)
          return NodeUpdateResult.Retry
        }
        if (newNodeModel != null) break
        // A structural update like this can happen, for example, if there was some restructuring of a subtree.
        // For example, we had "org.example", and created "org.something", which means "org.example" no longer exists as a single flattened node,
        // and we have "org" instead with two children. Trying to update "org.example" will find out that it's gone, so we need to update its parent's children instead.
        // Otherwise, it'll simply disappear (IJPL-255213).
        LOG.trace { "The node ${n(node.id)} no longer exists, meaning it's a structural update of an ancestor, propagating..." }
        node = suspendingState.getParentByChildId(node.id) ?: return NodeUpdateResult.Gone // was removed earlier, nothing to update
        LOG.trace { "Trying ${n(node.id)}..." }
        effectiveOptions = updateOptions.withDeep()
      }
      LOG.trace { "The node ${n(node.id)} is updated, the new model is $newNodeModel" }
      builder.updateNode(newNodeModel)
      if (effectiveOptions.deep) { // update recursively, but only already loaded children
        updateChildrenWithRetry(parentId = node.id, allowLoading = false, deep = true)
      }
      return NodeUpdateResult.Updated(effectiveOptions)
    }

    /**
     * Loads the children of the node [parentId], unless this session has loaded them already.
     *
     * The updater keeps the loaded children up to date, so a request to load them again does nothing.
     */
    private suspend fun loadChildrenIfNotLoaded(parentId: Long) {
      val parentModel = suspendingState.getNodeById(parentId)
      if (parentModel != null && suspendingState.getChildren(parentModel) != null) {
        LOG.trace { "Not loading the children of ${n(parentId)} because they are loaded already" }
        return
      }
      updateChildrenWithRetry(parentId, allowLoading = true, deep = false)
    }

    @Suppress("IncorrectCancellationExceptionHandling") // (sigh) it IS rethrown, it CAN be logged as debug
    suspend fun updateChildrenWithRetry(parentId: Long, allowLoading: Boolean, deep: Boolean) {
      val parentModel = suspendingState.getNodeById(parentId)
      if (parentModel == null) {
        LOG.debug { "Not updating children of $parentId because it no longer exists" }
        return
      }
      try {
        updateChildren(parentModel, allowLoading, deep)
      }
      catch (e: CancellationException) {
        currentCoroutineContext().ensureActive()
        val retryRequest = RetryLoadChildrenRequest(allowLoading, deep)
        LOG.debug(e) { "Re-scheduling the children update because of a CE: $parentId -> $retryRequest" }
        retryUpdateChildren(parentId, retryRequest)
      }
    }

    private fun retryUpdateChildren(
      nodeId: Long,
      retryLoadChildrenRequest: RetryLoadChildrenRequest,
    ) {
      // It has to be done atomically:
      // 1. the existing activity can be reused if it exists and not closed yet;
      // 2. otherwise, we need to start a new one (but only one!).
      // compute() guarantees that the function will be invoked exactly once.
      retryActivities.compute(nodeId) { _, oldActivity ->
        if (oldActivity?.addRetryRequest(retryLoadChildrenRequest) == true) {
          oldActivity
        }
        else {
          RetryActivity(nodeId).also { newActivity ->
            check(newActivity.addRetryRequest(retryLoadChildrenRequest))
          }
        }
      }
    }

    private suspend fun updateChildren(parentModel: BackendProjectViewNodeModel<T>, allowLoading: Boolean, deep: Boolean) {
      LOG.debug { "Updating the children of ${n(parentModel.id)}" }
      parentModel as ProjectViewNodeModelImpl<T>
      val newChildren = nodeProvider.getChildren(if (parentModel.id == SUPER_ROOT_ID) null else parentModel.userObject) ?: return
      LOG.trace { "The new children are $newChildren" }
      val oldModels = suspendingState.getChildren(parentModel)

      if (oldModels == null && !allowLoading) {
        LOG.trace { "The node children were not loaded, and loading was not requested: ${n(parentModel.id)}" }
        return
      }

      if (oldModels == null) { // first time loaded, must send even if empty
        LOG.trace { "The children were loaded for the first time, applying as-is" }
        setNewChildren(parentModel, newChildren)
        if (newChildren.isEmpty()) {
          updateAfterEmptyFirstLoad(parentModel)
        }
        return
      }

      if (oldModels.isEmpty() && newChildren.isEmpty()) { // no change
        LOG.trace { "The children list remains empty" }
        return
      }

      if (oldModels.isEmpty()) { // empty -> non-empty
        LOG.trace { "The children list becomes non-empty" }
        setNewChildren(parentModel, newChildren)
        return
      }

      if (newChildren.isEmpty()) { // non-empty -> empty
        LOG.trace { "The children list becomes empty" }
        removeChildren(parentModel)
        return
      }

      LOG.trace { "The children list changes, computing the delta" }

      // Compute a map of all previously existing children.
      val removedChildren = OldChildrenCollection<T>(oldModels.size)
      for (oldModel in oldModels) {
        removedChildren.addOldChildModel(oldModel)
      }

      // Now we need to do several things at once:
      // 1. identify the old children that still exist;
      // 2. remove them from removedChildren, so we know which ones are truly gone;
      // 3. create updated models for those children and map them to the new user objects
      // (by their indices in newChildren, as it's the most convenient and reliable way to map them).

      val updatedModelsByNewChildIndex = arrayOfNulls<BackendProjectViewNodeModel<T>>(newChildren.size)
      val invalidNewChildren = BooleanArray(newChildren.size)

      suspend fun doPass(
        predicate: (Int, T) -> Boolean,
        oldModelGetter: (T) -> BackendProjectViewNodeModel<T>?,
      ) {
        for ((index, newChild) in newChildren.withIndex()) {
          if (!predicate(index, newChild)) continue
          val oldModel = oldModelGetter(newChild)
          if (oldModel != null) {
            val updatedModel = createUpdatedModel(oldModel.id, newChild)
            if (updatedModel != null) {
              updatedModelsByNewChildIndex[index] = updatedModel
              removedChildren.removeOldChildModel(oldModel)
            }
            else { // null means invalid => the new child is gone before we processed it
              invalidNewChildren[index] = true
            }
          }
        }
      }

      // Pass 1: match by user objects (the right way, but doesn't always work).
      // We do it in a separate pass because a correct match should take priority over guesses.
      doPass(
        predicate = { _, _ -> true },
        oldModelGetter = { newChild -> removedChildren.findByUserObject(newChild) },
      )

      // Pass 2: match by names.
      // It's a wild guess, but nobody prohibits reusing IDs of old nodes if those are removed.
      // And it'll reduce UI flickering, as the node will be updated, not removed and re-added.
      // The only possible side effect is that the children will be reused.
      // But except for the initial load, children updates are recursive, so that's not a long-term side effect.
      doPass(
        predicate = { index, newChild ->
          updatedModelsByNewChildIndex[index] == null && // do not map the already mapped children
          newChild.name.isNotEmpty() && // can't map an empty name
          !invalidNewChildren[index] // can't map a child already proven invalid
        },
        oldModelGetter = { newChild -> removedChildren.findByName(newChild.name) },
      )

      // Now build the list of all actual children, updated or not.
      data class NewChild(
        val model: BackendProjectViewNodeModel<T>,
        val isUpdated: Boolean,
      )
      val newModels = mutableListOf<NewChild>()
      for ((index, newChild) in newChildren.withIndex()) {
        if (invalidNewChildren[index]) continue // already proven invalid
        val updatedModel = updatedModelsByNewChildIndex[index]
        if (updatedModel == null) {
          val newModel = createNewModel(newChild)
          if (newModel != null) { // check that it's not yet another freshly invalid child
            newModels.add(NewChild(newModel, isUpdated = false))
          }
        }
        else {
          newModels.add(NewChild(updatedModel, isUpdated = true))
        }
      }

      LOG.trace { "Removed children: ${oldModels.filter { removedChildren.containsUserObject(it.userObject) }}" }

      // Now removedChildren contains only the children that were in fact removed. Remove them in descending index
      // order, so that the remaining (lower) indices stay valid as the list shrinks.
      for (index in oldModels.indices.reversed()) {
        if (removedChildren.containsUserObject(oldModels[index].userObject)) {
          builder.removeNodeChild(parentModel.id, index)
        }
      }

      LOG.trace { "Remaining and new children: $newModels" }

      // Now establish the new order left to right. New children are inserted at their target index;
      // surviving children are moved to their target index (which also refreshes their model, and is a
      // no-op reposition if they're already there). Processing ascending indices guarantees the wanted
      // node currently sits at a position >= index, so placing it at index yields the correct final order.
      for ((index, newChild) in newModels.withIndex()) {
        if (newChild.isUpdated) {
          builder.moveNodeChild(parentModel.id, newChild.model, index)
        }
        else {
          builder.addNode(parentModel.id, index, newChild.model)
        }
      }

      if (deep) {
        for (newChild in newModels) { // update recursively, but don't load unless already loaded
          updateChildrenWithRetry(newChild.model.id, allowLoading = false, deep = true)
        }
      }
    }

    private suspend fun createNewModel(node: T): BackendProjectViewNodeModel<T>? {
      val id = lastNodeId.incrementAndFetch()
      // Return the first value, compute the full presentation async.
      val computation = NodeModelComputation(id, node)
      modelComputations[id] = computation
      return computation.firstValue()
    }

    private suspend fun createUpdatedModel(id: Long, node: T): BackendProjectViewNodeModel<T>? {
      // The super root is immutable, reuse it. And avoid possible exceptions because of an unusual userObject.
      if (id == SUPER_ROOT_ID) return state.getNodeById(SUPER_ROOT_ID)
      modelComputations.remove(id)?.cancelAndJoin()
      // When updating an existing presentation, skip draft ones to prevent flickering
      // (old full presentation -> new draft presentation -> new full presentation).
      return nodeProvider.getNodeModelFlow(id, node).lastOrNull()
    }

    private suspend fun setNewChildren(parent: ProjectViewNodeModelImpl<T>?, children: List<T>) {
      setChildrenModels(parent, children.mapNotNull { createNewModel(it) })
    }

    private suspend fun setChildrenModels(parent: ProjectViewNodeModelImpl<T>?, children: List<BackendProjectViewNodeModel<T>>) {
      if (children.isNotEmpty() && parent != null) {
        ensureNotLeaf(parent)
      }
      builder.setNodeChildren(parent?.id ?: SUPER_ROOT_ID, children)
    }

    private suspend fun ensureNotLeaf(node: ProjectViewNodeModelImpl<T>) {
      if (node.presentation.isLeaf) {
        LOG.debug { "The node ${n(node.id)} will have children now, making sure it's not a leaf" }
        builder.updateNode(buildProjectViewNodeModel(node.id, node.userObject) { nodeBuilder ->
          nodeBuilder.setModel(node)
          nodeBuilder.buildPresentation { presentationBuilder ->
            presentationBuilder.setLeaf(false)
          }
        })
      }
    }

    /**
     * Schedules an update of a non-leaf [node] whose first load gave no children.
     *
     * The load can teach the node that it has no children.
     * For example, the listing of a remote directory fills the VFS cache that `PsiDirectoryNode.isAlwaysShowPlus` reads.
     * The new model can then make the node a leaf.
     */
    private fun updateAfterEmptyFirstLoad(node: ProjectViewNodeModelImpl<T>) {
      if (node.id == SUPER_ROOT_ID || node.presentation.isLeaf) return
      LOG.debug { "The first load of ${n(node.id)} gave no children, updating the node" }
      updateNode(node.id, options = null)
    }

    private suspend fun removeChildren(parent: BackendProjectViewNodeModel<T>?) {
      builder.removeNodeChildren(parent?.id ?: SUPER_ROOT_ID)
    }
    
    private inner class NodeModelComputation(id: Long, node: T) {
      private val firstValue = CompletableDeferred<BackendProjectViewNodeModel<T>?>()
      
      @Suppress("IncorrectCancellationExceptionHandling") // yes, it's allowed to log CEs if it's debug()
      private val job = modelComputationScope.launch {
        val first = AtomicBoolean(true)
        try {
          nodeProvider.getNodeModelFlow(id, node).collect { model ->
            if (first.load()) {
              first.store(false)
              firstValue.complete(model)
            }
            else {
              schedule { epoch ->
                UpdateNodeModelRequest(epoch, id, model)
              }
            }
          }
        }
        catch (e: CancellationException) {
          if (!firstValue.completeExceptionally(e)) {
            // The first value is already provided to the caller, retry the full model, but only if this computation is still active.
            currentCoroutineContext().ensureActive()
            LOG.debug(e) { "Re-scheduling the update of the node $id because of a CE" }
            retryNodeUpdate(id, ProjectViewNodeUpdateOptionsBuilderImpl())
          }
          // Else: no first value yet, completeExceptionally gave the CE to the caller of firstValue(), whatever the cause was.
          throw e // not strictly necessary, but let's keep coroutines happy
        }
      }.also { job ->
        job.invokeOnCompletion {
          modelComputations.remove(id, this@NodeModelComputation)
          firstValue.complete(null)
        }
      }
      
      suspend fun firstValue(): BackendProjectViewNodeModel<T>? = firstValue.await()
      
      suspend fun cancelAndJoin() {
        job.cancelAndJoin()
      }
    }
    
    private inner class RetryActivity(private val nodeId: Long) {
      private val pendingRequests = Channel<RetryLoadChildrenRequest>(capacity = Channel.UNLIMITED)
      
      private val job = retryScope.launch(
        context = CoroutineName("Update retries for the node $nodeId of the pane $id"),
        start = CoroutineStart.LAZY, // processing stops after all requests are gone, so start only after adding the first request
      ) {
        try {
          while (true) {
            delay(10.milliseconds)
            val nextRequest = mergeAllIncomingRequests() ?: break
            val targetEpoch = scheduleRetryUpdateChildren(
              parentId = nodeId,
              allowLoading = nextRequest.allowLoading,
              deep = nextRequest.deep,
            )
            appliedUpdateEpoch.first { it >= targetEpoch }
          }
        }
        finally {
          pendingRequests.close()
          val leftovers = mergeAllIncomingRequests()
          if (leftovers != null) {
            // start a new activity (it'll try to send the request to this one first, but fail because the channel is closed)
            retryUpdateChildren(nodeId, leftovers)
          }
          retryActivities.remove(nodeId, this@RetryActivity)
        }
      }

      private fun mergeAllIncomingRequests(): RetryLoadChildrenRequest? {
        var result: RetryLoadChildrenRequest? = null
        while (true) {
          val nextRequest = pendingRequests.tryReceive().getOrNull() ?: break
          result = result?.merge(nextRequest) ?: nextRequest
        }
        return result
      }

      fun addRetryRequest(retryLoadChildrenRequest: RetryLoadChildrenRequest): Boolean {
        val result = pendingRequests.trySend(retryLoadChildrenRequest)
        if (result.isSuccess) {
          job.start()
          return true
        }
        else {
          return false
        }
      }

      suspend fun awaitDone() {
        job.join()
      }
    }
  }
}

private sealed class StateUpdateRequest {
  abstract val epoch: Long
}
private data class LoadChildrenRequest(override val epoch: Long, val parentId: Long) : StateUpdateRequest()
private data class ProcessPendingUpdatesRequest(override val epoch: Long) : StateUpdateRequest()
private data class RetryUpdateChildrenRequest(override val epoch: Long, val parentId: Long, val allowLoading: Boolean, val deep: Boolean) : StateUpdateRequest()
private data class UpdateSettingsRequest(override val epoch: Long) : StateUpdateRequest()
private data class SetOptionRequest(override val epoch: Long, val option: ProjectViewPaneOption, val newValue: Boolean) : StateUpdateRequest()
private data class SetSortKeyRequest(override val epoch: Long, val sortKey: ProjectViewPaneSortKey) : StateUpdateRequest()
private data class SetFileNestingRequest(override val epoch: Long, val fileNesting: ProjectViewPaneFileNestingValue) : StateUpdateRequest()
private data class SelectNodeRequest(override val epoch: Long, val nodePath: ProjectViewNodePath, val requestFocus: Boolean) : StateUpdateRequest()
private data class UpdateNodeModelRequest<T : ProjectViewNodeUserObject>(override val epoch: Long, val id: Long, val model: BackendProjectViewNodeModel<T>) : StateUpdateRequest()

private sealed interface NodeUpdateResult {
  data object Gone : NodeUpdateResult
  data object Retry : NodeUpdateResult
  data class Updated(val effectiveOptions: ProjectViewNodeUpdateOptions) : NodeUpdateResult
}

private data class RetryLoadChildrenRequest(
  val allowLoading: Boolean,
  val deep: Boolean,
) {
  fun merge(anotherRequest: RetryLoadChildrenRequest): RetryLoadChildrenRequest {
    return RetryLoadChildrenRequest(
      allowLoading = allowLoading || anotherRequest.allowLoading,
      deep = deep || anotherRequest.deep,
    )
  }
}

private val LOG = logger<TreeBasedProjectViewPaneModel<*>>()

/**
 * Replica of the package-private `SelectInTargetPsiWrapper.findElementToSelect` (which is `protected static`, so it
 * can't be called from here): a file/directory selects as itself, any other element collapses to the base-language
 * PSI of its containing file, and the result is then replaced by its original (physical) element.
 */
private fun findElementToSelect(element: PsiElement, candidate: PsiElement?): PsiElement? {
  var toSelect = candidate
  if (toSelect == null) {
    toSelect = if (element is PsiFile || element is PsiDirectory) {
      element
    }
    else {
      element.containingFile?.viewProvider?.let { viewProvider -> viewProvider.getPsi(viewProvider.baseLanguage) }
    }
  }
  if (toSelect != null) {
    val original = try {
      toSelect.originalElement
    }
    catch (_: IndexNotReadyException) {
      null
    }
    if (original != null) {
      toSelect = original
    }
  }
  return toSelect
}

/** Replica of the package-private `SelectInTargetPsiWrapper.getContextPsiFile`. */
private fun contextPsiFile(project: Project, context: SelectInContext): PsiFileSystemItem? {
  val file = context.virtualFile
  PsiManager.getInstance(project).findFile(file)?.let { return it }
  (context.selectorInFile as? PsiFile)?.let { return it }
  if (file.isDirectory) {
    return PsiManager.getInstance(project).findDirectory(file)
  }
  return null
}

private class OldChildrenCollection<T : ProjectViewNodeUserObject>(initialCapacity: Int) {
  private val oldModelsByUserObject = HashMap<T, BackendProjectViewNodeModel<T>>(initialCapacity)
  private val oldModelsByName = HashMap<String, SmartList<BackendProjectViewNodeModel<T>>>(initialCapacity)
  
  fun addOldChildModel(oldModel: BackendProjectViewNodeModel<T>) {
    oldModelsByUserObject[oldModel.userObject] = oldModel
    oldModelsByName.getOrPut(oldModel.name) {
      SmartList()
    }.add(oldModel)
  }
  
  fun removeOldChildModel(oldModel: BackendProjectViewNodeModel<T>) {
    oldModelsByUserObject.remove(oldModel.userObject)
    oldModelsByName.getValue(oldModel.name).removeIf { it.id == oldModel.id }
  }

  fun containsUserObject(userObject: T): Boolean = userObject in oldModelsByUserObject
  
  fun findByUserObject(newUserObject: T): BackendProjectViewNodeModel<T>? {
    val match = oldModelsByUserObject[newUserObject]
    if (match != null) {
      LOG.trace { "Found a matching old child by the user object for $newUserObject => $match" }
    }
    return match
  }

  fun findByName(name: String): BackendProjectViewNodeModel<T>? {
    val match = oldModelsByName[name]?.firstOrNull()
    if (match != null) {
      LOG.trace { "Found a matching old child by the node name for $name => $match" }
    }
    return match
  }
}

private val ProjectViewNodeModel.presentationImpl: TreeNodePresentationImpl
  get() = presentation as TreeNodePresentationImpl

private val BackendProjectViewNodeModel<*>.name: String
  get() = userObject.name
