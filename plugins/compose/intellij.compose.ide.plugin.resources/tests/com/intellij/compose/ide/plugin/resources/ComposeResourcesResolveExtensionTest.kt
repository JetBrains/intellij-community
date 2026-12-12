// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compose.ide.plugin.resources

import com.intellij.compose.ide.plugin.resources.gradle.GradleComposeResources
import com.intellij.compose.ide.plugin.resources.gradle.GradleComposeResourcesData
import com.intellij.compose.ide.plugin.resources.gradle.GradleComposeResourcesDir
import com.intellij.compose.ide.plugin.resources.psi.generateAccessorsFrom
import com.intellij.compose.ide.plugin.resources.resolveExtensions.COMPOSE_RESOURCES_RESOLVE_EXTENSION_REGISTRY_KEY
import com.intellij.compose.ide.plugin.resources.resolveExtensions.ComposeResourcesResolveExtensionFileCacheService
import com.intellij.openapi.components.service
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.junit.jupiter.api.Test
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.test.assertEquals

@TestApplication
@RegistryKey(key = COMPOSE_RESOURCES_RESOLVE_EXTENSION_REGISTRY_KEY, value = "true")
internal class ComposeResourcesResolveExtensionTest {
  private val projectFixture = projectFixture()
  private val project by projectFixture
  private val module by projectFixture.moduleFixture("app.commonMain")
  private val directory by tempPathFixture(subdirName = "customDir")

  @Test
  fun `generate accessors for a custom directory without Kotlin sources`() = timeoutRunBlocking {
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
    val data = GradleComposeResourcesData(project, config, dir)

    project.generateAccessorsFrom(setOf(data))

    val cache = project.service<ComposeResourcesResolveExtensionFileCacheService>()
    val file = cache.getComposeResourcesDirectoryFiles(module.name).single()
    assertEquals("light_Drawable0.commonMain.kt", file.getFileName())
  }
}
