// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.project

import com.intellij.openapi.extensions.ExtensionPointName
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.jetbrains.annotations.ApiStatus.Internal

/**
 * Supplies the mode of [SmartModeScheduler] for the modules that this process loads.
 *
 * The first registered extension wins. When no extension is registered, the mode is smart.
 * This is an extension point and not a service, so the scheduler keeps its queue when a module comes or goes with
 * a dynamic reconfiguration, and the module stays dynamically loadable.
 */
@Internal
interface SmartModeProvider {
  /**
   * @return a bit set of [SmartModeScheduler.SCANNING] and [SmartModeScheduler.DUMB] for [project]. Zero means smart mode.
   */
  fun getCurrentMode(project: Project): Int

  /**
   * Emits an element after each change of [getCurrentMode] for [project].
   */
  fun modeChanged(project: Project): Flow<*>

  /**
   * Tells whether the provider keeps [project] dumb until another provider replaces it.
   * When the result is true, no progress can end the dumb mode.
   * When the result is false, the dumb mode of [DumbService] can still stay.
   * For example, a frontend provider reports smart mode while [DumbService] mirrors the dumb mode of the backend.
   *
   * The method must be thread safe and cheap. Completion calls it from a background thread in a read action.
   */
  fun isDumbModeEndless(project: Project): Boolean = false

  companion object {
    val EP_NAME: ExtensionPointName<SmartModeProvider> = ExtensionPointName("com.intellij.smartModeProvider")
  }
}

/**
 * Reports smart mode at all times.
 * The split frontend registers it, so a runnable does not wait for the dumb mode that the frontend mirrors from the backend.
 */
@Internal
class AlwaysSmartModeProvider : SmartModeProvider {
  override fun getCurrentMode(project: Project): Int = 0

  override fun modeChanged(project: Project): Flow<*> = emptyFlow<Nothing>()
}

/**
 * Reports dumb mode at all times.
 * JetBrains Light registers it with `order="last"`, so a runnable waits for the upgrade, and the provider of the new mode wins.
 */
@Internal
class AlwaysDumbModeProvider : SmartModeProvider {
  override fun getCurrentMode(project: Project): Int = SmartModeScheduler.DUMB

  override fun modeChanged(project: Project): Flow<*> = emptyFlow<Nothing>()

  override fun isDumbModeEndless(project: Project): Boolean = true
}
