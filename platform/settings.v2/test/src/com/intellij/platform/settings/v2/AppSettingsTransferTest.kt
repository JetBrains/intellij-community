// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.settings.v2

import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.platform.settings.v2.SettingsValue.BooleanValue
import com.intellij.platform.settings.v2.SettingsValue.DoubleValue
import com.intellij.platform.settings.v2.SettingsValue.IntValue
import com.intellij.platform.settings.v2.SettingsValue.ListValue
import com.intellij.platform.settings.v2.SettingsValue.LongValue
import com.intellij.platform.settings.v2.SettingsValue.MapValue
import com.intellij.platform.settings.v2.SettingsValue.StringValue
import com.intellij.platform.settings.v2.impl.AppSettingsTransfer
import com.intellij.platform.settings.v2.impl.SettingsKeyRegistry
import com.intellij.platform.settings.v2.impl.SettingsValuePath
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Checks the conversion of a layer of the application for a transfer: the paths of its stored values, the edit of one
 * value by its path, the key of a path, and the text of a value.
 */
@TestApplication
class AppSettingsTransferTest {
  companion object {
    private val plain = SettingsKey("test.transfer.plain", default = "def")
    private val unregistered = SettingsKey("test.transfer.unregistered", default = "def")

    private val currentProfile = SettingsKey("test.transfer.currentProfile", default = "default")
    private val profiles = SettingsMapKey("test.transfer.profiles", discriminatorKey = currentProfile)
    private val inProfile = SettingsKey("test.transfer.inProfile", default = 1, storageKey = profiles)

    private val currentScheme = SettingsKey("test.transfer.currentScheme", default = "main")
    private val schemes = SettingsMapKey("test.transfer.schemes", discriminatorKey = currentScheme, storageKey = profiles)
    private val inScheme = SettingsKey("test.transfer.inScheme", default = true, storageKey = schemes)

    private val registered = listOf(plain, currentProfile, profiles, inProfile, currentScheme, schemes, inScheme)
  }

  @BeforeEach
  fun registerKeys() {
    val registry = SettingsKeyRegistry.getInstance()
    for (key in registered) assertTrue(registry.register(key, PluginManagerCore.CORE_ID)) { key.identity }
  }

  @Test
  fun `flatten gives one path per stored value, also inside a slotted storage`() {
    val layer = MapValue(mapOf(
      plain.identity to StringValue("a"),
      "object.value" to MapValue(mapOf("field" to IntValue(1))),
      profiles.identity to MapValue(mapOf(
        "release" to MapValue(mapOf(
          inProfile.identity to IntValue(5),
          schemes.identity to MapValue(mapOf("dark" to MapValue(mapOf(inScheme.identity to BooleanValue(false))))),
        )),
        "empty" to MapValue(emptyMap()),
      )),
    ))

    val expected = mapOf(
      SettingsValuePath(plain.identity) to StringValue("a"),
      SettingsValuePath("object.value") to MapValue(mapOf("field" to IntValue(1))),
      SettingsValuePath(profiles.identity, "release", inProfile.identity) to IntValue(5),
      SettingsValuePath(profiles.identity, "release", schemes.identity, "dark", inScheme.identity) to BooleanValue(false),
    )
    assertEquals(expected, AppSettingsTransfer.flatten(layer))
  }

  @Test
  fun `flatten gives a storage entry or a slot that is no map as one value`() {
    val layer = MapValue(mapOf(
      "@broken.storage" to StringValue("no slots"),
      profiles.identity to MapValue(mapOf("broken slot" to IntValue(7))),
    ))

    val expected = mapOf(
      SettingsValuePath("@broken.storage") to StringValue("no slots"),
      SettingsValuePath(profiles.identity, "broken slot") to IntValue(7),
    )
    assertEquals(expected, AppSettingsTransfer.flatten(layer))
  }

  @Test
  fun `each path of flatten gives its value again`() {
    val layer = MapValue(mapOf(
      plain.identity to StringValue("a"),
      profiles.identity to MapValue(mapOf("release" to MapValue(mapOf(inProfile.identity to IntValue(5))))),
    ))

    for ((path, value) in AppSettingsTransfer.flatten(layer)) {
      assertEquals(value, AppSettingsTransfer.valueAt(layer, path)) { path.toString() }
    }
    assertNull(AppSettingsTransfer.valueAt(layer, SettingsValuePath(profiles.identity, "debug", inProfile.identity)))
  }

  @Test
  fun `withValue creates the storage entry and the slot, and keeps the other values`() {
    val layer = MapValue(mapOf(plain.identity to StringValue("a")))
    val path = SettingsValuePath(profiles.identity, "release", inProfile.identity)

    val updated = AppSettingsTransfer.withValue(layer, path, IntValue(5))
    val replaced = AppSettingsTransfer.withValue(updated, path, IntValue(6))

    assertEquals(mapOf(SettingsValuePath(plain.identity) to StringValue("a"), path to IntValue(5)), AppSettingsTransfer.flatten(updated))
    assertEquals(mapOf(SettingsValuePath(plain.identity) to StringValue("a"), path to IntValue(6)), AppSettingsTransfer.flatten(replaced))
  }

  @Test
  fun `withoutValue removes the slot and the storage entry with their last value`() {
    val first = SettingsValuePath(profiles.identity, "release", inProfile.identity)
    val second = SettingsValuePath(profiles.identity, "debug", inProfile.identity)
    val layer = MapValue(mapOf(
      plain.identity to StringValue("a"),
      profiles.identity to MapValue(mapOf(
        "release" to MapValue(mapOf(inProfile.identity to IntValue(5))),
        "debug" to MapValue(mapOf(inProfile.identity to IntValue(6))),
      )),
    ))

    val withoutFirst = AppSettingsTransfer.withoutValue(layer, first)
    val withoutBoth = AppSettingsTransfer.withoutValue(withoutFirst, second)

    assertEquals(mapOf("debug" to MapValue(mapOf(inProfile.identity to IntValue(6)))), (withoutFirst[profiles.identity] as MapValue).values)
    assertEquals(MapValue(mapOf(plain.identity to StringValue("a"))), withoutBoth)
    assertSame(withoutBoth, AppSettingsTransfer.withoutValue(withoutBoth, first))
  }

  @Test
  fun `keyAt gives the registered key whose storage chain is the map keys of the path`() {
    assertSame(plain, AppSettingsTransfer.keyAt(SettingsValuePath(plain.identity)))
    assertSame(inProfile, AppSettingsTransfer.keyAt(SettingsValuePath(profiles.identity, "release", inProfile.identity)))
    val nested = SettingsValuePath(profiles.identity, "release", schemes.identity, "dark", inScheme.identity)
    assertSame(inScheme, AppSettingsTransfer.keyAt(nested))
  }

  @Test
  fun `keyAt gives no key for an unknown identity and for a path of another shape`() {
    assertNull(AppSettingsTransfer.keyAt(SettingsValuePath(unregistered.identity)))
    // the child key is not at the top level, and the plain key is in no storage
    assertNull(AppSettingsTransfer.keyAt(SettingsValuePath(inProfile.identity)))
    assertNull(AppSettingsTransfer.keyAt(SettingsValuePath(profiles.identity, "release", plain.identity)))
    // the storage chain of the key has two map keys
    assertNull(AppSettingsTransfer.keyAt(SettingsValuePath(schemes.identity, "dark", inScheme.identity)))
    // a slot that is no map, and a storage entry
    assertNull(AppSettingsTransfer.keyAt(SettingsValuePath(profiles.identity, "release")))
    assertNull(AppSettingsTransfer.keyAt(SettingsValuePath(profiles.identity)))
  }

  @Test
  fun `encodeValue gives one text for equal values`() {
    assertEquals("13", AppSettingsTransfer.encodeValue(IntValue(13)))
    assertEquals(AppSettingsTransfer.encodeValue(IntValue(13)), AppSettingsTransfer.encodeValue(LongValue(13)))
    val map = MapValue(mapOf("b" to ListValue(BooleanValue(true), StringValue("x\ny")), "a" to IntValue(1)))
    assertEquals("""{"a":1,"b":[true,"x\ny"]}""", AppSettingsTransfer.encodeValue(map))
  }

  @Test
  fun `decodeValue reads the text of encodeValue, and gives null for a text that is no JSON`() {
    val value = MapValue(mapOf("list" to ListValue(IntValue(1), DoubleValue(2.5)), "text" to StringValue("a \"quoted\" text")))

    assertEquals(value, AppSettingsTransfer.decodeValue(AppSettingsTransfer.encodeValue(value)))
    assertNull(AppSettingsTransfer.decodeValue("{\"half\": "))
  }

  @Test
  fun `the paths go in the order of their segments, and a path comes after its start`() {
    val paths = listOf(
      SettingsValuePath("b"),
      SettingsValuePath("@a", "slot", "key"),
      SettingsValuePath("a", "b"),
      SettingsValuePath("a"),
    )

    val expected = listOf(
      SettingsValuePath("@a", "slot", "key"),
      SettingsValuePath("a"),
      SettingsValuePath("a", "b"),
      SettingsValuePath("b"),
    )
    assertEquals(expected, paths.sorted())
  }
}
