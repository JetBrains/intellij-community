// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.emulator.impl.ghostty.bindings

import com.intellij.terminal.emulator.impl.ghostty.GhosttyClipboardWrite
import com.intellij.terminal.emulator.impl.ghostty.GhosttySizeHandler
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemoryLayout.PathElement.groupElement

/**
 * Verifies every hand-written struct layout against `ghostty_type_json()`, the layout
 * description compiled into the bundled library: the layouts in [GhosttyLayouts] and
 * the ones a feature class owns, such as [GhosttySizeHandler.SIZE_REPORT_SIZE] and
 * [GhosttyClipboardWrite.WRITE].
 *
 * A library release can reorder or resize fields. Without this check, a
 * library upgrade whose layouts drifted would not fail anywhere, and the bridge
 * would silently read garbage.
 */
internal class GhosttyStructLayoutsTest {

  // schema 1: struct/union/enum/... descriptors sit under "types"; the root also carries
  // "schema", "abi", "library_version", "commit", "dirty".
  private val types: JsonObject = Json.parseToJsonElement(LibGhosttyVt.typeJson()).jsonObject.getValue("types").jsonObject

  @Test
  fun point() {
    val point = struct("GhosttyPoint")
    // x/y address the `GhosttyPointCoordinate` arm of the (opaque-in-JSON) `value` union
    val coordinate = struct("GhosttyPointCoordinate")
    assertLayoutMatches(GhosttyLayouts.POINT, point, "tag", "value")
    assertThat(GhosttyLayouts.POINT_OFF_TAG).isEqualTo(point.offset("tag"))
    assertThat(GhosttyLayouts.POINT_OFF_X).isEqualTo(point.offset("value") + coordinate.offset("x"))
    assertThat(GhosttyLayouts.POINT_OFF_Y).isEqualTo(point.offset("value") + coordinate.offset("y"))
  }

  @Test
  fun pointCoordinate() {
    val coordinate = struct("GhosttyPointCoordinate")
    assertLayoutMatches(GhosttyLayouts.POINT_COORD, coordinate, "x", "y")
    assertThat(GhosttyLayouts.POINT_COORD_OFF_Y).isEqualTo(coordinate.offset("y"))
  }

  @Test
  fun string() {
    val string = struct("GhosttyString")
    assertLayoutMatches(GhosttyLayouts.STRING, string, "ptr", "len")
    assertThat(GhosttyLayouts.STRING_OFF_LEN).isEqualTo(string.offset("len"))
  }

  @Test
  fun gridRef() {
    assertLayoutMatches(GhosttyLayouts.GRID_REF, struct("GhosttyGridRef"), "node", "x", "y")
  }

  @Test
  fun progressReport() {
    val report = struct("GhosttyTerminalProgressReport")
    assertThat(GhosttyLayouts.PROGRESS_REPORT_SIZE).isEqualTo(report.byteSize)
    assertThat(GhosttyLayouts.PROGRESS_REPORT_OFF_STATE).isEqualTo(report.offset("state"))
    assertThat(GhosttyLayouts.PROGRESS_REPORT_OFF_PROGRESS).isEqualTo(report.offset("progress"))
  }

  @Test
  fun sizeReportSize() {
    val size = struct("GhosttySizeReportSize")
    assertLayoutMatches(GhosttySizeHandler.SIZE_REPORT_SIZE, size, "rows", "columns", "cell_width", "cell_height")
    assertThat(GhosttySizeHandler.OFF_ROWS).isEqualTo(size.offset("rows"))
    assertThat(GhosttySizeHandler.OFF_COLUMNS).isEqualTo(size.offset("columns"))
    assertThat(GhosttySizeHandler.OFF_CELL_WIDTH).isEqualTo(size.offset("cell_width"))
    assertThat(GhosttySizeHandler.OFF_CELL_HEIGHT).isEqualTo(size.offset("cell_height"))
  }

  @Test
  fun clipboardWrite() {
    val write = struct("GhosttyClipboardWrite")
    assertLayoutMatches(GhosttyClipboardWrite.WRITE, write,
                        "location", "contents", "contents_len", "name", "granted", "can_remember", "ctx", "reply")
    assertThat(GhosttyClipboardWrite.OFF_WRITE_LOCATION).isEqualTo(write.offset("location"))
    assertThat(GhosttyClipboardWrite.OFF_WRITE_CONTENTS).isEqualTo(write.offset("contents"))
    assertThat(GhosttyClipboardWrite.OFF_WRITE_CONTENTS_LEN).isEqualTo(write.offset("contents_len"))
    assertThat(GhosttyClipboardWrite.OFF_WRITE_REPLY).isEqualTo(write.offset("reply"))
  }

  @Test
  fun clipboardContent() {
    val content = struct("GhosttyClipboardContent")
    assertLayoutMatches(GhosttyClipboardWrite.CONTENT, content, "mime", "data")
    assertThat(GhosttyClipboardWrite.OFF_CONTENT_MIME).isEqualTo(content.offset("mime"))
    assertThat(GhosttyClipboardWrite.OFF_CONTENT_DATA).isEqualTo(content.offset("data"))
  }

  @Test
  fun clipboardWriteReply() {
    val reply = struct("GhosttyClipboardWriteReply")
    assertLayoutMatches(GhosttyClipboardWrite.REPLY, reply, "size", "result", "remember")
    assertThat(GhosttyClipboardWrite.OFF_REPLY_SIZE).isEqualTo(reply.offset("size"))
    assertThat(GhosttyClipboardWrite.OFF_REPLY_RESULT).isEqualTo(reply.offset("result"))
  }

  @Test
  fun terminalModeConfig() {
    val config = struct("GhosttyTerminalModeConfig")
    assertThat(config.offset("mode")).isEqualTo(0L)
    assertThat(GhosttyLayouts.MODE_CONFIG_OFF_VALUE).isEqualTo(config.offset("value"))
  }

  @Test
  fun mousePosition() {
    val position = struct("GhosttyMousePosition")
    assertLayoutMatches(GhosttyLayouts.MOUSE_POSITION, position, "x", "y")
    assertThat(GhosttyLayouts.MOUSE_POSITION_OFF_X).isEqualTo(position.offset("x"))
    assertThat(GhosttyLayouts.MOUSE_POSITION_OFF_Y).isEqualTo(position.offset("y"))
  }

  @Test
  fun mouseEncoderSize() {
    val encoderSize = struct("GhosttyMouseEncoderSize")
    assertThat(GhosttyLayouts.MOUSE_ENCODER_SIZE_BYTES).isEqualTo(encoderSize.byteSize)
    assertThat(encoderSize.offset("size")).isEqualTo(0)
    assertThat(encoderSize.sizeOf("size")).isEqualTo(GhosttyLayouts.C_LONG.byteSize())
    assertThat(GhosttyLayouts.MOUSE_ENCODER_SIZE_OFF_SCREEN_WIDTH).isEqualTo(encoderSize.offset("screen_width"))
    assertThat(GhosttyLayouts.MOUSE_ENCODER_SIZE_OFF_SCREEN_HEIGHT).isEqualTo(encoderSize.offset("screen_height"))
    assertThat(GhosttyLayouts.MOUSE_ENCODER_SIZE_OFF_CELL_WIDTH).isEqualTo(encoderSize.offset("cell_width"))
    assertThat(GhosttyLayouts.MOUSE_ENCODER_SIZE_OFF_CELL_HEIGHT).isEqualTo(encoderSize.offset("cell_height"))
  }

  @Test
  fun style() {
    val style = struct("GhosttyStyle")
    val color = struct("GhosttyStyleColor")
    assertThat(GhosttyLayouts.STYLE_SIZE).isEqualTo(style.byteSize)
    assertThat(GhosttyLayouts.STYLE_OFF_FG).isEqualTo(style.offset("fg_color"))
    assertThat(GhosttyLayouts.STYLE_OFF_BG).isEqualTo(style.offset("bg_color"))
    assertThat(color.offset("tag")).isEqualTo(0L)
    assertThat(color.sizeOf("tag")).isEqualTo(GhosttyLayouts.C_BYTE.byteSize())
    assertThat(GhosttyLayouts.STYLE_COLOR_OFF_VALUE).isEqualTo(color.offset("value"))
    assertThat(GhosttyLayouts.STYLE_OFF_FLAGS).isEqualTo(style.offset("flags"))
    assertThat(style.sizeOf("flags")).isEqualTo(GhosttyLayouts.C_SHORT.byteSize())
  }

  @Test
  fun styleFlags() {
    val bits = struct("GhosttyStyleFlags").getValue("bits").jsonObject
    fun JsonObject.mask(): Int {
      val lsb = getValue("lsb").jsonPrimitive.long.toInt()
      val width = getValue("width").jsonPrimitive.long.toInt()
      return ((1 shl width) - 1) shl lsb
    }
    listOf(
      GhosttyStyleFlags.BOLD to "bold",
      GhosttyStyleFlags.ITALIC to "italic",
      GhosttyStyleFlags.FAINT to "faint",
      GhosttyStyleFlags.BLINK to "blink",
      GhosttyStyleFlags.INVERSE to "inverse",
      GhosttyStyleFlags.INVISIBLE to "invisible",
      GhosttyStyleFlags.UNDERLINE_MASK to "underline",
    ).forEach { (mask, bit) ->
      assertThat(mask).describedAs(bit).isEqualTo(bits.getValue(bit).jsonObject.mask())
    }
    assertThat(GhosttyStyleFlags.UNDERLINE_SHIFT.toLong())
      .isEqualTo(bits.getValue("underline").jsonObject.getValue("lsb").jsonPrimitive.long)
  }

  /** Checks [layout]'s total size, alignment, and named [fields] offsets against [json]. */
  private fun assertLayoutMatches(layout: MemoryLayout, json: JsonObject, vararg fields: String) {
    assertThat(layout.byteSize()).isEqualTo(json.byteSize)
    assertThat(layout.byteAlignment()).isEqualTo(json.byteAlignment)
    for (field in fields) {
      assertThat(layout.byteOffset(groupElement(field))).describedAs(field).isEqualTo(json.offset(field))
    }
  }

  private fun struct(name: String): JsonObject =
    requireNotNull(types[name]) { "ghostty_type_json describes no struct named $name" }.jsonObject

  // not `size`/`align`: `JsonObject` is a `Map`, whose members shadow same-named extensions
  private val JsonObject.byteSize: Long get() = getValue("size").jsonPrimitive.long
  private val JsonObject.byteAlignment: Long get() = getValue("align").jsonPrimitive.long
  private fun JsonObject.offset(field: String): Long = field(field).getValue("offset").jsonPrimitive.long
  private fun JsonObject.sizeOf(field: String): Long = field(field).getValue("size").jsonPrimitive.long

  private fun JsonObject.field(name: String): JsonObject =
    requireNotNull(getValue("fields").jsonObject[name]) { "no field named $name" }.jsonObject
}
