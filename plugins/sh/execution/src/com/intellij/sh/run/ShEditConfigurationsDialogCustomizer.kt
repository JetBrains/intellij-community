// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.execution.impl.EditConfigurationsDialogCustomizer
import com.intellij.openapi.extensions.ExtensionNotApplicableException
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.sh.ShBundle
import javax.swing.Action

/**
 * Shows the "Run Configuration" title, and the Cancel, Apply and Run buttons in the run configuration dialog.
 * The Run button is the default button, and it takes the place of the OK button.
 * The Run button has no icon and no options of the other executors.
 * The dialog shows the Shell Script configurations as a list, and it has no link to the configuration templates.
 *
 * The extension is available only when [ShLightRunConfigurationEditor.isEnabled] returns `true`.
 */
internal class ShEditConfigurationsDialogCustomizer : EditConfigurationsDialogCustomizer {
  init {
    if (!ShLightRunConfigurationEditor.isEnabled()) {
      throw ExtensionNotApplicableException.create()
    }
  }

  override fun getTitle(): String = ShBundle.message("sh.run.light.dialog.title")

  override fun createActions(actions: Array<Action>, okAction: Action, runAction: Action): Array<Action> {
    runAction.putValue(DialogWrapper.DEFAULT_ACTION, true)
    return (actions.filter { it !== okAction } + runAction).toTypedArray()
  }

  override fun getConfigurationType(): ShConfigurationType = ShConfigurationType.getInstance()

  override fun hasTemplatesLink(): Boolean = false

  override fun isRunOnly(): Boolean = true
}
