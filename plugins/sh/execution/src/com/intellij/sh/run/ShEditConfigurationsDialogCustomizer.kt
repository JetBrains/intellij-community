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
 * Shows the "Run Configuration" title in the run configuration dialog.
 * The dialog shows the Shell Script configurations as a list, and it has no link to the configuration templates.
 * The IDE starts a configuration of any type only with the Run executor, so the IDE has no Debug actions.
 * The run widget has no More button.
 *
 * The run widget of a frame without run configurations shows only the button "Run…".
 * The button opens the dialog with a new Shell Script configuration.
 * This dialog shows the Cancel, Apply and Run buttons. The Run button is the default button, and it takes the place of the OK button.
 *
 * The extension is available only when [isLightRunOnly] is `true`.
 */
internal class ShEditConfigurationsDialogCustomizer : EditConfigurationsDialogCustomizer {

  companion object {
    /**
     * Tells if the IDE starts a Shell Script configuration only with the Run executor.
     *
     * The result is `true` only in a light product mode when the registry key `sh.run.configuration.light.dialog` is on.
     * Then [ShRunProgramRunner] does not start a Shell Script configuration with the Debug executor.
     */
    @JvmStatic
    fun isLightRunOnly(): Boolean = IdeProductMode.isLight && RegistryManager.getInstance().`is`(LIGHT_DIALOG_REGISTRY_KEY)
  }

  override fun isAvailable(): Boolean = isLightRunOnly()

  override fun getTitle(): String = ShBundle.message("sh.run.light.dialog.title")

  override fun createNewConfigurationActions(actions: Array<Action>, okAction: Action, runAction: Action): Array<Action> {
    runAction.putValue(DialogWrapper.DEFAULT_ACTION, true)
    return (actions.filter { it !== okAction } + runAction).toTypedArray()
  }

  override fun getConfigurationType(): ShConfigurationType = ShConfigurationType.getInstance()

  override fun hasTemplatesLink(): Boolean = false

  override fun isRunOnly(): Boolean = true

  override fun getNewConfigurationFactory(): ShConfigurationType = ShConfigurationType.getInstance()

  override fun hasRunWidgetMoreButton(): Boolean = false
}
