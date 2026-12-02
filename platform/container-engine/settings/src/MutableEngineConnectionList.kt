// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings

import com.intellij.platform.containerEngine.EngineConnection
import com.intellij.platform.containerEngine.EngineConnectionId
import com.intellij.platform.containerEngine.EngineConnectionList

/**
 * The saved engine connections with the edit operations of the settings page.
 *
 * [EngineConnectionStore] implements it. A test of [ContainerEngineSettingsApiImpl] can use the store without the platform service.
 */
internal interface MutableEngineConnectionList : EngineConnectionList {
  /** Saves [connection] with its ID. Returns false when a saved connection has this ID. */
  fun add(connection: EngineConnection): Boolean

  /** Replaces the saved connection with the ID of [connection]. Returns false when no saved connection has this ID. */
  fun replace(connection: EngineConnection): Boolean

  /** Removes the saved connection with [id]. Returns false when no saved connection has this ID. */
  fun remove(id: EngineConnectionId): Boolean
}
