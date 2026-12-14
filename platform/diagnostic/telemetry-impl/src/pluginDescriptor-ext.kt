// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.diagnostic.telemetry.impl

import com.intellij.openapi.extensions.PluginDescriptor

internal val pluginsExplicitlyAllowedToExportOT = setOf(
  "org.jetbrains.toolbox-enterprise-client",
  "com.intellij.ml.llm",
  "com.jetbrains.otp.diagnostic",
  // The resident part of the in-IDE test bridge of the Air UI lanes. It holds the span exporter, and it loads from the
  // IDE context and not from the distribution.
  "com.intellij.air.integrationTests.bridge.resident",
  // The same part of the in-IDE test bridge of the Code Findings UI lane.
  "com.intellij.code.findings.integrationTests.bridge.resident",
)

internal fun PluginDescriptor.isAllowedToExportOT(): Boolean {
  return pluginId.idString in pluginsExplicitlyAllowedToExportOT
}