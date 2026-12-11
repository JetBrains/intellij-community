// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.settings.v2.settingsSync

import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.platform.settings.v2.KeyLocality
import com.intellij.platform.settings.v2.OS
import com.intellij.platform.settings.v2.PER_OS_SETTINGS
import com.intellij.platform.settings.v2.SettingsContext
import com.intellij.platform.settings.v2.SettingsKey
import com.intellij.platform.settings.v2.SettingsSyncCategory
import com.intellij.platform.settings.v2.SettingsValue
import com.intellij.platform.settings.v2.SettingsValue.IntValue
import com.intellij.platform.settings.v2.SettingsValue.MapValue
import com.intellij.platform.settings.v2.SettingsValue.StringValue
import com.intellij.platform.settings.v2.impl.AppSettingsTransfer
import com.intellij.platform.settings.v2.impl.SettingsKeyRegistry
import com.intellij.platform.settings.v2.impl.SettingsValuePath
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.TreeMap

/**
 * Checks the rules that connect the team layer of the application to the state of Settings Sync: what a collect
 * gives, and what an apply changes. A test gives the layer and the states as values, so it needs no file and no
 * Settings Sync.
 */
@TestApplication
class AppSettingsSyncRulesTest {
  companion object {
    private val uiKey = SettingsKey("test.syncRules.ui", default = "def", syncCategory = SettingsSyncCategory.UI)
    private val codeKey = SettingsKey("test.syncRules.code", default = 13, syncCategory = SettingsSyncCategory.CODE)
    private val noneKey = SettingsKey("test.syncRules.none", default = "def")
    private val environmentalKey = SettingsKey("test.syncRules.environmental", default = "def", locality = KeyLocality.ENVIRONMENTAL)
    private val projectOnlyKey = SettingsKey("test.syncRules.projectOnly", default = "def", syncCategory = SettingsSyncCategory.UI,
                                             contextFilter = { it.kind != SettingsContext.app().kind })
    private val perOsKey = SettingsKey("test.syncRules.perOs", default = "def", storageKey = PER_OS_SETTINGS,
                                       syncCategory = SettingsSyncCategory.KEYMAP)

    private val registered = listOf(uiKey, codeKey, noneKey, environmentalKey, projectOnlyKey, perOsKey)

    private val ui = SettingsValuePath(uiKey.identity)
    private val code = SettingsValuePath(codeKey.identity)
    private val none = SettingsValuePath(noneKey.identity)
    private val unknown = SettingsValuePath("test.syncRules.keyOfAPluginThatIsNotLoaded")
  }

  private val allOn: (SettingsSyncCategory) -> Boolean = { true }
  private val uiOff: (SettingsSyncCategory) -> Boolean = { it != SettingsSyncCategory.UI }

  @BeforeEach
  fun registerKeys() {
    val registry = SettingsKeyRegistry.getInstance()
    for (key in registered) assertTrue(registry.register(key, PluginManagerCore.CORE_ID)) { key.identity }
  }

  // -- collect ---------------------------------------------------------------------------------------------------

  @Test
  fun `a collect gives the stored values of the keys with a category that is on`() {
    val layer = layer(ui to StringValue("dark"), code to IntValue(16), none to StringValue("local"))

    val collected = collectAppSettings(layer, SyncedAppSettings.EMPTY, previouslyActive = null, uiOff)

    assertEquals(settings(code to "16"), collected.settings)
    assertEquals(setOf(code), collected.activePaths)
    assertTrue(collected.installs.isEmpty())
  }

  @Test
  fun `a collect never gives a key with no category, an environmental key, or a key that the application does not accept`() {
    val layer = layer(
      none to StringValue("local"),
      SettingsValuePath(environmentalKey.identity) to StringValue("machine"),
      SettingsValuePath(projectOnlyKey.identity) to StringValue("project"),
      unknown to StringValue("of another plugin"),
    )

    val collected = collectAppSettings(layer, SyncedAppSettings.EMPTY, previouslyActive = null, allOn)

    assertEquals(SyncedAppSettings.EMPTY, collected.settings)
  }

  @Test
  fun `a collect gives a stored value that equals the default of its key`() {
    val layer = layer(ui to StringValue("def"), code to IntValue(13))

    val collected = collectAppSettings(layer, SyncedAppSettings.EMPTY, previouslyActive = null, allOn)

    assertEquals(settings(ui to "\"def\"", code to "13"), collected.settings)
    assertEquals(setOf(ui, code), collected.activePaths)
  }

  @Test
  fun `a collect keeps the recorded entry of a key whose category is off, and does not read the layer for it`() {
    val recorded = settings(ui to "\"recorded\"", code to "16")
    val layer = layer(ui to StringValue("local"), code to IntValue(18))

    val collected = collectAppSettings(layer, recorded, previouslyActive = null, uiOff)

    assertEquals(settings(ui to "\"recorded\"", code to "18"), collected.settings)
    assertEquals(setOf(code), collected.activePaths)
  }

  @Test
  fun `a collect keeps the recorded entries that no loaded key answers, and the unknown lines`() {
    val recorded = SyncedAppSettings(TreeMap(mapOf(unknown to "\"kept\"", none to "\"kept too\"")), listOf("""{"future":"line"}"""))
    val layer = layer(unknown to StringValue("local"), none to StringValue("local"))

    val collected = collectAppSettings(layer, recorded, previouslyActive = null, allOn)

    assertEquals(recorded, collected.settings)
    assertTrue(collected.activePaths.isEmpty())
  }

  @Test
  fun `the first collect keeps a recorded value that the layer does not hold, and gives it to the layer`() {
    val recorded = settings(ui to "\"recorded\"", code to "16")

    val collected = collectAppSettings(SettingsValue.EMPTY_MAP, recorded, previouslyActive = null, allOn)

    assertEquals(recorded, collected.settings)
    assertEquals(mapOf(ui to "\"recorded\"", code to "16"), collected.installs)
    val installed = installAppSettings(SettingsValue.EMPTY_MAP, collected.installs)
    assertEquals(layer(ui to StringValue("recorded"), code to IntValue(16)), installed)
  }

  @Test
  fun `a reset before restart installs the recorded value at the first collect`() {
    val recorded = settings(ui to "\"recorded\"")
    val beforeRestart = collectAppSettings(layer(ui to StringValue("recorded")), recorded, previouslyActive = null, allOn)

    assertEquals(setOf(ui), beforeRestart.activePaths)

    val afterRestart = collectAppSettings(SettingsValue.EMPTY_MAP, beforeRestart.settings, previouslyActive = null, allOn)

    assertEquals(beforeRestart.settings, afterRestart.settings)
    assertEquals(mapOf(ui to "\"recorded\""), afterRestart.installs)
    assertEquals(layer(ui to StringValue("recorded")), installAppSettings(SettingsValue.EMPTY_MAP, afterRestart.installs))
  }

  @Test
  fun `a later collect removes the entry of a value that the layer lost`() {
    val recorded = settings(ui to "\"recorded\"", code to "16")
    val layer = layer(code to IntValue(16))

    val collected = collectAppSettings(layer, recorded, previouslyActive = setOf(ui, code), allOn)

    assertEquals(settings(code to "16"), collected.settings)
    assertTrue(collected.installs.isEmpty())
  }

  @Test
  fun `a later collect gives a recorded value to the layer when its key was not active before`() {
    val recorded = settings(ui to "\"recorded\"")

    val collected = collectAppSettings(SettingsValue.EMPTY_MAP, recorded, previouslyActive = emptySet(), allOn)

    assertEquals(recorded, collected.settings)
    assertEquals(mapOf(ui to "\"recorded\""), collected.installs)
  }

  @Test
  fun `an install does not replace a value that the layer got meanwhile`() {
    val layer = layer(ui to StringValue("written meanwhile"))

    assertSame(layer, installAppSettings(layer, mapOf(ui to "\"recorded\"")))
  }

  @Test
  fun `a collect gives the value of a per-OS key in the slot of each OS`() {
    val thisOs = SettingsValuePath(PER_OS_SETTINGS.identity, OS[SettingsContext.app()], perOsKey.identity)
    val otherOs = SettingsValuePath(PER_OS_SETTINGS.identity, "an OS that is not this one", perOsKey.identity)
    val layer = layer(thisOs to StringValue("of this OS"), otherOs to StringValue("of another OS"))

    val collected = collectAppSettings(layer, SyncedAppSettings.EMPTY, previouslyActive = null, allOn)

    assertEquals(settings(thisOs to "\"of this OS\"", otherOs to "\"of another OS\""), collected.settings)
    assertEquals(setOf(thisOs, otherOs), collected.activePaths)
  }

  // -- apply -----------------------------------------------------------------------------------------------------

  @Test
  fun `an apply puts a changed entry into the layer, and removes the value of a removed entry`() {
    val reported = settings(ui to "\"old\"", code to "16")
    val layer = layer(ui to StringValue("old"), code to IntValue(16), none to StringValue("local"))
    val incoming = settings(ui to "\"new\"")

    val applied = applyAppSettings(layer, incoming, reported, allOn)

    assertEquals(layer(ui to StringValue("new"), none to StringValue("local")), applied)
  }

  @Test
  fun `an apply leaves a local change of an entry that the other devices did not change`() {
    val reported = settings(ui to "\"old\"")
    val layer = layer(ui to StringValue("changed here"))

    val applied = applyAppSettings(layer, settings(ui to "\"old\""), reported, allOn)

    assertSame(layer, applied)
  }

  @Test
  fun `an apply leaves a local value that this IDE did not report yet, when the incoming state has no entry for it`() {
    val reported = settings(code to "16")
    val layer = layer(ui to StringValue("written after the report"), code to IntValue(16))

    val applied = applyAppSettings(layer, settings(code to "18"), reported, allOn)

    assertEquals(layer(ui to StringValue("written after the report"), code to IntValue(18)), applied)
  }

  @Test
  fun `an apply leaves the layer when the incoming state is the state that this IDE reported`() {
    val reported = settings(ui to "\"reported\"", code to "16")
    val layer = layer(ui to StringValue("changed again"), code to IntValue(16))

    val applied = applyAppSettings(layer, reported, reported, allOn)

    assertSame(layer, applied)
  }

  @Test
  fun `the account wins an apply over a value that this IDE reported, when the entries differ`() {
    val reported = settings(ui to "\"local\"")
    val layer = layer(ui to StringValue("local"))

    val applied = applyAppSettings(layer, settings(ui to "\"of the account\""), reported, allOn)

    assertEquals(layer(ui to StringValue("of the account")), applied)
  }

  @Test
  fun `an apply keeps the order of existing map entries and appends new entries`() {
    val nested = MapValue(linkedMapOf("y" to StringValue("old y"), "x" to StringValue("old x")))
    val oldValue = MapValue(linkedMapOf("b" to StringValue("old b"), "a" to nested, "d" to StringValue("removed")))
    val layer = AppSettingsTransfer.withValue(SettingsValue.EMPTY_MAP, ui, oldValue)
    val reported = settings(ui to """{"a":{"x":"old x","y":"old y"},"b":"old b","d":"removed"}""")
    val incoming = settings(ui to """{"a":{"x":"new x","y":"new y"},"b":"new b","c":"new c"}""")

    val applied = applyAppSettings(layer, incoming, reported, allOn)

    val appliedValue = AppSettingsTransfer.valueAt(applied, ui) as MapValue
    assertEquals(listOf("b", "a", "c"), appliedValue.values.keys.toList())
    val appliedNested = appliedValue.values["a"] as MapValue
    assertEquals(listOf("y", "x"), appliedNested.values.keys.toList())
    assertEquals(StringValue("new x"), appliedNested.values["x"])
  }

  @Test
  fun `an apply writes values into the slots of a per-OS key`() {
    val thisOs = SettingsValuePath(PER_OS_SETTINGS.identity, OS[SettingsContext.app()], perOsKey.identity)
    val otherOs = SettingsValuePath(PER_OS_SETTINGS.identity, "another OS", perOsKey.identity)
    val reported = settings(thisOs to "\"old\"", otherOs to "\"old other\"")
    val layer = layer(thisOs to StringValue("old"), otherOs to StringValue("old other"))
    val incoming = settings(thisOs to "\"new\"", otherOs to "\"new other\"")

    val applied = applyAppSettings(layer, incoming, reported, allOn)

    assertEquals(layer(thisOs to StringValue("new"), otherOs to StringValue("new other")), applied)
  }

  @Test
  fun `an apply removes a value that this IDE reported and the account never held`() {
    val reported = settings(ui to "\"only here\"")
    val layer = layer(ui to StringValue("only here"))

    val applied = applyAppSettings(layer, settings(code to "16"), reported, allOn)

    assertEquals(layer(code to IntValue(16)), applied)
  }

  @Test
  fun `an apply does not change the value of a key that is not active`() {
    val layer = layer(ui to StringValue("local"), none to StringValue("local"))
    val incoming = settings(ui to "\"incoming\"", none to "\"incoming\"", unknown to "\"incoming\"")

    val applied = applyAppSettings(layer, incoming, reported = null, uiOff)

    assertSame(layer, applied)
  }

  @Test
  fun `an apply does not remove the value of a key that is not active`() {
    val reported = settings(ui to "\"recorded\"", none to "\"recorded\"")
    val layer = layer(ui to StringValue("local"), none to StringValue("local"))

    val applied = applyAppSettings(layer, SyncedAppSettings.EMPTY, reported, uiOff)

    assertSame(layer, applied)
  }

  @Test
  fun `the layer after an apply gives the applied state at the next collect`() {
    val reported = settings(ui to "\"old\"", code to "16")
    val layer = layer(ui to StringValue("old"), code to IntValue(16))
    val incoming = settings(ui to "\"new\"")

    val applied = applyAppSettings(layer, incoming, reported, allOn)
    val collected = collectAppSettings(applied, incoming, previouslyActive = setOf(ui, code), allOn)

    assertEquals(incoming, collected.settings)
    assertTrue(collected.installs.isEmpty())
  }

  private fun layer(vararg values: Pair<SettingsValuePath, SettingsValue>): MapValue =
    values.fold(SettingsValue.EMPTY_MAP) { layer, (path, value) -> AppSettingsTransfer.withValue(layer, path, value) }

  private fun settings(vararg entries: Pair<SettingsValuePath, String>): SyncedAppSettings = SyncedAppSettings(TreeMap(entries.toMap()))
}
