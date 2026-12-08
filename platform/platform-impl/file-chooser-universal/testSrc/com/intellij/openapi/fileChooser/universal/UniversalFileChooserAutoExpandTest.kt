// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileChooser.universal

import com.intellij.openapi.Disposable
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.application.UI
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.ui.ClientProperty
import com.intellij.ui.tree.ui.DefaultTreeUI
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.JTree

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

  private suspend fun createPanel(contributor: UniversalFileChooserContributor): UniversalFileChooser.Panel =
    withContext(Dispatchers.UI) {
      UniversalFileChooser.Panel(disposable, FileChooserDescriptor(true, true, false, false), projectFixture.get(),
                                 okAction = {}, contributors = listOf(contributor))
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
}
