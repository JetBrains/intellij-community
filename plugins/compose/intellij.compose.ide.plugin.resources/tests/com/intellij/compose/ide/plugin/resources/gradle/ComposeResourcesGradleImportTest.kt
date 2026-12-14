// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compose.ide.plugin.resources.gradle

import com.intellij.compose.ide.plugin.gradleTooling.rt.ComposeResourcesModel
import com.intellij.compose.ide.plugin.resources.COMPOSE_RESOURCES_TEST_DATA_RELATIVE_PATH
import com.intellij.compose.ide.plugin.resources.ComposeResourcesModule
import com.intellij.compose.ide.plugin.resources.composeResourcesTestDataRoot
import com.intellij.compose.ide.plugin.shared.ANDROID_MAIN
import com.intellij.compose.ide.plugin.shared.COMMON_MAIN
import com.intellij.compose.ide.plugin.shared.IOS_MAIN
import com.intellij.compose.ide.plugin.shared.TARGET_GRADLE_VERSION
import com.intellij.gradle.testFramework.annotations.TargetVersions
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.util.Computable
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.readText
import com.intellij.openapi.vfs.writeText
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.kotlinGradleImportingFixture
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.test.TestMetadata
import org.jetbrains.plugins.gradle.util.GradleConstants.SYSTEM_ID
import org.jetbrains.plugins.gradle.util.GradleUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.util.function.Function
import kotlin.test.assertNotNull as kAssertNotNull

private val SOURCE_SETS = setOf(COMMON_MAIN, ANDROID_MAIN, IOS_MAIN)

@TestRoot("../../../community/$COMPOSE_RESOURCES_TEST_DATA_RELATIVE_PATH")
@TestMetadata("")
@TestApplication
@ParameterizedClass(name = "{index}: source set {1} with Gradle-{0}", quoteTextArguments = false)
@MethodSource("data")
class ComposeResourcesGradleImportTest(gradleVersion: String, private val sourceSetName: String) {
  companion object {
    @JvmStatic
    fun data(): List<Arguments> = SOURCE_SETS.map { Arguments.of(TARGET_GRADLE_VERSION, it) }
  }

  private val kotlinGradle by kotlinGradleImportingFixture(gradleVersion) { options ->
    @Suppress("IO_FILE_USAGE")
    options.testDataDirectory = Function { kotlinGradle ->
      val methodName = kotlinGradle.importing.methodName
      val testDataFileName = requireNotNull(KotlinTestUtils.getTestDataFileName(javaClass, methodName)) {
        "Missing @TestMetadata for $methodName"
      }
      composeResourcesTestDataRoot().resolve(testDataFileName).toFile()
    }
  }

  @TargetVersions(TARGET_GRADLE_VERSION)
  @Test
  @TestMetadata("ComposeResources")
  fun `test default composeResources`() = doTestWithComposeResourcesModel { composeResourcesModel ->
    assertEquals("Res", composeResourcesModel.nameOfResClass)
    assertEquals(false, composeResourcesModel.isPublicResClass)
    assertEquals("", composeResourcesModel.packageOfResClass)

    assertFalse(composeResourcesModel.customComposeResourcesDirs.entries.isEmpty())
    val composeResources = composeResourcesModel.customComposeResourcesDirs[sourceSetName]
    kAssertNotNull(composeResources)
    val (directoryPath, isCustom) = composeResources
    assertTrue(directoryPath.endsWith("src/$sourceSetName/composeResources"))
    assertEquals(false, isCustom)
  }


  @TargetVersions(TARGET_GRADLE_VERSION)
  @Test
  @TestMetadata("ComposeResources")
  fun `test custom composeResources`() = doTestWithComposeResourcesModel(
    """
        nameOfResClass = "CustomRes"
        publicResClass = true
        packageOfResClass = "custom.package.name"
        customDirectory(
          sourceSetName = "${sourceSetName}",
          directoryProvider = provider { layout.projectDirectory.dir("customDir") }
        )

       """.trimIndent()
  ) { composeResourcesModel ->
    assertEquals("CustomRes", composeResourcesModel.nameOfResClass)
    assertEquals(true, composeResourcesModel.isPublicResClass)
    assertEquals("custom.package.name", composeResourcesModel.packageOfResClass)
    assertFalse(composeResourcesModel.customComposeResourcesDirs.entries.isEmpty())

    val composeResources = composeResourcesModel.customComposeResourcesDirs[sourceSetName]
    kAssertNotNull(composeResources)
    assertTrue(composeResources.first.endsWith("composeApp/customDir"))
    assertTrue(composeResources.second)

    val provider = GradleComposeResourcesDataProvider()
    val data = provider.getAllComposeData(kotlinGradle.project).single { it.isCustomDirectory }
    val modules = ModuleManager.getInstance(kotlinGradle.project)
    val owner = modules.findModuleByName("ComposeResources.composeApp.$sourceSetName")
                ?: if (sourceSetName == ANDROID_MAIN) modules.findModuleByName("ComposeResources.composeApp.main") else null
    kAssertNotNull(owner)
    assertEquals(ComposeResourcesModule(owner.name, isTest = false), data.sourceModule)
    assertEquals(data.directoryPath, provider.getComposeDataForModule(owner)?.directoryPath)

    SOURCE_SETS.minus(sourceSetName).forEach { sourceSetName ->
      val composeResourcesModel = composeResourcesModel.customComposeResourcesDirs[sourceSetName]
      kAssertNotNull(composeResourcesModel)
      assertTrue(composeResourcesModel.first.endsWith("src/${sourceSetName}/composeResources"))
      assertFalse(composeResourcesModel.second)
    }
  }

  private fun doTestWithComposeResourcesModel(config: String = "", block: (ComposeResourcesModel) -> Unit) {
    importProjectFromTestData(config)

    val module = ModuleManager.getInstance(kotlinGradle.project).findModuleByName("ComposeResources.composeApp.commonMain")
    kAssertNotNull(module)

    val moduleData = GradleUtil.findGradleModuleData(module)
    kAssertNotNull(moduleData)

    val externalProjectData = ProjectDataManager.getInstance()
      .getExternalProjectsData(kotlinGradle.project, SYSTEM_ID)

    val composeResourcesModels = externalProjectData
      .mapNotNull { it.externalProjectStructure }
      .flatMap { ExternalSystemApiUtil.findAllRecursively(it, COMPOSE_RESOURCES_KEY) }
      .mapNotNull { it.data }

    assertEquals(1, composeResourcesModels.size, composeResourcesModels.toString())
    val composeResourcesModel = composeResourcesModels.singleOrNull()
    kAssertNotNull(composeResourcesModel)

    block(composeResourcesModel)
  }

  private fun importProjectFromTestData(config: String): List<VirtualFile> {
    val files = kotlinGradle.importProjectFromTestData()
    val composeAppBuildFile = files.first { it.path.endsWith("composeApp/build.gradle.kts") }
    val content = buildString {
      append(composeAppBuildFile.readText())
      append("compose.resources { $config }")
    }
    WriteCommandAction.runWriteCommandAction(kotlinGradle.project, Computable { composeAppBuildFile.writeText(content) })
    kotlinGradle.importing.importProject()
    return files
  }
}
