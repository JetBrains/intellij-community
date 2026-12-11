// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.plugins.gradle.settings

import com.intellij.openapi.Disposable
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class GradleSubscriptionTest {

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val myProject get() = projectFixture.get()

  private val projectPath get() = myProject.basePath!!

  private val projectSettings = GradleProjectSettings()

  private val externalSystemId = GradleConstants.SYSTEM_ID

  @AfterEach
  fun tearDown() {
    val settings = ExternalSystemApiUtil.getSettings(myProject, externalSystemId)
    if (settings.getLinkedProjectSettings(projectPath) != null) {
      unlinkProject()
    }
  }

  @Test
  fun `test external system subscription`() {
    var linkingCounter = 0
    onProjectLinked {
      linkingCounter += 1
    }
    linkProject()
    unlinkProject()
    linkProject()
    assertEquals(2, linkingCounter)
  }

  @Test
  fun `test external system unsubscription`() {
    var linkingCounter = 0
    val subscription = Disposer.newDisposable()
    onProjectLinked(subscription) {
      linkingCounter += 1
      Disposer.dispose(subscription)
    }
    linkProject()
    unlinkProject()
    linkProject()
    assertEquals(1, linkingCounter)
  }

  private fun linkProject() {
    val settings = ExternalSystemApiUtil.getSettings(myProject, externalSystemId)
    projectSettings.externalProjectPath = projectPath
    settings.linkProject(projectSettings)
  }

  private fun unlinkProject() {
    val settings = ExternalSystemApiUtil.getSettings(myProject, externalSystemId)
    settings.unlinkExternalProject(projectSettings.externalProjectPath)
  }

  private fun onProjectLinked(subscription: Disposable, listener: () -> Unit) {
    val settingsListener = object : GradleSettingsListener {
      override fun onProjectsLinked(settings: MutableCollection<GradleProjectSettings>) = listener()
    }
    ExternalSystemApiUtil.subscribe(myProject, externalSystemId, settingsListener, subscription)
  }

  private fun onProjectLinked(listener: () -> Unit) {
    val settingsListener = object : GradleSettingsListener {
      override fun onProjectsLinked(settings: MutableCollection<GradleProjectSettings>) = listener()
    }
    ExternalSystemApiUtil.subscribe(myProject, externalSystemId, settingsListener)
  }
}