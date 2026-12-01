// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.projectView.tests

import com.intellij.ide.dnd.DnDAction
import com.intellij.ide.projectView.PresentationData
import com.intellij.ide.projectView.ProjectViewNode
import com.intellij.ide.projectView.TreeStructureProvider
import com.intellij.ide.projectView.ViewSettings
import com.intellij.ide.projectView.impl.nodes.AbstractPsiBasedNode
import com.intellij.ide.projectView.impl.nodes.BasePsiNode
import com.intellij.ide.util.treeView.AbstractTreeNode
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.projectView.impl.project.ProjectPaneModel
import com.intellij.psi.PsiElement
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.junit.jupiter.api.Test

private const val GROUP = "guide"

/** The drag and drop of nodes inside one pane. */
@TestApplication
internal class ProjectViewPaneDnDTest : AbstractProjectViewPaneTest() {
  private val project = projectFixture(pathFixture = tempPathFixture(subdirName = "pvDnD"), openAfterCreation = true)
  private val srcRoot = project.moduleFixture(name = "pvDnD").sourceRootFixture(pathFixture = tempPathFixture(subdirName = "src"))
  private val disposable = disposableFixture()

  @Test
  fun `the move of a group node moves every file of the group`() = timeoutRunBlocking(PANE_TEST_TIMEOUT) {
    val src = srcRoot.get().virtualFile
    val (from, to) = edtWriteAction {
      val from = src.createChildDirectory(this@ProjectViewPaneDnDTest, "from")
      from.createChildData(this@ProjectViewPaneDnDTest, "$GROUP.txt")
      from.createChildData(this@ProjectViewPaneDnDTest, "$GROUP.csv")
      from to src.createChildDirectory(this@ProjectViewPaneDnDTest, "to")
    }
    TreeStructureProvider.EP.getPoint(project.get()).registerExtension(GroupTreeStructureProvider(), disposable.get())
    withProjectViewPane(project.get(), ProjectPaneModel.ID) { pane ->
      val group = pane.expand("pvDnD", "src", "from", GROUP)
      val target = pane.expand("pvDnD", "src", "to")
      IndexingTestUtil.suspendUntilIndexesAreReady(project.get())

      pane.requestDnD(listOf(group), target, DnDAction.MOVE)

      waitUntil("Every file of the group should move from src/from to src/to", PANE_TEST_WAIT_TIMEOUT) {
        readAction { from.children.isEmpty() && to.children.map { it.name }.sorted() == listOf("$GROUP.csv", "$GROUP.txt") }
      }
    }
  }
}

/** Groups the files named `guide.*` of a directory under one [GroupNode], as the Markdown plugin groups its documents. */
private class GroupTreeStructureProvider : TreeStructureProvider {
  override fun modify(
    parent: AbstractTreeNode<*>,
    children: Collection<AbstractTreeNode<*>>,
    settings: ViewSettings,
  ): Collection<AbstractTreeNode<*>> {
    if (parent is GroupNode) return children
    val grouped = children.filter { (it as? BasePsiNode<*>)?.virtualFile?.nameWithoutExtension == GROUP }
    if (grouped.size < 2) return children
    return children - grouped.toSet() + GroupNode(parent.project, grouped, settings)
  }
}

/**
 * A node with no PSI value that stands for the files of its children.
 *
 * It is the same node as `MarkdownViewNode` of the Markdown plugin.
 */
private class GroupNode(
  project: Project?,
  private val children: Collection<AbstractTreeNode<*>>,
  settings: ViewSettings,
) : AbstractPsiBasedNode<String>(project, GROUP, settings) {
  override fun extractPsiFromValue(): PsiElement? = children.filterIsInstance<BasePsiNode<*>>().firstNotNullOfOrNull { it.value }

  override fun getChildrenImpl(): Collection<AbstractTreeNode<*>> = children

  override fun getRoots(): Collection<VirtualFile> = children.filterIsInstance<ProjectViewNode<*>>().flatMapTo(LinkedHashSet()) { it.roots }

  override fun updateImpl(presentation: PresentationData) {
    presentation.presentableText = GROUP
  }

  override fun contains(file: VirtualFile): Boolean = children.any { (it as? ProjectViewNode<*>)?.contains(file) == true }
}
