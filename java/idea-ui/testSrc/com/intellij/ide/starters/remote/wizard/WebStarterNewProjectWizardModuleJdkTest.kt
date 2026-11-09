// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.starters.remote.wizard

import com.intellij.ide.projectWizard.NewProjectWizard
import com.intellij.ide.projectWizard.ProjectTypeStep
import com.intellij.ide.projectWizard.ProjectWizardJdkComboBox
import com.intellij.ide.projectWizard.projectWizardFixture
import com.intellij.ide.starters.remote.WebStarterContext
import com.intellij.ide.starters.remote.WebStarterFrameworkVersion
import com.intellij.ide.starters.remote.WebStarterModuleBuilder
import com.intellij.ide.starters.remote.WebStarterServerOptions
import com.intellij.ide.starters.shared.JAVA_STARTER_LANGUAGE
import com.intellij.ide.starters.shared.MAVEN_PROJECT
import com.intellij.ide.starters.shared.StarterLanguage
import com.intellij.ide.starters.shared.StarterProjectType
import com.intellij.ide.util.PropertiesComponent
import com.intellij.ide.util.projectWizard.ModuleBuilderFactory
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.writeIntentReadAction
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.roots.ui.configuration.ModulesProvider
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import javax.swing.Icon

@TestApplication
class WebStarterNewProjectWizardModuleJdkTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val wizards by projectWizardFixture(projectFixture)

  @BeforeEach
  fun setUp() {
    wizards.removeOtherSdks()
  }

  @Test
  fun testSelectedJdkPassesToModuleBuilderOnNext(): Unit = timeoutRunBlocking {
    val sdk11 = IdeaTestUtil.getMockJdk11()
    val sdk21 = IdeaTestUtil.getMockJdk21()
    wizards.addSdk(sdk11)
    wizards.addSdk(sdk21)

    val propertiesComponent = PropertiesComponent.getInstance()
    val jdkSelectionProperty = "jdk.selected.JAVA_MODULE"
    val previousJdkSelection = propertiesComponent.getValue(jdkSelectionProperty)
    Disposer.register(wizards.testDisposable, Disposable {
      if (previousJdkSelection == null) {
        propertiesComponent.unsetValue(jdkSelectionProperty)
      }
      else {
        propertiesComponent.setValue(jdkSelectionProperty, previousJdkSelection)
      }
    })

    val factory = ModuleBuilderFactory().apply { builderClass = TestWebStarterModuleBuilder::class.java.name }
    ExtensionTestUtil.addExtensions(
      ExtensionPointName.create("com.intellij.moduleBuilder"),
      listOf(factory),
      wizards.testDisposable,
    )

    withContext(Dispatchers.EDT) {
      writeIntentReadAction {
        val directory = Files.createTempDirectory(wizards.contentRoot, "project")
        val wizard = NewProjectWizard(null, ModulesProvider.EMPTY_MODULES_PROVIDER, directory.toString())
        wizards.setWizard(wizard)
        // to make default selection applied
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

        val projectTypeStep = assertInstanceOf(ProjectTypeStep::class.java, wizard.currentStepObject)
        assertTrue(projectTypeStep.setSelectedTemplate(TestWebStarterModuleBuilder.NAME, null),
                   projectTypeStep.availableTemplateGroupsToString())
        val initialStep = assertInstanceOf(WebStarterInitialStep::class.java, projectTypeStep.customStep)
        val builder = assertInstanceOf(TestWebStarterModuleBuilder::class.java, wizard.projectBuilder)
        val jdkComboBox = UIUtil.findComponentOfType(initialStep.component, ProjectWizardJdkComboBox::class.java)
        assertNotNull(jdkComboBox, "the first step has no JDK combo box")

        val defaultItem = jdkComboBox!!.selectedItem
        val selectedItem = listOf(sdk11, sdk21)
          .asSequence()
          .mapNotNull { sdk -> jdkComboBox.registered.firstOrNull { it.jdk === sdk } }
          .firstOrNull { it !== defaultItem }
        assertNotNull(selectedItem, "the JDK combo box has no registered JDK other than its default")
        assertNotSame(defaultItem, selectedItem, "the test must select a non-default JDK")

        val selectedSdk = selectedItem!!.jdk
        jdkComboBox.selectedItem = selectedItem
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

        wizard.doNextAction()

        assertNotSame(initialStep, wizard.currentStepObject, "the wizard did not leave the first step")
        assertSame(selectedSdk, builder.moduleJdk)
      }
    }
  }
}

internal class TestWebStarterModuleBuilder : WebStarterModuleBuilder() {
  override fun getBuilderId(): String = "test-web-starter-module-jdk"
  override fun getNodeIcon(): Icon? = null
  override fun getPresentableName(): String = NAME
  override fun getDescription(): String = "Test web starter"

  override fun getDefaultServerUrl(): String = "https://example.test"
  override fun getLanguages(): List<StarterLanguage> = listOf(JAVA_STARTER_LANGUAGE)
  override fun getProjectTypes(): List<StarterProjectType> = listOf(MAVEN_PROJECT)

  override fun loadServerOptions(serverUrl: String): WebStarterServerOptions {
    return WebStarterServerOptions(listOf(WebStarterFrameworkVersion("1", "1", true)), emptyList())
  }

  override fun composeGeneratorUrl(serverUrl: String, starterContext: WebStarterContext) = error("This test does not download a project")

  override fun extractGeneratorResult(tempZipFile: File, contentEntryDir: File) {
    error("This test does not download a project")
  }

  companion object {
    const val NAME: String = "TestWebStarter"
  }
}