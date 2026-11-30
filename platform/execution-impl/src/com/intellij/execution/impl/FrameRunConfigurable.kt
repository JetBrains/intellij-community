// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.impl

import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.configurations.ConfigurationType
import com.intellij.execution.ui.FrameRunConfigurations
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.observable.util.whenDisposed
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.util.ui.tree.TreeUtil
import javax.swing.JComponent
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.TreeNode
import javax.swing.tree.TreePath

/**
 * The configurable of the "Run/Debug Configurations" dialog for a frame with several run projects,
 * see [FrameRunConfigurations.runProjectsOf].
 *
 * The tree has one directory for each of [runProjects], in their order, also for a run project with no configuration.
 * The type nodes of a run project are below its directory, and the directory works with the run manager of its project.
 * A node never moves to another directory. The directory of a run project that closes leaves the tree with its nodes.
 */
internal class FrameRunConfigurable(
  project: Project,
  private val runProjects: List<Project>,
  private val initialSelection: RunnerAndConfigurationSettings? = null,
) : ProjectRunConfigurationConfigurable(project) {
  private val projectNodes: List<DefaultMutableTreeNode>
    get() = (0 until root.childCount)
      .map { root.getChildAt(it) as DefaultMutableTreeNode }
      .filter { it.userObject is RunConfigurableProjectNode }

  override fun createLeftPanel(): JComponent {
    val panel = super.createLeftPanel()
    for (projectNode in projectNodes) {
      tree.expandPath(TreePath(projectNode.path))
    }
    for (runProject in runProjects) {
      runProject.whenDisposed(this) {
        ApplicationManager.getApplication().invokeLater({ removeProjectNode(runProject) }, ModalityState.any()) { Disposer.isDisposed(this@FrameRunConfigurable) }
      }
    }
    return panel
  }

  private fun removeProjectNode(closedProject: Project) {
    val projectNode = projectNodes.firstOrNull { (it.userObject as RunConfigurableProjectNode).project === closedProject } ?: return
    val selectionLost = tree.selectionPaths.orEmpty().any { projectNode.isNodeDescendant(it.lastPathComponent as? DefaultMutableTreeNode) }
    for (node in projectNode.preorderEnumeration()) {
      ((node as? DefaultMutableTreeNode)?.userObject as? SingleConfigurationConfigurable<*>)?.disposeUIResources()
    }
    treeModel.removeNodeFromParent(projectNode)
    if (selectionLost) {
      val nodeToSelect = typeParentOf(root)
      if (nodeToSelect !== root) {
        TreeUtil.selectInTree(nodeToSelect, true, tree)
      }
      else {
        tree.clearSelection()
      }
    }
  }

  override fun addRunConfigurationsToModel(model: DefaultMutableTreeNode) {
    for (runProject in runProjects) {
      val directory = RunConfigurableProjectNode(runProject, onlyType)
      val projectNode = DefaultMutableTreeNode(directory)
      model.add(projectNode)
      addConfigurationNodes(projectNode, directory.runManager)
    }
  }

  override fun getInitialSelectedConfiguration(): RunnerAndConfigurationSettings? {
    return initialSelection ?: FrameRunConfigurations.currentConfigurationOf(project) ?: super.getInitialSelectedConfiguration()
  }

  /** A run project that closed keeps its directory until the dialog removes it, but the dialog reads and changes its run manager no more. */
  override fun typeParents(): List<DefaultMutableTreeNode> {
    return projectNodes.filter { !(it.userObject as RunConfigurableProjectNode).project.isDisposed }
  }

  override fun typeParentOf(node: DefaultMutableTreeNode): DefaultMutableTreeNode {
    var current: TreeNode? = node
    while (current is DefaultMutableTreeNode) {
      if (current.userObject is RunConfigurableProjectNode) {
        return current
      }
      current = current.parent
    }
    val projectNodes = projectNodes
    val currentRunProject = FrameRunConfigurations.currentRunProjectOf(project)
    return projectNodes.firstOrNull { (it.userObject as RunConfigurableProjectNode).project === currentRunProject }
           ?: projectNodes.firstOrNull()
           ?: root
  }

  override fun runManagerOf(typeParent: DefaultMutableTreeNode): RunManagerImpl {
    return (typeParent.userObject as? RunConfigurableProjectNode)?.runManager ?: runManager
  }

  override fun updateActiveConfigurationFromSelected() {
    val configurationProject = (getSelectedConfigurable() as? SingleConfigurationConfigurable<*>)?.configuration?.project ?: return
    if (configurationProject.isDisposed) {
      return
    }
    super.updateActiveConfigurationFromSelected()
    FrameRunConfigurations.setCurrentRunProject(configurationProject)
  }
}

/**
 * The user object of the directory of [project] in the tree of [FrameRunConfigurable].
 *
 * With a [type], the directory is the node of the type, and the folders and the configurations of the type are below it.
 * The [type] is the [RunConfigurable.onlyType] of the tree.
 */
internal class RunConfigurableProjectNode(val project: Project, val type: ConfigurationType?) {
  /** The directory keeps the run manager, because a closed project gives none. */
  val runManager: RunManagerImpl = RunManagerImpl.getInstanceImpl(project)

  override fun toString(): String = project.name
}
