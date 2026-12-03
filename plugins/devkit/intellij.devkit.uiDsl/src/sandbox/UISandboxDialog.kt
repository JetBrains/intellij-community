// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.devkit.uiDsl.sandbox

import com.intellij.devkit.uiDsl.DevkitUiDslBundle
import com.intellij.devkit.uiDsl.sandbox.components.ActionButtonPanel
import com.intellij.devkit.uiDsl.sandbox.components.ActionLinkPanel
import com.intellij.devkit.uiDsl.sandbox.components.ActionToolbarPanel
import com.intellij.devkit.uiDsl.sandbox.components.BadgePanel
import com.intellij.devkit.uiDsl.sandbox.components.BrowserLinkPanel
import com.intellij.devkit.uiDsl.sandbox.components.CheckBoxListPanel
import com.intellij.devkit.uiDsl.sandbox.components.ColorPanelPanel
import com.intellij.devkit.uiDsl.sandbox.components.ComboBoxPanel
import com.intellij.devkit.uiDsl.sandbox.components.ComboBoxWithWidePopupPanel
import com.intellij.devkit.uiDsl.sandbox.components.ContextHelpLabelPanel
import com.intellij.devkit.uiDsl.sandbox.components.DropDownLinkPanel
import com.intellij.devkit.uiDsl.sandbox.components.EditorTextFieldPanel
import com.intellij.devkit.uiDsl.sandbox.components.ExpandableTextFieldPanel
import com.intellij.devkit.uiDsl.sandbox.components.ExtendableTextFieldPanel
import com.intellij.devkit.uiDsl.sandbox.components.FontComboBoxPanel
import com.intellij.devkit.uiDsl.sandbox.components.GotItTooltipPanel
import com.intellij.devkit.uiDsl.sandbox.components.HelpTooltipPanel
import com.intellij.devkit.uiDsl.sandbox.components.HideableTitledPanelPanel
import com.intellij.devkit.uiDsl.sandbox.components.HyperlinkLabelPanel
import com.intellij.devkit.uiDsl.sandbox.components.IconWithOverlayPanel
import com.intellij.devkit.uiDsl.sandbox.components.IconsPanel
import com.intellij.devkit.uiDsl.sandbox.components.InlineBannerPanel
import com.intellij.devkit.uiDsl.sandbox.components.InplaceButtonPanel
import com.intellij.devkit.uiDsl.sandbox.components.IntegerFieldPanel
import com.intellij.devkit.uiDsl.sandbox.components.JBIntSpinnerPanel
import com.intellij.devkit.uiDsl.sandbox.components.JBLabelPanel
import com.intellij.devkit.uiDsl.sandbox.components.JBLoadingPanelPanel
import com.intellij.devkit.uiDsl.sandbox.components.JBOptionButtonPanel
import com.intellij.devkit.uiDsl.sandbox.components.JBPanelWithEmptyTextPanel
import com.intellij.devkit.uiDsl.sandbox.components.JBPasswordFieldPanel
import com.intellij.devkit.uiDsl.sandbox.components.JBScrollPanePanel
import com.intellij.devkit.uiDsl.sandbox.components.JBSliderPanel
import com.intellij.devkit.uiDsl.sandbox.components.JBSlidingPanelPanel
import com.intellij.devkit.uiDsl.sandbox.components.JBSplitterPanel
import com.intellij.devkit.uiDsl.sandbox.components.JBTabbedPanePanel
import com.intellij.devkit.uiDsl.sandbox.components.JBTextAreaPanel
import com.intellij.devkit.uiDsl.sandbox.components.JButtonPanel
import com.intellij.devkit.uiDsl.sandbox.components.JCheckBoxPanel
import com.intellij.devkit.uiDsl.sandbox.components.JComboBoxPanel
import com.intellij.devkit.uiDsl.sandbox.components.JProgressBarPanel
import com.intellij.devkit.uiDsl.sandbox.components.JRadioButtonPanel
import com.intellij.devkit.uiDsl.sandbox.components.JSpinnerPanel
import com.intellij.devkit.uiDsl.sandbox.components.JTextFieldPanel
import com.intellij.devkit.uiDsl.sandbox.components.LabeledComponentPanel
import com.intellij.devkit.uiDsl.sandbox.components.LinkLabelPanel
import com.intellij.devkit.uiDsl.sandbox.components.MultiSelectComboBoxPanel
import com.intellij.devkit.uiDsl.sandbox.components.NotificationPanel
import com.intellij.devkit.uiDsl.sandbox.components.OnOffButtonPanel
import com.intellij.devkit.uiDsl.sandbox.components.PillButtonPanel
import com.intellij.devkit.uiDsl.sandbox.components.PortFieldPanel
import com.intellij.devkit.uiDsl.sandbox.components.RawCommandLineEditorPanel
import com.intellij.devkit.uiDsl.sandbox.components.SearchTextFieldPanel
import com.intellij.devkit.uiDsl.sandbox.components.SegmentedButtonComponentPanel
import com.intellij.devkit.uiDsl.sandbox.components.ShimmerLabelPanel
import com.intellij.devkit.uiDsl.sandbox.components.SimpleColoredComponentPanel
import com.intellij.devkit.uiDsl.sandbox.components.TextFieldWithAutoCompletionPanel
import com.intellij.devkit.uiDsl.sandbox.components.TextFieldWithBrowseButtonPanel
import com.intellij.devkit.uiDsl.sandbox.components.TextFieldWithHistoryPanel
import com.intellij.devkit.uiDsl.sandbox.components.ThreeStateCheckBoxPanel
import com.intellij.devkit.uiDsl.sandbox.components.TitledSeparatorPanel
import com.intellij.devkit.uiDsl.sandbox.components.ToolbarComboButtonPanel
import com.intellij.devkit.uiDsl.sandbox.components.ToolbarDecoratorPanel
import com.intellij.devkit.uiDsl.sandbox.components.ToolbarSplitButtonPanel
import com.intellij.devkit.uiDsl.sandbox.dsl.listCellRenderer.LcrExamplesPanel
import com.intellij.devkit.uiDsl.sandbox.dsl.validation.CrossValidationPanel
import com.intellij.devkit.uiDsl.sandbox.dsl.validation.ValidationPanel
import com.intellij.devkit.uiDsl.sandbox.screenshots.CaptureScreenshotsPanel
import com.intellij.devkit.uiDsl.sandbox.screenshots.builtInButton.BuiltInButtonAddValuePanel
import com.intellij.devkit.uiDsl.sandbox.screenshots.builtInButton.BuiltInButtonBrowseButtonPanel
import com.intellij.devkit.uiDsl.sandbox.screenshots.builtInButton.BuiltInButtonCopyPasteCorrectPanel
import com.intellij.devkit.uiDsl.sandbox.screenshots.builtInButton.BuiltInButtonCopyPasteIncorrectPanel
import com.intellij.devkit.uiDsl.sandbox.screenshots.builtInButton.BuiltInButtonExpandFieldPanel
import com.intellij.devkit.uiDsl.sandbox.screenshots.builtInButton.BuiltInButtonExpandedFieldPanel
import com.intellij.devkit.uiDsl.sandbox.screenshots.builtInButton.BuiltInButtonHelpInfoCorrectPanel
import com.intellij.devkit.uiDsl.sandbox.screenshots.builtInButton.BuiltInButtonHelpInfoIncorrectPanel
import com.intellij.devkit.uiDsl.sandbox.screenshots.builtInButton.BuiltInButtonListValuesPanel
import com.intellij.devkit.uiDsl.sandbox.screenshots.builtInButton.BuiltInButtonWhenToUseCorrectPanel
import com.intellij.devkit.uiDsl.sandbox.screenshots.builtInButton.BuiltInButtonWhenToUseIncorrectPanel
import com.intellij.devkit.uiDsl.sandbox.screenshots.button.ButtonTypesPanel
import com.intellij.devkit.uiDsl.sandbox.screenshots.checkbox.CheckboxTypesPanel
import com.intellij.devkit.uiDsl.sandbox.screenshots.checkbox.LabelOnTheRightCorrectPanel
import com.intellij.devkit.uiDsl.sandbox.screenshots.checkbox.LabelOnTheRightIncorrectPanel
import com.intellij.devkit.uiDsl.sandbox.screenshots.checkbox.LongLabelInCheckboxCorrectPanel
import com.intellij.devkit.uiDsl.sandbox.screenshots.checkbox.LongLabelInCheckboxIncorrectPanel
import com.intellij.devkit.uiDsl.sandbox.screenshots.checkbox.OneSelectedCheckboxPanel
import com.intellij.devkit.uiDsl.sandbox.screenshots.checkbox.WhenNotToUseCheckboxes1CorrectPanel
import com.intellij.devkit.uiDsl.sandbox.screenshots.checkbox.WhenNotToUseCheckboxes1IncorrectPanel
import com.intellij.devkit.uiDsl.sandbox.screenshots.checkbox.WhenNotToUseCheckboxes2CorrectPanel
import com.intellij.devkit.uiDsl.sandbox.screenshots.checkbox.WhenNotToUseCheckboxes2IncorrectPanel
import com.intellij.devkit.uiDsl.sandbox.screenshots.checkbox.WhenToUseCheckboxesPanel
import com.intellij.devkit.uiDsl.sandbox.tests.accessibility.AccessibilityFailedInspectionsPanel
import com.intellij.devkit.uiDsl.sandbox.tests.components.JBTabsPanel
import com.intellij.devkit.uiDsl.sandbox.tests.components.JBTextAreaTestPanel
import com.intellij.devkit.uiDsl.sandbox.tests.components.JEditorPaneCopyableTestPanel
import com.intellij.devkit.uiDsl.sandbox.tests.components.JTabbedPaneTestPanel
import com.intellij.devkit.uiDsl.sandbox.tests.components.TreeWithComplexEditors
import com.intellij.devkit.uiDsl.sandbox.tests.dsl.CellsWithSubPanelsPanel
import com.intellij.devkit.uiDsl.sandbox.tests.dsl.CheckBoxRadioButtonPanel
import com.intellij.devkit.uiDsl.sandbox.tests.dsl.CommentRightTestPanel
import com.intellij.devkit.uiDsl.sandbox.tests.dsl.CommentsPanel
import com.intellij.devkit.uiDsl.sandbox.tests.dsl.ContextHelpTestPanel
import com.intellij.devkit.uiDsl.sandbox.tests.dsl.GroupsPanel
import com.intellij.devkit.uiDsl.sandbox.tests.dsl.LabelsPanel
import com.intellij.devkit.uiDsl.sandbox.tests.dsl.LongTextsPanel
import com.intellij.devkit.uiDsl.sandbox.tests.dsl.OnChangePanel
import com.intellij.devkit.uiDsl.sandbox.tests.dsl.OthersPanel
import com.intellij.devkit.uiDsl.sandbox.tests.dsl.PlaceholderPanel
import com.intellij.devkit.uiDsl.sandbox.tests.dsl.ResizableRowsPanel
import com.intellij.devkit.uiDsl.sandbox.tests.dsl.SegmentedButtonPanel
import com.intellij.devkit.uiDsl.sandbox.tests.dsl.TextFieldsPanel
import com.intellij.devkit.uiDsl.sandbox.tests.dsl.TextMaxLinePanel
import com.intellij.devkit.uiDsl.sandbox.tests.dsl.VisibleEnabledPanel
import com.intellij.devkit.uiDsl.sandbox.tests.dsl.listCellRenderer.LcrComboBoxTestPanel
import com.intellij.devkit.uiDsl.sandbox.tests.dsl.listCellRenderer.LcrListTestPanel
import com.intellij.devkit.uiDsl.sandbox.tests.dsl.listCellRenderer.LcrOthersTestPanel
import com.intellij.devkit.uiDsl.sandbox.tests.dsl.listCellRenderer.LcrPerformanceTestPanel
import com.intellij.devkit.uiDsl.sandbox.tests.dsl.listCellRenderer.LcrSeparatorTestPanel
import com.intellij.devkit.uiDsl.sandbox.tests.dsl.validation.ValidationRefactoringPanel
import com.intellij.ide.IdeBundle
import com.intellij.ide.projectView.PresentationData
import com.intellij.ide.util.PropertiesComponent
import com.intellij.ide.util.treeView.NodeRenderer
import com.intellij.internal.Module
import com.intellij.internal.showSources
import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogPanel
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.NlsSafe
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.OnePixelSplitter
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.SearchTextField
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.Badge
import com.intellij.ui.components.Badge.ColorType
import com.intellij.ui.components.breadcrumbs.Breadcrumbs
import com.intellij.ui.components.breadcrumbs.Crumb
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.DslComponentProperty
import com.intellij.ui.dsl.builder.Placeholder
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.gridLayout.UnscaledGaps
import com.intellij.ui.scale.JBUIScale
import com.intellij.ui.speedSearch.ElementFilter
import com.intellij.ui.tree.FilteringTreeModel
import com.intellij.ui.tree.ui.DefaultTreeUI
import com.intellij.ui.treeStructure.SimpleNode
import com.intellij.ui.treeStructure.SimpleTree
import com.intellij.ui.treeStructure.SimpleTreeStructure
import com.intellij.ui.treeStructure.filtered.FilteringTreeStructure
import com.intellij.util.Alarm
import com.intellij.util.concurrency.Invoker
import com.intellij.util.ui.JBDimension
import com.intellij.util.ui.JBUI
import java.awt.Dimension
import java.awt.Font
import java.awt.event.KeyEvent
import java.util.function.Consumer
import javax.swing.Action
import javax.swing.JComponent
import javax.swing.JTree
import javax.swing.KeyStroke
import javax.swing.event.DocumentEvent
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.TreeSelectionModel

private const val SEARCH_UPDATE_DELAY = 300
private const val SELECTED_TREE_ITEM = "UISandboxDialog.selected.tree.item"
private const val TREE_ITEM_PATH_SEPARATOR = ">"

internal class UISandboxDialog(private val project: Project?) : DialogWrapper(project, null, true, IdeModalityType.MODELESS, true) {

  private val treeContent: List<Any> = listOf(
    createComponentsNode(),
    createKotlinUIDSLNode(),
    createTestsNode(),
    createScreenshotsNode()
  )

  private fun createComponentsNode() = Group("Components", children = listOf(
    ActionButtonPanel(),
    ActionLinkPanel(),
    ActionToolbarPanel(),
    BadgePanel(),
    BrowserLinkPanel(),
    CheckBoxListPanel(),
    ColorPanelPanel(),
    ComboBoxPanel(),
    ComboBoxWithWidePopupPanel(),
    ContextHelpLabelPanel(),
    DropDownLinkPanel(),
    EditorTextFieldPanel(),
    ExpandableTextFieldPanel(),
    ExtendableTextFieldPanel(),
    FontComboBoxPanel(),
    GotItTooltipPanel(),
    HelpTooltipPanel(),
    IconsPanel(),
    IconWithOverlayPanel(),
    InlineBannerPanel(),
    InplaceButtonPanel(),
    JButtonPanel(),
    JBLabelPanel(),
    JBLoadingPanelPanel(),
    JBOptionButtonPanel(),
    JBPanelWithEmptyTextPanel(),
    JBPasswordFieldPanel(),
    JBScrollPanePanel(),
    JBSliderPanel(),
    JBSplitterPanel(),
    JBTabbedPanePanel(),
    JBTextAreaPanel(),
    JCheckBoxPanel(),
    JProgressBarPanel(),
    JRadioButtonPanel(),
    JTextFieldPanel(),
    NotificationPanel(),
    OnOffButtonPanel(),
    PillButtonPanel(),
    RawCommandLineEditorPanel(),
    SearchTextFieldPanel(),
    SegmentedButtonComponentPanel(),
    ShimmerLabelPanel(),
    SimpleColoredComponentPanel(),
    TextFieldWithAutoCompletionPanel(),
    TextFieldWithBrowseButtonPanel(),
    TextFieldWithHistoryPanel(),
    ThreeStateCheckBoxPanel(),
    TitledSeparatorPanel(),
    ToolbarComboButtonPanel(),
    ToolbarDecoratorPanel(),
    ToolbarSplitButtonPanel(),
    Group("Obsolete", children = listOf(
      HideableTitledPanelPanel(),
      HyperlinkLabelPanel(),
      IntegerFieldPanel(),
      JBIntSpinnerPanel(),
      JBSlidingPanelPanel(),
      JComboBoxPanel(),
      JSpinnerPanel(),
      LabeledComponentPanel(),
      LinkLabelPanel(),
      MultiSelectComboBoxPanel(),
      PortFieldPanel(),
    )),
  ))

  private fun createKotlinUIDSLNode() = Group("Kotlin UI DSL", children = listOf(
    Group("ListCellRenderer", children = listOf(
      LcrExamplesPanel(),
    )),
    Group("Validation", children = listOf(
      CrossValidationPanel(),
      ValidationPanel(),
    )),
  ))

  private fun createTestsNode(): Group = Group("Tests", children = listOf(
    Group("Accessibility", children = listOf(
      AccessibilityFailedInspectionsPanel()
    )),
    Group("Components", children = listOf(
      JEditorPaneCopyableTestPanel(),
      JBTabsPanel(),
      JBTextAreaTestPanel(),
      JTabbedPaneTestPanel(),
      TreeWithComplexEditors(),
    )),
    Group("Kotlin UI DSL", children = listOf(
      Group("ListCellRenderer", children = listOf(
        LcrComboBoxTestPanel(),
        LcrListTestPanel(),
        LcrOthersTestPanel(),
        LcrPerformanceTestPanel(),
        LcrSeparatorTestPanel(),
      )),
      Group("Validation", children = listOf(
        ValidationRefactoringPanel(),
      )),
      CellsWithSubPanelsPanel(),
      CheckBoxRadioButtonPanel(),
      CommentRightTestPanel(),
      CommentsPanel(),
      ContextHelpTestPanel(),
      GroupsPanel(),
      LabelsPanel(),
      LongTextsPanel(),
      OnChangePanel(),
      OthersPanel(),
      PlaceholderPanel(),
      ResizableRowsPanel(),
      SegmentedButtonPanel(),
      TextFieldsPanel(),
      TextMaxLinePanel(),
      VisibleEnabledPanel()
    )),
  ))

  infix fun Int.x(h: Int): Dimension = Dimension(this, h)
  private fun createScreenshotsNode(): Group = Group("For Screenshots", children = listOf(
    CaptureScreenshotsPanel(),
    Group("Buttons", children = listOf(
      ButtonTypesPanel()
    )),
    Group("Checkboxes", children = listOf(
      CheckboxTypesPanel(),
      WhenToUseCheckboxesPanel(),

      Group("When not to use", children = listOf(
        Group("Example 1", children = listOf(
          WhenNotToUseCheckboxes1IncorrectPanel(),
          WhenNotToUseCheckboxes1CorrectPanel(),
        )),
        Group("Example 2", children = listOf(
          WhenNotToUseCheckboxes2IncorrectPanel(),
          WhenNotToUseCheckboxes2CorrectPanel(),
        )),
      )),

      Group("How to use", children = listOf(
        Group("Label on the right", children = listOf(
          LabelOnTheRightIncorrectPanel(),
          LabelOnTheRightCorrectPanel(),
        )),
        Group("Long labels", children = listOf(
          LongLabelInCheckboxIncorrectPanel(),
          LongLabelInCheckboxCorrectPanel(),
        )),
      )),

      Group("Writing guidelines", children = listOf(
        Group("Sentence-style capitalization", children = listOf(
          OneSelectedCheckboxPanel(true, "Display icons in menu items", 756 x 256, "images/ui/checkbox/checkbox_writing_1_correct.png"),
          OneSelectedCheckboxPanel(false, "Display icons in Menu Items", 756 x 256, "images/ui/checkbox/checkbox_writing_1_incorrect.png"),
        )),
        Group("Ending punctuation", children = listOf(
          OneSelectedCheckboxPanel(true, "Sync theme with OS", 756 x 256, "images/ui/checkbox/checkbox_writing_2_correct.png"),
          OneSelectedCheckboxPanel(false, "Sync theme with OS.", 756 x 256, "images/ui/checkbox/checkbox_writing_2_incorrect.png"),
        )),
        Group("Imperative form of verbs", children = listOf(
          OneSelectedCheckboxPanel(true,
                                   """<html>Use 'Next Error' action for high<br/>priority problems only</html>""",
                                   756 x 288,
                                   "images/ui/checkbox/checkbox_writing_3_correct.png"),
          OneSelectedCheckboxPanel(false,
                                   """<html>'Next Error' action goes to high<br/>priority problems only</html>""",
                                   756 x 288,
                                   "images/ui/checkbox/checkbox_writing_3_incorrect.png"),
        )),
        Group("Negation in labels", children = listOf(
          OneSelectedCheckboxPanel(true, "Show mnemonics in menu", 756 x 256, "images/ui/checkbox/checkbox_writing_4_correct.png"),
          OneSelectedCheckboxPanel(false,
                                   "Do not show mnemonics in menu",
                                   756 x 256,
                                   "images/ui/checkbox/checkbox_writing_4_incorrect.png"),
        )),
      )),
    )),

    Group("Built-In Button", children = listOf(
      Group("When to use", children = listOf(
        BuiltInButtonWhenToUseCorrectPanel(),
        BuiltInButtonWhenToUseIncorrectPanel(),
        BuiltInButtonBrowseButtonPanel(),
        BuiltInButtonExpandFieldPanel(),
        BuiltInButtonExpandedFieldPanel(),
        BuiltInButtonListValuesPanel(),
        BuiltInButtonAddValuePanel(),
      )),
      Group("When not to use", children = listOf(
        BuiltInButtonCopyPasteCorrectPanel(),
        BuiltInButtonCopyPasteIncorrectPanel(),
        BuiltInButtonHelpInfoCorrectPanel(),
        BuiltInButtonHelpInfoIncorrectPanel(),
      )),
    )),
  ))


  private val filter = ElementFilter<SandboxTreeNodeBase> {
    it.title.contains(activeFilterText, true)
  }

  private val treeModel = FilteringTreeModel.createModel(SimpleTreeStructure.Impl(SandboxTreeGroup(null, myDisposable, "", treeContent)),
                                                         filter,
                                                         Invoker.forEventDispatchThread(myDisposable),
                                                         myDisposable)

  val tree = object : SimpleTree() {

    override fun updateUI() {
      super.updateUI()

      //updateCachedNodes()
    }
  }.apply {
    selectionModel.selectionMode = TreeSelectionModel.SINGLE_TREE_SELECTION
    isRootVisible = false
    setCellRenderer(SandboxTreeRenderer())
    model = treeModel
    addTreeSelectionListener {
      val newSelectionPath = it.newLeadSelectionPath
      onNodeSelected(if (newSelectionPath == null) null else extractSandboxTreeNode(newSelectionPath.lastPathComponent))
    }
  }

  private val searchTextField = object : SearchTextField("UISandboxDialog.filter.history") {
    init {
      addDocumentListener(object : DocumentAdapter() {
        override fun textChanged(event: DocumentEvent) {
          updatingAlarm.cancelAllRequests()
          updatingAlarm.addRequest(::onFilterUpdated, SEARCH_UPDATE_DELAY)
        }
      })
    }

    override fun preprocessEventForTextField(e: KeyEvent?): Boolean {
      val stroke = KeyStroke.getKeyStrokeForEvent(e)
      when (stroke) {
        KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0, false) -> {
          text = ""
          return true
        }

        KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0, false),
        KeyStroke.getKeyStroke(KeyEvent.VK_UP, 0, false),
        KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, 0, false),
          -> {
          if (textEditor.isFocusOwner) {
            tree.processKeyEvent(e)
            return true
          }
        }
      }

      return super.preprocessEventForTextField(e)
    }
  }

  private val updatingAlarm = Alarm(myDisposable)
  private var activeFilterText = ""
    set(value) {
      if (field != value) {
        field = value
        val selection = (tree.selectedNode as? FilteringTreeStructure.FilteringNode)?.delegate
        treeModel.updateTree(tree, true, selection)
      }
    }

  private var selectedNode: SandboxTreeNodeBase? = null
  internal lateinit var rightPanel: DialogPanel

  internal lateinit var placeholder: Placeholder

  private val breadcrumbs = object : Breadcrumbs() {
    override fun getFontStyle(crumb: Crumb): Int {
      return Font.BOLD
    }
  }

  private lateinit var viewSource: ActionLink

  private val emptyPanel = panel {
    row {
      label(DevkitUiDslBundle.message("sandbox.label.nothing.selected"))
        .align(Align.CENTER)
    }.resizableRow()
  }

  init {
    init()
  }

  override fun createDefaultActions() {
    super.createDefaultActions()
    cancelAction.putValue(Action.NAME, IdeBundle.message("action.close"))
  }

  override fun createActions(): Array<Action> {
    return arrayOf(cancelAction)
  }

  override fun getStyle(): DialogStyle {
    return DialogStyle.COMPACT
  }

  override fun createCenterPanel(): JComponent {
    val leftPanel = panel {
      row {
        val hOffset = DefaultTreeUI.HORIZONTAL_SELECTION_OFFSET
        cell(searchTextField)
          .customize(UnscaledGaps(left = hOffset, right = hOffset))
          .align(AlignX.FILL)
      }
      row {
        cell(ScrollPaneFactory.createScrollPane(tree, true))
          .align(Align.FILL)
      }.resizableRow()
    }

    rightPanel = panel {
      panel {
        row {
          cell(breadcrumbs)
          viewSource = link(DevkitUiDslBundle.message("sandbox.link.label.view.source")) {
            showSources()
          }.align(AlignX.RIGHT)
            .customize(UnscaledGaps.EMPTY)
            .component
        }
      }.customize(UnscaledGaps(top = 10, left = 10, right = 16))

      row {
        placeholder = placeholder()
          .align(Align.FILL)
      }.resizableRow()
    }

    val result = OnePixelSplitter(false, "UISandboxDialog.splitter.proportion", 0.2f).apply {
      firstComponent = leftPanel
      secondComponent = rightPanel
      minimumSize = JBDimension(400, 300)
      preferredSize = JBDimension(1200, 800)
    }

    getPropertyComponent().getValue(SELECTED_TREE_ITEM)?.let {
      selectItem(it.split(TREE_ITEM_PATH_SEPARATOR))
    }
    return result
  }

  fun selectItem(path: List<String>) {
    var currentNode = treeModel.root
    for (item in path) {
      val children = treeModel.getChildren(currentNode)
      val foundChild = children.find { extractSandboxTreeNode(it)?.title == item } ?: break
      currentNode = foundChild
    }

    if (currentNode != null) {
      val filteringNode = ((currentNode as? DefaultMutableTreeNode)?.userObject as? FilteringTreeStructure.FilteringNode) ?: return
      treeModel.select(filteringNode, tree, Consumer {})
    }
  }

  private fun onFilterUpdated() {
    activeFilterText = (searchTextField.text ?: "").trim()
  }

  private fun getPropertyComponent(): PropertiesComponent {
    return if (project == null) PropertiesComponent.getInstance() else PropertiesComponent.getInstance(project)
  }

  private fun onNodeSelected(node: SandboxTreeNodeBase?) {
    selectedNode = node

    when (node) {
      null -> {
        placeholder.component = emptyPanel
      }
      is SandboxTreeGroup -> {
        placeholder.component = createGroupContent(node).apply {
          prepareContent()
        }
      }
      is SandboxTreeLeaf -> {
        val panel = node.createContent()
        panel.prepareContent()
        placeholder.component = if (node.sandboxPanel.isScrollbarNeeded) ScrollPaneFactory.createScrollPane(panel, true) else panel
      }
    }

    fillBreadcrumbs()
    viewSource.isEnabled = selectedNode is SandboxTreeLeaf

    // Don't store when treeModel is disposing while closing the dialog
    if (treeModel.getRoot() != null) {
      getPropertyComponent().setValue(SELECTED_TREE_ITEM, getNodePathString(selectedNode))
    }
  }

  private fun JComponent.prepareContent() {
    border = JBUI.Borders.empty(6, 16, 16, 16)
    putClientProperty(DslComponentProperty.VISUAL_PADDINGS, UnscaledGaps.EMPTY)
  }

  private fun createGroupContent(group: SandboxTreeGroup): JComponent {
    return panel {
      for (child in group.children) {
        row {
          link(child.title) {
            selectItem(getNodePath(child))
          }.customize(UnscaledGaps(bottom = 4))
        }
      }
    }
  }

  //private fun updateCachedNodes() {
  //  TreeUtil.modelTraverser(treeModel).forEach {
  //    val sandboxTreeNode = extractSandboxTreeNode(it)
  //    (sandboxTreeNode as? SandboxTreeLeaf)?.let { sandboxTreeLeaf ->
  //      if (sandboxTreeLeaf.panelCache.isInitialized()) {
  //        val panel = sandboxTreeLeaf.panelCache.value
  //        if (UIUtil.getParentOfType(Window::class.java, panel) == null) {
  //          IJSwingUtilities.updateComponentTreeUI(panel)
  //        }
  //      }
  //    }
  //  }
  //}

  private fun getNodePath(node: SandboxTreeNodeBase?): List<@NlsSafe String> {
    val result = mutableListOf<String>()
    var currentNode = node
    while (currentNode != null && currentNode.title != "") {
      result.add(currentNode.title)
      currentNode = currentNode.parent as SandboxTreeNodeBase?
    }

    if (result.isEmpty()) {
      return result
    }

    return result.reversed()
  }

  private fun fillBreadcrumbs() {
    val crumbs = getNodePath(selectedNode).map {
      Crumb.Impl(null, it, null, null)
    }
    breadcrumbs.setCrumbs(crumbs)
  }

  private fun getNodePathString(node: SandboxTreeNodeBase?): String {
    return getNodePath(node).joinToString(TREE_ITEM_PATH_SEPARATOR)
  }

  private fun showSources() {
    val leaf = selectedNode as? SandboxTreeLeaf ?: return
    showSources(project, Module.DEVKIT_UI_DSL, leaf.sandboxPanel::class.java)
  }
}

private fun extractSandboxTreeNode(node: Any): SandboxTreeNodeBase? {
  return ((node as? DefaultMutableTreeNode)?.userObject as? FilteringTreeStructure.FilteringNode)?.delegate as? SandboxTreeNodeBase
}

private data class Group(val title: String, val children: List<Any>)

internal sealed class SandboxTreeNodeBase(parent: SimpleNode?) : SimpleNode(parent) {

  @get:NlsSafe
  abstract val title: String

  override fun update(presentation: PresentationData) {
    super.update(presentation)

    presentation.clear()
    presentation.addText(title, SimpleTextAttributes.REGULAR_ATTRIBUTES)
  }
}

private class SandboxTreeGroup(parent: SimpleNode?, disposable: Disposable, override val title: String, children: List<Any>) :
  SandboxTreeNodeBase(parent) {

  private val children: Array<SandboxTreeNodeBase>

  init {
    if (children.isEmpty()) {
      throw IllegalArgumentException("Empty children")
    }

    this.children = children.map {
      when (it) {
        is Group -> {
          if (it.children.isEmpty()) {
            throw IllegalArgumentException("Empty group in $it")
          }
          SandboxTreeGroup(this, disposable, it.title, it.children)
        }
        is UISandboxPanel -> {
          SandboxTreeLeaf(this, disposable, it)
        }
        else -> {
          throw IllegalArgumentException("Invalid child type $it")
        }
      }
    }.toTypedArray()
  }

  override fun getChildren(): Array<SandboxTreeNodeBase> {
    return children
  }
}

internal class SandboxTreeLeaf(parent: SimpleNode?, val disposable: Disposable, val sandboxPanel: UISandboxPanel) :
  SandboxTreeNodeBase(parent) {

  override val title: String = sandboxPanel.title

  fun createContent(): JComponent = sandboxPanel.createContent(disposable)

  override fun getChildren(): Array<SimpleNode> = NO_CHILDREN
}

private class SandboxTreeRenderer : NodeRenderer() {
  private val internalBadge = Badge(DevkitUiDslBundle.message("sandbox.label.internal"), ColorType.PURPLE_SECONDARY)

  override fun customizeCellRenderer(
    tree: JTree,
    value: Any?,
    selected: Boolean,
    expanded: Boolean,
    leaf: Boolean,
    row: Int,
    hasFocus: Boolean,
  ) {
    super.customizeCellRenderer(tree, value, selected, expanded, leaf, row, hasFocus)

    isIconOnTheRight = true
    iconTextGap = JBUIScale.scale(6)

    if (value != null) {
      val node = extractSandboxTreeNode(value)
      if (node is SandboxTreeLeaf) {
        if (node.sandboxPanel.isInternalApi) {
          setIcon(internalBadge)
        }
      }
    }
  }
}
