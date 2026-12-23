package com.intellij.driver.sdk.ui.components.settings

import com.intellij.driver.client.Driver
import com.intellij.driver.sdk.step
import com.intellij.driver.sdk.ui.Finder
import com.intellij.driver.sdk.ui.components.UiComponent.Companion.waitFound
import com.intellij.driver.sdk.ui.components.common.dialogs.newProjectDialog
import com.intellij.driver.sdk.ui.components.common.dialogs.restartToUpdateConfirmationDialogUi
import com.intellij.driver.sdk.ui.components.common.welcomeScreen
import com.intellij.driver.sdk.ui.notPresent
import com.intellij.driver.sdk.ui.shouldBe
import com.intellij.driver.sdk.ui.ui
import javax.swing.JDialog
import javax.swing.JFrame
import kotlin.time.Duration.Companion.seconds

val Driver.pluginSteps get() = PluginSteps(this)

/**
 * Finds the Plugins dialog that opens from the Welcome Screen, when no project is open.
 * Use it instead of [onPluginsPage] in this case.
 * [onPluginsPage] finds the dialog and also the panel inside the dialog, so the search stops with a timeout.
 */
private fun Finder.pluginsDialogPage(action: PluginsSettingsPageUiComponent.() -> Unit): PluginsSettingsPageUiComponent =
  driver.ui.x(PluginsSettingsPageUiComponent::class.java) {
    componentWithChild(
      and(
        or(byType(JDialog::class.java), byType(JFrame::class.java)),
        or(byAccessibleName("Settings"), byAccessibleName("Plugins")),
      ),
      byAccessibleName("Search plugins"),
    )
  }.apply(action)

class PluginSteps(private val driver: Driver) {

  fun disablePlugin(pluginToDisableName: String) {
    driver.run {
      welcomeScreen {
        step("Disable ${pluginToDisableName} plugin") {
          openPluginsSettings()
          pluginsDialogPage {
            openInstalledTab()
            waitLoaded()
            searchForPluginWithTyping(pluginToDisableName)
            waitForPluginInList(pluginToDisableName).enabledControl.run {
              waitSelected(true)
              uncheck()
            }
            okButton.click()
          }
        }
      }
    }
    postponeRestartIfNeeded()
  }

  fun enablePlugin(pluginToEnableName: String) {
    driver.run {
      welcomeScreen {
        step("Enable ${pluginToEnableName} plugin") {
          openPluginsSettings()
          pluginsDialogPage {
            openInstalledTab()
            waitLoaded()
            searchForPluginWithTyping(pluginToEnableName)
            waitForPluginInList(pluginToEnableName).enabledControl.run {
              waitSelected(false)
              check()
            }
            okButton.click()
          }
        }
      }
    }
    postponeRestartIfNeeded()
  }

  fun checkPluginsState(plugins: List<String>, expectedStateIsEnabled: Boolean = false) {
    driver.run {
      welcomeScreen {
        step("Verify plugins ${plugins.joinToString(", ")} state after disabling/enabling the dependent plugin") {
          openPluginsSettings()
          pluginsDialogPage {
            openInstalledTab()
            waitLoaded()
            plugins.forEach { plugin ->
              searchForPluginWithTyping(plugin)
              waitForPluginInList(plugin).enabledControl.waitSelected(expectedStateIsEnabled, timeout = 10.seconds)
            }
            okButton.click()
          }
        }
      }
    }
    postponeRestartIfNeeded()
  }

  fun checkPluginProjectTemplate(pluginTemplateProjectName: String, isPresent: Boolean = true) {
    driver.run {
      step("Verify ${pluginTemplateProjectName} project template is ${if (isPresent) "present" else "not present"} on the welcome screen") {
        welcomeScreen {
          waitFound(30.seconds)
          createNewProjectButton.click()
        }

        newProjectDialog {
          x("//div[@class='JBList']").waitFound()

          if (isPresent) x("//div[@class='JBList']").waitOneText(pluginTemplateProjectName).click()
          else x("//div[@class='JBList']//div[@text='${pluginTemplateProjectName}']").shouldBe(notPresent)

          cancelButton.click()
        }
      }
    }
  }

  fun checkPluginRequiresInstallationOrLoading(pluginToCheckName: String, pluginThatRequiredName: String = "") {
    driver.run {
      welcomeScreen {
        step("Verify ${pluginToCheckName} plugin requires other plugin to be installed") {
          openPluginsSettings()
          pluginsDialogPage {
            openInstalledTab()
            waitLoaded()
            searchForPluginWithTyping(pluginToCheckName)
            waitForPluginInList(pluginToCheckName).click()
            getPluginFromList(pluginToCheckName).shouldBe {
              errorNotice.hasSubtext("Requires") || errorNotice.hasSubtext("Not loaded")
            }
            getPluginFromList(pluginToCheckName).run {
              if (pluginThatRequiredName.isNotEmpty()) errorNotice.waitContainsText(text = pluginThatRequiredName,
                                                                                       message = "Looking for plugin name substring in error message",
                                                                                       ignoreCase = true)
            }
            okButton.click()
          }
        }
      }
    }
  }

  /**
   * Postpones the IDE restart if the "Restart to apply changes in plugins?" dialog appears after applying a plugin change.
   * Toggling non-dynamic plugins requires a restart; the driver framework does not support a real restart, so we press
   * "Not Now" and continue. The dialog is flaky and may not appear, hence the [runCatching] guard.
   */
  private fun postponeRestartIfNeeded() {
    driver.run {
      welcomeScreen {
        step("Postpone IDE restart if the 'apply changes in plugins' dialog appears") {
          runCatching {
            restartToUpdateConfirmationDialogUi {
              waitFound(10.seconds)
              cancelButton.click() // "Not Now"
            }
          }
        }
      }
    }
  }

}