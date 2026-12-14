// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compose.ide.plugin.resources.gradle

import com.intellij.compose.ide.plugin.gradleTooling.rt.ComposeResourcesModel
import com.intellij.compose.ide.plugin.resources.ComposeResourcesModule
import com.intellij.compose.ide.plugin.shared.ANDROID_MAIN
import com.intellij.compose.ide.plugin.shared.TARGET_GRADLE_VERSION
import com.intellij.gradle.testFramework.annotations.TargetVersions
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.readText
import com.intellij.openapi.vfs.writeText
import org.jetbrains.kotlin.test.TestMetadata
import org.jetbrains.plugins.gradle.util.GradleConstants.SYSTEM_ID
import org.jetbrains.plugins.gradle.util.GradleUtil
import org.junit.Test
import kotlin.test.assertEquals as kAssertEquals
import kotlin.test.assertNotNull as kAssertNotNull

class ComposeResourcesGradleImportTest : ComposeResourcesGradleImportingTestCase() {

  @TargetVersions(TARGET_GRADLE_VERSION)
  @Test
  @TestMetadata("ComposeResources")
  fun `test default composeResources`() = doTestWithComposeResourcesModel { composeResourcesModel ->
    kAssertEquals("Res", composeResourcesModel.nameOfResClass)
    kAssertEquals(false, composeResourcesModel.isPublicResClass)
    kAssertEquals("", composeResourcesModel.packageOfResClass)

    assertNotEmpty(composeResourcesModel.customComposeResourcesDirs.entries)
    val composeResources = composeResourcesModel.customComposeResourcesDirs[sourceSetName]
    kAssertNotNull(composeResources)
    val (directoryPath, isCustom) = composeResources
    assertTrue(directoryPath.endsWith("src/$sourceSetName/composeResources"))
    kAssertEquals(false, isCustom)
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
    kAssertEquals("CustomRes", composeResourcesModel.nameOfResClass)
    kAssertEquals(true, composeResourcesModel.isPublicResClass)
    kAssertEquals("custom.package.name", composeResourcesModel.packageOfResClass)
    assertNotEmpty(composeResourcesModel.customComposeResourcesDirs.entries)

    val composeResources = composeResourcesModel.customComposeResourcesDirs[sourceSetName]
    kAssertNotNull(composeResources)
    assertTrue(composeResources.first.endsWith("composeApp/customDir"))
    assertTrue(composeResources.second)

    val provider = GradleComposeResourcesDataProvider()
    val data = provider.getAllComposeData(myProject).single { it.isCustomDirectory }
    val modules = ModuleManager.getInstance(myProject)
    val owner = modules.findModuleByName("ComposeResources.composeApp.$sourceSetName")
                ?: if (sourceSetName == ANDROID_MAIN) modules.findModuleByName("ComposeResources.composeApp.main") else null
    kAssertNotNull(owner)
    kAssertEquals(ComposeResourcesModule(owner.name, isTest = false), data.sourceModule)
    kAssertEquals(data.directoryPath, provider.getComposeDataForModule(owner)?.directoryPath)

    SOURCE_SETS.minus(sourceSetName).forEach { sourceSetName ->
      val composeResourcesModel = composeResourcesModel.customComposeResourcesDirs[sourceSetName]
      kAssertNotNull(composeResourcesModel)
      assertTrue(composeResourcesModel.first.endsWith("src/${sourceSetName}/composeResources"))
      assertFalse(composeResourcesModel.second)
    }
  }

  private fun doTestWithComposeResourcesModel(config: String = "", block: (ComposeResourcesModel) -> Unit) {
    importProjectFromTestData(config)

    val module = ModuleManager.getInstance(myProject).findModuleByName("ComposeResources.composeApp.commonMain")
    kAssertNotNull(module)

    val moduleData = GradleUtil.findGradleModuleData(module)
    kAssertNotNull(moduleData)

    val externalProjectData = ProjectDataManager.getInstance()
      .getExternalProjectsData(myProject, SYSTEM_ID)

    val composeResourcesModels = externalProjectData
      .mapNotNull { it.externalProjectStructure }
      .flatMap { ExternalSystemApiUtil.findAllRecursively(it, COMPOSE_RESOURCES_KEY) }
      .mapNotNull { it.data }

    assertSize(1, composeResourcesModels)
    val composeResourcesModel = composeResourcesModels.singleOrNull()
    kAssertNotNull(composeResourcesModel)

    block(composeResourcesModel)
  }

  private fun importProjectFromTestData(config: String): List<VirtualFile> {
    val files = importProjectFromTestData()
    val composeAppBuildFile = files.first { it.path.endsWith("composeApp/build.gradle.kts") }
    val content = buildString {
      append(composeAppBuildFile.readText())
      append("compose.resources { $config }")
    }
    runWriteAction { composeAppBuildFile.writeText(content) }
    importProject()
    return files
  }
}
