// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.execution.impl

import com.intellij.execution.ExecutionBundle
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.configurations.ConfigurationType
import com.intellij.lang.LangBundle
import com.intellij.openapi.actionSystem.ActionToolbarPosition
import com.intellij.openapi.project.Project
import com.intellij.ui.ClientProperty
import com.intellij.ui.JBColor
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.ToolbarDecorator
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBPanelWithEmptyText
import com.intellij.ui.tree.ui.Control
import com.intellij.util.ui.JBDimension
import com.intellij.util.ui.JBUI
import org.jetbrains.annotations.ApiStatus
import java.awt.BorderLayout
import java.awt.event.MouseEvent
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.tree.DefaultMutableTreeNode

open class ProjectRunConfigurationConfigurable(project: Project) : RunConfigurable(project) {

  @ApiStatus.Internal
  override val onlyType: ConfigurationType? = EditConfigurationsDialogCustomizer.getInstance()?.getConfigurationType()

  override fun createLeftPanel(): JComponent {

    if (project.isDefault) {
      return ScrollPaneFactory.createScrollPane(tree)
    }

    val removeAction = MyRemoveAction()
    toolbarDecorator = ToolbarDecorator.createDecorator(tree)
      .setToolbarPosition(ActionToolbarPosition.TOP)
      .setPanelBorder(JBUI.Borders.empty())
      .setScrollPaneBorder(JBUI.Borders.empty())
      .setAddAction(toolbarAddAction).setAddActionName(ExecutionBundle.message("add.new.run.configuration.action2.name"))
      .setRemoveAction(removeAction).setRemoveActionUpdater(removeAction)
      .setRemoveActionName(ExecutionBundle.message("remove.run.configuration.action.name"))

      .addExtraAction(MyCopyAction())
      .addExtraAction(MySaveAction())
      .addExtraAction(MyCreateFolderAction())
      .addExtraAction(MySortFolderAction())
      .setMinimumSize(JBDimension(200, 200))
      .setButtonComparator(ExecutionBundle.message("add.new.run.configuration.action2.name"),
                           ExecutionBundle.message("remove.run.configuration.action.name"),
                           LangBundle.message("copy.configuration.action.name"),
                           ExecutionBundle.message("action.name.save.configuration"),
                           ExecutionBundle.message("run.configuration.edit.default.configuration.settings.text"),
                           ExecutionBundle.message("move.up.action.name"),
                           ExecutionBundle.message("move.down.action.name"),
                           ExecutionBundle.message("run.configuration.create.folder.text"))
      .setForcedDnD()
    val panel = JPanel(BorderLayout())
    panel.background = JBColor.background()
    panel.add(toolbarDecorator!!.createPanel(), BorderLayout.CENTER)
    if (EditConfigurationsDialogCustomizer.getInstance()?.hasTemplatesLink() != false) {
      val actionLink = ActionLink(ExecutionBundle.message("edit.configuration.templates")) {
        showTemplatesDialog(selectedProject, selectedConfigurationType)
      }
      actionLink.border = JBUI.Borders.empty(10)
      actionLink.background = JBColor.background()
      panel.add(actionLink, BorderLayout.SOUTH)
    }
    initTree()
    return panel
  }

  override fun typeOrFactorySelected(userObject: Any) {
    drawPressAddButtonMessage(userObject as ConfigurationType)
  }

  /**
   * Adds the configurations of the run manager to [model], the [root]. With [onlyType], the tree does not show the [root].
   */
  override fun addRunConfigurationsToModel(model: DefaultMutableTreeNode) {
    if (onlyType != null) {
      // the code finds the type of a node in the nodes above it, so the root is the node of the only type
      model.userObject = onlyType
      // a folder keeps its expand control, and a configuration of the list has no indent
      ClientProperty.put(tree, Control.Painter.KEY, Control.Painter.LEAF_WITHOUT_INDENT)
    }
    addConfigurationNodes(model, runManager)
  }

  /**
   * Adds the configurations of [runManager] to [typeParent], see [typeParents].
   *
   * Without [onlyType], the type nodes go to [typeParent], with the folders and the configurations below them.
   * With [onlyType], [typeParent] is the node of the type, and the folders and the configurations of the type go to it.
   */
  @ApiStatus.Internal
  protected fun addConfigurationNodes(typeParent: DefaultMutableTreeNode, runManager: RunManagerImpl) {
    val configurations = runManager.getAllConfigurationsGroupedByTypeAndFolder()
    val onlyType = onlyType
    if (onlyType != null) {
      configurations[onlyType]?.let { addFolderNodes(typeParent, it) }
      return
    }
    for ((type, folderMap) in configurations) {
      val typeNode = DefaultMutableTreeNode(type)
      typeParent.add(typeNode)
      addFolderNodes(typeNode, folderMap)
    }
  }

  /**
   * Adds the folders of [folderMap] to [typeNode], and the configurations below the folders or below [typeNode].
   */
  private fun addFolderNodes(typeNode: DefaultMutableTreeNode, folderMap: Map<String?, List<RunnerAndConfigurationSettings>>) {
    for ((folder, configurations) in folderMap.entries) {
      val node: DefaultMutableTreeNode
      if (folder == null) {
        node = typeNode
      }
      else {
        node = DefaultMutableTreeNode(folder)
        typeNode.add(node)
      }

      for (it in configurations) {
        node.add(DefaultMutableTreeNode(it))
      }
    }
  }

  override fun createTipPanelAboutAddingNewRunConfiguration(configurationType: ConfigurationType?): JComponent {
    val messagePanel = JBPanelWithEmptyText()
    messagePanel.emptyText.appendLine(ExecutionBundle.message("status.text.add.new.run.configuration"), SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES) {
      if (configurationType == null) {
        toolbarAddAction.showAddPopup(true, it.source as MouseEvent)
      }
      else if (configurationType.configurationFactories.isNotEmpty()) createNewConfiguration(configurationType.configurationFactories[0])
    }.appendLine(ExecutionBundle.message("status.text.or.select.run.configuration.to.edit"), SimpleTextAttributes.GRAYED_ATTRIBUTES, null)
    return messagePanel
  }
}