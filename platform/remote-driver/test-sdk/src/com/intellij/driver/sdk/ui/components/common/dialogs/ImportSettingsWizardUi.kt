package com.intellij.driver.sdk.ui.components.common.dialogs

import com.intellij.driver.client.Driver
import com.intellij.driver.sdk.application.fullProductName
import com.intellij.driver.sdk.ui.components.ComponentData
import com.intellij.driver.sdk.ui.components.UiComponent
import com.intellij.driver.sdk.ui.components.elements.DialogUiComponent
import com.intellij.driver.sdk.ui.components.elements.JCheckBoxUi
import com.intellij.driver.sdk.ui.components.elements.accessibleList
import com.intellij.driver.sdk.ui.components.elements.checkBox
import com.intellij.driver.sdk.ui.components.elements.popup
import com.intellij.driver.sdk.ui.ui
import com.intellij.driver.sdk.waitFor
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JDialog

/**
 * Finds the startup wizard that imports the settings of another IDE. The IDE shows the wizard at a start with a clean config,
 * for example after "Restore Default Settings", when the system property `intellij.startup.wizard` is `true`.
 */
fun Driver.importSettingsWizard(action: ImportSettingsWizardUi.() -> Unit = {}): ImportSettingsWizardUi =
  ui.x(ImportSettingsWizardUi::class.java, "Import settings wizard") { and(byType(JDialog::class.java), byTitle(fullProductName)) }
    .apply(action)

class ImportSettingsWizardUi(data: ComponentData) : DialogUiComponent(data) {
  /** The button of the settings page that imports the selected settings. */
  val importSettingsButton: UiComponent
    get() = x("'Import Settings' button") { and(byType(JButton::class.java), byAccessibleName("Import Settings")) }

  /**
   * Opens the settings page of a product that the wizard found, for example "IntelliJ IDEA 2026.1". When the wizard finds
   * more than one JetBrains IDE, it shows them in the popup of the "JetBrains IDEs" button.
   */
  fun openProductSettings(productName: String) {
    val productButton = x("'$productName' button") { and(byType(JButton::class.java), byVisibleText(productName)) }
    val jetBrainsIdesButton = x("'JetBrains IDEs' button") { and(byType(JButton::class.java), byVisibleText("JetBrains IDEs")) }
    waitFor("The wizard shows '$productName' or 'JetBrains IDEs'") { productButton.present() || jetBrainsIdesButton.present() }
    if (productButton.present()) {
      productButton.click()
    }
    else {
      jetBrainsIdesButton.click()
      driver.ui.popup().accessibleList().clickItem(productName, fullMatch = false)
    }
  }

  /** The check box of a settings category on the settings page, for example "Keymaps". */
  fun categoryCheckBox(categoryName: String): JCheckBoxUi =
    checkBox("'$categoryName' check box") { and(byType(JCheckBox::class.java), contains(byAccessibleName(categoryName))) }
}
