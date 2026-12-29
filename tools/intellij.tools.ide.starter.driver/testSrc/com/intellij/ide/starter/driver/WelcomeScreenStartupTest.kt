package com.intellij.ide.starter.driver

import com.intellij.driver.sdk.ManualWaitForIndicators
import com.intellij.driver.sdk.WaitForException
import com.intellij.driver.sdk.singleProject
import com.intellij.driver.sdk.step
import com.intellij.driver.sdk.ui.components.UiComponent.Companion.waitFound
import com.intellij.driver.sdk.ui.components.common.NonModalWelcomeScreenUI
import com.intellij.driver.sdk.ui.components.common.WelcomeUtils
import com.intellij.driver.sdk.ui.components.common.dialogs.newProjectDialog
import com.intellij.driver.sdk.ui.components.common.ideFrame
import com.intellij.driver.sdk.ui.components.common.nonModalWelcomeScreen
import com.intellij.driver.sdk.ui.components.common.welcomeScreen
import com.intellij.driver.sdk.waitForIndicators
import com.intellij.driver.sdk.welcomeProject
import com.intellij.ide.starter.driver.engine.runIdeWithDriver
import com.intellij.ide.starter.junit5.newContext
import com.intellij.ide.starter.models.IdeInfo
import com.intellij.ide.starter.runner.Starter
import com.intellij.tools.ide.starter.product.idea.ultimate.IdeaUltimate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class WelcomeScreenStartupTest {
  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun selectsWelcomeScreenAtStartup(nonModal: Boolean) {
    Starter.newContext(IdeInfo.IdeaUltimate, "WelcomeScreenStartup-$nonModal") {
      systemProperties = mapOf("idea.welcome.screen.non.modal.enabled" to nonModal.toString())
    }.runIdeWithDriver().useDriverAndCloseIde {
      step("Find the welcome screen at startup") {
        welcomeScreen {
          assertEquals(nonModal, this is NonModalWelcomeScreenUI)
          openProjectButton.waitFound()
        }
      }
    }
  }

  @Test
  @OptIn(ManualWaitForIndicators::class)
  fun waitForIndicatorsIgnoresWelcomeScreenProject() {
    Starter.newContext(IdeInfo.IdeaUltimate, "WelcomeScreenProjectCreation") {
      systemProperties = mapOf("idea.welcome.screen.non.modal.enabled" to "true")
    }.runIdeWithDriver().useDriverAndCloseIde {
      step("The waits without a project ignore the Welcome screen project") {
        waitForIndicators(::welcomeProject, 5.minutes)
        assertThrows<WaitForException> { waitForIndicators(5.seconds) }
        ideFrame { assertThrows<WaitForException> { waitForIndicators(5.seconds) } }
      }
      nonModalWelcomeScreen { createNewProject() }
      newProjectDialog {
        waitFound()
        chooseProjectType("Empty Project")
        createButton.click()
      }
      waitForIndicators(5.minutes)
      assertFalse(utility(WelcomeUtils::class).isWelcomeProject(singleProject()), "The new project must be open")
    }
  }
}
