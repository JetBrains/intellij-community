// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins

import com.intellij.openapi.application.PathManager
import com.intellij.openapi.extensions.PluginId
import com.intellij.testFramework.junit5.SystemProperty
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.parallel.Isolated
import java.nio.file.Path
import kotlin.io.path.readLines
import kotlin.io.path.writeLines

@Isolated
@SystemProperty("idea.suppressed.plugins.set.selector", "first")
@SystemProperty("idea.suppressed.plugins.set.first", "second.engine,permanent")
@SystemProperty("idea.suppressed.plugins.set.second", "first.engine")
@SystemProperty("idea.suppressed.plugins.id", "permanent")
internal class DisabledPluginsStateTest {
  private val oldConfig = PathManager.getConfigDir()
  private val enabler = PluginEnabler.HEADLESS
  private val ignored = enabler.isIgnoredDisabledPlugins
  private val other = PluginId.getId("other")
  private val permanent = PluginId.getId("permanent")
  private val second = PluginId.getId("second.engine")
  private lateinit var file: Path

  @BeforeEach
  fun setUp(@TempDir config: Path) {
    file = config.resolve(DisabledPluginsState.DISABLED_PLUGINS_FILENAME)
    PathManager.setExplicitConfigPath(config)
    enabler.setIgnoredDisabledPlugins(false)
    DisabledPluginsState.invalidate()
  }

  @AfterEach
  fun tearDown() {
    PathManager.setExplicitConfigPath(oldConfig)
    enabler.setIgnoredDisabledPlugins(ignored)
    DisabledPluginsState.invalidate()
  }

  @Test
  fun `changing another plugin does not keep the next engine disabled after a restart`() {
    assertThat(DisabledPluginsState.getDisabledIds()).containsExactlyInAnyOrder(permanent, second)
    assertThat(enabler.disableById(setOf(other))).isTrue()
    assertThat(file.readLines()).containsExactly("other", "permanent")

    System.setProperty("idea.suppressed.plugins.set.selector", "second")
    DisabledPluginsState.invalidate()
    assertThat(DisabledPluginsState.getDisabledIds()).containsExactlyInAnyOrder(permanent, other, PluginId.getId("first.engine"))
    assertThat(enabler.enableById(setOf(other))).isTrue()
    assertThat(file.readLines()).containsExactly("permanent")
  }

  @Test
  fun `loading removes a stale entry from the specified file and keeps the engine disabled for this mode`() {
    file.writeLines(listOf("local"))
    val imported = file.resolveSibling("imported.txt")
    imported.writeLines(listOf("other", "permanent", "second.engine"))
    assertThat(DisabledPluginsState.loadDisabledPlugins(imported)).containsExactlyInAnyOrder(other, permanent, second)
    assertThat(imported.readLines()).containsExactly("other", "permanent")
    assertThat(file.readLines()).containsExactly("local")
  }
}
