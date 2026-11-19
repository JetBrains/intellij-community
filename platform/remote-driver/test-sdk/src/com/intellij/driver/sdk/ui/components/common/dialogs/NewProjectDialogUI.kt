package com.intellij.driver.sdk.ui.components.common.dialogs

import com.intellij.driver.client.Driver
import com.intellij.driver.sdk.step
import com.intellij.driver.sdk.ui.Finder
import com.intellij.driver.sdk.ui.components.ComponentData
import com.intellij.driver.sdk.ui.components.UiComponent
import com.intellij.driver.sdk.ui.components.elements.checkBox
import com.intellij.driver.sdk.ui.components.elements.comboBox
import com.intellij.driver.sdk.ui.components.elements.textField
import com.intellij.driver.sdk.ui.should
import com.intellij.driver.sdk.ui.ui
import javax.swing.JTextField
import kotlin.time.Duration.Companion.seconds

fun Finder.newProjectDialog(action: NewProjectDialogUI.() -> Unit) {
  x("//div[@title='New Project' or @title='New Module']", NewProjectDialogUI::class.java).action()
}

fun Driver.newProjectDialog(action: NewProjectDialogUI.() -> Unit) {
  this.ui.newProjectDialog(action)
}

open class NewProjectDialogUI(data: ComponentData) : UiComponent(data) {

  fun setProjectName(text: String) {
    nameTextField.text = text
  }

  fun specifyProjectGroup(text: String) {
    groupField.text = text
  }

  fun specifyArtifact(text: String) {
    artifactField.text = text
  }

  fun chooseProjectType(projectType: String) {
    projectTypeList.waitOneText(projectType).click()
  }

  fun selectJdk(jdkVersion: String) {
    step("Pick JDK version") {
      this.comboBox { byClass("ProjectWizardJdkComboBox") }
        .apply {
          val items = listValues()
          val expectedItem = findJdkItem(items, jdkVersion)
                             ?: error("No JDK item matches '$jdkVersion' by SDK name or by version; items: $items")
          selectItemContains(expectedItem)
          should("JDK '$expectedItem' is selected", timeout = 5.seconds) { findJdkItem(listOf(getSelectedItem()), jdkVersion) != null }
        }
    }
  }

  fun specifyProjectLanguage(language: String) {
    x("//div[@text='Language:']/following-sibling::div[@class='SegmentedButtonComponent'][1]")
      .waitOneText(language)
      .click()
  }

  open fun chooseBuildSystem(buildSystem: String) {
    x("//div[@text='Build system:']/following-sibling::div[@class='SegmentedButtonComponent']")
      .waitOneText(buildSystem)
      .click()
  }

  open fun chooseGradleDsl(gradleDsl: String) {
    x("//div[@text='Gradle DSL:']/following-sibling::div[@class='SegmentedButtonComponent']")
      .waitOneText(gradleDsl)
      .click()
  }

  val nameTextField = textField { and(byAccessibleName("Name:"), byType(JTextField::class.java)) }
  val locationTextField = textField { and(byAccessibleName("Location:"), byType(JTextField::class.java)) }
  val groupField = textField { and(byAccessibleName("Group:"), byType(JTextField::class.java)) }
  val artifactField = textField { and(byAccessibleName("Artifact:"), byType(JTextField::class.java)) }
  val nextButton = x("//div[@text='Next']")
  open val createButton = x("//div[@text='Create']")
  val cancelButton = x("//div[@text='Cancel']")
  private val projectTypeList = x("//div[@class='JBList']")
  val sampleCodeLabel = checkBox { byText("Add sample code") }
  val multiModuleLabel = checkBox { byText("Generate multi-module build") }
  val compactStructureLabel = checkBox { byText("Use compact project structure") }
}

/**
 * An item of the JDK combo box is `<sdk name> <version string>`, e.g. `17 Amazon Corretto 17.0.21`.
 * Picks the item whose SDK name is [jdk] as a whole word first, else the item with [jdk] as a whole (feature) version,
 * so that `21` never matches `17.0.21` and `8` never matches `21.0.8`.
 */
internal fun findJdkItem(items: List<String>, jdk: String): String? {
  val name = Regex("(?<!\\S)" + Regex.escape(jdk) + "(?!\\S)")
  val version = Regex("(?<![\\w.])" + Regex.escape(jdk) + "(?:\\.\\d[\\w.]*)?(?![\\w.])")
  return items.firstOrNull { name.containsMatchIn(it) } ?: items.firstOrNull { version.containsMatchIn(it) }
}
