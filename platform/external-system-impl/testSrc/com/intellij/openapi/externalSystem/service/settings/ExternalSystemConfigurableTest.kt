package com.intellij.openapi.externalSystem.service.settings

import com.intellij.openapi.Disposable
import com.intellij.openapi.externalSystem.ExternalSystemManager
import com.intellij.openapi.project.Project
import com.intellij.platform.externalSystem.testFramework.TestExternalSystemManager
import com.intellij.platform.externalSystem.testFramework.applyProjectModel
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class ExternalSystemConfigurableTest {
  companion object {
    private val projectFixture = projectFixture(
      openProjectTask = createTestOpenProjectOptions(runPostStartUpActivities = false),
      openAfterCreation = true,
    )
  }

  private val project: Project get() = projectFixture.get()

  @TestDisposable
  lateinit var testRootDisposable: Disposable

  @BeforeEach
  fun setUp() {
    ExtensionTestUtil.addExtensions(ExternalSystemManager.EP_NAME, listOf(TestExternalSystemManager(project)), testRootDisposable)
  }

  @Test
  fun `test es settings controls reset`() {
    applyProjectModel(project, com.intellij.platform.externalSystem.testFramework.project(projectPath = project.basePath!!) {})
    val configurable = TestExternalSystemConfigurable(project)
    configurable.createComponent()
    configurable.reset()
    val control = configurable.projectSettingsControls.first() as TestExternalProjectSettingsControl
    assertNotNull(control.project)
  }
}
