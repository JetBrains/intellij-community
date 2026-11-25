// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.frontend.session.persistentSessions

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

  companion object {
    fun getInstance(): TerminalPersistentSessionsPolicy = service()
  }
}

/**
 * Allows the persistent sessions in RemDev with a backend and with the Ghostty emulator, when the registry key is on.
 * In IJ Light mode, the frontend has no backend.
 */
internal class TerminalPersistentSessionsPolicyImpl : TerminalPersistentSessionsPolicy {
  override fun shouldUsePersistentSessions(emulatorType: TerminalEmulatorType?): Boolean {
    if (!IdeProductMode.isFrontend || IdeProductMode.isLight) return false
    val isGhostty = when (emulatorType ?: TerminalEmulatorType.default) {
      TerminalEmulatorType.Ghostty -> true
      TerminalEmulatorType.JediTerm -> false
    }
    return isGhostty && RegistryManager.getInstance().`is`("terminal.persistent.sessions")
  }
}
