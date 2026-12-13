// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compose.ide.plugin.resources

import com.intellij.compose.ide.plugin.resources.gradle.GradleComposeResources
import com.intellij.compose.ide.plugin.resources.gradle.GradleComposeResourcesData
import com.intellij.compose.ide.plugin.resources.gradle.GradleComposeResourcesDir
import com.intellij.compose.ide.plugin.resources.psi.generateAccessorsFrom
import com.intellij.compose.ide.plugin.resources.resolveExtensions.COMPOSE_RESOURCES_RESOLVE_EXTENSION_REGISTRY_KEY
import com.intellij.compose.ide.plugin.resources.resolveExtensions.ComposeResourcesResolveExtension
import com.intellij.compose.ide.plugin.resources.resolveExtensions.ComposeResourcesResolveExtensionFileCacheService
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.service
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiFile
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.junit.jupiter.api.Test
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.io.path.deleteExisting
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@TestApplication
@RegistryKey(key = COMPOSE_RESOURCES_RESOLVE_EXTENSION_REGISTRY_KEY, value = "true")
internal class ComposeResourcesResolveExtensionTest {
  private val projectFixture = projectFixture()
  private val project by projectFixture
  private val moduleFixture = projectFixture.moduleFixture("app.commonMain")
  private val module by moduleFixture
  private val directory by tempPathFixture(subdirName = "customDir")
  private val accessors by sourceRoot("commonMainResourceAccessors")
  private val collectors by sourceRoot("commonMainResourceCollectors")
  private val otherAccessors by sourceRoot("iosMainResourceAccessors")
  private val fragmentAccessors by sourceRoot("accessors")

  private fun sourceRoot(name: String) = moduleFixture.sourceRootFixture(pathFixture = tempPathFixture(subdirName = name))

  @Test
  fun `generate accessors for a custom directory without Kotlin sources`() = timeoutRunBlocking {
    val data = createResources()
    project.generateAccessorsFrom(setOf(data))

    val cache = project.service<ComposeResourcesResolveExtensionFileCacheService>()
    val file = cache.getComposeResourcesDirectoryFiles(requireNotNull(data.sourceModule)).orEmpty().single()
    assertEquals("light_Drawable0.commonMain.kt", file.getFileName())
  }

  @Test
  fun `resolve the owner under a read lock`() = timeoutRunBlocking {
    val resources = createResources()
    val data = object : ComposeResourcesData by resources {
      override val sourceModule: ComposeResourcesModule?
        get() {
          ApplicationManager.getApplication().assertReadAccessAllowed()
          return resources.sourceModule
        }
    }
    project.generateAccessorsFrom(setOf(data))

    val cache = project.service<ComposeResourcesResolveExtensionFileCacheService>()
    assertEquals(1, cache.getComposeResourcesDirectoryFiles(requireNotNull(resources.sourceModule))?.size)
  }

  @Test
  fun `a delayed PSI change uses the current model`(@TestDisposable disposable: Disposable) = timeoutRunBlocking {
    val previous = createResources()
    val current = object : ComposeResourcesData by previous {
      override val packageOfResClass = "updated.resources"
    }
    val provider = object : ComposeResourcesDataProvider {
      override fun isApplicable(project: Project) = true
      override fun getComposeDataForModule(module: Module) = current
      override fun getComposeDataForResourceFile(file: PsiFile) = null
      override fun getComposeDataForResourceFolder(folder: PsiDirectory) = null
    }
    ExtensionTestUtil.maskExtensions(ComposeResourcesDataProvider.EP_NAME, listOf(provider), disposable)
    project.generateAccessorsFrom(setOf(current))
    project.service<ComposeResourcesGenerationService>().generateChangedAccessors(setOf(previous))

    val cache = project.service<ComposeResourcesResolveExtensionFileCacheService>()
    val file = cache.getComposeResourcesDirectoryFiles(requireNotNull(previous.sourceModule)).orEmpty().single()
    assertEquals(current.packageOfResClass, file.getFilePackageName().asString())
  }

  @Test
  fun `generate the next group after a validation error`() = timeoutRunBlocking {
    val valid = createResources()
    val invalid = object : ComposeResourcesData by valid {
      override val directoryPath = directory.resolve("drawable")
    }
    val errors = mutableListOf<IllegalStateException>()
    project.generateAccessorsFrom(setOf(invalid, valid)) { errors.add(it) }

    assertTrue(errors.single().message.orEmpty().contains("icon.png"))
    val cache = project.service<ComposeResourcesResolveExtensionFileCacheService>()
    assertEquals(1, cache.getComposeResourcesDirectoryFiles(requireNotNull(valid.sourceModule))?.size)
  }

  @Test
  fun `reject conflicting qualifiers before publishing an accessor`() = timeoutRunBlocking {
    val data = createResources()
    directory.resolve("drawable-light-dark").createDirectory().resolve("icon.png").createFile()

    val error = assertFailsWith<IllegalStateException> { project.generateAccessorsFrom(setOf(data)) }
    assertTrue(error.message.orEmpty().contains("repetitive qualifiers"))
    val cache = project.service<ComposeResourcesResolveExtensionFileCacheService>()
    assertNull(cache.getComposeResourcesDirectoryFiles(requireNotNull(data.sourceModule)))
  }

  @Test
  fun `keep production and test accessors separate in the same module`() = timeoutRunBlocking {
    val production = createResources()
    val test = object : ComposeResourcesData by production {
      override val sourceModule = ComposeResourcesModule(module.name, isTest = true)
      override val accessorsQualifier = "commonTest"
    }
    project.generateAccessorsFrom(setOf(production, test))

    val cache = project.service<ComposeResourcesResolveExtensionFileCacheService>()
    val files = cache.getComposeResourcesDirectoryFiles(requireNotNull(production.sourceModule))
    assertEquals("light_Drawable0.commonMain.kt", files?.single()?.getFileName())
    assertEquals("light_Drawable0.commonTest.kt", cache.getComposeResourcesDirectoryFiles(test.sourceModule)?.single()?.getFileName())
  }

  @Test
  @OptIn(KaExperimentalApi::class)
  fun `keep physical accessors hidden after deleting the last resource`() = timeoutRunBlocking {
    val data = createResources()
    val extension = ComposeResourcesResolveExtension(data, module)
    readAction { assertFalse(extension.getShadowedScope().contains(accessors.virtualFile)) }
    project.generateAccessorsFrom(setOf(data))
    directory.resolve("drawable/icon.png").deleteExisting()
    project.generateAccessorsFrom(setOf(data))

    readAction {
      assertTrue(extension.getKtFiles().isEmpty())
      assertTrue(extension.getShadowedScope().contains(accessors.virtualFile))
    }
  }

  @Test
  fun `shadow only the accessor root of the source set in a custom build directory`() = timeoutRunBlocking {
    val data = createResources()
    val extension = ComposeResourcesResolveExtension(data, module)
    project.generateAccessorsFrom(setOf(data))

    readAction {
      val scope = extension.getShadowedScope()
      assertTrue(scope.contains(accessors.virtualFile))
      assertFalse(scope.contains(collectors.virtualFile))
      assertFalse(scope.contains(otherAccessors.virtualFile))
    }
  }

  @Test
  fun `shadow the accessor root that the provider supplies for a fragment`() = timeoutRunBlocking {
    val data = object : ComposeResourcesData by createResources() {
      override fun getAccessorRoots(module: Module): List<VirtualFile> = listOf(fragmentAccessors.virtualFile)
    }
    val extension = ComposeResourcesResolveExtension(data, module)
    project.generateAccessorsFrom(setOf(data))

    readAction {
      val scope = extension.getShadowedScope()
      assertTrue(scope.contains(fragmentAccessors.virtualFile))
      assertFalse(scope.contains(accessors.virtualFile))
    }
  }

  private fun createResources(): ComposeResourcesData {
    directory.resolve("drawable").createDirectory().resolve("icon.png").createFile()
    val dir = GradleComposeResourcesDir(
      moduleName = "app",
      sourceSetName = "commonMain",
      directoryPath = directory,
      projectGroupName = "example",
      sourceModule = ComposeResourcesModule(module.name, isTest = false),
      isCustom = true,
    )
    val config = GradleComposeResources("app", mapOf(dir.sourceSetName to dir), false, "Res", "example.resources")
    return GradleComposeResourcesData(project, config, dir)
  }
}
