// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileChooser.universal

import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionToolbar
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.ex.CustomComponentAction
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.UI
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.ui.ComponentUtil
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.withForcedRespectIsShowingClientProperty
import com.intellij.util.ui.withShowingChanged
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.Container
import java.awt.Dimension
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JTabbedPane
import javax.swing.JTree
import javax.swing.SwingUtilities
import kotlin.time.Duration.Companion.seconds

private val TEST_TIMEOUT = 40.seconds

/**
 * Tests that the chooser shows the toolbar actions of a contributor in a row of the tab of the contributor, above the path field.
 * Also tests the delete action of the panel on a local temporary directory.
 */
@TestApplication
class UniversalFileChooserToolbarActionsTest {
  private val projectFixture = projectFixture()

  private val disposable: Disposable = Disposer.newDisposable()

  @TempDir
  lateinit var tempDir: Path

  @AfterEach
  fun disposePanel(): Unit = timeoutRunBlocking(TEST_TIMEOUT) {
    // The tree model of the chooser requires the UI thread for its disposal.
    withContext(Dispatchers.UI) { Disposer.dispose(disposable) }
  }

  private class TestAction : AnAction("Test Action") {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

    override fun actionPerformed(e: AnActionEvent) {}
  }

  /** An action with a custom component. The component has the preferred size [preferredSize], and [resize] changes it. */
  private class SizedAction : AnAction("Sized Action"), CustomComponentAction {
    /** EDT only. */
    var preferredSize = Dimension(0, 0)
    private var component: JComponent? = null

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun actionPerformed(e: AnActionEvent) {}

    override fun createCustomComponent(presentation: Presentation, place: String): JComponent {
      val created = object : JPanel() {
        override fun getPreferredSize(): Dimension = this@SizedAction.preferredSize
      }
      component = created
      return created
    }

    fun resize(newSize: Dimension) {
      preferredSize = newSize
      component!!.revalidate()
    }
  }

  private class TestContributor(
    override val tabTitle: String,
    private val actions: List<AnAction> = emptyList(),
    private val failure: Throwable? = null,
  ) : UniversalFileChooserContributor {
    val actionCalls = AtomicInteger()

    override suspend fun getRoots(): List<UniversalFileChooserContributor.Root> = emptyList()

    override fun getToolbarActions(): List<AnAction> {
      actionCalls.incrementAndGet()
      failure?.let { throw it }
      return actions
    }

    override suspend fun getMountStatus(path: Path): UniversalFileChooserContributor.MountStatus =
      UniversalFileChooserContributor.MountStatus.Permanent

    override fun ownsPath(path: Path): Boolean = false
  }

  /** A contributor with the single root [root] on the local file system. */
  private class LocalContributor(private val root: Path) : UniversalFileChooserContributor {
    override val tabTitle: String = "Local"

    override suspend fun getRoots(): List<UniversalFileChooserContributor.Root> =
      listOf(UniversalFileChooserContributor.asDefaultRoot(root))

    override suspend fun getMountStatus(path: Path): UniversalFileChooserContributor.MountStatus =
      UniversalFileChooserContributor.MountStatus.Permanent

    override fun ownsPath(path: Path): Boolean = path.startsWith(root)
  }

  private suspend fun createPanel(
    vararg contributors: UniversalFileChooserContributor,
    extraToolbarActions: ActionGroup = DefaultActionGroup(),
  ): UniversalFileChooser.Panel =
    withContext(Dispatchers.UI) {
      UniversalFileChooser.Panel(disposable, FileChooserDescriptor(true, true, false, false), projectFixture.get(),
                                 okAction = {}, contributors = contributors.toList(), extraToolbarActions = extraToolbarActions)
    }

  private suspend fun findToolbar(panel: UniversalFileChooser.Panel, place: String): ActionToolbar = withContext(Dispatchers.UI) {
    UIUtil.uiTraverser(panel).filter(ActionToolbar::class.java).first { it.place == place }
  }

  private suspend fun findTabToolbars(panel: UniversalFileChooser.Panel): List<ActionToolbar> = withContext(Dispatchers.UI) {
    UIUtil.uiTraverser(panel).filter(ActionToolbar::class.java).filter { it.place == "UniversalFileChooserTabToolbar" }.toList()
  }

  /** The panel is not shown, so the test updates the toolbar one time. The function returns when the update ends. */
  private suspend fun updateToolbar(toolbar: ActionToolbar) {
    val update = withContext(Dispatchers.UI) { toolbar.updateActionsAsync() }
    withContext(Dispatchers.Default) { update.get(15, TimeUnit.SECONDS) }
  }

  /** Waits at most 15 seconds, without a block of the EDT, until the condition holds on the EDT. */
  private suspend fun awaitOnEdt(what: String, condition: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
    while (System.nanoTime() < deadline) {
      if (withContext(Dispatchers.UI) { condition() }) return
      delay(50)
    }
    throw AssertionError("The condition did not hold in 15 seconds: $what")
  }

  private fun layoutTree(container: Container) {
    container.doLayout()
    for (child in container.components) {
      if (child is Container) layoutTree(child)
    }
  }

  private suspend fun selectTab(panel: UniversalFileChooser.Panel, tabIndex: Int) {
    withContext(Dispatchers.UI) { UIUtil.findComponentOfType(panel, JTabbedPane::class.java)!!.selectedIndex = tabIndex }
  }

  private suspend fun tabComponent(panel: UniversalFileChooser.Panel, tabIndex: Int): JComponent = withContext(Dispatchers.UI) {
    UIUtil.findComponentOfType(panel, JTabbedPane::class.java)!!.getComponentAt(tabIndex) as JComponent
  }

  @Test
  fun `a toolbar action of a contributor shows in the row of its own tab only`(): Unit = timeoutRunBlocking(TEST_TIMEOUT) {
    val action = TestAction()
    val withAction = TestContributor("With action", listOf(action))
    val without = TestContributor("Without action")
    val panel = createPanel(withAction, without, extraToolbarActions = DefaultActionGroup(TestAction()))
    // The chooser asks each contributor when it creates the tab, also for a tab that is not active.
    assertThat(withAction.actionCalls.get()).isEqualTo(1)
    assertThat(without.actionCalls.get()).isEqualTo(1)

    val rows = findTabToolbars(panel)
    assertThat(rows).hasSize(1)
    val row = rows.single()
    updateToolbar(row)
    awaitOnEdt("the row shows the action") { action in row.actions }
    val topToolbar = findToolbar(panel, "UniversalFileChooserTopToolbar")
    updateToolbar(topToolbar)
    withContext(Dispatchers.UI) {
      assertThat(topToolbar.actions).doesNotContain(action)
      assertThat(row.targetComponent).isNotNull
      assertThat(SwingUtilities.isDescendingFrom(row.component, tabComponent(panel, 0))).isTrue
      assertThat(SwingUtilities.isDescendingFrom(row.component, tabComponent(panel, 1))).isFalse
    }
    // A change of the tab does not ask again.
    selectTab(panel, 1)
    selectTab(panel, 0)
    assertThat(withAction.actionCalls.get()).isEqualTo(1)
    assertThat(without.actionCalls.get()).isEqualTo(1)
  }

  @Test
  fun `a row on a showing window fills itself without a manual update`(): Unit = timeoutRunBlocking(TEST_TIMEOUT) {
    withForcedRespectIsShowingClientProperty {
      val action = TestAction()
      val panel = createPanel(TestContributor("With action", listOf(action)), TestContributor("Without action"))
      val row = findTabToolbars(panel).single()
      val window = JPanel()
      withContext(Dispatchers.UI) {
        ComponentUtil.forceMarkAsShowing(window, true)
        withShowingChanged { window.add(panel) }
        // A window without a peer does not call addNotify of its children.
        row.component.addNotify()
      }
      try {
        awaitOnEdt("the row shows the action without a manual update") { action in row.actions }
      }
      finally {
        // The toolbar listens to the keymap while it shows. Removing the panel from the window ends that.
        withContext(Dispatchers.UI) {
          withShowingChanged { window.remove(panel) }
          row.component.removeNotify()
        }
      }
    }
  }

  @Test
  fun `a contributor that throws is asked one time and does not hide the row of another tab`() {
    val errors = CopyOnWriteArrayList<Throwable>()
    val processor = object : LoggedErrorProcessor() {
      override fun processError(category: String, message: String, details: Array<String>, t: Throwable?): Set<Action> {
        errors.add(t ?: AssertionError(message))
        return Action.NONE
      }
    }
    LoggedErrorProcessor.executeWith<Throwable>(processor) {
      timeoutRunBlocking(TEST_TIMEOUT) {
        val action = TestAction()
        val broken = TestContributor("Broken", failure = IllegalStateException("broken contributor"))
        val working = TestContributor("Working", listOf(action))
        val panel = createPanel(broken, working)

        val row = findTabToolbars(panel).single()
        updateToolbar(row)
        awaitOnEdt("the row shows the action") { action in row.actions }
        withContext(Dispatchers.UI) {
          assertThat(SwingUtilities.isDescendingFrom(row.component, tabComponent(panel, 1))).isTrue
        }
        selectTab(panel, 1)
        selectTab(panel, 0)
        selectTab(panel, 1)
        assertThat(broken.actionCalls.get()).isEqualTo(1)
        assertThat(working.actionCalls.get()).isEqualTo(1)
      }
    }
    assertThat(errors).hasSize(1)
    assertThat(errors.single()).hasMessage("broken contributor")
  }

  @Test
  fun `the row takes no height while its component has no size and takes its height when the component gets a size`(): Unit =
    timeoutRunBlocking(TEST_TIMEOUT) {
      val action = SizedAction()
      val panel = createPanel(TestContributor("Sized", listOf(action)), TestContributor("Other"))
      val row = findTabToolbars(panel).single()
      val tab = tabComponent(panel, 0)
      val holder = withContext(Dispatchers.UI) { row.component.parent as JComponent }

      // The toolbar does not wrap, so its minimum size is empty. The test checks the minimum height only for a row without content.
      suspend fun assertHolderHeight(expectedHeight: Int, what: String) {
        withContext(Dispatchers.UI) {
          assertThat(holder.preferredSize.height).describedAs("preferred height of the row $what").isEqualTo(expectedHeight)
          if (expectedHeight == 0) assertThat(holder.minimumSize.height).describedAs("minimum height of the row $what").isEqualTo(0)
        }
      }
      // Before the first update, the toolbar has no component of the action.
      assertHolderHeight(0, "before the first update")
      updateToolbar(row)
      awaitOnEdt("the row has its component") { row.component.componentCount == 1 }
      assertHolderHeight(0, "with a component without a size")

      /**
       * Lays out the tab, and returns the height of the row and the top of the rest of the tab below the border of the tab.
       * The row and the rest of the tab have the same left edge.
       * The panel has no window, so `validate` does nothing. The test calls `doLayout` for each container of the tab.
       */
      suspend fun layoutTab(): Pair<Int, Int> = withContext(Dispatchers.UI) {
        tab.setSize(600, 400)
        layoutTree(tab)
        val rest = tab.components.single { it !== holder }
        assertThat(holder.x).isEqualTo(rest.x)
        assertThat(row.component.x).isEqualTo(0)
        holder.height to rest.y - tab.insets.top
      }

      val (hiddenHeight, hiddenTop) = layoutTab()
      assertThat(hiddenHeight).isEqualTo(0)
      assertThat(hiddenTop).isEqualTo(0)

      withContext(Dispatchers.UI) { action.resize(Dimension(120, 30)) }
      assertHolderHeight(30, "with a component with a size")
      val (shownHeight, shownTop) = layoutTab()
      assertThat(shownHeight).isEqualTo(30)
      assertThat(shownTop).isEqualTo(30)

      withContext(Dispatchers.UI) { action.resize(Dimension(0, 0)) }
      assertHolderHeight(0, "with a component that lost its size")
      val (hiddenAgainHeight, hiddenAgainTop) = layoutTab()
      assertThat(hiddenAgainHeight).isEqualTo(0)
      assertThat(hiddenAgainTop).isEqualTo(0)
    }

  /** Makes a panel with the root `root` in [tempDir], and waits until the tree shows the root. */
  private suspend fun createLocalPanel(): Pair<UniversalFileChooser.Panel, Path> {
    val root = Files.createDirectories(tempDir.resolve("root"))
    val panel = createPanel(LocalContributor(root))
    val tree = withContext(Dispatchers.UI) { UIUtil.findComponentOfType(panel, JTree::class.java)!! }
    awaitOnEdt("the tree shows the root") { tree.rowCount == 1 && tree.getPathForRow(0).lastPathComponent is NioFileNode }
    return panel to root
  }

  private suspend fun selectFile(panel: UniversalFileChooser.Panel, file: Path) {
    withContext(Dispatchers.UI) { panel.navigateToFile(file) }
    awaitOnEdt("the panel selects ${file.fileName}") { panel.getSelectedFiles() == listOf(file) }
  }

  private suspend fun findDeleteAction(panel: UniversalFileChooser.Panel): DeleteFileAction = withContext(Dispatchers.UI) {
    ActionUtil.getActions(panel).filterIsInstance<DeleteFileAction>().single()
  }

  /** Updates [action] on a background thread, as the action system does for an action with [ActionUpdateThread.BGT]. */
  private suspend fun isEnabled(action: AnAction): Boolean = withContext(Dispatchers.Default) {
    val event = ActionUtil.createEmptyEvent()
    action.update(event)
    event.presentation.isEnabled
  }

  @Test
  fun `the panel registers the delete action with the shortcut of the platform Delete action`(): Unit = timeoutRunBlocking(TEST_TIMEOUT) {
    val (panel, _) = createLocalPanel()
    val action = findDeleteAction(panel)
    withContext(Dispatchers.UI) {
      val platformShortcuts = ActionManager.getInstance().getAction(IdeActions.ACTION_DELETE).shortcutSet.shortcuts
      assertThat(platformShortcuts).isNotEmpty
      assertThat(action.shortcutSet.shortcuts).containsExactly(*platformShortcuts)
    }
  }

  @Test
  fun `the delete action is enabled for a writable file and disabled for a root`(): Unit = timeoutRunBlocking(TEST_TIMEOUT) {
    val (panel, root) = createLocalPanel()
    val file = Files.createFile(root.resolve("file.txt"))
    val action = findDeleteAction(panel)

    selectFile(panel, file)
    assertThat(isEnabled(action)).describedAs("the delete action for a writable file").isTrue()

    selectFile(panel, root)
    assertThat(isEnabled(action)).describedAs("the delete action for a root").isFalse()
  }

  @Test
  fun `the delete action deletes the selected file after the confirmation`(): Unit = timeoutRunBlocking(TEST_TIMEOUT) {
    val (panel, root) = createLocalPanel()
    val file = Files.createFile(root.resolve("file.txt"))
    val action = findDeleteAction(panel)
    selectFile(panel, file)

    val confirmations = AtomicInteger()
    val testDialog = TestDialog { _ ->
      confirmations.incrementAndGet()
      Messages.YES
    }
    TestDialogManager.setTestDialog(testDialog, disposable)
    // The action system calls an action under the write-intent lock, which Dispatchers.UI does not allow.
    withContext(Dispatchers.EDT) {
      ActionUtil.performAction(action, ActionUtil.createEmptyEvent())
    }
    awaitOnEdt("the action deletes ${file.fileName}") { Files.notExists(file) }
    assertThat(confirmations.get()).describedAs("the count of the confirmations").isEqualTo(1)
    assertThat(root).exists()
  }
}
