// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.merge

import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.ex.CustomComponentAction
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.impl.LaterInvocator
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.VcsBundle
import com.intellij.openapi.vcs.VcsConfiguration
import com.intellij.openapi.vcs.changes.ui.ChangesBrowserNode
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RunInEdt
import com.intellij.testFramework.junit5.RunMethodInEdt
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.ui.ClientProperty
import com.intellij.ui.SimpleColoredComponent
import com.intellij.ui.dsl.builder.components.DslLabel
import com.intellij.ui.render.RenderingUtil
import com.intellij.util.ui.ColumnInfo
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.tree.TreeUtil
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.Component
import java.awt.Container
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JRootPane
import javax.swing.UIManager
import javax.swing.tree.DefaultMutableTreeNode

@TestApplication
@Suppress("DEPRECATION")
@RunInEdt(allMethods = false)
internal class MultipleFileMergePanelTest {
  private val projectFixture = projectFixture()
  private val project: Project get() = projectFixture.get()

  @Test
  @RunMethodInEdt
  fun resolveActionsRenderAsDialogButtonsAndUseMergeResolveContext(@TestDisposable disposable: Disposable) {
    val file = LightVirtualFile("conflicts/sample.txt", "text")
    val action = TestResolveAction("Resolve with Agent")
    ExtensionTestUtil.maskExtensions(MergeResolveActionProvider.EP_NAME, listOf(TestProvider(action)), disposable)
    var closeRequested = false
    val panel = createPanel(createModel(disposable, file), closeSourceUi = { closeRequested = true })

    val centerComponent = panel.centerComponent
    panel.onSelectionChanged(listOf(file))
    val button = UIUtil.findComponentsOfType(centerComponent, JButton::class.java).single { it.text == "Resolve with Agent" }

    assertTrue(button.isVisible)
    assertTrue(button.isEnabled)
    assertNotNull(button.border)
    button.doClick()

    val context = action.performedContext
    assertNotNull(context)
    assertSame(project, context!!.project)
    assertEquals(listOf(file), context.selectionHintFiles)
    assertTrue(context.isContextValid())
    assertFalse(closeRequested)
    context.closeSourceUi()
    assertTrue(closeRequested)
  }

  @Test
  @RunMethodInEdt
  fun selectionDependentResolveActionAppearsAfterSelectionChanges(@TestDisposable disposable: Disposable) {
    val file = LightVirtualFile("conflicts/sample.txt", "text")
    val action = TestResolveAction("Resolve Selected", visibleWhenSelectionExists = true)
    ExtensionTestUtil.maskExtensions(MergeResolveActionProvider.EP_NAME, listOf(TestProvider(action)), disposable)
    val panel = createPanel(createModel(disposable, file))

    val centerComponent = panel.centerComponent
    panel.onSelectionChanged(emptyList())
    assertTrue(UIUtil.findComponentsOfType(centerComponent, JButton::class.java).none { it.text == "Resolve Selected" && it.isVisible })

    panel.onSelectionChanged(listOf(file))
    val button = UIUtil.findComponentsOfType(centerComponent, JButton::class.java).single { it.text == "Resolve Selected" }
    assertTrue(button.isVisible)
    button.doClick()

    assertEquals(listOf(file), action.performedContext?.selectionHintFiles)
  }

  @Test
  @RunMethodInEdt
  fun resolveActionButtonsFollowProviderOrder(@TestDisposable disposable: Disposable) {
    ExtensionTestUtil.maskExtensions(MergeResolveActionProvider.EP_NAME,
                                     listOf(TestProvider(TestResolveAction("Second"), order = 10),
                                            TestProvider(TestResolveAction("First"), order = -1)),
                                     disposable)
    val panel = createPanel(createModel(disposable, LightVirtualFile("conflicts/sample.txt", "text")))

    val buttons = UIUtil.findComponentsOfType(panel.centerComponent, JButton::class.java)
      .filter { it.text == "First" || it.text == "Second" }
    assertEquals(listOf("First", "Second"), buttons.map(JButton::getText))
  }

  @Test
  @RunMethodInEdt
  fun disabledResolveActionButtonStaysVisible(@TestDisposable disposable: Disposable) {
    val action = TestResolveAction("Resolve with Agent", enabled = false)
    ExtensionTestUtil.maskExtensions(MergeResolveActionProvider.EP_NAME, listOf(TestProvider(action)), disposable)
    val panel = createPanel(createModel(disposable, LightVirtualFile("conflicts/sample.txt", "text")))

    val button = UIUtil.findComponentsOfType(panel.centerComponent, JButton::class.java).single { it.text == "Resolve with Agent" }
    assertTrue(button.isVisible)
    assertFalse(button.isEnabled)
  }

  @Test
  @RunMethodInEdt
  fun resolveActionCustomComponentIsRenderedAndClickable(@TestDisposable disposable: Disposable) {
    val action = TestCustomComponentResolveAction("Resolve with Agent")
    ExtensionTestUtil.maskExtensions(MergeResolveActionProvider.EP_NAME, listOf(TestProvider(action)), disposable)
    val panel = createPanel(createModel(disposable, LightVirtualFile("conflicts/sample.txt", "text")))

    val centerComponent = panel.centerComponent
    val button = UIUtil.findComponentsOfType(centerComponent, JButton::class.java).single { it.text == "Resolve with Agent" }
    centerComponent.size = centerComponent.preferredSize
    layoutRecursively(centerComponent)

    assertTrue(button.isVisible)
    assertTrue(button.width > 0)
    assertTrue(button.height > 0)
    button.doClick()
    assertTrue(action.performed)
  }

  @Test
  @RunMethodInEdt
  fun acceptAndFinishButtonCallsTheDialog() {
    val file = LightVirtualFile("conflicts/sample.txt", "text")
    var acceptAndFinishRequested = false
    // A processed file enables the accept button and puts the dialog in the "all reviewed" (two-button) state
    val processed = ConflictFileState(file, isProcessed = true, canMerge = true, canAcceptRevision = true, changes = null)
    val panel = createPanel(MutableStateFlow(MergeConflictsState(listOf(processed))),
                            onAcceptAndFinish = { acceptAndFinishRequested = true })

    val south = panel.southComponent
    panel.onSelectionChanged(listOf(file))

    val acceptButton = UIUtil.findComponentsOfType(south, JButton::class.java)
      .single { it.text == VcsBundle.message("multiple.file.iterative.merge.accept.finish") }
    assertTrue(acceptButton.isEnabled)

    acceptButton.doClick()

    assertTrue(acceptAndFinishRequested)
  }

  @Test
  @RunMethodInEdt
  fun resolveButtonIsDisabledForFileThatCannotBeMerged(@TestDisposable disposable: Disposable) {
    val file = LightVirtualFile("conflicts/submodule", "")
    val panel = createPanel(createModel(disposable, file, UnmergeableMergeProvider))

    val south = panel.southComponent
    panel.onSelectionChanged(listOf(file))

    val resolveButton = UIUtil.findComponentsOfType(south, JButton::class.java)
      .single { it.text == VcsBundle.message("multiple.file.iterative.merge.resolve.manually") }
    assertFalse(resolveButton.isEnabled)
  }

  @Test
  @RunMethodInEdt
  fun selectedFileNameUsesFocusedSelectionForegroundWhileTableHasFocus(@TestDisposable disposable: Disposable) {
    val file = LightVirtualFile("sample.txt", "text")
    val table = createPanel(createModel(disposable, file)).table
    // A headless table never has the focus. This property makes the table paint its selection as focused.
    ClientProperty.put(table, RenderingUtil.ALWAYS_PAINT_SELECTION_AS_FOCUSED, true)
    val forceFocusedSelectionForeground = UIManager.get(FORCE_FOCUSED_SELECTION_FOREGROUND)
    UIManager.put(FORCE_FOCUSED_SELECTION_FOREGROUND, true)
    try {
      val renderer = table.tree.cellRenderer.getTreeCellRendererComponent(
        table.tree, ChangesBrowserNode.createFile(project, file), true, false, true, 0, false) as SimpleColoredComponent

      var fileNameForeground: Color? = null
      val iterator = renderer.iterator()
      while (iterator.hasNext()) {
        if (iterator.next() == file.name) fileNameForeground = iterator.textAttributes.fgColor
      }
      assertEquals(UIUtil.getTreeSelectionForeground(true), fileNameForeground)
    }
    finally {
      UIManager.put(FORCE_FOCUSED_SELECTION_FOREGROUND, forceFocusedSelectionForeground)
    }
  }

  @Test
  fun panelShowsTheRunOfResolveAllSimpleConflictsDuringModalProgress(): Unit = timeoutRunBlocking {
    val file = LightVirtualFile("conflicts/sample.txt", "text")
    val state = MutableStateFlow(createState(file))
    withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
      val panel = createPanel(state)
      val resolveButton = UIUtil.findComponentsOfType(panel.centerComponent, JButton::class.java)
        .single { it.text == VcsBundle.message("multiple.file.iterative.merge.resolve.automatically") }
      // The modality of the dialog. A modal progress of the dialog blocks a coroutine with this modality.
      val rendering = launch(ModalityState.nonModal().asContextElement(), start = CoroutineStart.UNDISPATCHED) {
        panel.renderStateChanges()
      }
      val modalProgress = Any()
      LaterInvocator.enterModal(modalProgress)
      try {
        state.update { it.copy(autoResolve = AutoResolveState.Running) }
        yield()

        assertEquals(VcsBundle.message("multiple.file.merge.dialog.progress.title.resolving.conflicts"), resolveButton.text)
        assertFalse(panel.table.isEnabled)
      }
      finally {
        LaterInvocator.leaveModal(modalProgress)
        rendering.cancel()
      }
    }
  }

  @Test
  @RunMethodInEdt
  fun resultOfResolveAllSimpleConflictsStaysHiddenUntilTheNextRun() {
    val file = LightVirtualFile("conflicts/sample.txt", "text")
    val result = AutoResolveState.Finished(resolvedChanges = 1, unresolvedChanges = 0, filesWithUnresolvedChanges = 0, canRunAgain = false)
    val state = MutableStateFlow(createState(file).copy(autoResolve = result))
    val panel = createPanel(state)
    panel.onSelectionChanged(listOf(file))
    val allResolved = VcsBundle.message("multiple.file.iterative.merge.status.all.resolved")
    assertTrue(panel.showsStatus(allResolved))

    // Opening a file hides the result
    UIUtil.findComponentsOfType(panel.southComponent, JButton::class.java)
      .single { it.text == VcsBundle.message("multiple.file.iterative.merge.resolve.manually") }
      .doClick()
    assertFalse(panel.showsStatus(allResolved))

    // Revert Resolution publishes a copy of the result
    state.update { it.copy(autoResolve = it.autoResolve.allowingRunAgain()) }
    panel.onSelectionChanged(listOf(file))
    assertFalse(panel.showsStatus(allResolved))
  }

  @Test
  @RunMethodInEdt
  fun controlsAreDisabledWhileAnOperationRuns() {
    val file = LightVirtualFile("conflicts/sample.txt", "text")
    val changes = MergeChangesState(all = 2, resolved = 0, resolvedConflicts = 0, hasAutoResolvableChanges = true, isReviewed = false)
    val idle = MergeConflictsState(listOf(ConflictFileState(file, isProcessed = false, canMerge = true, canAcceptRevision = true, changes)))
    val state = MutableStateFlow(idle)
    val panel = createPanel(state)
    val resolveAutomatically = UIUtil.findComponentsOfType(panel.centerComponent, JButton::class.java)
      .single { it.text == VcsBundle.message("multiple.file.iterative.merge.resolve.automatically") }
    val resolveManually = UIUtil.findComponentsOfType(panel.southComponent, JButton::class.java)
      .single { it.text == VcsBundle.message("multiple.file.iterative.merge.resolve.manually") }
    panel.onSelectionChanged(listOf(file))
    assertTrue(panel.table.isEnabled && resolveAutomatically.isEnabled && resolveManually.isEnabled)

    state.value = idle.copy(isOperationRunning = true)
    panel.onSelectionChanged(listOf(file))

    assertFalse(panel.table.isEnabled)
    assertFalse(resolveAutomatically.isEnabled)
    assertFalse(resolveManually.isEnabled)
  }

  /**
   * A contributed action can close the dialog, so it is disabled while an operation runs. It stays visible, so the row keeps its layout.
   */
  @Test
  @RunMethodInEdt
  fun resolveActionsAreDisabledWhileAnOperationRuns(@TestDisposable disposable: Disposable) {
    ExtensionTestUtil.maskExtensions(MergeResolveActionProvider.EP_NAME,
                                     listOf(TestProvider(TestResolveAction("Resolve with Agent")),
                                            TestProvider(TestCustomComponentResolveAction("Resolve Custom"), order = 1)),
                                     disposable)
    val file = LightVirtualFile("conflicts/sample.txt", "text")
    val idle = createState(file)
    val state = MutableStateFlow(idle)
    val panel = createPanel(state)
    val buttons = UIUtil.findComponentsOfType(panel.centerComponent, JButton::class.java)
      .filter { it.text == "Resolve with Agent" || it.text == "Resolve Custom" }
    assertEquals(2, buttons.size)
    panel.onSelectionChanged(listOf(file))
    assertTrue(buttons.all { it.isVisible && it.isEnabled })

    state.value = idle.copy(isOperationRunning = true)
    panel.onSelectionChanged(listOf(file))
    assertTrue(buttons.all { it.isVisible && !it.isEnabled })

    state.value = idle
    panel.onSelectionChanged(listOf(file))
    assertTrue(buttons.all { it.isVisible && it.isEnabled })
  }

  @Test
  @RunMethodInEdt
  fun inlineAcceptButtonShowsOnlyForFileWhoseRevisionCanBeAccepted() {
    val acceptable = LightVirtualFile("conflicts/acceptable.txt", "text")
    val unacceptable = LightVirtualFile("conflicts/unacceptable.txt", "text")
    val state = MutableStateFlow(MergeConflictsState(listOf(
      ConflictFileState(acceptable, isProcessed = false, canMerge = true, canAcceptRevision = true, changes = null),
      ConflictFileState(unacceptable, isProcessed = false, canMerge = false, canAcceptRevision = false, changes = null),
    )))
    val panel = createPanel(state, createConflictsColumns(MergeDialogCustomizer(), TwoColumnMergeSession))

    assertTrue(panel.showsInlineAcceptButton(acceptable))
    assertFalse(panel.showsInlineAcceptButton(unacceptable))
  }

  @Test
  @RunMethodInEdt
  fun groupingChangeKeepsTheSelectedFiles() {
    val files = (1..3).map { LightVirtualFile("conflicts/file$it.txt", "text") }
    val state = MutableStateFlow(createState(*files.toTypedArray()))
    val panel = createPanel(state)
    val tree = panel.table.tree
    val selectedFiles = listOf(files[2], files[0])
    tree.selectionPaths = selectedFiles
      .map { file -> TreeUtil.getPathFromRoot(TreeUtil.findNodeWithObject(tree.model.root as DefaultMutableTreeNode, file)!!) }
      .toTypedArray()

    state.update { it.copy(isGroupedByDirectory = true) }
    // A headless panel never shows, so only a change of the selection renders it
    panel.onSelectionChanged(panel.table.selectedFiles)

    assertEquals(selectedFiles.toSet(), panel.table.selectedFiles.toSet())
  }

  /** Creates a model that runs no operation in these tests. */
  private fun createModel(disposable: Disposable, file: VirtualFile, provider: MergeProvider = EmptyMergeProvider): MultipleFileMergeModel =
    MultipleFileMergeModel(project = project,
                           files = listOf(file),
                           mergeProvider = provider,
                           mergeDialogCustomizer = MergeDialogCustomizer(),
                           vcsConfiguration = VcsConfiguration.getInstance(project),
                           beforeResolve = { true },
                           modalTaskOwner = ModalTaskOwner.project(project),
                           parentDisposable = disposable)

  private fun createPanel(
    model: MultipleFileMergeModel,
    onAcceptAndFinish: () -> Unit = {},
    closeSourceUi: () -> Unit = {},
  ): MultipleFileMergePanel =
    createPanel(model.state, createConflictsColumns(MergeDialogCustomizer(), model.mergeSession), onAcceptAndFinish, closeSourceUi)

  private fun createPanel(
    state: StateFlow<MergeConflictsState>,
    columns: Array<ColumnInfo<*, *>> =
      createConflictsColumns(MergeDialogCustomizer(), EmptyMergeProvider.createMergeSession(state.value.files.map { it.file })),
    onAcceptAndFinish: () -> Unit = {},
    closeSourceUi: () -> Unit = {},
  ): MultipleFileMergePanel = MultipleFileMergePanel(
    project = project,
    state = state,
    columns = columns,
    mergeDialogCustomizer = MergeDialogCustomizer(),
    rootPane = JRootPane(),
    onClose = {},
    onAcceptAndFinish = onAcceptAndFinish,
    closeSourceUi = closeSourceUi,
    acceptSideForSelection = { _, _, _ -> },
    revertResolution = { false },
    showMergeViewers = { _, _ -> },
    preloadFirstFileToOpen = {},
    resolveAutomatically = {},
    setGroupedByDirectory = {},
  )

  private fun createState(vararg files: VirtualFile): MergeConflictsState =
    MergeConflictsState(files.map { ConflictFileState(it, isProcessed = false, canMerge = true, canAcceptRevision = true, changes = null) })

  private fun MultipleFileMergePanel.showsStatus(text: String): Boolean =
    UIUtil.findComponentsOfType(centerComponent, DslLabel::class.java).any { it.text.contains(text) }

  /** Selects the [file] and renders its cell in the yours column, where the inline Accept button is. */
  private fun MultipleFileMergePanel.showsInlineAcceptButton(file: VirtualFile): Boolean {
    onSelectionChanged(listOf(file))
    val row = (0 until table.rowCount).single { MergeUIUtil.getFileAtRow(table, it) == file }
    val cell = table.getCellRenderer(row, 1).getTableCellRendererComponent(table, null, true, false, row, 1) as JComponent
    return UIUtil.findComponentsOfType(cell, JButton::class.java).single().isVisible
  }

  private fun layoutRecursively(component: Component) {
    component.doLayout()
    if (component is Container) {
      component.components.forEach(::layoutRecursively)
    }
  }

  private class TestProvider(
    override val action: DumbAwareAction,
    override val order: Int = 0,
  ) : MergeResolveActionProvider

  private class TestResolveAction(
    text: String,
    private val enabled: Boolean = true,
    private val visibleWhenSelectionExists: Boolean = false,
  ) : DumbAwareAction(text) {
    var performedContext: MergeResolveActionContext? = null
      private set

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
      val context = e.getData(MergeResolveActionContext.KEY)
      e.presentation.isVisible = context?.isContextValid() == true &&
                                 (!visibleWhenSelectionExists || context.selectionHintFiles.isNotEmpty())
      e.presentation.isEnabled = enabled
    }

    override fun actionPerformed(e: AnActionEvent) {
      performedContext = e.getData(MergeResolveActionContext.KEY)
    }
  }

  private class TestCustomComponentResolveAction(text: String) : DumbAwareAction(text), CustomComponentAction {
    var performed: Boolean = false
      private set

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
      e.presentation.isVisible = e.getData(MergeResolveActionContext.KEY)?.isContextValid() == true
    }

    override fun createCustomComponent(presentation: Presentation, place: String): JComponent {
      return JButton().also { button ->
        button.addActionListener {
          performed = true
        }
      }
    }

    override fun actionPerformed(e: AnActionEvent) {
    }

    override fun updateCustomComponent(component: JComponent, presentation: Presentation) {
      (component as? JButton)?.apply {
        isVisible = presentation.isVisible
        text = presentation.text
        isEnabled = presentation.isEnabled
      }
    }
  }
}

private object EmptyMergeProvider : MergeProvider {
  override fun loadRevisions(file: VirtualFile): MergeData = MergeData().apply {
    ORIGINAL = ByteArray(0)
    CURRENT = ByteArray(0)
    LAST = ByteArray(0)
  }

  override fun conflictResolvedForFile(file: VirtualFile) {}

  override fun isBinary(file: VirtualFile): Boolean = false
}

/** A session with the yours and the theirs columns, which hold the inline Accept buttons. */
private object TwoColumnMergeSession : MergeSession {
  override fun getMergeInfoColumns(): Array<ColumnInfo<out Any?, out Any?>> = arrayOf(EmptyColumn("Yours"), EmptyColumn("Theirs"))

  override fun canMerge(file: VirtualFile): Boolean = true

  override fun conflictResolvedForFile(file: VirtualFile, resolution: MergeSession.Resolution) {}
}

private class EmptyColumn(name: String) : ColumnInfo<VirtualFile, String>(name) {
  override fun valueOf(item: VirtualFile): String = ""
}

/** A provider whose session cannot merge any file by its content, as Git for a submodule. */
private object UnmergeableMergeProvider : MergeProvider2 {
  override fun loadRevisions(file: VirtualFile): MergeData = throw AssertionError("A file that cannot be merged must not load revisions")

  override fun conflictResolvedForFile(file: VirtualFile) {}

  override fun isBinary(file: VirtualFile): Boolean = false

  override fun createMergeSession(files: List<VirtualFile>): MergeSession = object : MergeSession {
    override fun getMergeInfoColumns(): Array<ColumnInfo<out Any?, out Any?>> = arrayOf()

    override fun canMerge(file: VirtualFile): Boolean = false

    override fun conflictResolvedForFile(file: VirtualFile, resolution: MergeSession.Resolution) {}
  }
}

private const val FORCE_FOCUSED_SELECTION_FOREGROUND = "Tree.forceFocusedSelectionForeground"
