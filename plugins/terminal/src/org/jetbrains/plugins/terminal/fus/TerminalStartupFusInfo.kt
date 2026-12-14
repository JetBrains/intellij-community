// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.terminal.fus

// @spec community/plugins/terminal/openspec/specs/startup-metrics/spec.md

import org.jetbrains.annotations.ApiStatus

/**
 * @param startTimeMillis the start of the startup latencies of the tab, in epoch milliseconds: the time of the input event that
 * opens the tab, or else the time when this info is created
 */
@ApiStatus.Internal
data class TerminalStartupFusInfo @JvmOverloads constructor(
  val way: TerminalTabOpeningWay,
  val startTimeMillis: Long = System.currentTimeMillis(),
)

@ApiStatus.Internal
enum class TerminalTabOpeningWay {
  OPEN_TOOLWINDOW,
  OPEN_NEW_TAB,
  START_NEW_PREDEFINED_SESSION,
  TABS_RESTORE,
  SWITCH_ENGINE,
  SPLIT_TOOLWINDOW,
  SPLIT_EDITOR,
  OPEN_IN_TERMINAL,
  SELECT_IN_TERMINAL,
  DND_FILE_TO_TOOLWINDOW_FROM_IDE,
  DND_FILE_TO_TOOLWINDOW_FROM_EXTERNAL_APP,
}