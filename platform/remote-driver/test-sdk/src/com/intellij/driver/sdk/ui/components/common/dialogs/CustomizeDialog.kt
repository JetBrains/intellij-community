package com.intellij.driver.sdk.ui.components.common.dialogs

import com.intellij.driver.sdk.ui.Finder
import com.intellij.driver.sdk.ui.components.ComponentData
import com.intellij.driver.sdk.ui.components.elements.DialogUiComponent
import com.intellij.driver.sdk.ui.components.elements.JButtonUiComponent
import com.intellij.driver.sdk.ui.components.elements.button
import com.intellij.driver.sdk.ui.components.elements.dialog
import com.intellij.driver.sdk.ui.components.elements.list
import com.intellij.driver.sdk.ui.components.elements.textField
import com.intellij.driver.sdk.ui.components.elements.tree
import com.intellij.driver.sdk.ui.should
import com.intellij.driver.sdk.ui.xQuery
import java.awt.Point

fun Finder.customizeFloatingToolbarDialog(action: CustomizeDialog.() -> Unit) {
  x(xQuery { byTitle("Customize Floating Code Toolbar") }, CustomizeDialog::class.java).action()
}

fun Finder.customizeMainToolbarDialog(action: CustomizeDialog.() -> Unit) {
  x(xQuery { byTitle("Customize Main Toolbar") }, CustomizeDialog::class.java).action()
}

class CustomizeDialog(data: ComponentData) : DialogUiComponent(data) {
  val addButton: JButtonUiComponent = button("Add…")

  fun addAction(actionName: String, customIcon: String? = null, vararg node: String) {
    tree().clickPath(*node, fullMatch = false)
    addButton.click()
    dialog(xQuery { byTitle("Add Action") }) {
      textField(xQuery { byAccessibleName("Message text filter") }).appendText(actionName)
      tree().should("${actionName} action is highlighted") {
        collectSelectedPaths().single().path.last().contains(actionName.split(" ").first())
      }
      if (customIcon != null) {
        if (customIcon.contains("/")) {
          val iconComboBox = x(xQuery { byJavaClass("com.intellij.ide.ui.customization.BrowseIconsComboBox") })
          val arrowButton = iconComboBox.x(xQuery { byType("javax.swing.plaf.basic.BasicArrowButton") })
          val editor = iconComboBox.x(xQuery { byType("com.intellij.ui.components.fields.ExtendableTextField") })
          // The browse extension is at the right end of the editor, next to the arrow button.
          editor.click(point = Point(editor.component.width - arrowButton.component.width / 2, editor.component.height / 2))
          dialog(title = "Browse Icon") {
            textField().text = customIcon
            tree().should("$customIcon is selected in tree") {
              collectSelectedPaths().single().path.last().contains(customIcon.split("/").last())
            }
            okButton.click()
          }
        }
        else {
          x { byClass("BasicArrowButton") }.click()
          list().clickItem(customIcon)
        }
      }
      button("OK").click()
    }
  }

  fun deleteItem(vararg itemPath: String) {
    tree().clickPath(*itemPath, fullMatch = false)
    x(xQuery { byAccessibleName("Remove") }).click()
  }

  fun getItemRow(itemName: String): Int = tree().collectExpandedPaths().singleOrNull {
    it.path.last().toString() == itemName
  }?.row ?: error("Can't find row: $itemName")

}