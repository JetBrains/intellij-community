// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application.migrations

internal class NativeBuildToolsMigration271 : PluginMigration() {
  override fun migratePlugins(descriptor: PluginMigrationDescriptor) {
    val plugins = descriptor.currentPluginsToMigrate + descriptor.currentPluginsToDownload
    if (NATIVE_BUILD_TOOLS_PLUGIN_ID in plugins && NATIVE_PROFILING_PLUGIN_ID !in plugins) {
      descriptor.addPluginIfNeeded(NATIVE_PROFILING_PLUGIN_ID)
    }
  }
}

private const val NATIVE_BUILD_TOOLS_PLUGIN_ID = "com.intellij.clion"
private const val NATIVE_PROFILING_PLUGIN_ID = "com.intellij.nativeProfiling"
