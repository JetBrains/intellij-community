package andel.test.operation

import andel.operation.CapturedOffset
import andel.operation.EditLog
import andel.operation.Operation
import andel.operation.Sticky
import andel.operation.bridge
import andel.operation.compose
import andel.operation.invert
import andel.operation.transformOnto
import fleet.util.UID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue


class EditLogTest {
  private val testEditLog = EditLog.empty()
      .append(UID.random(), Operation.insertAt(0, "Foo", 0))
      .append(UID.random(), Operation.insertAt(0, "Bar", 3))
      .append(UID.random(), Operation.insertAt(0, "Baz", 6))

  @Test
  fun trimToEmpty() {
    val trimmedLog = testEditLog.trim(maxEntryCount = 0)
    assertEquals(0, trimmedLog.operationsForTests.size())
    assertEquals(3, trimmedLog.timestamp)
  }

  @Test
  fun trimABit() {
    val trimmedLog = testEditLog.trim(maxEntryCount = 2)
    assertEquals(2, trimmedLog.operationsForTests.size())
    assertEquals(3, trimmedLog.timestamp)
    assertEquals(testEditLog.version, trimmedLog.version)

    assertEquals(testEditLog.asOf(2).version, trimmedLog.asOf(2).version)
    assertEquals(testEditLog.slice(1, 3), trimmedLog.slice(1, 3))

    assertEquals(testEditLog.idAtTimestamp(1), trimmedLog.idAtTimestamp(1))
    val id = testEditLog.idAtTimestamp(1).getOrThrow()
    assertEquals(testEditLog.operationsSince(id), trimmedLog.operationsSince(id))
  }

  @Test
  fun trimEditLog() {
    val newEditLog = testEditLog.append(UID.random(), Operation.replaceAt(0, "FooBarBaz", "A", 9))
    val x = CapturedOffset(8,testEditLog)
    val arrow = bridge(testEditLog, newEditLog)
    val transformOnto = x.offset.transformOnto(arrow, Sticky.LEFT)
    assertTrue(transformOnto < 8)
  }

  @Test
  fun bridgeBetweenTrimmedAndNot() {
    val trimmedLog = testEditLog.trim(maxEntryCount = 2)

    val change1 = Operation.insertAt(3, "TEST", 9)
    val change2 = Operation.insertAt(3, "ME", 9)
    val logWithChange1 = trimmedLog.append(UID.random(), change1)
    val logWithChange2 = testEditLog.append(UID.random(), change2)

    assertEquals(3, logWithChange1.operationsForTests.size())
    assertEquals(4, logWithChange1.timestamp)

    val bridge1 = bridge(logWithChange1, testEditLog)
    assertEquals(change1.invert(), bridge1)
    assertEquals(bridge1, bridge(logWithChange1, trimmedLog))

    val bridge2 = bridge(logWithChange1, logWithChange2)
    assertEquals(change1.invert().compose(change2), bridge2)
    assertEquals(bridge2, bridge(logWithChange1, trimmedLog.append(UID.random(), change2)))
  }
}