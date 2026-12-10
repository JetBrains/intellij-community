// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.frontend.session.persistentSessions

// @spec community/plugins/terminal/openspec/specs/persistent-sessions/spec.md

import com.intellij.openapi.components.service
import com.intellij.openapi.util.registry.RegistryManager
import com.intellij.platform.ide.productMode.IdeProductMode
import org.jetbrains.plugins.terminal.TerminalEmulatorType

/**
 * Decides whether a terminal session is persistent: the backend owns its process.
 * The terminal tool window asks it before it gives a tab the id of a persistent session.
 */
internal interface TerminalPersistentSessionsPolicy {
  /**
   * Returns true when the backend can own the process of a session with [emulatorType].
   * Null [emulatorType] means [TerminalEmulatorType.default].
   */
  fun shouldUsePersistentSessions(emulatorType: TerminalEmulatorType?): Boolean

  /**
   * Returns true when a backend can run the persistent sessions of the stored tabs, also when [shouldUsePersistentSessions] is false
   * now, for example after the user turns off the registry key. Then the frontend ends a stored session that it does not use.
   */
  fun canReachPersistentSessions(): Boolean

  companion object {
    fun getInstance(): TerminalPersistentSessionsPolicy = service()
  }
}

/**
 * Allows the persistent sessions in RemDev with a backend and with the Ghostty emulator, when the registry key is on.
 * In IJ Light mode, the frontend has no backend.
 * `IdeProductMode.isFrontend` is true for a Code With Me guest too, but `shouldUseReworkedTerminal` gives the guest no Reworked terminal.
 */
internal class TerminalPersistentSessionsPolicyImpl : TerminalPersistentSessionsPolicy {
  override fun shouldUsePersistentSessions(emulatorType: TerminalEmulatorType?): Boolean {
    if (!canReachPersistentSessions()) return false
    val isGhostty = when (emulatorType ?: TerminalEmulatorType.default) {
      TerminalEmulatorType.Ghostty -> true
      TerminalEmulatorType.JediTerm -> false
    }
    return isGhostty && RegistryManager.getInstance().`is`("terminal.persistent.sessions.on.backend")
  }

  override fun canReachPersistentSessions(): Boolean = IdeProductMode.isFrontend && !IdeProductMode.isLight
}
