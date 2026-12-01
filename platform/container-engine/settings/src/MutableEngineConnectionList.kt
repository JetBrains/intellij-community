// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings

import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.containerEngine.EngineConnection
import com.intellij.platform.containerEngine.EngineConnectionId
import com.intellij.platform.containerEngine.EngineConnectionList
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.eel.EelDescriptor

/**
 * The saved engine connections with the edit operations of the settings page.
 *
 * [EngineConnectionStore] implements it. A test of the page model can use the store without the platform service.
 */
internal interface MutableEngineConnectionList : EngineConnectionList {
  /** Saves a new connection with a new ID, and returns it. */
  fun add(name: @NlsSafe String, providerId: EngineProviderId, accessEnvironment: EelDescriptor, parameters: Map<String, String>): EngineConnection

  /** Replaces the saved connection with the ID of [connection]. Returns false when no saved connection has this ID. */
  fun replace(connection: EngineConnection): Boolean

  /** Removes the saved connection with [id]. Returns false when no saved connection has this ID. */
  fun remove(id: EngineConnectionId): Boolean
}
