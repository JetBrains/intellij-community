// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compose.ide.plugin.resources

import com.intellij.platform.diagnostic.telemetry.IJTracer
import com.intellij.platform.diagnostic.telemetry.Scope
import com.intellij.platform.diagnostic.telemetry.TelemetryManager

private val composeResourcesScope = Scope("compose.resources")

internal val composeResourcesTracer: IJTracer
  get() = TelemetryManager.getTracer(composeResourcesScope)
