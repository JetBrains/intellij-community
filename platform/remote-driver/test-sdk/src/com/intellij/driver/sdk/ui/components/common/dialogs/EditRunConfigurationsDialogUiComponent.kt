package com.intellij.driver.sdk.ui.components.common.dialogs

import com.intellij.driver.sdk.ui.components.ComponentData
import com.intellij.driver.sdk.ui.components.UiComponent
import com.intellij.driver.sdk.ui.components.common.IdeaFrameUI
import com.intellij.driver.sdk.ui.components.elements.DialogUiComponent
import com.intellij.driver.sdk.ui.components.elements.JTextFieldUI
import com.intellij.driver.sdk.ui.components.elements.JTreeUiComponent
import com.intellij.driver.sdk.ui.components.elements.PopupUiComponent
import com.intellij.driver.sdk.ui.components.elements.list
import com.intellij.driver.sdk.ui.components.elements.popup
import com.intellij.driver.sdk.ui.components.elements.textField
import com.intellij.driver.sdk.ui.components.elements.tree
import com.intellij.driver.sdk.ui.xQuery
import javax.swing.JDialog
import javax.swing.JWindow
import kotlin.time.Duration.Companion.seconds

fun IdeaFrameUI.editRunConfigurationsDialog(action: EditRunConfigurationsDialogUiComponent.() -> Unit): EditRunConfigurationsDialogUiComponent =
  x(EditRunConfigurationsDialogUiComponent::class.java) { and(byType(JDialog::class.java), byAccessibleName("Run/Debug Configurations")) }
    .apply(action)

class EditRunConfigurationsDialogUiComponent(data: ComponentData) : DialogUiComponent(data) {
  val addNewConfigurationButton: UiComponent = x { byAccessibleName("Add New Configuration") }
  val runButton: UiComponent = x { and(byType("com.intellij.ui.components.BasicOptionButtonUI${"$"}MainButton"), byAccessibleName("Run")) }

  /** The tree of the run configurations, on the left side of the dialog. */
  val configurationsTree: JTreeUiComponent = tree()

  /** The "Name" field of the selected run configuration. */
  val configurationNameField: JTextFieldUI =
    textField("'Name' field of the selected run configuration") { and(byClass("JTextField"), byAccessibleName("Name:")) }

  fun addNewRunConfigurationPopup(block: PopupUiComponent.() -> Unit = {}): PopupUiComponent =
    popup(xQuery { componentWithChild(byType(JWindow::class.java), byAccessibleName("Add New Configuration")) }).apply(block)

  fun addNewRunConfiguration(type: String, name: String) {
    addNewConfigurationButton.click()
    keyboard {
      typeText(type, 0)
      enter()
    }
    textField { and(byClass("JTextField"), byVisibleText("Unnamed")) }.waitFound(10.seconds).text = name
  }

  fun addOptions(vararg option: String) {
    val modifyOptionsButtons = x { byAccessibleName("Modify options") }
    if (!isRemDevMode) modifyOptionsButtons.click()
    for (s in option) {
      if (isRemDevMode) modifyOptionsButtons.click()
      popup().list().clickItem(s, false)
    }
    click()
  }
}