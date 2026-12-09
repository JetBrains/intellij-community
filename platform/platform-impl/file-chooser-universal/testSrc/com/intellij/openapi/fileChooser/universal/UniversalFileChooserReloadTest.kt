// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileChooser.universal

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.UI
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.ui.ComponentWithEmptyText
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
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
 * Tests that the chooser loads the roots of a tab again when the contributor asks for it.
 */
@TestApplication
class UniversalFileChooserReloadTest {
  private val projectFixture = projectFixture()

  @TempDir
  lateinit var root: Path

  private val disposable: Disposable = Disposer.newDisposable()

  @AfterEach
  fun disposePanel(): Unit = timeoutRunBlocking {
    // The tree model of the chooser requires the UI thread for its disposal.
    withContext(Dispatchers.UI) { Disposer.dispose(disposable) }
  }

  private class TestContributor(private val realRoots: MutableList<Path>) : UniversalFileChooserContributor {
    val rootsCalls = AtomicInteger()
    val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    @Volatile
    var emptyText: String? = null

    override val tabTitle: String = "Test"

    override suspend fun getRoots(): List<UniversalFileChooserContributor.Root> {
      rootsCalls.incrementAndGet()
      return realRoots.map { UniversalFileChooserContributor.asDefaultRoot(it) }
    }

    override fun rootChanges(): Flow<Unit> = changes

    override fun getNoEntriesText(): String? = emptyText

    override suspend fun getMountStatus(path: Path): UniversalFileChooserContributor.MountStatus =
      UniversalFileChooserContributor.MountStatus.Permanent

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
    while (!withContext(Dispatchers.UI) { tree.rowCount == expected && (0 until expected).all { tree.getPathForRow(it).lastPathComponent is NioFileNode } }) {
      delay(20)
    }
  }

  private suspend fun awaitCount(counter: AtomicInteger, expected: Int) {
    while (counter.get() != expected) {
      delay(20)
    }
  }

  private fun newRoot(name: String): Path = Files.createDirectories(root.resolve(name))

  @Test
  fun `a value of the root changes loads the roots again`(): Unit = timeoutRunBlocking {
    val roots = mutableListOf(newRoot("one"))
    val contributor = TestContributor(roots)
    val tree = findTree(createPanel(contributor))
    awaitRowCount(tree, 1)
    val rootsCallsBefore = contributor.rootsCalls.get()

    roots.add(newRoot("two"))
    contributor.changes.emit(Unit)

    awaitCount(contributor.rootsCalls, rootsCallsBefore + 1)
    awaitRowCount(tree, 2)
    assertThat(contributor.rootsCalls.get()).isEqualTo(rootsCallsBefore + 1)
  }

  @Test
  fun `the tree shows the empty text of the contributor after each load of the roots`(): Unit = timeoutRunBlocking {
    val contributor = TestContributor(mutableListOf())
    contributor.emptyText = "First text"
    val tree = findTree(createPanel(contributor))
    awaitEmptyText(tree, "First text")

    contributor.emptyText = "Second text"
    contributor.changes.emit(Unit)

    awaitEmptyText(tree, "Second text")
  }

  private suspend fun awaitEmptyText(tree: JTree, expected: String) {
    while (withContext(Dispatchers.UI) { (tree as ComponentWithEmptyText).emptyText.text } != expected) {
      delay(20)
    }
  }
}
