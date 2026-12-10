// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.impl

import com.intellij.execution.Executor
import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.execution.configurations.ConfigurationType
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.util.NlsContexts
import org.jetbrains.annotations.ApiStatus
import javax.swing.Action

@ApiStatus.Internal
interface EditConfigurationsDialogCustomizer {

  companion object {
    private val EP_NAME: ExtensionPointName<EditConfigurationsDialogCustomizer> =
      ExtensionPointName("com.intellij.execution.editConfigurationsDialogCustomizer")

    /**
     * Returns the first available extension, or `null` when no extension is available.
     *
     * The method checks [isAvailable] at each call, because the platform keeps the extension instances.
     */
    @JvmStatic
    fun getInstance(): EditConfigurationsDialogCustomizer? = EP_NAME.extensionList.firstOrNull { it.isAvailable() }

    /**
     * Tells if the IDE hides the actions that start a configuration with [executor].
     *
     * The result is `true` when the available extension starts a configuration only with the Run executor, see [isRunOnly],
     * and [executor] is another executor.
     * Then the run widget, its popup, the Run menu and the context menus have no actions of [executor], for any configuration type.
     * The popup that chooses a configuration also has no [executor].
     * See [com.intellij.execution.actions.ChooseRunConfigurationPopupAction].
     */
    @JvmStatic
    fun hidesExecutor(executor: Executor): Boolean {
      return executor.id != DefaultRunExecutor.EXECUTOR_ID && getInstance()?.isRunOnly() == true
    }
  }

  /**
   * Tells if the extension customizes the dialog now.
   *
   * The result can change while the IDE runs, for example when the product mode changes.
   */
  fun isAvailable(): Boolean = true

  /**
   * Returns the title of the dialog.
   */
  fun getTitle(): @NlsContexts.DialogTitle String

  /**
   * Returns the button actions of the dialog that opens with a new configuration, in their order.
   *
   * [actions] holds the default button actions of the dialog. [okAction] is one of them.
   * [runAction] applies the changes and closes the dialog as [okAction] does, and then it starts the selected configuration.
   * [actions] does not hold [runAction].
   *
   * The dialog calls the method only when it opens with a new configuration and a data context.
   * Otherwise, the dialog shows the Run button before its default button actions.
   * Without the data context, the dialog has no Run button.
   */
  fun createNewConfigurationActions(actions: Array<Action>, okAction: Action, runAction: Action): Array<Action>

  /**
   * Returns the only configuration type that the dialog shows, or `null` to show all types.
   *
   * With a type, the tree shows the configurations of the type as a list, without the node of the type.
   * The configurations of the other types stay in the project, and the dialog does not show them.
   */
  fun getConfigurationType(): ConfigurationType? = null

  /**
   * Tells if the dialog shows the link that opens the configuration templates.
   */
  fun hasTemplatesLink(): Boolean = true

  /**
   * Tells if the IDE starts a configuration only with the Run executor.
   *
   * The Run button of the dialog then has no options of the other executors.
   * The IDE also hides the actions of the other executors, see [hidesExecutor].
   */
  fun isRunOnly(): Boolean = false

  /**
   * Returns the factory of the configuration that the run widget creates, or `null`.
   *
   * With a factory, the run widget of a frame without run configurations shows only the button "Run…".
   * The button opens the dialog with a new configuration of the factory, see [createNewConfigurationActions].
   */
  fun getNewConfigurationFactory(): ConfigurationFactory? = null

  /**
   * Tells if the run widget shows the More button.
   *
   * The button opens the popup with the other actions of the selected configuration.
   * See [com.intellij.execution.ui.MoreRunToolbarActions].
   */
  fun hasRunWidgetMoreButton(): Boolean = true

}
