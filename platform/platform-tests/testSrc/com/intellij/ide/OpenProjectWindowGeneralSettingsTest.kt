// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Disposer
import com.intellij.platform.ide.core.customization.ProjectLifecycleUiCustomization
import com.intellij.testFramework.assertions.Assertions.assertThat
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.replaceService
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class OpenProjectWindowGeneralSettingsTest {
  @TestDisposable
  lateinit var disposable: Disposable

  @BeforeEach
  fun restoreSettingsAfterTest() {
    val settings = GeneralSettings.getInstance()
    val saved = settings.getState().copy()
    Disposer.register(disposable) { settings.loadState(saved) }
  }

  @Test
  fun `the setting asks while the user chose no value and no product gives a default`() {
    GeneralSettings.getInstance().loadState(GeneralSettingsState())

    assertThat(GeneralSettings.defaultConfirmNewProject()).isEqualTo(GeneralSettings.OPEN_PROJECT_ASK)
    assertThat(GeneralSettings.getInstance().confirmOpenNewProject).isEqualTo(GeneralSettings.OPEN_PROJECT_ASK)
  }

  @Test
  fun `the default of a product applies while the user chose no value`() {
    registerDefault(OpenProjectWindowDefaultBean.Window.NEW_WINDOW)
    GeneralSettings.getInstance().loadState(GeneralSettingsState())

    assertThat(GeneralSettings.defaultConfirmNewProject()).isEqualTo(GeneralSettings.OPEN_PROJECT_NEW_WINDOW)
    assertThat(GeneralSettings.getInstance().confirmOpenNewProject).isEqualTo(GeneralSettings.OPEN_PROJECT_NEW_WINDOW)
  }

  @Test
  fun `the choice of the user wins over the default of a product`() {
    registerDefault(OpenProjectWindowDefaultBean.Window.NEW_WINDOW)

    for (choice in listOf(GeneralSettings.OPEN_PROJECT_ASK, GeneralSettings.OPEN_PROJECT_SAME_WINDOW)) {
      GeneralSettings.getInstance().loadState(GeneralSettingsState(confirmOpenNewProject2 = choice))
      assertThat(GeneralSettings.getInstance().confirmOpenNewProject).isEqualTo(choice)
    }
  }

  @Test
  fun `a product that always opens a new window wins over its default`() {
    registerDefault(OpenProjectWindowDefaultBean.Window.SAME_WINDOW)
    ApplicationManager.getApplication()
      .replaceService(ProjectLifecycleUiCustomization::class.java, object : ProjectLifecycleUiCustomization() {
        override val alwaysOpenProjectInNewWindow: Boolean get() = true
      }, disposable)
    GeneralSettings.getInstance().loadState(GeneralSettingsState())

    assertThat(GeneralSettings.getInstance().confirmOpenNewProject).isEqualTo(GeneralSettings.OPEN_PROJECT_NEW_WINDOW)
  }

  private fun registerDefault(window: OpenProjectWindowDefaultBean.Window) {
    val bean = OpenProjectWindowDefaultBean().apply { this.window = window }
    OpenProjectWindowDefaultBean.EP_NAME.point.registerExtension(bean, disposable)
  }
}
