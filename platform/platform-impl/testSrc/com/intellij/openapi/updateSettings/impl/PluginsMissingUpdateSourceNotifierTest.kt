// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.updateSettings.impl

import com.intellij.ide.IdeBundle
import com.intellij.ide.plugins.PluginNode
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.updateSettings.impl.PluginUpdateExclusionService.Exclusion
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.replaceService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
@RegistryKey(key = "platform.enable.plugin.update.mode.feature", value = "true")
@RegistryKey(key = "platform.enable.plugin.update.source.feature", value = "true")
internal class PluginsMissingUpdateSourceNotifierTest {
  private val exclusions = PluginUpdateExclusionService()
  private val ignored = PluginNode(PluginId.getId("test.ignored")).apply { name = "Ignored" }

  @BeforeEach
  fun setUp(@TestDisposable disposable: Disposable) {
    ApplicationManager.getApplication().replaceService(PluginUpdateExclusionService::class.java, exclusions, disposable)
    exclusions.setExcluded(ignored.pluginId, Exclusion.FromUpdate)
  }

  @Test
  fun `no warning when the only plugin ignores updates`(@TestDisposable disposable: Disposable) {
    val sources = object : PluginUpdateSourceService by PluginUpdateSourceService.getInstance() {
      override fun getPluginUpdateSourceId(pluginId: PluginId): PluginUpdateSource =
        error("Unexpected update source lookup for $pluginId")
    }
    ApplicationManager.getApplication().replaceService(PluginUpdateSourceService::class.java, sources, disposable)

    assertNull(PluginsMissingUpdateSourceNotifier.createNotification(null, listOf(ignored)))
  }

  @Test
  fun `warning lists only plugins that allow updates`() {
    val automatic = PluginNode(PluginId.getId("test.automatic")).apply { name = "Automatic" }
    val manual = PluginNode(PluginId.getId("test.manual")).apply { name = "Manual" }
    exclusions.setExcluded(manual.pluginId, Exclusion.FromAutoUpdate)

    val notification = PluginsMissingUpdateSourceNotifier.createNotification(null, listOf(manual, ignored, automatic))

    assertEquals(IdeBundle.message("notification.missing.two.plugin.update.sources.message", automatic.name, manual.name),
                 notification?.content)
  }
}
