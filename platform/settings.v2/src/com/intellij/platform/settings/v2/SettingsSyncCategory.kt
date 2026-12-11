// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.settings.v2

// @spec ../../../../../../spec/setting-keys.spec.md

import org.jetbrains.annotations.ApiStatus.Experimental

/**
 * Tells the category under which Settings Sync carries the application value of a key. The user turns each category
 * on or off in the settings of Settings Sync. The categories are those of a `PersistentStateComponent`, so a setting
 * keeps its category when it moves to a key.
 *
 * A key declares its category in [SettingsKey.syncCategory]. Only the value that the application layer stores can
 * sync. A value of a project or of a file never syncs.
 */
@Experimental
enum class SettingsSyncCategory {
  /** The value stays on the device. It is the default of a key. */
  NONE,

  /** The UI settings, such as the theme, the editor font, the toolbar and the notifications. */
  UI,

  /** The keymaps. */
  KEYMAP,

  /** The code settings, such as the code style, the file types and the live templates. */
  CODE,

  /** The settings of the tools, such as the version control and the debugger. */
  TOOLS,

  /** The system settings. */
  SYSTEM,

  /** The settings of the plugins. */
  PLUGINS,
}
