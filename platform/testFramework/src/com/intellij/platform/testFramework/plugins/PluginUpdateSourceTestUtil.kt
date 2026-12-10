// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.testFramework.plugins

import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.updateSettings.impl.PluginUpdateSource
import com.intellij.openapi.updateSettings.impl.PluginUpdateSourceConfigMerger
import org.jdom.Element
import org.jetbrains.annotations.TestOnly
import java.nio.file.Path

object PluginUpdateSourceTestUtil {
  fun pluginUpdateSourcesFile(configDir: Path): Path =
    requireNotNull(PluginUpdateSourceConfigMerger.getConfigFile(configDir))

  @TestOnly
  fun readPluginUpdateSources(configDir: Path): Map<PluginId, PluginUpdateSource> =
    PluginUpdateSourceConfigMerger.readSourcesForTest(configDir)

  @TestOnly
  fun writePluginUpdateSources(
    configDir: Path,
    sources: Map<PluginId, PluginUpdateSource>,
    fullFileElement: Element = Element("application"),
  ) {
    PluginUpdateSourceConfigMerger.writeSourcesForTest(pluginUpdateSourcesFile(configDir), sources, fullFileElement)
  }

  @TestOnly
  fun writePluginUpdateSources(configDir: Path, source: PluginUpdateSource, vararg pluginIds: String) {
    writePluginUpdateSources(configDir, pluginIds.associate { PluginId.getId(it) to source })
  }
}