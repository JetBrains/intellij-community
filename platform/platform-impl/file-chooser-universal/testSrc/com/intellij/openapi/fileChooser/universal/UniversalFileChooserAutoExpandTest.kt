// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileChooser.universal

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.ui.ComponentValidator
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.application.UI
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.ui.ClientProperty
import com.intellij.ui.tree.ui.DefaultTreeUI
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.event.KeyEvent
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.JTextField
import javax.swing.JTree
import kotlin.time.Duration.Companion.milliseconds

/**
 * Tests that the chooser mounts a virtual root only when the user expands it.
 * A headless tree is not showing, so these tests do not cover the expansion by the tree itself.
 */
@TestApplication
class UniversalFileChooserAutoExpandTest {
  private val projectFixture = projectFixture()

  @TempDir
  lateinit var root: Path

  private val disposable: Disposable = Disposer.newDisposable()

  @AfterEach
  fun disposePanel(): Unit = timeoutRunBlocking {
    // The tree model of the chooser requires the UI thread for its disposal.
    withContext(Dispatchers.UI) { Disposer.dispose(disposable) }
  }

  private class TestContributor(private val realRoot: Path, private val withRealRoot: Boolean = true) : UniversalFileChooserContributor {
    val rootsCalls = AtomicInteger()
    val mountCalls = AtomicInteger()

    override val tabTitle: String = "Test"

    override suspend fun getRoots(): List<UniversalFileChooserContributor.Root> {
      val virtualRoot = UniversalFileChooserContributor.Root("virtual", UniversalFileChooserContributor.Presentation("Virtual"))
      val roots = if (withRealRoot) listOf(UniversalFileChooserContributor.asDefaultRoot(realRoot), virtualRoot) else listOf(virtualRoot)
      rootsCalls.incrementAndGet()
      return roots
    }

    override suspend fun getMountStatus(path: Path): UniversalFileChooserContributor.MountStatus =
      UniversalFileChooserContributor.MountStatus.Permanent

    override fun ownsPath(path: Path): Boolean = path.startsWith(realRoot.parent)

    override suspend fun mountVirtualRoot(virtualRoot: UniversalFileChooserContributor.Root): Path? {
      mountCalls.incrementAndGet()
      return null
    }
  }

  private class UnmountedRootContributor(private val realRoot: Path) : UniversalFileChooserContributor {
    val rootsCalls = AtomicInteger()
    val mountCalls = AtomicInteger()
    val mountResult = CompletableDeferred<Unit>()

    @Volatile
    private var mounted = false

    override val tabTitle: String = "Test"

    override suspend fun getRoots(): List<UniversalFileChooserContributor.Root> {
      rootsCalls.incrementAndGet()
      return listOf(UniversalFileChooserContributor.asDefaultRoot(realRoot))
    }

    override suspend fun getMountStatus(path: Path): UniversalFileChooserContributor.MountStatus =
      if (mounted) UniversalFileChooserContributor.MountStatus.Mounted else UniversalFileChooserContributor.MountStatus.Unmounted

    override fun ownsPath(path: Path): Boolean = path.startsWith(realRoot)

    override suspend fun mount(path: Path) {
      mountCalls.incrementAndGet()
      mountResult.await()
      mounted = true
    }
  }

  /**
   * The paths of this contributor exist only after the mount, like the files of a stopped container.
   * It owns only [ownedDirectory], so that the preselection of the project directory does not expand the root.
   */
  private class StoppedRootContributor(
    private val ownedDirectory: Path,
    private val virtualRootMount: CompletableDeferred<Path?>? = null,
    private val statusAfterMount: UniversalFileChooserContributor.MountStatus = UniversalFileChooserContributor.MountStatus.Mounted,
    private val onMount: suspend () -> Unit,
  ) : UniversalFileChooserContributor {
    val mountCalls = AtomicInteger()
    val virtualMountCalls = AtomicInteger()

    @Volatile
    var status: UniversalFileChooserContributor.MountStatus = UniversalFileChooserContributor.MountStatus.Unmounted

    override val tabTitle: String = "Test"

    override suspend fun getRoots(): List<UniversalFileChooserContributor.Root> {
      val realRoot = UniversalFileChooserContributor.asDefaultRoot(ownedDirectory.root)
      if (virtualRootMount == null) return listOf(realRoot)
      return listOf(realRoot, UniversalFileChooserContributor.Root("virtual", UniversalFileChooserContributor.Presentation("Virtual")))
    }

    override suspend fun mountVirtualRoot(virtualRoot: UniversalFileChooserContributor.Root): Path? {
      virtualMountCalls.incrementAndGet()
      return virtualRootMount?.await()
    }

    override suspend fun getMountStatus(path: Path): UniversalFileChooserContributor.MountStatus = status

    override fun ownsPath(path: Path): Boolean = path.startsWith(ownedDirectory)

    override suspend fun mount(path: Path) {
      mountCalls.incrementAndGet()
      onMount()
      status = statusAfterMount
    }
  }

  /** Shows the root of [ownedDirectory] as a virtual root until its status is `Mounted`, like the Containers tab. */
  private class VirtualUntilMountedContributor(
    private val ownedDirectory: Path,
    private val onMount: suspend () -> Unit,
  ) : UniversalFileChooserContributor {
    val rootsCalls = AtomicInteger()
    val mountCalls = AtomicInteger()

    @Volatile
    var status: UniversalFileChooserContributor.MountStatus = UniversalFileChooserContributor.MountStatus.Unmounted

    @Volatile
    private var failure: String? = null

    override val tabTitle: String = "Test"

    override suspend fun getRoots(): List<UniversalFileChooserContributor.Root> {
      rootsCalls.incrementAndGet()
      if (status == UniversalFileChooserContributor.MountStatus.Mounted) {
        return listOf(UniversalFileChooserContributor.asDefaultRoot(ownedDirectory.root))
      }
      val presentation = UniversalFileChooserContributor.Presentation("Virtual", comment = failure ?: "Stopped")
      return listOf(UniversalFileChooserContributor.Root("virtual", presentation))
    }

    override suspend fun getMountStatus(path: Path): UniversalFileChooserContributor.MountStatus = status

    override fun ownsPath(path: Path): Boolean = path.startsWith(ownedDirectory)

    override suspend fun mount(path: Path) {
      mountCalls.incrementAndGet()
      try {
        onMount()
      }
      catch (e: IllegalStateException) {
        failure = e.message
        throw e
      }
      status = UniversalFileChooserContributor.MountStatus.Mounted
    }
  }

  private suspend fun awaitRootComment(tree: JTree, expected: String) {
    while (withContext(Dispatchers.UI) { (tree.getPathForRow(0)?.lastPathComponent as? NioFileNode)?.comment } != expected) {
      delay(20.milliseconds)
    }
  }

  private suspend fun typeText(field: JTextField, text: String) {
    withContext(Dispatchers.UI) {
      // One character at a time, because a longer insertion is a paste.
      text.forEach { field.document.insertString(field.document.length, it.toString(), null) }
    }
  }

  private suspend fun pressEnter(field: JTextField, text: String) {
    typeText(field, text)
    withContext(Dispatchers.UI) {
      val event = KeyEvent(field, KeyEvent.KEY_PRESSED, System.currentTimeMillis(), 0, KeyEvent.VK_ENTER, '\n')
      field.keyListeners.forEach { it.keyPressed(event) }
    }
  }

  private suspend fun awaitSelection(panel: UniversalFileChooser.Panel, expected: Path) {
    while (withContext(Dispatchers.UI) { panel.getSelectedFiles() } != listOf(expected)) {
      delay(20.milliseconds)
    }
  }

  private suspend fun hasPathError(field: JTextField): Boolean =
    withContext(Dispatchers.UI) { ComponentValidator.getInstance(field).orElseThrow().validationInfo != null }

  private suspend fun awaitPathError(field: JTextField) {
    while (!hasPathError(field)) {
      delay(20.milliseconds)
    }
  }

  private suspend fun awaitRootError(tree: JTree) {
    while (withContext(Dispatchers.UI) { (tree.getPathForRow(0)?.lastPathComponent as? NioFileNode)?.icon } !== AllIcons.General.Error) {
      delay(20.milliseconds)
    }
  }

  private suspend fun findPathField(panel: UniversalFileChooser.Panel): JTextField =
    withContext(Dispatchers.UI) { UIUtil.findComponentOfType(panel, JTextField::class.java)!! }

  private suspend fun createPanel(
    contributor: UniversalFileChooserContributor,
    descriptor: FileChooserDescriptor = FileChooserDescriptor(true, true, false, false),
    preselectPath: (suspend () -> Path?)? = null,
  ): UniversalFileChooser.Panel =
    withContext(Dispatchers.UI) {
      UniversalFileChooser.Panel(disposable, descriptor, projectFixture.get(),
                                 okAction = {}, contributors = listOf(contributor), preselectPath = preselectPath)
    }

  private suspend fun findTree(panel: UniversalFileChooser.Panel): JTree =
    withContext(Dispatchers.UI) { UIUtil.findComponentOfType(panel, JTree::class.java)!! }

  private suspend fun awaitRowCount(tree: JTree, expected: Int) {
    while (!withContext(Dispatchers.UI) { tree.rowCount == expected && (0 until expected).all { tree.getPathForRow(it).lastPathComponent is NioFileNode } }) {
      delay(20)
    }
  }

  private suspend fun awaitCount(counter: AtomicInteger, expected: Int) {
    while (counter.get() != expected) {
      delay(20)
    }
  }

  @Test
  fun `the filter blocks the expansion of a virtual root only`(): Unit = timeoutRunBlocking {
    val contributor = TestContributor(root.resolve("real"))
    val tree = findTree(createPanel(contributor))
    awaitRowCount(tree, 2)

    val results = withContext(Dispatchers.UI) {
      val filter = ClientProperty.get(tree, DefaultTreeUI.AUTO_EXPAND_FILTER)!!
      Pair(filter.apply(tree.getPathForRow(1).lastPathComponent), filter.apply(tree.getPathForRow(0).lastPathComponent))
    }

    assertThat(results.first).isTrue()
    assertThat(results.second).isFalse()
    assertThat(contributor.mountCalls.get()).isZero()
  }

  @Test
  fun `an expansion by the user mounts the virtual root once and loads the roots once`(): Unit = timeoutRunBlocking {
    val contributor = TestContributor(root.resolve("real"), withRealRoot = false)
    val tree = findTree(createPanel(contributor))
    awaitRowCount(tree, 1)
    val rootsCallsBefore = contributor.rootsCalls.get()
    assertThat(contributor.mountCalls.get()).isZero()

    withContext(Dispatchers.UI) { tree.expandPath(tree.getPathForRow(0)) }

    awaitCount(contributor.mountCalls, 1)
    awaitCount(contributor.rootsCalls, rootsCallsBefore + 1)
    awaitRowCount(tree, 1)
    assertThat(contributor.mountCalls.get()).isEqualTo(1)
    assertThat(contributor.rootsCalls.get()).isEqualTo(rootsCallsBefore + 1)
  }

  @Test
  fun `a preselected path outside the real roots does not mount a virtual root`(): Unit = timeoutRunBlocking {
    val real = Files.createDirectories(root.resolve("real"))
    val other = Files.createDirectories(root.resolve("other"))
    val contributor = TestContributor(real)
    val panel = createPanel(contributor)
    val tree = findTree(panel)
    awaitRowCount(tree, 2)

    withContext(Dispatchers.UI) { panel.preselect { other } }.join()
    delay(1000)

    assertThat(contributor.mountCalls.get()).isZero()
  }

  @Test
  fun `a preselected path under an unmounted root mounts it once when the chooser opens and selects the path`(): Unit = timeoutRunBlocking {
    val target = root.resolve("target")
    val contributor = StoppedRootContributor(root) { Files.createDirectories(target) }

    val panel = createPanel(contributor, preselectPath = { target })
    awaitSelection(panel, target)
    delay(1000.milliseconds)

    assertThat(contributor.mountCalls.get()).isEqualTo(1)
    assertThat(withContext(Dispatchers.UI) { panel.getSelectedFiles() }).containsExactly(target)
    assertThat(hasPathError(findPathField(panel))).isFalse()
  }

  @Test
  fun `a preselected path under an unmounted root mounts it once after the load of the roots and selects the path`(): Unit = timeoutRunBlocking {
    val target = root.resolve("target")
    val contributor = StoppedRootContributor(root) { Files.createDirectories(target) }
    val panel = createPanel(contributor)
    awaitRowCount(findTree(panel), 1)

    withContext(Dispatchers.UI) { panel.preselect { target } }
    awaitSelection(panel, target)
    delay(1000.milliseconds)

    assertThat(contributor.mountCalls.get()).isEqualTo(1)
    assertThat(withContext(Dispatchers.UI) { panel.getSelectedFiles() }).containsExactly(target)
  }

  @Test
  fun `a later preselected path replaces the path whose mount is in progress`(): Unit = timeoutRunBlocking {
    val first = root.resolve("first")
    val second = root.resolve("second")
    val mountResult = CompletableDeferred<Unit>()
    val contributor = StoppedRootContributor(root) {
      mountResult.await()
      Files.createDirectories(first)
      Files.createDirectories(second)
    }
    val panel = createPanel(contributor, preselectPath = { first })
    awaitCount(contributor.mountCalls, 1)

    withContext(Dispatchers.UI) { panel.navigateToFile(second) }
    mountResult.complete(Unit)
    awaitSelection(panel, second)

    assertThat(contributor.mountCalls.get()).isEqualTo(1)
  }

  @Test
  fun `a preselected path that is missing after the mount selects the root`(): Unit = timeoutRunBlocking {
    val contributor = StoppedRootContributor(root) {}

    val panel = createPanel(contributor, preselectPath = { root.resolve("missing") })
    awaitSelection(panel, root.root)

    assertThat(contributor.mountCalls.get()).isEqualTo(1)
  }

  @Test
  fun `a text that the user types during the mount of a preselected path stays`(): Unit = timeoutRunBlocking {
    val target = root.resolve("target")
    val mountResult = CompletableDeferred<Unit>()
    val contributor = StoppedRootContributor(root) {
      mountResult.await()
      Files.createDirectories(target)
    }
    val panel = createPanel(contributor, preselectPath = { target })
    awaitCount(contributor.mountCalls, 1)
    val field = findPathField(panel)

    typeText(field, "abc")
    mountResult.complete(Unit)
    delay(1000.milliseconds)

    assertThat(withContext(Dispatchers.UI) { field.text }).isEqualTo("abc")
    assertThat(contributor.mountCalls.get()).isEqualTo(1)
  }

  @Test
  fun `a preselected path does not repeat a mount that fails`(): Unit = timeoutRunBlocking {
    val contributor = StoppedRootContributor(root) { throw IllegalStateException("cannot start") }

    val panel = createPanel(contributor, preselectPath = { root.resolve("missing") })
    awaitCount(contributor.mountCalls, 1)
    awaitRootError(findTree(panel))
    delay(1000.milliseconds)

    assertThat(contributor.mountCalls.get()).isEqualTo(1)
  }

  @Test
  fun `an expansion of an unmounted root mounts it once and loads the roots`(): Unit = timeoutRunBlocking {
    // The chooser mounts the file system root of the expanded node.
    val contributor = UnmountedRootContributor(root.root)
    val tree = findTree(createPanel(contributor))
    awaitRowCount(tree, 1)
    val rootsCallsBefore = contributor.rootsCalls.get()

    withContext(Dispatchers.UI) {
      tree.expandPath(tree.getPathForRow(0))
      tree.expandPath(tree.getPathForRow(0))
    }
    awaitCount(contributor.mountCalls, 1)
    contributor.mountResult.complete(Unit)

    while (contributor.rootsCalls.get() <= rootsCallsBefore) {
      delay(20.milliseconds)
    }
    assertThat(contributor.mountCalls.get()).isEqualTo(1)
  }

  @Test
  fun `a failed mount does not block the next mount`(): Unit = timeoutRunBlocking {
    val contributor = UnmountedRootContributor(root.root)
    val tree = findTree(createPanel(contributor))
    awaitRowCount(tree, 1)
    contributor.mountResult.completeExceptionally(IllegalStateException("cannot start"))

    withContext(Dispatchers.UI) { tree.expandPath(tree.getPathForRow(0)) }
    awaitCount(contributor.mountCalls, 1)

    while (contributor.mountCalls.get() < 2) {
      withContext(Dispatchers.UI) { tree.getPathForRow(0)?.let { tree.expandPath(it) } }
      delay(20.milliseconds)
    }
  }

  @Test
  fun `Enter on a path under an unmounted root mounts it once and selects the path`(): Unit = timeoutRunBlocking {
    val target = root.resolve("target")
    val contributor = StoppedRootContributor(root) { Files.createDirectories(target) }
    val panel = createPanel(contributor)
    awaitRowCount(findTree(panel), 1)
    val field = findPathField(panel)

    pressEnter(field, target.toString())
    awaitSelection(panel, target)

    assertThat(contributor.mountCalls.get()).isEqualTo(1)
    assertThat(hasPathError(field)).isFalse()
  }

  @Test
  fun `a pasted path under an unmounted root mounts it once and selects the path`(): Unit = timeoutRunBlocking {
    val target = root.resolve("target")
    val contributor = StoppedRootContributor(root) { Files.createDirectories(target) }
    val panel = createPanel(contributor)
    awaitRowCount(findTree(panel), 1)

    withContext(Dispatchers.UI) { findPathField(panel).document.insertString(0, target.toString(), null) }
    awaitSelection(panel, target)

    assertThat(contributor.mountCalls.get()).isEqualTo(1)
  }

  @Test
  fun `a path that is missing after the mount keeps its text and shows the error`(): Unit = timeoutRunBlocking {
    val missing = root.resolve("missing")
    val contributor = StoppedRootContributor(root) {}
    val panel = createPanel(contributor)
    val tree = findTree(panel)
    awaitRowCount(tree, 1)
    val field = findPathField(panel)
    // The load of the roots clears this selection.
    withContext(Dispatchers.UI) {
      tree.setSelectionRow(0)
      field.document.remove(0, field.document.length)
    }

    pressEnter(field, missing.toString())
    awaitPathError(field)
    delay(1000.milliseconds)

    assertThat(contributor.mountCalls.get()).isEqualTo(1)
    assertThat(hasPathError(field)).isTrue()
    assertThat(withContext(Dispatchers.UI) { field.text }).isEqualTo(missing.toString())
  }

  @Test
  fun `a missing path under a mounted root shows the error and does not mount`(): Unit = timeoutRunBlocking {
    val contributor = StoppedRootContributor(root) {}
    contributor.status = UniversalFileChooserContributor.MountStatus.Mounted
    val panel = createPanel(contributor)
    awaitRowCount(findTree(panel), 1)
    val field = findPathField(panel)

    pressEnter(field, root.resolve("missing").toString())
    awaitPathError(field)

    assertThat(contributor.mountCalls.get()).isZero()
  }

  @Test
  fun `a mount that fails for a typed path shows the error`(): Unit = timeoutRunBlocking {
    val contributor = StoppedRootContributor(root) { throw IllegalStateException("cannot start") }
    val panel = createPanel(contributor)
    val tree = findTree(panel)
    awaitRowCount(tree, 1)
    val field = findPathField(panel)

    pressEnter(field, root.resolve("missing").toString())
    awaitPathError(field)

    assertThat(contributor.mountCalls.get()).isEqualTo(1)
    awaitRootError(tree)
  }

  @Test
  fun `Enter on a path under a virtual root mounts it once and selects the path`(): Unit = timeoutRunBlocking {
    val target = root.resolve("target")
    val contributor = VirtualUntilMountedContributor(root) { Files.createDirectories(target) }
    val panel = createPanel(contributor)
    awaitRowCount(findTree(panel), 1)
    val field = findPathField(panel)

    pressEnter(field, target.toString())
    awaitSelection(panel, target)

    assertThat(contributor.mountCalls.get()).isEqualTo(1)
    assertThat(hasPathError(field)).isFalse()
  }

  @Test
  fun `a mount that fails for a typed path under a virtual root shows the new failure on the root`(): Unit = timeoutRunBlocking {
    val contributor = VirtualUntilMountedContributor(root) { throw IllegalStateException("cannot start") }
    val panel = createPanel(contributor)
    val tree = findTree(panel)
    awaitRowCount(tree, 1)
    awaitRootComment(tree, "Stopped")
    val field = findPathField(panel)

    pressEnter(field, root.resolve("missing").toString())
    awaitPathError(field)
    awaitRootComment(tree, "cannot start")

    assertThat(contributor.mountCalls.get()).isEqualTo(1)
    assertThat(hasPathError(field)).isTrue()
  }

  @Test
  fun `an existing path under a mounted root that the tree shows as virtual loads the roots and selects the path`(): Unit = timeoutRunBlocking {
    val target = Files.createDirectories(root.resolve("target"))
    val contributor = VirtualUntilMountedContributor(root) {}
    val panel = createPanel(contributor)
    awaitRowCount(findTree(panel), 1)
    val loads = contributor.rootsCalls.get()
    // A file operation connects to the environment without a mount.
    contributor.status = UniversalFileChooserContributor.MountStatus.Mounted

    pressEnter(findPathField(panel), target.toString())
    awaitSelection(panel, target)

    assertThat(contributor.mountCalls.get()).isZero()
    assertThat(contributor.rootsCalls.get()).isEqualTo(loads + 1)
  }

  @Test
  fun `a missing path under a mounted root that the tree shows as virtual loads the roots and shows the error`(): Unit = timeoutRunBlocking {
    val contributor = VirtualUntilMountedContributor(root) {}
    val panel = createPanel(contributor)
    val tree = findTree(panel)
    awaitRowCount(tree, 1)
    awaitRootComment(tree, "Stopped")
    val field = findPathField(panel)
    contributor.status = UniversalFileChooserContributor.MountStatus.Mounted

    pressEnter(field, root.resolve("missing").toString())
    awaitPathError(field)

    assertThat(contributor.mountCalls.get()).isZero()
    val shownRoot = withContext(Dispatchers.UI) { (tree.getPathForRow(0)?.lastPathComponent as? NioFileNode)?.path }
    assertThat(shownRoot).isEqualTo(root.root)
  }

  @Test
  fun `a root that stays unmounted shows the path error and does not mount again`(): Unit = timeoutRunBlocking {
    val contributor = StoppedRootContributor(root, statusAfterMount = UniversalFileChooserContributor.MountStatus.Unmounted) {}
    val panel = createPanel(contributor)
    awaitRowCount(findTree(panel), 1)
    val field = findPathField(panel)
    val missing = root.resolve("missing").toString()

    pressEnter(field, missing)
    awaitPathError(field)
    delay(1000.milliseconds)

    assertThat(contributor.mountCalls.get()).isEqualTo(1)
    assertThat(hasPathError(field)).isTrue()
    assertThat(withContext(Dispatchers.UI) { field.text }).isEqualTo(missing)
  }

  @Test
  fun `an expansion of a root that stays unmounted does not mount again`(): Unit = timeoutRunBlocking {
    val contributor = StoppedRootContributor(root, statusAfterMount = UniversalFileChooserContributor.MountStatus.Unmounted) {}
    val tree = findTree(createPanel(contributor))
    awaitRowCount(tree, 1)

    withContext(Dispatchers.UI) { tree.expandPath(tree.getPathForRow(0)) }
    awaitCount(contributor.mountCalls, 1)
    delay(1000.milliseconds)

    assertThat(contributor.mountCalls.get()).isEqualTo(1)
  }

  @Test
  fun `a typed path does not repeat a cancelled mount that an expansion started`(): Unit = timeoutRunBlocking {
    val mountResult = CompletableDeferred<Unit>()
    val contributor = StoppedRootContributor(root, statusAfterMount = UniversalFileChooserContributor.MountStatus.Unmounted) {
      mountResult.await()
    }
    checkMountIsNotRepeated(contributor) { mountResult.complete(Unit) }
  }

  @Test
  fun `a typed path does not repeat a failed mount that an expansion started`(): Unit = timeoutRunBlocking {
    val mountResult = CompletableDeferred<Unit>()
    val contributor = StoppedRootContributor(root) { mountResult.await() }
    checkMountIsNotRepeated(contributor) { mountResult.completeExceptionally(IllegalStateException("cannot start")) }
  }

  private suspend fun checkMountIsNotRepeated(contributor: StoppedRootContributor, endMount: () -> Unit) {
    val panel = createPanel(contributor)
    val tree = findTree(panel)
    awaitRowCount(tree, 1)
    val field = findPathField(panel)

    withContext(Dispatchers.UI) { tree.expandPath(tree.getPathForRow(0)) }
    awaitCount(contributor.mountCalls, 1)
    pressEnter(field, root.resolve("missing").toString())
    delay(200.milliseconds)
    assertThat(hasPathError(field)).isFalse()
    endMount()
    awaitPathError(field)
    delay(500.milliseconds)

    assertThat(contributor.mountCalls.get()).isEqualTo(1)
    assertThat(hasPathError(field)).isTrue()
  }

  @Test
  fun `a text that changes during the mount stays and the old path is not selected`(): Unit = timeoutRunBlocking {
    val target = root.resolve("target")
    val mountResult = CompletableDeferred<Unit>()
    val contributor = StoppedRootContributor(root) {
      mountResult.await()
      Files.createDirectories(target)
    }
    val panel = createPanel(contributor)
    val tree = findTree(panel)
    awaitRowCount(tree, 1)
    val field = findPathField(panel)
    // The load of the roots clears this selection.
    withContext(Dispatchers.UI) {
      tree.setSelectionRow(0)
      field.document.remove(0, field.document.length)
    }

    pressEnter(field, target.toString())
    awaitCount(contributor.mountCalls, 1)
    withContext(Dispatchers.UI) { field.document.insertString(field.document.length, "x", null) }
    mountResult.complete(Unit)
    delay(1000.milliseconds)

    assertThat(withContext(Dispatchers.UI) { field.text }).isEqualTo("${target}x")
    assertThat(withContext(Dispatchers.UI) { panel.getSelectedFiles() }).doesNotContain(target)
    assertThat(hasPathError(field)).isFalse()
  }

  @Test
  fun `a later path replaces the path whose mount is in progress`(): Unit = timeoutRunBlocking {
    val first = root.resolve("first")
    val second = root.resolve("second")
    val mountResult = CompletableDeferred<Unit>()
    val contributor = StoppedRootContributor(root) {
      mountResult.await()
      Files.createDirectories(first)
      Files.createDirectories(second)
    }
    val panel = createPanel(contributor)
    awaitRowCount(findTree(panel), 1)
    val field = findPathField(panel)

    pressEnter(field, first.toString())
    awaitCount(contributor.mountCalls, 1)
    withContext(Dispatchers.UI) { field.document.remove(0, field.document.length) }
    pressEnter(field, second.toString())
    mountResult.complete(Unit)
    awaitSelection(panel, second)
    delay(1000.milliseconds)

    assertThat(withContext(Dispatchers.UI) { panel.getSelectedFiles() }).containsExactly(second)
    assertThat(withContext(Dispatchers.UI) { field.text }).isEqualTo(second.toString())
  }

  @Test
  fun `a typed path waits for the mount that an expansion started`(): Unit = timeoutRunBlocking {
    val target = root.resolve("target")
    val mountResult = CompletableDeferred<Unit>()
    val contributor = StoppedRootContributor(root) {
      mountResult.await()
      Files.createDirectories(target)
    }
    val panel = createPanel(contributor)
    val tree = findTree(panel)
    awaitRowCount(tree, 1)
    val field = findPathField(panel)

    withContext(Dispatchers.UI) { tree.expandPath(tree.getPathForRow(0)) }
    awaitCount(contributor.mountCalls, 1)
    pressEnter(field, target.toString())
    delay(200.milliseconds)
    assertThat(hasPathError(field)).isFalse()
    mountResult.complete(Unit)
    awaitSelection(panel, target)

    assertThat(contributor.mountCalls.get()).isEqualTo(1)
    assertThat(withContext(Dispatchers.UI) { field.text }).isEqualTo(target.toString())
  }

  @Test
  fun `a typed path waits for the mount of a virtual root and then mounts its own root`(): Unit = timeoutRunBlocking {
    val target = root.resolve("target")
    val virtualRootMount = CompletableDeferred<Path?>()
    val contributor = StoppedRootContributor(root, virtualRootMount) { Files.createDirectories(target) }
    val panel = createPanel(contributor)
    val tree = findTree(panel)
    awaitRowCount(tree, 2)
    val field = findPathField(panel)

    withContext(Dispatchers.UI) { tree.expandPath(tree.getPathForRow(1)) }
    awaitCount(contributor.virtualMountCalls, 1)
    pressEnter(field, target.toString())
    delay(200.milliseconds)
    assertThat(contributor.mountCalls.get()).isZero()
    // The chooser selects this path after the mount, unless a typed path is pending.
    virtualRootMount.complete(root.root)
    awaitSelection(panel, target)

    assertThat(contributor.mountCalls.get()).isEqualTo(1)
    assertThat(withContext(Dispatchers.UI) { field.text }).isEqualTo(target.toString())
  }

  @Test
  fun `OK on a path under an unmounted root mounts it once and confirms the path`(): Unit = timeoutRunBlocking {
    val target = root.resolve("target")
    val contributor = StoppedRootContributor(root) { Files.createDirectories(target) }
    val panel = createPanel(contributor)
    awaitRowCount(findTree(panel), 1)
    val field = findPathField(panel)
    val confirmed = CompletableDeferred<List<Path>>()

    typeText(field, target.toString())
    withContext(Dispatchers.UI) { panel.confirmOk { confirmed.complete(panel.getSelectedFiles()) } }

    assertThat(confirmed.await()).containsExactly(target)
    assertThat(contributor.mountCalls.get()).isEqualTo(1)
    assertThat(hasPathError(field)).isFalse()
  }

  @Test
  fun `OK checks after the mount that the user can choose the path`(): Unit = timeoutRunBlocking {
    val target = root.resolve("target")
    val contributor = StoppedRootContributor(root) { Files.createDirectories(target) }
    val panel = createPanel(contributor, FileChooserDescriptor(true, false, false, false))
    awaitRowCount(findTree(panel), 1)
    val field = findPathField(panel)
    val confirmations = AtomicInteger()

    typeText(field, target.toString())
    withContext(Dispatchers.UI) { panel.confirmOk { confirmations.incrementAndGet() } }
    awaitPathError(field)

    assertThat(contributor.mountCalls.get()).isEqualTo(1)
    assertThat(confirmations.get()).isZero()
  }

  @Test
  fun `OK on a path that is missing after the mount shows the error and does not confirm`(): Unit = timeoutRunBlocking {
    val contributor = StoppedRootContributor(root) {}
    val panel = createPanel(contributor)
    awaitRowCount(findTree(panel), 1)
    val field = findPathField(panel)
    val confirmations = AtomicInteger()

    typeText(field, root.resolve("missing").toString())
    withContext(Dispatchers.UI) { panel.confirmOk { confirmations.incrementAndGet() } }
    awaitPathError(field)

    assertThat(contributor.mountCalls.get()).isEqualTo(1)
    assertThat(confirmations.get()).isZero()
  }

  @Test
  fun `OK on a missing path under a mounted root shows the error and does not mount or confirm`(): Unit = timeoutRunBlocking {
    val contributor = StoppedRootContributor(root) {}
    contributor.status = UniversalFileChooserContributor.MountStatus.Mounted
    val panel = createPanel(contributor)
    awaitRowCount(findTree(panel), 1)
    val field = findPathField(panel)
    val confirmations = AtomicInteger()

    typeText(field, root.resolve("missing").toString())
    withContext(Dispatchers.UI) { panel.confirmOk { confirmations.incrementAndGet() } }
    awaitPathError(field)

    assertThat(contributor.mountCalls.get()).isZero()
    assertThat(confirmations.get()).isZero()
  }

  @Test
  fun `OK shows the error and does not confirm when the mount fails`(): Unit = timeoutRunBlocking {
    val contributor = StoppedRootContributor(root) { throw IllegalStateException("cannot start") }
    val panel = createPanel(contributor)
    val tree = findTree(panel)
    awaitRowCount(tree, 1)
    val field = findPathField(panel)
    val confirmations = AtomicInteger()

    typeText(field, root.resolve("missing").toString())
    withContext(Dispatchers.UI) { panel.confirmOk { confirmations.incrementAndGet() } }
    awaitPathError(field)
    awaitRootError(tree)

    assertThat(contributor.mountCalls.get()).isEqualTo(1)
    assertThat(confirmations.get()).isZero()
  }

  @Test
  fun `a text that changes during the mount cancels the confirmation`(): Unit = timeoutRunBlocking {
    val target = root.resolve("target")
    val mountResult = CompletableDeferred<Unit>()
    val contributor = StoppedRootContributor(root) {
      mountResult.await()
      Files.createDirectories(target)
    }
    val panel = createPanel(contributor)
    awaitRowCount(findTree(panel), 1)
    val field = findPathField(panel)
    val confirmations = AtomicInteger()

    typeText(field, target.toString())
    withContext(Dispatchers.UI) { panel.confirmOk { confirmations.incrementAndGet() } }
    awaitCount(contributor.mountCalls, 1)
    withContext(Dispatchers.UI) { field.document.insertString(field.document.length, "x", null) }
    mountResult.complete(Unit)
    delay(1000.milliseconds)

    assertThat(confirmations.get()).isZero()
    assertThat(withContext(Dispatchers.UI) { field.text }).isEqualTo("${target}x")
    assertThat(hasPathError(field)).isFalse()
  }

  @Test
  fun `OK during the mount of a pasted path confirms the path once`(): Unit = timeoutRunBlocking {
    val target = root.resolve("target")
    val mountResult = CompletableDeferred<Unit>()
    val contributor = StoppedRootContributor(root) {
      mountResult.await()
      Files.createDirectories(target)
    }
    val panel = createPanel(contributor)
    awaitRowCount(findTree(panel), 1)
    val field = findPathField(panel)
    val confirmations = AtomicInteger()
    val confirmed = CompletableDeferred<List<Path>>()

    withContext(Dispatchers.UI) { field.document.insertString(0, target.toString(), null) }
    awaitCount(contributor.mountCalls, 1)
    withContext(Dispatchers.UI) {
      panel.confirmOk {
        confirmations.incrementAndGet()
        confirmed.complete(panel.getSelectedFiles())
      }
    }
    mountResult.complete(Unit)

    assertThat(confirmed.await()).containsExactly(target)
    delay(500.milliseconds)
    assertThat(confirmations.get()).isEqualTo(1)
  }
}
