// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.impl

import com.intellij.execution.ProgramRunnerUtil
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.execution.configurations.ConfigurationType
import com.intellij.execution.configurations.ConfigurationTypeUtil
import com.intellij.icons.AllIcons
import com.intellij.openapi.project.DumbService
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.LayeredIcon
import com.intellij.ui.SimpleTextAttributes
import com.intellij.util.ui.EmptyIcon
import javax.swing.JTree
import javax.swing.tree.DefaultMutableTreeNode

/** [runManagerOf] gives the run manager that owns the configurations of the row of a node. */
internal class RunConfigurableTreeRenderer(
  private val runManagerOf: (DefaultMutableTreeNode) -> RunManagerImpl,
) : ColoredTreeCellRenderer() {
  override fun customizeCellRenderer(tree: JTree, value: Any, selected: Boolean, expanded: Boolean, leaf: Boolean, row: Int, hasFocus: Boolean) {
    if (value !is DefaultMutableTreeNode) {
      return
    }

    val userObject = value.userObject
    var isShared: Boolean? = null
    val name = getUserObjectName(userObject)
    val runManager = runManagerOf(value)
    val isDumb = !runManager.project.isDisposed && DumbService.isDumb(runManager.project)
    when (userObject) {
      is ConfigurationType -> {
        val parent = value.parent as DefaultMutableTreeNode
        val simpleTextAttributes = when {
          parent.isRoot || parent.userObject is RunConfigurableProjectNode -> SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES
          isDumb && !ConfigurationTypeUtil.isEditableInDumbMode(userObject) -> SimpleTextAttributes.GRAYED_ATTRIBUTES
          else -> SimpleTextAttributes.REGULAR_ATTRIBUTES
        }
        append(name, simpleTextAttributes)
        icon = userObject.icon
      }
      is String -> {
        // folder
        append(name, SimpleTextAttributes.REGULAR_ATTRIBUTES)
        icon = AllIcons.Nodes.Folder
      }
      is RunConfigurableProjectNode -> {
        append(name, SimpleTextAttributes.REGULAR_ATTRIBUTES)
        icon = AllIcons.Nodes.Folder
      }
      is ConfigurationFactory -> {
        append(name,
               if (isDumb && !userObject.isEditableInDumbMode) SimpleTextAttributes.GRAYED_ATTRIBUTES else SimpleTextAttributes.REGULAR_ATTRIBUTES)
        icon = userObject.icon
      }
      else -> {
        var configuration: RunnerAndConfigurationSettings? = null
        if (userObject is SingleConfigurationConfigurable<*>) {
          val configurationSettings: RunnerAndConfigurationSettings = userObject.settings
          configuration = configurationSettings
          isShared = userObject.isStoredInFile
          icon = ProgramRunnerUtil.getConfigurationIcon(configurationSettings, !userObject.isValid)
        }
        else if (userObject is RunnerAndConfigurationSettings) {
          isShared = userObject.isShared
          icon = runManager.getConfigurationIcon(userObject)
          configuration = userObject
        }
        if (configuration != null) {
          val simpleTextAttributes = when {
            configuration.isTemporary -> SimpleTextAttributes.GRAY_ATTRIBUTES
            isDumb && !ConfigurationTypeUtil.isEditableInDumbMode(configuration) -> SimpleTextAttributes.GRAY_ATTRIBUTES
            else -> SimpleTextAttributes.REGULAR_ATTRIBUTES
          }
          append(name, simpleTextAttributes)
        }
      }
    }

    if (isShared == null) {
      iconTextGap = 2
    }
    else {
      icon = LayeredIcon.layeredIcon(arrayOf(icon, if (isShared) AllIcons.Nodes.Shared else EmptyIcon.ICON_16))
      iconTextGap = 0
    }
  }
}