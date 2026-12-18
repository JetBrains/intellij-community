// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileChooser.universal

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.UI
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.ui.ClientProperty
import com.intellij.ui.components.ActionLink
import com.intellij.ui.tree.AsyncTreeModel
import com.intellij.util.ui.ComponentWithEmptyText
import com.intellij.util.ui.EmptyIcon
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.tree.TreeUtil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.Component
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.JTree
import javax.swing.tree.TreePath
import kotlin.time.Duration.Companion.seconds

/**
 * Tests that the chooser loads the roots of a tab again when the contributor asks for it.
 */
@TestApplication
class UniversalFileChooserReloadTest {
  private val projectFixture = projectFixture()

  @TempDir
  lateinit var root: Path

  private val disposable: Disposable = Disposer.newDisposable()

  private companion object {
    /** The limit of one wait. It is shorter than [LIMIT], so the message of the wait names the cause. */
    val WAIT_LIMIT = 15.seconds

    /** The limit of one whole test. */
    val LIMIT = 60.seconds
  }

  @AfterEach
  fun disposePanel(): Unit = timeoutRunBlocking(LIMIT) {
    // The tree model of the chooser requires the UI thread for its disposal.
    withContext(Dispatchers.UI) { Disposer.dispose(disposable) }
  }

  private class TestContributor(
    private val realRoots: MutableList<Path>,
    private val freshIcons: Boolean = false,
  ) : UniversalFileChooserContributor {
    val rootsCalls = AtomicInteger()
    val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    @Volatile
    var emptyText: String? = null

    @Volatile
    var failure: Exception? = null

    @Volatile
    var gate: CompletableDeferred<Unit>? = null

    @Volatile
    var mountStatus: UniversalFileChooserContributor.MountStatus = UniversalFileChooserContributor.MountStatus.Permanent

    override val tabTitle: String = "Test"

    override suspend fun getRoots(): List<UniversalFileChooserContributor.Root> {
      rootsCalls.incrementAndGet()
      gate?.await()
      failure?.let { throw it }
      return realRoots.map {
        val default = UniversalFileChooserContributor.asDefaultRoot(it)
        if (freshIcons) default.copy(presentation = default.presentation.copy(icon = EmptyIcon.create(16))) else default
      }
    }

    override fun rootChanges(): Flow<Unit> = changes

    override fun getNoEntriesText(): String? = emptyText

    override suspend fun getMountStatus(path: Path): UniversalFileChooserContributor.MountStatus = mountStatus

    override fun ownsPath(path: Path): Boolean = realRoots.firstOrNull()?.let { path.startsWith(it.parent) } ?: false
  }

  private suspend fun createPanel(contributor: UniversalFileChooserContributor): UniversalFileChooser.Panel =
    withContext(Dispatchers.UI) {
      UniversalFileChooser.Panel(disposable, FileChooserDescriptor(true, true, false, false), projectFixture.get(),
                                 okAction = {}, contributors = listOf(contributor))
    }

  private suspend fun findTree(panel: UniversalFileChooser.Panel): JTree =
    withContext(Dispatchers.UI) { UIUtil.findComponentOfType(panel, JTree::class.java)!! }

  private suspend fun awaitRowCount(tree: JTree, expected: Int) {
    awaitCondition("the tree to show $expected root nodes") {
      withContext(Dispatchers.UI) {
        tree.rowCount == expected && (0 until expected).all { tree.getPathForRow(it).lastPathComponent is NioFileNode }
      }
    }
  }

  private suspend fun awaitCount(counter: AtomicInteger, expected: Int) {
    awaitCondition("the contributor to get $expected calls of getRoots, the current count is ${counter.get()}") {
      counter.get() == expected
    }
  }

  /**
   * Polls the condition. Fails with a message that names [what] when the condition stays false for [WAIT_LIMIT].
   * The limit covers the whole wait, also a poll that does not return.
   */
  private suspend fun awaitCondition(what: String, condition: suspend () -> Boolean) {
    val done = withTimeoutOrNull(WAIT_LIMIT) {
      while (!condition()) delay(20)
      true
    }
    if (done == null) throw AssertionError("The test waited $WAIT_LIMIT for $what, and it did not happen")
  }

  private fun newRoot(name: String): Path = Files.createDirectories(root.resolve(name))

  /** Emits a value after the chooser has subscribed to the flow. */
  private suspend fun emitChange(contributor: TestContributor) {
    contributor.changes.subscriptionCount.first { it > 0 }
    contributor.changes.emit(Unit)
  }

  /**
   * Waits until a load has ended in its EDT part, with a success or with a failure.
   * The EDT part is one EDT event, so the round trip to the EDT ends after it.
   */
  private suspend fun awaitLoadEnd(panel: UniversalFileChooser.Panel, loadsBefore: Int) {
    awaitCondition("the finished loads of the panel to exceed $loadsBefore, the current count is ${panel.finishedLoads}") {
      panel.finishedLoads > loadsBefore
    }
    withContext(Dispatchers.UI) {}
  }

  /**
   * A replacement of the roots reaches the tree in a later EDT event. This waits until the tree model is idle.
   * It polls the same busy state as [PlatformTestUtil.waitWhileBusy], but it never dispatches EDT events by hand.
   * The EDT stays free between the polls, so the model can make progress.
   */
  private suspend fun awaitModelIdle(tree: JTree) {
    awaitCondition("the tree model to become idle") {
      withContext(Dispatchers.UI) {
        val model = tree.model
        !(ClientProperty.isTrue(tree, TreeUtil.TREE_IS_BUSY) || (model is AsyncTreeModel && model.isProcessing))
      }
    }
  }

  private class Expanded(val panel: UniversalFileChooser.Panel, val tree: JTree, val expanded: Path, val selected: Path)

  /** Makes a panel with a root that has the expanded directory `a` and the selected directory `a/b`. */
  private suspend fun createExpandedPanel(contributor: TestContributor): Expanded {
    val child = root.resolve("one").resolve("a").resolve("b")
    val panel = createPanel(contributor)
    val tree = findTree(panel)
    awaitRowCount(tree, 1)
    withContext(Dispatchers.UI) { panel.navigateToFile(child) }
    awaitCondition("the panel to select ${child.fileName} and to expand its parent directory") {
      withContext(Dispatchers.UI) { panel.getSelectedFiles() == listOf(child) && isExpanded(tree, child.parent) }
    }
    return Expanded(panel, tree, child.parent, child)
  }

  private suspend fun rootNode(tree: JTree): Any = withContext(Dispatchers.UI) { tree.getPathForRow(0).lastPathComponent }

  private suspend fun assertStateKept(state: Expanded) {
    withContext(Dispatchers.UI) {
      assertThat(isExpanded(state.tree, state.expanded)).isTrue()
      assertThat(state.panel.getSelectedFiles()).containsExactly(state.selected)
      assertThat(isTreeVisible(state.tree)).isTrue()
      assertThat(state.panel.isMountPollActive).isTrue()
    }
  }

  private fun isExpanded(tree: JTree, path: Path): Boolean {
    for (row in 0 until tree.rowCount) {
      val treePath: TreePath = tree.getPathForRow(row)
      if ((treePath.lastPathComponent as? NioFileNode)?.path == path) return tree.isExpanded(treePath)
    }
    return false
  }

  private fun hasRow(tree: JTree, path: Path): Boolean =
    (0 until tree.rowCount).any { (tree.getPathForRow(it).lastPathComponent as? NioFileNode)?.path == path }

  private fun retryLink(panel: UniversalFileChooser.Panel): ActionLink = UIUtil.findComponentOfType(panel, ActionLink::class.java)!!

  private fun isTreeVisible(tree: JTree): Boolean = generateSequence<Component>(tree) { it.parent }.all { it.isVisible }

  @Test
  fun `a value of the root changes loads the roots again`(): Unit = timeoutRunBlocking(LIMIT) {
    val roots = mutableListOf(newRoot("one"))
    val contributor = TestContributor(roots)
    val tree = findTree(createPanel(contributor))
    awaitRowCount(tree, 1)
    val rootsCallsBefore = contributor.rootsCalls.get()

    roots.add(newRoot("two"))
    emitChange(contributor)

    awaitCount(contributor.rootsCalls, rootsCallsBefore + 1)
    awaitRowCount(tree, 2)
    assertThat(contributor.rootsCalls.get()).isEqualTo(rootsCallsBefore + 1)
  }

  @Test
  fun `the tree shows the empty text of the contributor after each load of the roots`(): Unit = timeoutRunBlocking(LIMIT) {
    val contributor = TestContributor(mutableListOf())
    contributor.emptyText = "First text"
    val tree = findTree(createPanel(contributor))
    awaitEmptyText(tree, "First text")

    contributor.emptyText = "Second text"
    emitChange(contributor)

    awaitEmptyText(tree, "Second text")
  }

  private suspend fun awaitEmptyText(tree: JTree, expected: String) {
    awaitCondition("the tree to show the empty text \"$expected\"") {
      withContext(Dispatchers.UI) { (tree as ComponentWithEmptyText).emptyText.text } == expected
    }
  }

  @Test
  fun `a refresh loads the roots again and keeps the expansion and the selection`(): Unit = timeoutRunBlocking(LIMIT) {
    Files.createDirectories(newRoot("one").resolve("a").resolve("b"))
    val contributor = TestContributor(mutableListOf(root.resolve("one")))
    val state = createExpandedPanel(contributor)
    val rootBefore = rootNode(state.tree)
    val callsBefore = contributor.rootsCalls.get()
    val loadsBefore = state.panel.finishedLoads

    withContext(Dispatchers.UI) {
      state.panel.refresh()
      assertThat(isTreeVisible(state.tree)).isTrue()
    }

    awaitLoadEnd(state.panel, loadsBefore)
    awaitModelIdle(state.tree)
    assertThat(contributor.rootsCalls.get()).isEqualTo(callsBefore + 1)
    assertStateKept(state)
    assertThat(rootNode(state.tree)).isSameAs(rootBefore)
  }

  @Test
  fun `a refresh keeps the root nodes when only the icon objects are new`(): Unit = timeoutRunBlocking(LIMIT) {
    Files.createDirectories(newRoot("one").resolve("a").resolve("b"))
    val contributor = TestContributor(mutableListOf(root.resolve("one")), freshIcons = true)
    val state = createExpandedPanel(contributor)
    val rootBefore = rootNode(state.tree)
    val loadsBefore = state.panel.finishedLoads

    withContext(Dispatchers.UI) { state.panel.refresh() }

    awaitLoadEnd(state.panel, loadsBefore)
    awaitModelIdle(state.tree)
    assertStateKept(state)
    assertThat(rootNode(state.tree)).isSameAs(rootBefore)
  }

  @Test
  fun `a value of the root changes with equal roots keeps the tree and shows no loading card`(): Unit = timeoutRunBlocking(LIMIT) {
    Files.createDirectories(newRoot("one").resolve("a").resolve("b"))
    val contributor = TestContributor(mutableListOf(root.resolve("one")))
    val state = createExpandedPanel(contributor)
    val rootBefore = rootNode(state.tree)
    val callsBefore = contributor.rootsCalls.get()
    val loadsBefore = state.panel.finishedLoads

    emitChange(contributor)

    awaitLoadEnd(state.panel, loadsBefore)
    awaitModelIdle(state.tree)
    assertThat(contributor.rootsCalls.get()).isEqualTo(callsBefore + 1)
    assertStateKept(state)
    assertThat(rootNode(state.tree)).isSameAs(rootBefore)
  }

  @Test
  fun `a refresh that fails keeps the tree and shows no error card`(): Unit = timeoutRunBlocking(LIMIT) {
    Files.createDirectories(newRoot("one").resolve("a").resolve("b"))
    val contributor = TestContributor(mutableListOf(root.resolve("one")))
    val state = createExpandedPanel(contributor)
    val loadsBefore = state.panel.finishedLoads
    contributor.failure = IllegalStateException("The roots are not available")

    withContext(Dispatchers.UI) { state.panel.refresh() }

    awaitLoadEnd(state.panel, loadsBefore)
    awaitModelIdle(state.tree)
    assertStateKept(state)
    withContext(Dispatchers.UI) { assertThat(retryLink(state.panel).isVisible).isFalse() }
  }

  @Test
  fun `a refresh shows the new roots when the roots changed`(): Unit = timeoutRunBlocking(LIMIT) {
    val roots = mutableListOf(newRoot("one"))
    val contributor = TestContributor(roots)
    val panel = createPanel(contributor)
    val tree = findTree(panel)
    awaitRowCount(tree, 1)

    roots.add(newRoot("two"))
    withContext(Dispatchers.UI) { panel.refresh() }

    awaitRowCount(tree, 2)
    withContext(Dispatchers.UI) { assertThat(isTreeVisible(tree)).isTrue() }
  }

  @Test
  fun `a value of the root changes with new roots keeps the expansion of a root that stayed`(): Unit = timeoutRunBlocking(LIMIT) {
    Files.createDirectories(newRoot("one").resolve("a").resolve("b"))
    val roots = mutableListOf(root.resolve("one"))
    val contributor = TestContributor(roots)
    val state = createExpandedPanel(contributor)

    val loadsBefore = state.panel.finishedLoads
    roots.add(newRoot("two"))
    emitChange(contributor)

    awaitLoadEnd(state.panel, loadsBefore)
    val second = root.resolve("two")
    awaitCondition("the tree to show a row for the new root ${second.fileName}") {
      withContext(Dispatchers.UI) { hasRow(state.tree, second) }
    }
    withContext(Dispatchers.UI) {
      assertThat(isExpanded(state.tree, state.expanded)).isTrue()
    }
  }

  /**
   * The mount poll runs on a background thread. A change of the mount status loads the roots again.
   * The load must switch the cards on the EDT, otherwise it can deadlock with the EDT (see IJPL-265397).
   */
  @Test
  fun `a change of the mount status loads the roots again on the EDT`(): Unit = timeoutRunBlocking(LIMIT) {
    val contributor = TestContributor(mutableListOf(newRoot("one")))
    contributor.mountStatus = UniversalFileChooserContributor.MountStatus.Mounted
    val panel = createPanel(contributor)
    val tree = findTree(panel)
    awaitRowCount(tree, 1)
    awaitCondition("the mount poll to start") { withContext(Dispatchers.UI) { panel.isMountPollActive } }
    val loadsBefore = panel.finishedLoads

    contributor.mountStatus = UniversalFileChooserContributor.MountStatus.Unmounted

    awaitLoadEnd(panel, loadsBefore)
    awaitRowCount(tree, 1)
    withContext(Dispatchers.UI) { assertThat(isTreeVisible(tree)).isTrue() }
  }

  @Test
  fun `a refresh that replaces a normal load that fails shows the error card with the retry link`(): Unit = timeoutRunBlocking(LIMIT) {
    Files.createDirectories(newRoot("one").resolve("a").resolve("b"))
    val contributor = TestContributor(mutableListOf(root.resolve("one")))
    val state = createExpandedPanel(contributor)
    val callsBefore = contributor.rootsCalls.get()
    contributor.gate = CompletableDeferred()
    withContext(Dispatchers.UI) { state.panel.reload() }
    awaitCount(contributor.rootsCalls, callsBefore + 1)
    contributor.gate = null
    contributor.failure = IllegalStateException("The roots are not available")
    val loadsBefore = state.panel.finishedLoads

    withContext(Dispatchers.UI) { state.panel.refresh() }

    awaitLoadEnd(state.panel, loadsBefore)
    withContext(Dispatchers.UI) {
      assertThat(retryLink(state.panel).isVisible).isTrue()
      assertThat(isTreeVisible(state.tree)).isFalse()
    }
  }

  @Test
  fun `a refresh that replaces a normal load with equal roots shows the tree and keeps the mount poll`(): Unit = timeoutRunBlocking(LIMIT) {
    Files.createDirectories(newRoot("one").resolve("a").resolve("b"))
    val contributor = TestContributor(mutableListOf(root.resolve("one")))
    val state = createExpandedPanel(contributor)
    val callsBefore = contributor.rootsCalls.get()
    contributor.gate = CompletableDeferred()
    withContext(Dispatchers.UI) { state.panel.reload() }
    awaitCount(contributor.rootsCalls, callsBefore + 1)
    contributor.gate = null
    val loadsBefore = state.panel.finishedLoads

    withContext(Dispatchers.UI) { state.panel.refresh() }

    awaitLoadEnd(state.panel, loadsBefore)
    awaitModelIdle(state.tree)
    // The load that replaces the normal load selects the file again in a later step of the tree model.
    awaitCondition("the panel to select ${state.selected.fileName} again") {
      withContext(Dispatchers.UI) { state.panel.getSelectedFiles() == listOf(state.selected) }
    }
    assertStateKept(state)
  }
}
