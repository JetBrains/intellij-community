// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.ui.branch.dashboard

import com.intellij.dvcs.DvcsUtil
import com.intellij.dvcs.branch.GroupingKey
import com.intellij.dvcs.repo.repositoryId
import com.intellij.dvcs.ui.VcsRepositoryIconsProvider
import com.intellij.icons.AllIcons
import com.intellij.ide.dnd.TransferableList
import com.intellij.ide.dnd.aware.DnDAwareTree
import com.intellij.ide.util.treeView.TreeState
import com.intellij.idea.AppMode
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runInEdt
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.progress.util.BackgroundTaskUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.psi.codeStyle.FixingLayoutMatcher
import com.intellij.psi.codeStyle.MinusculeMatcher
import com.intellij.psi.codeStyle.PlatformKeyboardLayoutConverter
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.FilteringSpeedSearch
import com.intellij.ui.FilteringTree
import com.intellij.ui.PopupHandler
import com.intellij.ui.SearchTextField
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.SmartExpander
import com.intellij.ui.hover.TreeHoverListener
import com.intellij.ui.speedSearch.SpeedSearchSupply
import com.intellij.ui.tree.sections.SECTION_TREE_ICON_TEXT_GAP
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.containers.FList
import com.intellij.util.text.matching.MatchedFragment
import com.intellij.util.text.matching.MatchingMode
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.launchOnShow
import com.intellij.util.ui.tree.TreeUtil
import com.intellij.vcs.branch.BranchData
import com.intellij.vcs.branch.BranchPresentation
import com.intellij.vcs.branch.LinkedBranchDataImpl
import com.intellij.vcs.git.branch.GitBranchesMatcherWrapper
import com.intellij.vcs.git.branch.calcTooltip
import com.intellij.vcs.git.branch.tree.GitBranchesTreeUtil
import com.intellij.vcs.git.ui.GitBranchesTreeIconProvider
import com.intellij.vcs.git.ui.GitIncomingOutgoingUi
import com.intellij.vcsUtil.VcsImplUtil
import git4idea.branch.GitBranchIncomingOutgoingManager
import git4idea.config.GitVcsSettings
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryManager
import git4idea.ui.branch.dashboard.BranchesDashboardActions.BranchesTreeActionGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.NonNls
import org.jetbrains.annotations.VisibleForTesting
import java.awt.Dimension
import java.awt.Graphics
import java.awt.GraphicsEnvironment
import java.awt.Insets
import java.awt.datatransfer.Transferable
import java.awt.event.KeyEvent
import java.util.function.Supplier
import javax.swing.JComponent
import javax.swing.JTree
import javax.swing.TransferHandler
import javax.swing.event.TreeExpansionEvent
import javax.swing.event.TreeExpansionListener
import javax.swing.tree.TreePath

internal class BranchesTreeComponent(project: Project) : DnDAwareTree() {

  var searchField: SearchTextField? = null

  /** The look of the project rows, see [BranchesTreeProjectRows]. It is `null` until [installProjectRows]. */
  private var projectRows: BranchesTreeProjectRows? = null

  init {
    putClientProperty(AUTO_SELECT_ON_MOUSE_PRESSED, false)
    setCellRenderer(BranchTreeCellRenderer(project))
    isRootVisible = false
    setShowsRootHandles(true)
    isOpaque = false
    isHorizontalAutoScrollingEnabled = false
    SmartExpander.installOn(this)
    if (!AppMode.isRemoteDevHost()) {
      TreeHoverListener.DEFAULT.addTo(this)
    }
    initDnD()
  }

  private inner class BranchTreeCellRenderer(private val project: Project) : ColoredTreeCellRenderer() {
    private val repositoryManager = GitRepositoryManager.getInstance(project)
    private val settings = GitVcsSettings.getInstance(project)

    private val incomingLabel = GitIncomingOutgoingUi.createIncomingLabel()
    private val outgoingLabel = GitIncomingOutgoingUi.createOutgoingLabel()
    private val defaultIpad: Insets = ipad
    private val defaultIconTextGap: Int = iconTextGap

    /** The gap above the row, see [BranchesTreeProjectRows.topInset]. */
    private var topInset = 0

    /** The base height excludes the inner padding, so the gap in the padding must come back here. */
    override fun getMinHeight(): Int = super.getMinHeight() + topInset

    override fun customizeCellRenderer(
      tree: JTree,
      value: Any?,
      selected: Boolean,
      expanded: Boolean,
      leaf: Boolean,
      row: Int,
      hasFocus: Boolean,
    ) {
      if (value !is BranchTreeNode) return
      val descriptor = value.getNodeDescriptor()
      customizeProjectRow(tree, value, descriptor)

      icon = when (descriptor) {
        is BranchNodeDescriptor.Ref -> GitBranchesTreeIconProvider.forRef(
          descriptor.refInfo.ref,
          current = descriptor.refInfo.isCurrent,
          favorite = descriptor.refInfo.isFavorite,
          selected = selected
        )
        is BranchNodeDescriptor.Group, is BranchNodeDescriptor.RemoteGroup -> GitBranchesTreeIconProvider.forGroup()
          is BranchNodeDescriptor.Repository ->
            VcsRepositoryIconsProvider.getInstance(descriptor.repository.project).getIcon(descriptor.repository.repositoryId())
        is BranchNodeDescriptor.Project -> projectRows?.projectRowIcon(tree, row, leaf, expanded, selected) ?: AllIcons.Nodes.Folder
        else -> null
      }

      append(value.getNodeDescriptor().displayName, SimpleTextAttributes.REGULAR_ATTRIBUTES, true)

      val refInfo = (descriptor as? BranchNodeDescriptor.Ref)?.refInfo
      // The renderer is shared by the rows, so each row sets its own tooltip, also when it has none.
      toolTipText = when {
        descriptor is BranchNodeDescriptor.Project -> descriptor.group.location
        refInfo is BranchInfo && refInfo.isLocalBranch ->
          BranchPresentation.getTooltip(getBranchesTooltipData(refInfo.branchName, BranchesTreeSelection.getSelectedRepositories(value)))
        else -> null
      }

      if (refInfo != null) {
        val repositoryGrouping = settings.branchSettings.isGroupingEnabled(GroupingKey.GROUPING_BY_REPOSITORY)
        if (!repositoryGrouping && refInfo.repositories.size < repositoryManager.repositories.size) {
          append(" (${DvcsUtil.getShortNames(refInfo.repositories)})", SimpleTextAttributes.GRAYED_ATTRIBUTES)
        }
      }

      if (refInfo is BranchInfo) {
        val incomingOutgoingState = refInfo.incomingOutgoingState
        GitIncomingOutgoingUi.updateIncomingCommitLabel(incomingLabel, incomingOutgoingState)
        GitIncomingOutgoingUi.updateOutgoingCommitLabel(outgoingLabel, incomingOutgoingState)

        val fontMetrics = incomingLabel.getFontMetrics(incomingLabel.font)
        incomingLabel.size = Dimension(fontMetrics.stringWidth(incomingLabel.text) + JBUI.scale(1) + incomingLabel.icon.iconWidth, fontMetrics.height)
        outgoingLabel.size = Dimension(fontMetrics.stringWidth(outgoingLabel.text) + JBUI.scale(1) + outgoingLabel.icon.iconWidth, fontMetrics.height)
        tree.toolTipText = incomingOutgoingState.calcTooltip(GitBranchIncomingOutgoingManager.getInstance(project).lastFetchTime)
      }
      else {
        incomingLabel.isVisible = false
        outgoingLabel.isVisible = false
        tree.toolTipText = null
      }
    }

    /**
     * Sets the gap above a project row and the icon-text gap of the look of project rows, see [BranchesTreeProjectRows].
     * Each other row gets the padding of the renderer back, because the renderer is shared by the rows.
     */
    private fun customizeProjectRow(tree: JTree, node: BranchTreeNode, descriptor: BranchNodeDescriptor) {
      val look = projectRows?.takeIf { it.isOn }
      // The tree UI measures a row before the row has a number, so the row number cannot give the path.
      val root = tree.model?.root
      topInset = if (look != null && descriptor is BranchNodeDescriptor.Project && root != null) look.topInset(TreePath(arrayOf(root, node))) else 0
      if (descriptor is BranchNodeDescriptor.Project) {
        descriptor.rowHeightEstimate = if (look != null) JBUI.CurrentTheme.Tree.rowHeight() + topInset else 0
      }
      if (look == null) {
        ipad = defaultIpad
        iconTextGap = defaultIconTextGap
        return
      }
      // The painter of the look places the renderer, so the renderer adds no padding on the left.
      // Not `JBUI.insets`: these values are scaled already.
      ipad = Insets(defaultIpad.top + topInset, 0, defaultIpad.bottom, defaultIpad.right)
      // The scale can change after the renderer was made.
      iconTextGap = JBUI.scale(SECTION_TREE_ICON_TEXT_GAP)
    }

    override fun calcFocusedState() = super.calcFocusedState() || searchField?.textEditor?.hasFocus() ?: false

    private fun getBranchesTooltipData(branchName: String, repositories: Collection<GitRepository>): List<BranchData> {
      return repositories.map { repo ->
        val trackedBranchName = repo.branches.findLocalBranch(branchName)?.findTrackedBranch(repo)?.name
        val presentableRootName = VcsImplUtil.getShortVcsRootName(repo.project, repo.root)

        LinkedBranchDataImpl(presentableRootName, branchName, trackedBranchName)
      }
    }

    override fun paint(g: Graphics) {
      super.paint(g)

      var xOffset = preferredSize.width + tree.insets.left
      var yShifted = false
      if (incomingLabel.isVisible) {
        val incIcon = incomingLabel.icon
        g.translate(xOffset, (size.height - incIcon.iconHeight) / 2)
        yShifted = true

        incomingLabel.paint(g)
        xOffset = incomingLabel.width + JBUI.scale(3)
      }

      if (outgoingLabel.isVisible) {
        val outIcon = outgoingLabel.icon
        g.translate(xOffset, if (yShifted) 0 else (size.height - outIcon.iconHeight) / 2)
        outgoingLabel.paint(g)
      }
    }
  }

  override fun hasFocus() = super.hasFocus() || searchField?.textEditor?.hasFocus() ?: false

  /** Gives the project rows of a workspace of several projects their look, see [BranchesTreeProjectRows]. */
  fun installProjectRows(parentDisposable: Disposable) {
    projectRows = BranchesTreeProjectRows(this, parentDisposable)
  }

  override fun paintComponent(g: Graphics) {
    super.paintComponent(g)
    projectRows?.paintGaps(g)
  }

  override fun updateUI() {
    super.updateUI()
    // The superclass constructor calls it before the look exists.
    if (projectRows != null && projectRows!!.isOn) projectRows!!.applyRowHeight()
  }

  fun getSelection(): BranchesTreeSelection = BranchesTreeSelection(selectionPaths)

  private fun initDnD() {
    if (!GraphicsEnvironment.isHeadless()) {
      transferHandler = BRANCH_TREE_TRANSFER_HANDLER
    }
  }
}

/**
 * The search field of the branches tree.
 * It hides the tree selection from the actions, and it gives the focus to the [tree] on Up, Down and Escape.
 */
internal class BranchesTreeSearchField(private val project: Project, private val tree: JComponent) : SearchTextField(false), UiDataProvider {
  override fun uiDataSnapshot(sink: DataSink) {
    BranchesDashboardTreeController.hideSelectionActionsKeys(sink)
  }

  override fun preprocessEventForTextField(e: KeyEvent): Boolean {
    if (e.keyCode == KeyEvent.VK_DOWN || e.keyCode == KeyEvent.VK_UP) {
      IdeFocusManager.getInstance(project).requestFocus(tree, true)
      tree.dispatchEvent(e)
      return true
    }
    if (e.keyCode == KeyEvent.VK_ESCAPE && text.isEmpty()) {
      IdeFocusManager.getInstance(project).requestFocus(tree, true)
      return true
    }
    return false
  }
}

internal abstract class FilteringBranchesTreeBase(val model: BranchesTreeModel, tree: Tree)
  : FilteringTree<BranchTreeNode, BranchNodeDescriptor>(tree, BranchTreeNode(model.root)) {

  final override fun getNodeClass() = BranchTreeNode::class.java

  public final override fun getText(nodeDescriptor: BranchNodeDescriptor?) =
    when (nodeDescriptor) {
      is BranchNodeDescriptor.Ref -> nodeDescriptor.refInfo.refName
      is BranchNodeDescriptor.Repository -> nodeDescriptor.displayName
      is BranchNodeDescriptor.Project -> nodeDescriptor.displayName
      is BranchNodeDescriptor.RemoteGroup -> nodeDescriptor.remote.name
      is BranchNodeDescriptor.Group -> nodeDescriptor.displayName
      else -> null // Note that nodes with null text are always matched while filtering the tree
    }

  override fun createNode(nodeDescriptor: BranchNodeDescriptor) = BranchTreeNode(nodeDescriptor)

  override fun getChildren(nodeDescriptor: BranchNodeDescriptor) = nodeDescriptor.children

  final override fun createSpeedSearch(searchTextField: SearchTextField): SpeedSearchSupply =
    BranchesFilteringSpeedSearch(this, searchTextField)

  fun isEmptyModel() = root.children().asSequence().all {
    searchModel.isLeaf(it)
  }
}

internal class FilteringBranchesTree(
  private val project: Project,
  model: BranchesTreeModel,
  val component: BranchesTreeComponent,
  place: @NonNls String,
  private val disposable: Disposable,
) : FilteringBranchesTreeBase(model, component) {
  private var isApplyingTreeState = false
  private var restoreInitialTreeState = true

  private val treeStateProvider = BranchesTreeStateProvider(this, disposable)

  private val treeStateHolder: BranchesTreeStateHolder
    get() =
      BackgroundTaskUtil.runUnderDisposeAwareIndicator(disposable, Supplier { project.service() })

  init {
    val listener = object : BranchesTreeModel.Listener {
      override fun onTreeChange() {
        updateTree()
      }
    }

    tree.launchOnShow("Git Dashboard Tree") {
      // need EDT because of RA in TreeUtil.promiseVisit
      withContext(Dispatchers.EDT) {
        model.addListener(listener)
        try {
          val currentlyEmpty = searchModel.root.childCount == 0
          if (!currentlyEmpty || model.root.children.isNotEmpty()) {
            updateTree()
          }
          awaitCancellation()
        }
        finally {
          model.removeListener(listener)
        }
      }
    }

    runInEdt {
      PopupHandler.installPopupMenu(component, BranchesTreeActionGroup(), place)
      setupTreeListeners()
    }
  }

  override fun installSearchField(): SearchTextField {
    val searchField = BranchesTreeSearchField(project, component)
    searchModel.speedSearch = createSpeedSearch(searchField)
    component.searchField = searchField
    return searchField
  }

  private fun setupTreeListeners() {
    component.addTreeExpansionListener(object : TreeExpansionListener {
      override fun treeExpanded(event: TreeExpansionEvent) {
        if (!isApplyingTreeState) {
          restoreInitialTreeState = false
        }
        treeStateHolder.setStateProvider(treeStateProvider)
      }

      override fun treeCollapsed(event: TreeExpansionEvent) {
        if (!isApplyingTreeState) {
          restoreInitialTreeState = false
        }
        treeStateHolder.setStateProvider(treeStateProvider)
      }
    })
    component.addTreeSelectionListener {
      if (!isApplyingTreeState) {
        restoreInitialTreeState = false
      }
      treeStateHolder.setStateProvider(treeStateProvider)
    }
  }

  private fun updateTree() {
    runPreservingTreeState {
      // The update clears the selection, and that is no action of the user.
      applyingTreeState { searchModel.updateStructure() }
    }
  }

  /**
   * Keeps the expanded rows and the selection over [runnable]. A rebuild that adds or removes the project rows gives a
   * new layout, and the tree then starts from its default rows: [TreeState] finds a missing row by its index, so the
   * state of one layout selects unrelated refs in the other one.
   */
  private fun runPreservingTreeState(runnable: () -> Unit) {
    val hadProjectRows = BranchesProjectGroups.hasProjectRows(tree)
    if (Registry.`is`("git.branches.panel.persist.tree.state")) {
      val treeState = if (restoreInitialTreeState) treeStateHolder.getInitialTreeState() else TreeState.createOn(tree, root)
      runnable()
      if (treeState != null && !isNewLayout(hadProjectRows)) {
        applyTreeState(treeState)
      }
      else {
        initDefaultTreeExpandState()
      }
    }
    else {
      runnable()
      if (restoreInitialTreeState || isNewLayout(hadProjectRows)) {
        initDefaultTreeExpandState()
      }
    }
  }

  /** The first rows of the tree are no new layout, so they take the saved state. */
  private fun isNewLayout(hadProjectRows: Boolean): Boolean =
    !restoreInitialTreeState && hadProjectRows != BranchesProjectGroups.hasProjectRows(tree)

  private fun applyTreeState(treeState: TreeState) {
    applyingTreeState {
      tree.clearSelection()
      treeState.applyTo(tree)
    }
  }

  /** Runs [action], which changes the rows or the selection for the tree and not for the user. */
  private inline fun applyingTreeState(action: () -> Unit) {
    isApplyingTreeState = true
    try {
      action()
    }
    finally {
      isApplyingTreeState = false
    }
  }

  /**
   * Expands the rows of a tree with no saved state: each row, or only the row of the active project when the tree shows
   * project rows.
   *
   * The projects of a workspace open one by one, so the first rebuilds can lack the row of the active project. The host
   * then keeps [restoreInitialTreeState], and a later rebuild expands that row.
   */
  private fun initDefaultTreeExpandState() {
    if (!BranchesProjectGroups.isHost(project)) {
      expandByDefault()
      return
    }
    applyingTreeState {
      if (!BranchesProjectGroups.hasProjectRows(tree)) {
        expandByDefault()
      }
      else if (BranchesProjectGroups.expandActiveProjectRow(project, tree)) {
        restoreInitialTreeState = false
      }
    }
  }

  private fun expandByDefault() {
    // expanding lots of nodes is a slow operation (and result is not very useful)
    if (TreeUtil.hasManyNodes(tree, 30000)) {
      TreeUtil.collapseAll(tree, 1)
    }
    else {
      TreeUtil.expandAll(tree)
    }
  }
}

private val BRANCH_TREE_TRANSFER_HANDLER = object : TransferHandler() {
  override fun createTransferable(tree: JComponent): Transferable? {
    if (tree is BranchesTreeComponent) {
      val refs = tree.getSelection().selectedRefs
      if (refs.isEmpty()) return null

      return object : TransferableList<RefInfo>(refs.toList()) {
        override fun toString(ref: RefInfo) = ref.toString()
      }
    }
    return null
  }

  override fun getSourceActions(c: JComponent) = COPY_OR_MOVE
}

@State(name = "BranchesTreeState", storages = [Storage(StoragePathMacros.PRODUCT_WORKSPACE_FILE)],
       reportStatistic = false, getStateRequiresEdt = true)
@Service(Service.Level.PROJECT)
internal class BranchesTreeStateHolder : PersistentStateComponent<TreeState> {
  private var treeStateProvider: BranchesTreeStateProvider? = null
  private var _treeState: TreeState? = null

  fun getInitialTreeState(): TreeState? = _treeState

  override fun getState(): TreeState? {
    return treeStateProvider?.getState() ?: _treeState
  }

  override fun loadState(state: TreeState) {
    _treeState = state
  }

  fun setStateProvider(provider: BranchesTreeStateProvider) {
    treeStateProvider = provider
  }
}

internal class BranchesTreeStateProvider(tree: FilteringBranchesTree, disposable: Disposable) {
  private var tree: FilteringBranchesTree? = tree
  private var state: TreeState? = null

  init {
    Disposer.register(disposable) {
      persistTreeState()
      this.tree = null
    }
  }

  fun getState(): TreeState? {
    persistTreeState()
    return state
  }

  private fun persistTreeState() {
    if (Registry.`is`("git.branches.panel.persist.tree.state")) {
      tree?.let {
        state = TreeState.createOn(it.tree, it.root)
      }
    }
  }
}

@OptIn(FlowPreview::class)
private class BranchesFilteringSpeedSearch(
  private val tree: FilteringBranchesTreeBase,
  private val searchTextField: SearchTextField,
) : FilteringSpeedSearch<BranchTreeNode, BranchNodeDescriptor>(tree, searchTextField) {
  // null is the initial state - actual value is usually a non-null string
  private val filterPattern = MutableStateFlow<String?>(null)

  private var bestMatch: BestMatch? = null
  private var lastFilteredPattern: String? = null
  private var patternChanged = false

  init {
    tree.tree.launchOnShow("Branches Tree Filterer") {
      // need EDT because of RA in TreeUtil.promiseVisit
      withContext(Dispatchers.EDT) {
        filterPattern.filterNotNull().debounce(GitBranchesTreeUtil.FILTER_DEBOUNCE_MS).collect(::refilter)
      }
    }
  }

  override fun checkMatching(node: BranchTreeNode): FilteringTree.Matching =
    if (node.getNodeDescriptor() is BranchNodeDescriptor.Group) FilteringTree.Matching.NONE
    else super.checkMatching(node)

  override fun onMatchingChecked(userObject: BranchNodeDescriptor, matchingFragments: Iterable<TextRange>?, result: FilteringTree.Matching) {
    val matcher = matcher ?: return
    if (result == FilteringTree.Matching.NONE) return
    val text = tree.getText(userObject) ?: return
    val singleMatch = matchingFragments?.singleOrNull() ?: return

    val matchingDegree = matcher.matchingDegree(text, false, listOf(MatchedFragment(singleMatch.startOffset, singleMatch.endOffset)))
    if (matchingDegree > (bestMatch?.matchingDegree ?: 0)) {
      val node = tree.searchModel.getNode(userObject)
      bestMatch = BestMatch(matchingDegree, node)
    }
  }

  override fun createNewMatcher(searchText: String?): MinusculeMatcher = BranchesTreeMatcher(searchText)

  override fun getMatcher(): MinusculeMatcher? = super.getMatcher() as MinusculeMatcher?

  override fun onSearchPatternUpdated(pattern: String?) {
    filterPattern.tryEmit(pattern.orEmpty())
  }

  @VisibleForTesting
  override fun refilter(pattern: String?) {
    patternChanged = pattern != lastFilteredPattern
    lastFilteredPattern = pattern
    bestMatch = null
    super.refilter(pattern)
    updateSpeedSearchBackground()
  }

  private fun updateSpeedSearchBackground() {
    val textEditor = searchTextField.textEditor ?: return
    if (tree.isEmptyModel()) {
      textEditor.isOpaque = true
      noHits()
    }
    else {
      textEditor.isOpaque = false
      textEditor.background = UIUtil.getTextFieldBackground()
    }
  }

  override fun updateSelection() {
    val matcher = matcher
    val bestMatch = bestMatch
    if (matcher == null || bestMatch == null) {
      super.updateSelection()
    }
    else if (patternChanged) {
      // Only update selection when pattern changed (user is actively searching).
      // When pattern is the same (tree refresh, tab switch), preserve user's selection.
      val selectionText = tree.getText(selection?.getNodeDescriptor())
      val selectionMatchingDegree = if (selectionText != null) matcher.matchingDegree(selectionText) else Int.MIN_VALUE
      if (selectionMatchingDegree < bestMatch.matchingDegree) {
        select(bestMatch.node)
      }
    }

    if (!enteredPrefix.isNullOrBlank()) {
      scrollToSelected()
    }
  }

  private fun scrollToSelected() {
    val innerTree = tree.tree
    innerTree.selectionPath?.let { TreeUtil.scrollToVisible(innerTree, it, false) }
  }
}

private class BranchesTreeMatcher(rawPattern: String?) : MinusculeMatcher() {
  private val matchers: List<MinusculeMatcher> = if (rawPattern.isNullOrBlank()) {
    listOf(createMatcher(""))
  }
  else {
    StringUtil.split(rawPattern, " ").map { word ->
      val trimmedWord = word.trim() //otherwise Character.isSpaceChar would affect filtering
      createMatcher(trimmedWord)
    }
  }

  override val pattern: String = rawPattern.orEmpty()

  override fun match(name: String): List<MatchedFragment>? {
    val candidates = matchers.mapNotNull { matcher ->
      matcher.match(name)
    }
    val fragments = candidates.maxByOrNull { fragments ->
      fragments.sumOf { textRange -> textRange.length }
    }
    return fragments
  }

  @Deprecated("use match(String)", replaceWith = ReplaceWith("match(name)"))
  override fun matchingFragments(name: String): FList<TextRange>? {
    return match(name)?.asReversed()?.asSequence()?.map { TextRange(it.startOffset, it.endOffset) }?.fold(FList.emptyList()) { acc, textRange -> acc.prepend(textRange) }
  }

  override fun matchingDegree(name: String, valueStartCaseMatch: Boolean, fragments: List<MatchedFragment>?): Int =
    matchers.singleOrNull()?.matchingDegree(name, valueStartCaseMatch, fragments)
    ?: multipleMatchersMatchingDegree(fragments)

  @Deprecated("use matchingDegree(String, Boolean, List<MatchedFragment>)", replaceWith = ReplaceWith("matchingDegree(name, valueStartCaseMatch, fragments.map { MatchedFragment(it.startOffset, it.endOffset) })"))
  override fun matchingDegree(name: String, valueStartCaseMatch: Boolean, fragments: FList<out TextRange>?): Int {
    return matchingDegree(name, valueStartCaseMatch, fragments?.map { MatchedFragment(it.startOffset, it.endOffset) })
  }

  private fun multipleMatchersMatchingDegree(fragments: List<MatchedFragment>?) =
    if (fragments?.isNotEmpty() == true) PARTIAL_MATCH_DEGREE else NO_MATCH_DEGREE

  companion object {
    const val NO_MATCH_DEGREE = 0
    const val PARTIAL_MATCH_DEGREE = 1

    private fun createMatcher(word: String) =
      GitBranchesMatcherWrapper(FixingLayoutMatcher("*$word", MatchingMode.IGNORE_CASE, "", PlatformKeyboardLayoutConverter))
  }
}

private data class BestMatch(val matchingDegree: Int, val node: BranchTreeNode)
