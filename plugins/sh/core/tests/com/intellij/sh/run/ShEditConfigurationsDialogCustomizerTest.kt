// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

import com.intellij.execution.impl.EditConfigurationsDialogCustomizer
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.platform.productMode.ProductMode
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.replaceService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.event.ActionEvent
import javax.swing.AbstractAction
import javax.swing.Action

private const val LIGHT_EDITOR_REGISTRY_KEY = "sh.run.configuration.light.editor"

@TestApplication
internal class ShEditConfigurationsDialogCustomizerTest {
  @TestDisposable
  lateinit var disposable: Disposable

  @Test
  @RegistryKey(key = LIGHT_EDITOR_REGISTRY_KEY, value = "true")
  fun `the Run button takes the place of OK and is the default button`() {
    setProductMode(ProductMode.LIGHT_MONOLITH)
    val ok = ButtonAction("OK")
    val cancel = ButtonAction("Cancel")
    val apply = ButtonAction("Apply")
    val run = ButtonAction("Run")

    val actions = ShEditConfigurationsDialogCustomizer().createActions(arrayOf<Action>(ok, cancel, apply), ok, run)

    assertThat(actions).containsExactly(cancel, apply, run)
    assertThat(run.getValue(DialogWrapper.DEFAULT_ACTION)).isEqualTo(true)
  }

  @Test
  @RegistryKey(key = LIGHT_EDITOR_REGISTRY_KEY, value = "true")
  fun `outside the light mode, the customizer is not available`() {
    setProductMode(ProductMode.MONOLITH)

    assertThat(ShEditConfigurationsDialogCustomizer().isAvailable()).isFalse()
  }

  @Test
  @RegistryKey(key = LIGHT_EDITOR_REGISTRY_KEY, value = "true")
  fun `after the upgrade to the full mode, the dialog has no customizer`() {
    val mode = setProductMode(ProductMode.LIGHT_MONOLITH)
    assertThat(EditConfigurationsDialogCustomizer.getInstance()).isInstanceOf(ShEditConfigurationsDialogCustomizer::class.java)

    mode.currentMode = ProductMode.MONOLITH

    assertThat(EditConfigurationsDialogCustomizer.getInstance()).isNull()
  }

  @Test
  @RegistryKey(key = LIGHT_EDITOR_REGISTRY_KEY, value = "false")
  fun `without the registry key, the customizer is not available`() {
    setProductMode(ProductMode.LIGHT_MONOLITH)

    assertThat(ShEditConfigurationsDialogCustomizer().isAvailable()).isFalse()
  }

  /**
   * Makes [IdeProductMode] give [mode] until the end of the test. The mode of the test application depends on the runner.
   * A change of [TestProductMode.currentMode] in the returned service changes the mode.
   */
  private fun setProductMode(mode: ProductMode): TestProductMode {
    val service = TestProductMode(mode)
    ApplicationManager.getApplication().replaceService(IdeProductMode::class.java, service, disposable)
    return service
  }
}

private class TestProductMode(override var currentMode: ProductMode) : IdeProductMode

private class ButtonAction(name: String) : AbstractAction(name) {
  override fun actionPerformed(e: ActionEvent) {}
}
