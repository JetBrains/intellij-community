package andel.test.generative

import andel.operation.Op
import andel.operation.Operation
import kotlin.test.assertEquals

object OtTestHelper {
  fun assertMatches(text: CharSequence, operation: Operation) {
    var offset = 0L
    for (op in operation.ops) {
      when (op) {
        is Op.Replace -> assertEquals(text.substring(offset.toInt(), (offset + op.lenBefore).toInt()), op.delete)
        is Op.Retain -> {}
      }
      offset += op.lenBefore
    }
    assertEquals(text.length.toLong(), offset)
  }

  fun playOperation(text: String, operation: Operation): String {
    assertEquals(text.length, operation.lenBefore)
    val result = StringBuilder(text)
    var idx = 0
    for (op in operation.ops) {
      when (op) {
        is Op.Retain -> {
          idx += op.len.toInt()
        }
        is Op.Replace -> {
          require(result.substring(idx, idx + op.delete.length) == op.delete) { "delete should coincide with text" }
          result.deleteRange(idx, idx + op.delete.length)
          result.insert(idx, op.insert)
          idx += op.insert.length
        }
      }
    }
    return result.toString()
  }
}