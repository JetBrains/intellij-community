package com.intellij.driver.sdk.ui.components.settings

import com.intellij.driver.model.TreePathToRow
import com.intellij.driver.sdk.ui.Finder
import com.intellij.driver.sdk.ui.QueryBuilder
import com.intellij.driver.sdk.ui.components.ComponentData
import com.intellij.driver.sdk.ui.components.UiComponent
import com.intellij.driver.sdk.ui.components.common.IdeaFrameUI
import com.intellij.driver.sdk.ui.components.common.WelcomeScreenUI
import com.intellij.driver.sdk.ui.components.elements.BreadcrumbsUiComponent
import com.intellij.driver.sdk.ui.components.elements.DialogUiComponent
import com.intellij.driver.sdk.ui.components.elements.JTreeUiComponent
import com.intellij.driver.sdk.ui.components.elements.accessibleTree
import com.intellij.driver.sdk.ui.components.elements.button
import com.intellij.driver.sdk.ui.components.elements.textField
import com.intellij.driver.sdk.ui.should
import com.intellij.driver.sdk.ui.ui
import com.intellij.ide.IdeBundle
import javax.swing.JDialog
import javax.swing.JFrame
import javax.swing.JTextField
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

fun IdeaFrameUI.settingsDialog(action: SettingsDialogUiComponent.() -> Unit = {}): SettingsDialogUiComponent = driver.ui.onSettingsDialog(action = action)
fun WelcomeScreenUI.settingsDialog(action: SettingsDialogUiComponent.() -> Unit = {}): SettingsDialogUiComponent = driver.ui.onSettingsDialog(action = action)

private fun Finder.onSettingsDialog(
  locator: QueryBuilder.() -> String = { and(or(byType(JDialog::class.java), byType(JFrame::class.java)), byAccessibleName("Settings")) },
  action: SettingsDialogUiComponent.() -> Unit,
): SettingsDialogUiComponent =
  x(SettingsDialogUiComponent::class.java, locator).apply(action)

open class SettingsDialogUiComponent(data: ComponentData) : DialogUiComponent(data) {
  open val settingsTree: JTreeUiComponent = accessibleTree(SettingsTreeUiComponent::class.java) { byAccessibleName("Settings categories") }
  val searchTextField = textField { and(byType(JTextField::class.java), byAccessibleName("Search")) }
  val applyButton = button("Apply")
  val revertChangesLink: UiComponent = x { byClass("ActionLink") and byText("Revert changes") }
  val breadcrumbs: BreadcrumbsUiComponent =
    x(BreadcrumbsUiComponent::class.java, "Settings breadcrumbs") { byClass("Breadcrumbs") }

  fun openTreeSettingsSection(vararg path: String, fullMatch: Boolean = true) {
    waitForSettingsTreeLoaded()
    settingsTree.clickPath(*path, fullMatch = fullMatch)
  }

  /**
   * Waits until the settings tree shows its categories.
   * The dialog shows an empty tree with the "loading..." text until the configurables load.
   */
  fun waitForSettingsTreeLoaded(timeout: Duration = 5.seconds) {
    settingsTree.should(message = "Settings tree is empty", timeout = timeout) { collectExpandedPaths().isNotEmpty() }
  }

  fun content(action: UiComponent.() -> Unit = {}): UiComponent =
    x { byType("com.intellij.openapi.options.ex.ConfigurableCardPanel") }.apply(action)

  protected class SettingsTreeUiComponent(data: ComponentData) : JTreeUiComponent(data) {
    override fun collectExpandedPaths(): List<TreePathToRow> {
      return super.collectExpandedPaths().map {
        it.apply {
          path = path.map { rowValue -> rowValue.substringBeforeLast(" " + IdeBundle.message("badge.text.new")) } // remove "New" badge
        }
      }
    }
  }
}