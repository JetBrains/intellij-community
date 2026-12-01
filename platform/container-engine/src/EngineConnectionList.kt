// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine

import com.intellij.openapi.application.ApplicationManager
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.annotations.ApiStatus

/**
 * The saved engine connections of the application.
 *
 * The settings module implements this service. A product without that module has no instance.
 */
@ApiStatus.Internal
interface EngineConnectionList {
  val connections: StateFlow<List<EngineConnection>>

  companion object {
    fun getInstanceOrNull(): EngineConnectionList? = ApplicationManager.getApplication().getService(EngineConnectionList::class.java)
  }
}
