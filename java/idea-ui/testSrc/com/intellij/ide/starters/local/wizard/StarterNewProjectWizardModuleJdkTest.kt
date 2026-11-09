// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.starters.local.wizard

import com.intellij.ide.fileTemplates.FileTemplateManager
import com.intellij.ide.projectWizard.ProjectTypeStep
import com.intellij.ide.projectWizard.ProjectWizardJdkComboBox
import com.intellij.ide.projectWizard.projectWizardFixture
import com.intellij.ide.starters.local.GeneratorAsset
import com.intellij.ide.starters.local.GeneratorTemplateFile
import com.intellij.ide.starters.local.Starter
import com.intellij.ide.starters.local.StarterModuleBuilder
import com.intellij.ide.starters.local.StarterPack
import com.intellij.ide.starters.shared.JAVA_STARTER_LANGUAGE
import com.intellij.ide.starters.shared.StarterLanguage
import com.intellij.ide.starters.shared.StarterProjectType
import com.intellij.ide.util.PropertiesComponent
import com.intellij.ide.util.projectWizard.ModuleBuilderFactory
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.readAction
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.ContentEntry
import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.ui.UIUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.charset.StandardCharsets
import javax.swing.Icon
import kotlin.time.Duration.Companion.minutes

@TestApplication
class StarterNewProjectWizardModuleJdkTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val wizards by projectWizardFixture(projectFixture)

  @BeforeEach
  fun setUp() {
    wizards.removeOtherSdks()
  }

  @Test
  fun testSelectedJdkControlsGeneratedJavaVersion(): Unit = timeoutRunBlocking(15.minutes) {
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

    val fileTemplateManager = FileTemplateManager.getDefaultInstance()
    val fileTemplate = fileTemplateManager.addTemplate(NpwTestStarterModuleBuilder.TEMPLATE_NAME, "txt")
    fileTemplate.text = $$"${context.sdkFeatureVersion}"
    Disposer.register(wizards.testDisposable, Disposable { fileTemplateManager.removeTemplate(fileTemplate) })

    val factory = ModuleBuilderFactory().apply { builderClass = NpwTestStarterModuleBuilder::class.java.name }
    ExtensionTestUtil.addExtensions(
      ExtensionPointName.create("com.intellij.moduleBuilder"),
      listOf(factory),
      wizards.testDisposable,
    )

    var selectedSdk: Sdk? = null
    val project = wizards.createProject { step ->
      val projectTypeStep = step as? ProjectTypeStep ?: return@createProject
      assertTrue(projectTypeStep.setSelectedTemplate(NpwTestStarterModuleBuilder.NAME, null),
                 projectTypeStep.availableTemplateGroupsToString())
      val initialStep = assertInstanceOf(StarterInitialStep::class.java, projectTypeStep.customStep)
      val jdkComboBox = UIUtil.findComponentOfType(initialStep.component, ProjectWizardJdkComboBox::class.java)
      assertNotNull(jdkComboBox, "the first step has no JDK combo box")

      val defaultItem = jdkComboBox!!.selectedItem
      val selectedItem = listOf(sdk11, sdk21)
        .asSequence()
        .mapNotNull { sdk -> jdkComboBox.registered.firstOrNull { it.jdk === sdk } }
        .firstOrNull { it !== defaultItem }
      assertNotNull(selectedItem, "the JDK combo box has no registered JDK other than its default")
      assertNotSame(defaultItem, selectedItem, "the test must select a non-default JDK")

      selectedSdk = selectedItem!!.jdk
      jdkComboBox.selectedItem = selectedItem
    }

    val createdSdk = selectedSdk ?: error("The wizard did not select a JDK")
    readAction {
      val module = ModuleManager.getInstance(project).modules.single()
      val rootManager = ModuleRootManager.getInstance(module)
      assertEquals(createdSdk.name, rootManager.sdk?.name)

      val versionFile = rootManager.contentRoots.single().findChild("java-version.txt")
      assertNotNull(versionFile, "the starter did not generate java-version.txt")
      val expectedVersion = if (createdSdk === sdk11) "11" else "21"
      assertEquals(expectedVersion, String(versionFile!!.contentsToByteArray(), StandardCharsets.UTF_8))
    }
  }
}

internal class NpwTestStarterModuleBuilder : StarterModuleBuilder() {
  override fun getBuilderId(): String = "test-npw-starter-module-jdk"
  override fun getNodeIcon(): Icon? = null
  override fun getPresentableName(): String = NAME
  override fun getDescription(): String = "Test starter"

  override fun getProjectTypes(): List<StarterProjectType> = listOf(StarterProjectType("test", "Test"))
  override fun getLanguages(): List<StarterLanguage> = listOf(JAVA_STARTER_LANGUAGE)
  override fun getStarterPack(): StarterPack {
    return StarterPack("test", listOf(Starter("test", "Test", dependencyConfig.toURI().toURL(), emptyList())))
  }
  override fun getAssets(starter: Starter): List<GeneratorAsset> {
    return listOf(GeneratorTemplateFile("java-version.txt", FileTemplateManager.getDefaultInstance().getTemplate("$TEMPLATE_NAME.txt")))
  }

  override fun doAddContentEntry(modifiableRootModel: ModifiableRootModel): ContentEntry? {
    val contentEntryDirectory = File(getContentEntryPath() ?: return null).apply { mkdirs() }
    val sourceDirectory = File(contentEntryDirectory, "src").apply { mkdirs() }
    val localFileSystem = LocalFileSystem.getInstance()
    val contentRoot = localFileSystem.refreshAndFindFileByIoFile(contentEntryDirectory) ?: return null
    val sourceRoot = localFileSystem.refreshAndFindFileByIoFile(sourceDirectory) ?: return null
    return modifiableRootModel.addContentEntry(contentRoot).apply { addSourceFolder(sourceRoot, false) }
  }

  companion object {
    const val NAME: String = "NpwTestStarter"
    const val TEMPLATE_NAME: String = "IDEA-384636 Java Version"

    private val dependencyConfig: File by lazy {
      FileUtil.createTempFile("starter-config", ".pom", true).apply {
        writeText("<project><modelVersion>4.0.0</modelVersion><version>1.0</version></project>")
      }
    }
  }
}
