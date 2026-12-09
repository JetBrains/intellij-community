// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine

import com.intellij.openapi.application.ApplicationManager
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.annotations.ApiStatus

/**
 * The custom CLI paths of the engines of the application.
 *
 * The settings module implements this service. A product without that module has no instance.
 */
@ApiStatus.Internal
interface EngineCliPaths {
  /** The path of the executable that the user set, for each provider. A provider without an entry uses the default executable. */
  val customExecutables: StateFlow<Map<EngineProviderId, String>>

  companion object {
    fun getInstanceOrNull(): EngineCliPaths? = ApplicationManager.getApplication().getService(EngineCliPaths::class.java)
  }
}
