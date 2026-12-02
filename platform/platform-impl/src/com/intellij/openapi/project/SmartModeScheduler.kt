// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.project

import org.jetbrains.annotations.ApiStatus.Internal

/**
 * Please, do not use this service. Use [DumbService.runWhenSmart] to schedule a runnable in smart mode.
 *
 * A scheduled runnable runs on the EDT after both conditions are true:
 * 1. No scanning is in progress, and the initial scanning of the project has finished.
 * 2. The project is not in dumb mode.
 *
 * The first [SmartModeProvider] supplies the mode, so the modules that the process loads select it.
 * The `intellij.platform.indexing.impl.backend` module registers the provider that tracks the scanning and the dumb mode.
 * The split frontend registers [AlwaysSmartModeProvider].
 * JetBrains Light, local and remote, registers [AlwaysDumbModeProvider] with `order="last"`, so it stays dumb until the upgrade.
 * A process without a provider reports smart mode at all times.
 */
@Internal
interface SmartModeScheduler {
  fun canRunSmart(): Boolean

  fun runWhenSmart(runnable: Runnable)

  /**
   * @return a bit set of [SCANNING] and [DUMB]. Zero means smart mode.
   */
  fun getCurrentMode(): Int

  /**
   * @return true when the first [SmartModeProvider] keeps the project dumb until another provider replaces it.
   * The default project is never dumb, so the result for it is false.
   * @see SmartModeProvider.isDumbModeEndless
   */
  fun isDumbModeEndless(): Boolean

  companion object {
    const val SCANNING: Int = 1
    const val DUMB: Int = 1.shl(1)
  }
}
