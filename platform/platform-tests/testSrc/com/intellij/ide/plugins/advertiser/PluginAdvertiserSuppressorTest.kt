// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins.advertiser

import com.intellij.openapi.Disposable
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.openapi.updateSettings.impl.pluginsAdvertisement.PluginAdvertiserSuppressor
import com.intellij.openapi.updateSettings.impl.pluginsAdvertisement.isAdvertisementSuppressed
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@TestApplication
class PluginAdvertiserSuppressorTest {
  companion object {
    private val projectFixture = projectFixture(openProjectTask = createTestOpenProjectOptions(runPostStartUpActivities = false), openAfterCreation = true)

    private val EP_NAME = ExtensionPointName<PluginAdvertiserSuppressor>("com.intellij.pluginAdvertiserSuppressor")
  }

  @TestDisposable
  lateinit var disposable: Disposable

  private val project get() = projectFixture.get()

  @Test
  fun notSuppressedWithoutSuppressors() {
    assertFalse(isAdvertisementSuppressed(project, LightVirtualFile("foo.lua")))
  }

  @Test
  fun suppressedForMatchingFileOnly() {
    EP_NAME.point.registerExtension(object : PluginAdvertiserSuppressor {
      override fun isSuppressedFor(project: Project, file: VirtualFile): Boolean = file.name.endsWith(".lua")
    }, disposable)

    assertTrue(isAdvertisementSuppressed(project, LightVirtualFile("foo.lua")))
    assertFalse(isAdvertisementSuppressed(project, LightVirtualFile("foo.txt")))
  }
}
