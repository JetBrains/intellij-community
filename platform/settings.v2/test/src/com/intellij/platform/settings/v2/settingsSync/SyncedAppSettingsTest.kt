// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.settings.v2.settingsSync

import com.intellij.platform.settings.v2.impl.SettingsValuePath
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.TreeMap

/**
 * Checks the state that Settings Sync stores for settings v2: the text of its file, and the merge of two states that
 * changed at the same time. The tests need no application.
 */
class SyncedAppSettingsTest {
  private val fontSize = SettingsValuePath("editor.fontSize")
  private val theme = SettingsValuePath("ui.theme")
  private val keymap = SettingsValuePath("@platform.perOs", "macos", "keymap.name")

  @Test
  fun `the file has one line per entry, in the order of the paths`() {
    val settings = settings(theme to "\"Dark\"", keymap to "\"Emacs\"", fontSize to "16")

    val text = SyncedAppSettingsCodec.serialize(settings)

    val expected = """
      {"path":["@platform.perOs","macos","keymap.name"],"value":"Emacs"}
      {"path":["editor.fontSize"],"value":16}
      {"path":["ui.theme"],"value":"Dark"}
    """.trimIndent() + "\n"
    assertEquals(expected, text)
    assertEquals(settings, SyncedAppSettingsCodec.deserialize(text))
  }

  @Test
  fun `a state with no entry gives an empty file, and an empty file gives that state`() {
    assertEquals("", SyncedAppSettingsCodec.serialize(SyncedAppSettings.EMPTY))
    assertEquals(SyncedAppSettings.EMPTY, SyncedAppSettingsCodec.deserialize(""))
    assertTrue(SyncedAppSettingsCodec.deserialize("\n\n").isEmpty)
  }

  @Test
  fun `a value keeps one line and gets one text, whatever the text of the file is`() {
    val text = """{ "path": ["object"], "value": { "b": "two\nlines", "a": [1, 2.50] } }""" + "\n"

    val settings = SyncedAppSettingsCodec.deserialize(text)

    assertEquals(settings(SettingsValuePath("object") to """{"a":[1,2.5],"b":"two\nlines"}"""), settings)
    assertEquals("""{"path":["object"],"value":{"a":[1,2.5],"b":"two\nlines"}}""" + "\n", SyncedAppSettingsCodec.serialize(settings))
  }

  @Test
  fun `a line that is no entry stays in the file as it is`() {
    val unknown = listOf(
      """{"migration":"com.intellij:presentationAssistant"}""",
      """{"path":["with.more"],"value":1,"since":"2027.1"}""",
      """{"path":[],"value":1}""",
      """{"path":["a",2],"value":1}""",
      """{"path":["half"],"value":""",
      "not a JSON text",
    )
    val text = unknown.joinToString("\n") + "\n" + """{"path":["editor.fontSize"],"value":16}""" + "\n"

    val settings = SyncedAppSettingsCodec.deserialize(text)

    assertEquals(SyncedAppSettings(TreeMap(mapOf(fontSize to "16")), unknown.sorted()), settings)
    assertEquals("""{"path":["editor.fontSize"],"value":16}""" + "\n" + unknown.sorted().joinToString("\n") + "\n",
                 SyncedAppSettingsCodec.serialize(settings))
  }

  @Test
  fun `the last line of a path wins`() {
    val text = """
      {"path":["editor.fontSize"],"value":14}
      {"path":["editor.fontSize"],"value":16}
    """.trimIndent()

    assertEquals(settings(fontSize to "16"), SyncedAppSettingsCodec.deserialize(text))
  }

  @Test
  fun `a merge keeps the changes of both sides in different entries`() {
    val base = settings(fontSize to "13", theme to "\"Light\"")
    val older = settings(fontSize to "16", theme to "\"Light\"")
    val newer = settings(fontSize to "13", theme to "\"Dark\"", keymap to "\"Emacs\"")

    val merged = mergeSyncedAppSettings(base, older, newer)

    assertEquals(settings(fontSize to "16", theme to "\"Dark\"", keymap to "\"Emacs\""), merged)
  }

  @Test
  fun `the newer side wins a merge when both sides changed one entry`() {
    val base = settings(fontSize to "13")
    val older = settings(fontSize to "16")
    val newer = settings(fontSize to "18")

    assertEquals(settings(fontSize to "18"), mergeSyncedAppSettings(base, older, newer))
  }

  @Test
  fun `a merge removes an entry that one side removed`() {
    val base = settings(fontSize to "13", theme to "\"Light\"", keymap to "\"Emacs\"")
    val older = settings(theme to "\"Light\"", keymap to "\"Emacs\"")
    val newer = settings(fontSize to "13", theme to "\"Light\"")

    assertEquals(settings(theme to "\"Light\""), mergeSyncedAppSettings(base, older, newer))
  }

  @Test
  fun `the newer side wins a merge when one side removed an entry and the other side changed it`() {
    val base = settings(fontSize to "13", theme to "\"Light\"")
    val older = settings(fontSize to "16")
    val newer = settings(theme to "\"Dark\"")

    assertEquals(settings(theme to "\"Dark\""), mergeSyncedAppSettings(base, older, newer))
  }

  @Test
  fun `a merge with no base keeps the entries of both sides, and the newer side wins`() {
    val older = settings(fontSize to "16", theme to "\"Light\"")
    val newer = settings(fontSize to "18", keymap to "\"Emacs\"")

    assertEquals(settings(fontSize to "18", theme to "\"Light\"", keymap to "\"Emacs\""), mergeSyncedAppSettings(null, older, newer))
  }

  @Test
  fun `a merge treats an unknown line as an entry`() {
    val base = SyncedAppSettings(TreeMap(), listOf("kept", "removed by the older side", "removed by the newer side"))
    val older = SyncedAppSettings(TreeMap(), listOf("added by the older side", "kept", "removed by the newer side"))
    val newer = SyncedAppSettings(TreeMap(), listOf("added by the newer side", "kept", "removed by the older side"))

    val merged = mergeSyncedAppSettings(base, older, newer)

    assertEquals(listOf("added by the newer side", "added by the older side", "kept"), merged.unknownLines)
  }

  private fun settings(vararg entries: Pair<SettingsValuePath, String>): SyncedAppSettings = SyncedAppSettings(TreeMap(entries.toMap()))
}
