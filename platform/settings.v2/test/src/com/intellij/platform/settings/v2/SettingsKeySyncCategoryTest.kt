// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.settings.v2

import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.platform.settings.v2.impl.SettingsKeyRegistry
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * Pins the sync category of a key. A key with no declared category has [SettingsSyncCategory.NONE]. Each way to
 * declare a key takes a category, and the registry gives it for the identity of the key. A category other than
 * `NONE` needs a shareable key that is not read-only.
 */
@TestApplication
class SettingsKeySyncCategoryTest {
  @Test
  fun `a key with no declared category does not sync`() {
    val eager = SettingsKey("test.sync.category.default.eager", default = 1)
    val nullable = SettingsKey<String?>("test.sync.category.default.nullable")
    val factory = SettingsKey("test.sync.category.default.factory", IntSerializer) { 1 }
    val mapKey = SettingsMapKey("test.sync.category.default.map", discriminatorKey = SettingsKey("test.sync.category.slot", default = "a"))

    assertEquals(List(4) { SettingsSyncCategory.NONE }, listOf(eager, nullable, factory, mapKey).map { it.syncCategory })
  }

  @Test
  fun `each way to declare a key takes a category`() {
    val eager = SettingsKey("test.sync.category.eager", default = 1, syncCategory = SettingsSyncCategory.UI)
    val nullable = SettingsKey<String?>("test.sync.category.nullable", syncCategory = SettingsSyncCategory.KEYMAP)
    val factory = SettingsKey("test.sync.category.factory", IntSerializer, syncCategory = SettingsSyncCategory.CODE) { 1 }

    assertEquals(listOf(SettingsSyncCategory.UI, SettingsSyncCategory.KEYMAP, SettingsSyncCategory.CODE),
                 listOf(eager, nullable, factory).map { it.syncCategory })
  }

  @Test
  fun `the registry gives the category for an identity`() {
    val key = SettingsKey("test.sync.category.registered", default = "d", syncCategory = SettingsSyncCategory.TOOLS)
    val registry = SettingsKeyRegistry.getInstance()
    assertTrue(registry.register(key, PluginManagerCore.CORE_ID))

    assertEquals(SettingsSyncCategory.TOOLS, registry[key.identity]?.syncCategory)
  }

  @Test
  fun `an environmental key rejects a category`() {
    assertThrows<IllegalArgumentException> {
      SettingsKey("test.sync.category.environmental", default = 1, locality = KeyLocality.ENVIRONMENTAL,
                  syncCategory = SettingsSyncCategory.SYSTEM)
    }
  }

  @Test
  fun `a team-written key rejects a category`() {
    assertThrows<IllegalArgumentException> {
      SettingsKey("test.sync.category.teamWritten", default = 1, locality = KeyLocality.TEAM_WRITTEN,
                  syncCategory = SettingsSyncCategory.CODE)
    }
  }

  @Test
  fun `a read-only key rejects a category`() {
    assertThrows<IllegalArgumentException> {
      SettingsKey("test.sync.category.readonly", default = 1, readonly = true, syncCategory = SettingsSyncCategory.PLUGINS)
    }
  }

  @Test
  fun `an environmental key, a team-written key and a read-only key take no category`() {
    val environmental = SettingsKey("test.sync.category.environmental.none", default = 1, locality = KeyLocality.ENVIRONMENTAL)
    val teamWritten = SettingsKey("test.sync.category.teamWritten.none", default = 1, locality = KeyLocality.TEAM_WRITTEN)
    val readonly = SettingsKey("test.sync.category.readonly.none", default = 1, readonly = true)

    assertEquals(List(3) { SettingsSyncCategory.NONE }, listOf(environmental, teamWritten, readonly).map { it.syncCategory })
  }
}
