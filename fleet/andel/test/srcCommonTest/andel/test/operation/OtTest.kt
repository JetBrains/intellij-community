package andel.test.operation

import andel.editor.AnchorId
import andel.editor.RangeMarkerId
import andel.intervals.AnchorStorage
import andel.operation.Op
import andel.operation.Operation
import andel.operation.Sticky
import andel.operation.compose
import andel.operation.composeAll
import andel.operation.normalizeHard
import andel.operation.plus
import andel.operation.transform
import andel.test.generative.OtTestHelper
import andel.text.Text
import andel.text.TextRange
import fleet.util.UID
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals

class OtTest {

  @Test
  fun composeBasic() {
    val typeHello = Operation(Op.Replace("", "hello "))
    val typeWorld = Operation(Op.Retain(6), Op.Replace("", "world"))
    val typeHelloWorld = Operation(Op.Replace("", "hello world"))
    assertEquals(typeHelloWorld, typeHello.compose(typeWorld))
  }

  @Test
  fun composeTest1() {
    val operation1 = Operation(Op.Retain(len = 1), Op.Retain(len = 1))
    val operation2 = Operation(Op.Replace("", insert = ""), Op.Replace(delete = "aa", insert = ""))
    val compOperation = operation1.compose(operation2)
    val text = "aa"

    assertEquals(OtTestHelper.playOperation(OtTestHelper.playOperation(text, operation1), operation2),
                 OtTestHelper.playOperation(text, compOperation))
  }

  @Test
  fun composeDoesNotProduceEmptyOps() {
    val operations = listOf(
      Operation(Op.Retain(len = 12), Op.Replace(delete = "String", insert = "abcdefgh123.String.xxx"), Op.Retain(len = 10)),
      Operation(Op.Retain(len = 39), Op.Replace("", "qq"), Op.Retain(len = 5)),
      Operation(Op.Retain(len = 20), Op.Replace(delete = "123", insert = ""), Op.Retain(len = 23)),
      Operation(Op.Retain(len = 20), Op.Replace(delete = ".", insert = ""), Op.Retain(len = 22)),
      Operation(Op.Retain(len = 20), Op.Replace(delete = "", insert = " "), Op.Retain(len = 22)),
      Operation(Op.Retain(len = 12), Op.Replace(delete = "abcdefgh ", insert = ""), Op.Retain(len = 22)),
      Operation(Op.Retain(len = 18), Op.Replace(delete = ".xxx", insert = ""), Op.Retain(len = 12)),
      Operation(Op.Retain(len = 23), Op.Replace("qq", ""), Op.Retain(len = 5))
    )
    val compOperation = operations.compose()
    println(compOperation)
  }

  @Ignore
  @Test
  fun fastSumTest() {
    val text = "A"
    val operations =
      listOf(
        Operation(
          Op.Replace("A", "")
        ),
        Operation(
          Op.Replace("", "B"),
          Op.Replace("A", ""),
        ),
        Operation(
          Op.Replace("", "C"),
          Op.Replace("A", ""),
        ),
      )
    // correct answer: "BC", folding method fails because composition forgets about point movements inside Replace blocks
    assertEquals("BC", OtTestHelper.playOperation(text, operations.reduce(Operation::plus)))
    assertEquals("BC", OtTestHelper.playOperation(text, composeAll(operations)))
  }

  @Ignore
  @Test
  fun fastSumTest2() {
    val text = "A"
    val operations =
      listOf(
        Operation(
          Op.Replace("A", "B"),
        ),
        Operation(
          Op.Replace("", "C"),
          Op.Replace("A", ""),
        ),
      )
    // correct answer: "CB", fast method fails
    assertEquals("CB", OtTestHelper.playOperation(text, operations.reduce(Operation::plus)))
    assertEquals("CB", OtTestHelper.playOperation(text, composeAll(operations)))
  }

  @Test
  fun normalizeTest1() {
    val operation = Operation(listOf(Op.Retain(len = 0),
                                     Op.Retain(len = 1),
                                     Op.Retain(len = 0),
                                     Op.Retain(len = 0),
                                     Op.Replace(delete = "!", insert = ""),
                                     Op.Retain(len = 0),
                                     Op.Replace(delete = "", insert = "??")))
    val expected = Operation(Op.Retain(len = 1), Op.Replace(delete = "!", insert = "??"))
    assertEquals(expected, operation.normalizeHard())
  }

  @Test
  fun normalizeTestWithEmptyOp() {
    val operation = Operation(listOf(Op.Retain(len = 1),
                                     Op.Replace(delete = "", insert = ""),
                                     Op.Retain(len = 1),
                                     Op.Replace(delete = "?", insert = ""),
                                     Op.Retain(len = 0),
                                     Op.Replace(delete = "", insert = "??")))
    val expected = Operation(Op.Retain(len = 3), Op.Replace(delete = "", insert = "?"))
    assertEquals(expected, operation.normalizeHard())
  }

  @Test
  fun transformReplaceOperations() {
    val operation = Operation(Op.Replace(delete = "", insert = "a"), Op.Replace("b", insert = ""))
    val transformOnto = Operation(Op.Replace("", insert = "<"), Op.Retain(1), Op.Replace("", insert = ">"))
    assertEquals(Operation(Op.Retain(1), Op.Replace("", insert = "a"), Op.Retain(0), Op.Replace(delete = "b", insert = ""), Op.Retain(1)),
                 operation.transform(transformOnto, Sticky.RIGHT))
  }

  @Test
  fun removeRangeWithAnchor() {
    val text0 = Text.fromString("abcd")
    val text1 = Text.fromString("ad")
    val text2 = Text.fromString("")
    val operation1 = Operation(Op.Retain(1), Op.Replace("bc", ""), Op.Retain(1))
    val operation2 = Operation(Op.Replace("ad", ""))
    val id = AnchorId(UID.random())
    val anchorStorage = AnchorStorage.empty().addAnchor(id, 2, Sticky.LEFT)
    assertEquals(0, anchorStorage
      .edit(text0, text1, operation1)
      .edit(text1, text2, operation2)
      .resolveAnchor(id))
  }

  @Test
  fun removeRangeWithInterval() {
    val text0 = Text.fromString("abcde")
    val text1 = Text.fromString("ae")
    val text2 = Text.fromString("")
    val operation1 = Operation(Op.Retain(1), Op.Replace("bcd", ""), Op.Retain(1))
    val operation2 = Operation(Op.Replace("ae", ""))
    val id = RangeMarkerId(UID.random())
    val anchorStorage = AnchorStorage.empty().addRangeMarker(id, 2, 3, false, false)
    assertEquals(TextRange(0, 0), anchorStorage
      .edit(text0, text1, operation1)
      .edit(text1, text2, operation2)
      .resolveRangeMarker(id))
  }

  @Test
  fun emptyOpenIntervalBecomesStickyNeutral() {
    val text0 = Text.fromString("abcd")
    val text1 = Text.fromString("axyd")
    val operation1 = Operation(Op.Retain(1), Op.Replace("bc", "xy"), Op.Retain(1))
    val id = RangeMarkerId(UID.random())
    val anchorStorage = AnchorStorage.empty().addRangeMarker(id, 3, 3, false, false)
    assertEquals(TextRange(3, 3), anchorStorage
      .edit(text0, text1, operation1)
      .resolveRangeMarker(id))
  }

}