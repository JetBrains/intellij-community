// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build

import org.jetbrains.intellij.build.impl.PluginLayout

object TomlPluginLayout {
  /** The main module of `org.toml.lang`. */
  const val MAIN_MODULE_NAME: String = "intellij.toml"

  /** The main module of `org.toml.lang.basic`, which holds the TOML parser, the PSI, and the lexer-based highlighting. */
  const val BASIC_PLUGIN_MAIN_MODULE_NAME: String = "intellij.toml.basic.plugin"

  /**
   * The layout of `org.toml.lang.basic`.
   *
   * The `org.toml.lang` main module depends on [BASIC_PLUGIN_MAIN_MODULE_NAME], and the name has the `intellij.toml.`
   * prefix. So without this layout, the `auto` layout of `org.toml.lang` packs the module as its own child.
   */
  fun tomlBasicPlugin(): PluginLayout = PluginLayout.pluginAuto(BASIC_PLUGIN_MAIN_MODULE_NAME) {}
}
