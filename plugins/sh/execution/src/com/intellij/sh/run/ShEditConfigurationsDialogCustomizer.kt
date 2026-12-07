// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.execution.impl.EditConfigurationsDialogCustomizer
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.registry.RegistryManager
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.sh.ShBundle
import javax.swing.Action

private const val LIGHT_DIALOG_REGISTRY_KEY = "sh.run.configuration.light.dialog"

/**
 * Shows the "Run Configuration" title, and the Cancel, Apply and Run buttons in the run configuration dialog.
 * The Run button is the default button, and it takes the place of the OK button.
 * The Run button has no icon and no options of the other executors.
 * The dialog shows the Shell Script configurations as a list, and it has no link to the configuration templates.
 *
 * The extension is available only in a light product mode when the registry key `sh.run.configuration.light.dialog` is on.
 */
internal class ShEditConfigurationsDialogCustomizer : EditConfigurationsDialogCustomizer {

  override fun isAvailable(): Boolean = IdeProductMode.isLight && RegistryManager.getInstance().`is`(LIGHT_DIALOG_REGISTRY_KEY)

  override fun getTitle(): String = ShBundle.message("sh.run.light.dialog.title")

  override fun createActions(actions: Array<Action>, okAction: Action, runAction: Action): Array<Action> {
    runAction.putValue(DialogWrapper.DEFAULT_ACTION, true)
    return (actions.filter { it !== okAction } + runAction).toTypedArray()
  }

  override fun getConfigurationType(): ShConfigurationType = ShConfigurationType.getInstance()

  override fun hasTemplatesLink(): Boolean = false

  override fun isRunOnly(): Boolean = true
}
