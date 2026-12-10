// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.impl.EditConfigurationsDialogCustomizer
import com.intellij.execution.runners.ProgramRunner
import com.intellij.openapi.Disposable
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.wm.ToolWindowId
import com.intellij.platform.productMode.ProductMode
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.event.ActionEvent
import javax.swing.AbstractAction
import javax.swing.Action

private const val LIGHT_DIALOG_REGISTRY_KEY = "sh.run.configuration.light.dialog"
private const val NEW_EDITOR_REGISTRY_KEY = "sh.run.configuration.new.editor"

@TestApplication
internal class ShEditConfigurationsDialogCustomizerTest {
  @TestDisposable
  lateinit var disposable: Disposable

  @Test
  @RegistryKey(key = LIGHT_DIALOG_REGISTRY_KEY, value = "true")
  fun `in the dialog of a new configuration, the Run button takes the place of OK and is the default button`() {
    setProductMode(ProductMode.LIGHT_MONOLITH, disposable)
    val ok = ButtonAction("OK")
    val cancel = ButtonAction("Cancel")
    val apply = ButtonAction("Apply")
    val run = ButtonAction("Run")

    val actions = ShEditConfigurationsDialogCustomizer().createNewConfigurationActions(arrayOf<Action>(ok, cancel, apply), ok, run)

    assertThat(actions).containsExactly(cancel, apply, run)
    assertThat(run.getValue(DialogWrapper.DEFAULT_ACTION)).isEqualTo(true)
  }

  @Test
  @RegistryKey(key = LIGHT_DIALOG_REGISTRY_KEY, value = "true")
  fun `the run widget creates a Shell Script configuration`() {
    setProductMode(ProductMode.LIGHT_MONOLITH, disposable)

    assertThat(ShEditConfigurationsDialogCustomizer().getNewConfigurationFactory()).isSameAs(ShConfigurationType.getInstance())
  }

  @Test
  @RegistryKey(key = LIGHT_DIALOG_REGISTRY_KEY, value = "true")
  fun `the run widget has no More button`() {
    setProductMode(ProductMode.LIGHT_MONOLITH, disposable)

    assertThat(ShEditConfigurationsDialogCustomizer().hasRunWidgetMoreButton()).isFalse()
  }

  @Test
  @RegistryKey(key = LIGHT_DIALOG_REGISTRY_KEY, value = "true")
  fun `in the light mode, a Shell Script configuration starts only with the Run executor`() {
    setProductMode(ProductMode.LIGHT_MONOLITH, disposable)

    assertThat(executorsOfShellScript()).containsExactly(DefaultRunExecutor.EXECUTOR_ID)
  }

  @Test
  @RegistryKey(key = LIGHT_DIALOG_REGISTRY_KEY, value = "true")
  fun `outside the light mode, a Shell Script configuration starts also with the Debug executor`() {
    setProductMode(ProductMode.MONOLITH, disposable)

    assertThat(executorsOfShellScript()).containsExactly(DefaultRunExecutor.EXECUTOR_ID, ToolWindowId.DEBUG)
  }

  @Test
  @RegistryKey(key = LIGHT_DIALOG_REGISTRY_KEY, value = "false")
  fun `without the registry key, a Shell Script configuration starts also with the Debug executor`() {
    setProductMode(ProductMode.LIGHT_MONOLITH, disposable)

    assertThat(executorsOfShellScript()).containsExactly(DefaultRunExecutor.EXECUTOR_ID, ToolWindowId.DEBUG)
  }

  @Test
  @RegistryKey(key = LIGHT_DIALOG_REGISTRY_KEY, value = "true")
  fun `outside the light mode, the customizer is not available`() {
    setProductMode(ProductMode.MONOLITH, disposable)

    assertThat(ShEditConfigurationsDialogCustomizer().isAvailable()).isFalse()
  }

  @Test
  @RegistryKey(key = LIGHT_DIALOG_REGISTRY_KEY, value = "true")
  fun `after the upgrade to the full mode, the dialog has no customizer`() {
    val mode = setProductMode(ProductMode.LIGHT_MONOLITH, disposable)
    assertThat(EditConfigurationsDialogCustomizer.getInstance()).isInstanceOf(ShEditConfigurationsDialogCustomizer::class.java)

    mode.currentMode = ProductMode.MONOLITH

    assertThat(EditConfigurationsDialogCustomizer.getInstance()).isNull()
  }

  @Test
  @RegistryKey(key = LIGHT_DIALOG_REGISTRY_KEY, value = "false")
  fun `without the registry key, the customizer is not available`() {
    setProductMode(ProductMode.LIGHT_MONOLITH, disposable)

    assertThat(ShEditConfigurationsDialogCustomizer().isAvailable()).isFalse()
  }

  @Test
  @RegistryKey(key = LIGHT_DIALOG_REGISTRY_KEY, value = "false")
  @RegistryKey(key = NEW_EDITOR_REGISTRY_KEY, value = "true")
  fun `the registry key of the new editor does not make the customizer available`() {
    setProductMode(ProductMode.LIGHT_MONOLITH, disposable)

    assertThat(ShEditConfigurationsDialogCustomizer().isAvailable()).isFalse()
  }
}

/** The ids of the Run and the Debug executors that the program runner of Shell Script can start a configuration with. */
private fun executorsOfShellScript(): List<String> {
  val configuration = ShConfigurationType.getInstance().createTemplateConfiguration(ProjectManager.getInstance().defaultProject)
  val runner = ProgramRunner.findRunnerById("shRunRunner")!!
  return listOf(DefaultRunExecutor.EXECUTOR_ID, ToolWindowId.DEBUG).filter { runner.canRun(it, configuration) }
}

private class ButtonAction(name: String) : AbstractAction(name) {
  override fun actionPerformed(e: ActionEvent) {}
}
