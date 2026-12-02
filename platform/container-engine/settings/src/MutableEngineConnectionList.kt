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

  /**
   * Applies the changes of one Apply of the settings page in one edit: removes [removed], replaces [replaced], then adds [added].
   *
   * An ID in [removed] that no saved connection has is not a problem.
   * A refused change gives its refusal, and the state does not change then.
   */
  fun save(removed: List<EngineConnectionId>, replaced: List<EngineConnection>, added: List<EngineConnection>): EngineConnectionSave
}

/** The result of [MutableEngineConnectionList.save]. */
internal sealed interface EngineConnectionSave {
  data object Saved : EngineConnectionSave

  /** No saved connection has the ID of [connection], so the store cannot replace it. */
  data class Missing(val connection: EngineConnection) : EngineConnectionSave

  /** A saved connection has the ID of the new [connection]. */
  data class DuplicateId(val connection: EngineConnection) : EngineConnectionSave
}
