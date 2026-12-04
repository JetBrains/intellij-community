// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.impl

import com.intellij.execution.configurations.ConfigurationType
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
   * Returns the button actions of the dialog in their order.
   *
   * [actions] holds the default button actions of the dialog. [okAction] is one of them.
   * [runAction] applies the changes and closes the dialog as [okAction] does, and then it starts the selected configuration.
   * [actions] does not hold [runAction].
   *
   * The dialog calls the method only when it has a data context. Without the data context, the dialog has no Run button,
   * and it keeps its default button actions.
   */
  fun createActions(actions: Array<Action>, okAction: Action, runAction: Action): Array<Action>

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
   * Tells if the Run button starts the selected configuration only with the Run executor.
   *
   * Such a Run button has no icon and no options of the other executors.
   */
  fun isRunOnly(): Boolean = false

}
