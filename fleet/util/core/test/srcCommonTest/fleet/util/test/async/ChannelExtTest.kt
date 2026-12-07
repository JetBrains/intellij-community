package fleet.util.test.async

import fleet.util.channels.consumeEach
import fleet.util.channels.use
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.toSet
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class ChannelExtTest {
  @Test
  fun consumeEachTest() = runTest {
    val ch1 = Channel<Int>()
    val ch2 = Channel<Int>()
    launch {
      ch1.use {
        for (i in 1 until 5) {
          ch1.send(i)
        }
      }
    }
    launch {
      ch2.use {
        for (i in 5 until 10) {
          ch2.send(i)
        }
      }
    }
    val resch = Channel<Int>(Channel.UNLIMITED)
    resch.use {
      consumeEach(ch1, ch2) { resch.send(it) }
    }
    assertEquals((1 until 10).toSet(), resch.consumeAsFlow().toSet())
  }
}