package andel.test.operation

import andel.editor.overwriteOperation
import andel.operation.EditLog
import andel.operation.Op
import andel.text.Text
import andel.text.charSequence
import fleet.util.UID
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Verifies bounded deduced operations for large, repetitive files. */
class DeduceLargeFileTest {
  @Test
  fun `method renames keep the edit log small`() {
    var source = generateSource()
    assertTrue(source.length in 150_000..200_000, "Generated source size: ${source.length}")
    var log = EditLog.empty()

    repeat(235) { methodIndex ->
      val oldName = "method$methodIndex"
      val newName = "`generated method $methodIndex verifies bounded deduce fallback behavior`"
      val replacement = source.replaceFirst("fun $oldName()", "fun $newName()")
      val text = Text.fromString(source)
      val operation = text.overwriteOperation(replacement)
      val mutableText = text.mutableView()

      mutableText.edit(operation)

      assertEquals(replacement, mutableText.charSequence().toString(), "rename $methodIndex")
      val replacedCharacters = operation.ops.filterIsInstance<Op.Replace>().sumOf { op ->
        op.delete.length + op.insert.length
      }
      assertTrue(
        replacedCharacters <= 4 * (oldName.length + newName.length),
        "Rename $methodIndex replaced $replacedCharacters characters"
      )
      log = log.append(UID.random(), operation)
      source = replacement
    }

    val serializedSize = Json.encodeToString(EditLog.serializer(), log).encodeToByteArray().size
    assertTrue(serializedSize < 500_000, "Serialized EditLog size: $serializedSize")
  }

  private fun generateSource(): String = buildString {
    append("class GeneratedLargeTest {\n")
    repeat(235) { methodIndex ->
      append("  @Test\n")
      append("  fun method$methodIndex() {\n")
      repeat(20) { lineIndex ->
        append("    assertEquals(expected$lineIndex, actual$lineIndex)\n")
      }
      append("  }\n\n")
    }
    append("}\n")
  }
}
