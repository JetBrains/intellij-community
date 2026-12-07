package fleet.util.test.async

import fleet.util.async.conflateReduce
import fleet.util.async.withTimeout
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.produce
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.fold
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class FlowExtTest {
  @Test
  fun conflateTest() = runTest {
    val r = produce { repeat(10000) { send(Unit) } }
      .consumeAsFlow()
      .map { 1 }
      .conflateReduce { a, b -> a + b }
      .fold(0) { a, i -> delay(5); a + i }
    assertEquals(10000, r)
  }

  @Test
  fun conflateEmptyFlow() = runTest {
    repeat(1000) {
      flow<Int> {}
        .conflateReduce { a, b -> a + b }
        .collect()
    }
  }

  @Test
  fun `collection time within timeout - withTimeout has no effect`() = runTest {
    val elements = listOf(1, 2, 3)
    val receivedElements = elements.asFlow()
      .withTimeout(1000.milliseconds)
      .toList()

    assertEquals(elements, receivedElements)
  }

  @Test
  fun `collection time exceeded - withTimeout will throw`() = runTest {
    val neverEndingFlow = callbackFlow {
      send(1)
      awaitClose { }
    }
      .withTimeout(1000.milliseconds)

    val emitted = CompletableDeferred<Int>()
    assertFailsWith(TimeoutCancellationException::class) {
      neverEndingFlow.collect { emitted.complete(it) }
    }

    assertTrue(emitted.isCompleted)
    assertEquals(1, emitted.await())
  }
}